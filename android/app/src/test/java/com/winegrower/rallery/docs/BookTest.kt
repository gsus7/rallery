package com.winegrower.rallery.docs

import org.junit.Assert.assertEquals
import org.junit.Test

class BookTest {
    private fun Book.list() = chapters.map { "${it.level} ${it.title} @${text.substring(it.place).take(4)}" }

    @Test
    fun readsFb2() {
        val book = bookFromTags(
            "<FictionBook><description><title-info><book-title>Имя</book-title></title-info></description><body><title><p>Автор</p><p>Книга</p></title>" +
                "<section><title><p>Часть 1</p></title><section><title>\n<p>Глава&nbsp;1</p>\n<p>Начало</p></title><p>Текст.</p></section></section></body>" +
                "<body name=\"notes\"><section><title><p>1</p></title><p>Сноска</p></section></body></FictionBook>",
        )
        assertEquals(listOf("1 Автор Книга @Авто", "1 Часть 1 @Част", "2 Глава 1 Начало @Глав"), book.list())
        assertEquals("Имя Автор\nКнига\nЧасть 1\nГлава 1\nНачало\nТекст.\n1\nСноска", book.text.replace("Имя\n", "Имя "))
    }

    @Test
    fun readsEpubInItsOwnOrder() {
        val files = mapOf(
            "META-INF/container.xml" to "<rootfiles><rootfile full-path=\"OPS/a.opf\"/></rootfiles>",
            "OPS/a.opf" to "<opf:manifest><opf:item id='n' href='toc.ncx' media-type='application/x-dtbncx+xml'/><opf:item id='b' href='t/b%201.html'/><opf:item id='a' href='t/a.html'/></opf:manifest>" +
                "<opf:spine toc='n'><opf:itemref idref='b'/><opf:itemref idref='a'/></opf:spine>",
            "OPS/toc.ncx" to "<navMap><navPoint><navLabel><text>Один &amp; два</text></navLabel><content src='t/b%201.html'/>" +
                "<navPoint><navLabel><text>Внутри</text></navLabel><content src='t/b%201.html#x'/></navPoint></navPoint>" +
                "<navPoint><navLabel><text>Конец</text></navLabel><content src='t/a.html#lost'/></navPoint></navMap>",
            "OPS/t/b 1.html" to "<html><head><title>b</title></head><body><p>Первая</p> <p id=\"x\"> Вторая</p></body></html>",
            "OPS/t/a.html" to "<html><body><h2>Третья</h2><p>и всё</p></body></html>",
        )
        val book = epubBook(files.keys.toList(), files::get)
        assertEquals("Первая\nВторая\nТретья\nи всё", book.text)
        assertEquals(listOf("1 Один & два @Перв", "2 Внутри @Втор", "1 Конец @Трет"), book.list())
        assertEquals(listOf("Третья"), book.headings.map { it.title })
        // Without a description the pages are still there.
        assertEquals("Третья\nи всё\nПервая\nВторая", epubBook(files.keys.toList()) { files[it].takeIf { _ -> it.endsWith("html") } }.text)
    }

    @Test
    fun readsNewContents() {
        val nav = "<nav epub:type=\"landmarks\"><ol><li><a href=\"c\">Нет</a></li></ol></nav><nav epub:type=\"toc\"><h1>x</h1><ol><li><a href=\"1.xhtml\"><span>Раз</span></a><ol><li><a href='1.xhtml#q'>Два</a></li></ol></li></ol></nav>"
        assertEquals(listOf("1 Раз 1.xhtml", "2 Два 1.xhtml#q"), epubContents(nav).map { "${it.first.level} ${it.first.title} ${it.second}" })
        assertEquals("a/c/d.x", linked("a/b/f.opf", "../c/./d.x"))
    }

    @Test
    fun guessesChapters() {
        val text = "Книга\nГЛАВА 1\nЧасть людей ушла.\nГлава вторая. Лес\nГлава семьи молчал\nЭпилог\nЧасть 3 была длинной,\nВведение в тему заняло час"
        assertEquals(listOf("ГЛАВА 1", "Глава вторая. Лес", "Эпилог"), guessChapters(text).chapters.map { it.title })
        assertEquals(emptyList<Chapter>(), guessChapters("Глава 1\nтекст").chapters)
        assertEquals(listOf("1 А @# А", "2 Б @## Б"), guessChapters("# А\nтекст\n## Б ##\n#нет", markdown = true).list().map { it.trim() })
    }

    @Test
    fun keepsPlainSpacing() {
        val book = bookOf("${marked("Раздел", 2)}\n\nа\tб\n", tidy = false)
        assertEquals("Раздел\n\n\nа\tб", book.text)
        assertEquals(listOf(Chapter("Раздел", 0, 2)), book.headings)
    }
}
