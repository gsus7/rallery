package com.winegrower.rallery.editor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.math.max

data class StickerGroup(val name: String, val stickers: List<File>)

/** The user's stickers: a folder of the app with a folder for every group. The photos they came from are not touched. */
class StickerStore(context: Context) {
    private val resolver = context.contentResolver
    private val root = File(context.filesDir, "stickers")

    suspend fun groups(): List<StickerGroup> = withContext(Dispatchers.IO) {
        root.listFiles { file -> file.isDirectory }.orEmpty().sortedBy { it.name.lowercase() }.map { folder ->
            val stickers = folder.listFiles { file -> file.extension == "png" }.orEmpty()
            StickerGroup(folder.name, stickers.sortedByDescending { it.lastModified() })
        }
    }

    /** Returns the name the group got. */
    suspend fun create(name: String): String = withContext(Dispatchers.IO) {
        val folder = folder(name)
        check(!folder.exists()) { "Такая группа уже есть" }
        check(folder.mkdirs()) { "Не удалось создать группу" }
        folder.name
    }

    suspend fun rename(group: String, name: String): String = withContext(Dispatchers.IO) {
        val folder = folder(name)
        if (folder.name == group) return@withContext group
        check(!folder.exists()) { "Такая группа уже есть" }
        check(File(root, group).renameTo(folder)) { "Не удалось переименовать группу" }
        folder.name
    }

    suspend fun deleteGroup(group: String) = withContext(Dispatchers.IO) {
        check(folder(group).deleteRecursively()) { "Не удалось удалить группу" }
    }

    /** Copies images into the group; returns how many of them could not be read. */
    suspend fun add(group: String, images: List<Uri>): Int = withContext(Dispatchers.IO) {
        val folder = folder(group).apply { mkdirs() }
        images.count { uri -> runCatching { copy(uri, folder) }.isFailure }
    }

    suspend fun delete(stickers: Collection<File>) = withContext(Dispatchers.IO) {
        check(stickers.count { !it.delete() && it.exists() } == 0) { "Не удалось удалить часть стикеров" }
    }

    suspend fun move(stickers: Collection<File>, group: String) = withContext(Dispatchers.IO) {
        val folder = folder(group).apply { mkdirs() }
        check(stickers.count { !it.renameTo(File(folder, it.name)) } == 0) { "Не удалось перенести часть стикеров" }
    }

    private fun copy(uri: Uri, folder: File) {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it, null, options) }
        check(options.outWidth > 0) { "Not an image" }
        var sample = 1
        while (max(options.outWidth, options.outHeight) / sample > MAX_PX) sample *= 2
        val bitmap = resolver.openInputStream(uri)!!.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        }!!
        try {
            write(folder, UUID.randomUUID().toString()) { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally {
            bitmap.recycle()
        }
    }

    /** The sticker is shown in the list only when it is complete. */
    private fun write(folder: File, name: String, fill: (OutputStream) -> Unit) {
        val draft = File(folder, "$name.tmp")
        try {
            draft.outputStream().use(fill)
            check(draft.renameTo(File(folder, "$name.png"))) { "Не удалось сохранить стикер" }
        } finally {
            draft.delete()
        }
    }

    suspend fun save(group: String, sticker: Bitmap) = withContext(Dispatchers.IO) {
        val folder = folder(group).apply { mkdirs() }
        write(folder, UUID.randomUUID().toString()) { check(sticker.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }

    /** Writes all groups into one ZIP file; returns the number of stickers. */
    suspend fun backUp(file: Uri): Int = withContext(Dispatchers.IO) {
        val output = checkNotNull(resolver.openOutputStream(file, "wt")) { "Не удалось записать файл" }
        ZipOutputStream(output.buffered()).use { pack(it) }
    }

    /** Writes all groups into [zip], every name starting with [prefix]; returns the number of stickers. */
    suspend fun pack(zip: ZipOutputStream, prefix: String = ""): Int = withContext(Dispatchers.IO) {
        val groups = groups()
        // The pictures are compressed already.
        zip.setLevel(Deflater.NO_COMPRESSION)
        for (group in groups) {
            // An entry of its own keeps a group that is still empty.
            zip.putNextEntry(ZipEntry("$prefix${group.name}/"))
            zip.closeEntry()
            for (sticker in group.stickers) {
                zip.putNextEntry(ZipEntry("$prefix${group.name}/${sticker.name}"))
                sticker.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
        groups.sumOf { it.stickers.size }
    }

    /** Adds the stickers from such a file to the present ones; returns how many of them are new. */
    suspend fun restore(file: Uri): Int = withContext(Dispatchers.IO) {
        val input = checkNotNull(resolver.openInputStream(file)) { "Не удалось открыть файл" }
        val (added, seen) = ZipInputStream(input.buffered()).use { unpack(it) }
        check(seen > 0) { "В этом файле нет стикеров" }
        added
    }

    /** Takes in what [pack] has written; returns how many stickers are new and how many entries there were. */
    suspend fun unpack(zip: ZipInputStream, prefix: String = ""): Pair<Int, Int> = withContext(Dispatchers.IO) {
        val known = groups().flatMap { it.stickers }.map { it.name }.toMutableSet()
        var (added, seen) = 0 to 0
        while (true) {
            val entry = zip.nextEntry ?: break
            if (!entry.name.startsWith(prefix)) continue
            val (group, name) = stickerEntry(entry.name.removePrefix(prefix)) ?: continue
            seen++
            val folder = folder(group).apply { mkdirs() }
            if (name == null) continue
            val image = zip.readUpTo(MAX_FILE) ?: continue
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(image, 0, image.size, options)
            if (options.outWidth !in 1..MAX_SIDE || options.outHeight !in 1..MAX_SIDE) continue
            // The same sticker gets the same name, so loading a copy twice does not double anything.
            val id = runCatching { UUID.fromString(name) }.getOrElse { UUID.nameUUIDFromBytes(image) }
            if (!known.add("$id.png")) continue
            write(folder, id.toString()) { it.write(image) }
            added++
        }
        added to seen
    }

    private fun folder(name: String) = File(root, groupFolder(name))

    private companion object {
        const val MAX_PX = 1536
        const val MAX_SIDE = 8192
        const val MAX_FILE = 30 shl 20
    }
}

/** The group and the name, without its ending, of an entry in a copy; no name for a group itself, null for anything else. */
fun stickerEntry(path: String): Pair<String, String?>? {
    val parts = path.split('/')
    if (parts.size != 2) return null
    val group = runCatching { groupFolder(parts[0]) }.getOrNull() ?: return null
    if (parts[1].isEmpty()) return group to null
    if (!parts[1].endsWith(".png", ignoreCase = true) || parts[1].startsWith(".")) return null
    return group to parts[1].dropLast(4)
}

/** The rest of the entry, or null if it is longer than [limit]. */
private fun InputStream.readUpTo(limit: Int): ByteArray? {
    val result = ByteArrayOutputStream()
    val buffer = ByteArray(64 * 1024)
    while (true) {
        val count = read(buffer)
        if (count < 0) return result.toByteArray()
        if (result.size() + count > limit) return null
        result.write(buffer, 0, count)
    }
}

/** A group name that is safe as the name of a folder. */
fun groupFolder(name: String): String {
    val safe = name.map { if (it == '/' || it == '\\' || it.isISOControl()) ' ' else it }.joinToString("").trim().trimStart('.').trim().take(40).trim()
    require(safe.isNotEmpty()) { "Введите название группы" }
    return safe
}
