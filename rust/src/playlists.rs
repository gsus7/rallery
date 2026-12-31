//! Lists of songs put together by hand.

use serde::{Deserialize, Serialize};
use std::collections::{HashMap, HashSet};

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct Playlist {
    pub id: String,
    pub name: String,
    /// Ids of tracks. Some may be in the trash or on a card that is out: they keep their places.
    #[serde(default)]
    pub tracks: Vec<String>,
}

/// What to change; everything is optional.
#[derive(Default, Deserialize)]
#[serde(default)]
pub struct Edit {
    pub name: Option<String>,
    pub add: Vec<String>,
    pub remove: Vec<String>,
    /// The tracks on the screen in their new order.
    pub order: Vec<String>,
}

impl Playlist {
    /// Returns how many tracks were added.
    pub fn apply(&mut self, edit: Edit) -> usize {
        if let Some(name) = edit.name.map(|n| n.trim().to_string()).filter(|n| !n.is_empty()) {
            self.name = name;
        }
        let gone: HashSet<String> = edit.remove.into_iter().collect();
        self.tracks.retain(|t| !gone.contains(t));
        let mut known: HashSet<String> = self.tracks.iter().cloned().collect();
        // The tracks that are not on the screen stay where they are.
        let order: Vec<String> = edit.order.into_iter().filter(|t| known.contains(t)).collect();
        let moved: HashSet<String> = order.iter().cloned().collect();
        if moved.len() == order.len() {
            let mut next = order.into_iter();
            for track in self.tracks.iter_mut().filter(|t| moved.contains(*t)) {
                *track = next.next().unwrap();
            }
        }
        let before = self.tracks.len();
        self.tracks.extend(edit.add.into_iter().filter(|t| known.insert(t.clone())));
        self.tracks.len() - before
    }

    /// Follows tracks that got other ids; returns whether anything changed.
    pub fn follow(&mut self, renamed: &HashMap<String, String>) -> bool {
        let mut changed = false;
        for track in &mut self.tracks {
            if let Some(id) = renamed.get(track) {
                track.clone_from(id);
                changed = true;
            }
        }
        changed
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn list(ids: &[&str]) -> Vec<String> {
        ids.iter().map(|s| s.to_string()).collect()
    }

    #[test]
    fn edits_keep_what_is_not_shown() {
        let mut p = Playlist { id: "1".into(), name: "Дорога".into(), tracks: list(&["a", "b", "c", "d"]) };
        // "b" is in the trash, so the screen shows a, c, d.
        p.apply(Edit { order: list(&["d", "a", "c"]), ..Default::default() });
        assert_eq!(p.tracks, list(&["d", "b", "a", "c"]));
        assert_eq!(p.apply(Edit { add: list(&["a", "e", "e"]), remove: list(&["c"]), name: Some("  ".into()), ..Default::default() }), 1);
        assert_eq!((p.name.as_str(), p.tracks.clone()), ("Дорога", list(&["d", "b", "a", "e"])));
        // An order that names a track twice is a mistake.
        p.apply(Edit { order: list(&["a", "a", "d"]), ..Default::default() });
        assert_eq!(p.tracks, list(&["d", "b", "a", "e"]));
        assert!(p.follow(&HashMap::from([("b".into(), "f".into())])));
        assert_eq!(p.tracks, list(&["d", "f", "a", "e"]));
    }
}
