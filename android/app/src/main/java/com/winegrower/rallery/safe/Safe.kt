package com.winegrower.rallery.safe

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import com.winegrower.rallery.core.MediaItem
import com.winegrower.rallery.core.toMediaItem
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private const val ENDING = ".safe"
const val SAFE_ID = "safe:"
/** Leaves the phone some room to breathe. */
private const val SPARE_BYTES = 50L * 1024 * 1024

/**
 * Photos and videos encrypted in a folder of the shared storage, where they outlive the app.
 *
 * The key of the safe is random. It is kept twice: locked with a password next to the files, and locked by the
 * phone itself inside the app, so that the password is needed only on a new phone or after a new installation.
 */
class Safe(context: Context) {
    val folder = File(Environment.getExternalStorageDirectory(), ".RallerySafe")
    private val lockedFile = File(folder, "key.txt")
    // Not for backups: the key of this phone is of no use on another one.
    private val ownKey = File(context.noBackupFilesDir, "safe_key")
    private val ownCopy = File(context.noBackupFilesDir, "safe_locked")

    private fun locked(): LockedKey? {
        LockedKey.parse(read(lockedFile))?.let { return it }
        // Someone cleaned up or damaged the key: put it back, or the files are lost with this phone.
        val copy = LockedKey.parse(read(ownCopy)) ?: return null
        runCatching { store(lockedFile, copy.toString()) }.onFailure { Log.w("Safe", "The key could not be put back", it) }
        return copy
    }

    private fun read(file: File) = runCatching { file.readText() }.getOrDefault("")

    /** Never leaves half a file, not even if the phone switches off. */
    private fun store(file: File, text: String) {
        file.parentFile?.mkdirs()
        val draft = File(file.path + ".tmp")
        FileOutputStream(draft).use { it.write(text.toByteArray()); it.fd.sync() }
        check(draft.renameTo(file)) { "Не удалось сохранить ключ сейфа" }
    }

    fun exists() = locked() != null

    fun create(password: String): ByteArray {
        check(!exists()) { "Сейф уже есть" }
        // Files without a key may still be of use to someone who finds the key: they stay as they are.
        check(folder.isDirectory || folder.mkdirs()) { "Не удалось создать папку сейфа" }
        runCatching {
            File(folder, ".nomedia").createNewFile()
            File(folder, "НЕ УДАЛЯТЬ.txt").writeText("Здесь зашифрованные фото и видео из сейфа Rallery. Если удалить эту папку или файл key.txt, вернуть их будет нельзя.\n")
        }
        val master = randomBytes(KEY_SIZE)
        lock(master, password)
        return master
    }

    /** Locks the same key with another password. */
    fun lock(master: ByteArray, password: String) {
        val locked = LockedKey.lock(master, password)
        // Better to notice now than when the phone is gone.
        check(locked.open(password)?.contentEquals(master) == true) { "Не удалось проверить пароль" }
        store(lockedFile, locked.toString())
        store(ownCopy, locked.toString())
        remember(master)
    }

    /** Null if the password is wrong. */
    fun open(password: String): ByteArray? {
        val locked = locked() ?: return null
        val master = locked.open(password) ?: return null
        store(ownCopy, locked.toString())
        remember(master)
        return master
    }

    private fun remember(master: ByteArray) {
        // Without it the password is asked for every time, which is no reason to fail.
        runCatching {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, phoneKey()) }
            val box = cipher.doFinal(master)
            with(Base64.getEncoder()) { store(ownKey, encodeToString(cipher.iv) + "\n" + encodeToString(box)) }
        }.onFailure { Log.w("Safe", "The phone could not keep the key", it) }
    }

    /** The key as this phone remembers it, or null if the password is needed. */
    fun openHere(): ByteArray? {
        val locked = locked() ?: return null
        return runCatching {
            val (iv, box) = ownKey.readText().lines().map(Base64.getDecoder()::decode)
            Cipher.getInstance("AES/GCM/NoPadding").run { init(Cipher.DECRYPT_MODE, phoneKey(), GCMParameterSpec(128, iv)); doFinal(box) }
        }.getOrNull()?.takeIf(locked::fits)
    }

    private fun phoneKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey("rallery_safe", null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder("rallery_safe", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
            generateKey()
        }
    }

    private fun files() = folder.listFiles { file -> file.name.endsWith(ENDING) }.orEmpty()

    /** What is inside, the latest first, and how many files could not be read. */
    fun list(master: ByteArray): Pair<List<MediaItem>, Int> {
        val files = files()
        val items = files.mapNotNull { file ->
            runCatching {
                SafeReader(file, master).use { reader ->
                    val facts = JSONObject(reader.facts().decodeToString())
                    facts.toMediaItem().copy(id = SAFE_ID + file.name, path = file.path, size = reader.size, originalPath = facts.getString("path"))
                }
            }.onFailure { Log.w("Safe", "A file could not be read", it) }.getOrNull()
        }
        return items.sortedWith(compareByDescending<MediaItem> { it.taken }.thenBy { it.name }) to files.size - items.size
    }

    /** Drafts of a move that was cut short; the originals are still in their places. */
    fun tidy() {
        folder.listFiles { file -> file.name.endsWith("$ENDING.tmp") }?.forEach { it.delete() }
    }

    /**
     * Moves a file into the safe. The original goes only after its encrypted copy has been read back and compared.
     * [onPart] tells how much is done, from 0 to 1, and may throw to stop.
     */
    fun put(master: ByteArray, item: MediaItem, preview: ByteArray, onPart: (Float) -> Unit) {
        val source = File(item.path)
        val (size, changed) = source.length() to source.lastModified()
        check(source.isFile) { "Файла уже нет: ${item.name}" }
        check(folder.usableSpace > size + SPARE_BYTES) { "Не хватает места: файл сначала копируется в сейф" }
        val name = randomBytes(16).joinToString("") { "%02x".format(it) } + ENDING
        val (draft, target) = File(folder, "$name.tmp") to File(folder, name)
        var done = 0L
        val count = { bytes: Int -> done += bytes; onPart(if (size == 0L) 1f else done / (2f * size)) }
        try {
            val sum = FileInputStream(source).use { writeSafeFile(draft, master, factsOf(item), preview, it, count) }
            SafeReader(draft, master).use { reader ->
                reader.facts()
                reader.preview()
                check(reader.size == size && reader.copyTo(null, count).contentEquals(sum)) { "Копия в сейфе не совпала: ${item.name}" }
            }
            check(source.length() == size && source.lastModified() == changed) { "Файл изменился: ${item.name}" }
            check(draft.renameTo(target)) { "Не удалось сохранить в сейф: ${item.name}" }
        } catch (e: Throwable) {
            draft.delete()
            throw e
        }
        if (!source.delete()) {
            target.delete()
            error("Не удалось убрать оригинал: ${item.name}")
        }
    }

    /** Puts a file back where it was, or next to it if the name is taken, and returns it. */
    fun take(master: ByteArray, item: MediaItem, onPart: (Float) -> Unit): File {
        val sealed = File(item.path)
        val home = File(item.originalPath).parentFile?.takeIf { it.isDirectory || it.mkdirs() }
            ?: File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "Rallery").apply { mkdirs() }
        check(home.usableSpace > item.size + SPARE_BYTES) { "Не хватает места: файл сначала копируется из сейфа" }
        // Next to the safe, where a draft of a move that was cut short is found again. A memory card needs it on its own side.
        val inside = home.path.startsWith(Environment.getExternalStorageDirectory().path + "/")
        val draft = if (inside) File(folder, "${sealed.name}.tmp") else File(home, ".${sealed.name}.tmp")
        var done = 0L
        try {
            SafeReader(sealed, master).use { reader ->
                FileOutputStream(draft).use { out ->
                    // Every piece is checked while it is decrypted.
                    reader.copyTo(out) { bytes -> done += bytes; onPart(if (reader.size == 0L) 1f else done / reader.size.toFloat()) }
                    out.fd.sync()
                }
                check(draft.length() == reader.size) { "Не удалось записать файл: ${item.name}" }
            }
            draft.setLastModified(item.mtime)
            val target = free(File(home, item.name))
            check(draft.renameTo(target)) { "Не удалось вернуть файл: ${item.name}" }
            sealed.delete()
            return target
        } catch (e: Throwable) {
            draft.delete()
            throw e
        }
    }

    fun delete(item: MediaItem) = check(File(item.path).delete()) { "Не удалось удалить: ${item.name}" }

    private fun free(file: File): File = generateSequence(1) { it + 1 }
        .map { File(file.parentFile, "${file.nameWithoutExtension} ($it)" + if (file.extension.isEmpty()) "" else ".${file.extension}") }
        .let { others -> if (file.exists()) others.first { !it.exists() } else file }

    private fun factsOf(item: MediaItem) = JSONObject()
        .put("path", item.path)
        .put("name", item.name)
        .put("mime", item.mime)
        .put("kind", item.kind)
        .put("mtime", item.mtime)
        .put("taken", item.taken)
        .put("width", item.width)
        .put("height", item.height)
        .put("durationMs", item.durationMs)
        .put("lat", item.lat ?: JSONObject.NULL)
        .put("lon", item.lon ?: JSONObject.NULL)
        .put("bucket", item.bucket)
        .put("bucketPath", item.bucketPath)
        .put("favorite", item.favorite)
        .put("caption", item.caption)
        .put("chosen", item.chosen)
        .toString()
        .toByteArray()

    companion object {
        /** The key while the safe stands open, for those who load pictures. */
        @Volatile var openKey: ByteArray? = null
    }
}

/** Plays a video right from the safe; nothing decrypted is ever written. */
@androidx.annotation.OptIn(UnstableApi::class)
class SafeSource(private val master: ByteArray) : BaseDataSource(false) {
    private var reader: SafeReader? = null
    private var uri: Uri? = null
    private var position = 0L
    private var left = 0L

    override fun open(spec: DataSpec): Long {
        transferInitializing(spec)
        uri = spec.uri
        val opened = SafeReader(File(requireNotNull(spec.uri.path)), master).also { reader = it }
        position = spec.position
        val rest = (opened.size - position).coerceAtLeast(0)
        left = if (spec.length == C.LENGTH_UNSET.toLong()) rest else minOf(spec.length, rest)
        transferStarted(spec)
        return left
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (left == 0L) return C.RESULT_END_OF_INPUT
        val n = checkNotNull(reader).read(position, buffer, offset, minOf(length.toLong(), left).toInt())
        if (n < 0) return C.RESULT_END_OF_INPUT
        position += n
        left -= n
        bytesTransferred(n)
        return n
    }

    override fun getUri() = uri

    override fun close() {
        val opened = reader ?: return
        reader = null
        opened.close()
        transferEnded()
    }

    class Factory(private val master: ByteArray) : DataSource.Factory {
        override fun createDataSource(): DataSource = SafeSource(master)
    }
}
