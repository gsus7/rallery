package com.winegrower.rallery.core

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class MediaScanner(private val context: Context) {
    private val dates = NameDates()

    fun scan(): String {
        val items = JSONArray()
        val seen = HashSet<String>()
        queryImages(items, seen)
        queryVideos(items, seen)
        queryAudio(items, seen)
        queryDocuments(items, seen)
        walkExtras(items, seen)
        return JSONObject().put("items", items).toString()
    }

    /** Before Android 10 the system passed off the file's change time as the capture time. */
    private fun knownDate(taken: Long, mtime: Long): Long =
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q && taken / 1000 == mtime / 1000) 0 else taken

    private fun queryImages(out: JSONArray, seen: MutableSet<String>) {
        val uri = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val proj = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DATA,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.MIME_TYPE,
            MediaStore.Images.Media.SIZE,
            MediaStore.Images.Media.DATE_MODIFIED,
            MediaStore.Images.Media.DATE_TAKEN,
            MediaStore.Images.Media.WIDTH,
            MediaStore.Images.Media.HEIGHT,
            MediaStore.Images.Media.BUCKET_DISPLAY_NAME,
            MediaStore.Images.Media.BUCKET_ID,
            MediaStore.Images.Media.LATITUDE,
            MediaStore.Images.Media.LONGITUDE,
        )
        context.contentResolver.query(uri, proj, null, null, null)?.use { c ->
            val idI = c.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
            while (c.moveToNext()) {
                val id = c.getLong(idI)
                val path = c.str(MediaStore.Images.Media.DATA) ?: continue
                if (!seen.add(path)) continue
                val name = c.str(MediaStore.Images.Media.DISPLAY_NAME) ?: File(path).name
                val mtime = c.lng(MediaStore.Images.Media.DATE_MODIFIED) * 1000
                val taken = knownDate(c.lng(MediaStore.Images.Media.DATE_TAKEN), mtime)
                val named = dates.of(path, name, mtime)
                out.put(
                    item(
                        id = "image:$id",
                        mediaId = id,
                        path = path,
                        uri = ContentUris.withAppendedId(uri, id).toString(),
                        name = name,
                        mime = c.str(MediaStore.Images.Media.MIME_TYPE) ?: "image/*",
                        kind = "image",
                        size = c.lng(MediaStore.Images.Media.SIZE),
                        mtime = mtime,
                        // A date inside the file, read later, wins over the name; the last resort is mtime.
                        taken = if (taken > 0) taken else named ?: 0,
                        dated = taken > 0,
                        named = named,
                        width = c.int(MediaStore.Images.Media.WIDTH),
                        height = c.int(MediaStore.Images.Media.HEIGHT),
                        duration = 0,
                        lat = c.dblOrNull(MediaStore.Images.Media.LATITUDE),
                        lon = c.dblOrNull(MediaStore.Images.Media.LONGITUDE),
                        bucket = c.str(MediaStore.Images.Media.BUCKET_DISPLAY_NAME).orEmpty(),
                        bucketPath = File(path).parent.orEmpty(),
                    ),
                )
            }
        }
    }

    private fun queryVideos(out: JSONArray, seen: MutableSet<String>) {
        val uri = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        val proj = arrayOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.DATA,
            MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.MIME_TYPE,
            MediaStore.Video.Media.SIZE,
            MediaStore.Video.Media.DATE_MODIFIED,
            MediaStore.Video.Media.DATE_TAKEN,
            MediaStore.Video.Media.WIDTH,
            MediaStore.Video.Media.HEIGHT,
            MediaStore.Video.Media.DURATION,
            MediaStore.Video.Media.BUCKET_DISPLAY_NAME,
            MediaStore.Video.Media.LATITUDE,
            MediaStore.Video.Media.LONGITUDE,
        )
        context.contentResolver.query(uri, proj, null, null, null)?.use { c ->
            val idI = c.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
            while (c.moveToNext()) {
                val id = c.getLong(idI)
                val path = c.str(MediaStore.Video.Media.DATA) ?: continue
                if (!seen.add(path)) continue
                val name = c.str(MediaStore.Video.Media.DISPLAY_NAME) ?: File(path).name
                val mtime = c.lng(MediaStore.Video.Media.DATE_MODIFIED) * 1000
                val taken = knownDate(c.lng(MediaStore.Video.Media.DATE_TAKEN), mtime)
                val named = dates.of(path, name, mtime)
                out.put(
                    item(
                        id = "video:$id",
                        mediaId = id,
                        path = path,
                        uri = ContentUris.withAppendedId(uri, id).toString(),
                        name = name,
                        mime = c.str(MediaStore.Video.Media.MIME_TYPE) ?: "video/*",
                        kind = "video",
                        size = c.lng(MediaStore.Video.Media.SIZE),
                        mtime = mtime,
                        // A date inside the file, read later, wins over the name; the last resort is mtime.
                        taken = if (taken > 0) taken else named ?: 0,
                        dated = taken > 0,
                        named = named,
                        width = c.int(MediaStore.Video.Media.WIDTH),
                        height = c.int(MediaStore.Video.Media.HEIGHT),
                        duration = c.lng(MediaStore.Video.Media.DURATION),
                        lat = c.dblOrNull(MediaStore.Video.Media.LATITUDE),
                        lon = c.dblOrNull(MediaStore.Video.Media.LONGITUDE),
                        bucket = c.str(MediaStore.Video.Media.BUCKET_DISPLAY_NAME).orEmpty(),
                        bucketPath = File(path).parent.orEmpty(),
                    ),
                )
            }
        }
    }

    private fun queryAudio(out: JSONArray, seen: MutableSet<String>) {
        val uri = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val proj = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.DATA,
            MediaStore.Audio.Media.DISPLAY_NAME,
            MediaStore.Audio.Media.MIME_TYPE,
            MediaStore.Audio.Media.SIZE,
            MediaStore.Audio.Media.DATE_MODIFIED,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.TRACK,
        )
        context.contentResolver.query(uri, proj, null, null, null)?.use { c ->
            val idI = c.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
            while (c.moveToNext()) {
                val id = c.getLong(idI)
                val path = c.str(MediaStore.Audio.Media.DATA) ?: continue
                if (!seen.add(path)) continue
                val parent = File(path).parentFile
                out.put(
                    item(
                        id = "audio:$id",
                        mediaId = id,
                        path = path,
                        uri = ContentUris.withAppendedId(uri, id).toString(),
                        name = c.str(MediaStore.Audio.Media.TITLE)
                            ?: c.str(MediaStore.Audio.Media.DISPLAY_NAME)
                            ?: File(path).name,
                        mime = c.str(MediaStore.Audio.Media.MIME_TYPE) ?: "audio/*",
                        kind = "audio",
                        size = c.lng(MediaStore.Audio.Media.SIZE),
                        mtime = c.lng(MediaStore.Audio.Media.DATE_MODIFIED) * 1000,
                        taken = c.lng(MediaStore.Audio.Media.DATE_MODIFIED) * 1000,
                        width = 0,
                        height = 0,
                        duration = c.lng(MediaStore.Audio.Media.DURATION),
                        lat = null,
                        lon = null,
                        bucket = parent?.name ?: c.str(MediaStore.Audio.Media.ALBUM).orEmpty(),
                        bucketPath = parent?.absolutePath.orEmpty(),
                    )
                        .put("artist", c.tag(MediaStore.Audio.Media.ARTIST))
                        .put("album", c.tag(MediaStore.Audio.Media.ALBUM))
                        .put("track", c.lng(MediaStore.Audio.Media.TRACK)),
                )
            }
        }
    }

    /** The system writes "<unknown>" where a file has no tag. */
    private fun android.database.Cursor.tag(col: String): String =
        str(col)?.trim().orEmpty().takeIf { it != MediaStore.UNKNOWN_STRING }.orEmpty()

    private fun queryDocuments(out: JSONArray, seen: MutableSet<String>) {
        val uri = MediaStore.Files.getContentUri("external")
        val proj = arrayOf(
            MediaStore.Files.FileColumns._ID,
            MediaStore.Files.FileColumns.DATA,
            MediaStore.Files.FileColumns.DISPLAY_NAME,
            MediaStore.Files.FileColumns.MIME_TYPE,
            MediaStore.Files.FileColumns.SIZE,
            MediaStore.Files.FileColumns.DATE_MODIFIED,
        )
        val selection = (
            "${MediaStore.Files.FileColumns.MIME_TYPE} LIKE 'application/%' OR " +
                "${MediaStore.Files.FileColumns.MIME_TYPE} LIKE 'text/%'"
            )
        context.contentResolver.query(uri, proj, selection, null, null)?.use { c ->
            val idI = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns._ID)
            while (c.moveToNext()) {
                val path = c.str(MediaStore.Files.FileColumns.DATA) ?: continue
                if (!isDocument(path)) continue
                if (!seen.add(path)) continue
                val id = c.getLong(idI)
                val parent = File(path).parentFile
                out.put(
                    item(
                        id = "document:$id",
                        mediaId = id,
                        path = path,
                        uri = ContentUris.withAppendedId(uri, id).toString(),
                        name = c.str(MediaStore.Files.FileColumns.DISPLAY_NAME) ?: File(path).name,
                        mime = c.str(MediaStore.Files.FileColumns.MIME_TYPE) ?: "application/octet-stream",
                        kind = "document",
                        size = c.lng(MediaStore.Files.FileColumns.SIZE),
                        mtime = c.lng(MediaStore.Files.FileColumns.DATE_MODIFIED) * 1000,
                        taken = c.lng(MediaStore.Files.FileColumns.DATE_MODIFIED) * 1000,
                        width = 0,
                        height = 0,
                        duration = 0,
                        lat = null,
                        lon = null,
                        bucket = parent?.name.orEmpty(),
                        bucketPath = parent?.absolutePath.orEmpty(),
                    ),
                )
            }
        }
    }

    private fun walkExtras(out: JSONArray, seen: MutableSet<String>) {
        val roots = listOfNotNull(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS),
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC),
            File(Environment.getExternalStorageDirectory(), "Documents"),
            File(Environment.getExternalStorageDirectory(), "Download"),
            File(Environment.getExternalStorageDirectory(), "Music"),
        ).distinctBy { it.absolutePath }
        roots.filter { it.exists() }.forEach { root ->
            root.walkTopDown().maxDepth(6).forEach { file ->
                if (!file.isFile) return@forEach
                val path = file.absolutePath
                if (path.contains("/.RalleryTrash") || path.contains("/.")) return@forEach
                if (!seen.add(path)) return@forEach
                val kind = kindOf(file.name) ?: return@forEach
                if (kind == "image" || kind == "video") return@forEach
                val parent = file.parentFile
                out.put(
                    item(
                        id = "$kind:${path.hashCode()}",
                        mediaId = 0,
                        path = path,
                        uri = Uri.fromFile(file).toString(),
                        name = file.name,
                        mime = mimeOf(file.name),
                        kind = kind,
                        size = file.length(),
                        mtime = file.lastModified(),
                        taken = file.lastModified(),
                        width = 0,
                        height = 0,
                        duration = 0,
                        lat = null,
                        lon = null,
                        bucket = parent?.name.orEmpty(),
                        bucketPath = parent?.absolutePath.orEmpty(),
                    ),
                )
            }
        }
    }

    private fun item(
        id: String,
        mediaId: Long,
        path: String,
        uri: String,
        name: String,
        mime: String,
        kind: String,
        size: Long,
        mtime: Long,
        taken: Long,
        width: Int,
        height: Int,
        duration: Long,
        lat: Double?,
        lon: Double?,
        bucket: String,
        bucketPath: String,
        dated: Boolean = false,
        named: Long? = null,
    ): JSONObject = JSONObject()
        .put("id", id)
        .put("mediaId", mediaId)
        .put("path", path)
        .put("uri", uri)
        .put("name", name)
        .put("mime", mime)
        .put("kind", kind)
        .put("size", size)
        .put("mtime", mtime)
        .put("taken", taken)
        .put("width", width)
        .put("height", height)
        .put("durationMs", duration)
        .put("lat", lat ?: JSONObject.NULL)
        .put("lon", lon ?: JSONObject.NULL)
        .put("bucket", bucket)
        .put("bucketPath", bucketPath)
        .put("favorite", false)
        .put("hidden", false)
        .put("trashed", false)
        .put("dated", dated)
        .put("named", named)

    private fun android.database.Cursor.str(col: String): String? {
        val i = getColumnIndex(col)
        return if (i < 0 || isNull(i)) null else getString(i)
    }

    private fun android.database.Cursor.lng(col: String): Long {
        val i = getColumnIndex(col)
        return if (i < 0 || isNull(i)) 0 else getLong(i)
    }

    private fun android.database.Cursor.int(col: String): Int {
        val i = getColumnIndex(col)
        return if (i < 0 || isNull(i)) 0 else getInt(i)
    }

    private fun android.database.Cursor.dblOrNull(col: String): Double? {
        val i = getColumnIndex(col)
        if (i < 0 || isNull(i)) return null
        val v = getDouble(i)
        return if (v == 0.0) null else v
    }

    companion object {
        fun isDocument(path: String): Boolean = kindOf(File(path).name) == "document"

        fun kindOf(name: String): String? {
            val ext = name.substringAfterLast('.', "").lowercase()
            return when (ext) {
                "jpg", "jpeg", "png", "gif", "webp", "heic", "heif", "bmp", "avif" -> "image"
                "mp4", "mkv", "webm", "avi", "mov", "3gp", "m4v" -> "video"
                "mp3", "m4a", "aac", "flac", "wav", "ogg", "opus", "amr", "wma" -> "audio"
                "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "rtf", "odt",
                "ods", "odp", "epub", "fb2", "csv", "md", "json", "xml", "html", "log",
                -> "document"
                else -> null
            }
        }

        fun mimeOf(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
            "pdf" -> "application/pdf"
            "txt", "log", "md", "csv", "json", "xml" -> "text/plain"
            "html" -> "text/html"
            "doc" -> "application/msword"
            "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
            "xls" -> "application/vnd.ms-excel"
            "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
            "ppt" -> "application/vnd.ms-powerpoint"
            "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
            "epub" -> "application/epub+zip"
            "mp3" -> "audio/mpeg"
            else -> "application/octet-stream"
        }
    }
}

fun hasAllFilesAccess(context: Context): Boolean =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        Environment.isExternalStorageManager()
    } else {
        context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
    }
