//! Cuts an object out of a photo: GrabCut (colour models and a minimum cut) on a small copy, then a guided
//! filter that fits the edge to the photo in full size.

use std::collections::VecDeque;

/// What is known about a pixel beforehand.
pub const OUTSIDE: u8 = 0;
/// Comes only from the app, which finds objects by itself.
#[allow(dead_code)]
pub const MAYBE_OUTSIDE: u8 = 1;
pub const MAYBE_INSIDE: u8 = 2;
pub const INSIDE: u8 = 3;

const SIDE: usize = 256;
const COLORS: usize = 5;
const ROUNDS: usize = 4;
const GAMMA: f32 = 50.0;

type Rgb = [f32; 3];

/// `pixels` are 0xAARRGGBB, `hint` has one of the constants above for each. Returns the opacity of every pixel,
/// or None if the hint does not tell an object from its surroundings.
pub fn cut_out(pixels: &[i32], width: usize, height: usize, hint: &[u8]) -> Option<Vec<u8>> {
    if width == 0 || height == 0 || pixels.len() != width * height || hint.len() != pixels.len() {
        return None;
    }
    let area = Area::around(hint, width, height)?;
    let shrink = (area.w.max(area.h) as f32 / SIDE as f32).max(1.0);
    let w = ((area.w as f32 / shrink).round() as usize).max(1);
    let h = ((area.h as f32 / shrink).round() as usize).max(1);

    let mut image = vec![[0f32; 3]; w * h];
    let mut known = vec![MAYBE_INSIDE; w * h];
    for y in 0..h {
        for x in 0..w {
            let (x0, x1) = cell(x, w, area.w);
            let (y0, y1) = cell(y, h, area.h);
            let (mut sum, mut count, mut votes) = ([0f32; 3], 0f32, [0usize; 4]);
            for py in y0..y1 {
                for px in x0..x1 {
                    let at = (area.y + py) * width + area.x + px;
                    let color = rgb(pixels[at]);
                    (0..3).for_each(|i| sum[i] += color[i]);
                    votes[hint[at].min(INSIDE) as usize] += 1;
                    count += 1.0;
                }
            }
            image[y * w + x] = sum.map(|v| v / count);
            known[y * w + x] = (0..4u8).max_by_key(|&v| votes[v as usize]).unwrap();
        }
    }

    let start: Vec<bool> = known.iter().map(|&k| k >= MAYBE_INSIDE).collect();
    let started = start.iter().filter(|&&v| v).count();
    if started == 0 {
        return None;
    }
    let mut inside = start.clone();
    // With nothing around it there is nothing to compare the object with.
    if started < w * h {
        grab(&image, w, h, &known, &mut inside);
        drop_specks(&mut inside, w, h);
        // The colours were of no help if almost everything is gone: keep what the user drew.
        if inside.iter().filter(|&&v| v).count() * 20 < started {
            inside = start;
        }
    }
    let small: Vec<f32> = inside.iter().map(|&v| v as u8 as f32).collect();
    let mut mask = vec![0f32; area.w * area.h];
    for y in 0..area.h {
        for x in 0..area.w {
            mask[y * area.w + x] = sample(&small, w, h, x, y, area.w, area.h);
        }
    }
    let grey: Vec<f32> = (0..area.w * area.h)
        .map(|i| {
            let c = rgb(pixels[(area.y + i / area.w) * width + area.x + i % area.w]);
            (0.299 * c[0] + 0.587 * c[1] + 0.114 * c[2]) / 255.0
        })
        .collect();
    let fitted = guided(&grey, &mask, area.w, area.h, (shrink * 2.0).ceil().max(2.0) as usize);
    let mut out = vec![0u8; width * height];
    for (i, value) in fitted.iter().enumerate() {
        // The filter leaves a faint haze on both sides of the edge.
        let t = ((value - 0.2) / 0.6).clamp(0.0, 1.0);
        out[(area.y + i / area.w) * width + area.x + i % area.w] = (t * t * (3.0 - 2.0 * t) * 255.0).round() as u8;
    }
    Some(out)
}

fn rgb(pixel: i32) -> Rgb {
    [(pixel >> 16 & 255) as f32, (pixel >> 8 & 255) as f32, (pixel & 255) as f32]
}

fn cell(at: usize, count: usize, size: usize) -> (usize, usize) {
    let from = at * size / count;
    (from, ((at + 1) * size / count).clamp(from + 1, size))
}

/// The value between the four nearest cells of a small grid stretched over `w` x `h`.
fn sample(grid: &[f32], gw: usize, gh: usize, x: usize, y: usize, w: usize, h: usize) -> f32 {
    let split = |at: usize, size: usize, cells: usize| {
        let v = ((at as f32 + 0.5) * cells as f32 / size as f32 - 0.5).clamp(0.0, (cells - 1) as f32);
        (v as usize, (v as usize + 1).min(cells - 1), v.fract())
    };
    let (x0, x1, fx) = split(x, w, gw);
    let (y0, y1, fy) = split(y, h, gh);
    let row = |y: usize| grid[y * gw + x0] * (1.0 - fx) + grid[y * gw + x1] * fx;
    row(y0) * (1.0 - fy) + row(y1) * fy
}

/// The part of the photo worth looking at: the object with some of its surroundings.
struct Area {
    x: usize,
    y: usize,
    w: usize,
    h: usize,
}

impl Area {
    fn around(hint: &[u8], width: usize, height: usize) -> Option<Area> {
        let (mut x0, mut y0, mut x1, mut y1) = (width, height, 0, 0);
        for (at, _) in hint.iter().enumerate().filter(|(_, &v)| v >= MAYBE_INSIDE) {
            let (x, y) = (at % width, at / width);
            (x0, x1) = (x0.min(x), x1.max(x + 1));
            (y0, y1) = (y0.min(y), y1.max(y + 1));
        }
        if x0 >= x1 {
            return None;
        }
        let room = ((x1 - x0).max(y1 - y0) / 6).max(4);
        let (x, y) = (x0.saturating_sub(room), y0.saturating_sub(room));
        Some(Area { x, y, w: (x1 + room).min(width) - x, h: (y1 + room).min(height) - y })
    }
}

/// The colours of one side: a few groups, each with its own mean and spread.
struct Colors {
    groups: Vec<Group>,
}

struct Group {
    mean: Rgb,
    inverse: [[f32; 3]; 3],
    /// The part of the cost that does not depend on the pixel.
    base: f32,
}

impl Group {
    fn cost(&self, c: &Rgb) -> f32 {
        let d = [c[0] - self.mean[0], c[1] - self.mean[1], c[2] - self.mean[2]];
        let m = &self.inverse;
        let spread: f32 = (0..3).map(|i| d[i] * (m[i][0] * d[0] + m[i][1] * d[1] + m[i][2] * d[2])).sum();
        self.base + spread / 2.0
    }
}

impl Colors {
    fn of(samples: &[Rgb], group_of: &[usize]) -> Colors {
        let mut groups = Vec::new();
        for k in 0..COLORS {
            let (mut n, mut mean, mut cov) = (0f64, [0f64; 3], [[0f64; 3]; 3]);
            let own = || samples.iter().zip(group_of).filter(|(_, &g)| g == k).map(|(c, _)| c);
            for c in own() {
                n += 1.0;
                (0..3).for_each(|i| mean[i] += c[i] as f64);
            }
            if n < 1.0 {
                continue;
            }
            mean = mean.map(|v| v / n);
            for c in own() {
                for i in 0..3 {
                    for j in 0..3 {
                        cov[i][j] += (c[i] as f64 - mean[i]) * (c[j] as f64 - mean[j]) / n;
                    }
                }
            }
            // An even colour would otherwise have no spread at all.
            (0..3).for_each(|i| cov[i][i] += 4.0);
            let (inverse, det) = invert(&cov);
            groups.push(Group {
                mean: mean.map(|v| v as f32),
                inverse,
                base: (-(n / samples.len() as f64).ln() + det.ln() / 2.0) as f32,
            });
        }
        Colors { groups }
    }

    /// k-means from evenly spread samples ordered by brightness, so the result is always the same.
    fn first(samples: &[Rgb]) -> Colors {
        let mut order: Vec<&Rgb> = samples.iter().collect();
        order.sort_by(|a, b| a.iter().sum::<f32>().total_cmp(&b.iter().sum::<f32>()));
        let mut centers: Vec<Rgb> = (0..COLORS).map(|k| *order[(2 * k + 1) * (order.len() - 1) / (2 * COLORS)]).collect();
        let mut group_of = vec![0usize; samples.len()];
        for _ in 0..8 {
            let mut sums = [([0f32; 3], 0f32); COLORS];
            for (c, group) in samples.iter().zip(&mut group_of) {
                *group = (0..COLORS).min_by(|&a, &b| distance(c, &centers[a]).total_cmp(&distance(c, &centers[b]))).unwrap();
                (0..3).for_each(|i| sums[*group].0[i] += c[i]);
                sums[*group].1 += 1.0;
            }
            for (center, (sum, n)) in centers.iter_mut().zip(sums) {
                if n > 0.0 {
                    *center = sum.map(|v| v / n);
                }
            }
        }
        Colors::of(samples, &group_of)
    }

    fn nearest(&self, c: &Rgb) -> usize {
        (0..self.groups.len()).min_by(|&a, &b| self.groups[a].cost(c).total_cmp(&self.groups[b].cost(c))).unwrap_or(0)
    }

    fn refit(&self, samples: &[Rgb]) -> Colors {
        let group_of: Vec<usize> = samples.iter().map(|c| self.nearest(c)).collect();
        Colors::of(samples, &group_of)
    }

    fn cost(&self, c: &Rgb) -> f32 {
        let costs = self.groups.iter().map(|g| g.cost(c));
        let best = costs.clone().fold(f32::INFINITY, f32::min);
        best - costs.map(|v| (best - v).exp()).sum::<f32>().ln()
    }
}

fn distance(a: &Rgb, b: &Rgb) -> f32 {
    (0..3).map(|i| (a[i] - b[i]) * (a[i] - b[i])).sum()
}

fn invert(m: &[[f64; 3]; 3]) -> ([[f32; 3]; 3], f64) {
    let minor = |r: usize, c: usize| {
        let (r1, r2, c1, c2) = ((r + 1) % 3, (r + 2) % 3, (c + 1) % 3, (c + 2) % 3);
        m[r1][c1] * m[r2][c2] - m[r1][c2] * m[r2][c1]
    };
    let det = (0..3).map(|c| m[0][c] * minor(0, c)).sum::<f64>().max(1e-9);
    let mut out = [[0f32; 3]; 3];
    for r in 0..3 {
        for c in 0..3 {
            out[c][r] = (minor(r, c) / det) as f32;
        }
    }
    (out, det)
}

/// Right, down, down-right, down-left, and the same directions backwards.
const STEPS: [(i32, i32); 8] = [(1, 0), (0, 1), (1, 1), (-1, 1), (-1, 0), (0, -1), (-1, -1), (1, -1)];

fn neighbour(at: usize, step: usize, w: usize, h: usize) -> Option<usize> {
    let x = (at % w) as i32 + STEPS[step].0;
    let y = (at / w) as i32 + STEPS[step].1;
    (x >= 0 && y >= 0 && x < w as i32 && y < h as i32).then(|| y as usize * w + x as usize)
}

fn grab(image: &[Rgb], w: usize, h: usize, known: &[u8], inside: &mut [bool]) {
    // Cutting between similar pixels costs more than along an edge.
    let mut links = vec![[0f32; 8]; image.len()];
    let (mut total, mut count) = (0f64, 0f64);
    for at in 0..image.len() {
        for step in 0..4 {
            if let Some(to) = neighbour(at, step, w, h) {
                total += distance(&image[at], &image[to]) as f64;
                count += 1.0;
            }
        }
    }
    let beta = (count / (2.0 * total.max(1.0))) as f32;
    for at in 0..image.len() {
        for step in 0..4 {
            if let Some(to) = neighbour(at, step, w, h) {
                let length = if step < 2 { 1.0 } else { std::f32::consts::SQRT_2 };
                let link = GAMMA / length * (-beta * distance(&image[at], &image[to])).exp();
                links[at][step] = link;
                links[to][step + 4] = link;
            }
        }
    }
    let side = |inside: &[bool], which: bool| -> Vec<Rgb> {
        image.iter().zip(inside).filter(|(_, &v)| v == which).map(|(c, _)| *c).collect()
    };
    let mut object = Colors::first(&side(inside, true));
    let mut around = Colors::first(&side(inside, false));
    for _ in 0..ROUNDS {
        // Positive: how much the pixel would rather be inside.
        let pull: Vec<f32> = image
            .iter()
            .zip(known)
            .map(|(c, &k)| match k {
                OUTSIDE => -1e6,
                INSIDE => 1e6,
                _ => (around.cost(c) - object.cost(c)).clamp(-1e3, 1e3),
            })
            .collect();
        let next = min_cut(pull, links.clone(), w, h);
        let same = next == *inside;
        inside.copy_from_slice(&next);
        let (own, other) = (side(inside, true), side(inside, false));
        if same || own.is_empty() || other.is_empty() {
            break;
        }
        object = object.refit(&own);
        around = around.refit(&other);
    }
}

/// Dinic's maximum flow on a grid; a pixel is inside if it can still be reached from the source afterwards.
fn min_cut(mut pull: Vec<f32>, mut links: Vec<[f32; 8]>, w: usize, h: usize) -> Vec<bool> {
    const LEAST: f32 = 1e-3;
    const FAR: u32 = u32::MAX;
    let n = pull.len();
    let next: Vec<[u32; 8]> =
        (0..n).map(|at| std::array::from_fn(|s| neighbour(at, s, w, h).map_or(FAR, |v| v as u32))).collect();
    let mut level = vec![FAR; n];
    let mut queue = VecDeque::new();
    let mut path: Vec<(usize, usize)> = Vec::new();
    loop {
        level.fill(FAR);
        queue.clear();
        for at in 0..n {
            if pull[at] > LEAST {
                level[at] = 0;
                queue.push_back(at);
            }
        }
        let mut reached = false;
        while let Some(at) = queue.pop_front() {
            reached |= pull[at] < -LEAST;
            for step in 0..8 {
                let to = next[at][step] as usize;
                if links[at][step] > LEAST && level[to] == FAR {
                    level[to] = level[at] + 1;
                    queue.push_back(to);
                }
            }
        }
        if !reached {
            return level.iter().map(|&l| l != FAR).collect();
        }
        let mut tried = vec![0u8; n];
        for source in 0..n {
            // Only the pixels that the search started from.
            while level[source] == 0 && pull[source] > LEAST {
                path.clear();
                let mut at = source;
                let found = loop {
                    if pull[at] < -LEAST {
                        break true;
                    }
                    let step = tried[at] as usize;
                    if step == 8 {
                        // A dead end: go back and take another way.
                        let Some((from, _)) = path.pop() else { break false };
                        tried[from] += 1;
                        at = from;
                    } else if links[at][step] > LEAST && level[next[at][step] as usize] == level[at] + 1 {
                        path.push((at, step));
                        at = next[at][step] as usize;
                    } else {
                        tried[at] += 1;
                    }
                };
                if !found {
                    break;
                }
                let flow = path.iter().map(|&(a, s)| links[a][s]).fold(pull[source].min(-pull[at]), f32::min);
                pull[source] -= flow;
                pull[at] += flow;
                for &(a, s) in &path {
                    links[a][s] -= flow;
                    links[next[a][s] as usize][(s + 4) % 8] += flow;
                }
            }
        }
    }
}

/// Removes crumbs around the object and small holes in it.
fn drop_specks(inside: &mut [bool], w: usize, h: usize) {
    for value in [true, false] {
        let mut seen = vec![false; inside.len()];
        let mut parts: Vec<Vec<usize>> = Vec::new();
        for start in 0..inside.len() {
            if seen[start] || inside[start] != value {
                continue;
            }
            seen[start] = true;
            let mut part = vec![start];
            let mut at = 0;
            while at < part.len() {
                for step in [0, 1, 4, 5] {
                    if let Some(to) = neighbour(part[at], step, w, h) {
                        if !seen[to] && inside[to] == value {
                            seen[to] = true;
                            part.push(to);
                        }
                    }
                }
                at += 1;
            }
            parts.push(part);
        }
        let limit = if value { parts.iter().map(Vec::len).max().unwrap_or(0) / 20 } else { inside.len() / 500 };
        for part in parts.iter().filter(|p| p.len() < limit) {
            part.iter().for_each(|&at| inside[at] = !value);
        }
    }
}

/// He et al.: a smooth version of `mask` whose edges follow those of `guide`.
fn guided(guide: &[f32], mask: &[f32], w: usize, h: usize, radius: usize) -> Vec<f32> {
    let product = |a: &[f32], b: &[f32]| -> Vec<f32> { a.iter().zip(b).map(|(x, y)| x * y).collect() };
    let mean = |v: Vec<f32>| box_mean(v, w, h, radius);
    let mean_guide = mean(guide.to_vec());
    let mean_mask = mean(mask.to_vec());
    let mean_both = mean(product(guide, mask));
    let mean_square = mean(product(guide, guide));
    let mut slope = vec![0f32; guide.len()];
    let mut shift = vec![0f32; guide.len()];
    for i in 0..guide.len() {
        slope[i] = (mean_both[i] - mean_guide[i] * mean_mask[i]) / (mean_square[i] - mean_guide[i] * mean_guide[i] + 1e-4);
        shift[i] = mean_mask[i] - slope[i] * mean_guide[i];
    }
    let (slope, shift) = (mean(slope), mean(shift));
    (0..guide.len()).map(|i| slope[i] * guide[i] + shift[i]).collect()
}

fn box_mean(mut values: Vec<f32>, w: usize, h: usize, radius: usize) -> Vec<f32> {
    let mut line = vec![0f64; w.max(h) + 1];
    let mut pass = |start: usize, step: usize, count: usize| {
        for i in 0..count {
            line[i + 1] = line[i] + values[start + i * step] as f64;
        }
        for i in 0..count {
            let (from, to) = (i.saturating_sub(radius), (i + radius + 1).min(count));
            values[start + i * step] = ((line[to] - line[from]) / (to - from) as f64) as f32;
        }
    };
    (0..h).for_each(|y| pass(y * w, 1, w));
    (0..w).for_each(|x| pass(x, w, h));
    values
}

#[cfg(test)]
mod tests {
    use super::*;

    /// A disc of two colours on a noisy background with a gradient. Returns the photo and the disc.
    fn scene(w: usize, h: usize) -> (Vec<i32>, Vec<bool>) {
        let mut seed = 7u32;
        let mut noise = || {
            seed = seed.wrapping_mul(1_664_525).wrapping_add(1_013_904_223);
            (seed >> 24) as i32 % 24
        };
        let disc: Vec<bool> = (0..w * h)
            .map(|i| {
                let (x, y) = ((i % w) as f32 - w as f32 / 2.0, (i / w) as f32 - h as f32 / 2.0);
                x.hypot(y) < h as f32 * 0.3
            })
            .collect();
        let pixels = (0..w * h)
            .map(|i| {
                let (r, g, b) = match (disc[i], i / w < h / 2) {
                    (true, true) => (190, 60, 40),
                    (true, false) => (220, 170, 60),
                    _ => (40 + (i % w * 60 / w) as i32, 90, 130),
                };
                (255 << 24) | ((r + noise()) << 16) | ((g + noise()) << 8) | (b + noise())
            })
            .collect();
        (pixels, disc)
    }

    fn overlap(mask: &[u8], truth: &[bool]) -> f32 {
        let both = mask.iter().zip(truth).filter(|(&m, &t)| m > 127 && t).count();
        let any = mask.iter().zip(truth).filter(|(&m, &t)| m > 127 || t).count();
        both as f32 / any as f32
    }

    #[test]
    fn follows_the_object_inside_a_rough_outline() {
        let (w, h) = (600, 450);
        let (pixels, disc) = scene(w, h);
        // A box around the disc, off to one side.
        let hint: Vec<u8> = (0..w * h)
            .map(|i| if (130..460).contains(&(i % w)) && (60..400).contains(&(i / w)) { MAYBE_INSIDE } else { OUTSIDE })
            .collect();
        let mask = cut_out(&pixels, w, h, &hint).unwrap();
        assert!(overlap(&mask, &disc) > 0.98, "{}", overlap(&mask, &disc));
    }

    #[test]
    fn keeps_the_outline_when_colours_do_not_help() {
        let (w, h) = (100, 80);
        let hint: Vec<u8> = (0..w * h).map(|i| if i % w > 30 && i % w < 70 { MAYBE_INSIDE } else { OUTSIDE }).collect();
        let mask = cut_out(&vec![0xFF808080u32 as i32; w * h], w, h, &hint).unwrap();
        assert!(mask[40 * w + 50] > 200);
        assert!(mask[40 * w + 5] < 50);
    }

    #[test]
    fn bad_input_is_refused() {
        assert!(cut_out(&[0; 4], 2, 2, &[OUTSIDE; 4]).is_none());
        assert!(cut_out(&[0; 4], 2, 2, &[INSIDE; 3]).is_none());
        assert!(cut_out(&[], 0, 0, &[]).is_none());
        assert_eq!(cut_out(&[-1; 4], 2, 2, &[INSIDE; 4]).unwrap(), [255; 4]);
    }

    #[test]
    #[ignore]
    fn bench_cut_out() {
        let (w, h) = (1536, 1152);
        let (pixels, disc) = scene(w, h);
        let hint: Vec<u8> = (0..w * h).map(|i| if (350..1250).contains(&(i % w)) && (150..1050).contains(&(i / w)) { MAYBE_INSIDE } else { OUTSIDE }).collect();
        let start = std::time::Instant::now();
        let mask = cut_out(&pixels, w, h, &hint).unwrap();
        println!("cut out, {w}x{h}: {:?}, overlap {}", start.elapsed(), overlap(&mask, &disc));
    }
}
