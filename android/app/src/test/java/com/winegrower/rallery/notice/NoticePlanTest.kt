package com.winegrower.rallery.notice

import com.winegrower.rallery.core.StoryItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime

class NoticePlanTest {
    private fun stories(vararg ids: String) = ids.map { StoryItem(it, it, "", "", 3, emptyList(), null, null) }
    private val today = LocalDate.of(2027, 1, 10)

    @Test
    fun `the next time is today or tomorrow, also when the clocks change`() {
        val ten = LocalTime.of(10, 0)
        fun next(now: String) = nextTime(ZonedDateTime.parse(now), ten).toString()
        assertEquals("2027-01-10T10:00+03:00[Europe/Moscow]", next("2027-01-10T09:59:00+03:00[Europe/Moscow]"))
        assertEquals("2027-01-11T10:00+03:00[Europe/Moscow]", next("2027-01-10T10:00:00+03:00[Europe/Moscow]"))
        assertEquals("2027-03-28T10:00+02:00[Europe/Berlin]", next("2027-03-27T12:00:00+01:00[Europe/Berlin]"))
    }

    @Test
    fun `a missed moment is not lost, a moved clock plans anew`() {
        val now = ZonedDateTime.parse("2027-01-10T10:20:00+03:00[Europe/Moscow]")
        val ten = LocalTime.of(10, 0)
        val tomorrow = now.with(ten).plusDays(1)
        assertEquals(now.with(ten), timeToPlan(now, ten, now.with(ten)))
        assertEquals(tomorrow, timeToPlan(now, ten, tomorrow.plusHours(7)))
        assertEquals(tomorrow, timeToPlan(now, ten, null))
    }

    @Test
    fun `not before the time and not at night`() {
        val good = { now: String, chosen: String -> isGoodTime(LocalTime.parse(now), LocalTime.parse(chosen)) }
        assertEquals(listOf(false, true, true, false), listOf("09:50", "10:00", "21:59", "22:00").map { good(it, "10:00") })
        assertEquals(listOf(true, false, false), listOf("23:20", "00:10", "08:00").map { good(it, "22:30") })
    }

    @Test
    fun `this day comes first, others only after a quiet week`() {
        val all = stories("week-1", "year-2026", "on-this-day-2027-01-10")
        assertEquals("on-this-day-2027-01-10", storyToTell(all, today, emptyList(), today.minusDays(1))?.id)
        assertNull(storyToTell(all, today, emptyList(), today))
        val others = all.take(2)
        assertNull(storyToTell(others, today, emptyList(), today.minusDays(6)))
        assertEquals("year-2026", storyToTell(others, today, emptyList(), today.minusDays(7))?.id)
        assertEquals("year-2026", storyToTell(others, today, emptyList(), null)?.id)
        assertNull(storyToTell(others, today, listOf("year-2026"), null))
    }
}
