//! JSON-in/JSON-out API used by JNI. Every call returns a payload or `{"error":"..."}`.

use crate::backup::{self, Backup, Parts};
use crate::catalog::{self, item_json, Catalog, Details, Diff, MediaItem, TownQuery};
use crate::faces::{self, FaceDb};
use crate::playlists::{Edit, Playlist};
use crate::prefs::MusicPrefs;
use crate::similar::{self, Look};
use crate::store::{self, Store};
use crate::stories;
use crate::texts::{Stamp, Texts};
use crate::words::{tidy, Words};
use serde_json::{json, Value};
use std::collections::{HashMap, HashSet};
use std::fs;
use std::io::{BufReader, BufWriter, Write};
use std::path::{Path, PathBuf};
use std::sync::{Mutex, MutexGuard};
use std::time::{SystemTime, UNIX_EPOCH};

pub type ApiResult = Result<Value, String>;

struct State {
    store: Store,
    catalog: Catalog,
    prefs: MusicPrefs,
    faces: FaceDb,
    trash_epoch: i64,
    /// Watched stories and when that was.
    seen: HashMap<String, i64>,
    /// The file with the music that was chosen for a story; empty for silence.
    story_music: HashMap<String, String>,
    playlists: Vec<Playlist>,
}

/// Files stay in the trash this long.
const TRASH_DAYS: i64 = 30;
const DAY_MS: i64 = 86_400_000;
/// 1 January 1990, before digital cameras.
const EARLIEST_PHOTO: i64 = 631_152_000_000;

static STATE: Mutex<Option<State>> = Mutex::new(None);
/// Locked on its own: a long search must not hold up the lists. Never lock STATE while holding it.
static TEXTS: Mutex<Option<Texts>> = Mutex::new(None);

fn lock() -> MutexGuard<'static, Option<State>> {
    STATE.lock().unwrap_or_else(|e| e.into_inner())
}

fn state_mut() -> Result<MutexGuard<'static, Option<State>>, String> {
    let guard = lock();
    if guard.is_none() {
        return Err("core is not set up".into());
    }
    Ok(guard)
}

pub fn run<F: FnOnce() -> ApiResult>(f: F) -> String {
    match std::panic::catch_unwind(std::panic::AssertUnwindSafe(f)) {
        Ok(Ok(value)) => value.to_string(),
        Ok(Err(message)) => json!({ "error": message }).to_string(),
        Err(panic) => {
            let message = panic
                .downcast_ref::<&str>()
                .map(|s| s.to_string())
                .or_else(|| panic.downcast_ref::<String>().cloned())
                .unwrap_or_else(|| "unknown".into());
            json!({ "error": format!("native panic: {message}") }).to_string()
        }
    }
}

pub fn now_ms() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as i64)
        .unwrap_or(0)
}

impl State {
    fn parts(&mut self) -> Parts<'_> {
        Parts {
            catalog: &mut self.catalog,
            faces: &mut self.faces,
            prefs: &mut self.prefs,
            playlists: &mut self.playlists,
            seen: &mut self.seen,
            story_music: &mut self.story_music,
        }
    }

    fn save_items(&self, ids: &[String]) -> Result<(), String> {
        self.store.save_items(ids.iter().filter_map(|id| self.catalog.get(id)), &[])
    }

    /// Deletes the files and forgets the entries; returns how many files could not be deleted.
    fn delete_files(&mut self, ids: Vec<String>) -> Result<usize, String> {
        let mut removed = HashSet::new();
        let mut failed = 0;
        for id in ids {
            let Some(item) = self.catalog.get(&id) else { continue };
            let path = if item.trashed && !item.trash_path.is_empty() { &item.trash_path } else { &item.path };
            match fs::remove_file(path) {
                Err(e) if e.kind() != std::io::ErrorKind::NotFound => failed += 1,
                _ => {
                    removed.insert(id);
                }
            }
        }
        self.catalog.items.retain(|i| !removed.contains(&i.id));
        self.catalog.rebuild_index();
        self.store.save_items(std::iter::empty(), &removed.into_iter().collect::<Vec<_>>())?;
        Ok(failed)
    }

    /// Deletes what has been in the trash for longer than [`TRASH_DAYS`]; returns how many entries went.
    fn clean_trash(&mut self, now: i64) -> Result<usize, String> {
        let old: Vec<String> = self
            .catalog
            .items
            .iter()
            .filter(|i| i.trashed && !i.trash_path.is_empty() && expires_at(i, self.trash_epoch) <= now)
            .map(|i| i.id.clone())
            .collect();
        if old.is_empty() {
            return Ok(0);
        }
        let count = old.len();
        Ok(count - self.delete_files(old)?)
    }

    /// Applies an edit to people and stores only those that changed.
    fn edit_people<T>(&mut self, edit: impl FnOnce(&mut FaceDb) -> Result<T, String>) -> Result<T, String> {
        let before = self.faces.people.clone();
        let result = edit(&mut self.faces)?;
        self.store.save_people(&before, &self.faces.people)?;
        Ok(result)
    }
}

/// Moving to the trash sets `mtime`, so it holds the time of deletion.
fn expires_at(item: &MediaItem, trash_epoch: i64) -> i64 {
    item.mtime.max(trash_epoch) + TRASH_DAYS * DAY_MS
}

pub fn setup(data_dir: &str) -> ApiResult {
    let mut guard = lock();
    // Close the previous connection first: setup may run again in the same process.
    *guard = None;
    let loaded = store::open(Path::new(data_dir))?;
    let count = loaded.catalog.items.len();
    let trash_epoch = loaded.store.trash_epoch(now_ms())?;
    let seen = loaded.store.load_meta("stories_seen");
    let story_music = loaded.store.load_meta("story_music");
    let playlists = loaded.store.load_meta("playlists");
    *guard = Some(State {
        seen,
        story_music,
        playlists,
        store: loaded.store,
        catalog: loaded.catalog,
        prefs: loaded.prefs,
        faces: loaded.faces,
        trash_epoch,
    });
    let mut texts = TEXTS.lock().unwrap_or_else(|e| e.into_inner());
    *texts = None;
    // Without it only the search inside documents is missing.
    *texts = Texts::open(Path::new(data_dir)).ok();
    Ok(json!({ "ok": true, "cached": count, "warning": loaded.warning }))
}

pub fn ingest_catalog(payload: &str) -> ApiResult {
    let scanned = catalog::parse_scan(payload)?;
    let mut guard = state_mut()?;
    let state = guard.as_mut().unwrap();
    let diff = state.catalog.ingest(scanned, now_ms());
    let relink = !diff.renamed.is_empty() || !diff.forgotten.is_empty();
    if relink {
        state.faces.follow(&diff.renamed, &diff.forgotten);
        state.prefs.follow(&diff.renamed);
    }
    if state.playlists.iter_mut().fold(false, |any, p| p.follow(&diff.renamed) || any) {
        state.store.save_meta("playlists", &state.playlists)?;
    }
    state.store.save_scan(&diff, relink.then_some((&state.faces, &state.prefs)))?;
    // A file that cannot be deleted stays in the trash and is tried again next time.
    let cleaned = state.clean_trash(now_ms())?;
    // A missing backup must not break the scan itself.
    let _ = state.store.backup_if_stale();
    Ok(json!({
        "ok": true,
        "count": state.catalog.items.len(),
        "changed": diff.changed.len() + diff.removed.len() + cleaned,
    }))
}

/// `towns` is a JSON list of [`TownQuery`].
pub fn list_items(kind: &str, query: &str, towns: &str, offset: i32, limit: i32, include_hidden: bool) -> ApiResult {
    let guard = state_mut()?;
    let state = guard.as_ref().unwrap();
    let kind = if kind.is_empty() { None } else { Some(kind) };
    let towns: Vec<TownQuery> = serde_json::from_str(towns).map_err(|e| e.to_string())?;
    let items = state.catalog.visible(kind, query, &towns, include_hidden);
    Ok(Catalog::page(&items, offset.max(0) as usize, limit.max(0) as usize))
}

pub fn folders(kind: &str) -> ApiResult {
    let guard = state_mut()?;
    Ok(guard.as_ref().unwrap().catalog.folders(kind))
}

pub fn folder_items(bucket_path: &str, kind: &str, offset: i32, limit: i32) -> ApiResult {
    let guard = state_mut()?;
    let items = guard.as_ref().unwrap().catalog.folder_items(bucket_path, kind);
    Ok(Catalog::page(&items, offset.max(0) as usize, limit.max(0) as usize))
}

pub fn item(id: &str) -> ApiResult {
    let guard = state_mut()?;
    let item = guard
        .as_ref()
        .unwrap()
        .catalog
        .get(id)
        .ok_or_else(|| "item not found".to_string())?;
    Ok(item_json(item))
}

fn parse_ids(ids_json: &str) -> Result<Vec<String>, String> {
    serde_json::from_str(ids_json).map_err(|e| format!("bad ids: {e}"))
}

pub fn set_favorite(ids_json: &str, favorite: bool) -> ApiResult {
    let ids = parse_ids(ids_json)?;
    let mut guard = state_mut()?;
    let state = guard.as_mut().unwrap();
    for id in &ids {
        if let Some(item) = state.catalog.get_mut(id) {
            item.favorite = favorite;
        }
    }
    state.save_items(&ids)?;
    Ok(json!({ "ok": true }))
}

pub fn set_hidden(ids_json: &str, hidden: bool) -> ApiResult {
    let ids = parse_ids(ids_json)?;
    let mut guard = state_mut()?;
    let state = guard.as_mut().unwrap();
    for id in &ids {
        if let Some(item) = state.catalog.get_mut(id) {
            item.hidden = hidden;
        }
    }
    state.save_items(&ids)?;
    Ok(json!({ "ok": true }))
}

/// The same caption for all of them; an empty one removes it.
pub fn set_caption(ids_json: &str, caption: &str) -> ApiResult {
    let ids = parse_ids(ids_json)?;
    let mut guard = state_mut()?;
    let state = guard.as_mut().unwrap();
    for id in &ids {
        if let Some(item) = state.catalog.get_mut(id) {
            item.caption = caption.trim().to_string();
        }
    }
    state.save_items(&ids)?;
    Ok(json!({ "ok": true }))
}

/// Forgets files that went into the safe, together with their faces: nothing about them stays here.
pub fn forget(ids_json: &str) -> ApiResult {
    let ids: HashSet<String> = parse_ids(ids_json)?.into_iter().collect();
    let mut guard = state_mut()?;
    let state = guard.as_mut().unwrap();
    state.catalog.items.retain(|i| !ids.contains(&i.id));
    state.catalog.missing.retain(|i| !ids.contains(&i.id));
    state.catalog.rebuild_index();
    state.faces.follow(&HashMap::new(), &ids);
    let diff = Diff { removed: ids.into_iter().collect(), ..Default::default() };
    state.store.save_scan(&diff, Some((&state.faces, &state.prefs)))?;
    Ok(json!({ "ok": true }))
}

/// Takes in a file that came back from the safe, so that the next scan finds what was known about it.
pub fn adopt(payload: &str) -> ApiResult {
    let mut item: MediaItem = serde_json::from_str(payload).map_err(|e| format!("bad item: {e}"))?;
    let mut guard = state_mut()?;
    let state = guard.as_mut().unwrap();
    // The scan may have been faster.
    if let Some(known) = state.catalog.items.iter_mut().find(|i| i.path == item.path) {
        known.favorite = item.favorite;
        known.caption = item.caption;
        known.chosen = item.chosen;
        known.apply_details();
        let id = known.id.clone();
        state.save_items(&[id])?;
        return Ok(json!({ "ok": true }));
    }
    item.original_path = item.path.clone();
    let id = item.id.clone();
    state.catalog.items.push(item);
    state.catalog.rebuild_index();
    state.save_items(&[id])?;
    Ok(json!({ "ok": true }))
}

pub fn trash(ids_json: &str, trash_dir: &str) -> ApiResult {
    let ids = parse_ids(ids_json)?;
    fs::create_dir_all(trash_dir).map_err(|e| e.to_string())?;
    let nomedia = Path::new(trash_dir).join(".nomedia");
    if !nomedia.exists() {
        let _ = fs::write(&nomedia, b"");
    }
    let mut guard = state_mut()?;
    let state = guard.as_mut().unwrap();
    let mut moved = Vec::new();
    for id in ids {
        let Some(item) = state.catalog.get(&id).cloned() else { continue };
        if item.trashed {
            continue;
        }
        let ext = Path::new(&item.path)
            .extension()
            .and_then(|e| e.to_str())
            .unwrap_or("");
        let file_name = if ext.is_empty() {
            id.replace(':', "_")
        } else {
            format!("{}.{ext}", id.replace(':', "_"))
        };
        let dest = Path::new(trash_dir).join(&file_name);
        move_file(&item.path, dest.to_str().unwrap_or(""))?;
        if let Some(live) = state.catalog.get_mut(&id) {
            live.trashed = true;
            live.original_path = item.path.clone();
            live.trash_path = dest.to_string_lossy().into_owned();
            live.path = live.trash_path.clone();
            live.mtime = now_ms();
            moved.push(item.path);
        }
        // Saved per file: a later failure must not lose the origin of an already moved one.
        state.save_items(&[id])?;
    }
    Ok(json!({ "ok": true, "moved": moved }))
}

pub fn restore(ids_json: &str) -> ApiResult {
    let ids = parse_ids(ids_json)?;
    let mut guard = state_mut()?;
    let state = guard.as_mut().unwrap();
    let mut restored = Vec::new();
    for id in ids {
        let Some(item) = state.catalog.get(&id).cloned() else { continue };
        if !item.trashed {
            continue;
        }
        let mut dest = PathBuf::from(&item.original_path);
        if dest.exists() {
            dest = unique_path(&dest);
        }
        if let Some(parent) = dest.parent() {
            fs::create_dir_all(parent).map_err(|e| e.to_string())?;
        }
        move_file(&item.trash_path, dest.to_str().unwrap_or(""))?;
        if let Some(live) = state.catalog.get_mut(&id) {
            live.trashed = false;
            live.path = dest.to_string_lossy().into_owned();
            live.trash_path.clear();
            restored.push(live.path.clone());
        }
        state.save_items(&[id])?;
    }
    Ok(json!({ "ok": true, "restored": restored }))
}

pub fn delete_forever(ids_json: &str) -> ApiResult {
    let ids = parse_ids(ids_json)?;
    let mut guard = state_mut()?;
    let state = guard.as_mut().unwrap();
    let failed = state.delete_files(ids)?;
    if failed > 0 {
        return Err(format!("Не удалось удалить файлов: {failed}"));
    }
    Ok(json!({ "ok": true }))
}

pub fn empty_trash() -> ApiResult {
    let mut guard = state_mut()?;
    let state = guard.as_mut().unwrap();
    let ids: Vec<String> = state
        .catalog
        .items
        .iter()
        .filter(|i| i.trashed)
        .map(|i| i.id.clone())
        .collect();
    drop(guard);
    delete_forever(&serde_json::to_string(&ids).unwrap())
}

pub fn trash_list() -> ApiResult {
    let guard = state_mut()?;
    let state = guard.as_ref().unwrap();
    let now = now_ms();
    let mut list = state.catalog.trash_list();
    for entry in list["items"].as_array_mut().into_iter().flatten() {
        let item = entry["id"].as_str().and_then(|id| state.catalog.get(id));
        if let Some(item) = item {
            let left = expires_at(item, state.trash_epoch) - now;
            entry["daysLeft"] = json!((left + DAY_MS - 1).div_euclid(DAY_MS).clamp(0, TRASH_DAYS));
        }
    }
    Ok(list)
}

pub fn copy_item(id: &str, dest_dir: &str) -> ApiResult {
    relocate(id, dest_dir, false)
}

pub fn move_item(id: &str, dest_dir: &str) -> ApiResult {
    relocate(id, dest_dir, true)
}

fn relocate(id: &str, dest_dir: &str, moving: bool) -> ApiResult {
    let mut guard = state_mut()?;
    let state = guard.as_mut().unwrap();
    let item = state.catalog.get(id).cloned().ok_or("item not found")?;
    fs::create_dir_all(dest_dir).map_err(|e| e.to_string())?;
    let dest = unique_path(&Path::new(dest_dir).join(&item.name));
    let saved_id = if moving {
        move_file(&item.path, dest.to_str().unwrap_or(""))?;
        if let Some(live) = state.catalog.get_mut(id) {
            live.path = dest.to_string_lossy().into_owned();
            live.bucket_path = dest_dir.to_string();
            live.bucket = catalog::folder_name(&live.path);
            live.original_path = live.path.clone();
        }
        id.to_string()
    } else {
        fs::copy(&item.path, &dest).map_err(|e| e.to_string())?;
        let mut copy = item.clone();
        copy.id = format!("{}:copy:{}", item.id, now_ms());
        copy.path = dest.to_string_lossy().into_owned();
        copy.original_path = copy.path.clone();
        copy.bucket_path = dest_dir.to_string();
        copy.media_id = 0;
        let copy_id = copy.id.clone();
        state.catalog.items.push(copy);
        state.catalog.rebuild_index();
        copy_id
    };
    state.save_items(&[saved_id])?;
    Ok(json!({ "ok": true, "path": dest.to_string_lossy() }))
}

pub fn rename_item(id: &str, new_name: &str) -> ApiResult {
    let new_name = new_name.trim();
    if new_name.is_empty() || new_name.contains('/') || new_name == "." || new_name == ".." {
        return Err("Недопустимое имя файла".into());
    }
    let mut guard = state_mut()?;
    let state = guard.as_mut().unwrap();
    let item = state.catalog.get(id).cloned().ok_or("item not found")?;
    let dest = Path::new(&item.path)
        .parent()
        .unwrap_or(Path::new("/"))
        .join(new_name);
    if dest.exists() {
        return Err("file already exists".into());
    }
    fs::rename(&item.path, &dest).map_err(|e| e.to_string())?;
    if let Some(live) = state.catalog.get_mut(id) {
        live.path = dest.to_string_lossy().into_owned();
        live.name = new_name.to_string();
        live.original_path = live.path.clone();
    }
    state.save_items(&[id.to_string()])?;
    Ok(json!({ "ok": true, "path": dest.to_string_lossy() }))
}

/// `clock_offset` tells how far the clock of the phone is ahead of UTC.
pub fn stories(now_ms_arg: i64, clock_offset: i64) -> ApiResult {
    catalog::set_clock_offset(clock_offset);
    let guard = state_mut()?;
    let state = guard.as_ref().unwrap();
    let now = if now_ms_arg > 0 { now_ms_arg } else { now_ms() };
    let mut made = stories::generate(&state.catalog, &state.prefs, &state.seen, now);
    for story in made["stories"].as_array_mut().into_iter().flatten() {
        let Some(path) = story["id"].as_str().and_then(|id| state.story_music.get(id)) else { continue };
        // A track that is gone gives way to the usual choice.
        let track = state.catalog.items.iter().find(|i| i.kind == "audio" && !i.trashed && i.path == *path);
        if path.is_empty() || track.is_some() {
            story["musicId"] = json!(track.map(|t| &t.id));
            story["musicPath"] = json!(track.map(|t| &t.path));
        }
    }
    Ok(made)
}

/// `path` is the file with the music, or empty for silence.
pub fn set_story_music(id: &str, path: &str) -> ApiResult {
    let mut guard = state_mut()?;
    let state = guard.as_mut().unwrap();
    state.story_music.insert(id.to_string(), path.to_string());
    state.store.save_meta("story_music", &state.story_music)?;
    Ok(json!({ "ok": true }))
}

#[derive(serde::Deserialize)]
struct ChosenDate {
    id: String,
    /// None goes back to what the file says; the next scan finds that out.
    taken: Option<i64>,
}

pub fn set_dates(payload: &str) -> ApiResult {
    let dates: Vec<ChosenDate> = serde_json::from_str(payload).map_err(|e| format!("bad dates: {e}"))?;
    let mut guard = state_mut()?;
    let state = guard.as_mut().unwrap();
    let mut ids = Vec::new();
    for ChosenDate { id, taken } in dates {
        let Some(item) = state.catalog.get_mut(&id) else { continue };
        item.chosen = taken;
        item.apply_details();
        ids.push(id);
    }
    ids.extend(state.catalog.infer_days());
    state.save_items(&ids)?;
    Ok(json!({ "ok": true }))
}

/// Photos and videos that nobody knows the day of.
pub fn undated_items() -> ApiResult {
    let guard = state_mut()?;
    let mut items: Vec<&MediaItem> = guard
        .as_ref()
        .unwrap()
        .catalog
        .items
        .iter()
        .filter(|i| (i.kind == "image" || i.kind == "video") && !i.trashed && !i.hidden && i.undated())
        // Before the file has been looked into, there is still hope.
        .filter(|i| i.details.is_some())
        .collect();
    items.sort_by(|a, b| b.taken.cmp(&a.taken).then(a.name.cmp(&b.name)));
    Ok(Catalog::page(&items, 0, usize::MAX))
}

pub fn story_seen(id: &str, now: i64) -> ApiResult {
    let mut guard = state_mut()?;
    let state = guard.as_mut().unwrap();
    // Nothing older matters any more: stories return earlier or never.
    state.seen.retain(|_, at| now - *at < 400 * DAY_MS);
    state.seen.insert(id.to_string(), now);
    state.store.save_meta("stories_seen", &state.seen)?;
    Ok(json!({ "ok": true }))
}

pub fn story_items(ids_json: &str) -> ApiResult {
    let ids = parse_ids(ids_json)?;
    let guard = state_mut()?;
    let catalog = &guard.as_ref().unwrap().catalog;
    let items: Vec<Value> = ids
        .iter()
        .filter_map(|id| catalog.get(id).map(item_json))
        .collect();
    Ok(json!({ "items": items }))
}

pub fn audio_folders() -> ApiResult {
    let guard = state_mut()?;
    let state = guard.as_ref().unwrap();
    let folders = state.catalog.folders("audio");
    let mut out = Vec::new();
    if let Some(arr) = folders["folders"].as_array() {
        for folder in arr {
            let path = folder["path"].as_str().unwrap_or("");
            out.push(json!({
                "path": path,
                "name": folder["name"],
                "count": folder["count"],
                "coverPath": folder["coverPath"],
                "storiesEnabled": state.prefs.folder_enabled(path),
            }));
        }
    }
    Ok(json!({ "folders": out }))
}

pub fn set_folder_stories(path: &str, enabled: bool) -> ApiResult {
    let mut guard = state_mut()?;
    let state = guard.as_mut().unwrap();
    state.prefs.set_folder(path, enabled);
    state.store.save_prefs(&state.prefs)?;
    Ok(json!({ "ok": true }))
}

pub fn set_track_stories(id: &str, enabled: bool) -> ApiResult {
    let mut guard = state_mut()?;
    let state = guard.as_mut().unwrap();
    state.prefs.set_track(id, enabled);
    state.store.save_prefs(&state.prefs)?;
    Ok(json!({ "ok": true }))
}

pub fn track_story_enabled(id: &str) -> ApiResult {
    let guard = state_mut()?;
    let state = guard.as_ref().unwrap();
    let item = state.catalog.get(id).ok_or("item not found")?;
    let folder = if item.bucket_path.is_empty() {
        catalog::parent_dir(&item.path)
    } else {
        item.bucket_path.clone()
    };
    Ok(json!({
        "enabled": state.prefs.track_enabled(id, &folder),
        "folderEnabled": state.prefs.folder_enabled(&folder),
        "folder": folder,
    }))
}

pub fn ingest_faces(payload: &str) -> ApiResult {
    let batch = faces::parse_batch(payload)?;
    let mut guard = state_mut()?;
    let state = guard.as_mut().unwrap();
    let before = state.faces.people.clone();
    let count = state.faces.ingest(&batch);
    state
        .store
        .save_faces(&batch.faces, &batch.media_ids, &before, &state.faces.people)?;
    Ok(json!({ "ok": true, "faces": count, "people": state.faces.people.len() }))
}

pub fn people() -> ApiResult {
    let guard = state_mut()?;
    let state = guard.as_ref().unwrap();
    Ok(state.faces.people_json(&state.catalog))
}

pub fn person_items(person_id: &str) -> ApiResult {
    let guard = state_mut()?;
    let state = guard.as_ref().unwrap();
    let ids = state.faces.person_media_ids(person_id);
    let mut items: Vec<&MediaItem> = ids.iter().filter_map(|id| state.catalog.get(id)).filter(|i| !i.trashed && !i.hidden).collect();
    items.sort_by(|a, b| b.taken.cmp(&a.taken).then(a.name.cmp(&b.name)));
    let items: Vec<Value> = items.into_iter().map(item_json).collect();
    Ok(json!({ "items": items }))
}

pub fn name_person(id: &str, name: &str) -> ApiResult {
    let mut guard = state_mut()?;
    let state = guard.as_mut().unwrap();
    state.edit_people(|f| f.name_person(id, name))?;
    Ok(json!({ "ok": true }))
}

pub fn hide_person(id: &str, hidden: bool) -> ApiResult {
    let mut guard = state_mut()?;
    let state = guard.as_mut().unwrap();
    state.edit_people(|f| f.hide_person(id, hidden))?;
    Ok(json!({ "ok": true }))
}

pub fn merge_people(ids_json: &str) -> ApiResult {
    let ids = parse_ids(ids_json)?;
    let mut guard = state_mut()?;
    let state = guard.as_mut().unwrap();
    let id = state.edit_people(|f| f.merge(&ids))?;
    Ok(json!({ "ok": true, "id": id }))
}

pub fn split_media(person_id: &str, ids_json: &str) -> ApiResult {
    let ids = parse_ids(ids_json)?;
    let mut guard = state_mut()?;
    let state = guard.as_mut().unwrap();
    let id = state.edit_people(|f| f.split_media(person_id, &ids))?;
    Ok(json!({ "ok": true, "id": id }))
}

pub fn faces_for_media(media_id: &str) -> ApiResult {
    let guard = state_mut()?;
    Ok(guard.as_ref().unwrap().faces.faces_for_media(media_id))
}

pub fn pending_faces(limit: i32) -> ApiResult {
    let guard = state_mut()?;
    let state = guard.as_ref().unwrap();
    Ok(state.faces.pending_media_ids(&state.catalog, limit.max(1) as usize))
}

/// Photos and videos whose capture date and place have not been read from the file yet.
pub fn pending_details(with_place: bool, limit: i32) -> ApiResult {
    let guard = state_mut()?;
    let items: Vec<Value> = guard
        .as_ref()
        .unwrap()
        .catalog
        .items
        .iter()
        .filter(|i| i.needs_details(with_place))
        .take(limit.max(1) as usize)
        .map(|i| json!({ "id": i.id, "path": i.path, "kind": i.kind, "mtime": i.mtime, "size": i.size }))
        .collect();
    Ok(json!({ "items": items }))
}

#[derive(serde::Deserialize)]
struct ReadDetails {
    id: String,
    #[serde(flatten)]
    details: Details,
}

/// Stores what was read; returns how many entries now look different.
pub fn save_details(payload: &str) -> ApiResult {
    let read: Vec<ReadDetails> = serde_json::from_str(payload).map_err(|e| format!("bad details: {e}"))?;
    let latest = now_ms() + DAY_MS;
    let mut guard = state_mut()?;
    let state = guard.as_mut().unwrap();
    let (mut ids, mut changed) = (Vec::new(), 0);
    for ReadDetails { id, mut details } in read {
        let Some(item) = state.catalog.get_mut(&id) else { continue };
        // The file was replaced while it was being read: the next round takes the new one.
        if item.trashed || item.mtime != details.mtime || item.size != details.size {
            continue;
        }
        // A camera with a dead battery writes a made-up date.
        details.taken = details.taken.filter(|t| (EARLIEST_PHOTO..=latest).contains(t));
        let before = (item.taken, item.lat, item.lon);
        item.details = Some(details);
        item.apply_details();
        changed += (before != (item.taken, item.lat, item.lon)) as usize;
        ids.push(id);
    }
    let saved = ids.len();
    let inferred = state.catalog.infer_days();
    changed += inferred.len();
    ids.extend(inferred);
    state.save_items(&ids)?;
    Ok(json!({ "saved": saved, "changed": changed }))
}

/// Photos without a fingerprint, the newest first.
pub fn pending_looks(limit: i32) -> ApiResult {
    let guard = state_mut()?;
    let catalog = &guard.as_ref().unwrap().catalog;
    let mut items: Vec<&MediaItem> = catalog
        .items
        .iter()
        .filter(|i| similar::wanted(i) && !i.look.as_ref().is_some_and(|l| l.mtime == i.mtime && l.size == i.size))
        .collect();
    let left = items.len();
    items.sort_by_key(|i| std::cmp::Reverse(i.taken));
    items.truncate(limit.max(1) as usize);
    let items: Vec<Value> =
        items.iter().map(|i| json!({ "id": i.id, "path": i.path, "mtime": i.mtime, "size": i.size })).collect();
    Ok(json!({ "items": items, "left": left }))
}

#[derive(serde::Deserialize)]
struct SeenLook {
    id: String,
    #[serde(flatten)]
    look: Look,
}

pub fn save_looks(payload: &str) -> ApiResult {
    let seen: Vec<SeenLook> = serde_json::from_str(payload).map_err(|e| format!("bad looks: {e}"))?;
    let mut guard = state_mut()?;
    let state = guard.as_mut().unwrap();
    let mut ids = Vec::new();
    for SeenLook { id, look } in seen {
        let Some(item) = state.catalog.get_mut(&id) else { continue };
        if item.mtime == look.mtime && item.size == look.size {
            item.look = Some(look);
            ids.push(id);
        }
    }
    state.save_items(&ids)?;
    Ok(json!({ "saved": ids.len() }))
}

/// Photos whose text was not read yet: screenshots first, as they mostly have some, then the newest.
pub fn pending_words(limit: i32) -> ApiResult {
    let guard = state_mut()?;
    let mut items: Vec<&MediaItem> = guard
        .as_ref()
        .unwrap()
        .catalog
        .items
        .iter()
        .filter(|i| i.kind == "image" && !i.trashed && !i.hidden && !catalog::is_tiny(i))
        .filter(|i| !i.words.as_ref().is_some_and(|w| w.mtime == i.mtime && w.size == i.size))
        .collect();
    let left = items.len();
    items.sort_by_cached_key(|i| (!catalog::is_screenshot(i), std::cmp::Reverse(i.taken)));
    items.truncate(limit.max(1) as usize);
    let items: Vec<Value> =
        items.iter().map(|i| json!({ "id": i.id, "path": i.path, "mtime": i.mtime, "size": i.size })).collect();
    Ok(json!({ "items": items, "left": left }))
}

#[derive(serde::Deserialize)]
struct ReadWords {
    id: String,
    mtime: i64,
    size: u64,
    text: String,
}

/// Stores the text of one photo and returns it as it was stored.
pub fn save_words(payload: &str) -> ApiResult {
    let ReadWords { id, mtime, size, text } = serde_json::from_str(payload).map_err(|e| format!("bad words: {e}"))?;
    let words: Words = serde_json::from_value(json!({ "mtime": mtime, "size": size, "text": text })).map_err(|e| e.to_string())?;
    let text = words.text.clone();
    let mut guard = state_mut()?;
    let state = guard.as_mut().unwrap();
    let mut saved = false;
    if let Some(item) = state.catalog.get_mut(&id).filter(|i| i.mtime == mtime && i.size == size) {
        item.words = Some(words);
        saved = true;
        state.save_items(&[id])?;
    }
    Ok(json!({ "saved": saved, "text": text }))
}

/// The text of a photo; `known` is false if it was not read yet.
pub fn words(id: &str) -> ApiResult {
    let mut guard = state_mut()?;
    let item = guard.as_mut().unwrap().catalog.get_mut(id).ok_or("Файл не найден")?;
    let words = item.words.as_ref().filter(|w| w.mtime == item.mtime && w.size == item.size);
    Ok(json!({ "known": words.is_some(), "text": words.map_or("", |w| w.text.as_str()), "path": item.path, "mtime": item.mtime, "size": item.size }))
}

/// Text that was read from a picture, with every word in letters of one alphabet.
pub fn tidy_words(text: &str) -> ApiResult {
    Ok(json!({ "text": tidy(text) }))
}

fn with_texts<T>(work: impl FnOnce(&Texts) -> Result<T, String>) -> Result<T, String> {
    let guard = TEXTS.lock().unwrap_or_else(|e| e.into_inner());
    work(guard.as_ref().ok_or("Поиск внутри документов недоступен")?)
}

fn stamp(item: &MediaItem) -> Stamp {
    Stamp { mtime: item.mtime, size: item.size as i64 }
}

/// The next document to be read, the newest first. Asking for it counts as an attempt to read it.
pub fn next_text() -> ApiResult {
    let guard = state_mut()?;
    let catalog = &guard.as_ref().unwrap().catalog;
    with_texts(|texts| {
        let known = texts.known()?;
        let waiting: Vec<&MediaItem> = catalog
            .items
            .iter()
            .filter(|i| i.kind == "document" && !i.trashed && !i.hidden && known.get(&i.id) != Some(&stamp(i)))
            .collect();
        let Some(item) = waiting.iter().max_by_key(|i| i.mtime) else {
            let ids = catalog.items.iter().chain(&catalog.missing).filter(|i| i.kind == "document").map(|i| i.id.as_str()).collect();
            texts.keep(&ids)?;
            return Ok(json!({ "left": 0 }));
        };
        texts.begin(&item.id, stamp(item))?;
        Ok(json!({ "left": waiting.len(), "id": item.id, "path": item.path, "mtime": item.mtime, "size": item.size }))
    })
}

#[derive(serde::Deserialize)]
struct ReadText {
    id: String,
    mtime: i64,
    size: i64,
    pages: Vec<String>,
}

pub fn save_text(payload: &str) -> ApiResult {
    let read: ReadText = serde_json::from_str(payload).map_err(|e| format!("bad text: {e}"))?;
    with_texts(|texts| texts.save(&read.id, Stamp { mtime: read.mtime, size: read.size }, &read.pages))?;
    Ok(json!({ "ok": true }))
}

/// The pages of a document; `known` is false if this version of the file was not read yet.
pub fn text_pages(id: &str, mtime: i64, size: i64) -> ApiResult {
    let pages = with_texts(|texts| texts.pages(id, Stamp { mtime, size }))?;
    Ok(json!({ "known": pages.is_some(), "pages": pages.unwrap_or_default() }))
}

pub fn find_texts(query: &str) -> ApiResult {
    Ok(json!({ "found": with_texts(|texts| texts.find(query))? }))
}

pub fn playlists() -> ApiResult {
    let guard = state_mut()?;
    Ok(json!({ "playlists": guard.as_ref().unwrap().playlists }))
}

/// Changes a playlist, or makes a new one if `id` is empty. `payload` is an [`Edit`].
pub fn edit_playlist(id: &str, payload: &str) -> ApiResult {
    let edit: Edit = serde_json::from_str(payload).map_err(|e| format!("bad playlist: {e}"))?;
    let mut guard = state_mut()?;
    let state = guard.as_mut().unwrap();
    let mut lists = state.playlists.clone();
    if id.is_empty() {
        let mut stamp = now_ms();
        while lists.iter().any(|p| p.id == stamp.to_string()) {
            stamp += 1;
        }
        lists.push(Playlist { id: stamp.to_string(), name: "Плейлист".into(), tracks: Vec::new() });
    }
    let list = if id.is_empty() { lists.last_mut() } else { lists.iter_mut().find(|p| p.id == id) };
    let list = list.ok_or("Плейлист не найден")?;
    let added = list.apply(edit);
    let id = list.id.clone();
    state.store.save_meta("playlists", &lists)?;
    state.playlists = lists;
    Ok(json!({ "id": id, "added": added }))
}

pub fn delete_playlist(id: &str) -> ApiResult {
    let mut guard = state_mut()?;
    let state = guard.as_mut().unwrap();
    let lists: Vec<Playlist> = state.playlists.iter().filter(|p| p.id != id).cloned().collect();
    state.store.save_meta("playlists", &lists)?;
    state.playlists = lists;
    Ok(json!({ "ok": true }))
}

/// Writes a copy of all that the user has put in to `path`.
pub fn back_up(path: &str) -> ApiResult {
    let copy = {
        let mut guard = state_mut()?;
        backup::make(&guard.as_mut().unwrap().parts(), now_ms())
    };
    let mut file = BufWriter::new(fs::File::create(path).map_err(|e| e.to_string())?);
    serde_json::to_writer(&mut file, &copy).map_err(|e| e.to_string())?;
    file.flush().map_err(|e| e.to_string())?;
    Ok(json!({ "ok": true }))
}

/// Whether a copy is worth making: see [`backup::worth`].
pub fn backup_worth() -> ApiResult {
    let mut guard = state_mut()?;
    let (count, mark) = backup::worth(&guard.as_mut().unwrap().parts());
    Ok(json!({ "count": count, "mark": mark }))
}

/// Adds what is in such a copy to what is here.
pub fn load_backup(path: &str) -> ApiResult {
    let file = fs::File::open(path).map_err(|e| e.to_string())?;
    let copy: Backup = serde_json::from_reader(BufReader::new(file)).map_err(|_| "Файл копии повреждён")?;
    backup::check(&copy)?;
    let mut guard = state_mut()?;
    let state = guard.as_mut().unwrap();
    let report = backup::load(&copy, &mut state.parts());
    let diff = Diff { changed: report.changed, ..Default::default() };
    state.store.save_scan(&diff, Some((&state.faces, &state.prefs)))?;
    state.store.save_meta("playlists", &state.playlists)?;
    state.store.save_meta("stories_seen", &state.seen)?;
    state.store.save_meta("story_music", &state.story_music)?;
    Ok(json!({ "found": report.found, "lost": report.lost, "made": copy.made }))
}

pub fn similar() -> ApiResult {
    // Compared outside the lock: the lists on the screen must not wait for it.
    let items: Vec<MediaItem> = {
        let guard = state_mut()?;
        guard.as_ref().unwrap().catalog.items.iter().filter(|i| similar::wanted(i)).cloned().collect()
    };
    let groups: Vec<Value> = similar::groups(items.iter())
        .iter()
        .map(|g| json!({ "copies": g.copies, "items": g.items.iter().map(|i| item_json(i)).collect::<Vec<_>>() }))
        .collect();
    Ok(json!({ "groups": groups }))
}

pub fn hidden_items() -> ApiResult {
    let guard = state_mut()?;
    let mut items: Vec<&MediaItem> = guard
        .as_ref()
        .unwrap()
        .catalog
        .items
        .iter()
        .filter(|i| i.hidden && !i.trashed)
        .collect();
    items.sort_by(|a, b| b.taken.cmp(&a.taken).then(a.name.cmp(&b.name)));
    Ok(Catalog::page(&items, 0, usize::MAX))
}

pub fn favorites(kind: &str) -> ApiResult {
    let guard = state_mut()?;
    let mut items: Vec<&MediaItem> = guard
        .as_ref()
        .unwrap()
        .catalog
        .items
        .iter()
        .filter(|i| i.favorite && !i.trashed && !i.hidden)
        .filter(|i| kind.is_empty() || i.kind == kind)
        .collect();
    items.sort_by(|a, b| b.taken.cmp(&a.taken).then(a.name.cmp(&b.name)));
    Ok(Catalog::page(&items, 0, usize::MAX))
}

fn move_file(from: &str, to: &str) -> Result<(), String> {
    if from.is_empty() || to.is_empty() {
        return Err("empty path".into());
    }
    if fs::rename(from, to).is_ok() {
        return Ok(());
    }
    fs::copy(from, to).map_err(|e| e.to_string())?;
    fs::remove_file(from).map_err(|e| e.to_string())?;
    Ok(())
}

fn unique_path(path: &Path) -> PathBuf {
    if !path.exists() {
        return path.to_path_buf();
    }
    let stem = path.file_stem().and_then(|s| s.to_str()).unwrap_or("file");
    let ext = path.extension().and_then(|s| s.to_str()).unwrap_or("");
    let parent = path.parent().unwrap_or(Path::new("/"));
    for i in 1..10_000 {
        let name = if ext.is_empty() {
            format!("{stem} ({i})")
        } else {
            format!("{stem} ({i}).{ext}")
        };
        let candidate = parent.join(name);
        if !candidate.exists() {
            return candidate;
        }
    }
    path.to_path_buf()
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::env;
    use std::sync::atomic::{AtomicU32, Ordering};

    /// The core keeps global state, so tests that use it run one at a time.
    static SERIAL: Mutex<()> = Mutex::new(());
    static COUNTER: AtomicU32 = AtomicU32::new(0);

    fn temp() -> PathBuf {
        let n = COUNTER.fetch_add(1, Ordering::Relaxed);
        let dir = env::temp_dir().join(format!("rallery-test-{}-{n}", std::process::id()));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(&dir).unwrap();
        dir
    }

    fn scan(dir: &Path, n: usize) -> String {
        let items: Vec<Value> = (0..n)
            .map(|i| json!({"id": format!("image:{i}"), "path": dir.join(format!("{i}.jpg")), "name": format!("{i}.jpg"),
                "kind": "image", "taken": 1_700_000_000_000i64 + i as i64}))
            .collect();
        json!({ "items": items }).to_string()
    }

    fn start(dir: &Path) -> Value {
        setup(dir.to_str().unwrap()).unwrap()
    }

    #[test]
    fn flags_and_trash_survive_restart_and_rescan() {
        let _serial = SERIAL.lock().unwrap_or_else(|e| e.into_inner());
        let dir = temp();
        start(&dir);
        ingest_catalog(&scan(&dir, 3)).unwrap();
        fs::write(dir.join("1.jpg"), b"x").unwrap();
        set_favorite(r#"["image:0"]"#, true).unwrap();
        trash(r#"["image:1"]"#, dir.join("trash").to_str().unwrap()).unwrap();
        start(&dir);
        ingest_catalog(&scan(&dir, 1)).unwrap();
        assert_eq!(favorites("").unwrap()["total"], 1);
        assert_eq!(list_items("image", "", "[]", 0, 50, false).unwrap()["total"], 1);
        // Everything vanishes for a while; the flag comes back with the file even after a restart.
        ingest_catalog(r#"{"items":[]}"#).unwrap();
        start(&dir);
        assert_eq!(favorites("").unwrap()["total"], 0);
        ingest_catalog(&scan(&dir, 1)).unwrap();
        assert_eq!(favorites("").unwrap()["total"], 1);
        restore(r#"["image:1"]"#).unwrap();
        assert!(dir.join("1.jpg").exists());
        start(&dir);
        assert_eq!(list_items("image", "", "[]", 0, 50, false).unwrap()["total"], 2);
        let _ = fs::remove_dir_all(dir);
    }

    #[test]
    fn imports_legacy_json() {
        let _serial = SERIAL.lock().unwrap_or_else(|e| e.into_inner());
        let dir = temp();
        fs::write(
            dir.join("catalog.json"),
            r#"{"items":[{"id":"image:1","path":"/a.jpg","name":"a.jpg","kind":"image","favorite":true}]}"#,
        )
        .unwrap();
        fs::write(dir.join("music_prefs.json"), r#"{"folders":{"/Music":false},"tracks":{}}"#).unwrap();
        fs::write(
            dir.join("faces.json"),
            r#"{"faces":[{"key":"image:1:0","mediaId":"image:1","index":0,"embedding":[0.6,0.8]},
                         {"key":"image:1:1","mediaId":"image:1","index":1,"embedding":[0.8,-0.6]}],
                "people":[{"id":"person-1","faceKeys":["image:1:0"]},{"id":"person-1","name":"Аня","faceKeys":["image:1:1"]}],
                "indexedMedia":["image:1"]}"#,
        )
        .unwrap();
        assert_eq!(start(&dir)["warning"], Value::Null);
        for _ in 0..2 {
            assert_eq!(favorites("").unwrap()["total"], 1);
            let people = people().unwrap();
            assert_eq!(people["people"].as_array().unwrap().len(), 2);
            assert_ne!(people["people"][0]["id"], people["people"][1]["id"]);
            assert_eq!(pending_faces(5).unwrap()["remaining"], 0);
            assert!(!lock().as_ref().unwrap().prefs.folder_enabled("/Music"));
            assert!(!dir.join("catalog.json").exists() && dir.join("catalog.json.old").exists());
            start(&dir);
        }
        let _ = fs::remove_dir_all(dir);
    }

    #[test]
    fn damaged_database_is_restored_from_backup() {
        let _serial = SERIAL.lock().unwrap_or_else(|e| e.into_inner());
        let dir = temp();
        start(&dir);
        ingest_catalog(&scan(&dir, 3)).unwrap();
        set_favorite(r#"["image:0"]"#, true).unwrap();
        fs::remove_file(dir.join("rallery.db.bak")).unwrap();
        ingest_catalog(&scan(&dir, 3)).unwrap();
        *lock() = None;
        fs::write(dir.join("rallery.db"), vec![7u8; 8192]).unwrap();
        assert!(start(&dir)["warning"].as_str().unwrap().contains("резервной"));
        assert_eq!(favorites("").unwrap()["total"], 1);
        // Without a backup the app still starts, and says so.
        *lock() = None;
        fs::remove_file(dir.join("rallery.db.bak")).unwrap();
        fs::write(dir.join("rallery.db"), vec![7u8; 8192]).unwrap();
        assert!(start(&dir)["warning"].is_string());
        let _ = fs::remove_dir_all(dir);
    }

    #[test]
    fn trash_is_cleaned_after_thirty_days() {
        let _serial = SERIAL.lock().unwrap_or_else(|e| e.into_inner());
        let dir = temp();
        start(&dir);
        ingest_catalog(&scan(&dir, 3)).unwrap();
        for name in ["0.jpg", "1.jpg", "2.jpg"] {
            fs::write(dir.join(name), b"x").unwrap();
        }
        let bin = dir.join("trash");
        trash(r#"["image:0","image:1"]"#, bin.to_str().unwrap()).unwrap();
        assert_eq!(trash_list().unwrap()["items"][0]["daysLeft"], 30);

        let age = |id: &str, days: i64| {
            let mut guard = lock();
            guard.as_mut().unwrap().catalog.get_mut(id).unwrap().mtime = now_ms() - days * DAY_MS;
        };
        age("image:0", 31);
        age("image:1", 29);
        // The clean-up has only just appeared on this phone: old files get their full thirty days.
        assert_eq!(ingest_catalog(&scan(&dir, 3)).unwrap()["changed"], 0);
        assert_eq!(trash_list().unwrap()["count"], 2);

        lock().as_mut().unwrap().trash_epoch = 0;
        assert_eq!(ingest_catalog(&scan(&dir, 3)).unwrap()["changed"], 1);
        let left = trash_list().unwrap();
        assert_eq!((&left["count"], &left["items"][0]["daysLeft"]), (&json!(1), &json!(1)));
        assert!(!bin.join("image_0.jpg").exists() && bin.join("image_1.jpg").exists() && dir.join("2.jpg").exists());
        let _ = fs::remove_dir_all(dir);
    }

    #[test]
    fn trash_epoch_is_kept_between_starts() {
        let _serial = SERIAL.lock().unwrap_or_else(|e| e.into_inner());
        let dir = temp();
        start(&dir);
        let first = lock().as_ref().unwrap().trash_epoch;
        std::thread::sleep(std::time::Duration::from_millis(5));
        start(&dir);
        assert_eq!(lock().as_ref().unwrap().trash_epoch, first);
        let _ = fs::remove_dir_all(dir);
    }

    #[test]
    fn details_from_the_file_fill_gaps_and_survive() {
        let _serial = SERIAL.lock().unwrap_or_else(|e| e.into_inner());
        let dir = temp();
        start(&dir);
        let scan = |mtime: i64| {
            json!({"items": [
                {"id": "image:1", "path": "/a.jpg", "name": "a.jpg", "kind": "image", "size": 5, "mtime": mtime, "taken": mtime},
                {"id": "image:2", "path": "/b.jpg", "name": "b.jpg", "kind": "image", "size": 5, "mtime": 9, "taken": 1_600_000_000_000i64, "dated": true},
                {"id": "document:3", "path": "/c.txt", "name": "c.txt", "kind": "document"},
            ]})
            .to_string()
        };
        let pending = |place| pending_details(place, 10).unwrap()["items"].as_array().unwrap().len();
        let read = |id: &str, mtime: i64, place: bool, taken: i64| {
            json!([{"id": id, "mtime": mtime, "size": 5, "withPlace": place, "taken": taken,
                "lat": place.then_some(55.5), "lon": place.then_some(37.5)}])
            .to_string()
        };
        let first = 1_700_000_000_000i64;
        ingest_catalog(&scan(first)).unwrap();
        assert_eq!(pending(false), 2);
        let taken = 1_500_000_000_000i64;
        assert_eq!(save_details(&read("image:1", first, false, taken)).unwrap()["changed"], 1);
        // The date in the file wins over a very different one from the system.
        save_details(&read("image:2", 9, true, taken)).unwrap();
        assert_eq!((pending(false), pending(true)), (0, 1));
        save_details(&read("image:1", first, true, taken)).unwrap();
        for _ in 0..2 {
            assert_eq!(ingest_catalog(&scan(first)).unwrap()["changed"], 0);
            assert_eq!((item("image:1").unwrap()["taken"].clone(), pending(true)), (json!(taken), 0));
            let second = item("image:2").unwrap();
            assert_eq!((&second["taken"], &second["lat"]), (&json!(taken), &json!(55.5)));
            start(&dir);
        }
        // An edited file is read again, and until then its old details do not count.
        ingest_catalog(&scan(first + 5)).unwrap();
        assert_eq!((item("image:1").unwrap()["taken"].clone(), pending(true)), (json!(first + 5), 1));
        assert_eq!(save_details(&read("image:1", first, true, taken)).unwrap()["saved"], 0);
        assert_eq!(save_details(&read("image:1", first + 5, true, 0)).unwrap()["changed"], 1);
        assert_eq!(item("image:1").unwrap()["taken"], first + 5);
        let _ = fs::remove_dir_all(dir);
    }

    #[test]
    fn a_date_set_by_hand_stays() {
        let _serial = SERIAL.lock().unwrap_or_else(|e| e.into_inner());
        let dir = temp();
        start(&dir);
        let scan = |size: i64| {
            json!({"items": [{"id": "image:1", "path": "/a.jpg", "name": "a.jpg", "kind": "image", "size": size, "mtime": 1_700_000_000_000i64}]}).to_string()
        };
        let taken = || item("image:1").unwrap()["taken"].clone();
        let undated = || undated_items().unwrap()["total"].clone();
        ingest_catalog(&scan(5)).unwrap();
        assert_eq!(undated(), 0);
        save_details(&json!([{"id": "image:1", "mtime": 1_700_000_000_000i64, "size": 5, "withPlace": true}]).to_string()).unwrap();
        assert_eq!(undated(), 1);
        set_dates(r#"[{"id": "image:1", "taken": 1500000000000}, {"id": "gone", "taken": 1}]"#).unwrap();
        assert_eq!((taken(), undated()), (json!(1_500_000_000_000i64), json!(0)));
        // Through a restart and a change of the file as well.
        start(&dir);
        ingest_catalog(&scan(6)).unwrap();
        assert_eq!((taken(), item("image:1").unwrap()["chosen"].clone()), (json!(1_500_000_000_000i64), json!(true)));
        set_dates(r#"[{"id": "image:1", "taken": null}]"#).unwrap();
        ingest_catalog(&scan(6)).unwrap();
        assert_eq!(taken(), 1_700_000_000_000i64);
        let _ = fs::remove_dir_all(dir);
    }

    #[test]
    fn music_keeps_its_tags() {
        let _serial = SERIAL.lock().unwrap_or_else(|e| e.into_inner());
        let dir = temp();
        start(&dir);
        let file = json!({"id": "audio:1", "path": "/m/1.mp3", "name": "Song", "kind": "audio"});
        ingest_catalog(&json!({ "items": [file.clone()] }).to_string()).unwrap();
        assert_eq!(item("audio:1").unwrap()["artist"], Value::Null);
        // A library saved by an older version gets the tags with the next scan.
        let mut tagged = file;
        (tagged["artist"], tagged["album"], tagged["track"]) = ("Кино".into(), "Ночь".into(), 3.into());
        assert_eq!(ingest_catalog(&json!({ "items": [tagged] }).to_string()).unwrap()["changed"], 1);
        start(&dir);
        let read = item("audio:1").unwrap();
        assert_eq!((&read["artist"], &read["album"], &read["track"]), (&json!("Кино"), &json!("Ночь"), &json!(3)));
        let _ = fs::remove_dir_all(dir);
    }

    #[test]
    fn shots_between_two_of_one_day_are_dated() {
        let _serial = SERIAL.lock().unwrap_or_else(|e| e.into_inner());
        let dir = temp();
        start(&dir);
        let (day, copied) = (1_556_960_000_000i64, 1_700_000_000_000i64);
        let names = ["DSC_0101", "DSC_0102", "DSC_0104", "DSC_0105", "DSC_0109", "DSC_0400", "IMG_0103", "Снимок0103"];
        let scan = || {
            let file = |name: &str| json!({"id": name, "path": format!("/d/{name}.jpg"), "name": name, "kind": "image", "size": 5, "mtime": copied});
            json!({ "items": names.map(file) }).to_string()
        };
        let read = |name: &str, taken: Option<i64>| {
            save_details(&json!([{"id": name, "mtime": copied, "size": 5, "withPlace": true, "taken": taken}]).to_string()).unwrap()
        };
        let taken = |name: &str| item(name).unwrap()["taken"].as_i64().unwrap();
        ingest_catalog(&scan()).unwrap();
        for name in names {
            read(name, None);
        }
        assert_eq!(undated_items().unwrap()["total"], 8);
        read("DSC_0101", Some(day));
        // The next known shot is from another day.
        read("DSC_0109", Some(day + 2 * DAY_MS));
        assert_eq!(taken("DSC_0102"), copied);
        assert_eq!(read("DSC_0105", Some(day + 4000))["changed"], 3);
        for _ in 0..2 {
            assert_eq!((taken("DSC_0102"), taken("DSC_0104")), (day + 1000, day + 3000));
            assert_eq!(item("DSC_0102").unwrap()["inferred"], true);
            for other in ["DSC_0400", "IMG_0103", "Снимок0103"] {
                assert_eq!(taken(other), copied);
            }
            start(&dir);
            assert_eq!(ingest_catalog(&scan()).unwrap()["changed"], 0);
        }
        // A neighbour that turns out to be from another day takes the guess back, and a date by hand counts more.
        set_dates(&json!([{"id": "DSC_0104", "taken": day + 9000}, {"id": "DSC_0105", "taken": day + 3 * DAY_MS}]).to_string()).unwrap();
        assert_eq!((taken("DSC_0102"), taken("DSC_0104")), (day + 3000, day + 9000));
        set_dates(&json!([{"id": "DSC_0104", "taken": null}]).to_string()).unwrap();
        assert_eq!((taken("DSC_0102"), item("DSC_0102").unwrap()["inferred"].clone()), (copied, Value::Null));
        let _ = fs::remove_dir_all(dir);
    }

    #[test]
    fn a_story_keeps_the_music_chosen_for_it() {
        let _serial = SERIAL.lock().unwrap_or_else(|e| e.into_inner());
        let dir = temp();
        start(&dir);
        let now = 1_766_275_200_000i64;
        let mut items: Vec<Value> = (0..5)
            .map(|n| json!({"id": format!("image:{n}"), "path": format!("/{n}.jpg"), "name": "a", "kind": "image", "taken": now - n * 1000, "mtime": 9, "dated": true, "width": 900, "height": 900}))
            .collect();
        items.extend((0..3).map(|n| json!({"id": format!("audio:{n}"), "path": format!("/{n}.mp3"), "name": "a", "kind": "audio"})));
        ingest_catalog(&json!({ "items": items }).to_string()).unwrap();
        let first = || stories(now, 0).unwrap()["stories"][0].clone();
        let id = first()["id"].as_str().unwrap().to_string();
        assert!(first()["musicPath"].is_string());
        for n in 0..3 {
            set_story_music(&id, &format!("/{n}.mp3")).unwrap();
            start(&dir);
            assert_eq!(first()["musicId"], format!("audio:{n}"));
        }
        set_story_music(&id, "").unwrap();
        assert!(first()["musicPath"].is_null());
        set_story_music(&id, "/gone.mp3").unwrap();
        assert!(first()["musicPath"].is_string());
        let _ = fs::remove_dir_all(dir);
    }

    #[test]
    fn text_in_photos_is_found() {
        let _serial = SERIAL.lock().unwrap_or_else(|e| e.into_inner());
        let dir = temp();
        start(&dir);
        let scan = |mtime: i64| {
            let item = |n: i64, name: &str| json!({"id": format!("image:{n}"), "path": format!("/p/{name}"), "name": name, "kind": "image",
                "taken": 1_680_700_000_000i64 + n, "mtime": mtime, "size": 5, "width": 1000, "height": 1000});
            json!({"items": [item(1, "Screenshot_1.png"), item(2, "a.jpg"), item(3, "b.jpg")]}).to_string()
        };
        ingest_catalog(&scan(7)).unwrap();
        let pending = pending_words(2).unwrap();
        assert_eq!(pending["left"], 3);
        assert_eq!((&pending["items"][0]["id"], &pending["items"][1]["id"]), (&json!("image:1"), &json!("image:3")));
        let save = |n: i64, size: i64, text: &str| save_words(&json!({"id": format!("image:{n}"), "mtime": 7, "size": size, "text": text}).to_string()).unwrap();
        assert_eq!(save(1, 5, "")["saved"], true);
        assert_eq!(save(2, 5, "KACCOBЫЙ ЧЕK\nПятёрочка 2O0")["text"], "КАССОВЫЙ ЧЕК\nПятёрочка 200");
        assert_eq!(save(3, 6, "чек")["saved"], false);
        // Kept in the database and through a scan.
        start(&dir);
        ingest_catalog(&scan(7)).unwrap();
        let find = |query: &str| list_items("image", query, "[]", 0, 10, false).unwrap()["total"].clone();
        for (query, count) in [("кассовый чек", 1), ("пятерочка 200", 1), ("чек апрель 2023", 1), ("чек май", 0), ("ый", 0), ("молоко", 0)] {
            assert_eq!(find(query), count, "{query}");
        }
        assert_eq!(words("image:1").unwrap()["known"], true);
        assert_eq!(words("image:3").unwrap()["known"], false);
        // A changed file has to be read again.
        ingest_catalog(&scan(8)).unwrap();
        assert_eq!(find("чек"), 0);
        assert_eq!(pending_words(9).unwrap()["left"], 3);
        let _ = fs::remove_dir_all(dir);
    }

    #[test]
    fn documents_are_read_once_and_playlists_stay() {
        let _serial = SERIAL.lock().unwrap_or_else(|e| e.into_inner());
        let dir = temp();
        start(&dir);
        let scan = |mtime: i64| {
            let file = |id: &str, kind: &str, at: i64| json!({"id": id, "path": format!("/{id}"), "name": id, "kind": kind, "size": 5, "mtime": at});
            json!({ "items": [file("d:1", "document", mtime), file("d:2", "document", 3), file("a:1", "audio", 1)] }).to_string()
        };
        ingest_catalog(&scan(7)).unwrap();
        let first = next_text().unwrap();
        assert_eq!((&first["id"], &first["left"]), (&json!("d:1"), &json!(2)));
        let save = |id: &str, mtime: i64, text: &str| save_text(&json!({"id": id, "mtime": mtime, "size": 5, "pages": ["", text]}).to_string()).unwrap();
        save("d:1", 7, "Договор");
        save("d:2", 3, "");
        assert_eq!(next_text().unwrap()["left"], 0);
        let list = edit_playlist("", r#"{"name": "Дорога", "add": ["a:1"]}"#).unwrap();
        start(&dir);
        assert_eq!(playlists().unwrap()["playlists"][0]["tracks"], json!(["a:1"]));
        assert_eq!(find_texts("договор").unwrap()["found"][0]["page"], 1);
        assert_eq!(text_pages("d:1", 7, 5).unwrap()["pages"], json!(["", "Договор"]));
        // A changed file is read again.
        ingest_catalog(&scan(8)).unwrap();
        assert_eq!(next_text().unwrap()["id"], "d:1");
        assert!(edit_playlist("nobody", "{}").is_err());
        delete_playlist(list["id"].as_str().unwrap()).unwrap();
        start(&dir);
        assert_eq!(playlists().unwrap()["playlists"], json!([]));
        let _ = fs::remove_dir_all(dir);
    }

    #[test]
    fn captions_are_found_and_kept() {
        let _serial = SERIAL.lock().unwrap_or_else(|e| e.into_inner());
        let dir = temp();
        start(&dir);
        ingest_catalog(&scan(&dir, 3)).unwrap();
        set_caption(r#"["image:1"]"#, " Ёлка у бабушки\nв деревне ").unwrap();
        // Kept in the database and through a scan.
        start(&dir);
        ingest_catalog(&scan(&dir, 3)).unwrap();
        assert_eq!(item("image:1").unwrap()["caption"], "Ёлка у бабушки\nв деревне");
        let find = |query: &str| list_items("image", query, "[]", 0, 10, false).unwrap()["total"].clone();
        for (query, count) in [("елка", 1), ("деревне БАБУШКИ", 1), ("бабушки ноябрь", 1), ("бабушки май", 0), ("море", 0)] {
            assert_eq!(find(query), count, "{query}");
        }
        set_caption(r#"["image:1"]"#, "").unwrap();
        assert_eq!((find("елка"), item("image:1").unwrap()["caption"].clone()), (json!(0), Value::Null));
        let _ = fs::remove_dir_all(dir);
    }

    #[test]
    fn a_file_leaves_for_the_safe_and_comes_back() {
        let _serial = SERIAL.lock().unwrap_or_else(|e| e.into_inner());
        let dir = temp();
        start(&dir);
        ingest_catalog(&scan(&dir, 2)).unwrap();
        let face = |i: usize| json!({"key": format!("image:{i}:0"), "mediaId": format!("image:{i}"), "index": 0, "embedding": vec![1.0f32; 192]});
        ingest_faces(&json!({ "faces": [face(0), face(1)], "mediaIds": ["image:0", "image:1"] }).to_string()).unwrap();
        forget(r#"["image:1"]"#).unwrap();
        for _ in 0..2 {
            assert!(item("image:1").is_err());
            assert_eq!(people().unwrap()["people"][0]["count"], 1);
            start(&dir);
            ingest_catalog(&scan(&dir, 1)).unwrap();
        }
        let back = json!({"id": "vault:7", "path": dir.join("1.jpg"), "name": "1.jpg", "kind": "image", "mtime": 5, "size": 0, "taken": 77,
            "favorite": true, "caption": "Снег", "chosen": 77});
        adopt(&back.to_string()).unwrap();
        for _ in 0..2 {
            start(&dir);
            ingest_catalog(&scan(&dir, 2)).unwrap();
            let known = item("image:1").unwrap();
            assert_eq!((&known["favorite"], &known["caption"], &known["taken"]), (&json!(true), &json!("Снег"), &json!(77)));
            assert!(item("vault:7").is_err());
            // Also when the file was scanned before it was taken in.
            set_caption(r#"["image:1"]"#, "").unwrap();
            adopt(&back.to_string()).unwrap();
        }
        let _ = fs::remove_dir_all(dir);
    }

    #[test]
    fn a_copy_brings_everything_to_an_empty_phone() {
        let _serial = SERIAL.lock().unwrap_or_else(|e| e.into_inner());
        let (dir, other) = (temp(), temp());
        let copy = dir.join("copy.json");
        let copy = copy.to_str().unwrap();
        start(&dir);
        ingest_catalog(&scan(&dir, 3)).unwrap();
        set_caption(r#"["image:1"]"#, "Снег").unwrap();
        set_favorite(r#"["image:2"]"#, true).unwrap();
        let face = |i: usize| json!({"key": "", "mediaId": format!("image:{i}"), "index": 0, "embedding": vec![1.0f32; 192]});
        ingest_faces(&json!({ "faces": [face(0), face(1)], "mediaIds": ["image:0", "image:1"] }).to_string()).unwrap();
        name_person("person-1", "Аня").unwrap();
        back_up(copy).unwrap();
        start(&other);
        ingest_catalog(&scan(&dir, 3)).unwrap();
        assert_eq!(load_backup(copy).unwrap()["lost"], 0);
        for _ in 0..2 {
            assert_eq!((&item("image:1").unwrap()["caption"], &item("image:2").unwrap()["favorite"]), (&json!("Снег"), &json!(true)));
            let person = people().unwrap()["people"][0].clone();
            assert_eq!((&person["name"], &person["count"]), (&json!("Аня"), &json!(2)));
            start(&other);
            ingest_catalog(&scan(&dir, 3)).unwrap();
        }
        fs::write(copy, "{\"version\":1,").unwrap();
        assert!(load_backup(copy).is_err());
        fs::write(copy, "{\"version\":99}").unwrap();
        assert!(load_backup(copy).unwrap_err().contains("новой"));
        let _ = fs::remove_dir_all(dir);
        let _ = fs::remove_dir_all(other);
    }

    #[test]
    fn hidden_photos_are_not_among_people() {
        let _serial = SERIAL.lock().unwrap_or_else(|e| e.into_inner());
        let dir = temp();
        start(&dir);
        ingest_catalog(&scan(&dir, 2)).unwrap();
        let face = |i: usize| json!({"key": format!("image:{i}:0"), "mediaId": format!("image:{i}"), "index": 0, "embedding": vec![1.0f32; 192]});
        ingest_faces(&json!({ "faces": [face(0), face(1)], "mediaIds": [] }).to_string()).unwrap();
        let shown = || people().unwrap()["people"].as_array().unwrap().first().map(|p| (p["id"].clone(), p["count"].clone(), p["coverId"].clone()));
        let (id, count, cover) = shown().unwrap();
        assert_eq!(count, 2);
        set_hidden(&json!([cover]).to_string(), true).unwrap();
        let (_, count, other) = shown().unwrap();
        assert!(count == 1 && other != cover);
        let items = person_items(id.as_str().unwrap()).unwrap()["items"].clone();
        assert_eq!((items.as_array().unwrap().len(), &items[0]["id"]), (1, &other));
        set_hidden(&json!([other]).to_string(), true).unwrap();
        assert!(shown().is_none());
        let _ = fs::remove_dir_all(dir);
    }

    #[test]
    fn looks_are_kept_until_the_file_changes() {
        let _serial = SERIAL.lock().unwrap_or_else(|e| e.into_inner());
        let dir = temp();
        start(&dir);
        let scan = |mtime: i64| {
            let file = |n: i64| json!({"id": format!("image:{n}"), "path": format!("/{n}.jpg"), "name": "a.jpg", "kind": "image", "size": 5, "mtime": mtime});
            json!({ "items": [file(1), file(2)] }).to_string()
        };
        let left = || pending_looks(1).unwrap()["left"].clone();
        let found = || similar().unwrap()["groups"].as_array().unwrap().len();
        let look = |n: i64| json!({"id": format!("image:{n}"), "mtime": 7, "size": 5, "hash": "0".repeat(64), "tones": "40".repeat(48), "sharp": 1.5});
        ingest_catalog(&scan(7)).unwrap();
        assert_eq!((left(), found()), (json!(2), 0));
        assert_eq!(save_looks(&json!([look(1), look(2), look(3)]).to_string()).unwrap()["saved"], 2);
        for _ in 0..2 {
            assert_eq!(ingest_catalog(&scan(7)).unwrap()["changed"], 0);
            assert_eq!((left(), found()), (json!(0), 1));
            start(&dir);
        }
        ingest_catalog(&scan(8)).unwrap();
        assert_eq!((left(), found()), (json!(2), 0));
        let _ = fs::remove_dir_all(dir);
    }

    #[test]
    fn rejects_paths_in_rename() {
        assert!(rename_item("image:1", "../x.jpg").is_err());
    }

    /// cargo test --release bench -- --ignored --nocapture
    #[test]
    #[ignore]
    fn bench_large_library() {
        let _serial = SERIAL.lock().unwrap_or_else(|e| e.into_inner());
        let dir = temp();
        start(&dir);
        let payload = scan(&dir, 20_000);
        let time = |label: &str, f: &mut dyn FnMut()| {
            let t = std::time::Instant::now();
            f();
            println!("{label}: {:.1} ms", t.elapsed().as_secs_f64() * 1e3);
        };
        time("first scan, 20k", &mut || drop(ingest_catalog(&payload).unwrap()));
        time("rescan, 20k", &mut || drop(ingest_catalog(&payload).unwrap()));
        time("list, 20k", &mut || drop(run(|| list_items("image", "", "[]", 0, i32::MAX, false))));
        {
            let mut guard = state_mut().unwrap();
            for (i, item) in guard.as_mut().unwrap().catalog.items.iter_mut().enumerate() {
                let text = format!("Договор {i} ").repeat(80);
                item.words = serde_json::from_value(json!({"mtime": item.mtime, "size": item.size, "text": text})).unwrap();
            }
        }
        time("search in the text of 20k", &mut || drop(run(|| list_items("image", "договор 19999", "[]", 0, i32::MAX, false))));
        time("favorite", &mut || drop(set_favorite(r#"["image:5"]"#, true).unwrap()));
        let batch = |from: usize, n: usize| {
            let faces: Vec<Value> = (from..from + n)
                .map(|i| {
                    let e: Vec<f32> = (0..192).map(|d| if d == i % 190 { 1.0 } else { 0.01 * ((i * d) % 7) as f32 }).collect();
                    json!({"key": format!("image:{i}:0"), "mediaId": format!("image:{i}"), "index": 0, "embedding": e})
                })
                .collect();
            json!({ "faces": faces, "mediaIds": [] }).to_string()
        };
        let (seed, small) = (batch(0, 5000), batch(5000, 8));
        time("5000 faces at once", &mut || drop(ingest_faces(&seed).unwrap()));
        time("batch of 8 on top of 5000", &mut || drop(ingest_faces(&small).unwrap()));
        time("setup", &mut || drop(start(&dir)));
        let _ = fs::remove_dir_all(dir);
    }
}
