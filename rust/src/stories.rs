//! Deterministic local story recipes over catalog metadata.

use crate::catalog::{
    is_screenshot, is_tiny, local_day, month_name_ru, ymd, Catalog, MediaItem,
};
use crate::prefs::MusicPrefs;
use serde_json::{json, Value};
use std::collections::{BTreeMap, HashMap, HashSet};

/// At most this many are offered at once.
const SHELF: usize = 8;
/// A story that does not depend on the date may be offered again after this time.
const REST_MS: i64 = 90 * DAY_MS;

/// A story before its photos are picked.
struct Plan<'a> {
    id: String,
    title: String,
    items: Vec<&'a MediaItem>,
    /// Photos are picked evenly from the groups with the same key.
    key: fn(&MediaItem) -> i32,
    cap: usize,
    /// For trips: the month and year.
    when: Option<String>,
}

impl<'a> Plan<'a> {
    fn new(id: String, title: String, items: Vec<&'a MediaItem>, key: fn(&MediaItem) -> i32, cap: usize) -> Self {
        Plan { id, title, items, key, cap, when: None }
    }

    fn build(&self, music: &[(String, String)]) -> Option<Value> {
        let picked = spread_by_key(&self.items, self.key, self.cap);
        let places: Vec<_> = picked.iter().map(|i| json!([i.lat, i.lon])).collect();
        let mut story = story_json(&self.id, &self.title, picked, music)?;
        if let Some(when) = &self.when {
            // The app knows the towns and puts a name in place of "Поездка".
            story["when"] = json!(when);
            story["places"] = json!(places);
        }
        Some(story)
    }
}

fn by_year(item: &MediaItem) -> i32 {
    ymd(item.taken).0
}

fn by_month(item: &MediaItem) -> i32 {
    ymd(item.taken).1 as i32
}

fn by_day(item: &MediaItem) -> i32 {
    local_day(item.taken) as i32
}

/// Stories for today first, then some about the past that change from day to day.
/// `seen` tells when a story was watched: it makes room for another one.
pub fn generate(catalog: &Catalog, prefs: &MusicPrefs, seen: &HashMap<String, i64>, now_ms: i64) -> Value {
    let pool: Vec<&MediaItem> = catalog
        .items
        .iter()
        .filter(|i| !i.trashed && !i.hidden)
        .filter(|i| i.kind == "image" || i.kind == "video")
        // Without a real date a photo would turn up in the wrong month.
        .filter(|i| i.knows_day() && i.taken <= now_ms + DAY_MS)
        .filter(|i| !is_screenshot(i) && !is_tiny(i))
        // A story saved as a video is no memory of its own.
        .filter(|i| !["/.", "/movies/rallery/"].iter().any(|part| i.path.to_lowercase().contains(part)))
        .collect();
    let (mut today, mut past) = (todays(&pool, now_ms), memories(&pool, now_ms));
    let (new_trips, old_trips): (Vec<_>, Vec<_>) =
        trips(&pool).into_iter().partition(|t| t.items.last().is_some_and(|i| now_ms - i.taken < 45 * DAY_MS));
    today.extend(new_trips);
    past.extend(old_trips);

    today.retain(|p| p.items.len() >= 3 && !seen.contains_key(&p.id));
    past.retain(|p| seen.get(&p.id).is_none_or(|at| now_ms - at >= REST_MS));
    let day = local_day(now_ms);
    past.sort_by_cached_key(|p| hash(&format!("{day} {}", p.id)));
    let music = allowed_music(catalog, prefs);
    let stories: Vec<Value> = today.iter().chain(&past).filter_map(|p| p.build(&music)).take(SHELF).collect();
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

fn hash(text: &str) -> u64 {
    let mut h: u64 = 1469598103934665603;
    for b in text.as_bytes() {
        h ^= *b as u64;
        h = h.wrapping_mul(1099511628211);
    }
    // The last letters alone would hardly change the order.
    h ^ (h >> 32)
}

fn pick_music(story_id: &str, music: &[(String, String)]) -> Option<(String, String)> {
    if music.is_empty() {
        return None;
    }
    let idx = (hash(story_id) as usize) % music.len();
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

fn years_ago(n: i32) -> String {
    let word = match (n % 10, n % 100) {
        (_, 11..=14) => "лет",
        (1, _) => "год",
        (2..=4, _) => "года",
        _ => "лет",
    };
    if n == 1 { "год назад".into() } else { format!("{n} {word} назад") }
}

/// Stories that belong to this very day, week, month or year.
fn todays<'a>(pool: &[&'a MediaItem], now_ms: i64) -> Vec<Plan<'a>> {
    let (year, month, day) = ymd(now_ms);
    let pick = |wanted: &dyn Fn(i32, u32, u32) -> bool| -> Vec<&'a MediaItem> {
        pool.iter()
            .copied()
            .filter(|i| {
                let (y, m, d) = ymd(i.taken);
                wanted(y, m, d)
            })
            .collect()
    };
    let same_day = pick(&|y, m, d| m == month && d == day && y < year);
    let years: HashSet<i32> = same_day.iter().map(|i| by_year(i)).collect();
    let title = match (years.len(), years.iter().next()) {
        (1, Some(y)) => format!("В этот день {}", years_ago(year - y)),
        _ => "В этот день в прошлые годы".into(),
    };
    let today = local_day(now_ms);
    let week = pool.iter().copied().filter(|i| (today - 6..=today).contains(&local_day(i.taken))).collect();
    // The year is summed up when it ends, and in the months after that.
    let ending = month == 12;
    let summed = if ending { year } else { year - 1 };
    vec![
        Plan::new(format!("on-this-day-{year}-{month:02}-{day:02}"), title, same_day, by_year, 24),
        Plan::new(format!("week-{}", today.div_euclid(7)), "На этой неделе".into(), week, by_day, 20),
        Plan::new(
            format!("month-{year}-{month:02}"),
            format!("Ваш {}", month_name_ru(month)),
            pick(&|_, m, _| m == month),
            by_year,
            28,
        ),
        Plan::new(
            format!("year-{summed}"),
            if ending { format!("Ваш {summed} год") } else { format!("Так прошёл ваш {summed}") },
            pick(&|y, _, _| y == summed),
            by_month,
            36,
        ),
    ]
}

/// Stories about earlier months and years, and favourites.
fn memories<'a>(pool: &[&'a MediaItem], now_ms: i64) -> Vec<Plan<'a>> {
    let (this_year, this_month, _) = ymd(now_ms);
    let mut months: BTreeMap<(i32, u32), Vec<&MediaItem>> = BTreeMap::new();
    let mut years: BTreeMap<i32, Vec<&MediaItem>> = BTreeMap::new();
    let mut loved: BTreeMap<i32, Vec<&MediaItem>> = BTreeMap::new();
    for item in pool {
        let (y, m, _) = ymd(item.taken);
        months.entry((y, m)).or_default().push(item);
        years.entry(y).or_default().push(item);
        if item.favorite {
            loved.entry(y).or_default().push(item);
        }
    }
    let mut out = Vec::new();
    for ((y, m), items) in months {
        // This month has its own story, with all the years in it.
        if items.len() >= 8 && m != this_month {
            let name = month_name_ru(m);
            let title: String = name.chars().take(1).flat_map(char::to_uppercase).chain(name.chars().skip(1)).collect();
            out.push(Plan::new(format!("past-{y}-{m:02}"), format!("{title} {y}"), items, by_day, 24));
        }
    }
    for (y, items) in years {
        // Last year has its own story among those for today.
        if items.len() >= 12 && y < this_year - (this_month != 12) as i32 {
            out.push(Plan::new(format!("year-{y}"), format!("Ваш {y} год"), items, by_month, 36));
        }
    }
    for (y, items) in loved {
        if items.len() >= 6 {
            out.push(Plan::new(format!("loved-{y}"), format!("Любимое, {y}"), items, by_month, 24));
        }
    }
    out
}

const DAY_MS: i64 = 86_400_000;
const AWAY_KM: f64 = 50.0;
/// Photos of one trip are never further apart than this.
const TRIP_GAP_MS: i64 = 3 * DAY_MS;

/// Journeys away from home, the newest first.
fn trips<'a>(pool: &[&'a MediaItem]) -> Vec<Plan<'a>> {
    let mut placed: Vec<(&'a MediaItem, (f64, f64))> = pool
        .iter()
        .filter_map(|i| Some((*i, (i.lat?, i.lon?))))
        .filter(|(_, (lat, lon))| lat.abs() >= 0.01 || lon.abs() >= 0.01)
        .collect();
    placed.sort_by_key(|(i, _)| i.taken);
    let home = home(&placed);
    let away = placed.into_iter().filter(|(_, place)| home.map_or(true, |h| distance_km(h, *place) > AWAY_KM));

    let mut trips: Vec<Vec<&'a MediaItem>> = Vec::new();
    for (item, _) in away {
        match trips.last_mut() {
            Some(trip) if item.taken - trip[trip.len() - 1].taken <= TRIP_GAP_MS => trip.push(item),
            _ => trips.push(vec![item]),
        }
    }
    trips
        .into_iter()
        .rev()
        .filter(|trip| trip.len() >= 6)
        .map(|trip| {
            let (y, m, d) = ymd(trip[0].taken);
            let when = format!("{} {y}", month_name_ru(m));
            let plan = Plan::new(format!("trip-{y}-{m:02}-{d:02}"), format!("Поездка, {when}"), trip, by_day, 20);
            Plan { when: Some(when), ..plan }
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
            artist: String::new(),
            album: String::new(),
            track: 0,
            favorite: false,
            caption: String::new(),
            hidden: false,
            trashed: false,
            trash_path: String::new(),
            original_path: String::new(),
            missing_since: 0,
            dated: false,
            named: Some(taken),
            chosen: None,
            inferred: false,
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
        let v = generate(&cat, &MusicPrefs::default(), &HashMap::new(), now);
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
            super::trips(&pool).iter().filter_map(|t| t.build(&[])).collect()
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

    fn shelf(cat: &Catalog, seen: &HashMap<String, i64>, now: i64) -> Vec<(String, String)> {
        let text = |v: &Value| v.as_str().unwrap().to_string();
        let made = generate(cat, &MusicPrefs::default(), seen, now);
        made["stories"].as_array().unwrap().iter().map(|s| (text(&s["id"]), text(&s["title"]))).collect()
    }

    /// Two photos on every fifth day of three years.
    fn three_years(now: i64) -> Catalog {
        let mut cat = Catalog::default();
        cat.items = (0..440).map(|n| img(&format!("p{n}"), now - (n / 2) * 5 * DAY_MS - n % 2 * 1000)).collect();
        cat.rebuild_index();
        cat
    }

    #[test]
    fn a_watched_story_makes_room_for_another() {
        let now = 1_766_275_200_000; // 21 December 2025
        let cat = three_years(now);
        let mut seen = HashMap::new();
        let first = shelf(&cat, &seen, now);
        assert_eq!(first.len(), SHELF);
        assert_eq!(first[0].1, "В этот день в прошлые годы");
        assert_eq!(first[2].1, "Ваш декабрь");
        let mut watched = 0;
        while let Some((id, _)) = shelf(&cat, &seen, now).first() {
            assert!(seen.insert(id.clone(), now).is_none(), "{id} came back");
            watched += 1;
        }
        assert!(watched > 30, "{watched}");
        // Months later the old ones may return, but not those for a day that is over.
        let again = shelf(&cat, &seen, now + REST_MS);
        assert_eq!(again.len(), SHELF);
        assert!(!again.iter().any(|(id, _)| id == "month-2025-12"));
        // Another day brings another choice.
        assert_ne!(shelf(&cat, &HashMap::new(), now + DAY_MS)[3..], first[3..]);
    }

    #[test]
    fn guessed_dates_stay_out() {
        let now = 1_766_275_200_000;
        let mut cat = three_years(now);
        // Copied to this phone in December, taken who knows when.
        for item in &mut cat.items {
            item.named = None;
            (item.taken, item.mtime) = (now, now);
        }
        assert!(shelf(&cat, &HashMap::new(), now).is_empty());
        for item in &mut cat.items {
            item.named = Some(now);
            item.path = format!("/sdcard/Pictures/Telegram/{}", item.name);
        }
        assert!(shelf(&cat, &HashMap::new(), now).is_empty());
    }

    #[test]
    fn years_are_counted_in_russian() {
        for (n, text) in [(1, "год назад"), (2, "2 года назад"), (5, "5 лет назад"), (11, "11 лет назад"), (21, "21 год назад")] {
            assert_eq!(years_ago(n), text);
        }
    }
}
