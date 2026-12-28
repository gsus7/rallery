//! Deterministic local story recipes over catalog metadata.

use crate::catalog::{
    is_screenshot, is_tiny, month_name_ru, ymd, Catalog, MediaItem,
};
use crate::prefs::MusicPrefs;
use serde_json::{json, Value};
use std::collections::{BTreeMap, HashMap, HashSet};

pub fn generate(catalog: &Catalog, prefs: &MusicPrefs, now_ms: i64) -> Value {
    let pool: Vec<&MediaItem> = catalog
        .items
        .iter()
        .filter(|i| !i.trashed && !i.hidden)
        .filter(|i| i.kind == "image" || i.kind == "video")
        .filter(|i| !is_screenshot(i) && !is_tiny(i))
        .filter(|i| !i.path.to_lowercase().contains("/."))
        .collect();

    let music = allowed_music(catalog, prefs);
    let (ny, nm, nd) = ymd(now_ms);
    let mut stories = Vec::new();

    if let Some(story) = on_this_day(&pool, ny, nm, nd, &music) {
        stories.push(story);
    }
    if let Some(story) = month_story(&pool, ny, nm, &music) {
        stories.push(story);
    }
    if let Some(story) = year_story(&pool, ny, &music) {
        stories.push(story);
    }
    if let Some(story) = recent_story(&pool, now_ms, &music) {
        stories.push(story);
    }
    stories.extend(trip_stories(&pool, &music));

    json!({ "stories": stories })
}

fn allowed_music(catalog: &Catalog, prefs: &MusicPrefs) -> Vec<(String, String)> {
    catalog
        .items
        .iter()
        .filter(|i| i.kind == "audio" && !i.trashed)
        .filter(|i| {
            let folder = if i.bucket_path.is_empty() {
                crate::catalog::parent_dir(&i.path)
            } else {
                i.bucket_path.clone()
            };
            prefs.track_enabled(&i.id, &folder)
        })
        .map(|i| (i.id.clone(), i.path.clone()))
        .collect()
}

fn pick_music(story_id: &str, music: &[(String, String)]) -> Option<(String, String)> {
    if music.is_empty() {
        return None;
    }
    let mut h: u64 = 1469598103934665603;
    for b in story_id.as_bytes() {
        h ^= *b as u64;
        h = h.wrapping_mul(1099511628211);
    }
    let idx = (h as usize) % music.len();
    Some(music[idx].clone())
}

fn story_json(
    id: &str,
    title: &str,
    items: Vec<&MediaItem>,
    music: &[(String, String)],
) -> Option<Value> {
    if items.len() < 3 {
        return None;
    }
    let cover = items[0];
    let chosen = pick_music(id, music);
    Some(json!({
        "id": id,
        "title": title,
        "coverId": cover.id,
        "coverPath": cover.path,
        "count": items.len(),
        "itemIds": items.iter().map(|i| i.id.clone()).collect::<Vec<_>>(),
        "musicId": chosen.as_ref().map(|m| m.0.clone()),
        "musicPath": chosen.as_ref().map(|m| m.1.clone()),
    }))
}

fn spread_by_key<'a, F>(items: &[&'a MediaItem], key: F, cap: usize) -> Vec<&'a MediaItem>
where
    F: Fn(&MediaItem) -> i32,
{
    let mut groups: BTreeMap<i32, Vec<&MediaItem>> = BTreeMap::new();
    for item in items {
        groups.entry(key(item)).or_default().push(*item);
    }
    for group in groups.values_mut() {
        group.sort_by(|a, b| quality(b).cmp(&quality(a)).then(a.taken.cmp(&b.taken)));
    }
    let mut out = Vec::new();
    let mut round = 0;
    while out.len() < cap {
        let mut added = false;
        for group in groups.values() {
            if let Some(item) = group.get(round) {
                out.push(*item);
                added = true;
                if out.len() >= cap {
                    break;
                }
            }
        }
        if !added {
            break;
        }
        round += 1;
    }
    out.sort_by(|a, b| a.taken.cmp(&b.taken));
    out
}

fn quality(item: &MediaItem) -> i64 {
    let pixels = (item.width as i64) * (item.height as i64);
    let fav = if item.favorite { 1_000_000_000 } else { 0 };
    let video = if item.kind == "video" { 50_000 } else { 0 };
    fav + pixels + video + item.size as i64 / 1024
}

fn on_this_day(pool: &[&MediaItem], year: i32, month: u32, day: u32, music: &[(String, String)]) -> Option<Value> {
    let matched: Vec<&MediaItem> = pool
        .iter()
        .copied()
        .filter(|i| {
            let (y, m, d) = ymd(i.taken);
            m == month && d == day && y < year
        })
        .collect();
    let years: HashSet<i32> = matched.iter().map(|i| ymd(i.taken).0).collect();
    if years.is_empty() {
        return None;
    }
    let picked = spread_by_key(&matched, |i| ymd(i.taken).0, 24);
    let n = year - years.iter().min().copied().unwrap_or(year);
    let title = if n <= 1 {
        "В этот день год назад".to_string()
    } else {
        format!("В этот день {n} лет назад")
    };
    story_json(&format!("on-this-day-{month:02}-{day:02}"), &title, picked, music)
}

fn month_story(pool: &[&MediaItem], year: i32, month: u32, music: &[(String, String)]) -> Option<Value> {
    let matched: Vec<&MediaItem> = pool
        .iter()
        .copied()
        .filter(|i| {
            let (y, m, _) = ymd(i.taken);
            m == month && y <= year
        })
        .collect();
    let picked = spread_by_key(&matched, |i| ymd(i.taken).0, 28);
    let title = format!("Ваш {}", month_name_ru(month));
    story_json(&format!("month-{year}-{month:02}"), &title, picked, music)
}

fn year_story(pool: &[&MediaItem], year: i32, music: &[(String, String)]) -> Option<Value> {
    let target = year - 1;
    let mut matched: Vec<&MediaItem> = pool
        .iter()
        .copied()
        .filter(|i| ymd(i.taken).0 == target)
        .collect();
    if matched.len() < 3 {
        matched = pool
            .iter()
            .copied()
            .filter(|i| ymd(i.taken).0 == year)
            .collect();
        let picked = spread_by_key(&matched, |i| ymd(i.taken).1 as i32, 36);
        return story_json(&format!("year-{year}"), "Так проходит ваш год", picked, music);
    }
    let picked = spread_by_key(&matched, |i| ymd(i.taken).1 as i32, 36);
    story_json(
        &format!("year-{target}"),
        &format!("Так прошёл ваш {target}"),
        picked,
        music,
    )
}

fn recent_story(pool: &[&MediaItem], now_ms: i64, music: &[(String, String)]) -> Option<Value> {
    let week = 7 * 86_400_000;
    let matched: Vec<&MediaItem> = pool
        .iter()
        .copied()
        .filter(|i| now_ms.saturating_sub(i.taken) <= week && i.taken <= now_ms + 86_400_000)
        .collect();
    let picked = spread_by_key(&matched, |i| ymd(i.taken).2 as i32, 20);
    story_json("recent-week", "На этой неделе", picked, music)
}

fn trip_stories(pool: &[&MediaItem], music: &[(String, String)]) -> Vec<Value> {
    let mut clusters: HashMap<(i32, i32), Vec<&MediaItem>> = HashMap::new();
    for item in pool {
        if let (Some(lat), Some(lon)) = (item.lat, item.lon) {
            if lat.abs() < 0.01 && lon.abs() < 0.01 {
                continue;
            }
            let key = ((lat * 10.0).round() as i32, (lon * 10.0).round() as i32);
            clusters.entry(key).or_default().push(*item);
        }
    }
    let mut ranked: Vec<_> = clusters.into_iter().filter(|(_, v)| v.len() >= 6).collect();
    ranked.sort_by(|a, b| b.1.len().cmp(&a.1.len()));
    ranked
        .into_iter()
        .take(3)
        .filter_map(|((la, lo), items)| {
            let picked = spread_by_key(&items, |i| ymd(i.taken).0, 20);
            let title = format!("Поездка {:.1}, {:.1}", la as f64 / 10.0, lo as f64 / 10.0);
            story_json(&format!("trip-{la}-{lo}"), &title, picked, music)
        })
        .collect()
}

#[allow(dead_code)]
pub fn story_items<'a>(catalog: &'a Catalog, ids: &[String]) -> Vec<&'a MediaItem> {
    ids.iter().filter_map(|id| catalog.get(id)).collect()
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::catalog::MediaItem;
    use crate::prefs::MusicPrefs;

    fn img(id: &str, taken: i64) -> MediaItem {
        MediaItem {
            id: id.into(),
            media_id: 0,
            path: format!("/sdcard/DCIM/{id}.jpg"),
            uri: String::new(),
            name: format!("{id}.jpg"),
            mime: "image/jpeg".into(),
            kind: "image".into(),
            size: 2_000_000,
            mtime: taken,
            taken,
            width: 3000,
            height: 2000,
            duration_ms: 0,
            lat: None,
            lon: None,
            bucket: "Camera".into(),
            bucket_path: "/sdcard/DCIM".into(),
            favorite: false,
            hidden: false,
            trashed: false,
            trash_path: String::new(),
            original_path: String::new(),
            missing_since: 0,
        }
    }

    #[test]
    fn builds_on_this_day() {
        let mut cat = Catalog::default();
        // 21 Dec 2022, 2023, 2024 around 1_671_580_800
        cat.items = vec![
            img("a", 1_671_580_800_000),
            img("b", 1_671_667_200_000),
            img("c", 1_703_116_800_000),
            img("d", 1_734_739_200_000),
        ];
        cat.rebuild_index();
        let now = 1_766_275_200_000; // ~2025-12-21
        let v = generate(&cat, &MusicPrefs::default(), now);
        let stories = v["stories"].as_array().unwrap();
        assert!(!stories.is_empty());
    }
}
