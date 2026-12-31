package com.winegrower.rallery.core

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** How lists of documents and music are arranged and searched. */

enum class DocType(val label: String, private val extensions: Set<String>) {
    Pdf("PDF", setOf("pdf")),
    Word("Word", setOf("doc", "docx", "odt", "rtf")),
    Table("Таблицы", setOf("xls", "xlsx", "ods", "csv")),
    Slides("Презентации", setOf("ppt", "pptx", "odp")),
    Book("Книги", setOf("epub", "fb2")),
    Text("Текст", emptySet());

    companion object {
        fun of(path: String): DocType = path.extension().let { ext -> entries.firstOrNull { ext in it.extensions } ?: Text }
    }
}

fun String.extension(): String = substringAfterLast('/').substringAfterLast('.', "").lowercase()

enum class Order(val label: String) { New("Сначала новые"), Name("По имени"), Size("Сначала большие"), Length("Сначала длинные") }

/** "Track 2" goes before "Track 10". */
private fun nameKey(name: String): String =
    NUMBER.replace(name.trim().lowercase().replace('ё', 'е')) { it.value.trimStart('0').padStart(12, '0') }

private val NUMBER = Regex("\\d+")

fun <T> List<T>.sortedByName(name: (T) -> String): List<T> =
    map { nameKey(name(it)) to it }.sortedBy { it.first }.map { it.second }

fun List<MediaItem>.arranged(order: Order): List<MediaItem> = when (order) {
    Order.New -> sortedByDescending { it.mtime }
    Order.Name -> sortedByName { it.name }
    Order.Size -> sortedByDescending { it.size }
    Order.Length -> sortedByDescending { it.durationMs }
}

private val RU = Locale("ru")
private val DATES = DateTimeFormatter.ofPattern("dd.MM.yyyy LLLL yyyy", RU)
private val MONTH = DateTimeFormatter.ofPattern("LLLL yyyy", RU)

fun dayOf(ms: Long, zone: ZoneId = ZoneId.systemDefault()): LocalDate = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()

/** Heading for files of one time; finer for the latest ones. */
fun periodOf(day: LocalDate, today: LocalDate): String = when {
    day == today -> "Сегодня"
    day == today.minusDays(1) -> "Вчера"
    day > today.minusDays(7) && day < today -> "За неделю"
    else -> MONTH.format(day).replaceFirstChar { it.uppercase(RU) }
}

private fun String.hasAll(words: List<String>): Boolean = folded().let { text -> words.all { it in text } }

/** Everything about a file that can be searched without opening it. */
private fun MediaItem.about(): String =
    "$name ${path.substringAfterLast('/')} $bucket $artist $album ${DATES.format(dayOf(mtime))}".folded()

/** Every word has to be somewhere in the name, folder, tags or date, or [inside] the document. */
fun List<MediaItem>.found(query: String, inside: Map<String, InsideDocument> = emptyMap()): List<MediaItem> {
    val words = searchWords(query)
    if (words.isEmpty()) return this
    return filter { item ->
        val about = item.about()
        val text = inside[item.id]?.words
        words.withIndex().all { (i, word) -> word in about || text?.getOrNull(i) == true }
    }
}

/** Whether [found] needs nothing but the file's name and the like. */
fun MediaItem.namedLike(query: String): Boolean = about().hasAll(searchWords(query))

enum class GroupBy { Artist, Album, Folder }

/** [key] stays the same when files come and go, [about] says more than the title. */
data class FileGroup(val key: String, val title: String, val about: String, val items: List<MediaItem>)

private const val NO_ARTIST = "Неизвестный исполнитель"
private const val STORAGE = "Память телефона"
private const val NO_ALBUM = "Без альбома"

fun MediaItem.groupKey(by: GroupBy): String = when (by) {
    GroupBy.Artist -> artist.lowercase()
    // Different albums may have the same name.
    GroupBy.Album -> if (album.isEmpty()) "" else "${album.lowercase()}\n$bucketPath"
    GroupBy.Folder -> bucketPath
}

fun List<MediaItem>.grouped(by: GroupBy): List<FileGroup> {
    val groups = groupBy { it.groupKey(by) }.map { (key, items) ->
        val first = items.first()
        when (by) {
            GroupBy.Artist -> FileGroup(key, first.artist.ifEmpty { NO_ARTIST }, "", items.sortedByName { it.name })
            GroupBy.Album -> {
                val artist = items.map { it.artist }.distinct().singleOrNull() ?: "Разные исполнители"
                FileGroup(key, first.album.ifEmpty { NO_ALBUM }, if (key.isEmpty()) "" else artist, items.sortedByName { it.name }.sortedBy { it.track })
            }
            GroupBy.Folder -> {
                val path = shortPath(key)
                // The storage itself has a number for a name.
                if (path == STORAGE) FileGroup(key, STORAGE, "", items) else FileGroup(key, first.bucket.ifEmpty { path }, path, items)
            }
        }
    }
    // Files without tags are not what one is looking for: they go last.
    return groups.sortedByName { it.title }.sortedBy { by != GroupBy.Folder && it.key.isEmpty() }
}

fun List<FileGroup>.groupsFound(query: String): List<FileGroup> {
    val words = searchWords(query)
    return if (words.isEmpty()) this else filter { "${it.title} ${it.about}".hasAll(words) }
}

/** The path as people know it, without the way to the storage itself. */
fun shortPath(path: String): String = path.removePrefix("/storage/emulated/0").removePrefix("/").ifEmpty { STORAGE }

fun sizeText(bytes: Long): String = when {
    bytes < 1024 -> "$bytes Б"
    bytes < 1024 * 1024 -> "${bytes / 1024} КБ"
    bytes < 1024L * 1024 * 1024 -> String.format(RU, "%.1f МБ", bytes / 1048576.0)
    else -> String.format(RU, "%.1f ГБ", bytes / 1073741824.0)
}

/** "3:05" for a track. */
fun clock(ms: Long): String {
    val seconds = ms / 1000
    return if (seconds < 3600) {
        String.format(Locale.US, "%d:%02d", seconds / 60, seconds % 60)
    } else {
        String.format(Locale.US, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
    }
}

/** "1 ч 5 мин" for a whole list. */
fun lengthText(ms: Long): String {
    val minutes = (ms + 30_000) / 60_000
    return when {
        minutes < 1 -> "меньше минуты"
        minutes < 60 -> "$minutes мин"
        else -> "${minutes / 60} ч ${minutes % 60} мин"
    }
}

/** 1 трек, 2 трека, 5 треков. */
fun counted(n: Int, one: String, few: String, many: String): String {
    val word = when {
        n % 100 in 11..14 -> many
        n % 10 == 1 -> one
        n % 10 in 2..4 -> few
        else -> many
    }
    return "$n $word"
}
