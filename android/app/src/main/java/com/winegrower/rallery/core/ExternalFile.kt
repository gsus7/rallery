package com.winegrower.rallery.core

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import org.json.JSONObject
import java.io.File
import java.io.InputStream

private const val CACHE_AGE_MS = 24 * 3600_000L

/** Describes a file received from another app. Blocking; throws when the file cannot be read. */
fun resolveExternal(context: Context, uri: Uri, type: String?): MediaItem {
    val file = if (uri.scheme == "file") File(requireNotNull(uri.path)).canonicalFile else null
    // Another app must not be able to point us at our own private files.
    require(file == null || !file.startsWith(context.dataDir.canonicalFile)) { "Файл недоступен" }
    require(uri.authority != "${context.packageName}.files") { "Файл недоступен" }

    fun open(): InputStream = file?.inputStream()
        ?: context.contentResolver.openInputStream(uri)
        ?: error("Файл недоступен")

    var name = file?.name ?: uri.lastPathSegment.orEmpty()
    var size = file?.length() ?: 0L
    if (file == null) {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                c.getString(0)?.let { name = it }
                size = c.getLong(1)
            }
        }
    }
    // The name comes from the other app and is used as a file name below.
    name = name.substringAfterLast('/').trim().ifEmpty { "Файл" }.let { if (it == "." || it == "..") "Файл" else it }

    val mime = type?.takeUnless { it.endsWith("/*") }
        ?: context.contentResolver.getType(uri)
        ?: type.orEmpty()
    val kind = when (mime.substringBefore('/')) {
        "image" -> "image"
        "video" -> "video"
        "audio" -> "audio"
        else -> MediaScanner.kindOf(name) ?: "document"
    }
    val item = JSONObject()
        .put("id", "external:$uri")
        .put("path", file?.path.orEmpty())
        .put("uri", uri.toString())
        .put("mime", mime)
        .put("kind", kind)
        .put("size", size)
    when (kind) {
        "image" -> {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            open().use { BitmapFactory.decodeStream(it, null, bounds) }
            item.put("width", bounds.outWidth.coerceAtLeast(0)).put("height", bounds.outHeight.coerceAtLeast(0))
        }
        "document" -> {
            if (mime == "application/pdf" && !name.endsWith(".pdf", true)) name += ".pdf"
            if (file == null) {
                // Document readers need a real file.
                val copy = open().use { copyToCache(context, name, it) }
                item.put("path", copy.path).put("uri", "")
            }
        }
        else -> open().close()
    }
    return item.put("name", name).toMediaItem()
}

private fun copyToCache(context: Context, name: String, input: InputStream): File {
    val root = File(context.cacheDir, "external")
    root.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > CACHE_AGE_MS }?.forEach { it.deleteRecursively() }
    val dir = File(root, System.nanoTime().toString()).apply { mkdirs() }
    return File(dir, name).also { target -> target.outputStream().use { input.copyTo(it) } }
}
