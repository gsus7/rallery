//! SQLite persistence. The in-memory model stays the source for reads; only changed rows are written.

use crate::catalog::{Catalog, Diff, MediaItem};
use crate::faces::{FaceDb, FaceSample, Person};
use crate::prefs::MusicPrefs;
use rusqlite::{params, Connection, ErrorCode, OptionalExtension};
use serde::de::DeserializeOwned;
use std::collections::{HashMap, HashSet};
use std::fs;
use std::path::{Path, PathBuf};
use std::time::Duration;

const DB: &str = "rallery.db";
const BACKUP: &str = "rallery.db.bak";
const BACKUP_AGE: Duration = Duration::from_secs(24 * 3600);
const SCHEMA_VERSION: i32 = 1;

pub struct Store {
    conn: Connection,
    dir: PathBuf,
}

pub struct Loaded {
    pub store: Store,
    pub catalog: Catalog,
    pub prefs: MusicPrefs,
    pub faces: FaceDb,
    /// Shown to the user when damaged data had to be replaced.
    pub warning: Option<String>,
}

enum Failure {
    Corrupt(String),
    Other(String),
}

impl From<rusqlite::Error> for Failure {
    fn from(e: rusqlite::Error) -> Self {
        match e.sqlite_error_code() {
            Some(ErrorCode::DatabaseCorrupt | ErrorCode::NotADatabase) => Failure::Corrupt(e.to_string()),
            _ => Failure::Other(e.to_string()),
        }
    }
}

fn text(e: impl std::fmt::Display) -> String {
    e.to_string()
}

pub fn open(dir: &Path) -> Result<Loaded, String> {
    fs::create_dir_all(dir).map_err(text)?;
    match try_open(dir) {
        Ok(loaded) => Ok(loaded),
        Err(Failure::Other(e)) => Err(e),
        Err(Failure::Corrupt(_)) => {
            set_aside(dir)?;
            if dir.join(BACKUP).exists() {
                fs::copy(dir.join(BACKUP), dir.join(DB)).map_err(text)?;
                if let Ok(mut loaded) = try_open(dir) {
                    loaded.warning = Some("База была повреждена, данные восстановлены из резервной копии".into());
                    return Ok(loaded);
                }
                set_aside(dir)?;
            }
            let mut loaded = try_open(dir).map_err(|f| match f {
                Failure::Corrupt(e) | Failure::Other(e) => e,
            })?;
            loaded.warning = Some("База была повреждена, избранное и корзину восстановить не удалось".into());
            Ok(loaded)
        }
    }
}

/// Keeps the damaged database next to the new one instead of deleting it.
fn set_aside(dir: &Path) -> Result<(), String> {
    let stamp = crate::api::now_ms();
    for suffix in ["", "-wal", "-shm"] {
        let from = dir.join(format!("{DB}{suffix}"));
        if from.exists() {
            fs::rename(&from, dir.join(format!("{DB}.corrupt-{stamp}{suffix}"))).map_err(text)?;
        }
    }
    Ok(())
}

fn try_open(dir: &Path) -> Result<Loaded, Failure> {
    let conn = Connection::open(dir.join(DB))?;
    conn.busy_timeout(Duration::from_secs(5))?;
    conn.pragma_update(None, "journal_mode", "WAL")?;
    conn.pragma_update(None, "synchronous", "NORMAL")?;
    let store = Store { conn, dir: dir.to_path_buf() };
    let version: i32 = store.conn.query_row("PRAGMA user_version", [], |r| r.get(0))?;
    let warning = if version == 0 { store.create_and_import()? } else { None };
    let (missing, items) = store.load_items()?.into_iter().partition(|i| i.missing_since > 0);
    let mut catalog = Catalog { items, missing, ..Default::default() };
    catalog.rebuild_index();
    let prefs = store.load_prefs()?;
    let mut faces = store.load_faces()?;
    if faces.repair_ids() {
        store.replace_people(&faces.people).map_err(Failure::Other)?;
    }
    Ok(Loaded { store, catalog, prefs, faces, warning })
}

/// Reads one of the JSON files used before SQLite; a damaged file is kept and reported.
fn legacy<T: DeserializeOwned + Default>(dir: &Path, name: &str, damaged: &mut Vec<String>) -> Result<T, Failure> {
    let path = dir.join(name);
    if !path.exists() {
        return Ok(T::default());
    }
    let data = fs::read(&path).map_err(|e| Failure::Other(e.to_string()))?;
    Ok(serde_json::from_slice(&data).unwrap_or_else(|_| {
        damaged.push(name.to_string());
        T::default()
    }))
}

impl Store {
    fn create_and_import(&self) -> Result<Option<String>, Failure> {
        let mut damaged = Vec::new();
        let catalog: Catalog = legacy(&self.dir, "catalog.json", &mut damaged)?;
        let prefs: MusicPrefs = legacy(&self.dir, "music_prefs.json", &mut damaged)?;
        let mut faces: FaceDb = legacy(&self.dir, "faces.json", &mut damaged)?;
        faces.repair_ids();

        let tx = self.conn.unchecked_transaction()?;
        tx.execute_batch(
            "CREATE TABLE items(id TEXT PRIMARY KEY, data TEXT NOT NULL) WITHOUT ROWID;
             CREATE TABLE faces(key TEXT PRIMARY KEY, media_id TEXT NOT NULL, idx INTEGER NOT NULL,
                 x REAL NOT NULL, y REAL NOT NULL, w REAL NOT NULL, h REAL NOT NULL, embedding BLOB NOT NULL);
             CREATE TABLE people(id TEXT PRIMARY KEY, data TEXT NOT NULL);
             CREATE TABLE indexed(media_id TEXT PRIMARY KEY) WITHOUT ROWID;
             CREATE TABLE meta(key TEXT PRIMARY KEY, value TEXT NOT NULL);",
        )?;
        let other = Failure::Other;
        self.put_items(catalog.items.iter()).map_err(other)?;
        self.put_prefs(&prefs).map_err(other)?;
        self.put_faces(&faces.faces, faces.indexed_media.iter()).map_err(other)?;
        self.put_people(&[], &faces.people).map_err(other)?;
        tx.pragma_update(None, "user_version", SCHEMA_VERSION)?;
        tx.commit()?;
        // The old files are kept under another name; they are never read again.
        for name in ["catalog.json", "music_prefs.json", "faces.json"] {
            let _ = fs::rename(self.dir.join(name), self.dir.join(format!("{name}.old")));
        }
        Ok((!damaged.is_empty()).then(|| format!("Не удалось прочитать старые данные: {}", damaged.join(", "))))
    }

    fn load_items(&self) -> Result<Vec<MediaItem>, Failure> {
        let mut stmt = self.conn.prepare("SELECT data FROM items")?;
        let rows = stmt.query_map([], |r| r.get::<_, String>(0))?;
        let mut out = Vec::new();
        for row in rows {
            out.push(serde_json::from_str(&row?).map_err(|e| Failure::Corrupt(e.to_string()))?);
        }
        Ok(out)
    }

    fn load_prefs(&self) -> Result<MusicPrefs, Failure> {
        let raw: Option<String> = self
            .conn
            .query_row("SELECT value FROM meta WHERE key='music_prefs'", [], |r| r.get(0))
            .optional()?;
        match raw {
            Some(raw) => serde_json::from_str(&raw).map_err(|e| Failure::Corrupt(e.to_string())),
            None => Ok(MusicPrefs::default()),
        }
    }

    fn load_faces(&self) -> Result<FaceDb, Failure> {
        let mut db = FaceDb::default();
        let mut stmt = self
            .conn
            .prepare("SELECT key, media_id, idx, x, y, w, h, embedding FROM faces ORDER BY rowid")?;
        let rows = stmt.query_map([], |r| {
            let blob: Vec<u8> = r.get(7)?;
            Ok(FaceSample {
                key: r.get(0)?,
                media_id: r.get(1)?,
                index: r.get(2)?,
                x: r.get(3)?,
                y: r.get(4)?,
                w: r.get(5)?,
                h: r.get(6)?,
                embedding: blob.chunks_exact(4).map(|b| f32::from_le_bytes([b[0], b[1], b[2], b[3]])).collect(),
            })
        })?;
        for row in rows {
            db.faces.push(row?);
        }
        let mut stmt = self.conn.prepare("SELECT data FROM people ORDER BY rowid")?;
        for row in stmt.query_map([], |r| r.get::<_, String>(0))? {
            db.people.push(serde_json::from_str(&row?).map_err(|e| Failure::Corrupt(e.to_string()))?);
        }
        let mut stmt = self.conn.prepare("SELECT media_id FROM indexed")?;
        for row in stmt.query_map([], |r| r.get::<_, String>(0))? {
            db.indexed_media.insert(row?);
        }
        Ok(db)
    }

    fn put_items<'a>(&self, items: impl Iterator<Item = &'a MediaItem>) -> Result<(), String> {
        let mut stmt = self
            .conn
            .prepare_cached("INSERT OR REPLACE INTO items(id, data) VALUES(?1, ?2)")
            .map_err(text)?;
        for item in items {
            stmt.execute(params![item.id, serde_json::to_string(item).map_err(text)?]).map_err(text)?;
        }
        Ok(())
    }

    fn put_prefs(&self, prefs: &MusicPrefs) -> Result<(), String> {
        self.conn
            .execute(
                "INSERT OR REPLACE INTO meta(key, value) VALUES('music_prefs', ?1)",
                [serde_json::to_string(prefs).map_err(text)?],
            )
            .map_err(text)?;
        Ok(())
    }

    /// When each story was watched. Not worth an error: at worst some are offered again.
    pub fn load_seen(&self) -> HashMap<String, i64> {
        self.conn
            .query_row("SELECT value FROM meta WHERE key='stories_seen'", [], |r| r.get::<_, String>(0))
            .ok()
            .and_then(|raw| serde_json::from_str(&raw).ok())
            .unwrap_or_default()
    }

    pub fn save_seen(&self, seen: &HashMap<String, i64>) -> Result<(), String> {
        let raw = serde_json::to_string(seen).map_err(text)?;
        self.conn
            .execute("INSERT OR REPLACE INTO meta(key, value) VALUES('stories_seen', ?1)", [raw])
            .map_err(text)?;
        Ok(())
    }

    /// When trash auto-cleaning first became available here: files trashed earlier are counted from then.
    pub fn trash_epoch(&self, now: i64) -> Result<i64, String> {
        self.conn
            .execute("INSERT OR IGNORE INTO meta(key, value) VALUES('trash_epoch', ?1)", [now.to_string()])
            .map_err(text)?;
        let raw: String = self
            .conn
            .query_row("SELECT value FROM meta WHERE key='trash_epoch'", [], |r| r.get(0))
            .map_err(text)?;
        Ok(raw.parse().unwrap_or(now))
    }

    fn put_faces<'a>(&self, faces: &[FaceSample], indexed: impl Iterator<Item = &'a String>) -> Result<(), String> {
        let mut stmt = self
            .conn
            .prepare_cached(
                "INSERT INTO faces(key, media_id, idx, x, y, w, h, embedding) VALUES(?1,?2,?3,?4,?5,?6,?7,?8)
                 ON CONFLICT(key) DO UPDATE SET media_id=?2, idx=?3, x=?4, y=?5, w=?6, h=?7, embedding=?8",
            )
            .map_err(text)?;
        for f in faces {
            let blob: Vec<u8> = f.embedding.iter().flat_map(|v| v.to_le_bytes()).collect();
            stmt.execute(params![f.key, f.media_id, f.index, f.x, f.y, f.w, f.h, blob]).map_err(text)?;
        }
        let mut stmt = self
            .conn
            .prepare_cached("INSERT OR IGNORE INTO indexed(media_id) VALUES(?1)")
            .map_err(text)?;
        for id in indexed {
            stmt.execute([id]).map_err(text)?;
        }
        Ok(())
    }

    fn put_people(&self, old: &[Person], new: &[Person]) -> Result<(), String> {
        let before: HashMap<&str, &Person> = old.iter().map(|p| (p.id.as_str(), p)).collect();
        let kept: HashSet<&str> = new.iter().map(|p| p.id.as_str()).collect();
        for id in before.keys().filter(|id| !kept.contains(*id)) {
            self.conn.execute("DELETE FROM people WHERE id=?1", [id]).map_err(text)?;
        }
        let mut stmt = self
            .conn
            .prepare_cached("INSERT INTO people(id, data) VALUES(?1, ?2) ON CONFLICT(id) DO UPDATE SET data=?2")
            .map_err(text)?;
        for p in new.iter().filter(|p| before.get(p.id.as_str()) != Some(p)) {
            stmt.execute(params![p.id, serde_json::to_string(p).map_err(text)?]).map_err(text)?;
        }
        Ok(())
    }

    fn transaction(&self, f: impl FnOnce() -> Result<(), String>) -> Result<(), String> {
        let tx = self.conn.unchecked_transaction().map_err(text)?;
        f()?;
        tx.commit().map_err(text)
    }

    fn replace_people(&self, people: &[Person]) -> Result<(), String> {
        self.transaction(|| {
            self.conn.execute("DELETE FROM people", []).map_err(text)?;
            self.put_people(&[], people)
        })
    }

    pub fn save_items<'a>(
        &self,
        changed: impl Iterator<Item = &'a MediaItem>,
        removed: &[String],
    ) -> Result<(), String> {
        self.transaction(|| {
            for id in removed {
                self.conn.execute("DELETE FROM items WHERE id=?1", [id]).map_err(text)?;
            }
            self.put_items(changed)
        })
    }

    /// Stores a merged scan. Faces and preferences are passed only when media ids changed.
    pub fn save_scan(&self, diff: &Diff, relinked: Option<(&FaceDb, &MusicPrefs)>) -> Result<(), String> {
        self.transaction(|| {
            for id in &diff.removed {
                self.conn.execute("DELETE FROM items WHERE id=?1", [id]).map_err(text)?;
            }
            self.put_items(diff.changed.iter())?;
            if let Some((faces, prefs)) = relinked {
                self.conn
                    .execute_batch("DELETE FROM faces; DELETE FROM people; DELETE FROM indexed;")
                    .map_err(text)?;
                self.put_faces(&faces.faces, faces.indexed_media.iter())?;
                self.put_people(&[], &faces.people)?;
                self.put_prefs(prefs)?;
            }
            Ok(())
        })
    }

    pub fn save_prefs(&self, prefs: &MusicPrefs) -> Result<(), String> {
        self.put_prefs(prefs)
    }

    pub fn save_faces(
        &self,
        faces: &[FaceSample],
        indexed: &[String],
        old: &[Person],
        new: &[Person],
    ) -> Result<(), String> {
        self.transaction(|| {
            self.put_faces(faces, indexed.iter())?;
            self.put_people(old, new)
        })
    }

    pub fn save_people(&self, old: &[Person], new: &[Person]) -> Result<(), String> {
        self.transaction(|| self.put_people(old, new))
    }

    /// Refreshes the backup copy at most once a day.
    pub fn backup_if_stale(&self) -> Result<(), String> {
        let target = self.dir.join(BACKUP);
        let fresh = fs::metadata(&target)
            .and_then(|m| m.modified())
            .ok()
            .and_then(|t| t.elapsed().ok())
            .is_some_and(|age| age < BACKUP_AGE);
        if fresh {
            return Ok(());
        }
        let tmp = self.dir.join("rallery.db.bak.tmp");
        let _ = fs::remove_file(&tmp);
        self.conn.execute("VACUUM INTO ?1", [tmp.to_string_lossy()]).map_err(text)?;
        fs::rename(&tmp, &target).map_err(text)
    }
}
