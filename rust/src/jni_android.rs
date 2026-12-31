//! JNI bindings for `com.winegrower.rallery.core.NativeCore`.

use crate::api;
use crate::cutout;
use crate::erase;
use crate::words;
use jni::objects::{JByteArray, JClass, JFloatArray, JIntArray, JString};
use jni::sys::{jboolean, jbyteArray, jfloatArray, jint, jintArray, jlong, jstring};
use jni::JNIEnv;

fn arg(env: &mut JNIEnv, value: &JString) -> String {
    env.get_string(value).map(String::from).unwrap_or_default()
}

fn ret(env: &mut JNIEnv, value: String) -> jstring {
    env.new_string(value)
        .map(|s| s.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

macro_rules! jni_str {
    ($name:ident, $body:expr) => {
        #[no_mangle]
        pub extern "system" fn $name<'l>(mut env: JNIEnv<'l>, _class: JClass<'l>) -> jstring {
            ret(&mut env, api::run(|| $body))
        }
    };
}

#[no_mangle]
pub extern "system" fn Java_com_winegrower_rallery_core_NativeCore_setup<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    data_dir: JString<'l>,
) -> jstring {
    let data_dir = arg(&mut env, &data_dir);
    ret(&mut env, api::run(|| api::setup(&data_dir)))
}

#[no_mangle]
pub extern "system" fn Java_com_winegrower_rallery_core_NativeCore_ingestCatalog<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    payload: JString<'l>,
) -> jstring {
    let payload = arg(&mut env, &payload);
    ret(&mut env, api::run(|| api::ingest_catalog(&payload)))
}

#[no_mangle]
pub extern "system" fn Java_com_winegrower_rallery_core_NativeCore_listItems<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    kind: JString<'l>,
    query: JString<'l>,
    towns: JString<'l>,
    offset: jint,
    limit: jint,
    include_hidden: jboolean,
) -> jstring {
    let kind = arg(&mut env, &kind);
    let query = arg(&mut env, &query);
    let towns = arg(&mut env, &towns);
    ret(
        &mut env,
        api::run(|| api::list_items(&kind, &query, &towns, offset, limit, include_hidden != 0)),
    )
}

#[no_mangle]
pub extern "system" fn Java_com_winegrower_rallery_core_NativeCore_folders<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    kind: JString<'l>,
) -> jstring {
    let kind = arg(&mut env, &kind);
    ret(&mut env, api::run(|| api::folders(&kind)))
}

#[no_mangle]
pub extern "system" fn Java_com_winegrower_rallery_core_NativeCore_folderItems<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    bucket_path: JString<'l>,
    kind: JString<'l>,
    offset: jint,
    limit: jint,
) -> jstring {
    let bucket_path = arg(&mut env, &bucket_path);
    let kind = arg(&mut env, &kind);
    ret(
        &mut env,
        api::run(|| api::folder_items(&bucket_path, &kind, offset, limit)),
    )
}

#[no_mangle]
pub extern "system" fn Java_com_winegrower_rallery_core_NativeCore_item<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    id: JString<'l>,
) -> jstring {
    let id = arg(&mut env, &id);
    ret(&mut env, api::run(|| api::item(&id)))
}

#[no_mangle]
pub extern "system" fn Java_com_winegrower_rallery_core_NativeCore_setFavorite<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    ids: JString<'l>,
    favorite: jboolean,
) -> jstring {
    let ids = arg(&mut env, &ids);
    ret(&mut env, api::run(|| api::set_favorite(&ids, favorite != 0)))
}

#[no_mangle]
pub extern "system" fn Java_com_winegrower_rallery_core_NativeCore_setHidden<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    ids: JString<'l>,
    hidden: jboolean,
) -> jstring {
    let ids = arg(&mut env, &ids);
    ret(&mut env, api::run(|| api::set_hidden(&ids, hidden != 0)))
}

#[no_mangle]
pub extern "system" fn Java_com_winegrower_rallery_core_NativeCore_trash<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    ids: JString<'l>,
    trash_dir: JString<'l>,
) -> jstring {
    let ids = arg(&mut env, &ids);
    let trash_dir = arg(&mut env, &trash_dir);
    ret(&mut env, api::run(|| api::trash(&ids, &trash_dir)))
}

#[no_mangle]
pub extern "system" fn Java_com_winegrower_rallery_core_NativeCore_restore<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    ids: JString<'l>,
) -> jstring {
    let ids = arg(&mut env, &ids);
    ret(&mut env, api::run(|| api::restore(&ids)))
}

#[no_mangle]
pub extern "system" fn Java_com_winegrower_rallery_core_NativeCore_deleteForever<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    ids: JString<'l>,
) -> jstring {
    let ids = arg(&mut env, &ids);
    ret(&mut env, api::run(|| api::delete_forever(&ids)))
}

#[no_mangle]
pub extern "system" fn Java_com_winegrower_rallery_core_NativeCore_setCaption<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    ids: JString<'l>,
    caption: JString<'l>,
) -> jstring {
    let ids = arg(&mut env, &ids);
    let caption = arg(&mut env, &caption);
    ret(&mut env, api::run(|| api::set_caption(&ids, &caption)))
}

#[no_mangle]
pub extern "system" fn Java_com_winegrower_rallery_core_NativeCore_forget<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    ids: JString<'l>,
) -> jstring {
    let ids = arg(&mut env, &ids);
    ret(&mut env, api::run(|| api::forget(&ids)))
}

#[no_mangle]
pub extern "system" fn Java_com_winegrower_rallery_core_NativeCore_adopt<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    payload: JString<'l>,
) -> jstring {
    let payload = arg(&mut env, &payload);
    ret(&mut env, api::run(|| api::adopt(&payload)))
}

jni_str!(
    Java_com_winegrower_rallery_core_NativeCore_emptyTrash,
    api::empty_trash()
);
jni_str!(
    Java_com_winegrower_rallery_core_NativeCore_trashList,
    api::trash_list()
);
jni_str!(
    Java_com_winegrower_rallery_core_NativeCore_hiddenItems,
    api::hidden_items()
);

#[no_mangle]
pub extern "system" fn Java_com_winegrower_rallery_core_NativeCore_favorites<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    kind: JString<'l>,
) -> jstring {
    let kind = arg(&mut env, &kind);
    ret(&mut env, api::run(|| api::favorites(&kind)))
}

#[no_mangle]
pub extern "system" fn Java_com_winegrower_rallery_core_NativeCore_copyItem<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    id: JString<'l>,
    dest: JString<'l>,
) -> jstring {
    let id = arg(&mut env, &id);
    let dest = arg(&mut env, &dest);
    ret(&mut env, api::run(|| api::copy_item(&id, &dest)))
}

#[no_mangle]
pub extern "system" fn Java_com_winegrower_rallery_core_NativeCore_moveItem<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    id: JString<'l>,
    dest: JString<'l>,
) -> jstring {
    let id = arg(&mut env, &id);
    let dest = arg(&mut env, &dest);
    ret(&mut env, api::run(|| api::move_item(&id, &dest)))
}

#[no_mangle]
pub extern "system" fn Java_com_winegrower_rallery_core_NativeCore_renameItem<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    id: JString<'l>,
    name: JString<'l>,
) -> jstring {
    let id = arg(&mut env, &id);
    let name = arg(&mut env, &name);
    ret(&mut env, api::run(|| api::rename_item(&id, &name)))
}

#[no_mangle]
pub extern "system" fn Java_com_winegrower_rallery_core_NativeCore_stories<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    now_ms: jlong,
    clock_offset: jlong,
) -> jstring {
    ret(&mut env, api::run(|| api::stories(now_ms, clock_offset)))
}

#[no_mangle]
pub extern "system" fn Java_com_winegrower_rallery_core_NativeCore_storySeen<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    id: JString<'l>,
    now_ms: jlong,
) -> jstring {
    let id = arg(&mut env, &id);
    ret(&mut env, api::run(|| api::story_seen(&id, now_ms)))
}

#[no_mangle]
pub extern "system" fn Java_com_winegrower_rallery_core_NativeCore_storyItems<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    ids: JString<'l>,
) -> jstring {
    let ids = arg(&mut env, &ids);
    ret(&mut env, api::run(|| api::story_items(&ids)))
}

jni_str!(
    Java_com_winegrower_rallery_core_NativeCore_audioFolders,
    api::audio_folders()
);

#[no_mangle]
pub extern "system" fn Java_com_winegrower_rallery_core_NativeCore_setFolderStories<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    path: JString<'l>,
    enabled: jboolean,
) -> jstring {
    let path = arg(&mut env, &path);
    ret(
        &mut env,
        api::run(|| api::set_folder_stories(&path, enabled != 0)),
    )
}

#[no_mangle]
pub extern "system" fn Java_com_winegrower_rallery_core_NativeCore_setTrackStories<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    id: JString<'l>,
    enabled: jboolean,
) -> jstring {
    let id = arg(&mut env, &id);
    ret(
        &mut env,
        api::run(|| api::set_track_stories(&id, enabled != 0)),
    )
}

#[no_mangle]
pub extern "system" fn Java_com_winegrower_rallery_core_NativeCore_trackStoryEnabled<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    id: JString<'l>,
) -> jstring {
    let id = arg(&mut env, &id);
    ret(&mut env, api::run(|| api::track_story_enabled(&id)))
}

#[no_mangle]
pub extern "system" fn Java_com_winegrower_rallery_core_NativeCore_ingestFaces<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    payload: JString<'l>,
) -> jstring {
    let payload = arg(&mut env, &payload);
    ret(&mut env, api::run(|| api::ingest_faces(&payload)))
}

jni_str!(
    Java_com_winegrower_rallery_core_NativeCore_people,
    api::people()
);

#[no_mangle]
pub extern "system" fn Java_com_winegrower_rallery_core_NativeCore_personItems<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    id: JString<'l>,
) -> jstring {
    let id = arg(&mut env, &id);
    ret(&mut env, api::run(|| api::person_items(&id)))
}

#[no_mangle]
pub extern "system" fn Java_com_winegrower_rallery_core_NativeCore_namePerson<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    id: JString<'l>,
    name: JString<'l>,
) -> jstring {
    let id = arg(&mut env, &id);
    let name = arg(&mut env, &name);
    ret(&mut env, api::run(|| api::name_person(&id, &name)))
}

#[no_mangle]
pub extern "system" fn Java_com_winegrower_rallery_core_NativeCore_hidePerson<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    id: JString<'l>,
    hidden: jboolean,
) -> jstring {
    let id = arg(&mut env, &id);
    ret(&mut env, api::run(|| api::hide_person(&id, hidden != 0)))
}

#[no_mangle]
pub extern "system" fn Java_com_winegrower_rallery_core_NativeCore_mergePeople<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    ids: JString<'l>,
) -> jstring {
    let ids = arg(&mut env, &ids);
    ret(&mut env, api::run(|| api::merge_people(&ids)))
}

#[no_mangle]
pub extern "system" fn Java_com_winegrower_rallery_core_NativeCore_splitMedia<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    person_id: JString<'l>,
    ids_json: JString<'l>,
) -> jstring {
    let person_id = arg(&mut env, &person_id);
    let ids_json = arg(&mut env, &ids_json);
    ret(&mut env, api::run(|| api::split_media(&person_id, &ids_json)))
}

#[no_mangle]
pub extern "system" fn Java_com_winegrower_rallery_core_NativeCore_facesForMedia<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    id: JString<'l>,
) -> jstring {
    let id = arg(&mut env, &id);
    ret(&mut env, api::run(|| api::faces_for_media(&id)))
}

#[no_mangle]
pub extern "system" fn Java_com_winegrower_rallery_core_NativeCore_pendingFaces<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    limit: jint,
) -> jstring {
    ret(&mut env, api::run(|| api::pending_faces(limit)))
}

#[no_mangle]
pub extern "system" fn Java_com_winegrower_rallery_core_NativeCore_pendingDetails<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    with_place: jboolean,
    limit: jint,
) -> jstring {
    ret(&mut env, api::run(|| api::pending_details(with_place != 0, limit)))
}

#[no_mangle]
pub extern "system" fn Java_com_winegrower_rallery_core_NativeCore_saveDetails<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    payload: JString<'l>,
) -> jstring {
    let payload = arg(&mut env, &payload);
    ret(&mut env, api::run(|| api::save_details(&payload)))
}

/// Returns null if there is nothing to cut out.
#[no_mangle]
pub extern "system" fn Java_com_winegrower_rallery_core_NativeCore_cutOut<'l>(
    env: JNIEnv<'l>,
    _class: JClass<'l>,
    pixels: JIntArray<'l>,
    width: jint,
    height: jint,
    hint: JByteArray<'l>,
) -> jbyteArray {
    let work = || {
        let mut colors = vec![0i32; env.get_array_length(&pixels).ok()? as usize];
        env.get_int_array_region(&pixels, 0, &mut colors).ok()?;
        let hint = env.convert_byte_array(&hint).ok()?;
        let mask = cutout::cut_out(&colors, width.max(0) as usize, height.max(0) as usize, &hint)?;
        env.byte_array_from_slice(&mask).ok()
    };
    match std::panic::catch_unwind(std::panic::AssertUnwindSafe(work)) {
        Ok(Some(mask)) => mask.into_raw(),
        _ => std::ptr::null_mut(),
    }
}

/// Returns null if there is nothing to copy from.
#[no_mangle]
pub extern "system" fn Java_com_winegrower_rallery_core_NativeCore_erase<'l>(
    env: JNIEnv<'l>,
    _class: JClass<'l>,
    pixels: JIntArray<'l>,
    width: jint,
    height: jint,
    mask: JByteArray<'l>,
) -> jintArray {
    let work = || {
        let mut colors = vec![0i32; env.get_array_length(&pixels).ok()? as usize];
        env.get_int_array_region(&pixels, 0, &mut colors).ok()?;
        let mask = env.convert_byte_array(&mask).ok()?;
        let result = erase::erase(&colors, width.max(0) as usize, height.max(0) as usize, &mask)?;
        let array = env.new_int_array(result.len() as jint).ok()?;
        env.set_int_array_region(&array, 0, &result).ok()?;
        Some(array)
    };
    match std::panic::catch_unwind(std::panic::AssertUnwindSafe(work)) {
        Ok(Some(array)) => array.into_raw(),
        _ => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_winegrower_rallery_core_NativeCore_pendingLooks<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    limit: jint,
) -> jstring {
    ret(&mut env, api::run(|| api::pending_looks(limit)))
}

#[no_mangle]
pub extern "system" fn Java_com_winegrower_rallery_core_NativeCore_saveLooks<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    payload: JString<'l>,
) -> jstring {
    let payload = arg(&mut env, &payload);
    ret(&mut env, api::run(|| api::save_looks(&payload)))
}

jni_str!(
    Java_com_winegrower_rallery_core_NativeCore_similar,
    api::similar()
);

#[no_mangle]
pub extern "system" fn Java_com_winegrower_rallery_core_NativeCore_pendingWords<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    limit: jint,
) -> jstring {
    ret(&mut env, api::run(|| api::pending_words(limit)))
}

#[no_mangle]
pub extern "system" fn Java_com_winegrower_rallery_core_NativeCore_saveWords<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    payload: JString<'l>,
) -> jstring {
    let payload = arg(&mut env, &payload);
    ret(&mut env, api::run(|| api::save_words(&payload)))
}

#[no_mangle]
pub extern "system" fn Java_com_winegrower_rallery_core_NativeCore_words<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    id: JString<'l>,
) -> jstring {
    let id = arg(&mut env, &id);
    ret(&mut env, api::run(|| api::words(&id)))
}

#[no_mangle]
pub extern "system" fn Java_com_winegrower_rallery_core_NativeCore_nextText<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
) -> jstring {
    ret(&mut env, api::run(|| api::next_text()))
}

#[no_mangle]
pub extern "system" fn Java_com_winegrower_rallery_core_NativeCore_saveText<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    payload: JString<'l>,
) -> jstring {
    let payload = arg(&mut env, &payload);
    ret(&mut env, api::run(|| api::save_text(&payload)))
}

#[no_mangle]
pub extern "system" fn Java_com_winegrower_rallery_core_NativeCore_textPages<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    id: JString<'l>,
    mtime: jlong,
    size: jlong,
) -> jstring {
    let id = arg(&mut env, &id);
    ret(&mut env, api::run(|| api::text_pages(&id, mtime, size)))
}

#[no_mangle]
pub extern "system" fn Java_com_winegrower_rallery_core_NativeCore_findTexts<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    query: JString<'l>,
) -> jstring {
    let query = arg(&mut env, &query);
    ret(&mut env, api::run(|| api::find_texts(&query)))
}

#[no_mangle]
pub extern "system" fn Java_com_winegrower_rallery_core_NativeCore_playlists<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
) -> jstring {
    ret(&mut env, api::run(|| api::playlists()))
}

#[no_mangle]
pub extern "system" fn Java_com_winegrower_rallery_core_NativeCore_editPlaylist<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    id: JString<'l>,
    payload: JString<'l>,
) -> jstring {
    let id = arg(&mut env, &id);
    let payload = arg(&mut env, &payload);
    ret(&mut env, api::run(|| api::edit_playlist(&id, &payload)))
}

#[no_mangle]
pub extern "system" fn Java_com_winegrower_rallery_core_NativeCore_deletePlaylist<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    id: JString<'l>,
) -> jstring {
    let id = arg(&mut env, &id);
    ret(&mut env, api::run(|| api::delete_playlist(&id)))
}

#[no_mangle]
pub extern "system" fn Java_com_winegrower_rallery_core_NativeCore_tidyWords<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    text: JString<'l>,
) -> jstring {
    let text = arg(&mut env, &text);
    ret(&mut env, api::run(|| api::tidy_words(&text)))
}

/// Nine numbers for every line: x and y of its four corners, then its row.
#[no_mangle]
pub extern "system" fn Java_com_winegrower_rallery_core_NativeCore_textLines<'l>(
    env: JNIEnv<'l>,
    _class: JClass<'l>,
    map: JFloatArray<'l>,
    width: jint,
    height: jint,
) -> jfloatArray {
    let work = || {
        let mut chances = vec![0f32; env.get_array_length(&map).ok()? as usize];
        env.get_float_array_region(&map, 0, &mut chances).ok()?;
        let found = words::lines(&chances, width.max(0) as usize, height.max(0) as usize);
        let numbers: Vec<f32> =
            found.iter().flat_map(|l| l.corners.iter().flat_map(|p| [p.0, p.1]).chain([l.row as f32])).collect();
        let array = env.new_float_array(numbers.len() as jint).ok()?;
        env.set_float_array_region(&array, 0, &numbers).ok()?;
        Some(array)
    };
    match std::panic::catch_unwind(std::panic::AssertUnwindSafe(work)) {
        Ok(Some(array)) => array.into_raw(),
        _ => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_winegrower_rallery_core_NativeCore_setDates<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    payload: JString<'l>,
) -> jstring {
    let payload = arg(&mut env, &payload);
    ret(&mut env, api::run(|| api::set_dates(&payload)))
}

jni_str!(
    Java_com_winegrower_rallery_core_NativeCore_undatedItems,
    api::undated_items()
);

#[no_mangle]
pub extern "system" fn Java_com_winegrower_rallery_core_NativeCore_setStoryMusic<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    id: JString<'l>,
    path: JString<'l>,
) -> jstring {
    let (id, path) = (arg(&mut env, &id), arg(&mut env, &path));
    ret(&mut env, api::run(|| api::set_story_music(&id, &path)))
}

#[no_mangle]
pub extern "system" fn Java_com_winegrower_rallery_core_NativeCore_backUp<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    path: JString<'l>,
) -> jstring {
    let path = arg(&mut env, &path);
    ret(&mut env, api::run(|| api::back_up(&path)))
}

#[no_mangle]
pub extern "system" fn Java_com_winegrower_rallery_core_NativeCore_loadBackup<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    path: JString<'l>,
) -> jstring {
    let path = arg(&mut env, &path);
    ret(&mut env, api::run(|| api::load_backup(&path)))
}

jni_str!(
    Java_com_winegrower_rallery_core_NativeCore_backupWorth,
    api::backup_worth()
);
