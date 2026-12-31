package com.winegrower.rallery.notice

import com.winegrower.rallery.core.StoryItem
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime

/** Without a story about this very day, another one comes after so many days of silence. */
private const val QUIET_DAYS = 7L
/** Later in the evening it would only disturb, unless that time was chosen. */
private val EVENING = LocalTime.of(22, 0)

/** The next moment with this time of day after [now]. */
fun nextTime(now: ZonedDateTime, time: LocalTime): ZonedDateTime {
    val today = now.with(time)
    return if (today.isAfter(now)) today else now.toLocalDate().plusDays(1).atTime(time).atZone(now.zone)
}

/** When to tell, if [planned] was the plan so far. One that is due already still has to happen: the phone may have been off. */
fun timeToPlan(now: ZonedDateTime, time: LocalTime, planned: ZonedDateTime?): ZonedDateTime =
    if (planned != null && !planned.isAfter(now)) planned else nextTime(now, time)

/** The system may come late, for example when the phone was off: whether it is still a good moment. */
fun isGoodTime(now: LocalTime, chosen: LocalTime): Boolean {
    val late = now.toSecondOfDay() - chosen.toSecondOfDay()
    return late >= 0 && (late < 2 * 3600 || now < EVENING)
}

/** The story to tell about today, or null. [told] are the ids of earlier ones, [last] is the day of the latest. */
fun storyToTell(stories: List<StoryItem>, today: LocalDate, told: Collection<String>, last: LocalDate?): StoryItem? {
    if (last != null && last >= today) return null
    val fresh = stories.filter { it.id !in told }
    fresh.firstOrNull { it.id.startsWith("on-this-day-") }?.let { return it }
    if (last != null && last.plusDays(QUIET_DAYS) > today) return null
    // Everybody remembers the last days anyway.
    return fresh.firstOrNull { !it.id.startsWith("week-") }
}
