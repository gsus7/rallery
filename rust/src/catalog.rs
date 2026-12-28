//! In-memory media catalog ingested from MediaStore / filesystem scans.

use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::collections::{HashMap, HashSet};
use std::path::PathBuf;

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
    #[serde(default)]
    pub favorite: bool,
    #[serde(default)]
    pub hidden: bool,
    #[serde(default)]
    pub trashed: bool,
    #[serde(default)]
    pub trash_path: String,
    #[serde(default)]
    pub original_path: String,
}

#[derive(Clone, Debug, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Catalog {
    pub items: Vec<MediaItem>,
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
    pub changed: Vec<String>,
    pub removed: Vec<String>,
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

    pub fn ingest(&mut self, scanned: Vec<MediaItem>) -> Diff {
        let previous = std::mem::take(&mut self.items);
        let mut old: HashMap<&str, &MediaItem> = HashMap::with_capacity(previous.len() * 2);
        for item in &previous {
            old.insert(&item.path, item);
        }
        for item in &previous {
            old.insert(&item.id, item);
        }
        let mut next = Vec::with_capacity(scanned.len());
        let mut seen = HashSet::new();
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
            if let Some(prev) = old.get(item.id.as_str()).or_else(|| old.get(item.path.as_str())) {
                item.favorite = item.favorite || prev.favorite;
                item.hidden = prev.hidden;
                if prev.trashed {
                    item.trashed = true;
                    item.trash_path = prev.trash_path.clone();
                    item.original_path = prev.original_path.clone();
                    item.path = prev.path.clone();
                }
            }
            next.push(item);
        }
        // Keep trashed items that disappeared from MediaStore.
        for prev in &previous {
            if prev.trashed && !seen.contains(&prev.id) {
                next.push(prev.clone());
            }
        }
        self.items = next;
        self.rebuild_index();
        let mut diff = Diff::default();
        for item in &self.items {
            if old.get(item.id.as_str()) != Some(&item) {
                diff.changed.push(item.id.clone());
            }
        }
        for prev in &previous {
            if !self.index.contains_key(&prev.id) {
                diff.removed.push(prev.id.clone());
            }
        }
        diff
    }

    pub fn visible<'a>(&'a self, kind: Option<&str>, query: &str, include_hidden: bool) -> Vec<&'a MediaItem> {
        let q = query.trim().to_lowercase();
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
                item.name.to_lowercase().contains(&q)
                    || item.bucket.to_lowercase().contains(&q)
                    || item.path.to_lowercase().contains(&q)
                    || date_label(item.taken).to_lowercase().contains(&q)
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
    put("width", item.width != 0, item.width.into());
    put("height", item.height != 0, item.height.into());
    put("durationMs", item.duration_ms != 0, item.duration_ms.into());
    put("lat", item.lat.is_some(), item.lat.into());
    put("lon", item.lon.is_some(), item.lon.into());
    put("favorite", item.favorite, true.into());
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

pub fn date_label(ms: i64) -> String {
    let (y, m, d) = ymd(ms);
    format!("{d:02}.{m:02}.{y}")
}

pub fn ymd(ms: i64) -> (i32, u32, u32) {
    let secs = if ms > 10_000_000_000 { ms / 1000 } else { ms };
    let days = secs.div_euclid(86_400);
    civil_from_days(days)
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
        cat.ingest(parse_scan(json).unwrap());
        let vis = cat.visible(Some("image"), "", false);
        assert_eq!(vis.len(), 2);
        assert_eq!(vis[0].id, "image:2");
        let folders = cat.folders("image");
        assert_eq!(folders["folders"].as_array().unwrap().len(), 1);
    }

    #[test]
    fn ymd_known_date() {
        // 2023-11-14 00:00:00 UTC ~= 1_700_000_000
        let (y, m, d) = ymd(1_700_000_000_000);
        assert_eq!((y, m, d), (2023, 11, 14));
    }
}
