package com.winegrower.rallery.safe

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import kotlin.random.Random

class SafeFileTest {
    @get:Rule val folder = TemporaryFolder()
    private val key = randomBytes(KEY_SIZE)

    private fun sealed(plain: ByteArray, name: String = "a"): File = File(folder.root, name).also { file ->
        val sum = writeSafeFile(file, key, "факты".toByteArray(), byteArrayOf(1, 2, 3), plain.inputStream())
        assertArrayEquals(MessageDigest.getInstance("SHA-256").digest(plain), sum)
    }

    private fun opened(file: File, with: ByteArray = key): ByteArray = SafeReader(file, with).use { reader ->
        ByteArrayOutputStream().also { reader.copyTo(it) }.toByteArray()
    }

    @Test
    fun `everything comes back at every size`() {
        for (size in listOf(0, 1, 65_535, 65_536, 65_537, 131_072, 200_001)) {
            val plain = Random(size).nextBytes(size)
            val file = sealed(plain)
            assertArrayEquals(plain, opened(file))
            SafeReader(file, key).use { reader ->
                assertEquals(size.toLong(), reader.size)
                assertArrayEquals(plain, reader.readAll())
                assertEquals("факты", reader.facts().decodeToString())
                assertArrayEquals(byteArrayOf(1, 2, 3), reader.preview())
                assertEquals(-1, reader.read(size.toLong(), ByteArray(4), 0, 4))
            }
        }
    }

    @Test
    fun `any place can be read`() {
        val plain = Random(1).nextBytes(300_000)
        SafeReader(sealed(plain), key).use { reader ->
            val random = Random(2)
            repeat(300) {
                val at = random.nextInt(plain.size)
                val into = ByteArray(5000)
                val n = reader.read(at.toLong(), into, 100, 4000)
                assertTrue(n in 1..4000)
                assertArrayEquals(plain.copyOfRange(at, at + n), into.copyOfRange(100, 100 + n))
            }
        }
    }

    @Test
    fun `changes, cuts and foreign keys are noticed`() {
        val plain = Random(3).nextBytes(200_000)
        val whole = sealed(plain).readBytes()
        val file = File(folder.root, "b")
        fun broken(bytes: ByteArray) {
            file.writeBytes(bytes)
            assertThrows(DamagedException::class.java) { SafeReader(file, key).use { it.facts(); it.preview(); it.copyTo(null) } }
        }
        val start = whole.size - (200_000 + 4 * 16)
        val piece = 65_536 + 16
        for (at in listOf(0, 10, 41, 45, 50, start - 1, start, start + piece + 5, whole.size - 1)) {
            broken(whole.clone().also { it[at] = (it[at].toInt() xor 1).toByte() })
        }
        // Cut in the middle, exactly between two pieces, and down to nothing.
        for (size in listOf(whole.size - 1, start + piece, start + 3 * piece, start, 20, 0)) broken(whole.copyOf(size))
        // Two pieces that changed places.
        broken(whole.clone().also {
            whole.copyInto(it, start, start + piece, start + 2 * piece)
            whole.copyInto(it, start + piece, start, start + piece)
        })
        file.writeBytes(whole)
        assertArrayEquals(plain, opened(file))
        assertThrows(DamagedException::class.java) { opened(file, randomBytes(KEY_SIZE)) }
    }

    @Test
    fun `nothing readable is left and equal files look different`() {
        val plain = "Секретное фото ".repeat(500).toByteArray()
        val (one, two) = sealed(plain, "1").readBytes() to sealed(plain, "2").readBytes()
        assertFalse(one.contentEquals(two))
        assertFalse(one.toString(Charsets.ISO_8859_1).contains("Секрет".toByteArray().toString(Charsets.ISO_8859_1)))
    }

    @Test
    fun `the password opens the key`() {
        val locked = LockedKey.lock(key, "мой пароль", rounds = 1000)
        val read = LockedKey.parse(locked.toString())!!
        assertArrayEquals(key, read.open("мой пароль"))
        // The same letters typed as two signs.
        assertNotNull(LockedKey.lock(key, "й", rounds = 1000).open("и\u0306"))
        assertNull(read.open("Мой пароль"))
        assertTrue(read.fits(key))
        assertFalse(read.fits(randomBytes(KEY_SIZE)))
        assertNull(LockedKey.parse("RALLERY-KEY-1\nx"))
        assertNull(LockedKey.parse(""))
    }
}
