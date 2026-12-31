package com.winegrower.rallery.core

import org.json.JSONArray
import org.json.JSONObject

data class MediaItem(
    val id: String,
    val mediaId: Long,
    val path: String,
    val uri: String,
    val name: String,
    val mime: String,
    val kind: String,
    val size: Long,
    val mtime: Long,
    val taken: Long,
    val width: Int,
    val height: Int,
    val durationMs: Long,
    val lat: Double?,
    val lon: Double?,
    val bucket: String,
    val bucketPath: String,
    val favorite: Boolean,
    val hidden: Boolean,
    val trashed: Boolean,
    val trashPath: String,
    val originalPath: String,
    /** For files in the trash: days until they are deleted for good. */
    val daysLeft: Int = 0,
    /** The date was set by hand. */
    val chosen: Boolean = false,
    /** The date comes from the shots before and after. */
    val inferred: Boolean = false,
    /** For music, as its tags say; empty if they do not. */
    val artist: String = "",
    val album: String = "",
    /** Its place in the album. */
    val track: Int = 0,
    /** What the user has written about it. */
    val caption: String = "",
)

data class FolderItem(
    val path: String,
    val name: String,
    val count: Int,
    val coverId: String,
    val coverPath: String,
    val storiesEnabled: Boolean = true,
)

data class StoryItem(
    val id: String,
    val title: String,
    val coverId: String,
    val coverPath: String,
    val count: Int,
    val itemIds: List<String>,
    val musicId: String?,
    val musicPath: String?,
    /** For a trip: its month, and latitude with longitude of its photos. */
    val whenText: String = "",
    val places: List<Pair<Double, Double>> = emptyList(),
)

data class PersonItem(
    val id: String,
    val name: String,
    val named: Boolean,
    val hidden: Boolean,
    val count: Int,
    val coverId: String,
    val coverPath: String,
)

/** The best photo goes first; [copies] are all the same picture. */
data class SimilarGroup(val items: List<MediaItem>, val copies: Boolean)

data class Page(val total: Int, val items: List<MediaItem>)

fun JSONObject.optStringOrEmpty(key: String): String =
    if (isNull(key)) "" else optString(key)

fun JSONObject.toMediaItem(): MediaItem = MediaItem(
    id = optString("id"),
    mediaId = optLong("mediaId"),
    path = optString("path"),
    uri = optStringOrEmpty("uri"),
    name = optString("name"),
    mime = optStringOrEmpty("mime"),
    kind = optString("kind"),
    size = optLong("size"),
    mtime = optLong("mtime"),
    taken = optLong("taken"),
    width = optInt("width"),
    height = optInt("height"),
    durationMs = optLong("durationMs"),
    lat = if (isNull("lat")) null else optDouble("lat"),
    lon = if (isNull("lon")) null else optDouble("lon"),
    bucket = optStringOrEmpty("bucket"),
    bucketPath = optStringOrEmpty("bucketPath"),
    favorite = optBoolean("favorite"),
    hidden = optBoolean("hidden"),
    trashed = optBoolean("trashed"),
    trashPath = optStringOrEmpty("trashPath"),
    originalPath = optStringOrEmpty("originalPath"),
    daysLeft = optInt("daysLeft"),
    chosen = optBoolean("chosen"),
    inferred = optBoolean("inferred"),
    artist = optStringOrEmpty("artist"),
    album = optStringOrEmpty("album"),
    track = optInt("track"),
    caption = optStringOrEmpty("caption"),
)

fun parseObject(raw: String): JSONObject {
    val obj = JSONObject(raw)
    if (obj.has("error")) error(obj.getString("error"))
    return obj
}

fun parsePage(raw: String): Page {
    val obj = parseObject(raw)
    val arr = obj.optJSONArray("items") ?: JSONArray()
    val items = buildList {
        for (i in 0 until arr.length()) add(arr.getJSONObject(i).toMediaItem())
    }
    return Page(obj.optInt("total", items.size), items)
}

fun parseSimilar(raw: String): List<SimilarGroup> {
    val groups = parseObject(raw).getJSONArray("groups")
    return List(groups.length()) { i ->
        val group = groups.getJSONObject(i)
        val items = group.getJSONArray("items")
        SimilarGroup(List(items.length()) { items.getJSONObject(it).toMediaItem() }, group.optBoolean("copies"))
    }
}

fun parseItems(raw: String): List<MediaItem> {
    val obj = parseObject(raw)
    val arr = obj.optJSONArray("items") ?: JSONArray()
    return buildList {
        for (i in 0 until arr.length()) add(arr.getJSONObject(i).toMediaItem())
    }
}

fun parseFolders(raw: String): List<FolderItem> {
    val obj = parseObject(raw)
    val arr = obj.optJSONArray("folders") ?: JSONArray()
    return buildList {
        for (i in 0 until arr.length()) {
            val f = arr.getJSONObject(i)
            add(
                FolderItem(
                    path = f.optString("path"),
                    name = f.optString("name"),
                    count = f.optInt("count"),
                    coverId = f.optStringOrEmpty("coverId"),
                    coverPath = f.optStringOrEmpty("coverPath"),
                    storiesEnabled = f.optBoolean("storiesEnabled", true),
                ),
            )
        }
    }
}

fun parseStories(raw: String): List<StoryItem> {
    val obj = parseObject(raw)
    val arr = obj.optJSONArray("stories") ?: JSONArray()
    return buildList {
        for (i in 0 until arr.length()) {
            val s = arr.getJSONObject(i)
            val ids = s.optJSONArray("itemIds") ?: JSONArray()
            add(
                StoryItem(
                    id = s.optString("id"),
                    title = s.optString("title"),
                    coverId = s.optString("coverId"),
                    coverPath = s.optString("coverPath"),
                    count = s.optInt("count"),
                    itemIds = buildList { for (j in 0 until ids.length()) add(ids.getString(j)) },
                    musicId = if (s.isNull("musicId")) null else s.optString("musicId"),
                    musicPath = if (s.isNull("musicPath")) null else s.optString("musicPath"),
                    whenText = s.optString("when"),
                    places = s.optJSONArray("places")?.let { list ->
                        List(list.length()) { j -> list.getJSONArray(j).run { getDouble(0) to getDouble(1) } }
                    }.orEmpty(),
                ),
            )
        }
    }
}

fun parsePeople(raw: String): List<PersonItem> {
    val obj = parseObject(raw)
    val arr = obj.optJSONArray("people") ?: JSONArray()
    return buildList {
        for (i in 0 until arr.length()) {
            val p = arr.getJSONObject(i)
            add(
                PersonItem(
                    id = p.optString("id"),
                    name = p.optString("name"),
                    named = p.optBoolean("named"),
                    hidden = p.optBoolean("hidden"),
                    count = p.optInt("count"),
                    coverId = p.optStringOrEmpty("coverId"),
                    coverPath = p.optStringOrEmpty("coverPath"),
                ),
            )
        }
    }
}

/** [page] and [snippet] tell where in the document; [words] which words of the query are inside. */
data class InsideDocument(val words: List<Boolean>, val page: Int, val snippet: String)

fun parseInside(raw: String): Map<String, InsideDocument> {
    val found = parseObject(raw).getJSONArray("found")
    return List(found.length()) { found.getJSONObject(it) }.associate { f ->
        val words = f.getJSONArray("words")
        f.getString("id") to InsideDocument(List(words.length()) { words.getBoolean(it) }, f.getInt("page"), f.getString("snippet"))
    }
}

/** [tracks] are ids; some of them may be missing for now. */
data class Playlist(val id: String, val name: String, val tracks: List<String>)

fun parsePlaylists(raw: String): List<Playlist> {
    val lists = parseObject(raw).getJSONArray("playlists")
    return List(lists.length()) { lists.getJSONObject(it) }.map { p ->
        val tracks = p.getJSONArray("tracks")
        Playlist(p.getString("id"), p.getString("name"), List(tracks.length()) { tracks.getString(it) })
    }.sortedByName { it.name }
}

fun idsJson(ids: Collection<String>): String {
    val arr = JSONArray()
    ids.forEach { arr.put(it) }
    return arr.toString()
}
