package com.winegrower.rallery.core

/** JNI bridge to `rallery-core`. Every call returns JSON or `{"error":"..."}`. */
object NativeCore {
    init {
        System.loadLibrary("rallery_core")
    }

    @JvmStatic external fun setup(dataDir: String): String
    @JvmStatic external fun ingestCatalog(payload: String): String
    @JvmStatic external fun listItems(kind: String, query: String, townsJson: String, offset: Int, limit: Int, includeHidden: Boolean): String
    @JvmStatic external fun folders(kind: String): String
    @JvmStatic external fun folderItems(bucketPath: String, kind: String, offset: Int, limit: Int): String
    @JvmStatic external fun item(id: String): String
    @JvmStatic external fun setFavorite(idsJson: String, favorite: Boolean): String
    @JvmStatic external fun setHidden(idsJson: String, hidden: Boolean): String
    @JvmStatic external fun setCaption(idsJson: String, caption: String): String
    @JvmStatic external fun forget(idsJson: String): String
    @JvmStatic external fun adopt(payload: String): String
    @JvmStatic external fun trash(idsJson: String, trashDir: String): String
    @JvmStatic external fun restore(idsJson: String): String
    @JvmStatic external fun deleteForever(idsJson: String): String
    @JvmStatic external fun emptyTrash(): String
    @JvmStatic external fun trashList(): String
    @JvmStatic external fun hiddenItems(): String
    @JvmStatic external fun favorites(kind: String): String
    @JvmStatic external fun copyItem(id: String, destDir: String): String
    @JvmStatic external fun moveItem(id: String, destDir: String): String
    @JvmStatic external fun renameItem(id: String, newName: String): String
    @JvmStatic external fun stories(nowMs: Long, clockOffsetMs: Long): String
    @JvmStatic external fun storySeen(id: String, nowMs: Long): String
    @JvmStatic external fun storyItems(idsJson: String): String
    @JvmStatic external fun audioFolders(): String
    @JvmStatic external fun setFolderStories(path: String, enabled: Boolean): String
    @JvmStatic external fun setTrackStories(id: String, enabled: Boolean): String
    @JvmStatic external fun trackStoryEnabled(id: String): String
    @JvmStatic external fun ingestFaces(payload: String): String
    @JvmStatic external fun people(): String
    @JvmStatic external fun personItems(id: String): String
    @JvmStatic external fun namePerson(id: String, name: String): String
    @JvmStatic external fun hidePerson(id: String, hidden: Boolean): String
    @JvmStatic external fun mergePeople(idsJson: String): String
    @JvmStatic external fun splitMedia(personId: String, idsJson: String): String
    @JvmStatic external fun facesForMedia(id: String): String
    @JvmStatic external fun pendingFaces(limit: Int): String
    @JvmStatic external fun pendingDetails(withPlace: Boolean, limit: Int): String
    /** Not JSON: the opacity of every pixel, or null. `rust/src/cutout.rs` describes the [hint]. */
    @JvmStatic external fun cutOut(pixels: IntArray, width: Int, height: Int, hint: ByteArray): ByteArray?
    /** Not JSON: the photo without what the [mask] marks, or null. `rust/src/erase.rs` describes both. */
    @JvmStatic external fun erase(pixels: IntArray, width: Int, height: Int, mask: ByteArray): IntArray?
    @JvmStatic external fun pendingLooks(limit: Int): String
    @JvmStatic external fun saveLooks(payload: String): String
    @JvmStatic external fun similar(): String
    @JvmStatic external fun setDates(payload: String): String
    @JvmStatic external fun undatedItems(): String
    @JvmStatic external fun setStoryMusic(id: String, path: String): String
    @JvmStatic external fun pendingWords(limit: Int): String
    @JvmStatic external fun saveWords(payload: String): String
    @JvmStatic external fun words(id: String): String
    /** Not JSON: nine numbers for every line of text on the [map], or null. `rust/src/jni_android.rs` describes them. */
    @JvmStatic external fun textLines(map: FloatArray, width: Int, height: Int): FloatArray?
    @JvmStatic external fun saveDetails(payload: String): String
    @JvmStatic external fun tidyWords(text: String): String
    @JvmStatic external fun nextText(): String
    @JvmStatic external fun saveText(payload: String): String
    @JvmStatic external fun textPages(id: String, mtime: Long, size: Long): String
    @JvmStatic external fun findTexts(query: String): String
    @JvmStatic external fun playlists(): String
    @JvmStatic external fun editPlaylist(id: String, payload: String): String
    @JvmStatic external fun deletePlaylist(id: String): String
    @JvmStatic external fun backUp(path: String): String
    @JvmStatic external fun backupWorth(): String
    @JvmStatic external fun loadBackup(path: String): String
}
