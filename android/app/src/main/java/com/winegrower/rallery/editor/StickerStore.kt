package com.winegrower.rallery.editor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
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
        // Shown in the list only when it is complete.
        val name = UUID.randomUUID().toString()
        val draft = File(folder, "$name.tmp")
        try {
            draft.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            check(draft.renameTo(File(folder, "$name.png")))
        } finally {
            draft.delete()
            bitmap.recycle()
        }
    }

    private fun folder(name: String) = File(root, groupFolder(name))

    private companion object {
        const val MAX_PX = 1536
    }
}

/** A group name that is safe as the name of a folder. */
fun groupFolder(name: String): String {
    val safe = name.map { if (it == '/' || it == '\\' || it.isISOControl()) ' ' else it }.joinToString("").trim().trimStart('.').trim().take(40).trim()
    require(safe.isNotEmpty()) { "Введите название группы" }
    return safe
}
