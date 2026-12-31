package com.winegrower.rallery.core

import org.junit.Assert.assertEquals
import org.junit.Test

class TextSearchTest {
    private fun hits(text: String, query: String) = occurrences(text, query).map { text.substring(it) }

    @Test
    fun findsThePhraseOrItsWords() {
        val text = "Срок\n аренды: 5 лет. АРЕНДЫ срок. Всё"
        assertEquals(listOf("Срок\n аренды"), hits(text, "срок  аренды"))
        assertEquals(listOf("аренды", "лет", "АРЕНДЫ"), hits(text, "лет аренды"))
        assertEquals(listOf("Всё"), hits(text, "все"))
        assertEquals(emptyList<String>(), hits(text, " "))
        assertEquals(listOf("(а.b)"), hits("x (а.b) аxb", "(А.B)"))
        assertEquals(listOf("договора", "аренды"), hits("договора и аренды", "договор договора аренды"))
    }

    @Test
    fun cutsTextIntoParagraphs() {
        fun cut(text: String, limit: Int) = paragraphs(text, limit).map { text.substring(it.first, it.second) }
        assertEquals(listOf("one", "", "two"), cut("one\n\ntwo\n", 9))
        assertEquals(listOf("aaa bbb ", "ccc"), cut("aaa bbb ccc", 8))
        assertEquals(listOf("aaaa", "aaaa", "a"), cut("aaaaaaaaa", 4))
        assertEquals(emptyList<String>(), cut("", 4))
    }

    @Test
    fun searchesNameAndTextTogether() {
        val item = listOf(MediaItem("d", 0, "d", "", "Договор.pdf", "", "document", 0, 0, 0, 0, 0, 0, null, null, "a", "/a", false, false, false, "", ""))
        val inside = mapOf("d" to InsideDocument(listOf(false, true), 0, ""))
        assertEquals(1, item.found("договор пени", inside).size)
        assertEquals(0, item.found("договор пени").size)
        assertEquals(0, item.found("акт пени", inside).size)
        assertEquals(true to false, item[0].namedLike("договор") to item[0].namedLike("договор пени"))
    }
}
