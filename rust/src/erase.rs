//! Removes things from a photo: the hole is covered with patches found elsewhere in the same photo,
//! first in a small copy, then in ever larger ones (after Wexler et al., with PatchMatch for the search).

/// What the mask says about a pixel.
pub const KEEP: u8 = 0;
/// Was removed before; it may be copied from, but stays as it is.
pub const DONE: u8 = 1;
pub const ERASE: u8 = 2;

/// Patches are 7 x 7 pixels.
const R: usize = 3;
/// The brush leaves a rim of the object, and saved photos blur it further.
const GROW: u8 = 4;
/// The hole is this deep in the smallest copy: about one patch across.
const DEEPEST: u8 = 4;
/// Added to the difference for every depth of the hole between a patch and its source.
const NEARNESS: u32 = 400;
/// How much it counts at the start whether a source has a colour from the edge of the hole.
const LIKENESS: u32 = 40;
const STARTS: u32 = 8;
const SMALLEST: usize = 14;

type Color = [u8; 4];

struct Level {
    w: usize,
    h: usize,
    color: Vec<Color>,
    /// Steps to the nearest known pixel, 0 for the known ones.
    depth: Vec<u8>,
    /// What is known counts more in a comparison than what was guessed.
    weight: Vec<u8>,
    hole: Vec<u32>,
    /// Pixels whose patch touches the hole, row by row.
    targets: Vec<u32>,
    /// Where the edge of the hole is, and its colours. While it is set, sources have to look like the edge nearby;
    /// otherwise dark even areas win, because they never contradict themselves.
    rim: Vec<(u32, Color)>,
    /// The depth of the hole, the measure for distances.
    reach: u32,
    /// Whether the whole patch around a pixel is known.
    usable: Vec<bool>,
    sources: Vec<u32>,
}

struct Match {
    from: Vec<u32>,
    cost: Vec<u32>,
}

/// Returns the photo without what `mask` marks, with opacity 255 where it was marked and falling to zero
/// around that; or nothing if there is too little left to copy from.
pub fn erase(pixels: &[i32], w: usize, h: usize, mask: &[u8]) -> Option<Vec<i32>> {
    let n = w * h;
    if n == 0 || pixels.len() != n || mask.len() != n || !mask.contains(&ERASE) {
        return None;
    }
    let near = distance(w, h, GROW, |i| mask[i] == ERASE);
    let done = distance(w, h, GROW, |i| mask[i] != KEEP);
    let hole: Vec<bool> = (0..n).map(|i| near[i] < GROW && mask[i] != DONE).collect();
    let color = pixels.iter().map(|&p| [(p >> 16) as u8, (p >> 8) as u8, p as u8, 0]).collect();
    let mut levels = vec![Level::new(w, h, color, &hole)];
    if levels[0].sources.is_empty() {
        return None;
    }
    loop {
        let last = levels.last().unwrap();
        let deepest = last.hole.iter().map(|&i| last.depth[i as usize]).max().unwrap_or(0);
        if (deepest <= DEEPEST && last.targets.len() <= 3000) || last.w.min(last.h) < SMALLEST * 2 {
            break;
        }
        let next = last.halved();
        if next.sources.len() < 40 {
            break;
        }
        levels.push(next);
    }

    let mut found: Option<(Match, usize)> = None;
    for at in (0..levels.len()).rev() {
        let level = &mut levels[at];
        let mut matches = match &found {
            None => level.best_start(),
            Some((coarse, width)) => {
                let matches = level.finer_matches(coarse, *width);
                level.vote(&matches, false);
                matches
            }
        };
        let rounds = match level.hole.len() {
            0..=20_000 => 8,
            20_001..=80_000 => 4,
            _ => 2,
        };
        for round in 0..rounds {
            level.search(&mut matches, round);
            level.vote(&matches, true);
        }
        found = Some((matches, level.w));
    }

    let color = &levels[0].color;
    Some(
        (0..n)
            .map(|i| {
                let [r, g, b, _] = color[i];
                let alpha = 255 - done[i] as i32 * 255 / GROW as i32;
                alpha << 24 | (r as i32) << 16 | (g as i32) << 8 | b as i32
            })
            .collect(),
    )
}

/// Steps (also diagonal ones) to the nearest pixel that fits, counted up to `limit`.
fn distance(w: usize, h: usize, limit: u8, fits: impl Fn(usize) -> bool) -> Vec<u8> {
    let mut far: Vec<u8> = (0..w * h).map(|i| if fits(i) { 0 } else { limit }).collect();
    for forward in [true, false] {
        for step in 0..w * h {
            let i = if forward { step } else { w * h - 1 - step };
            let (x, y) = (i % w, i / w);
            let mut best = far[i];
            let mut look = |ok: bool, j: usize| {
                if ok {
                    best = best.min(far[j].saturating_add(1));
                }
            };
            if forward {
                look(x > 0, i.wrapping_sub(1));
                look(y > 0, i.wrapping_sub(w));
                look(y > 0 && x > 0, i.wrapping_sub(w + 1));
                look(y > 0 && x + 1 < w, (i + 1).wrapping_sub(w));
            } else {
                look(x + 1 < w, i + 1);
                look(y + 1 < h, i + w);
                look(y + 1 < h && x + 1 < w, i + w + 1);
                look(y + 1 < h && x > 0, i + w - 1);
            }
            far[i] = best;
        }
    }
    far
}

/// Small and fast; the result only has to be the same every time.
struct Random(u32);

impl Random {
    fn below(&mut self, n: usize) -> usize {
        self.0 ^= self.0 << 13;
        self.0 ^= self.0 >> 17;
        self.0 ^= self.0 << 5;
        ((self.0 as u64 * n as u64) >> 32) as usize
    }
}

fn threads() -> usize {
    std::thread::available_parallelism().map_or(2, |n| n.get()).clamp(1, 4)
}

fn hole_depth(depth: &[u8], hole: &[bool]) -> u32 {
    (0..hole.len()).filter(|&i| hole[i]).map(|i| depth[i] as u32).max().unwrap_or(0).max(3)
}

impl Level {
    fn new(w: usize, h: usize, color: Vec<Color>, hole: &[bool]) -> Level {
        let depth = distance(w, h, 255, |i| !hole[i]);
        let near = distance(w, h, R as u8 + 1, |i| hole[i]);
        let index = |fits: &dyn Fn(usize) -> bool| (0..w * h).filter(|&i| fits(i)).map(|i| i as u32).collect::<Vec<_>>();
        let usable: Vec<bool> = (0..w * h)
            .map(|i| {
                let (x, y) = (i % w, i / w);
                near[i] > R as u8 && x >= R && y >= R && x + R < w && y + R < h
            })
            .collect();
        Level {
            w,
            h,
            color,
            hole: index(&|i| hole[i]),
            targets: index(&|i| near[i] <= R as u8),
            sources: index(&|i| usable[i]),
            rim: Vec::new(),
            reach: hole_depth(&depth, hole),
            weight: depth.iter().map(|&d| [6, 3, 2, 1][d.min(3) as usize]).collect(),
            depth,
            usable,
        }
    }

    /// Half the size. A pixel stays known only if all of it was.
    fn halved(&self) -> Level {
        let (w, h) = (self.w / 2, self.h / 2);
        let (mut color, mut hole) = (Vec::with_capacity(w * h), Vec::with_capacity(w * h));
        for y in 0..h {
            for x in 0..w {
                let i = y * 2 * self.w + x * 2;
                let four = [i, i + 1, i + self.w, i + self.w + 1];
                let mean = |c: usize| (four.iter().map(|&j| self.color[j][c] as u32).sum::<u32>() + 2) / 4;
                color.push([mean(0) as u8, mean(1) as u8, mean(2) as u8, 0]);
                hole.push(four.iter().any(|&j| self.depth[j] > 0));
            }
        }
        Level::new(w, h, color, &hole)
    }

    /// A first guess: from the edge inwards, each pixel is the mean of its neighbours that are ready.
    fn fill_smoothly(&mut self) {
        let mut order = self.hole.clone();
        order.sort_by_key(|&i| self.depth[i as usize]);
        let mut ready: Vec<bool> = self.depth.iter().map(|&d| d == 0).collect();
        for &i in &order {
            let (x, y) = (i as usize % self.w, i as usize / self.w);
            let (mut sum, mut count) = ([0u32; 3], 0);
            for v in y.saturating_sub(1)..(y + 2).min(self.h) {
                for u in x.saturating_sub(1)..(x + 2).min(self.w) {
                    let j = v * self.w + u;
                    if ready[j] {
                        (0..3).for_each(|c| sum[c] += self.color[j][c] as u32);
                        count += 1;
                    }
                }
            }
            if count > 0 {
                (0..3).for_each(|c| self.color[i as usize][c] = (sum[c] / count) as u8);
            }
            ready[i as usize] = true;
        }
    }

    /// Settles the smallest level. Where different things meet, the outcome depends on chance,
    /// so there are several attempts, and the one with the fewest contradictions wins.
    fn best_start(&mut self) -> Match {
        self.fill_smoothly();
        let blank = self.color.clone();
        let (w, h) = (self.w, self.h);
        let beside = |i: usize| (i % w > 0 && self.depth[i - 1] == 1) || (i % w + 1 < w && self.depth[i + 1] == 1)
            || (i >= w && self.depth[i - w] == 1) || (i + w < w * h && self.depth[i + w] == 1);
        self.rim = (0..w * h).filter(|&i| self.depth[i] == 0 && beside(i)).map(|i| (i as u32, blank[i])).collect();
        // A long wire has a long edge; a part of it tells as much.
        let every = self.rim.len() / 100 + 1;
        self.rim = std::mem::take(&mut self.rim).into_iter().step_by(every).collect();
        let mut best: Option<(u64, Match, Vec<Color>)> = None;
        for attempt in 0..STARTS {
            self.color.clone_from(&blank);
            let mut matches = self.random_matches(attempt);
            // The first guess of the colours has to be used well before it is painted over.
            (0..6).for_each(|round| self.search(&mut matches, round));
            for round in 0..16 {
                self.vote(&matches, true);
                self.search(&mut matches, round);
            }
            let badness = self.targets.iter().map(|&t| matches.cost[t as usize] as u64).sum();
            if best.as_ref().is_none_or(|b| badness < b.0) {
                best = Some((badness, matches, self.color.clone()));
            }
        }
        let (_, matches, color) = best.unwrap();
        self.color = color;
        self.rim.clear();
        matches
    }

    fn random_matches(&self, seed: u32) -> Match {
        let mut random = Random(0x9E37_79B9 ^ (seed * 7919));
        let mut from = vec![0; self.w * self.h];
        for &t in &self.targets {
            from[t as usize] = self.sources[random.below(self.sources.len())];
        }
        Match { from, cost: vec![0; self.w * self.h] }
    }

    /// Matches of the level half this size, `width` wide, carried over.
    fn finer_matches(&self, coarse: &Match, width: usize) -> Match {
        let mut random = Random(0x9E37_79B9);
        let height = coarse.from.len() / width;
        let mut from = vec![0; self.w * self.h];
        for &t in &self.targets {
            let (x, y) = (t as usize % self.w, t as usize / self.w);
            let source = coarse.from[(y / 2).min(height - 1) * width + (x / 2).min(width - 1)] as usize;
            let i = (source / width * 2 + y % 2) * self.w + source % width * 2 + x % 2;
            // A patch next to the coarse hole may reach into the fine one.
            from[t as usize] = if source > 0 && self.usable[i] { i as u32 } else { self.sources[random.below(self.sources.len())] };
        }
        Match { from, cost: vec![0; self.w * self.h] }
    }

    /// How different the patch around a target is from the one around a source; gives up beyond `limit`.
    #[inline]
    fn cost(&self, target: usize, source: usize, limit: u32) -> u32 {
        let (x, y) = (target % self.w, target / self.w);
        let (left, right) = (x.min(R), (self.w - 1 - x).min(R));
        let (up, down) = (y.min(R), (self.h - 1 - y).min(R));
        // What lies near usually belongs there: a source far away has to fit better.
        let away = (x.abs_diff(source % self.w) + y.abs_diff(source / self.w)) as u32;
        let mut sum = away * NEARNESS / self.reach;
        if !self.rim.is_empty() {
            let color = self.color[source];
            let strange = self.rim.iter().map(|&(i, rim)| {
                let far = (x.abs_diff(i as usize % self.w).pow(2) + y.abs_diff(i as usize / self.w).pow(2)) as u32;
                (0..3).map(|c| (color[c] as i32 - rim[c] as i32).pow(2) as u32).sum::<u32>() + far * 8000 / self.reach.pow(2)
            });
            sum += strange.min().unwrap_or(0) * LIKENESS;
        }
        for row in 0..=up + down {
            let a = target - up * self.w - left + row * self.w;
            let b = source - up * self.w - left + row * self.w;
            let length = left + right + 1;
            let pairs = self.color[a..a + length].iter().zip(&self.color[b..b + length]);
            for ((p, q), &weight) in pairs.zip(&self.weight[a..a + length]) {
                let mut difference = 0;
                for c in 0..4 {
                    let d = p[c] as i32 - q[c] as i32;
                    difference += d * d;
                }
                sum += difference as u32 * weight as u32;
            }
            if sum >= limit {
                return limit;
            }
        }
        sum
    }

    /// One round of looking for better matches: next to those of the neighbours, then at random.
    fn search(&self, matches: &mut Match, round: usize) {
        let parts = threads().min(self.targets.len() / 2000 + 1);
        let mut rest = (&mut matches.from[..], &mut matches.cost[..]);
        let (mut targets, mut offset) = (&self.targets[..], 0);
        std::thread::scope(|scope| {
            for part in 0..parts {
                // Every thread gets whole rows.
                let mut end = targets.len() / (parts - part);
                while end > 0 && end < targets.len() && targets[end] as usize / self.w == targets[end - 1] as usize / self.w {
                    end += 1;
                }
                let (own, later) = targets.split_at(end);
                targets = later;
                let Some(&last) = own.last() else { continue };
                let until = (last as usize / self.w + 1) * self.w - offset;
                let (from, from_rest) = std::mem::take(&mut rest.0).split_at_mut(until);
                let (cost, cost_rest) = std::mem::take(&mut rest.1).split_at_mut(until);
                rest = (from_rest, cost_rest);
                let start = offset;
                offset += until;
                let seed = 0x9E37_79B9u32 ^ (round as u32 * 7919 + part as u32 * 104_729 + 1);
                let mut work = move || self.search_rows(own, from, cost, start, Random(seed), round % 2 == 1);
                if parts == 1 {
                    work()
                } else {
                    scope.spawn(work);
                }
            }
        });
    }

    #[allow(clippy::too_many_arguments)]
    fn search_rows(
        &self,
        targets: &[u32],
        from: &mut [u32],
        cost: &mut [u32],
        start: usize,
        mut random: Random,
        backward: bool,
    ) {
        // The colours have changed since the last round.
        for &t in targets {
            let at = t as usize - start;
            cost[at] = self.cost(t as usize, from[at] as usize, u32::MAX);
        }
        let reach = if self.w * self.h < 100_000 { self.w.max(self.h) } else { 48 };
        for step in 0..targets.len() {
            let t = targets[if backward { targets.len() - 1 - step } else { step }] as usize;
            let at = t - start;
            let (mut best, mut least) = (from[at] as usize, cost[at]);
            for (stride, inside) in [
                (1, if backward { t % self.w + 1 < self.w } else { t % self.w > 0 }),
                (self.w, if backward { at + self.w < from.len() } else { at >= self.w }),
            ] {
                if !inside {
                    continue;
                }
                let neighbour = from[if backward { at + stride } else { at - stride }] as usize;
                // Zero is no source: the neighbour is not a target.
                if neighbour == 0 {
                    continue;
                }
                let candidate = if backward { neighbour - stride } else { neighbour + stride };
                if candidate != best && self.usable[candidate] {
                    let c = self.cost(t, candidate, least);
                    if c < least {
                        (best, least) = (candidate, c);
                    }
                }
            }
            let mut radius = reach;
            while radius >= 1 {
                let span = radius * 2 + 1;
                let x = (best % self.w + random.below(span)).wrapping_sub(radius);
                let y = (best / self.w + random.below(span)).wrapping_sub(radius);
                if x < self.w && y < self.h && self.usable[y * self.w + x] {
                    let c = self.cost(t, y * self.w + x, least);
                    if c < least {
                        (best, least) = (y * self.w + x, c);
                    }
                }
                radius /= 2;
            }
            from[at] = best as u32;
            cost[at] = least;
        }
    }

    /// Paints the hole: every pixel is agreed on by the patches that cover it.
    fn vote(&mut self, matches: &Match, weighted: bool) {
        // Patches that fit count more; what fits well is judged by the others.
        let spread = if weighted {
            let mut costs: Vec<u32> = self.targets.iter().map(|&t| matches.cost[t as usize]).collect();
            let at = costs.len() * 3 / 4;
            (*costs.select_nth_unstable(at).1 as f32).max(50.0)
        } else {
            1.0
        };
        let trust: Vec<f32> = (0..=255).map(|d| 0.8f32.powi(d).max(1e-6)).collect();
        let near_hole = |i: usize| matches.from[i] != 0;
        let level = &*self;
        let paint = |i: u32| -> Color {
            let i = i as usize;
            let (x, y) = (i % level.w, i / level.w);
            let (mut sum, mut total) = ([0f32; 3], 0f32);
            for v in y.saturating_sub(R)..(y + R + 1).min(level.h) {
                for u in x.saturating_sub(R)..(x + R + 1).min(level.w) {
                    let p = v * level.w + u;
                    if !near_hole(p) {
                        continue;
                    }
                    let from = matches.from[p] as usize + i - p;
                    let fit = if weighted { (-(matches.cost[p] as f32) / spread * 2.0).exp().max(1e-6) } else { 1.0 };
                    let weight = fit * trust[level.depth[p] as usize];
                    let color = level.color[from];
                    (0..3).for_each(|c| sum[c] += weight * color[c] as f32);
                    total += weight;
                }
            }
            [0, 1, 2, 3].map(|c| if c < 3 { (sum[c] / total + 0.5) as u8 } else { 0 })
        };
        let size = (level.hole.len() / threads() + 1).max(2000);
        let painted: Vec<Vec<Color>> = std::thread::scope(|scope| {
            let parts: Vec<_> = level.hole.chunks(size).map(|part| scope.spawn(|| part.iter().map(|&i| paint(i)).collect())).collect();
            parts.into_iter().map(|part| part.join().unwrap()).collect()
        });
        for (i, color) in self.hole.iter().zip(painted.into_iter().flatten()) {
            self.color[*i as usize] = color;
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn rgb(p: i32) -> [i32; 3] {
        [p >> 16 & 255, p >> 8 & 255, p & 255]
    }

    /// Slanted stripes, and a red blob on them.
    fn stripes(w: usize, h: usize) -> (Vec<i32>, Vec<i32>, Vec<u8>) {
        let clean: Vec<i32> = (0..w * h)
            .map(|i| if (i % w + i / w / 2) / 8 % 2 == 0 { 0xFFE0D0B0u32 as i32 } else { 0xFF405060u32 as i32 })
            .collect();
        let blob = |i: usize| ((i % w) as f32 - w as f32 / 2.0).hypot((i / w) as f32 - h as f32 / 2.0) < h as f32 / 6.0;
        let dirty = (0..w * h).map(|i| if blob(i) { 0xFFFF0000u32 as i32 } else { clean[i] }).collect();
        let mask = (0..w * h).map(|i| if blob(i) { ERASE } else { KEEP }).collect();
        (clean, dirty, mask)
    }

    #[test]
    fn a_pattern_goes_on_through_the_hole() {
        let (w, h) = (240, 200);
        let (clean, dirty, mask) = stripes(w, h);
        let result = erase(&dirty, w, h, &mask).unwrap();
        let hole: Vec<usize> = (0..w * h).filter(|&i| mask[i] == ERASE).collect();
        let error: i32 = hole.iter().map(|&i| (0..3).map(|c| (rgb(result[i])[c] - rgb(clean[i])[c]).abs()).sum::<i32>() / 3).sum();
        assert!(error / (hole.len() as i32) < 12, "{}", error / hole.len() as i32);
        // Only the hole and a thin rim belong to the result.
        assert!(hole.iter().all(|&i| result[i] >> 24 & 255 == 255));
        assert_eq!(result[0] >> 24 & 255, 0);
        assert_eq!(result[0] & 0xFFFFFF, dirty[0] & 0xFFFFFF);
    }

    #[test]
    fn what_was_done_before_stays() {
        let (w, h) = (120, 100);
        let (_, dirty, mut mask) = stripes(w, h);
        for i in 0..w * h {
            if mask[i] == ERASE && i % w < w / 2 {
                mask[i] = DONE;
            }
        }
        let result = erase(&dirty, w, h, &mask).unwrap();
        assert!((0..w * h).filter(|&i| mask[i] == DONE).all(|i| result[i] == dirty[i]));
    }

    #[test]
    fn holes_at_the_edge_and_thin_lines_work() {
        let (w, h) = (90, 70);
        for shape in [|i: usize| i % 90 < 20 && i / 90 < 25, |i: usize| i / 90 == 30, |i: usize| i % 90 == 89] {
            let mask: Vec<u8> = (0..w * h).map(|i| if shape(i) { ERASE } else { KEEP }).collect();
            let photo: Vec<i32> = (0..w * h).map(|i| if shape(i) { -1 } else { 0xFF206040u32 as i32 }).collect();
            let result = erase(&photo, w, h, &mask).unwrap();
            assert!(result.iter().all(|&p| p & 0xFFFFFF == 0x206040));
        }
    }

    #[test]
    fn bad_input_is_refused() {
        assert!(erase(&[], 0, 0, &[]).is_none());
        assert!(erase(&[0; 4], 2, 2, &[ERASE; 3]).is_none());
        assert!(erase(&[0; 100], 10, 10, &[KEEP; 100]).is_none());
        assert!(erase(&[0; 100], 10, 10, &[ERASE; 100]).is_none());
        assert!(erase(&[0; 4], 2, 2, &[ERASE, 0, 0, 0]).is_none());
    }

    /// ERASE_DIR=folder with name.ppm and name.pgm (white is erased) cargo test --release try_erase -- --ignored --nocapture
    #[test]
    #[ignore]
    fn try_erase_on_photos() {
        let Ok(dir) = std::env::var("ERASE_DIR") else { return };
        let read = |path: &std::path::Path, channels: usize| {
            let data = std::fs::read(path).unwrap();
            let header: Vec<usize> = String::from_utf8_lossy(&data[2..40]).split_whitespace().take(3).map(|v| v.parse().unwrap()).collect();
            (header[0], header[1], data[data.len() - header[0] * header[1] * channels..].to_vec())
        };
        for entry in std::fs::read_dir(dir).unwrap() {
            let path = entry.unwrap().path();
            if path.extension().is_none_or(|e| e != "pgm") {
                continue;
            }
            let (w, h, mask) = read(&path, 1);
            let (_, _, data) = read(&path.with_extension("ppm"), 3);
            let pixels: Vec<i32> = data.chunks(3).map(|p| (p[0] as i32) << 16 | (p[1] as i32) << 8 | p[2] as i32).collect();
            let mask: Vec<u8> = mask.iter().map(|&m| if m > 127 { ERASE } else { KEEP }).collect();
            let start = std::time::Instant::now();
            let result = erase(&pixels, w, h, &mask).unwrap();
            println!("{path:?} {w}x{h}, hole {}: {:?}", mask.iter().filter(|&&m| m > 0).count(), start.elapsed());
            let mut out = format!("P6\n{w} {h}\n255\n").into_bytes();
            out.extend(result.iter().flat_map(|&p| rgb(p).map(|v| v as u8)));
            std::fs::write(path.with_extension("out.ppm"), out).unwrap();
        }
    }
}
