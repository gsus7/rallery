package com.winegrower.rallery.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TextReaderTest {
    @Test
    fun anOrdinaryPhotoIsLookedAtInOneGo() {
        assertEquals(1, stretches(4000, 3000).size)
        assertEquals(1, stretches(2400, 1080).size)
    }

    @Test
    fun everyLineOfALongScreenshotBelongsToOneStretch() {
        val found = stretches(9000, 1000)
        assertEquals(0, found.first().start)
        assertEquals(9000, found.last().end)
        for (middle in 0..9000 step 10) {
            val owner = found.single { it.owns(middle.toFloat()) }
            // Not at its edge, where the line could be cut in two.
            assertTrue(middle < 100 || middle - owner.start >= 100)
            assertTrue(middle > 8900 || owner.end - middle >= 100)
        }
    }

    @Test
    fun longLinesAreCutBetweenWords() {
        val ink = FloatArray(1500) { 100f }
        for (gap in listOf(300, 600, 1100)) for (x in gap - 6..gap + 6) ink[x] = 0f
        val cuts = lineCuts(ink, 640)
        assertEquals(1500, cuts.last())
        assertEquals(600f, cuts[0].toFloat(), 3f)
        assertEquals(1100f, cuts[1].toFloat(), 3f)
        assertEquals(listOf(200), lineCuts(FloatArray(200), 640))
        // Nothing but ink still has to come to an end.
        assertTrue((listOf(0) + lineCuts(FloatArray(5000) { 1f }, 640)).zipWithNext().all { (a, b) -> b - a in 1..640 })
    }

    @Test
    fun repeatedStepsAreOneLetter() {
        val letters = listOf("", "а", "б")
        val steps = listOf(1, 1, 0, 1, 2, 2, 0)
        val chances = FloatArray(steps.size * 3) { if (steps[it / 3] == it % 3) 0.8f else 0.1f }
        val (text, sure) = spell(chances, steps.size, letters)!!
        assertEquals("ааб", text)
        assertEquals(0.8f, sure, 0.001f)
        assertNull(spell(FloatArray(6) { if (it % 3 == 0) 1f else 0f }, 2, letters))
    }
}
