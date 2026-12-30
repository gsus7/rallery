package com.winegrower.rallery.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AdjustmentsTest {
    private fun greys(range: IntRange) = IntArray(10_000) { i -> (range.first + i % (range.last - range.first + 1)).let { it shl 16 or (it shl 8) or it } }

    /** Where a grey level ends up. */
    private fun Adjustments.of(level: Int) = level * contrast + brightness * 255

    @Test
    fun dullPhotoGetsTheWholeRange() {
        val better = Adjustments(rotate = 5f).improvedFor(greys(60..230))
        assertEquals(5f, better.of(60), 3f)
        assertEquals(250f, better.of(230), 3f)
        assertEquals(5f, better.rotate, 0f)
    }

    @Test
    fun goodPhotoStaysAlmostTheSame() {
        val better = Adjustments().improvedFor(greys(0..255))
        assertEquals(1f, better.contrast, 0.02f)
        assertEquals(0f, better.brightness, 0.03f)
        assertEquals(0f, better.warmth, 0.01f)
    }

    @Test
    fun nightStaysDarkAndSnowStaysBright() {
        assertTrue(Adjustments().improvedFor(greys(0..90)).of(0) < 10)
        assertTrue(Adjustments().improvedFor(greys(170..255)).of(255) > 245)
    }

    @Test
    fun blueCastGetsWarmer() {
        val blue = IntArray(1000) { i -> (40 + i % 100 shl 16) or (60 + i % 100 shl 8) or (90 + i % 100) }
        assertTrue(Adjustments().improvedFor(blue).warmth > 0.1f)
    }

    @Test
    fun onlyStickersComeOutOfACopy() {
        assertEquals("Коты" to "a", stickerEntry("Коты/a.png"))
        assertEquals("Коты" to null, stickerEntry("Коты/"))
        for (bad in listOf("a.png", "Коты/a.txt", "../a.png", "x/../a.png", "Коты/.png", "/etc/a.png", "a/b/c.png")) assertEquals(bad, null, stickerEntry(bad))
    }
}
