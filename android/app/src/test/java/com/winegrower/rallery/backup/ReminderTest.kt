package com.winegrower.rallery.backup

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReminderTest {
    private val day = 86_400_000L
    private val start = 1_000 * day
    private val worth = Worth(3, "b")
    private val saved = CopyHistory(enabled = true, saved = start, since = 1, snoozedUntil = 0, mark = "a")

    @Test
    fun `a month after the last copy, if something has changed`() {
        assertFalse(saved.isDue(worth, start + 30 * day - 1))
        assertTrue(saved.isDue(worth, start + 30 * day))
        assertFalse(saved.copy(mark = "b").isDue(worth, start + 300 * day))
        assertFalse(saved.copy(enabled = false).isDue(worth, start + 300 * day))
        assertFalse(saved.isDue(Worth(0, "c"), start + 300 * day))
    }

    @Test
    fun `later means later`() {
        val snoozed = saved.copy(snoozedUntil = start + 40 * day)
        assertFalse(snoozed.isDue(worth, start + 39 * day))
        assertTrue(snoozed.isDue(worth, start + 40 * day))
    }

    @Test
    fun `without any copy a week is enough`() {
        val none = CopyHistory(enabled = true, saved = 0, since = start, snoozedUntil = 0, mark = null)
        assertFalse(none.copy(since = 0).isDue(worth, start))
        assertFalse(none.isDue(worth, start + 6 * day))
        assertTrue(none.isDue(worth, start + 7 * day))
        // Loaded from a copy: that one still exists.
        assertFalse(none.copy(mark = "a").isDue(worth, start + 7 * day))
        assertTrue(none.copy(mark = "a").isDue(worth, start + 30 * day))
    }
}
