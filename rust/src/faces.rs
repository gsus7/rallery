//! Face samples, greedy clustering and people edits.

use crate::catalog::Catalog;
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::collections::{HashMap, HashSet};

const MATCH: f32 = 0.62;

#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct FaceSample {
    pub key: String,
    pub media_id: String,
    pub index: i32,
    pub embedding: Vec<f32>,
    #[serde(default)]
    pub x: f32,
    #[serde(default)]
    pub y: f32,
    #[serde(default)]
    pub w: f32,
    #[serde(default)]
    pub h: f32,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Person {
    pub id: String,
    #[serde(default)]
    pub name: String,
    #[serde(default)]
    pub hidden: bool,
    #[serde(default)]
    pub cover_media_id: String,
    #[serde(default)]
    pub face_keys: Vec<String>,
}

#[derive(Clone, Debug, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct FaceDb {
    #[serde(default)]
    pub faces: Vec<FaceSample>,
    #[serde(default)]
    pub people: Vec<Person>,
    #[serde(default)]
    pub indexed_media: HashSet<String>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct IngestFaces {
    #[serde(default)]
    faces: Vec<FaceSample>,
    #[serde(default)]
    media_ids: Vec<String>,
}

/// A parsed batch from the indexer, normalized and ready to be stored.
pub struct Batch {
    pub faces: Vec<FaceSample>,
    pub media_ids: Vec<String>,
}

pub fn parse_batch(json: &str) -> Result<Batch, String> {
    let payload: IngestFaces = serde_json::from_str(json).map_err(|e| format!("bad faces json: {e}"))?;
    let mut faces = payload.faces;
    for face in &mut faces {
        if face.key.is_empty() {
            face.key = format!("{}:{}", face.media_id, face.index);
        }
        l2_normalize(&mut face.embedding);
    }
    Ok(Batch { faces, media_ids: payload.media_ids })
}

fn next_id(people: &[Person]) -> u64 {
    people
        .iter()
        .filter_map(|p| p.id.strip_prefix("person-")?.parse::<u64>().ok())
        .max()
        .unwrap_or(0)
        + 1
}

impl FaceDb {
    /// The number for the next new person.
    pub fn next_id(&self) -> u64 {
        next_id(&self.people)
    }

    pub fn ingest(&mut self, batch: &Batch) -> usize {
        let mut by_key: HashMap<String, usize> =
            self.faces.iter().enumerate().map(|(i, f)| (f.key.clone(), i)).collect();
        for face in &batch.faces {
            if let Some(&i) = by_key.get(&face.key) {
                self.faces[i] = face.clone();
            } else {
                by_key.insert(face.key.clone(), self.faces.len());
                self.faces.push(face.clone());
            }
        }
        self.indexed_media.extend(batch.media_ids.iter().cloned());
        self.recluster();
        self.faces.len()
    }

    /// Follows files whose ids changed and drops the ones forgotten by the catalog.
    pub fn follow(&mut self, renamed: &HashMap<String, String>, forgotten: &HashSet<String>) {
        let moved = |id: &String| renamed.get(id).unwrap_or(id).clone();
        // Face keys are built from media ids, so they have to change together.
        let mut keys: HashMap<String, String> = HashMap::new();
        self.faces.retain(|f| !forgotten.contains(&f.media_id));
        for face in &mut self.faces {
            face.media_id = moved(&face.media_id);
            let key = format!("{}:{}", face.media_id, face.index);
            keys.insert(std::mem::replace(&mut face.key, key.clone()), key);
        }
        self.indexed_media =
            self.indexed_media.iter().filter(|id| !forgotten.contains(*id)).map(moved).collect();
        for person in &mut self.people {
            person.face_keys = person.face_keys.iter().filter_map(|k| keys.get(k).cloned()).collect();
            person.cover_media_id = if forgotten.contains(&person.cover_media_id) {
                String::new()
            } else {
                moved(&person.cover_media_id)
            };
        }
        self.people.retain(|p| !p.face_keys.is_empty());
    }

    /// Gives a fresh id to people that share one (older versions could produce duplicates).
    pub fn repair_ids(&mut self) -> bool {
        let mut next = next_id(&self.people);
        let mut seen = HashSet::new();
        let mut repaired = false;
        for person in &mut self.people {
            if !seen.insert(person.id.clone()) {
                person.id = format!("person-{next}");
                next += 1;
                repaired = true;
            }
        }
        repaired
    }

    /// Keeps existing assignments and puts every unassigned face into the closest cluster.
    pub fn recluster(&mut self) {
        let by_key: HashMap<&str, usize> =
            self.faces.iter().enumerate().map(|(i, f)| (f.key.as_str(), i)).collect();
        let mut people = std::mem::take(&mut self.people);
        for person in &mut people {
            person.face_keys.retain(|k| by_key.contains_key(k.as_str()));
        }
        people.retain(|p| !p.face_keys.is_empty());

        let mut assigned = vec![false; self.faces.len()];
        let mut clusters: Vec<Cluster> = Vec::with_capacity(people.len());
        for person in &people {
            let mut cluster = Cluster::default();
            for key in &person.face_keys {
                let i = by_key[key.as_str()];
                assigned[i] = true;
                cluster.add(&self.faces[i].embedding);
            }
            clusters.push(cluster);
        }

        let mut next = next_id(&people);
        for (face, _) in self.faces.iter().zip(&assigned).filter(|(_, done)| !**done) {
            let mut best: Option<(usize, f32)> = None;
            for (i, cluster) in clusters.iter().enumerate() {
                let sim = cosine(&face.embedding, &cluster.center);
                if sim >= MATCH && best.map(|b| sim > b.1).unwrap_or(true) {
                    best = Some((i, sim));
                }
            }
            if let Some((i, _)) = best {
                people[i].face_keys.push(face.key.clone());
                clusters[i].add(&face.embedding);
            } else {
                people.push(Person {
                    id: format!("person-{next}"),
                    name: String::new(),
                    hidden: false,
                    cover_media_id: face.media_id.clone(),
                    face_keys: vec![face.key.clone()],
                });
                next += 1;
                let mut cluster = Cluster::default();
                cluster.add(&face.embedding);
                clusters.push(cluster);
            }
        }
        for person in &mut people {
            if person.cover_media_id.is_empty() {
                person.cover_media_id = self.faces[by_key[person.face_keys[0].as_str()]].media_id.clone();
            }
        }
        self.people = people;
    }

    pub fn people_json(&self, catalog: &Catalog) -> Value {
        // Only photos that are in the library now: deleted and trashed ones do not count.
        let media: HashMap<&str, &str> = self
            .faces
            .iter()
            .filter(|f| catalog.get(&f.media_id).is_some_and(|m| !m.trashed && !m.hidden))
            .map(|f| (f.key.as_str(), f.media_id.as_str()))
            .collect();
        let mut people: Vec<(&Person, Vec<&str>)> = self
            .people
            .iter()
            .map(|p| {
                let mut seen = HashSet::new();
                let ids = p.face_keys.iter().filter_map(|k| media.get(k.as_str()).copied());
                (p, ids.filter(|id| seen.insert(*id)).collect::<Vec<_>>())
            })
            .filter(|(_, ids)| !ids.is_empty())
            .collect();
        people.sort_by(|a, b| b.1.len().cmp(&a.1.len()));
        json!({
            "people": people.iter().map(|(p, ids)| {
                let cover = if ids.contains(&p.cover_media_id.as_str()) { p.cover_media_id.as_str() } else { ids[0] };
                json!({
                    "id": p.id,
                    "name": if p.name.is_empty() { "Без имени" } else { p.name.as_str() },
                    "named": !p.name.is_empty(),
                    "hidden": p.hidden,
                    "count": ids.len(),
                    "coverId": cover,
                    "coverPath": catalog.get(cover).map(|c| c.path.as_str()).unwrap_or_default(),
                })
            }).collect::<Vec<_>>(),
            "indexed": self.indexed_media.len(),
            "faces": self.faces.len(),
        })
    }

    pub fn person_media_ids(&self, person_id: &str) -> Vec<String> {
        let Some(person) = self.people.iter().find(|p| p.id == person_id) else {
            return Vec::new();
        };
        let media: HashMap<&str, &str> =
            self.faces.iter().map(|f| (f.key.as_str(), f.media_id.as_str())).collect();
        let mut seen = HashSet::new();
        person
            .face_keys
            .iter()
            .filter_map(|key| media.get(key.as_str()))
            .filter(|id| seen.insert(**id))
            .map(|id| id.to_string())
            .collect()
    }

    pub fn name_person(&mut self, id: &str, name: &str) -> Result<(), String> {
        let person = self.people.iter_mut().find(|p| p.id == id).ok_or("person not found")?;
        person.name = name.trim().to_string();
        Ok(())
    }

    pub fn hide_person(&mut self, id: &str, hidden: bool) -> Result<(), String> {
        let person = self.people.iter_mut().find(|p| p.id == id).ok_or("person not found")?;
        person.hidden = hidden;
        Ok(())
    }

    pub fn merge(&mut self, ids: &[String]) -> Result<String, String> {
        if ids.len() < 2 {
            return Err("need at least two people".into());
        }
        let target = ids[0].clone();
        let mut keys = Vec::new();
        let mut name = String::new();
        let mut cover = String::new();
        for id in ids {
            let person = self.people.iter().find(|p| p.id == *id).ok_or("person not found")?;
            keys.extend(person.face_keys.clone());
            if name.is_empty() {
                name = person.name.clone();
            }
            if cover.is_empty() {
                cover = person.cover_media_id.clone();
            }
        }
        keys.sort();
        keys.dedup();
        self.people.retain(|p| !ids.contains(&p.id) || p.id == target);
        let person = self.people.iter_mut().find(|p| p.id == target).ok_or("person not found")?;
        person.face_keys = keys;
        if person.name.is_empty() {
            person.name = name;
        }
        if person.cover_media_id.is_empty() {
            person.cover_media_id = cover;
        }
        Ok(target)
    }

    /// Moves this person's faces found in `media_ids` into one new person.
    pub fn split_media(&mut self, person_id: &str, media_ids: &[String]) -> Result<String, String> {
        let wanted: HashSet<&String> = media_ids.iter().collect();
        let keys: HashSet<&str> =
            self.faces.iter().filter(|f| wanted.contains(&f.media_id)).map(|f| f.key.as_str()).collect();
        let new_id = format!("person-{}", next_id(&self.people));
        let person = self
            .people
            .iter_mut()
            .find(|p| p.id == person_id)
            .ok_or("person not found")?;
        let (moved, kept): (Vec<String>, Vec<String>) =
            person.face_keys.iter().cloned().partition(|k| keys.contains(k.as_str()));
        if moved.is_empty() {
            return Err("Лица на выбранных фото не найдены".into());
        }
        if kept.is_empty() {
            return Err("Оставьте хотя бы одно фото у этого человека".into());
        }
        person.face_keys = kept;
        let media_of = |key: &str| {
            self.faces.iter().find(|f| f.key == key).map(|f| f.media_id.clone()).unwrap_or_default()
        };
        if wanted.contains(&person.cover_media_id) {
            person.cover_media_id = media_of(&person.face_keys[0]);
        }
        let cover_media_id = media_of(&moved[0]);
        self.people.push(Person {
            id: new_id.clone(),
            name: String::new(),
            hidden: false,
            cover_media_id,
            face_keys: moved,
        });
        Ok(new_id)
    }

    pub fn faces_for_media(&self, media_id: &str) -> Value {
        let faces: Vec<Value> = self
            .faces
            .iter()
            .filter(|f| f.media_id == media_id)
            .map(|f| {
                let person = self.people.iter().find(|p| p.face_keys.contains(&f.key));
                json!({
                    "key": f.key,
                    "x": f.x, "y": f.y, "w": f.w, "h": f.h,
                    "personId": person.map(|p| p.id.clone()),
                    "personName": person.map(|p| p.name.clone()),
                })
            })
            .collect();
        json!({ "faces": faces })
    }

    pub fn pending_media_ids(&self, catalog: &Catalog, limit: usize) -> Value {
        let indexed = &self.indexed_media;
        let mut ids = Vec::new();
        for item in &catalog.items {
            if item.trashed || item.hidden {
                continue;
            }
            if item.kind != "image" && item.kind != "video" {
                continue;
            }
            if indexed.contains(&item.id) {
                continue;
            }
            ids.push(json!({
                "id": item.id,
                "path": item.path,
                "kind": item.kind,
                "uri": item.uri,
            }));
            if ids.len() >= limit {
                break;
            }
        }
        json!({ "items": ids, "remaining": catalog.items.iter().filter(|i| (i.kind=="image"||i.kind=="video") && !i.trashed && !indexed.contains(&i.id)).count() })
    }
}

/// Running sum of embeddings, so adding a face does not revisit the whole cluster.
#[derive(Default)]
struct Cluster {
    sum: Vec<f32>,
    center: Vec<f32>,
}

impl Cluster {
    fn add(&mut self, embedding: &[f32]) {
        if self.sum.is_empty() {
            self.sum = embedding.to_vec();
        } else if self.sum.len() == embedding.len() {
            self.sum.iter_mut().zip(embedding).for_each(|(a, b)| *a += b);
        }
        self.center.clone_from(&self.sum);
        l2_normalize(&mut self.center);
    }
}

fn l2_normalize(v: &mut [f32]) {
    let mut sum = 0.0f32;
    for x in v.iter() {
        sum += x * x;
    }
    let n = sum.sqrt();
    if n > 1e-6 {
        for x in v.iter_mut() {
            *x /= n;
        }
    }
}

pub fn cosine(a: &[f32], b: &[f32]) -> f32 {
    if a.is_empty() || a.len() != b.len() {
        return 0.0;
    }
    a.iter().zip(b.iter()).map(|(x, y)| x * y).sum()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn clusters_similar_faces() {
        let mut db = FaceDb::default();
        let json = r#"{"mediaIds":["image:1","image:2","image:3"],"faces":[
            {"key":"image:1:0","mediaId":"image:1","index":0,"embedding":[1.0,0.0,0.0]},
            {"key":"image:2:0","mediaId":"image:2","index":0,"embedding":[0.99,0.01,0.0]},
            {"key":"image:3:0","mediaId":"image:3","index":0,"embedding":[0.0,1.0,0.0]}
        ]}"#;
        db.ingest(&parse_batch(json).unwrap());
        assert_eq!(db.people.len(), 2);
        db.merge(&db.people.iter().map(|p| p.id.clone()).collect::<Vec<_>>()).unwrap();
        assert_eq!(db.people.len(), 1);
    }

    fn face(media: &str, embedding: &str) -> String {
        format!(r#"{{"faces":[{{"key":"{media}:0","mediaId":"{media}","index":0,"embedding":{embedding}}}]}}"#)
    }

    #[test]
    fn ids_stay_unique_after_merge() {
        let mut db = FaceDb::default();
        for (m, e) in [("a", "[1,0,0,0]"), ("b", "[0,1,0,0]"), ("c", "[0,0,1,0]")] {
            db.ingest(&parse_batch(&face(m, e)).unwrap());
        }
        db.merge(&["person-1".into(), "person-2".into()]).unwrap();
        db.ingest(&parse_batch(&face("d", "[0,0,0,1]")).unwrap());
        let ids: HashSet<_> = db.people.iter().map(|p| p.id.clone()).collect();
        assert_eq!(ids.len(), 3);
        assert_eq!(db.people.len(), 3);
    }

    #[test]
    fn splits_selected_media() {
        let mut db = FaceDb::default();
        for m in ["a", "b", "c"] {
            db.ingest(&parse_batch(&face(m, "[1,0]")).unwrap());
        }
        assert!(db.split_media("person-1", &["a".into(), "b".into(), "c".into()]).is_err());
        let id = db.split_media("person-1", &["a".into(), "c".into()]).unwrap();
        assert_eq!(db.person_media_ids(&id), ["a", "c"]);
        assert_eq!(db.person_media_ids("person-1"), ["b"]);
        assert_eq!(db.people[0].cover_media_id, "b");
    }

    #[test]
    fn follows_swapped_and_forgotten_media() {
        let mut db = FaceDb::default();
        for (m, e) in [("a", "[1,0,0]"), ("b", "[0,1,0]"), ("c", "[0,0,1]")] {
            db.ingest(&parse_batch(&face(m, e)).unwrap());
        }
        let renamed = HashMap::from([("a".to_string(), "b".to_string()), ("b".to_string(), "a".to_string())]);
        db.follow(&renamed, &HashSet::from(["c".to_string()]));
        assert_eq!(db.person_media_ids("person-1"), ["b"]);
        assert_eq!(db.person_media_ids("person-2"), ["a"]);
        assert_eq!((db.people.len(), db.faces.len()), (2, 2));
    }
}
