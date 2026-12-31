//! Text in photos: finds the lines on the map of the detector, and makes what was read searchable.

use serde::{Deserialize, Serialize};
use std::cmp::Ordering;
use std::collections::VecDeque;

/// The text in a photo, valid while the `mtime` and `size` of the file stay the same.
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(from = "Saved")]
pub struct Words {
    pub mtime: i64,
    pub size: u64,
    pub text: String,
    /// The text as [`fold`] leaves it.
    #[serde(skip)]
    key: String,
}

#[derive(Deserialize)]
struct Saved {
    mtime: i64,
    size: u64,
    #[serde(default)]
    text: String,
}

impl From<Saved> for Words {
    fn from(saved: Saved) -> Self {
        let text = tidy(&saved.text);
        Words { mtime: saved.mtime, size: saved.size, key: fold(&text), text }
    }
}

impl Words {
    pub fn contains(&self, folded: &str) -> bool {
        self.key.contains(folded)
    }
}

/// Letters that look the same in capitals: Cyrillic, Latin, Greek.
const TWINS: [(char, char, char); 14] = [
    ('А', 'A', 'Α'),
    ('В', 'B', 'Β'),
    ('Е', 'E', 'Ε'),
    ('К', 'K', 'Κ'),
    ('М', 'M', 'Μ'),
    ('Н', 'H', 'Η'),
    ('О', 'O', 'Ο'),
    ('Р', 'P', 'Ρ'),
    ('С', 'C', 'Ϲ'),
    ('Т', 'T', 'Τ'),
    ('У', 'Y', 'Υ'),
    ('Х', 'X', 'Χ'),
    ('І', 'I', 'Ι'),
    ('З', '3', 'Ζ'),
];
/// The same for small letters.
const SMALL_TWINS: [(char, char, char); 8] =
    [('а', 'a', 'α'), ('е', 'e', 'ε'), ('о', 'o', 'ο'), ('р', 'p', 'ρ'), ('с', 'c', 'ϲ'), ('у', 'y', 'υ'), ('х', 'x', 'χ'), ('і', 'i', 'ι')];
/// Greek letters that only resemble a Cyrillic one.
const GREEK: [(char, char); 7] = [('Π', 'П'), ('π', 'п'), ('Γ', 'Г'), ('Φ', 'Ф'), ('φ', 'ф'), ('Λ', 'Л'), ('Δ', 'Д')];

fn twins() -> impl Iterator<Item = &'static (char, char, char)> {
    TWINS.iter().chain(&SMALL_TWINS)
}

/// Gives every word the letters of one alphabet: the reader takes a letter for its twin now and then.
pub fn tidy(text: &str) -> String {
    let (own, latin) = telling(text);
    text.split_inclusive(char::is_whitespace).map(|word| tidy_word(word, own.cmp(&latin))).collect()
}

fn cyrillic(c: char) -> bool {
    ('\u{400}'..='\u{4ff}').contains(&c)
}

/// Counts the letters that only the Cyrillic and only the Latin alphabet has.
fn telling(text: &str) -> (usize, usize) {
    let is_twin = |c: char| twins().any(|t| t.0 == c || t.1 == c);
    let count = |own: fn(char) -> bool| text.chars().filter(|&c| own(c) && !is_twin(c)).count();
    (count(cyrillic), count(|c| c.is_ascii_alphabetic()))
}

/// `text` tells whether Cyrillic prevails around the word: that decides about "TOM", which could be either.
fn tidy_word(word: &str, text: Ordering) -> String {
    // The reader knows no Greek texts, so these are always mistakes.
    let word: String = word
        .chars()
        .map(|c| {
            let twin = twins().find(|t| t.2 == c).map(|t| t.0);
            twin.or_else(|| GREEK.iter().find(|g| g.0 == c).map(|g| g.1)).unwrap_or(c)
        })
        .collect();
    let is_o = |c: char| matches!(c, 'O' | 'o' | 'О' | 'о');
    if word.contains(|c: char| c.is_ascii_digit()) && word.chars().all(|c| is_o(c) || !c.is_alphabetic()) {
        return word.replace(is_o, "0");
    }
    let (own, latin) = telling(&word);
    let any_cyrillic = word.chars().any(cyrillic);
    if if own + latin == 0 { text.is_gt() } else { any_cyrillic && own >= latin } {
        // Digits stay: "3" in a word may well be a number.
        word.chars().map(|c| twins().find(|t| t.1 == c && c.is_alphabetic()).map_or(c, |t| t.0)).collect()
    } else if any_cyrillic && own == 0 && (latin > 0 || text.is_lt()) {
        word.chars().map(|c| twins().find(|t| t.0 == c && t.1.is_alphabetic()).map_or(c, |t| t.1)).collect()
    } else {
        word
    }
}

/// Makes everything equal that a reader or a person typing may mix up.
pub fn fold(text: &str) -> String {
    text.chars()
        .flat_map(char::to_lowercase)
        .map(|c| match c {
            'а' => 'a',
            'в' => 'b',
            'с' => 'c',
            'е' | 'ё' => 'e',
            'н' => 'h',
            'к' => 'k',
            'м' => 'm',
            'о' | '0' => 'o',
            'р' => 'p',
            'т' => 't',
            'х' => 'x',
            'у' => 'y',
            'і' | 'ї' | '1' | 'l' | '|' => 'i',
            'з' => '3',
            'б' => '6',
            'ч' => '4',
            'й' => 'и',
            'щ' => 'ш',
            c if c.is_whitespace() => ' ',
            c => c,
        })
        .collect()
}

type Point = (f32, f32);

/// How sure the detector has to be of a pixel and of a whole line, and how much of a line it cuts off.
const PIXEL: f32 = 0.3;
const LINE: f32 = 0.6;
const CUT_OFF: f32 = 1.5;

/// The corners of a line of text: top left, top right, bottom right, bottom left.
#[derive(Clone, Debug)]
pub struct Line {
    pub corners: [Point; 4],
    /// Pieces with the same number stand side by side.
    pub row: usize,
}

/// Finds the lines on the detector's map of `w` x `h` chances, in reading order.
pub fn lines(map: &[f32], w: usize, h: usize) -> Vec<Line> {
    if w == 0 || h == 0 || map.len() != w * h {
        return Vec::new();
    }
    let mut seen = vec![false; map.len()];
    let mut found = Vec::new();
    let mut queue = VecDeque::new();
    for start in 0..map.len() {
        if seen[start] || map[start] <= PIXEL {
            continue;
        }
        seen[start] = true;
        queue.push_back(start);
        let (mut sum, mut count, mut edge) = (0f32, 0usize, Vec::new());
        while let Some(at) = queue.pop_front() {
            let (x, y) = (at % w, at / w);
            sum += map[at];
            count += 1;
            let mut inside = true;
            for ny in y.saturating_sub(1)..=(y + 1).min(h - 1) {
                for nx in x.saturating_sub(1)..=(x + 1).min(w - 1) {
                    let next = ny * w + nx;
                    if map[next] <= PIXEL {
                        inside = false;
                    } else if !seen[next] {
                        seen[next] = true;
                        queue.push_back(next);
                    }
                }
            }
            if !inside || x == 0 || y == 0 || x == w - 1 || y == h - 1 {
                edge.push((x as f32, y as f32));
            }
        }
        if sum / count as f32 >= LINE {
            found.extend(frame(edge));
        }
    }
    in_order(found)
}

/// The smallest rectangle around the points, made larger by what the detector leaves out.
fn frame(points: Vec<Point>) -> Option<[Point; 4]> {
    let hull = hull(points);
    let mut best: Option<(f32, [f32; 4], Point)> = None;
    for i in 0..hull.len() {
        let (a, b) = (hull[i], hull[(i + 1) % hull.len()]);
        let length = (b.0 - a.0).hypot(b.1 - a.1);
        if length == 0.0 {
            continue;
        }
        let u = ((b.0 - a.0) / length, (b.1 - a.1) / length);
        let mut span = [f32::MAX, f32::MIN, f32::MAX, f32::MIN];
        for p in &hull {
            let (along, across) = (p.0 * u.0 + p.1 * u.1, p.1 * u.0 - p.0 * u.1);
            span = [span[0].min(along), span[1].max(along), span[2].min(across), span[3].max(across)];
        }
        let area = (span[1] - span[0]) * (span[3] - span[2]);
        if best.as_ref().is_none_or(|b| area < b.0) {
            best = Some((area, span, u));
        }
    }
    let (_, [left, right, top, bottom], u) = best?;
    let (a, b) = (right - left, bottom - top);
    if a.min(b) < 3.0 {
        return None;
    }
    let grow = a * b * CUT_OFF / (2.0 * (a + b));
    let at = |along: f32, across: f32| (along * u.0 - across * u.1, along * u.1 + across * u.0);
    let (left, right, top, bottom) = (left - grow, right + grow, top - grow, bottom + grow);
    let corners = [at(left, top), at(right, top), at(right, bottom), at(left, bottom)];
    // They go round clockwise; begin with the one at the top left.
    let first = (0..4).min_by(|&i, &j| (corners[i].0 + corners[i].1).total_cmp(&(corners[j].0 + corners[j].1)))?;
    Some(std::array::from_fn(|i| corners[(first + i) % 4]))
}

fn hull(mut points: Vec<Point>) -> Vec<Point> {
    points.sort_by(|a, b| a.0.total_cmp(&b.0).then(a.1.total_cmp(&b.1)));
    points.dedup();
    if points.len() < 3 {
        return points;
    }
    let half = |points: &mut dyn Iterator<Item = &Point>| {
        let mut out: Vec<Point> = Vec::new();
        for &p in points {
            while let [.., a, b] = out[..] {
                if (b.0 - a.0) * (p.1 - a.1) - (b.1 - a.1) * (p.0 - a.0) > 0.0 {
                    break;
                }
                out.pop();
            }
            out.push(p);
        }
        out.pop();
        out
    };
    let mut out = half(&mut points.iter());
    out.extend(half(&mut points.iter().rev()));
    out
}

/// Rows from top to bottom, each from left to right.
fn in_order(mut found: Vec<[Point; 4]>) -> Vec<Line> {
    let middle = |c: &[Point; 4]| c.iter().map(|p| p.1).sum::<f32>() / 4.0;
    let height = |c: &[Point; 4]| (c[3].0 - c[0].0).hypot(c[3].1 - c[0].1);
    found.sort_by(|a, b| middle(a).total_cmp(&middle(b)));
    let mut rows: Vec<Vec<[Point; 4]>> = Vec::new();
    for line in found {
        // Compared at the edges that face each other, as a page may be photographed at an angle.
        let beside = |row: &Vec<[Point; 4]>| {
            row.iter().any(|other| {
                let (a, b) = if other[0].0 <= line[0].0 { (other, &line) } else { (&line, other) };
                let apart = ((a[1].1 + a[2].1) - (b[0].1 + b[3].1)).abs() / 2.0;
                b[0].0 > (a[0].0 + a[1].0) / 2.0 && apart < height(a).min(height(b)) * 0.5
            })
        };
        match rows.iter().rposition(beside) {
            Some(row) => rows[row].push(line),
            None => rows.push(vec![line]),
        }
    }
    let mut out = Vec::new();
    for (row, mut pieces) in rows.into_iter().enumerate() {
        pieces.sort_by(|a, b| a[0].0.total_cmp(&b[0].0));
        out.extend(pieces.into_iter().map(|corners| Line { corners, row }));
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    fn words(text: &str) -> Words {
        serde_json::from_value(serde_json::json!({"mtime": 1, "size": 2, "text": text})).unwrap()
    }

    #[test]
    fn words_get_one_alphabet() {
        // Greek capitals, Latin twins within a Cyrillic word, Cyrillic ones within a Latin word.
        assert_eq!(words("ΑΠТΕΚΑ").text, "АПТЕКА");
        assert_eq!(words("МАТЕМAТИЧЕСКИХ\nнаук").text, "МАТЕМАТИЧЕСКИХ\nнаук");
        assert_eq!(words("Sunflоwer 2024").text, "Sunflower 2024");
        assert_eq!(words("HA TOM CAMOM MECTE, где").text, "НА ТОМ САМОМ МЕСТЕ, где");
        assert_eq!(words("2OО,5О р. О").text, "200,50 р. О");
        assert_eq!(words("TOM and Bob, 33 PCE").text, "TOM and Bob, 33 PCE");
    }

    #[test]
    fn a_search_forgives_look_alikes() {
        let read = words("Пятёрочка\nСЫР РОССИЙСКИЙ 2OO г\nMHH 78257");
        for query in ["пятерочка", "Сыр российский", "200", "78257", "сырроссийский"] {
            assert_eq!(read.contains(&fold(query)), query != "сырроссийский", "{query}");
        }
        assert!(!read.contains(&fold("молоко")));
    }

    #[test]
    fn saved_words_come_back_the_same() {
        let read = words("Код 45К2718");
        let json = serde_json::to_string(&read).unwrap();
        assert!(!json.contains("key"));
        assert_eq!(serde_json::from_str::<Words>(&json).unwrap(), read);
    }

    fn paint(map: &mut [f32], w: usize, center: Point, size: Point, turn: f32) {
        for (i, v) in map.iter_mut().enumerate() {
            let (x, y) = ((i % w) as f32 - center.0, (i / w) as f32 - center.1);
            let (along, across) = (x * turn.cos() + y * turn.sin(), y * turn.cos() - x * turn.sin());
            if along.abs() <= size.0 / 2.0 && across.abs() <= size.1 / 2.0 {
                *v = 0.9;
            }
        }
    }

    #[test]
    fn lines_are_found_in_reading_order() {
        let (w, h) = (300, 200);
        let mut map = vec![0.0; w * h];
        paint(&mut map, w, (230.0, 52.0), (60.0, 10.0), 0.0);
        paint(&mut map, w, (80.0, 50.0), (100.0, 10.0), 0.0);
        paint(&mut map, w, (150.0, 140.0), (200.0, 10.0), 0.2);
        // Too thin, and too doubtful.
        paint(&mut map, w, (50.0, 180.0), (40.0, 1.0), 0.0);
        map[10 * w + 5..10 * w + 60].fill(0.4);
        map[11 * w + 5..11 * w + 60].fill(0.4);
        let found = lines(&map, w, h);
        assert_eq!(found.iter().map(|l| l.row).collect::<Vec<_>>(), [0, 0, 1]);
        assert!(found[0].corners[0].0 < 40.0 && found[1].corners[0].0 > 180.0);
        let [a, b, _, d] = found[2].corners;
        let turn = (b.1 - a.1).atan2(b.0 - a.0);
        assert!((turn - 0.2).abs() < 0.02, "{turn}");
        let (long, high) = ((b.0 - a.0).hypot(b.1 - a.1), (d.0 - a.0).hypot(d.1 - a.1));
        // 200 x 10 and what the detector cuts off on every side.
        assert!((long - 214.0).abs() < 3.0 && (high - 24.0).abs() < 3.0, "{long} x {high}");
    }

    #[test]
    fn odd_maps_do_no_harm() {
        assert!(lines(&[], 0, 0).is_empty());
        assert!(lines(&[1.0; 4], 3, 3).is_empty());
        assert_eq!(lines(&[1.0; 400], 20, 20).len(), 1);
        assert!(lines(&[f32::NAN; 400], 20, 20).is_empty());
    }
}
