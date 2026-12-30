//! Finds copies of the same picture and photos of one moment, by small fingerprints of how they look.

use crate::catalog::{is_screenshot, is_tiny, MediaItem};
use serde::{Deserialize, Serialize};
use std::cmp::Ordering;
use std::collections::HashMap;

/// The fingerprint of a file, valid while its `mtime` and `size` stay the same.
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Look {
    pub mtime: i64,
    pub size: u64,
    /// 256 bits in hex: where the picture gets brighter from left to right. Empty for an unreadable file.
    pub hash: String,
    /// The mean colours of 4 x 4 fields, in hex.
    pub tones: String,
    /// Only comparable between photos of the same thing.
    pub sharp: f32,
}

/// Bits of 256 and steps of 256 that saving the same picture anew may change.
const COPY_BITS: u32 = 12;
const COPY_TONE: f32 = 5.0;
/// The same for two shots of one scene, taken soon after each other.
const SERIES_BITS: u32 = 72;
const SERIES_TONE: f32 = 20.0;
const SERIES_GAP_MS: i64 = 60_000;
/// A shot is compared with this many before it.
const SERIES_BACK: usize = 6;

struct Print<'a> {
    item: &'a MediaItem,
    bits: [u64; 4],
    tones: [u8; 48],
    brightness: u32,
    sharp: f32,
}

impl<'a> Print<'a> {
    fn new(item: &'a MediaItem) -> Option<Self> {
        let look = item.look.as_ref().filter(|l| l.mtime == item.mtime && l.size == item.size)?;
        if look.hash.len() != 64 || look.tones.len() != 96 || !look.hash.is_ascii() || !look.tones.is_ascii() {
            return None;
        }
        let (mut bits, mut tones) = ([0; 4], [0; 48]);
        for (i, part) in bits.iter_mut().enumerate() {
            *part = u64::from_str_radix(&look.hash[i * 16..i * 16 + 16], 16).ok()?;
        }
        for (i, part) in tones.iter_mut().enumerate() {
            *part = u8::from_str_radix(&look.tones[i * 2..i * 2 + 2], 16).ok()?;
        }
        let brightness = tones.iter().map(|&t| t as u32).sum();
        Some(Print { item, bits, tones, brightness, sharp: look.sharp })
    }

    fn near(&self, other: &Print, bits: u32, tone: f32) -> bool {
        self.bits.iter().zip(&other.bits).map(|(a, b)| (a ^ b).count_ones()).sum::<u32>() <= bits
            && self.tones.iter().zip(&other.tones).map(|(a, b)| a.abs_diff(*b) as u32).sum::<u32>() as f32 <= tone * 48.0
    }

    fn same_shape(&self, other: &Print) -> bool {
        let ratio = |i: &MediaItem| i.width.max(1) as f32 / i.height.max(1) as f32;
        (ratio(self.item) / ratio(other.item)).ln().abs() < 0.03
    }

    /// Two shots from a tripod look like copies, but somebody may have blinked.
    fn next_shot(&self, other: &Print) -> bool {
        let gap = (self.item.taken - other.item.taken).abs();
        self.area() == other.area() && gap > 0 && gap <= SERIES_GAP_MS
    }

    fn area(&self) -> i64 {
        self.item.width as i64 * self.item.height as i64
    }

    fn quality(&self, other: &Print) -> Ordering {
        // Slightly different sizes do not matter, a messenger's copy does.
        let larger = |a: &Print, b: &Print| a.area() * 10 > b.area() * 11;
        let size = larger(self, other).cmp(&larger(other, self));
        (self.item.favorite.cmp(&other.item.favorite))
            .then(size)
            .then(self.sharp.total_cmp(&other.sharp))
            .then(self.item.size.cmp(&other.item.size))
            .then(other.item.id.cmp(&self.item.id))
    }
}

#[derive(Debug)]
pub struct Group<'a> {
    /// The best one goes first, the rest by date.
    pub items: Vec<&'a MediaItem>,
    /// All of them are the same picture.
    pub copies: bool,
}

pub fn wanted(item: &MediaItem) -> bool {
    item.kind == "image" && !item.trashed && !item.hidden && !is_tiny(item) && !is_edited(item)
}

/// Somebody's work is never offered for removal, however little it differs from the original.
fn is_edited(item: &MediaItem) -> bool {
    item.name.contains("_edit") || item.name.starts_with("collage_")
}

fn root(parent: &mut [usize], mut i: usize) -> usize {
    while parent[i] != i {
        parent[i] = parent[parent[i]];
        i = parent[i];
    }
    i
}

/// Groups of two and more, the newest first.
pub fn groups<'a>(items: impl Iterator<Item = &'a MediaItem>) -> Vec<Group<'a>> {
    let mut prints: Vec<Print> = items.filter(|i| wanted(i)).filter_map(Print::new).collect();
    prints.sort_by_key(|p| p.brightness);
    let mut copy_of: Vec<usize> = (0..prints.len()).collect();
    for a in 0..prints.len() {
        for b in a + 1..prints.len() {
            // Sorted by brightness, so everything further on differs even more.
            if (prints[b].brightness - prints[a].brightness) as f32 > COPY_TONE * 48.0 {
                break;
            }
            if prints[a].near(&prints[b], COPY_BITS, COPY_TONE) && prints[a].same_shape(&prints[b]) && !prints[a].next_shot(&prints[b]) {
                let (a, b) = (root(&mut copy_of, a), root(&mut copy_of, b));
                copy_of[a] = b;
            }
        }
    }
    let mut together = copy_of.clone();
    let mut shots: Vec<usize> =
        (0..prints.len()).filter(|&i| !is_screenshot(prints[i].item)).collect();
    shots.sort_by_key(|&i| prints[i].item.taken);
    for (at, &a) in shots.iter().enumerate() {
        for &b in shots[..at].iter().rev().take(SERIES_BACK) {
            if prints[a].item.taken - prints[b].item.taken > SERIES_GAP_MS {
                break;
            }
            if prints[a].near(&prints[b], SERIES_BITS, SERIES_TONE) {
                let (a, b) = (root(&mut together, a), root(&mut together, b));
                together[a] = b;
            }
        }
    }

    let mut members: HashMap<usize, Vec<usize>> = HashMap::new();
    for i in 0..prints.len() {
        members.entry(root(&mut together, i)).or_default().push(i);
    }
    let mut groups: Vec<Group> = members
        .into_values()
        .filter(|m| m.len() > 1)
        .map(|mut m| {
            m.sort_by(|&a, &b| prints[b].item.taken.cmp(&prints[a].item.taken).then(prints[a].item.id.cmp(&prints[b].item.id)));
            let best = (1..m.len()).fold(0, |best, i| {
                if prints[m[i]].quality(&prints[m[best]]) == Ordering::Greater { i } else { best }
            });
            let first = m.remove(best);
            m.insert(0, first);
            let same = root(&mut copy_of, m[0]);
            let shots = m.iter().any(|&a| m.iter().any(|&b| prints[a].next_shot(&prints[b])));
            Group { copies: !shots && m.iter().all(|&i| root(&mut copy_of, i) == same), items: m.iter().map(|&i| prints[i].item).collect() }
        })
        .collect();
    let newest = |g: &Group| g.items.iter().map(|i| i.taken).max();
    groups.sort_by(|a, b| newest(b).cmp(&newest(a)).then(a.items[0].id.cmp(&b.items[0].id)));
    groups
}

#[cfg(test)]
mod tests {
    use super::*;

    fn photo(n: usize, taken: i64, bits: u64, tone: u8, size: i32, sharp: f32) -> MediaItem {
        let mut item: MediaItem = serde_json::from_value(serde_json::json!({
            "id": format!("image:{n}"), "path": format!("/{n}.jpg"), "name": format!("{n}.jpg"), "kind": "image",
            "taken": taken, "width": size, "height": size,
        }))
        .unwrap();
        let hash = format!("{bits:016x}{:016x}{:016x}{:016x}", 7u64.wrapping_mul(0x9E3779B97F4A7C15), 5, 9);
        item.look = Some(Look { mtime: 0, size: 0, hash, tones: format!("{tone:02x}").repeat(48), sharp });
        item
    }

    fn ids(group: &Group) -> Vec<String> {
        group.items.iter().map(|i| i.id.replace("image:", "")).collect()
    }

    #[test]
    fn copies_are_found_whenever_they_were_saved() {
        let day = 86_400_000;
        let items = [
            photo(1, 100 * day, 0, 100, 1000, 9.0),
            photo(2, 0, 0b111, 102, 4000, 1.0),
            photo(3, 50 * day, 0, 130, 1000, 1.0),
            photo(4, 50 * day, u64::MAX, 100, 1000, 1.0),
        ];
        let found = groups(items.iter());
        assert_eq!(found.len(), 1);
        assert!(found[0].copies);
        // The large one is better than the sharp one.
        assert_eq!(ids(&found[0]), ["2", "1"]);
    }

    #[test]
    fn a_series_needs_the_same_moment() {
        let items = [
            photo(1, 0, 0, 100, 1000, 1.0),
            photo(2, 40_000, (1 << 30) - 1, 104, 1000, 3.0),
            photo(3, 80_000, (1 << 60) - 1, 108, 1000, 2.0),
            photo(4, 900_000, (1 << 30) - 1, 112, 1000, 2.0),
        ];
        let found = groups(items.iter());
        assert_eq!(found.len(), 1);
        assert!(!found[0].copies);
        assert_eq!(ids(&found[0]), ["2", "3", "1"]);
    }

    #[test]
    fn shots_from_a_tripod_are_no_copies() {
        let items = [photo(1, 0, 0, 100, 1000, 1.0), photo(2, 2000, 0, 100, 1000, 1.0), photo(3, 2000, 0, 100, 500, 1.0)];
        assert!(!groups(items.iter())[0].copies);
        assert!(groups([&items[1], &items[2]].into_iter())[0].copies);
    }

    #[test]
    fn favourites_are_best_and_edits_stay_out() {
        let mut items = vec![photo(1, 0, 0, 100, 1000, 1.0), photo(2, 1000, 0xFFFFF, 100, 4000, 3.0), photo(3, 0, 0xFFFFF00, 100, 1000, 1.0)];
        items[0].favorite = true;
        items[2].name = "1_edit.jpg".into();
        assert_eq!(ids(&groups(items.iter())[0]), ["1", "2"]);
        items[1].hidden = true;
        assert!(groups(items.iter()).is_empty());
        // Even when the edit is so small that it looks like a copy.
        items[2].look = items[0].look.clone();
        assert!(groups(items.iter()).is_empty());
    }

    #[test]
    fn old_and_broken_fingerprints_do_not_count() {
        let mut items = vec![photo(1, 0, 0, 100, 1000, 1.0), photo(2, 0, 0, 100, 1000, 1.0)];
        items[1].mtime = 5;
        assert!(groups(items.iter()).is_empty());
        items[1].mtime = 0;
        items[1].look.as_mut().unwrap().hash.clear();
        assert!(groups(items.iter()).is_empty());
    }

    #[test]
    #[ignore]
    fn bench_similar() {
        let mut seed = 1u64;
        let items: Vec<MediaItem> = (0..20_000)
            .map(|n| {
                seed = seed.wrapping_mul(6_364_136_223_846_793_005).wrapping_add(1_442_695_040_888_963_407);
                photo(n, n as i64 * 20_000, seed, (seed >> 57) as u8 + 60, 1000, 1.0)
            })
            .collect();
        let start = std::time::Instant::now();
        println!("groups among 20k: {} in {:?}", groups(items.iter()).len(), start.elapsed());
    }
}
