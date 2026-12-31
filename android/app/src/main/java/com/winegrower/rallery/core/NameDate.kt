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
// Facebook and WeChat write the time as milliseconds, some apps nothing else.
private val MILLISECONDS = Regex("""^(?:FB_IMG_|mmexport|IMG_|image_?|photo_?)?(\d{13})(?!\d)""", RegexOption.IGNORE_CASE)
// 04.05.2019 and 4-5-2019: here the day comes first.
private val DAY_FIRST = Regex(
    """(?<!\d)(?<!\d[-_.])(\d\d?)([-_.])(\d\d?)\2((?:19|20)\d\d)(?:(?:[-_ ,]+|_at_)(\d\d?)[-_.:](\d\d)[-_.:](\d\d))?(?!\d)""",
)
// 190504_123456, as old phones wrote it.
private val SHORT = Regex("""(?<!\d)(\d\d)(\d\d)(\d\d)[-_](\d\d)(\d\d)(\d\d)(?!\d)""")
private const val MONTH_WORDS = "янв|фев|мар|апр|ма[йя]|июн|июл|авг|сен|окт|ноя|дек"
private val WORDS = Regex("""(?<!\d)(\d\d?)[-_ .]+($MONTH_WORDS)[а-я]*[-_ .,]+((?:19|20)\d\d)(?!\d)""", RegexOption.IGNORE_CASE)
// Folders named after the day something was copied, not photographed.
private val COPIES = Regex("backup|recover|restore|export|копи|резерв|архив|восстанов", RegexOption.IGNORE_CASE)

/**
 * The capture time that cameras, screenshots and messengers put into file names. Messengers remove it from
 * the file itself. Null if there is no believable date; one later than [mtime], the last change of the file, is not.
 */
fun dateFromName(name: String, mtime: Long, zone: ZoneId = ZoneId.systemDefault()): Long? {
    val time = MILLISECONDS.find(name)?.groupValues?.get(1)?.toLong()
        ?: DATE.findAll(name).firstNotNullOfOrNull { read(it, name, mtime, zone) }
        ?: readOther(name, mtime, zone)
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
    return wholeDay(date, name, mtime, zone)
}

private fun wholeDay(date: LocalDate, name: String, mtime: Long, zone: ZoneId): Long {
    // Only the day is known: the file's own time fits if it is from that day, otherwise the number keeps the order.
    if (Instant.ofEpochMilli(mtime).atZone(zone).toLocalDate() == date) return mtime
    val number = MESSENGER_NUMBER.find(name)?.groupValues?.get(1)?.toLong() ?: 0
    return date.atTime(12, 0).atZone(zone).toInstant().toEpochMilli() + number * 1000
}

private fun monthOf(word: String): Int = MONTH_WORDS.split('|').indexOfFirst { Regex(it).matches(word.lowercase()) } + 1

private fun readOther(name: String, mtime: Long, zone: ZoneId): Long? {
    fun moment(year: String, month: Int, day: String, time: List<String> = emptyList()): Long? = try {
        val date = LocalDate.of(year.toInt(), month, day.toInt())
        if (time.any { it.isEmpty() } || time.size < 3) {
            wholeDay(date, name, mtime, zone)
        } else {
            date.atTime(time[0].toInt(), time[1].toInt(), time[2].toInt()).atZone(zone).toInstant().toEpochMilli()
        }
    } catch (e: DateTimeException) {
        null
    }
    return DAY_FIRST.findAll(name).firstNotNullOfOrNull { it.groupValues.let { g -> moment(g[4], g[3].toInt(), g[1], g.drop(5)) } }
        ?: WORDS.findAll(name).firstNotNullOfOrNull { it.groupValues.let { g -> moment(g[3], monthOf(g[2]), g[1]) } }
        ?: SHORT.findAll(name).firstNotNullOfOrNull { it.groupValues.let { g -> moment("20" + g[1], g[2].toInt(), g[3], g.drop(4)) } }
}

/** Finds dates in the names of files and, failing that, of the folders they are in. */
class NameDates(private val zone: ZoneId = ZoneId.systemDefault()) {
    // The same few folders turn up again and again.
    private val folders = HashMap<String, Boolean>()

    fun of(path: String, name: String, mtime: Long): Long? {
        if (name.any(Char::isDigit)) dateFromName(name, mtime, zone)?.let { return it }
        val folder = path.substringBeforeLast('/').substringAfterLast('/')
        val dated = folders.getOrPut(folder) { !COPIES.containsMatchIn(folder) && dateFromName(folder, Long.MAX_VALUE / 2, zone) != null }
        return if (dated) dateFromName(folder, mtime, zone) else null
    }
}

/** What a path tells about the month or year, when it does not name the day. */
data class DateHint(val day: LocalDate, val text: String)

private val MONTH_AND_YEAR = Regex("""(?<![а-я])($MONTH_WORDS)[а-я]*[-_ .,]*((?:19|20)\d\d)(?!\d)""", RegexOption.IGNORE_CASE)
private val YEAR_AND_MONTH = Regex("""(?<!\d)((?:19|20)\d\d)[-_. /](\d\d)(?!\d)""")
private val SEASON_AND_YEAR = Regex("""(зим|весн|лет|осен)[а-я]*[-_ .,]*((?:19|20)\d\d)(?!\d)""", RegexOption.IGNORE_CASE)
private val YEAR = Regex("""(?<!\d)((?:19|20)\d\d)(?!\d)""")
private val MONTH_NAMES =
    listOf("январь", "февраль", "март", "апрель", "май", "июнь", "июль", "август", "сентябрь", "октябрь", "ноябрь", "декабрь")

/** Something to start from when the date is set by hand: "Отпуск июль 2019". Nothing later than [today]. */
fun dateHint(path: String, today: LocalDate = LocalDate.now()): DateHint? {
    fun month(year: String, month: Int): DateHint? =
        if (month in 1..12) DateHint(LocalDate.of(year.toInt(), month, 15), "${MONTH_NAMES[month - 1]} $year") else null
    val name = path.substringAfterLast('/').substringBeforeLast('.')
    val folders = path.substringBeforeLast('/', "").replace(Regex("^/storage/[^/]+(/\\d+)?"), "")
    // The nearest part counts first.
    return listOf(name, folders).firstNotNullOfOrNull { text ->
        val found = MONTH_AND_YEAR.findAll(text).lastOrNull()?.groupValues?.let { month(it[2], monthOf(it[1])) }
            ?: YEAR_AND_MONTH.findAll(text).lastOrNull()?.groupValues?.let { month(it[1], it[2].toInt()) }
            ?: SEASON_AND_YEAR.findAll(text).lastOrNull()?.groupValues?.let { (_, season, year) ->
                val (word, middle) = when (season.lowercase().first()) {
                    'з' -> "зима" to 1
                    'в' -> "весна" to 4
                    'л' -> "лето" to 7
                    else -> "осень" to 10
                }
                DateHint(LocalDate.of(year.toInt(), middle, 15), "$word $year")
            }
            // A number in the name of a file is seldom a year.
            ?: YEAR.findAll(text).lastOrNull()?.takeIf { text == folders }?.let { DateHint(LocalDate.of(it.value.toInt(), 7, 1), "${it.value} год") }
        found?.takeIf { it.day.year >= EARLIEST.year && !it.day.isAfter(today.plusMonths(1)) }
    }
}

/**
 * New times for photos that now have the [old] ones, the earliest gets [start]. With [keepGaps] the others stay as far
 * behind it as they are, otherwise they only keep their order.
 */
fun shiftedDates(old: List<Long>, start: Long, keepGaps: Boolean): List<Long> {
    if (keepGaps) return old.map { start + it - old.min() }
    val places = old.indices.sortedBy { old[it] }
    return LongArray(old.size).also { new -> places.forEachIndexed { n, i -> new[i] = start + n * 1000L } }.toList()
}
