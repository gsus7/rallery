package com.winegrower.rallery.safe

import java.io.Closeable
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.Normalizer
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/*
 * A file in the safe:
 *
 *   "RALLERY1"  salt (32)  length of the box with facts (4)  length of the box with the preview (4)
 *   facts, preview, then the contents in pieces of 64 KB
 *
 * Every box is AES-256-GCM, 16 bytes longer than what is inside. The keys come from the key of the safe and
 * the salt by HKDF-SHA256 with the names "facts", "preview" and "contents", so none is ever used twice.
 * The nonce of a piece is 1 for the last one or 0, three zeros and the number of the piece in 8 bytes: pieces
 * cannot change places, and a file that was cut short is noticed.
 */
private val MAGIC = "RALLERY1".toByteArray()
private const val SALT = 32
private const val HEADER = 8 + SALT + 4 + 4
private const val TAG = 16
private const val PIECE = 64 * 1024
private const val MAX_FACTS = 1 shl 20
private const val MAX_PREVIEW = 1 shl 24
const val KEY_SIZE = 32

private val random = SecureRandom()

fun randomBytes(count: Int) = ByteArray(count).also(random::nextBytes)

/** What is in the safe cannot be read: it is damaged, or the key is another one. */
class DamagedException(cause: Throwable? = null) : IOException("Файл в сейфе повреждён", cause)

private fun hmac(key: ByteArray, vararg data: ByteArray): ByteArray =
    Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(key, "HmacSHA256")); data.forEach(::update); doFinal() }

private fun derive(master: ByteArray, salt: ByteArray, name: String): SecretKeySpec =
    SecretKeySpec(hmac(hmac(salt, master), name.toByteArray(), byteArrayOf(1)), "AES")

private fun nonce(number: Long, last: Boolean): GCMParameterSpec =
    GCMParameterSpec(TAG * 8, ByteBuffer.allocate(12).put(if (last) 1 else 0).put(ByteArray(3)).putLong(number).array())

private fun gcm() = Cipher.getInstance("AES/GCM/NoPadding")

/** Fills as much of [into] as there is. */
private fun InputStream.fill(into: ByteArray): Int {
    var at = 0
    while (at < into.size) {
        val n = read(into, at, into.size - at)
        if (n < 0) break
        at += n
    }
    return at
}

/**
 * Encrypts [source] into [target] and returns the SHA-256 of what was read. Everything is on the disk on return.
 * [onBytes] hears about every piece and may throw to stop.
 */
fun writeSafeFile(target: File, master: ByteArray, facts: ByteArray, preview: ByteArray, source: InputStream, onBytes: (Int) -> Unit = {}): ByteArray {
    require(facts.size < MAX_FACTS && preview.size < MAX_PREVIEW)
    val salt = randomBytes(SALT)
    val header = ByteBuffer.allocate(HEADER).put(MAGIC).put(salt).putInt(facts.size + TAG).putInt(preview.size + TAG).array()
    val digest = MessageDigest.getInstance("SHA-256")
    val cipher = gcm()
    FileOutputStream(target).use { out ->
        out.write(header)
        for ((name, plain) in listOf("facts" to facts, "preview" to preview)) {
            cipher.init(Cipher.ENCRYPT_MODE, derive(master, salt, name), nonce(0, true))
            cipher.updateAAD(header)
            out.write(cipher.doFinal(plain))
        }
        val key = derive(master, salt, "contents")
        var piece = ByteArray(PIECE)
        var ahead = ByteArray(PIECE)
        var size = source.fill(piece)
        var number = 0L
        while (true) {
            val more = if (size < PIECE) 0 else source.fill(ahead)
            cipher.init(Cipher.ENCRYPT_MODE, key, nonce(number++, last = more == 0))
            digest.update(piece, 0, size)
            out.write(cipher.doFinal(piece, 0, size))
            onBytes(size)
            if (more == 0) break
            piece = ahead.also { ahead = piece }
            size = more
        }
        out.fd.sync()
    }
    return digest.digest()
}

/** Reads a file of the safe from any place. For one thread. */
class SafeReader(file: File, private val master: ByteArray) : Closeable {
    private val input = RandomAccessFile(file, "r")
    private val header = ByteArray(HEADER)
    private val salt: ByteArray
    private val factsSize: Int
    private val previewSize: Int
    private val start: Long
    private val pieces: Long
    /** Size of the contents. */
    val size: Long
    private val cipher = gcm()
    private val key: SecretKeySpec
    private val sealed = ByteArray(PIECE + TAG)
    private val piece = ByteArray(PIECE)
    private var current = -1L
    private var currentSize = 0

    init {
        try {
            input.readFully(header)
            val fields = ByteBuffer.wrap(header)
            if (!ByteArray(MAGIC.size).also(fields::get).contentEquals(MAGIC)) throw DamagedException()
            salt = ByteArray(SALT).also(fields::get)
            factsSize = fields.getInt()
            previewSize = fields.getInt()
            if (factsSize !in TAG..MAX_FACTS + TAG || previewSize !in TAG..MAX_PREVIEW + TAG) throw DamagedException()
            start = HEADER.toLong() + factsSize + previewSize
            val rest = input.length() - start
            pieces = (rest + PIECE + TAG - 1) / (PIECE + TAG)
            size = rest - pieces * TAG
            if (rest < TAG || size < 0) throw DamagedException()
            key = derive(master, salt, "contents")
        } catch (e: EOFException) {
            input.close()
            throw DamagedException(e)
        } catch (e: IOException) {
            input.close()
            throw e
        }
    }

    fun facts(): ByteArray = box("facts", HEADER.toLong(), factsSize)

    fun preview(): ByteArray = box("preview", HEADER.toLong() + factsSize, previewSize)

    private fun box(name: String, at: Long, length: Int): ByteArray = checked {
        val bytes = ByteArray(length)
        input.seek(at)
        input.readFully(bytes)
        cipher.init(Cipher.DECRYPT_MODE, derive(master, salt, name), nonce(0, true))
        cipher.updateAAD(header)
        cipher.doFinal(bytes)
    }

    private fun <T> checked(work: () -> T): T = try {
        work()
    } catch (e: GeneralSecurityException) {
        throw DamagedException(e)
    } catch (e: EOFException) {
        throw DamagedException(e)
    }

    private fun load(number: Long) {
        if (number == current) return
        current = -1
        val last = number == pieces - 1
        val length = if (last) (size - number * PIECE).toInt() + TAG else PIECE + TAG
        checked {
            input.seek(start + number * (PIECE + TAG))
            input.readFully(sealed, 0, length)
            cipher.init(Cipher.DECRYPT_MODE, key, nonce(number, last))
            currentSize = cipher.doFinal(sealed, 0, length, piece)
        }
        current = number
    }

    /** Returns how much was read, or -1 at the end. */
    fun read(position: Long, into: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (position >= size) return -1
        load(position / PIECE)
        val from = (position % PIECE).toInt()
        val count = minOf(length, currentSize - from)
        System.arraycopy(piece, from, into, offset, count)
        return count
    }

    /** Decrypts all of it and returns its SHA-256. */
    fun copyTo(out: OutputStream?, onBytes: (Int) -> Unit = {}): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        for (number in 0 until pieces) {
            load(number)
            digest.update(piece, 0, currentSize)
            out?.write(piece, 0, currentSize)
            onBytes(currentSize)
        }
        return digest.digest()
    }

    fun readAll(): ByteArray {
        if (size > Int.MAX_VALUE - 8) throw IOException("Слишком большой файл")
        val all = ByteArray(size.toInt())
        var at = 0
        while (at < all.size) at += read(at.toLong(), all, at, all.size - at)
        return all
    }

    override fun close() = input.close()
}

/** The key of a safe, locked with a password. It lies next to the files, so the password alone opens them on any phone. */
class LockedKey private constructor(private val salt: ByteArray, private val rounds: Int, private val nonce: ByteArray, private val box: ByteArray, val mark: String) {
    /** Null if the password is wrong. This takes a second on purpose. */
    fun open(password: String): ByteArray? = try {
        gcm().run {
            init(Cipher.DECRYPT_MODE, stretch(password, salt, rounds), GCMParameterSpec(TAG * 8, nonce))
            doFinal(box)
        }.takeIf(::fits)
    } catch (e: GeneralSecurityException) {
        null
    }

    /** Whether [master] is the key of this safe and not of another one. */
    fun fits(master: ByteArray) = markOf(master) == mark

    override fun toString(): String = with(Base64.getEncoder()) {
        listOf(TITLE, encodeToString(salt), rounds, encodeToString(nonce), encodeToString(box), mark).joinToString("\n")
    }

    companion object {
        private const val TITLE = "RALLERY-KEY-1"
        private const val ROUNDS = 600_000

        fun lock(master: ByteArray, password: String, rounds: Int = ROUNDS): LockedKey {
            val salt = randomBytes(SALT)
            val nonce = randomBytes(12)
            val box = gcm().run {
                init(Cipher.ENCRYPT_MODE, stretch(password, salt, rounds), GCMParameterSpec(TAG * 8, nonce))
                doFinal(master)
            }
            return LockedKey(salt, rounds, nonce, box, markOf(master))
        }

        fun parse(text: String): LockedKey? = runCatching {
            val lines = text.trim().lines()
            require(lines.size == 6 && lines[0] == TITLE)
            with(Base64.getDecoder()) { LockedKey(decode(lines[1]), lines[2].toInt(), decode(lines[3]), decode(lines[4]), lines[5]) }
        }.getOrNull()

        private fun markOf(master: ByteArray) = Base64.getEncoder().encodeToString(hmac(master, "mark".toByteArray()).copyOf(16))

        private fun stretch(password: String, salt: ByteArray, rounds: Int): SecretKeySpec {
            // The same letter may be typed in two ways: "й" as one sign or as "и" with a mark.
            val spec = PBEKeySpec(Normalizer.normalize(password, Normalizer.Form.NFC).toCharArray(), salt, rounds, KEY_SIZE * 8)
            return SecretKeySpec(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded, "AES")
        }
    }
}
