package com.winegrower.rallery.docs

import android.content.Context
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineNode
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import com.winegrower.rallery.core.occurrences
import java.io.Closeable
import java.io.File
import java.io.StringWriter
import java.text.Normalizer
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Part of a page; the sides of the page are 1. */
data class Area(val left: Float, val top: Float, val right: Float, val bottom: Float)

/** The same on a page that was turned clockwise. */
fun Area.turned() = Area(1 - bottom, left, 1 - top, right)

/** The place of a letter whose line begins at [x], [y] and runs in the direction [dir], counted in degrees against the clock. */
fun letterArea(x: Float, y: Float, width: Float, height: Float, dir: Int): Area {
    val over = height * 1.25f
    val under = height * 0.35f
    return when (dir) {
        90 -> Area(x - over, y - width, x + under, y)
        180 -> Area(x - width, y - under, x, y + over)
        270 -> Area(x - under, y, x + over, y + width)
        else -> Area(x, y - over, x + width, y + under)
    }
}

/** The text of a page together with the place of every letter. Spaces have none. */
class PageText {
    private val letters = StringBuilder()
    private val areas = ArrayList<Area?>()
    private var afterHyphen = false
    /** An optional hyphen shows up only where a word is broken. */
    private var broken = false

    val text: String get() = letters.toString()

    fun letter(c: Char, area: Area) {
        broken = c == '\u00AD'
        if (broken) return
        if (afterHyphen) {
            // "дого-\nвор" is one word, while "2019-\n2020" and "Ростов-\nНа" are not.
            if (c.isLowerCase()) repeat(2) { removeLast() }
            afterHyphen = false
        }
        letters.append(c)
        areas.add(area)
    }

    fun space() = gap(' ')

    fun line() {
        if (broken) return
        afterHyphen = letters.length > 1 && letters.last() in "-\u2010" && letters[letters.length - 2].isLetter()
        gap('\n')
    }

    private fun gap(c: Char) {
        if (letters.isEmpty() || letters.last() == '\n') return
        letters.append(c)
        areas.add(null)
    }

    private fun removeLast() {
        letters.setLength(letters.length - 1)
        areas.removeAt(areas.size - 1)
    }

    /** For every place where [query] is found, the areas it takes: one for each line. */
    fun find(query: String): List<List<Area>> = occurrences(text, query).map { range ->
        val lines = mutableListOf<Area>()
        for (area in range.mapNotNull(areas::get)) {
            val last = lines.lastOrNull()
            if (last != null && area.top < last.bottom && area.bottom > last.top && area.right >= last.left) {
                lines[lines.size - 1] = Area(min(last.left, area.left), min(last.top, area.top), max(last.right, area.right), max(last.bottom, area.bottom))
            } else {
                lines += area
            }
        }
        lines
    }
}

/** Reads the text of a PDF. Not for several threads at once. */
class PdfText(context: Context, file: File) : Closeable {
    private val document: PDDocument

    init {
        PDFBoxResourceLoader.init(context.applicationContext)
        document = PDDocument.load(file, MemoryUsageSetting.setupTempFileOnly().setTempDir(context.cacheDir))
    }

    val count: Int = document.numberOfPages

    /** The table of contents, if the file has one. */
    fun chapters(): List<Chapter> {
        val outline = document.documentCatalog.documentOutline ?: return emptyList()
        val numbers = HashMap<Any, Int>()
        document.pages.forEachIndexed { i, page -> numbers[page.cosObject] = i }
        val out = mutableListOf<Chapter>()
        fun add(node: PDOutlineNode, level: Int) {
            // Damaged files may lead in circles.
            if (level > 8) return
            for (item in node.children()) {
                if (out.size >= 3000) return
                val page = runCatching { item.findDestinationPage(document) }.getOrNull()?.let { numbers[it.cosObject] }
                val title = item.title.orEmpty().replace(Regex("\\s+"), " ").trim()
                if (page != null && title.isNotEmpty()) out += Chapter(title, page, level)
                add(item, level + 1)
            }
        }
        add(outline, 1)
        return out
    }

    fun page(index: Int): PageText {
        val page = PageText()
        val sheet = document.getPage(index)
        // Read as it is in the file; turned pages are turned here, or the letters would have no width.
        val turns = Math.floorMod(sheet.rotation / 90, 4)
        sheet.rotation = 0
        val stripper = object : PDFTextStripper() {
            private var last: TextPosition? = null
            private var parted = false
            private var ended = false

            /** In lines that do not run to the right, PdfBox sees a space or a new line between almost any two letters. */
            private fun goesOn(next: TextPosition): Boolean {
                val before = last ?: return false
                if (next.dir == 0f || next.dir != before.dir) return false
                val near = next.heightDir * 0.25f
                return abs(next.yDirAdj - before.yDirAdj) < near && abs(next.xDirAdj - before.xDirAdj - before.widthDirAdj) < near
            }

            override fun writeString(text: String, positions: List<TextPosition>) {
                for (position in positions) {
                    if ((parted || ended) && !goesOn(position)) if (ended) page.line() else page.space()
                    parted = false
                    ended = false
                    last = position
                    var area = letterArea(position.x, position.y, position.widthDirAdj, position.heightDir, position.dir.toInt())
                    area = Area(area.left / position.pageWidth, area.top / position.pageHeight, area.right / position.pageWidth, area.bottom / position.pageHeight)
                    repeat(turns) { area = area.turned() }
                    for (c in plain(position.unicode.orEmpty())) page.letter(c, area)
                }
            }

            override fun writeString(text: String) = Unit
            override fun writeWordSeparator() {
                parted = true
            }

            override fun writeLineSeparator() {
                ended = true
            }
        }
        stripper.startPage = index + 1
        stripper.endPage = index + 1
        try {
            stripper.writeText(document, StringWriter())
        } finally {
            sheet.rotation = turns * 90
        }
        return page
    }

    /** Takes joined letters like "ﬁ" apart. */
    private fun plain(letters: String): String =
        if (letters.any { it in '\uFB00'..'\uFDFF' }) Normalizer.normalize(letters, Normalizer.Form.NFKC) else letters

    override fun close() = document.close()
}
