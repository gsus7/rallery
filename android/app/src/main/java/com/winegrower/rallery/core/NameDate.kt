package com.winegrower.rallery.core

import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset

private const val DAY_MS = 86_400_000L
private val EARLIEST = LocalDate.of(1990, 1, 1)

// 20190504, 2019-05-04 and, right after it, 123456, 12-34-56 or "at 12.34.56 PM".
private val DATE = Regex(
    """(?<!\d)((?:19|20)\d\d)([-_.]?)(\d\d)\2(\d\d)""" +
        """(?:(?:[-_ .T]| at )?(\d\d?)([-_.:]?)(\d\d)\6(\d\d)(?: ?([AaPp])[Mm]\b)?|(?!\d))""",
)
private val MESSENGER_NUMBER = Regex("""-WA(\d{4})""")
// Facebook and WeChat write the time as milliseconds.
private val MILLISECONDS = Regex("""^(?:FB_IMG_|mmexport)(\d{13})(?!\d)""")

/**
 * The capture time that cameras, screenshots and messengers put into file names. Messengers remove it from
 * the file itself. Null if there is no believable date; one later than [mtime], the last change of the file, is not.
 */
fun dateFromName(name: String, mtime: Long, zone: ZoneId = ZoneId.systemDefault()): Long? {
    val time = MILLISECONDS.find(name)?.groupValues?.get(1)?.toLong()
        ?: DATE.findAll(name).firstNotNullOfOrNull { read(it, name, mtime, zone) }
        ?: return null
    return time.takeIf { it >= EARLIEST.atStartOfDay(zone).toInstant().toEpochMilli() && it <= mtime + DAY_MS }
}

private fun read(match: MatchResult, name: String, mtime: Long, zone: ZoneId): Long? {
    val (year, _, month, day, hour, _, minute, second, half) = match.destructured
    val date = try {
        LocalDate.of(year.toInt(), month.toInt(), day.toInt())
    } catch (e: DateTimeException) {
        return null
    }
    if (hour.isNotEmpty()) {
        val hours = if (half.isEmpty()) hour.toInt() else hour.toInt() % 12 + if (half.equals("p", ignoreCase = true)) 12 else 0
        if (hours < 24 && minute.toInt() < 60 && second.toInt() < 60) {
            // Pixel cameras name files in UTC.
            val clock = if (name.startsWith("PXL_")) ZoneOffset.UTC else zone
            return date.atTime(LocalTime.of(hours, minute.toInt(), second.toInt())).atZone(clock).toInstant().toEpochMilli()
        }
    }
    // Only the day is known: the file's own time fits if it is from that day, otherwise the number keeps the order.
    if (Instant.ofEpochMilli(mtime).atZone(zone).toLocalDate() == date) return mtime
    val number = MESSENGER_NUMBER.find(name)?.groupValues?.get(1)?.toLong() ?: 0
    return date.atTime(12, 0).atZone(zone).toInstant().toEpochMilli() + number * 1000
}
