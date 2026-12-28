//! Story-music preferences: folder and track toggles.

use serde::{Deserialize, Serialize};
use std::collections::{HashMap, HashSet};

#[derive(Clone, Debug, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct MusicPrefs {
    /// Folder path -> enabled. Missing means default enabled for Music-like folders.
    #[serde(default)]
    pub folders: HashMap<String, bool>,
    /// Track id -> explicit override.
    #[serde(default)]
    pub tracks: HashMap<String, bool>,
}

impl MusicPrefs {
    pub fn folder_enabled(&self, path: &str) -> bool {
        self.folders.get(path).copied().unwrap_or(true)
    }

    pub fn track_enabled(&self, track_id: &str, folder: &str) -> bool {
        if !self.folder_enabled(folder) {
            return false;
        }
        self.tracks.get(track_id).copied().unwrap_or(true)
    }

    pub fn follow(&mut self, renamed: &HashMap<String, String>) {
        self.tracks = std::mem::take(&mut self.tracks)
            .into_iter()
            .map(|(id, on)| (renamed.get(&id).cloned().unwrap_or(id), on))
            .collect();
    }

    pub fn set_folder(&mut self, path: &str, enabled: bool) {
        self.folders.insert(path.to_string(), enabled);
    }

    pub fn set_track(&mut self, id: &str, enabled: bool) {
        self.tracks.insert(id.to_string(), enabled);
    }

    #[allow(dead_code)]
    pub fn allowed_track_ids(
        &self,
        tracks: &[(String, String)],
    ) -> HashSet<String> {
        tracks
            .iter()
            .filter(|(id, folder)| self.track_enabled(id, folder))
            .map(|(id, _)| id.clone())
            .collect()
    }
}
