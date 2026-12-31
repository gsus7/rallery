//! Text of documents. It is large and can be read from the files again, so it lives in a database of its own:
//! searching it does not hold up the catalog, and a damaged one is simply started anew.

use rusqlite::{params, Connection, OptionalExtension};
use serde::Serialize;
use std::collections::{HashMap, HashSet};
use std::fs;
use std::path::Path;
use std::time::Duration;

const DB: &str = "texts.db";
/// Raise it when documents have to be read again.
const VERSION: i32 = 1;
/// Longer than any book worth searching.
const MAX_CHARS: usize = 3_000_000;
/// A document that was begun so often and never finished must be what brings the app down.
const MAX_TRIES: i64 = 5;
/// Stands between pages.
pub const PAGE: char = '\u{c}';
const SNIPPET_BEFORE: usize = 30;
const SNIPPET: usize = 140;

pub struct Texts {
    conn: Connection,
}

/// Which version of a file was read.
#[derive(Clone, Copy, PartialEq)]
pub struct Stamp {
    pub mtime: i64,
    pub size: i64,
}

#[derive(Debug, PartialEq, Serialize)]
pub struct Found {
    pub id: String,
    /// For every word of the query, whether it is there.
    pub words: Vec<bool>,
    pub page: usize,
    pub snippet: String,
}

fn text(e: impl std::fmt::Display) -> String {
    e.to_string()
}

fn open_at(path: &Path) -> rusqlite::Result<Connection> {
    let conn = Connection::open(path)?;
    conn.busy_timeout(Duration::from_secs(5))?;
    conn.pragma_update(None, "journal_mode", "WAL")?;
    conn.pragma_update(None, "synchronous", "NORMAL")?;
    let version: i32 = conn.query_row("PRAGMA user_version", [], |r| r.get(0))?;
    if version != VERSION {
        // `key` goes before `text`: reading a column means reading all those before it.
        conn.execute_batch(
            "DROP TABLE IF EXISTS texts;
             CREATE TABLE texts(id TEXT PRIMARY KEY, mtime INTEGER NOT NULL, size INTEGER NOT NULL,
                 tries INTEGER NOT NULL, done INTEGER NOT NULL, key TEXT NOT NULL, text TEXT NOT NULL);",
        )?;
        conn.pragma_update(None, "user_version", VERSION)?;
    }
    conn.query_row("SELECT count(*) FROM texts WHERE done=2", [], |_| Ok(()))?;
    Ok(conn)
}

/// The same letters for the search. Every character stays one character, so places in both texts are the same.
pub fn fold(text: &str) -> String {
    text.chars().map(fold_char).collect()
}

fn fold_char(c: char) -> char {
    match c {
        PAGE => PAGE,
        c if c.is_whitespace() => ' ',
        'ё' | 'Ё' => 'е',
        c => {
            let mut lower = c.to_lowercase();
            match (lower.next(), lower.next()) {
                (Some(one), None) => one,
                _ => c,
            }
        }
    }
}

/// One space or line break where there were many; keeps pages apart.
fn tidy(text: &str) -> String {
    let mut out = String::with_capacity(text.len());
    let mut gap: Option<char> = None;
    for c in text.chars().take(MAX_CHARS) {
        if c == PAGE {
            gap = None;
            out.push(PAGE);
        } else if c.is_whitespace() {
            gap = if c == '\n' || gap == Some('\n') { Some('\n') } else { Some(' ') };
        } else if !c.is_control() {
            if let Some(space) = gap.take() {
                if !out.is_empty() && !out.ends_with(PAGE) {
                    out.push(space);
                }
            }
            out.push(c);
        }
    }
    out
}

/// The line around a place in the text, given in bytes of `key`.
fn snippet(key: &str, text: &str, at: usize) -> String {
    let place = key[..at].chars().count();
    let start = place.saturating_sub(SNIPPET_BEFORE);
    let around: Vec<char> = text.chars().skip(start).take(SNIPPET + 1).collect();
    // Another page is another context.
    let middle = (place - start).min(around.len());
    let mut from = around[..middle].iter().rposition(|&c| c == PAGE).map_or(0, |i| i + 1);
    let to = around[middle..].iter().position(|&c| c == PAGE).map_or(around.len(), |i| middle + i).min(SNIPPET);
    let cut = from == 0 && start > 0;
    if cut {
        // Begins with a whole word, if there is one before the place.
        from = around[..middle].iter().position(|c| c.is_whitespace()).map_or(from, |i| i + 1);
    }
    let line: String = around[from..to].iter().map(|c| if c.is_whitespace() { ' ' } else { *c }).collect();
    let more = to == SNIPPET && around.len() > SNIPPET;
    format!("{}{}{}", if cut { "…" } else { "" }, line.trim(), if more { "…" } else { "" })
}

impl Texts {
    pub fn open(dir: &Path) -> Result<Texts, String> {
        let path = dir.join(DB);
        let conn = open_at(&path).or_else(|_| {
            for suffix in ["", "-wal", "-shm"] {
                let _ = fs::remove_file(dir.join(format!("{DB}{suffix}")));
            }
            open_at(&path)
        });
        Ok(Texts { conn: conn.map_err(text)? })
    }

    /// Files that need no reading: either read as they are now, or given up on.
    pub fn known(&self) -> Result<HashMap<String, Stamp>, String> {
        let mut stmt = self.conn.prepare_cached("SELECT id, mtime, size FROM texts WHERE done=1 OR tries>=?1").map_err(text)?;
        let rows = stmt
            .query_map([MAX_TRIES], |r| Ok((r.get(0)?, Stamp { mtime: r.get(1)?, size: r.get(2)? })))
            .map_err(text)?;
        rows.collect::<Result<_, _>>().map_err(text)
    }

    /// Notes that a file is about to be read.
    pub fn begin(&self, id: &str, stamp: Stamp) -> Result<(), String> {
        self.conn
            .execute(
                "INSERT INTO texts(id, mtime, size, tries, done, key, text) VALUES(?1, ?2, ?3, 1, 0, '', '')
                 ON CONFLICT(id) DO UPDATE SET tries=CASE WHEN mtime=?2 AND size=?3 THEN tries+1 ELSE 1 END,
                     mtime=?2, size=?3, done=0, key='', text=''",
                params![id, stamp.mtime, stamp.size],
            )
            .map_err(text)?;
        Ok(())
    }

    pub fn save(&self, id: &str, stamp: Stamp, pages: &[String]) -> Result<(), String> {
        let all = tidy(&pages.join(&PAGE.to_string()));
        self.conn
            .execute(
                "INSERT OR REPLACE INTO texts(id, mtime, size, tries, done, key, text) VALUES(?1, ?2, ?3, 0, 1, ?4, ?5)",
                params![id, stamp.mtime, stamp.size, fold(&all), all],
            )
            .map_err(text)?;
        Ok(())
    }

    /// The pages of a file, or None if this version of it was not read.
    pub fn pages(&self, id: &str, stamp: Stamp) -> Result<Option<Vec<String>>, String> {
        let all: Option<String> = self
            .conn
            .query_row(
                "SELECT text FROM texts WHERE id=?1 AND mtime=?2 AND size=?3 AND done=1",
                params![id, stamp.mtime, stamp.size],
                |r| r.get(0),
            )
            .optional()
            .map_err(text)?;
        Ok(all.map(|t| t.split(PAGE).map(String::from).collect()))
    }

    /// Forgets the text of files that are gone.
    pub fn keep(&self, ids: &HashSet<&str>) -> Result<(), String> {
        let mut stmt = self.conn.prepare_cached("SELECT id FROM texts").map_err(text)?;
        let known: Vec<String> = stmt.query_map([], |r| r.get(0)).map_err(text)?.collect::<Result<_, _>>().map_err(text)?;
        for id in known.iter().filter(|id| !ids.contains(id.as_str())) {
            self.conn.execute("DELETE FROM texts WHERE id=?1", [id]).map_err(text)?;
        }
        Ok(())
    }

    /// Documents with at least one of the words of `query`, and the place that is worth showing.
    pub fn find(&self, query: &str) -> Result<Vec<Found>, String> {
        let query = fold(query);
        let words: Vec<&str> = query.split_whitespace().collect();
        if words.is_empty() {
            return Ok(Vec::new());
        }
        let phrase = words.join(" ");
        let mut stmt = self.conn.prepare_cached("SELECT rowid, id, key FROM texts WHERE done=1").map_err(text)?;
        let mut rows = stmt.query([]).map_err(text)?;
        let mut out = Vec::new();
        while let Some(row) = rows.next().map_err(text)? {
            let key = row.get_ref(2).and_then(|v| v.as_str().map_err(Into::into)).map_err(text)?;
            let places: Vec<Option<usize>> = words.iter().map(|w| key.find(w)).collect();
            if places.iter().all(Option::is_none) {
                continue;
            }
            // The words together say more than the first of them alone.
            let at = key.find(&phrase).or(places.iter().flatten().min().copied()).unwrap_or(0);
            let all: String = self
                .conn
                .prepare_cached("SELECT text FROM texts WHERE rowid=?1")
                .and_then(|mut s| s.query_row([row.get::<_, i64>(0)?], |r| r.get(0)))
                .map_err(text)?;
            out.push(Found {
                id: row.get(1).map_err(text)?,
                words: places.iter().map(Option::is_some).collect(),
                page: key[..at].matches(PAGE).count(),
                snippet: snippet(key, &all, at),
            });
        }
        Ok(out)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn temp(name: &str) -> std::path::PathBuf {
        let dir = std::env::temp_dir().join(format!("rallery-texts-{}-{name}", std::process::id()));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(&dir).unwrap();
        dir
    }

    fn pages(list: &[&str]) -> Vec<String> {
        list.iter().map(|s| s.to_string()).collect()
    }

    #[test]
    fn words_are_found_on_their_page() {
        let dir = temp("find");
        let texts = Texts::open(&dir).unwrap();
        let stamp = Stamp { mtime: 1, size: 2 };
        texts.save("a", stamp, &pages(&["Общие  положения", "", "Срок\nаренды — Всё лето"])).unwrap();
        texts.save("b", stamp, &pages(&["аренды срок"])).unwrap();
        let found = texts.find("срок АРЕНДЫ").unwrap();
        assert_eq!(found.len(), 2);
        assert_eq!((found[0].page, found[0].snippet.as_str()), (2, "Срок аренды — Всё лето"));
        assert_eq!(found[1].words, [true, true]);
        assert_eq!(texts.find("все").unwrap()[0].words, [true]);
        assert_eq!(texts.find("лето зима").unwrap()[0].words, [true, false]);
        assert!(texts.find("зима").unwrap().is_empty() && texts.find("  ").unwrap().is_empty());
        assert_eq!(texts.pages("a", stamp).unwrap().unwrap().len(), 3);
        assert!(texts.pages("a", Stamp { mtime: 9, size: 2 }).unwrap().is_none());
        texts.keep(&HashSet::from(["b"])).unwrap();
        assert_eq!(texts.find("срок").unwrap().len(), 1);
        let _ = fs::remove_dir_all(dir);
    }

    #[test]
    fn a_long_text_gives_a_short_snippet() {
        let long = format!("{} договор {}", "слово ".repeat(500), "дальше ".repeat(500));
        let key = fold(&long);
        let line = snippet(&key, &long, key.find("договор").unwrap());
        assert!(line.starts_with("…слово") && line.contains(" договор дальше") && line.ends_with('…'), "{line}");
        assert!(line.chars().count() <= SNIPPET + 2);
        let end = "начало договор";
        assert_eq!(snippet(&fold(end), end, fold(end).find("договор").unwrap()), end);
    }

    #[test]
    fn a_document_that_never_ends_is_left_alone() {
        let dir = temp("tries");
        let texts = Texts::open(&dir).unwrap();
        let stamp = Stamp { mtime: 1, size: 2 };
        for _ in 0..MAX_TRIES {
            assert!(texts.known().unwrap().is_empty());
            texts.begin("a", stamp).unwrap();
        }
        assert!(texts.known().unwrap().contains_key("a"));
        // Changed since: worth another try.
        texts.begin("a", Stamp { mtime: 3, size: 2 }).unwrap();
        assert!(texts.known().unwrap().is_empty());
        let _ = fs::remove_dir_all(dir);
    }

    #[test]
    fn a_damaged_database_is_started_anew() {
        let dir = temp("damaged");
        fs::write(dir.join(DB), vec![7u8; 9000]).unwrap();
        let texts = Texts::open(&dir).unwrap();
        texts.save("a", Stamp { mtime: 1, size: 2 }, &pages(&["слово"])).unwrap();
        assert_eq!(texts.find("слово").unwrap().len(), 1);
        let _ = fs::remove_dir_all(dir);
    }

    /// cargo test --release bench -- --ignored --nocapture
    #[test]
    #[ignore]
    fn bench_search() {
        let dir = temp("bench");
        let texts = Texts::open(&dir).unwrap();
        let page = "Арендодатель передаёт помещение, а арендатор принимает его. ".repeat(600);
        for i in 0..1000 {
            texts.save(&i.to_string(), Stamp { mtime: 1, size: 2 }, &[format!("{page} номер{i}")]).unwrap();
        }
        for query in ["номер999", "нет такого", "аренд"] {
            let t = std::time::Instant::now();
            let n = texts.find(query).unwrap().len();
            println!("{query}: {n} of 1000 documents, {:.0} ms", t.elapsed().as_secs_f64() * 1e3);
        }
        let _ = fs::remove_dir_all(dir);
    }
}
