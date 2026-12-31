package com.winegrower.rallery.docs

import org.junit.Assert.assertEquals
import org.junit.Test

class PageTextTest {
    private fun page(vararg lines: String) = PageText().apply {
        lines.forEachIndexed { row, line ->
            if (row > 0) line()
            line.forEachIndexed { i, c -> if (c == ' ') space() else letter(c, Area(i / 100f, row / 10f, (i + 1) / 100f, row / 10f + 0.05f)) }
        }
    }

    @Test
    fun joinsBrokenWords() {
        assertEquals("заключить договор\nот", page("заключить дого-", "вор", "от").text)
        assertEquals("2019-\n2020", page("2019-", "2020").text)
        assertEquals("Ростов-\nНа", page("Ростов-", "На").text)
        assertEquals("договор", page("дого\u00AD", "вор").text)
    }

    @Test
    fun marksEveryLine() {
        val areas = page("срок аренды дого-", "вора").find("аренды договора").single()
        assertEquals(2, areas.size)
        assertEquals(0.05f, areas[0].left, 1e-4f)
        assertEquals(0.16f, areas[0].right, 1e-4f)
        assertEquals(0f to 0.1f, areas[1].left to areas[1].top)
        assertEquals(1, page("срок аренды").find("срок аренды").single().size)
    }

    @Test
    fun turnsLetters() {
        val area = Area(0.1f, 0.2f, 0.4f, 0.3f)
        // The top left corner of a page goes to the top right one.
        assertEquals(Area(0.7f, 0.1f, 0.8f, 0.4f), area.turned())
        val back = area.turned().turned().turned().turned()
        assertEquals(area.left, back.left, 1e-4f)
        assertEquals(area.bottom, back.bottom, 1e-4f)
        // Text that runs upwards takes the room above its beginning.
        assertEquals(20f to 50f, letterArea(100f, 50f, 30f, 10f, 90).let { it.top to it.bottom })
        assertEquals(50f to 80f, letterArea(100f, 50f, 30f, 10f, 270).let { it.top to it.bottom })
    }
}
