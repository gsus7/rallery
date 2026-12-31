//! In-memory media catalog ingested from MediaStore / filesystem scans.

use crate::similar::Look;
use crate::stories::distance_km;
use crate::words::{self, Words};
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::collections::{HashMap, HashSet};
use std::path::PathBuf;
use std::sync::atomic::{AtomicI64, Ordering};

const DAY_MS: i64 = 86_400_000;

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct MediaItem {
    pub id: String,
    #[serde(default)]
    pub media_id: i64,
    pub path: String,
    #[serde(default)]
    pub uri: String,
    pub name: String,
    #[serde(default)]
    pub mime: String,
    pub kind: String,
    #[serde(default)]
    pub size: u64,
    #[serde(default)]
    pub mtime: i64,
    #[serde(default)]
    pub taken: i64,
    #[serde(default)]
    pub width: i32,
    #[serde(default)]
    pub height: i32,
    #[serde(default)]
    pub duration_ms: i64,
    #[serde(default)]
    pub lat: Option<f64>,
    #[serde(default)]
    pub lon: Option<f64>,
    #[serde(default)]
    pub bucket: String,
    #[serde(default)]
    pub bucket_path: String,
    /// For music, as its tags say.
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub artist: String,
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub album: String,
    /// Its place in the album.
    #[serde(default, skip_serializing_if = "is_zero")]
    pub track: i64,
    #[serde(default)]
    pub favorite: bool,
    /// What the user has written about it.
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub caption: String,
    #[serde(default)]
    pub hidden: bool,
    #[serde(default)]
    pub trashed: bool,
    #[serde(default)]
    pub trash_path: String,
    #[serde(default)]
    pub original_path: String,
    /// When the file disappeared from scans, 0 while it is present.
    #[serde(default, skip_serializing_if = "is_zero")]
    pub missing_since: i64,
    /// Whether the system itself knows when this was taken; otherwise `taken` is only a guess.
    #[serde(default, skip_serializing_if = "std::ops::Not::not")]
    pub dated: bool,
    /// The time in the name of the file.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub named: Option<i64>,
    /// The time the user has set by hand; nothing else counts then.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub chosen: Option<i64>,
    /// `taken` comes from the shots before and after this one.
    #[serde(default, skip_serializing_if = "std::ops::Not::not")]
    pub inferred: bool,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub details: Option<Details>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub look: Option<Look>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub words: Option<Words>,
}

/// What was read from inside the file, valid while its `mtime` and `size` stay the same.
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Details {
    pub mtime: i64,
    pub size: u64,
    /// False if the system was hiding geotags at that time, so they are worth another try.
    pub with_place: bool,
    #[serde(default)]
    pub taken: Option<i64>,
    #[serde(default)]
    pub lat: Option<f64>,
    #[serde(default)]
    pub lon: Option<f64>,
}

impl MediaItem {
    /// Fills the gaps left by the system with what the file says.
    pub fn apply_details(&mut self) {
        if std::mem::take(&mut self.inferred) {
            self.taken = self.mtime;
        }
        if self.clock_was_reset(self.taken) {
            self.taken = self.mtime;
        }
        let told = self.told();
        // The system sometimes takes the day a file was copied or received for the day of the photo.
        let wrong = |time: &i64| (time - self.taken).abs() > DAY_MS;
        if let Some(time) = told {
            if !self.dated || wrong(&time) {
                self.taken = time;
            }
        } else if let Some(time) = self.named.filter(|t| self.dated && self.taken_is_mtime() && wrong(t)) {
            self.taken = time;
        }
        if let Some(time) = self.chosen {
            self.taken = time;
        }
        let Some(details) = &self.details else { return };
        if self.lat.is_none() || self.lon.is_none() {
            (self.lat, self.lon) = (details.lat, details.lon);
        }
    }

    /// What the file itself says about its time.
    fn told(&self) -> Option<i64> {
        self.details.as_ref().and_then(|d| d.taken).filter(|t| !self.clock_was_reset(*t))
    }

    /// A GoPro with an empty battery starts again on the first of January, 2016 or earlier.
    fn clock_was_reset(&self, time: i64) -> bool {
        let name = self.name.to_lowercase();
        let digits = ["gopr", "gh", "gx", "gs", "gp"].iter().find_map(|mark| name.strip_prefix(mark));
        digits.is_some_and(|rest| rest.len() > 4 && rest.as_bytes()[..4].iter().all(u8::is_ascii_digit))
            && matches!(ymd(time), (2012..=2016, 1, 1))
            && self.mtime - time > 30 * DAY_MS
    }

    fn taken_is_mtime(&self) -> bool {
        (self.taken - self.mtime).abs() < 2000
    }

    /// Whether `taken` is known to be the day of the photo, and not of its copying, saving or sending.
    pub fn knows_day(&self) -> bool {
        self.inferred || self.knows_day_itself()
    }

    fn knows_day_itself(&self) -> bool {
        self.chosen.is_some()
            || self.told().is_some()
            || (!is_received(self) && (self.named.is_some() || (self.dated && !self.inferred && !self.taken_is_mtime())))
    }

    /// Whether there is not even a guess at the day, only the time of the file.
    pub fn undated(&self) -> bool {
        !self.knows_day() && self.named.is_none()
    }

    pub fn needs_details(&self, with_place: bool) -> bool {
        if self.trashed || (self.kind != "image" && self.kind != "video") {
            return false;
        }
        match &self.details {
            Some(d) => d.mtime != self.mtime || d.size != self.size || (with_place && !d.with_place),
            None => true,
        }
    }
}

/// Shots further apart by number than this say nothing about those between them.
const LONGEST_RUN: u32 = 200;

/// Folder, beginning of the name and number of a file that a camera has numbered: DSC_0102.
fn shot_number(item: &MediaItem) -> Option<((&str, &str, usize), u32)> {
    let (folder, name) = item.path.rsplit_once('/')?;
    let stem = name.rsplit_once('.').map_or(name, |(stem, _)| stem);
    let start = stem.rfind(|c: char| !c.is_ascii_digit()).map_or(0, |i| i + stem[i..].chars().next().map_or(1, char::len_utf8));
    let digits = &stem[start..];
    (3..=6).contains(&digits.len()).then_some(())?;
    Some(((folder, &stem[..start], digits.len()), digits.parse().ok()?))
}

fn is_zero(value: &i64) -> bool {
    *value == 0
}

/// How long flags and faces of a vanished file are remembered.
const KEEP_MISSING_MS: i64 = 365 * 86_400_000;

#[derive(Clone, Debug, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Catalog {
    pub items: Vec<MediaItem>,
    /// Files absent from the last scan; never listed.
    #[serde(skip)]
    pub missing: Vec<MediaItem>,
    #[serde(skip)]
    pub index: HashMap<String, usize>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct IngestPayload {
    #[serde(default)]
    items: Vec<MediaItem>,
}

/// Rows that differ from the previous catalog after a scan.
#[derive(Default)]
pub struct Diff {
    pub changed: Vec<MediaItem>,
    pub removed: Vec<String>,
    /// Old id -> new id, applied all at once: ids may be swapped between files.
    pub renamed: HashMap<String, String>,
    pub forgotten: HashSet<String>,
}

pub fn parse_scan(json: &str) -> Result<Vec<MediaItem>, String> {
    serde_json::from_str::<IngestPayload>(json)
        .map(|p| p.items)
        .map_err(|e| format!("bad catalog json: {e}"))
}

impl Catalog {
    pub fn rebuild_index(&mut self) {
        self.index.clear();
        for (i, item) in self.items.iter().enumerate() {
            self.index.insert(item.id.clone(), i);
        }
    }

    pub fn get(&self, id: &str) -> Option<&MediaItem> {
        self.index.get(id).and_then(|&i| self.items.get(i))
    }

    pub fn get_mut(&mut self, id: &str) -> Option<&mut MediaItem> {
        let i = *self.index.get(id)?;
        self.items.get_mut(i)
    }

    /// Merges a scan. A file is recognised by its path first, because MediaStore ids change after a
    /// restore and may be reused for other files. Files that vanished (say, with an SD card) are
    /// kept aside in `missing`, so their flags and faces return together with them.
    pub fn ingest(&mut self, scanned: Vec<MediaItem>, now: i64) -> Diff {
        let mut previous = std::mem::take(&mut self.items);
        let present = previous.len();
        previous.append(&mut self.missing);

        let mut by_path: HashMap<&str, usize> = HashMap::with_capacity(previous.len());
        let mut by_id: HashMap<&str, usize> = HashMap::with_capacity(previous.len());
        for (i, item) in previous.iter().enumerate() {
            by_path.entry(&item.path).or_insert(i);
            by_id.entry(&item.id).or_insert(i);
        }

        let mut seen = HashSet::with_capacity(scanned.len());
        let mut fresh = Vec::with_capacity(scanned.len());
        for mut item in scanned {
            if item.id.is_empty() {
                item.id = if item.media_id != 0 {
                    format!("{}:{}", item.kind, item.media_id)
                } else {
                    item.path.clone()
                };
            }
            if !seen.insert(item.id.clone()) {
                continue;
            }
            if item.taken <= 0 {
                item.taken = item.mtime;
            }
            if item.original_path.is_empty() {
                item.original_path = item.path.clone();
            }
            item.apply_details();
            fresh.push(item);
        }

        let mut claimed = vec![false; previous.len()];
        let mut matches: Vec<Option<usize>> = Vec::with_capacity(fresh.len());
        for item in &fresh {
            let found = by_path.get(item.path.as_str()).copied().filter(|&i| !claimed[i]);
            if let Some(i) = found {
                claimed[i] = true;
            }
            matches.push(found);
        }
        for (item, found) in fresh.iter().zip(&mut matches) {
            if found.is_some() {
                continue;
            }
            // Same id under another path: a rename or move, unless the id now means another file.
            *found = by_id.get(item.id.as_str()).copied().filter(|&i| {
                let prev = &previous[i];
                !claimed[i]
                    && if prev.trashed {
                        prev.original_path == item.path
                    } else {
                        prev.kind == item.kind && prev.size == item.size
                    }
            });
            if let Some(i) = *found {
                claimed[i] = true;
            }
        }

        let mut diff = Diff::default();
        for (mut item, found) in fresh.into_iter().zip(matches) {
            if let Some(i) = found {
                let prev = &previous[i];
                if prev.id != item.id {
                    diff.renamed.insert(prev.id.clone(), item.id.clone());
                }
                if prev.trashed {
                    item = MediaItem { id: item.id, ..prev.clone() };
                } else {
                    item.favorite = item.favorite || prev.favorite;
                    item.hidden = prev.hidden;
                    item.caption = prev.caption.clone();
                    item.chosen = prev.chosen;
                    item.details =
                        prev.details.clone().filter(|d| d.mtime == item.mtime && d.size == item.size);
                    item.look = prev.look.clone().filter(|l| l.mtime == item.mtime && l.size == item.size);
                    item.words = prev.words.clone().filter(|w| w.mtime == item.mtime && w.size == item.size);
                    item.apply_details();
                }
            }
            self.items.push(item);
        }
        for (i, prev) in previous.iter().enumerate().filter(|(i, _)| !claimed[*i]) {
            let mut kept = prev.clone();
            if !prev.trashed {
                if i < present || kept.missing_since == 0 {
                    kept.missing_since = now;
                }
                if now - kept.missing_since > KEEP_MISSING_MS {
                    diff.forgotten.insert(prev.id.clone());
                    continue;
                }
            }
            if seen.contains(&kept.id) {
                // The id was taken over by another file: free it.
                let mut n = 1;
                while !seen.insert(format!("{}~{n}", prev.id)) {
                    n += 1;
                }
                kept.id = format!("{}~{n}", prev.id);
                diff.renamed.insert(prev.id.clone(), kept.id.clone());
            } else {
                seen.insert(kept.id.clone());
            }
            if prev.trashed { &mut self.items } else { &mut self.missing }.push(kept);
        }

        self.rebuild_index();
        self.infer_days();
        let mut ids: HashSet<&str> = HashSet::with_capacity(previous.len());
        for item in self.items.iter().chain(&self.missing) {
            ids.insert(&item.id);
            if by_id.get(item.id.as_str()).map(|&i| &previous[i]) != Some(item) {
                diff.changed.push(item.clone());
            }
        }
        diff.removed = previous.iter().filter(|p| !ids.contains(p.id.as_str())).map(|p| p.id.clone()).collect();
        diff
    }

    /// Dates photos of an unknown day by their numbers, if the shots before and after are both from one day.
    /// Returns the ids of those that changed.
    pub fn infer_days(&mut self) -> Vec<String> {
        let shot = |i: &MediaItem| (i.kind == "image" || i.kind == "video") && !i.trashed && i.details.is_some();
        let lost = |i: &MediaItem| shot(i) && !i.knows_day_itself() && i.named.is_none();
        let series: HashSet<_> = self.items.iter().filter(|i| lost(i)).filter_map(|i| Some(shot_number(i)?.0)).collect();
        let mut runs: HashMap<_, Vec<(u32, usize)>> = HashMap::new();
        for (at, item) in self.items.iter().enumerate().filter(|(_, i)| shot(i)) {
            if let Some((key, number)) = shot_number(item).filter(|(key, _)| series.contains(key)) {
                runs.entry(key).or_default().push((number, at));
            }
        }
        let mut found: HashMap<usize, i64> = HashMap::new();
        for run in runs.values_mut() {
            run.sort_unstable();
            let known: Vec<(u32, i64)> =
                run.iter().filter(|(_, at)| self.items[*at].knows_day_itself()).map(|&(n, at)| (n, self.items[at].taken)).collect();
            for &(number, at) in run.iter().filter(|(_, at)| lost(&self.items[*at])) {
                let next = known.partition_point(|k| k.0 < number);
                let (Some(&(n0, t0)), Some(&(n1, t1))) = (next.checked_sub(1).and_then(|i| known.get(i)), known.get(next)) else { continue };
                if n1 > number && n1 - n0 <= LONGEST_RUN && t0 <= t1 && local_day(t0) == local_day(t1) {
                    found.insert(at, t0 + (t1 - t0) * (number - n0) as i64 / (n1 - n0) as i64);
                }
            }
        }
        let mut changed = Vec::new();
        for (at, item) in self.items.iter_mut().enumerate() {
            let before = (item.inferred, item.taken);
            if let Some(&time) = found.get(&at) {
                (item.inferred, item.taken) = (true, time);
            } else if item.inferred && !item.trashed {
                (item.inferred, item.taken) = (false, item.mtime);
            }
            if before != (item.inferred, item.taken) {
                changed.push(item.id.clone());
            }
        }
        changed
    }

    /// `towns` are the towns that the query may mean; photos taken there are found as well.
    pub fn visible<'a>(
        &'a self,
        kind: Option<&str>,
        query: &str,
        towns: &[TownQuery],
        include_hidden: bool,
    ) -> Vec<&'a MediaItem> {
        let q = query.trim().to_lowercase();
        let words: Vec<(&str, String)> = q.split_whitespace().map(|word| (word, words::fold(word))).collect();
        let mut out: Vec<&MediaItem> = self
            .items
            .iter()
            .filter(|item| !item.trashed)
            .filter(|item| include_hidden || !item.hidden)
            .filter(|item| kind.map(|k| item.kind == k).unwrap_or(true))
            .filter(|item| {
                if q.is_empty() {
                    return true;
                }
                has_text(item, &q) || is_told(item, &words) || shows_text(item, &words) || towns.iter().any(|t| t.matches(item))
            })
            .collect();
        out.sort_by(|a, b| b.taken.cmp(&a.taken).then(a.name.cmp(&b.name)));
        out
    }

    pub fn page(items: &[&MediaItem], offset: usize, limit: usize) -> Value {
        let total = items.len();
        let slice: Vec<Value> = items
            .iter()
            .skip(offset)
            .take(if limit == 0 { 200 } else { limit })
            .map(|item| item_json(item))
            .collect();
        json!({ "total": total, "offset": offset, "items": slice })
    }

    pub fn folders(&self, kind: &str) -> Value {
        let mut map: HashMap<String, FolderAcc> = HashMap::new();
        for item in &self.items {
            if item.trashed || item.hidden || item.kind != kind {
                continue;
            }
            let key = if item.bucket_path.is_empty() {
                parent_dir(&item.path)
            } else {
                item.bucket_path.clone()
            };
            let entry = map.entry(key.clone()).or_insert_with(|| FolderAcc {
                path: key,
                name: if item.bucket.is_empty() {
                    folder_name(&item.path)
                } else {
                    item.bucket.clone()
                },
                count: 0,
                cover_id: item.id.clone(),
                cover_path: item.path.clone(),
                latest: item.taken,
            });
            entry.count += 1;
            if item.taken >= entry.latest {
                entry.latest = item.taken;
                entry.cover_id = item.id.clone();
                entry.cover_path = item.path.clone();
                if !item.bucket.is_empty() {
                    entry.name = item.bucket.clone();
                }
            }
        }
        let mut folders: Vec<FolderAcc> = map.into_values().collect();
        folders.sort_by(|a, b| b.latest.cmp(&a.latest).then(a.name.cmp(&b.name)));
        json!({
            "folders": folders.iter().map(|f| json!({
                "path": f.path,
                "name": f.name,
                "count": f.count,
                "coverId": f.cover_id,
                "coverPath": f.cover_path,
            })).collect::<Vec<_>>()
        })
    }

    pub fn folder_items(&self, bucket_path: &str, kind: &str) -> Vec<&MediaItem> {
        let mut out: Vec<&MediaItem> = self
            .items
            .iter()
            .filter(|item| !item.trashed && !item.hidden && item.kind == kind)
            .filter(|item| {
                let key = if item.bucket_path.is_empty() {
                    parent_dir(&item.path)
                } else {
                    item.bucket_path.clone()
                };
                key == bucket_path
            })
            .collect();
        out.sort_by(|a, b| b.taken.cmp(&a.taken).then(a.name.cmp(&b.name)));
        out
    }

    pub fn trash_list(&self) -> Value {
        let mut items: Vec<&MediaItem> = self.items.iter().filter(|i| i.trashed).collect();
        items.sort_by(|a, b| b.mtime.cmp(&a.mtime));
        json!({
            "items": items.iter().map(|i| item_json(i)).collect::<Vec<_>>(),
            "count": items.len(),
            "bytes": items.iter().map(|i| i.size).sum::<u64>(),
        })
    }

}

struct FolderAcc {
    path: String,
    name: String,
    count: usize,
    cover_id: String,
    cover_path: String,
    latest: i64,
}

/// Default values are omitted: the Kotlin side fills them in, and long lists get much smaller.
pub fn item_json(item: &MediaItem) -> Value {
    let mut out = json!({
        "id": item.id,
        "path": item.path,
        "name": item.name,
        "mime": item.mime,
        "kind": item.kind,
        "size": item.size,
        "mtime": item.mtime,
        "taken": item.taken,
        "bucket": item.bucket,
        "bucketPath": item.bucket_path,
    });
    let map = out.as_object_mut().unwrap();
    let mut put = |key: &str, present: bool, value: Value| {
        if present {
            map.insert(key.into(), value);
        }
    };
    put("mediaId", item.media_id != 0, item.media_id.into());
    put("uri", !item.uri.is_empty(), item.uri.as_str().into());
    put("inferred", item.inferred, true.into());
    put("chosen", item.chosen.is_some(), true.into());
    put("width", item.width != 0, item.width.into());
    put("height", item.height != 0, item.height.into());
    put("durationMs", item.duration_ms != 0, item.duration_ms.into());
    put("lat", item.lat.is_some(), item.lat.into());
    put("lon", item.lon.is_some(), item.lon.into());
    put("artist", !item.artist.is_empty(), item.artist.as_str().into());
    put("album", !item.album.is_empty(), item.album.as_str().into());
    put("track", item.track != 0, item.track.into());
    put("favorite", item.favorite, true.into());
    put("caption", !item.caption.is_empty(), item.caption.as_str().into());
    put("hidden", item.hidden, true.into());
    put("trashed", item.trashed, true.into());
    put("trashPath", !item.trash_path.is_empty(), item.trash_path.as_str().into());
    put("originalPath", item.trashed, item.original_path.as_str().into());
    out
}

pub fn parent_dir(path: &str) -> String {
    PathBuf::from(path)
        .parent()
        .map(|p| p.to_string_lossy().into_owned())
        .unwrap_or_default()
}

pub fn folder_name(path: &str) -> String {
    PathBuf::from(parent_dir(path))
        .file_name()
        .map(|n| n.to_string_lossy().into_owned())
        .unwrap_or_else(|| "Папка".into())
}

/// `text` is in lower case.
fn has_text(item: &MediaItem, text: &str) -> bool {
    item.name.to_lowercase().contains(text)
        || item.bucket.to_lowercase().contains(text)
        || item.path.to_lowercase().contains(text)
        || date_label(item.taken).contains(text)
}

/// Whether the words are in the caption. Some of them may be in the picture or tell its date or folder instead.
fn is_told(item: &MediaItem, words: &[(&str, String)]) -> bool {
    if item.caption.is_empty() {
        return false;
    }
    let caption = words::fold(&item.caption);
    let read = |folded: &str| item.words.as_ref().is_some_and(|w| w.contains(folded));
    words.iter().any(|(_, folded)| caption.contains(folded.as_str()))
        && words.iter().all(|(word, folded)| caption.contains(folded.as_str()) || read(folded) || has_text(item, word))
}

/// Whether the words, given as typed and folded, are in the picture itself. Some of them may tell its date
/// or folder instead: "чек 2023".
fn shows_text(item: &MediaItem, words: &[(&str, String)]) -> bool {
    let Some(read) = &item.words else { return false };
    // One or two letters turn up in almost any text.
    words.iter().any(|(_, folded)| folded.chars().count() > 2 && read.contains(folded))
        && words.iter().all(|(word, folded)| read.contains(folded) || has_text(item, word))
}

/// A search that names a town and maybe something else: "Сочи 2023".
#[derive(Debug, Deserialize)]
pub struct TownQuery {
    /// Words that the photo has to match besides the place.
    rest: String,
    /// Latitude, longitude and reach in kilometres of every town with that name.
    places: Vec<(f64, f64, f64)>,
}

impl TownQuery {
    fn matches(&self, item: &MediaItem) -> bool {
        let (Some(lat), Some(lon)) = (item.lat, item.lon) else { return false };
        // The latitude alone rules out almost every town without trigonometry.
        self.places.iter().any(|&(town_lat, town_lon, km)| {
            (lat - town_lat).abs() * 111.0 < km && distance_km((lat, lon), (town_lat, town_lon)) < km
        }) && self.rest.to_lowercase().split_whitespace().all(|word| has_text(item, word) || words::fold(&item.caption).contains(&words::fold(word)))
    }
}

/// How a date can be searched for: "05.04.2023 апрель 2023".
fn date_label(ms: i64) -> String {
    let (y, m, d) = ymd(ms);
    format!("{d:02}.{m:02}.{y} {} {y}", month_name_ru(m))
}

/// How far the clock of the phone is ahead of UTC. A photo taken after midnight belongs to the new day.
static CLOCK_OFFSET_MS: AtomicI64 = AtomicI64::new(0);

pub fn set_clock_offset(ms: i64) {
    CLOCK_OFFSET_MS.store(ms, Ordering::Relaxed);
}

/// Days since 1970 by the clock of the phone.
pub fn local_day(ms: i64) -> i64 {
    (ms + CLOCK_OFFSET_MS.load(Ordering::Relaxed)).div_euclid(DAY_MS)
}

pub fn ymd(ms: i64) -> (i32, u32, u32) {
    civil_from_days(local_day(ms))
}

pub fn civil_from_days(days: i64) -> (i32, u32, u32) {
    let z = days + 719_468;
    let era = if z >= 0 { z } else { z - 146_096 } / 146_097;
    let doe = (z - era * 146_097) as u64;
    let yoe = (doe - doe / 1460 + doe / 36524 - doe / 146_096) / 365;
    let y = yoe as i64 + era * 400;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = doy - (153 * mp + 2) / 5 + 1;
    let m = if mp < 10 { mp + 3 } else { mp - 9 };
    let y = if m <= 2 { y + 1 } else { y };
    (y as i32, m as u32, d as u32)
}

pub fn month_name_ru(month: u32) -> &'static str {
    match month {
        1 => "январь",
        2 => "февраль",
        3 => "март",
        4 => "апрель",
        5 => "май",
        6 => "июнь",
        7 => "июль",
        8 => "август",
        9 => "сентябрь",
        10 => "октябрь",
        11 => "ноябрь",
        12 => "декабрь",
        _ => "месяц",
    }
}

/// Messengers write the day of sending into names and remove the real one from the file.
fn is_received(item: &MediaItem) -> bool {
    let path = item.path.to_lowercase();
    ["whatsapp", "telegram", "viber", "-wa0", "/fb_img", "/mmexport", "/received_"].iter().any(|mark| path.contains(mark))
}

pub fn is_screenshot(item: &MediaItem) -> bool {
    let n = item.name.to_lowercase();
    let b = item.bucket.to_lowercase();
    let p = item.path.to_lowercase();
    n.contains("screenshot")
        || n.contains("скриншот")
        || b.contains("screenshot")
        || p.contains("/screenshots/")
}

pub fn is_tiny(item: &MediaItem) -> bool {
    item.kind == "image" && item.width > 0 && item.height > 0 && (item.width < 200 || item.height < 200)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn ingest_and_page() {
        let mut cat = Catalog::default();
        let json = r#"{"items":[
            {"id":"image:1","path":"/sdcard/DCIM/a.jpg","name":"a.jpg","kind":"image","taken":1700000000000,"width":1000,"height":800,"bucket":"Camera","bucketPath":"/sdcard/DCIM"},
            {"id":"image:2","path":"/sdcard/DCIM/b.jpg","name":"b.jpg","kind":"image","taken":1800000000000,"width":1000,"height":800,"bucket":"Camera","bucketPath":"/sdcard/DCIM"}
        ]}"#;
        cat.ingest(parse_scan(json).unwrap(), 1);
        let vis = cat.visible(Some("image"), "", &[], false);
        assert_eq!(vis.len(), 2);
        assert_eq!(vis[0].id, "image:2");
        let folders = cat.folders("image");
        assert_eq!(folders["folders"].as_array().unwrap().len(), 1);
    }

    #[test]
    fn search_finds_towns_and_dates() {
        let mut cat = Catalog::default();
        let json = r#"{"items":[
            {"id":"image:1","path":"/d/a.jpg","name":"a.jpg","kind":"image","taken":1700000000000,"bucket":"D","bucketPath":"/d","lat":43.6,"lon":39.73},
            {"id":"image:2","path":"/d/b.jpg","name":"b.jpg","kind":"image","taken":1600000000000,"bucket":"D","bucketPath":"/d","lat":43.61,"lon":39.72},
            {"id":"image:3","path":"/d/c.jpg","name":"c.jpg","kind":"image","taken":1700000000000,"bucket":"D","bucketPath":"/d","lat":55.75,"lon":37.6},
            {"id":"image:4","path":"/d/sochi.jpg","name":"Сочи.jpg","kind":"image","taken":1500000000000,"bucket":"D","bucketPath":"/d"}
        ]}"#;
        cat.ingest(parse_scan(json).unwrap(), 1);
        let find = |query: &str, rest: &str| -> Vec<String> {
            let towns = [TownQuery { rest: rest.into(), places: vec![(43.6, 39.73, 16.0)] }];
            cat.visible(None, query, &towns, false).iter().map(|i| i.id.clone()).collect()
        };
        assert_eq!(find("сочи", ""), ["image:1", "image:2", "image:4"]);
        assert_eq!(find("сочи 2023", "2023"), ["image:1"]);
        assert_eq!(find("сочи ноябрь 2023", "Ноябрь 2023"), ["image:1"]);
        let by_date: Vec<_> = cat.visible(None, "Ноябрь 2023", &[], false).iter().map(|i| i.id.as_str()).collect();
        assert_eq!(by_date, ["image:1", "image:3"]);
    }

    #[test]
    fn ymd_known_date() {
        // 2023-11-14 00:00:00 UTC ~= 1_700_000_000
        let (y, m, d) = ymd(1_700_000_000_000);
        assert_eq!((y, m, d), (2023, 11, 14));
    }

    #[test]
    fn factory_date_of_a_gopro_is_no_date() {
        let factory = 1_451_620_000_000i64; // 2016-01-01
        let item = |name: &str, taken: i64| -> MediaItem {
            let json = json!({"id": "video:1", "path": "/m/a", "name": name, "kind": "video", "size": 1, "mtime": 1_753_624_965_000i64, "taken": taken, "dated": true});
            let mut item: MediaItem = serde_json::from_value(json).unwrap();
            item.apply_details();
            item
        };
        let reset = item("GS010472_1753624924332.mp4", factory);
        assert!(!reset.knows_day());
        assert_eq!(reset.taken, reset.mtime);
        assert!(item("GOPR0427.mp4", 1_730_471_172_000).knows_day());
        let other = item("party.mp4", factory);
        assert!(other.knows_day());
        assert_eq!(other.taken, factory);
    }

    fn file(id: &str, path: &str, size: u64) -> MediaItem {
        let json = json!({"id": id, "path": path, "name": path, "kind": "image", "size": size, "taken": 5});
        serde_json::from_value(json).unwrap()
    }

    #[test]
    fn flags_return_with_the_file() {
        let mut cat = Catalog::default();
        cat.ingest(vec![file("image:1", "/a", 1), file("image:2", "/b", 2)], 1);
        cat.get_mut("image:1").unwrap().favorite = true;
        // The card is out: the file is not listed. Its id is given to another file meanwhile.
        let diff = cat.ingest(vec![file("image:1", "/c", 9)], 2);
        assert_eq!(cat.items.len(), 1);
        assert!(!cat.get("image:1").unwrap().favorite);
        assert_eq!(diff.renamed["image:1"], "image:1~1");
        // The card is back under a new id.
        let diff = cat.ingest(vec![file("image:1", "/c", 9), file("image:7", "/a", 1)], 3);
        assert!(cat.get("image:7").unwrap().favorite);
        assert_eq!(cat.get("image:7").unwrap().missing_since, 0);
        assert_eq!(diff.renamed["image:1~1"], "image:7");
        assert_eq!(cat.missing.len(), 1);
        // A year later the rest is forgotten.
        let diff = cat.ingest(vec![file("image:7", "/a", 1)], KEEP_MISSING_MS * 2);
        assert!(diff.forgotten.contains("image:2"));
    }

    #[test]
    fn rename_and_swapped_ids_keep_flags() {
        let mut cat = Catalog::default();
        cat.ingest(vec![file("image:1", "/a", 1), file("image:2", "/b", 2)], 1);
        cat.get_mut("image:1").unwrap().favorite = true;
        cat.ingest(vec![file("image:2", "/a", 1), file("image:1", "/b", 2)], 2);
        assert!(cat.get("image:2").unwrap().favorite && !cat.get("image:1").unwrap().favorite);
        cat.ingest(vec![file("image:2", "/new-name", 1), file("image:1", "/b", 2)], 3);
        assert!(cat.get("image:2").unwrap().favorite);
        assert!(cat.missing.is_empty());
        let same = cat.ingest(vec![file("image:2", "/new-name", 1), file("image:1", "/b", 2)], 4);
        assert!(same.changed.is_empty() && same.removed.is_empty() && same.renamed.is_empty());
    }

    #[test]
    fn trashed_file_survives_id_reuse() {
        let mut cat = Catalog::default();
        cat.ingest(vec![file("image:1", "/a", 1)], 1);
        let item = cat.get_mut("image:1").unwrap();
        item.trashed = true;
        item.path = "/trash/1".into();
        cat.ingest(vec![file("image:1", "/other", 1)], 2);
        assert_eq!(cat.items.iter().filter(|i| i.trashed).count(), 1);
        assert_eq!(cat.visible(None, "", &[], false).len(), 1);
    }
}
