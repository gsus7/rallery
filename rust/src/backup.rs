//! A copy of everything the user has put into Rallery, to be taken to another phone or past a reinstall.
//!
//! Ids mean nothing there, so files are known by path, name and size. Loading only adds: what is on this phone wins.

use crate::catalog::{Catalog, MediaItem};
use crate::faces::{cosine, FaceDb, FaceSample, Person};
use crate::playlists::Playlist;
use crate::prefs::MusicPrefs;
use serde::{Deserialize, Serialize};
use std::collections::{HashMap, HashSet};

const VERSION: u32 = 1;
/// The same face read from the same photo again differs less than this.
const SAME_FACE: f32 = 0.9;

#[derive(Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct Backup {
    version: u32,
    pub made: i64,
    files: Vec<Note>,
    faces: Vec<Face>,
    people: Vec<Someone>,
    playlists: Vec<List>,
    folders: HashMap<String, bool>,
    /// Places in `files` with the choice for stories.
    tracks: Vec<(usize, bool)>,
    seen: HashMap<String, i64>,
    /// Story -> place in `files`, or none for silence.
    story_music: HashMap<String, Option<usize>>,
}

/// A file that something is known about.
#[derive(Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
struct Note {
    path: String,
    name: String,
    kind: String,
    size: u64,
    shot: Option<i64>,
    #[serde(skip_serializing_if = "std::ops::Not::not")]
    favorite: bool,
    #[serde(skip_serializing_if = "std::ops::Not::not")]
    hidden: bool,
    #[serde(skip_serializing_if = "String::is_empty")]
    caption: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    chosen: Option<i64>,
}

#[derive(Serialize, Deserialize)]
struct Face {
    file: usize,
    index: i32,
    /// x, y, width, height
    place: [f32; 4],
    /// 32-bit floats, little-endian, in hex.
    look: String,
}

#[derive(Serialize, Deserialize)]
struct Someone {
    name: String,
    hidden: bool,
    cover: Option<usize>,
    /// Places in `faces`.
    faces: Vec<usize>,
}

#[derive(Serialize, Deserialize)]
struct List {
    id: String,
    name: String,
    tracks: Vec<usize>,
}

/// Everything that a copy is made of, or that it is loaded into.
pub struct Parts<'a> {
    pub catalog: &'a mut Catalog,
    pub faces: &'a mut FaceDb,
    pub prefs: &'a mut MusicPrefs,
    pub playlists: &'a mut Vec<Playlist>,
    pub seen: &'a mut HashMap<String, i64>,
    pub story_music: &'a mut HashMap<String, String>,
}

/// What became of a copy.
#[derive(Default)]
pub struct Report {
    pub found: usize,
    pub lost: usize,
    pub changed: Vec<MediaItem>,
}

/// Where the file lives; in the trash it has another path for a while.
fn home(item: &MediaItem) -> &str {
    if item.trashed && !item.original_path.is_empty() { &item.original_path } else { &item.path }
}

/// The time that stays the same when the file is copied or its date is set by hand.
fn shot(item: &MediaItem) -> Option<i64> {
    item.details.as_ref().and_then(|d| d.taken).or(item.named)
}

fn folder(path: &str) -> &str {
    path.rsplit('/').nth(1).unwrap_or("")
}

fn to_hex(numbers: &[f32]) -> String {
    use std::fmt::Write;
    let mut out = String::with_capacity(numbers.len() * 8);
    for byte in numbers.iter().flat_map(|n| n.to_le_bytes()) {
        let _ = write!(out, "{byte:02x}");
    }
    out
}

fn from_hex(text: &str) -> Option<Vec<f32>> {
    if text.is_empty() || text.len() % 8 != 0 || !text.is_ascii() {
        return None;
    }
    (0..text.len())
        .step_by(8)
        .map(|i| u32::from_str_radix(&text[i..i + 8], 16).ok().map(|n| f32::from_bits(n.swap_bytes())).filter(|n| n.is_finite()))
        .collect()
}

pub fn make(parts: &Parts, now: i64) -> Backup {
    let all: Vec<&MediaItem> = parts.catalog.items.iter().chain(&parts.catalog.missing).collect();
    let by_id: HashMap<&str, usize> = all.iter().enumerate().map(|(i, item)| (item.id.as_str(), i)).collect();
    let by_path: HashMap<&str, usize> = all.iter().enumerate().map(|(i, item)| (home(item), i)).collect();
    let mut files: Vec<Note> = Vec::new();
    let mut noted: HashMap<usize, usize> = HashMap::new();
    let mut note = |at: usize| {
        *noted.entry(at).or_insert_with(|| {
            let item = all[at];
            files.push(Note {
                path: home(item).to_string(),
                name: item.name.clone(),
                kind: item.kind.clone(),
                size: item.size,
                shot: shot(item),
                favorite: item.favorite,
                hidden: item.hidden,
                caption: item.caption.clone(),
                chosen: item.chosen,
            });
            files.len() - 1
        })
    };
    for (at, item) in all.iter().enumerate() {
        if item.favorite || item.hidden || !item.caption.is_empty() || item.chosen.is_some() {
            note(at);
        }
    }
    let mut faces = Vec::new();
    let mut face_at: HashMap<&str, usize> = HashMap::new();
    for face in &parts.faces.faces {
        let Some(&at) = by_id.get(face.media_id.as_str()) else { continue };
        face_at.insert(&face.key, faces.len());
        faces.push(Face { file: note(at), index: face.index, place: [face.x, face.y, face.w, face.h], look: to_hex(&face.embedding) });
    }
    let people = parts
        .faces
        .people
        .iter()
        .map(|p| Someone {
            name: p.name.clone(),
            hidden: p.hidden,
            cover: by_id.get(p.cover_media_id.as_str()).map(|&at| note(at)),
            faces: p.face_keys.iter().filter_map(|k| face_at.get(k.as_str()).copied()).collect(),
        })
        .collect();
    let playlists = parts
        .playlists
        .iter()
        .map(|p| List {
            id: p.id.clone(),
            name: p.name.clone(),
            tracks: p.tracks.iter().filter_map(|t| by_id.get(t.as_str()).map(|&at| note(at))).collect(),
        })
        .collect();
    let tracks = parts.prefs.tracks.iter().filter_map(|(id, on)| by_id.get(id.as_str()).map(|&at| (note(at), *on))).collect();
    let story_music = parts
        .story_music
        .iter()
        .filter_map(|(story, path)| {
            let track = if path.is_empty() { None } else { Some(note(*by_path.get(path.as_str())?)) };
            Some((story.clone(), track))
        })
        .collect();
    Backup {
        version: VERSION,
        made: now,
        faces,
        people,
        playlists,
        folders: parts.prefs.folders.clone(),
        tracks,
        seen: parts.seen.clone(),
        story_music,
        files,
    }
}

/// How many things there are to keep, and a mark that changes with any of them. Moving files does not change it.
pub fn worth(parts: &Parts) -> (usize, String) {
    let all = || parts.catalog.items.iter().chain(&parts.catalog.missing);
    let names: HashMap<&str, &str> = all().map(|i| (i.id.as_str(), i.name.as_str())).collect();
    let mut lines: Vec<String> = all()
        .filter(|i| i.favorite || i.hidden || !i.caption.is_empty() || i.chosen.is_some())
        .map(|i| format!("{:?}", (&i.name, i.size, i.favorite, i.hidden, &i.caption, i.chosen)))
        .collect();
    lines.extend(parts.faces.people.iter().filter(|p| !p.name.is_empty()).map(|p| format!("{:?}", (&p.name, p.hidden))));
    lines.extend(parts.playlists.iter().map(|p| {
        let tracks: Vec<_> = p.tracks.iter().filter_map(|t| names.get(t.as_str())).collect();
        format!("{:?}", (&p.name, tracks))
    }));
    lines.sort_unstable();
    // FNV-1a: the same in every version of the app.
    let mark = lines.iter().flat_map(|l| l.bytes().chain([0])).fold(0xcbf29ce484222325u64, |h, b| (h ^ b as u64).wrapping_mul(0x100000001b3));
    (lines.len(), format!("{mark:016x}"))
}

/// For every note the place of its file in `all`, and whether the contents are the same.
fn find(notes: &[Note], all: &[&MediaItem], present: usize) -> Vec<Option<(usize, bool)>> {
    let mut found: Vec<Option<(usize, bool)>> = vec![None; notes.len()];
    let mut taken = vec![false; all.len()];
    let mut by_path: HashMap<&str, usize> = HashMap::with_capacity(all.len());
    let mut by_name: HashMap<(&str, String, u64), Vec<usize>> = HashMap::with_capacity(all.len());
    for (i, item) in all.iter().enumerate() {
        by_path.entry(home(item)).or_insert(i);
        by_name.entry((&item.kind, item.name.to_lowercase(), item.size)).or_default().push(i);
    }
    for (note, slot) in notes.iter().zip(&mut found) {
        if let Some(&i) = by_path.get(note.path.as_str()).filter(|&&i| !taken[i] && all[i].size == note.size && all[i].kind == note.kind) {
            taken[i] = true;
            *slot = Some((i, true));
        }
    }
    // Moved to another folder.
    for (note, slot) in notes.iter().zip(&mut found).filter(|(_, slot)| slot.is_none()) {
        let Some(same) = by_name.get(&(note.kind.as_str(), note.name.to_lowercase(), note.size)) else { continue };
        let best = same
            .iter()
            .copied()
            .filter(|&i| !taken[i])
            .max_by_key(|&i| (folder(home(all[i])) == folder(&note.path), i < present, std::cmp::Reverse(i)));
        if let Some(i) = best {
            taken[i] = true;
            *slot = Some((i, true));
        }
    }
    // Edited in its place. Cameras number from the start again, so for photos the time has to agree.
    for (note, slot) in notes.iter().zip(&mut found).filter(|(_, slot)| slot.is_none()) {
        let same = |i: usize| {
            let item = all[i];
            let visual = item.kind == "image" || item.kind == "video";
            item.kind == note.kind && (!visual || (note.shot.is_some() && shot(item) == note.shot))
        };
        if let Some(&i) = by_path.get(note.path.as_str()).filter(|&&i| !taken[i] && same(i)) {
            taken[i] = true;
            *slot = Some((i, false));
        }
    }
    found
}

pub fn check(copy: &Backup) -> Result<(), String> {
    match copy.version {
        0 => Err("Это не копия Rallery".into()),
        1..=VERSION => Ok(()),
        _ => Err("Копия сделана в более новой версии Rallery: обновите приложение".into()),
    }
}

pub fn load(copy: &Backup, parts: &mut Parts) -> Report {
    let present = parts.catalog.items.len();
    let found = {
        let all: Vec<&MediaItem> = parts.catalog.items.iter().chain(&parts.catalog.missing).collect();
        find(&copy.files, &all, present)
    };
    let mut report = Report::default();
    // Id and path of the file of every note.
    let mut here: Vec<Option<(String, String)>> = Vec::with_capacity(found.len());
    for (note, place) in copy.files.iter().zip(&found) {
        let Some((i, _)) = *place else {
            report.lost += 1;
            here.push(None);
            continue;
        };
        report.found += 1;
        let item = if i < present { &mut parts.catalog.items[i] } else { &mut parts.catalog.missing[i - present] };
        let before = (item.favorite, item.hidden, item.caption.len(), item.chosen);
        item.favorite |= note.favorite;
        item.hidden |= note.hidden;
        if item.caption.is_empty() {
            item.caption.clone_from(&note.caption);
        }
        if item.chosen.is_none() && note.chosen.is_some() {
            item.chosen = note.chosen;
            item.apply_details();
        }
        if before != (item.favorite, item.hidden, item.caption.len(), item.chosen) {
            report.changed.push(item.clone());
        }
        here.push(Some((item.id.clone(), item.path.clone())));
    }
    for id in parts.catalog.infer_days() {
        report.changed.extend(parts.catalog.get(&id).cloned());
    }

    let id_of = |note: usize| here.get(note).and_then(|h| h.as_ref()).map(|(id, _)| id.clone());
    for (folder, on) in &copy.folders {
        parts.prefs.folders.entry(folder.clone()).or_insert(*on);
    }
    for &(note, on) in &copy.tracks {
        if let Some(id) = id_of(note) {
            parts.prefs.tracks.entry(id).or_insert(on);
        }
    }
    for (story, at) in &copy.seen {
        let known = parts.seen.entry(story.clone()).or_insert(*at);
        *known = (*known).max(*at);
    }
    for (story, track) in &copy.story_music {
        let path = match track {
            None => String::new(),
            Some(note) => match here.get(*note) {
                Some(Some((_, path))) => path.clone(),
                _ => continue,
            },
        };
        parts.story_music.entry(story.clone()).or_insert(path);
    }
    for list in &copy.playlists {
        let tracks: Vec<String> = list.tracks.iter().filter_map(|&t| id_of(t)).collect();
        let known = parts.playlists.iter().position(|p| p.id == list.id).or_else(|| parts.playlists.iter().position(|p| p.name == list.name));
        match known {
            None => parts.playlists.push(Playlist { id: list.id.clone(), name: list.name.clone(), tracks }),
            Some(i) => {
                let own = &mut parts.playlists[i].tracks;
                let copied: HashSet<&String> = tracks.iter().collect();
                if own.iter().all(|t| copied.contains(t)) {
                    // Nothing was added here since: the order of the copy is the right one.
                    *own = tracks;
                } else {
                    let had: HashSet<String> = own.iter().cloned().collect();
                    own.extend(tracks.into_iter().filter(|t| !had.contains(t)));
                }
            }
        }
    }
    let exact: Vec<Option<String>> = found.iter().enumerate().map(|(n, f)| f.filter(|f| f.1).and_then(|_| id_of(n))).collect();
    load_people(copy, &exact, parts.faces);
    report
}

/// `files` are the ids for the notes whose contents are the same here.
fn load_people(copy: &Backup, files: &[Option<String>], db: &mut FaceDb) {
    let mut looks: HashMap<String, Vec<(String, Vec<f32>)>> = HashMap::new();
    for face in &db.faces {
        looks.entry(face.media_id.clone()).or_default().push((face.key.clone(), face.embedding.clone()));
    }
    let length = db.faces.first().map(|f| f.embedding.len());
    // The key that every face of the copy has here.
    let mut keys: Vec<Option<String>> = Vec::with_capacity(copy.faces.len());
    let mut read = HashSet::new();
    let mut added = HashSet::new();
    for face in &copy.faces {
        let id = files.get(face.file).and_then(|f| f.as_ref());
        let (Some(id), Some(embedding)) = (id, from_hex(&face.look)) else {
            keys.push(None);
            continue;
        };
        if db.indexed_media.contains(id) || looks.contains_key(id) {
            let best = looks
                .get(id)
                .into_iter()
                .flatten()
                .map(|(key, look)| (key, if look.len() == embedding.len() { cosine(look, &embedding) } else { 0.0 }))
                .max_by(|a, b| a.1.total_cmp(&b.1));
            keys.push(best.filter(|b| b.1 > SAME_FACE).map(|b| b.0.clone()));
            continue;
        }
        let key = format!("{id}:{}", face.index);
        if length.is_some_and(|l| l != embedding.len()) || face.place.iter().any(|v| !v.is_finite()) || !added.insert(key.clone()) {
            keys.push(None);
            continue;
        }
        let [x, y, w, h] = face.place;
        db.faces.push(FaceSample { key: key.clone(), media_id: id.clone(), index: face.index, embedding, x, y, w, h });
        read.insert(id.clone());
        keys.push(Some(key));
    }
    db.indexed_media.extend(read);

    let mut owner: HashMap<String, usize> = HashMap::new();
    for (i, person) in db.people.iter().enumerate() {
        owner.extend(person.face_keys.iter().map(|k| (k.clone(), i)));
    }
    // What was named here is not touched, only added to.
    let settled: Vec<bool> = db.people.iter().map(|p| !p.name.is_empty()).collect();
    let is_settled = |i: usize| settled.get(i).copied().unwrap_or(false);
    let mut claimed: HashSet<usize> = HashSet::new();
    let mut next = db.next_id();
    let mut order: Vec<&Someone> = copy.people.iter().collect();
    order.sort_by_key(|p| p.name.is_empty());
    for someone in order {
        let mine: Vec<&String> = someone.faces.iter().filter_map(|&f| keys.get(f)?.as_ref()).collect();
        if mine.is_empty() {
            continue;
        }
        let known = !someone.name.is_empty() || someone.hidden;
        let mut shared: HashMap<usize, usize> = HashMap::new();
        for key in &mine {
            if let Some(&i) = owner.get(*key) {
                *shared.entry(i).or_default() += 1;
            }
        }
        let same_name = (0..db.people.len()).find(|&i| !someone.name.is_empty() && db.people[i].name == someone.name && (is_settled(i) || !claimed.contains(&i)));
        let closest = || {
            shared
                .iter()
                .filter(|(i, _)| is_settled(**i) || !claimed.contains(i))
                .max_by_key(|(i, count)| (**count, std::cmp::Reverse(**i)))
                .map(|(i, _)| *i)
        };
        let target = same_name.or_else(closest);
        let moving: Vec<&String> = mine
            .into_iter()
            .filter(|k| match owner.get(*k) {
                None => true,
                // Groups without a name are only made anew for the sake of someone who has one.
                Some(&i) => known && Some(i) != target && !is_settled(i),
            })
            .collect();
        let target = match target {
            Some(i) => i,
            None if moving.is_empty() => continue,
            None => {
                db.people.push(Person {
                    id: format!("person-{next}"),
                    name: String::new(),
                    hidden: false,
                    cover_media_id: someone.cover.and_then(|n| files.get(n)?.clone()).unwrap_or_default(),
                    face_keys: Vec::new(),
                });
                next += 1;
                db.people.len() - 1
            }
        };
        claimed.insert(target);
        for key in moving {
            if let Some(i) = owner.insert(key.clone(), target) {
                db.people[i].cover_media_id.clear();
            }
            db.people[target].face_keys.push(key.clone());
        }
        let person = &mut db.people[target];
        if person.name.is_empty() {
            person.name.clone_from(&someone.name);
            person.hidden |= someone.hidden;
        }
    }
    for (i, person) in db.people.iter_mut().enumerate() {
        person.face_keys.retain(|k| owner.get(k) == Some(&i));
    }
    db.recluster();
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[derive(Default)]
    struct Phone {
        catalog: Catalog,
        faces: FaceDb,
        prefs: MusicPrefs,
        playlists: Vec<Playlist>,
        seen: HashMap<String, i64>,
        story_music: HashMap<String, String>,
    }

    impl Phone {
        fn new(files: &[(&str, &str, u64)]) -> Phone {
            let mut phone = Phone::default();
            for (id, path, size) in files {
                let kind = if path.ends_with("mp3") { "audio" } else { "image" };
                let name = path.rsplit('/').next().unwrap();
                phone.catalog.items.push(serde_json::from_value(json!({"id": id, "path": path, "name": name, "kind": kind, "size": size, "mtime": 5, "taken": 5})).unwrap());
            }
            phone.catalog.rebuild_index();
            phone
        }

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

        fn copy(&mut self) -> Backup {
            // By way of a file, as in real life.
            serde_json::from_str(&serde_json::to_string(&make(&self.parts(), 9)).unwrap()).unwrap()
        }

        /// `faces` are media with a direction each: 0 and 1 are different people.
        fn see(&mut self, faces: &[(&str, usize)]) {
            let faces: Vec<_> = faces
                .iter()
                .map(|(id, who)| {
                    let mut look = vec![0.0; 4];
                    look[*who] = 1.0;
                    json!({"key": "", "mediaId": id, "index": 0, "embedding": look})
                })
                .collect();
            let ids: Vec<_> = faces.iter().map(|f| f["mediaId"].clone()).collect();
            let batch = crate::faces::parse_batch(&json!({"faces": faces, "mediaIds": ids}).to_string()).unwrap();
            self.faces.ingest(&batch);
        }

        fn groups(&self) -> Vec<(String, Vec<String>)> {
            let mut all: Vec<_> = self
                .faces
                .people
                .iter()
                .map(|p| {
                    let mut ids = self.faces.person_media_ids(&p.id);
                    ids.sort();
                    (p.name.clone(), ids)
                })
                .collect();
            all.sort();
            all
        }
    }

    fn group(name: &str, ids: &[&str]) -> (String, Vec<String>) {
        (name.into(), ids.iter().map(|s| s.to_string()).collect())
    }

    #[test]
    fn flags_and_lists_find_their_files_on_another_phone() {
        let mut old = Phone::new(&[("1", "/a/DCIM/1.jpg", 10), ("2", "/a/DCIM/2.jpg", 20), ("3", "/a/Music/x.mp3", 30), ("4", "/a/Music/y.mp3", 40), ("5", "/a/DCIM/5.jpg", 50)]);
        old.catalog.items[0].favorite = true;
        old.catalog.items[0].caption = "Снег".into();
        old.catalog.items[1].hidden = true;
        old.catalog.items[1].chosen = Some(77);
        old.catalog.items[4].favorite = true;
        old.playlists.push(Playlist { id: "p".into(), name: "Дорога".into(), tracks: vec!["4".into(), "3".into()] });
        old.prefs.set_folder("/a/Ringtones", false);
        old.prefs.set_track("3", false);
        old.seen.insert("year-2020".into(), 8);
        old.story_music.insert("year-2020".into(), "/a/Music/y.mp3".into());
        old.story_music.insert("year-2021".into(), String::new());
        let copy = old.copy();
        assert!(check(&copy).is_ok() && check(&Backup::default()).is_err());

        // Other ids; one photo has moved, another one only has the same name; one song is not here yet.
        let mut new = Phone::new(&[("7", "/b/Old/1.JPG", 10), ("1", "/a/DCIM/2.jpg", 20), ("8", "/a/Music/x.mp3", 30), ("9", "/a/DCIM/5.jpg", 51)]);
        let report = load(&copy, &mut new.parts());
        assert_eq!((report.found, report.lost, report.changed.len()), (3, 2, 2));
        let item = |phone: &Phone, id: &str| phone.catalog.get(id).cloned().unwrap();
        assert!(item(&new, "7").favorite && item(&new, "7").caption == "Снег");
        assert!(item(&new, "1").hidden && item(&new, "1").taken == 77 && !item(&new, "1").favorite);
        assert!(!item(&new, "9").favorite);
        assert_eq!(new.playlists[0].tracks, ["8"]);
        assert_eq!((new.prefs.folder_enabled("/a/Ringtones"), new.prefs.tracks["8"]), (false, false));
        assert_eq!(new.story_music, HashMap::from([("year-2021".into(), String::new())]));

        // The song arrives, and the copy is loaded once more: nothing doubles, and the order is right.
        new.catalog.items.extend(Phone::new(&[("6", "/b/y.mp3", 40)]).catalog.items);
        new.catalog.rebuild_index();
        new.catalog.get_mut("7").unwrap().caption = "Первый снег".into();
        let report = load(&copy, &mut new.parts());
        assert_eq!((report.found, report.lost, report.changed.len()), (4, 1, 0));
        assert_eq!(item(&new, "7").caption, "Первый снег");
        assert_eq!((new.playlists.len(), &new.playlists[0].tracks[..]), (1, &["6".to_string(), "8".into()][..]));
        assert_eq!(new.story_music["year-2020"], "/b/y.mp3");
    }

    #[test]
    fn the_mark_changes_with_what_the_user_does() {
        let mut phone = Phone::new(&[("1", "/a/1.jpg", 10), ("2", "/a/2.mp3", 20)]);
        assert_eq!(worth(&phone.parts()).0, 0);
        phone.catalog.items[0].caption = "Снег".into();
        phone.playlists.push(Playlist { id: "p".into(), name: "Дорога".into(), tracks: vec!["2".into()] });
        let before = worth(&phone.parts());
        assert_eq!(before.0, 2);
        // The same on another phone, in another folder and order.
        let mut other = Phone::new(&[("8", "/b/2.mp3", 20), ("9", "/b/1.jpg", 10)]);
        load(&phone.copy(), &mut other.parts());
        assert_eq!(worth(&other.parts()), before);
        phone.catalog.items[0].caption = "Лёд".into();
        let caption = worth(&phone.parts()).1;
        phone.playlists[0].tracks.clear();
        assert!(caption != before.1 && worth(&phone.parts()).1 != caption);
    }

    #[test]
    fn trashed_and_edited_files_are_known() {
        let mut old = Phone::new(&[("1", "/a/1.jpg", 10), ("2", "/a/2.jpg", 20)]);
        for item in &mut old.catalog.items {
            item.caption = "Да".into();
            item.named = Some(3);
        }
        let copy = old.copy();
        let mut new = Phone::new(&[("1", "/trash/1.jpg", 10), ("2", "/a/2.jpg", 21)]);
        new.catalog.items[0].trashed = true;
        new.catalog.items[0].original_path = "/a/1.jpg".into();
        new.catalog.items[1].named = Some(3);
        assert_eq!(load(&copy, &mut new.parts()).found, 2);
        assert_eq!(new.copy().files[0].path, "/a/1.jpg");
    }

    #[test]
    fn people_come_with_their_names() {
        let files = [("1", "/a/1.jpg", 1), ("2", "/a/2.jpg", 2), ("3", "/a/3.jpg", 3), ("4", "/a/4.jpg", 4)];
        let mut old = Phone::new(&files);
        old.see(&[("1", 0), ("2", 0), ("3", 1), ("4", 2)]);
        // One person looks different on the third photo; the fourth stays without a name.
        let ids: Vec<String> = old.faces.people.iter().take(2).map(|p| p.id.clone()).collect();
        old.faces.merge(&ids).unwrap();
        old.faces.name_person(&ids[0], "Аня").unwrap();
        let copy = old.copy();
        let moved = [("a", "/a/1.jpg", 1), ("b", "/a/2.jpg", 2), ("c", "/a/3.jpg", 3), ("d", "/a/4.jpg", 4)];
        let wanted = vec![group("", &["d"]), group("Аня", &["a", "b", "c"])];

        // Nothing, a part or everything may have been looked at already.
        for seen in [&[][..], &[("a", 0), ("c", 1)], &[("a", 0), ("b", 0), ("c", 1), ("d", 2)]] {
            let mut new = Phone::new(&moved);
            new.see(seen);
            for _ in 0..2 {
                load(&copy, &mut new.parts());
                assert_eq!(new.groups(), wanted);
                assert_eq!((new.faces.faces.len(), new.faces.indexed_media.len()), (4, 4));
            }
            assert!(new.faces.people.iter().all(|p| new.faces.person_media_ids(&p.id).contains(&p.cover_media_id)));
        }

        // What was named here stays as it is.
        let mut new = Phone::new(&moved);
        new.see(&[("a", 0), ("b", 0), ("c", 1)]);
        let third = new.faces.people[1].id.clone();
        new.faces.name_person(&third, "Оля").unwrap();
        load(&copy, &mut new.parts());
        assert_eq!(new.groups(), vec![group("", &["d"]), group("Аня", &["a", "b"]), group("Оля", &["c"])]);
        let before = new.groups();
        load(&copy, &mut new.parts());
        assert_eq!(new.groups(), before);
    }

    #[test]
    fn numbers_survive_and_nonsense_does_not_break_it() {
        let numbers = [0.0, -1.5, 0.1, f32::MIN_POSITIVE];
        assert_eq!(from_hex(&to_hex(&numbers)).unwrap(), numbers);
        assert!(from_hex("").is_none() && from_hex("zz000000").is_none() && from_hex("0000c07f").is_none());
        let copy: Backup = serde_json::from_value(json!({
            "version": 1, "files": [{"path": "/a/1.jpg", "name": "1.jpg", "kind": "image", "size": 1}],
            "faces": [{"file": 9, "index": 0, "place": [0, 0, 1, 1], "look": "00"}, {"file": 0, "index": 0, "place": [0, 0, 1, 1], "look": "x"}],
            "people": [{"name": "А", "hidden": false, "cover": 7, "faces": [0, 1, 5]}],
            "playlists": [{"id": "1", "name": "П", "tracks": [4]}], "tracks": [[8, true]], "storyMusic": {"s": 6}
        }))
        .unwrap();
        let mut phone = Phone::new(&[("1", "/a/1.jpg", 1)]);
        assert_eq!(load(&copy, &mut phone.parts()).found, 1);
        assert!(phone.faces.people.is_empty() && phone.story_music.is_empty() && phone.playlists[0].tracks.is_empty());
    }
}
