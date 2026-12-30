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

const DAY_MS: i64 = 86_400_000;
const AWAY_KM: f64 = 50.0;
/// Photos of one trip are never further apart than this.
const TRIP_GAP_MS: i64 = 3 * DAY_MS;

fn trip_stories(pool: &[&MediaItem], music: &[(String, String)]) -> Vec<Value> {
    let mut placed: Vec<(&MediaItem, (f64, f64))> = pool
        .iter()
        .filter_map(|i| Some((*i, (i.lat?, i.lon?))))
        .filter(|(_, (lat, lon))| lat.abs() >= 0.01 || lon.abs() >= 0.01)
        .collect();
    placed.sort_by_key(|(i, _)| i.taken);
    let home = home(&placed);
    let away = placed.into_iter().filter(|(_, place)| home.map_or(true, |h| distance_km(h, *place) > AWAY_KM));

    let mut trips: Vec<Vec<&MediaItem>> = Vec::new();
    for (item, _) in away {
        match trips.last_mut() {
            Some(trip) if item.taken - trip[trip.len() - 1].taken <= TRIP_GAP_MS => trip.push(item),
            _ => trips.push(vec![item]),
        }
    }
    trips
        .iter()
        .rev()
        .filter(|trip| trip.len() >= 6)
        .take(3)
        .filter_map(|trip| {
            let (y, m, d) = ymd(trip[0].taken);
            let picked = spread_by_key(trip, |i| (i.taken / DAY_MS) as i32, 20);
            // The app knows the towns and puts a name in place of "Поездка".
            let when = format!("{} {y}", month_name_ru(m));
            let places: Vec<_> = picked.iter().map(|i| json!([i.lat, i.lon])).collect();
            let mut story = story_json(&format!("trip-{y}-{m:02}-{d:02}"), &format!("Поездка, {when}"), picked, music)?;
            story["when"] = json!(when);
            story["places"] = json!(places);
            Some(story)
        })
        .collect()
}

/// The area photographed on the largest number of days, if that went on for at least a month.
fn home(placed: &[(&MediaItem, (f64, f64))]) -> Option<(f64, f64)> {
    let mut areas: HashMap<(i32, i32), Vec<&(&MediaItem, (f64, f64))>> = HashMap::new();
    for photo in placed {
        let (lat, lon) = photo.1;
        areas.entry(((lat * 5.0).round() as i32, (lon * 5.0).round() as i32)).or_default().push(photo);
    }
    let days = |photos: &[&(&MediaItem, (f64, f64))]| {
        photos.iter().map(|p| p.0.taken.div_euclid(DAY_MS)).collect::<HashSet<_>>().len()
    };
    let photos = areas
        .into_values()
        .filter(|p| p[p.len() - 1].0.taken - p[0].0.taken >= 30 * DAY_MS)
        .max_by_key(|p| (days(p), p.len(), p[0].0.taken))?;
    Some(photos[0].1)
}

pub fn distance_km(a: (f64, f64), b: (f64, f64)) -> f64 {
    let (lat1, lat2) = (a.0.to_radians(), b.0.to_radians());
    let half = |x: f64| (x / 2.0).sin().powi(2);
    let h = half(lat2 - lat1) + lat1.cos() * lat2.cos() * half((b.1 - a.1).to_radians());
    2.0 * 6371.0 * h.sqrt().min(1.0).asin()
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
            dated: false,
            details: None,
            look: None,
            words: None,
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

    #[test]
    fn trips_leave_out_home() {
        let start = 1_690_000_000_000i64;
        let at = |id: String, day: i64, lat: f64, lon: f64| MediaItem {
            lat: Some(lat),
            lon: Some(lon),
            ..img(&id, start + day * DAY_MS)
        };
        let mut cat = Catalog::default();
        // Many days at home, then two journeys to the same city half a year apart.
        cat.items = (0..40).map(|d| at(format!("home{d}"), d * 5, 55.75, 37.6)).collect();
        for (trip, day) in [("first", 20), ("second", 190)] {
            cat.items.extend((0..8).map(|n| at(format!("{trip}{n}"), day + n / 3, 59.93, 30.33)));
        }
        cat.rebuild_index();
        let trips = |cat: &Catalog| -> Vec<Value> {
            let pool: Vec<&MediaItem> = cat.items.iter().collect();
            trip_stories(&pool, &[])
        };
        let found = trips(&cat);
        assert_eq!(found.len(), 2);
        assert_eq!((&found[0]["title"], &found[0]["count"]), (&json!("Поездка, январь 2024"), &json!(8)));
        assert_eq!((&found[0]["when"], &found[0]["places"][7]), (&json!("январь 2024"), &json!([59.93, 30.33])));
        assert!(found.iter().all(|t| t["itemIds"].as_array().unwrap().iter().all(|i| !i.as_str().unwrap().starts_with("home"))));
        // Only one short stay is known: that is a trip, not a home.
        cat.items.retain(|i| i.id.starts_with("first"));
        assert_eq!(trips(&cat).len(), 1);
    }
}
