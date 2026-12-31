package com.winegrower.rallery.backup

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.provider.DocumentsContract
import com.winegrower.rallery.core.MediaRepository
import com.winegrower.rallery.editor.StickerStore
import com.winegrower.rallery.safe.DamagedException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** What came out of a copy. */
data class Loaded(val made: Long, val found: Int, val lost: Int, val stickers: Int)

/** Saves what the user has put into Rallery to one file, and brings it back. The photos themselves are not in it. */
class Backups(private val context: Context, private val repo: MediaRepository) {
    private val ui = context.getSharedPreferences("ui", Context.MODE_PRIVATE)
    private val places = context.getSharedPreferences("document_places", Context.MODE_PRIVATE)
    private val sound = context.getSharedPreferences("rallery_eq", Context.MODE_PRIVATE)
    private val stickers = StickerStore(context)
    private val folder = File(context.cacheDir, "backup")
    private val received = File(folder, "received")
    private val zip = File(folder, "copy.zip")
    private val library = File(folder, "library.json")
    private val work = File(folder, "work")

    /** When the last copy was saved, or 0. */
    val last: Long get() = ui.getLong(LAST, 0)

    /** Whether to remind of a copy once in a while. */
    var reminds: Boolean
        get() = ui.getBoolean(REMINDS, true)
        set(value) = ui.edit().putBoolean(REMINDS, value).apply()

    fun snooze() = ui.edit().putLong(SNOOZED, System.currentTimeMillis() + SNOOZE).apply()

    suspend fun isDue(): Boolean = withContext(Dispatchers.IO) {
        val worth = worth()
        val now = System.currentTimeMillis()
        if (worth.count > 0 && last == 0L && ui.getLong(SINCE, 0) == 0L) ui.edit().putLong(SINCE, now).apply()
        CopyHistory(reminds, last, ui.getLong(SINCE, 0), ui.getLong(SNOOZED, 0), ui.getString(MARK, null)).isDue(worth, now)
    }

    private suspend fun worth(): Worth {
        val names = stickers.groups().flatMap { group -> group.stickers.map { "${group.name}/${it.name}" } }.sorted()
        val (count, mark) = repo.backupWorth()
        return Worth(count + names.size, "$mark:${names.hashCode()}")
    }

    /** Nothing unencrypted may stay behind. */
    fun tidy() {
        folder.deleteRecursively()
    }

    private fun begin() {
        tidy()
        check(folder.mkdirs()) { "Нет места для временных файлов" }
    }

    /** Without a [password] the copy is not encrypted. */
    suspend fun save(target: Uri, password: String?) = withContext(Dispatchers.IO) {
        try {
            begin()
            val worth = worth()
            repo.backUp(library)
            ZipOutputStream(zip.outputStream().buffered()).use { out ->
                out.putNextEntry(ZipEntry(LIBRARY))
                library.inputStream().use { it.copyTo(out) }
                out.closeEntry()
                out.putNextEntry(ZipEntry(SETTINGS))
                out.write(settings().toString().toByteArray())
                out.closeEntry()
                stickers.pack(out, STICKERS)
            }
            val ready = if (password == null) zip else File(folder, "locked").also { lockCopy(zip, password, it, work) }
            val output = checkNotNull(context.contentResolver.openOutputStream(target, "wt")) { "Не удалось записать файл" }
            val sum = output.use { out -> ready.inputStream().use { it.copyWithSum(out) } }
            val written = context.contentResolver.openInputStream(target)?.use { it.copyWithSum(null) }
            check(written.contentEquals(sum)) { "Копия записалась с ошибкой, попробуйте ещё раз" }
            ui.edit().putLong(LAST, System.currentTimeMillis()).putString(MARK, worth.mark).remove(SNOOZED).apply()
        } catch (e: Throwable) {
            // Half a copy is worse than none.
            withContext(NonCancellable) { discard(target) }
            throw e
        } finally {
            tidy()
        }
    }

    fun discard(target: Uri) {
        runCatching { DocumentsContract.deleteDocument(context.contentResolver, target) }
    }

    /** Fetches a copy; returns whether it needs a password for [unlock]. */
    suspend fun fetch(source: Uri): Boolean = withContext(Dispatchers.IO) {
        begin()
        val input = checkNotNull(context.contentResolver.openInputStream(source)) { "Не удалось открыть файл" }
        input.use { from -> received.outputStream().use { from.copyTo(it) } }
        when (copyKind(received)) {
            CopyKind.Other -> error("Это не копия Rallery")
            CopyKind.Locked -> true
            CopyKind.Open -> {
                check(received.renameTo(zip)) { "Не удалось открыть файл" }
                false
            }
        }
    }

    suspend fun unlock(password: String): Boolean = withContext(Dispatchers.IO) {
        try {
            unlockCopy(received, password, zip, work)
        } catch (e: DamagedException) {
            throw IllegalStateException("Файл копии повреждён", e)
        }
    }

    /** Adds what is in the fetched copy to what is here. */
    suspend fun load(): Loaded = withContext(Dispatchers.IO) {
        try {
            val settings = ZipFile(zip).use { file ->
                val entry = checkNotNull(file.getEntry(LIBRARY)) { "Это не копия Rallery" }
                file.getInputStream(entry).use { from -> library.outputStream().use { from.copyTo(it) } }
                file.getEntry(SETTINGS)?.let { file.getInputStream(it).use { from -> JSONObject(from.readBytes().decodeToString()) } }
            }
            val before = worth().count
            val result = repo.loadBackup(library)
            if (settings != null) use(settings)
            val (added, _) = ZipInputStream(zip.inputStream().buffered()).use { stickers.unpack(it, STICKERS) }
            ui.edit().apply {
                putLong(SINCE, System.currentTimeMillis())
                // All there is now came from that copy.
                if (before == 0) putString(MARK, worth().mark)
            }.apply()
            Loaded(result.optLong("made"), result.optInt("found"), result.optInt("lost"), added)
        } catch (e: ZipException) {
            throw IllegalStateException("Файл копии повреждён", e)
        } finally {
            tidy()
        }
    }

    private fun settings() = JSONObject()
        .put("ui", JSONObject(ui.all.filterKeys { it in KEPT }))
        .put("sound", JSONObject(sound.all))
        .put("places", JSONObject(places.all))

    private suspend fun use(settings: JSONObject) {
        settings.optJSONObject("ui")?.let { saved -> put(ui, saved) { it in KEPT } }
        settings.optJSONObject("sound")?.let { saved -> put(sound, saved) { it == "enabled" || it == "bands" } }
        val saved = settings.optJSONObject("places") ?: return
        val here = placesHere(saved.keys().asSequence().associateWith(saved::optString), repo.list("document", hidden = true).items)
        places.edit().apply { here.forEach { (key, place) -> if (!places.contains(key)) putString(key, place) } }.apply()
    }

    private fun put(prefs: SharedPreferences, saved: JSONObject, wanted: (String) -> Boolean) = prefs.edit().apply {
        for (key in saved.keys().asSequence().filter(wanted)) {
            when (val value = saved.get(key)) {
                is Boolean -> if (key in FLAGS) putBoolean(key, value)
                is Int -> if (key in NUMBERS) putInt(key, value)
                is String -> if (key !in FLAGS && key !in NUMBERS) putString(key, value)
            }
        }
    }.apply()

    private companion object {
        const val LIBRARY = "library.json"
        const val SETTINGS = "settings.json"
        const val STICKERS = "stickers/"
        const val LAST = "last_backup"
        const val SINCE = "backup_since"
        const val SNOOZED = "backup_snoozed"
        const val MARK = "backup_mark"
        const val REMINDS = "backup_reminds"
        // A wrong type would make every later reading of it fail.
        val FLAGS = setOf("reading_serif", "enabled")
        val NUMBERS = setOf("reading_size")
        // The lock on hidden files is not among them: a file must not be able to open it.
        val KEPT = setOf("reading_size", "reading_paper", "reading_serif", "music_order", "documents_order")
    }
}
