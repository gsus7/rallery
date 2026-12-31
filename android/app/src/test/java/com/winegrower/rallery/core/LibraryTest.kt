package com.winegrower.rallery.core

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class LibraryTest {
    private fun file(name: String, path: String = "/storage/emulated/0/Documents/$name", artist: String = "", album: String = "", track: Int = 0, mtime: Long = 0) = MediaItem(
        path, 0, path, "", name, "", "document", 0, mtime, mtime, 0, 0, 0, null, null, path.substringBeforeLast('/').substringAfterLast('/'),
        path.substringBeforeLast('/'), false, false, false, "", "", artist = artist, album = album, track = track,
    )

    @Test
    fun sortsNamesLikePeople() {
        val names = listOf("Track 10", "track 2", "Ёлка", "Жук", "Track 001", "Дом").map { file(it) }
        assertEquals(listOf("Track 001", "track 2", "Track 10", "Дом", "Ёлка", "Жук"), names.arranged(Order.Name).map { it.name })
    }

    @Test
    fun findsByEveryWord() {
        val may = LocalDate.of(2026, 5, 4).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val all = listOf(file("Отчёт.pdf", mtime = may), file("Звезда", artist = "Кино", album = "Ночь"))
        fun names(query: String) = all.found(query).map { it.name }
        assertEquals(listOf("Отчёт.pdf"), names("отчет documents"))
        assertEquals(listOf("Отчёт.pdf"), names("май 2026"))
        assertEquals(listOf("Отчёт.pdf"), names("04.05.2026"))
        assertEquals(listOf("Звезда"), names(" кино  ночь"))
        assertEquals(emptyList<String>(), names("кино отчет"))
        assertEquals(2, names(" ").size)
    }

    @Test
    fun groupsMusic() {
        val all = listOf(
            file("Б", "/m/a/1", "Кино", "Ночь", 2), file("А", "/m/a/2", "КИНО", "Ночь", 10), file("В", "/m/b/3", "Другие", "Ночь", 1), file("Г", "/m/b/4"),
        )
        assertEquals(listOf("Другие" to 1, "Кино" to 2, "Неизвестный исполнитель" to 1), all.grouped(GroupBy.Artist).map { it.title to it.items.size })
        val albums = all.grouped(GroupBy.Album)
        assertEquals(listOf("Ночь", "Ночь", "Без альбома"), albums.map { it.title })
        assertEquals(listOf("Б", "А"), albums[0].items.map { it.name })
        assertEquals(listOf("a", "b"), all.grouped(GroupBy.Folder).map { it.title })
        assertEquals(1, albums.groupsFound("другие").size)
    }

    @Test
    fun namesPeriodsAndTypes() {
        val today = LocalDate.of(2026, 12, 31)
        fun period(back: Long) = periodOf(today.minusDays(back), today)
        assertEquals(listOf("Сегодня", "Вчера", "За неделю", "За неделю", "Декабрь 2026"), listOf(0L, 1, 2, 6, 7).map(::period))
        assertEquals("Январь 2027", period(-1))
        assertEquals(listOf(DocType.Pdf, DocType.Table, DocType.Text, DocType.Text), listOf("/a.b/X.PDF", "a.csv", "a.json", "/a.pdf/name").map(DocType::of))
        assertEquals(listOf("1 трек", "3 трека", "11 треков", "22 трека"), listOf(1, 3, 11, 22).map { counted(it, "трек", "трека", "треков") })
    }
}
