package com.winegrower.rallery.backup

import com.winegrower.rallery.core.MediaItem
import com.winegrower.rallery.safe.DamagedException
import com.winegrower.rallery.safe.KEY_SIZE
import com.winegrower.rallery.safe.LockedKey
import com.winegrower.rallery.safe.SafeReader
import com.winegrower.rallery.safe.randomBytes
import com.winegrower.rallery.safe.writeSafeFile
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.io.OutputStream

/*
 * A copy is a ZIP file: library.json from the core, settings.json, and stickers/<group>/<name>.png.
 * With a password it is instead "RALLERYB", the length of the locked key (4), the locked key as text,
 * and the ZIP encrypted like a file in the safe.
 */
private val LOCKED = "RALLERYB".toByteArray()
private val ZIP = byteArrayOf('P'.code.toByte(), 'K'.code.toByte())
private const val MAX_KEY = 4096

enum class CopyKind { Open, Locked, Other }

fun copyKind(file: File): CopyKind {
    val start = file.inputStream().use { input -> ByteArray(LOCKED.size).also { runCatching { DataInputStream(input).readFully(it) } } }
    return when {
        start.contentEquals(LOCKED) -> CopyKind.Locked
        start.copyOf(ZIP.size).contentEquals(ZIP) -> CopyKind.Open
        else -> CopyKind.Other
    }
}

/** Encrypts [zip] with [password] into [target]. */
fun lockCopy(zip: File, password: String, target: File, work: File, locking: (ByteArray, String) -> LockedKey = { key, word -> LockedKey.lock(key, word) }) {
    val key = randomBytes(KEY_SIZE)
    val locked = locking(key, password).toString().toByteArray()
    try {
        zip.inputStream().use { writeSafeFile(work, key, ByteArray(0), ByteArray(0), it) }
        DataOutputStream(target.outputStream().buffered()).use { out ->
            out.write(LOCKED)
            out.writeInt(locked.size)
            out.write(locked)
            work.inputStream().use { it.copyTo(out) }
        }
    } finally {
        work.delete()
    }
}

/** Decrypts [copy] into [zip]; returns false if the password is wrong. */
fun unlockCopy(copy: File, password: String, zip: File, work: File): Boolean {
    try {
        DataInputStream(copy.inputStream().buffered()).use { input ->
            val key = try {
                input.readFully(ByteArray(LOCKED.size))
                val size = input.readInt()
                if (size !in 1..MAX_KEY) throw DamagedException()
                LockedKey.parse(ByteArray(size).also(input::readFully).decodeToString()) ?: throw DamagedException()
            } catch (e: EOFException) {
                throw DamagedException(e)
            }
            val master = key.open(password) ?: return false
            work.outputStream().use { input.copyTo(it) }
            zip.outputStream().use { out -> SafeReader(work, master).use { it.copyTo(out) } }
        }
        return true
    } finally {
        work.delete()
    }
}

/** Copies all of it and tells what went by. */
fun InputStream.copyWithSum(out: OutputStream?): ByteArray {
    val digest = java.security.MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(64 * 1024)
    while (true) {
        val count = read(buffer)
        if (count < 0) return digest.digest()
        digest.update(buffer, 0, count)
        out?.write(buffer, 0, count)
    }
}

/** Places in documents, by "path:size", for the [documents] that are here; some may lie in another folder than before. */
fun placesHere(places: Map<String, String>, documents: List<MediaItem>): Map<String, String> {
    val byKey = documents.associateBy { "${it.path}:${it.size}" }
    val byName = documents.groupBy { "${it.name}:${it.size}" }
    return buildMap {
        for ((key, place) in places) {
            val item = byKey[key] ?: byName[key.substringAfterLast('/')]?.firstOrNull() ?: continue
            putIfAbsent("${item.path}:${item.size}", place)
        }
    }
}
