package com.winegrower.rallery.core

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaScannerConnection
import android.os.Environment
import com.winegrower.rallery.docs.DocumentReader
import com.winegrower.rallery.map.TripNames
import com.winegrower.rallery.map.WorldMap
import com.winegrower.rallery.map.townQueries
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.TimeZone

class MediaRepository(private val context: Context) {
    private val scanner = MediaScanner(context)
    private val tripNames = TripNames(context)
    private val reader = TextReader(context)
    // A few files at a time, so thumbnails still get their share of the storage.
    private val detailReaders = Dispatchers.IO.limitedParallelism(3)
    val trashDir: String =
        File(Environment.getExternalStorageDirectory(), ".RalleryTrash").absolutePath

    suspend fun setup() = withContext(Dispatchers.IO) {
        parseObject(NativeCore.setup(context.filesDir.absolutePath))
    }

    /** Returns how many entries changed. */
    suspend fun rescan(): Int = withContext(Dispatchers.IO) {
        val payload = scanner.scan()
        parseObject(NativeCore.ingestCatalog(payload)).optInt("changed")
    }

    /** [towns] comes from [townsIn] for the same [query]. */
    suspend fun list(kind: String, query: String = "", towns: String = "[]", offset: Int = 0, limit: Int = Int.MAX_VALUE, hidden: Boolean = false) =
        withContext(Dispatchers.IO) { parsePage(NativeCore.listItems(kind, query, towns, offset, limit, hidden)) }

    /** The towns that a search may mean, for [list]. */
    suspend fun townsIn(query: String): String = withContext(Dispatchers.IO) {
        // Without the map the search still works by name and date.
        runCatching { townQueries(query) { WorldMap.get(context).named(it) } }.getOrDefault("[]")
    }

    suspend fun folders(kind: String) = withContext(Dispatchers.IO) { parseFolders(NativeCore.folders(kind)) }

    suspend fun folderItems(path: String, kind: String) =
        withContext(Dispatchers.IO) { parsePage(NativeCore.folderItems(path, kind, 0, 5000)) }

    suspend fun item(id: String) = withContext(Dispatchers.IO) { parseObject(NativeCore.item(id)).toMediaItem() }

    suspend fun setFavorite(ids: Collection<String>, favorite: Boolean) = withContext(Dispatchers.IO) {
        parseObject(NativeCore.setFavorite(idsJson(ids), favorite))
    }

    suspend fun setHidden(ids: Collection<String>, hidden: Boolean) = withContext(Dispatchers.IO) {
        parseObject(NativeCore.setHidden(idsJson(ids), hidden))
    }

    /** The same caption for all of them; an empty one removes it. */
    suspend fun setCaption(ids: Collection<String>, caption: String) = withContext(Dispatchers.IO) {
        parseObject(NativeCore.setCaption(idsJson(ids), caption))
    }

    /** Files that went into the safe leave nothing behind here. */
    suspend fun forget(items: Collection<MediaItem>) = withContext(Dispatchers.IO) {
        parseObject(NativeCore.forget(idsJson(items.map { it.id })))
        notifyMedia(items.map { it.path })
    }

    /** A file that came back from the safe keeps what was known about it. */
    suspend fun adopt(item: MediaItem, file: File) = withContext(Dispatchers.IO) {
        val payload = JSONObject()
            .put("id", item.id)
            .put("path", file.path)
            .put("name", file.name)
            .put("mime", item.mime)
            .put("kind", item.kind)
            .put("size", item.size)
            .put("mtime", item.mtime)
            .put("taken", item.taken)
            .put("favorite", item.favorite)
            .put("caption", item.caption)
            .put("chosen", if (item.chosen) item.taken else JSONObject.NULL)
        parseObject(NativeCore.adopt(payload.toString()))
        notifyMedia(listOf(file.path))
    }

    suspend fun trash(ids: Collection<String>): List<String> = withContext(Dispatchers.IO) {
        val obj = parseObject(NativeCore.trash(idsJson(ids), trashDir))
        val moved = obj.optJSONArray("moved")
        val paths = buildList {
            if (moved != null) for (i in 0 until moved.length()) add(moved.getString(i))
        }
        notifyMedia(paths)
        paths
    }

    suspend fun restore(ids: Collection<String>) = withContext(Dispatchers.IO) {
        val obj = parseObject(NativeCore.restore(idsJson(ids)))
        val arr = obj.optJSONArray("restored")
        val paths = buildList { if (arr != null) for (i in 0 until arr.length()) add(arr.getString(i)) }
        notifyMedia(paths)
    }

    suspend fun deleteForever(ids: Collection<String>) = withContext(Dispatchers.IO) {
        parseObject(NativeCore.deleteForever(idsJson(ids)))
    }

    suspend fun emptyTrash() = withContext(Dispatchers.IO) { parseObject(NativeCore.emptyTrash()) }

    suspend fun trashList() = withContext(Dispatchers.IO) { parseItems(NativeCore.trashList()) }

    suspend fun hiddenItems() = withContext(Dispatchers.IO) { parsePage(NativeCore.hiddenItems()).items }

    suspend fun favorites() = withContext(Dispatchers.IO) { parsePage(NativeCore.favorites("")).items }

    suspend fun copy(id: String, dest: String) = withContext(Dispatchers.IO) {
        val path = parseObject(NativeCore.copyItem(id, dest)).optString("path")
        notifyMedia(listOf(path))
        path
    }

    suspend fun move(id: String, dest: String) = withContext(Dispatchers.IO) {
        val path = parseObject(NativeCore.moveItem(id, dest)).optString("path")
        notifyMedia(listOf(path))
        path
    }

    suspend fun rename(id: String, name: String) = withContext(Dispatchers.IO) {
        val path = parseObject(NativeCore.renameItem(id, name)).optString("path")
        notifyMedia(listOf(path))
        path
    }

    /** Sets dates by hand; null goes back to the date of the file, which the next scan finds. */
    suspend fun setDates(dates: Map<String, Long?>) = withContext(Dispatchers.IO) {
        val payload = JSONArray(dates.map { (id, taken) -> JSONObject().put("id", id).put("taken", taken ?: JSONObject.NULL) })
        parseObject(NativeCore.setDates(payload.toString()))
    }

    suspend fun undated() = withContext(Dispatchers.IO) { parsePage(NativeCore.undatedItems()).items }

    /** [path] is the file with the music, null means silence. */
    suspend fun setStoryMusic(id: String, path: String?) = withContext(Dispatchers.IO) {
        parseObject(NativeCore.setStoryMusic(id, path.orEmpty()))
    }

    /** A watched story is not offered again soon. */
    suspend fun storySeen(id: String) = withContext(Dispatchers.IO) {
        parseObject(NativeCore.storySeen(id, System.currentTimeMillis()))
    }

    suspend fun stories() = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        tripNames.apply(parseStories(NativeCore.stories(now, TimeZone.getDefault().getOffset(now).toLong())))
    }

    suspend fun storyItems(ids: List<String>) = withContext(Dispatchers.IO) {
        parseItems(NativeCore.storyItems(idsJson(ids)))
    }

    suspend fun audioFolders() = withContext(Dispatchers.IO) { parseFolders(NativeCore.audioFolders()) }

    suspend fun setFolderStories(path: String, enabled: Boolean) = withContext(Dispatchers.IO) {
        parseObject(NativeCore.setFolderStories(path, enabled))
    }

    suspend fun setTrackStories(id: String, enabled: Boolean) = withContext(Dispatchers.IO) {
        parseObject(NativeCore.setTrackStories(id, enabled))
    }

    suspend fun trackStoryEnabled(id: String) = withContext(Dispatchers.IO) {
        parseObject(NativeCore.trackStoryEnabled(id))
    }

    suspend fun ingestFaces(payload: String) = withContext(Dispatchers.IO) {
        parseObject(NativeCore.ingestFaces(payload))
    }

    suspend fun people() = withContext(Dispatchers.IO) { parsePeople(NativeCore.people()) }

    suspend fun personItems(id: String) = withContext(Dispatchers.IO) { parseItems(NativeCore.personItems(id)) }

    suspend fun namePerson(id: String, name: String) = withContext(Dispatchers.IO) {
        parseObject(NativeCore.namePerson(id, name))
    }

    suspend fun hidePerson(id: String, hidden: Boolean) = withContext(Dispatchers.IO) {
        parseObject(NativeCore.hidePerson(id, hidden))
    }

    suspend fun mergePeople(ids: Collection<String>) = withContext(Dispatchers.IO) {
        parseObject(NativeCore.mergePeople(idsJson(ids)))
    }

    suspend fun splitMedia(personId: String, ids: Collection<String>) = withContext(Dispatchers.IO) {
        parseObject(NativeCore.splitMedia(personId, idsJson(ids)))
    }

    suspend fun pendingFaces(limit: Int = 12) = withContext(Dispatchers.IO) {
        parseObject(NativeCore.pendingFaces(limit))
    }

    /** Reads date and place from up to [limit] files. Returns how many were read and how many entries changed. */
    suspend fun readDetails(limit: Int): Pair<Int, Int> {
        val withPlace = canReadPlace(context)
        val pending = withContext(Dispatchers.IO) { parseObject(NativeCore.pendingDetails(withPlace, limit)) }.getJSONArray("items")
        if (pending.length() == 0) return 0 to 0
        val read = coroutineScope {
            List(pending.length()) { i ->
                async(detailReaders) {
                    val file = pending.getJSONObject(i)
                    val details = readFileDetails(file.getString("path"), file.getString("kind"))
                    JSONObject()
                        .put("id", file.getString("id"))
                        .put("mtime", file.getLong("mtime"))
                        .put("size", file.getLong("size"))
                        .put("withPlace", withPlace)
                        .put("taken", details.taken)
                        .put("lat", details.place?.first)
                        .put("lon", details.place?.second)
                }
            }.awaitAll()
        }
        val result = withContext(Dispatchers.IO) { parseObject(NativeCore.saveDetails(JSONArray(read).toString())) }
        // Files that changed meanwhile stay pending; a later scan brings them back.
        return result.optInt("saved") to result.optInt("changed")
    }

    /** Looks at up to [limit] photos for [similar]; returns how many are left. */
    suspend fun readLooks(limit: Int): Int {
        val pending = withContext(Dispatchers.IO) { parseObject(NativeCore.pendingLooks(limit)) }
        val items = pending.getJSONArray("items")
        if (items.length() == 0) return 0
        val looks = coroutineScope {
            List(items.length()) { i ->
                async(detailReaders) {
                    val file = items.getJSONObject(i)
                    val look = readPhotoLook(file.getString("path"))
                    JSONObject()
                        .put("id", file.getString("id"))
                        .put("mtime", file.getLong("mtime"))
                        .put("size", file.getLong("size"))
                        // An unreadable file is remembered as well, or it would be tried for ever.
                        .put("hash", look?.hash.orEmpty())
                        .put("tones", look?.tones.orEmpty())
                        .put("sharp", look?.sharp ?: 0f)
                }
            }.awaitAll()
        }
        val saved = withContext(Dispatchers.IO) { parseObject(NativeCore.saveLooks(JSONArray(looks).toString())) }.optInt("saved")
        // Nothing could be stored: the files have changed, and only a new scan helps.
        return if (saved == 0) 0 else pending.optInt("left") - saved
    }

    /** Reads the text in the next photo; returns how many are left. */
    suspend fun readNextWords(): Int {
        val pending = withContext(Dispatchers.IO) { parseObject(NativeCore.pendingWords(1)) }
        val file = pending.getJSONArray("items").optJSONObject(0) ?: return 0
        val saved = readWords(file.getString("id"), file).getBoolean("saved")
        // The file has changed, and only a new scan helps.
        return if (saved) pending.optInt("left") - 1 else 0
    }

    /** The text in a photo; it is read now if it was not before. */
    suspend fun words(id: String): String {
        val known = withContext(Dispatchers.IO) { parseObject(NativeCore.words(id)) }
        return (if (known.getBoolean("known")) known else readWords(id, known)).getString("text")
    }

    private suspend fun readWords(id: String, file: JSONObject): JSONObject {
        val payload = JSONObject()
            .put("id", id)
            .put("mtime", file.getLong("mtime"))
            .put("size", file.getLong("size"))
            .put("text", reader.read(file.getString("path")))
        return withContext(Dispatchers.IO) { parseObject(NativeCore.saveWords(payload.toString())) }
    }

    /** Makes the text of the next document searchable; returns how many are left, or null if there was none. [pause] may wait. */
    suspend fun readNextDocument(pause: suspend () -> Unit): Int? {
        val next = withContext(Dispatchers.IO) { parseObject(NativeCore.nextText()) }
        val left = next.getInt("left")
        if (left == 0) return null
        val pages = DocumentReader.pages(context, File(next.getString("path")), ::readScan) { _, _ -> pause() }
        saveDocument(next.getString("id"), next.getLong("mtime"), next.getLong("size"), pages)
        return left - 1
    }

    private suspend fun readScan(page: Bitmap): String {
        val text = reader.read(page)
        return parseObject(NativeCore.tidyWords(text)).getString("text")
    }

    /** The text of a document, page by page; read now if it was not before. */
    suspend fun documentPages(item: MediaItem, onPage: suspend (index: Int, count: Int) -> Unit): List<String> {
        // A file from another app is not in the library.
        if (item.id.startsWith("external:")) return DocumentReader.pages(context, File(item.path), null, onPage)
        val known = withContext(Dispatchers.IO) { parseObject(NativeCore.textPages(item.id, item.mtime, item.size)) }
        if (known.getBoolean("known")) return known.getJSONArray("pages").run { List(length(), ::getString) }
        return DocumentReader.pages(context, File(item.path), ::readScan, onPage).also { saveDocument(item.id, item.mtime, item.size, it) }
    }

    private suspend fun saveDocument(id: String, mtime: Long, size: Long, pages: List<String>) = withContext(Dispatchers.IO) {
        val payload = JSONObject().put("id", id).put("mtime", mtime).put("size", size).put("pages", JSONArray(pages))
        parseObject(NativeCore.saveText(payload.toString()))
    }

    /** Documents by id that have words of [query] in their text. */
    suspend fun findInDocuments(query: String): Map<String, InsideDocument> = withContext(Dispatchers.IO) { parseInside(NativeCore.findTexts(query)) }

    suspend fun playlists(): List<Playlist> = withContext(Dispatchers.IO) { parsePlaylists(NativeCore.playlists()) }

    /** Changes a playlist, or makes a new one without an [id]. Returns its id and how many tracks were added. */
    suspend fun editPlaylist(
        id: String?,
        name: String? = null,
        add: Collection<String> = emptyList(),
        remove: Collection<String> = emptyList(),
        order: Collection<String> = emptyList(),
    ): Pair<String, Int> = withContext(Dispatchers.IO) {
        val edit = JSONObject().put("add", JSONArray(add)).put("remove", JSONArray(remove)).put("order", JSONArray(order))
        if (name != null) edit.put("name", name)
        parseObject(NativeCore.editPlaylist(id.orEmpty(), edit.toString())).run { getString("id") to getInt("added") }
    }

    suspend fun deletePlaylist(id: String) = withContext(Dispatchers.IO) { parseObject(NativeCore.deletePlaylist(id)) }

    /** Writes what the user has put in to [file]. */
    suspend fun backUp(file: File) = withContext(Dispatchers.IO) { parseObject(NativeCore.backUp(file.path)) }

    /** How many things a copy would keep, and a mark that changes with any of them. */
    suspend fun backupWorth(): Pair<Int, String> = withContext(Dispatchers.IO) {
        parseObject(NativeCore.backupWorth()).run { getInt("count") to getString("mark") }
    }

    /** Adds what is in such a file to what is here. */
    suspend fun loadBackup(file: File) = withContext(Dispatchers.IO) { parseObject(NativeCore.loadBackup(file.path)) }

    /** Frees the memory of the reader until it is needed again. */
    suspend fun closeReader() = reader.close()

    suspend fun similar() = withContext(Dispatchers.Default) { parseSimilar(NativeCore.similar()) }

    fun notifyMedia(paths: List<String>) {
        if (paths.isNotEmpty()) {
            MediaScannerConnection.scanFile(context, paths.toTypedArray(), null, null)
        }
    }
}
