package com.winegrower.rallery.backup

import com.winegrower.rallery.core.MediaItem
import com.winegrower.rallery.safe.DamagedException
import com.winegrower.rallery.safe.LockedKey
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.random.Random

class BackupFileTest {
    @get:Rule val folder = TemporaryFolder()
    private fun file(name: String) = File(folder.root, name)

    @Test
    fun `a locked copy opens only with its password`() {
        val zip = file("a.zip").apply { writeBytes("PK".toByteArray() + Random(1).nextBytes(150_000)) }
        lockCopy(zip, "пароль-1", file("copy"), file("work")) { key, word -> LockedKey.lock(key, word, rounds = 1000) }
        assertEquals(listOf(CopyKind.Open, CopyKind.Locked), listOf(copyKind(zip), copyKind(file("copy"))))
        assertFalse(unlockCopy(file("copy"), "пароль-2", file("b.zip"), file("work")))
        assertTrue(unlockCopy(file("copy"), "пароль-1", file("b.zip"), file("work")))
        assertArrayEquals(zip.readBytes(), file("b.zip").readBytes())
        assertFalse(file("work").exists())
        val bytes = file("copy").readBytes()
        for (length in listOf(9, 40, 400, bytes.size - 1)) {
            file("cut").writeBytes(bytes.copyOf(length))
            assertThrows(DamagedException::class.java) { unlockCopy(file("cut"), "пароль-1", file("c.zip"), file("work")) }
        }
    }

    @Test
    fun `other files are not copies`() {
        for (bytes in listOf("", "P", "hello world")) assertEquals(CopyKind.Other, copyKind(file("x").apply { writeText(bytes) }))
    }

    @Test
    fun `places follow documents into another folder`() {
        fun item(path: String, size: Long) =
            MediaItem(path, 0, path, "", path.substringAfterLast('/'), "", "document", size, 0, 0, 0, 0, 0, null, null, "", "", false, false, false, "", "")
        val places = mapOf("/a/Книга: 1.pdf:10" to "3 0", "/a/b.pdf:20" to "c7", "/a/c.pdf:30" to "1 1")
        val here = placesHere(places, listOf(item("/z/Книга: 1.pdf", 10), item("/a/b.pdf", 20), item("/a/c.pdf", 31)))
        assertEquals(mapOf("/z/Книга: 1.pdf:10" to "3 0", "/a/b.pdf:20" to "c7"), here)
    }
}
