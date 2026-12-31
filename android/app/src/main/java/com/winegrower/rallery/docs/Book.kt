package com.winegrower.rallery.docs

/** A heading: [place] is where it stands in the text, or the number of a page. [level] starts from 1. */
data class Chapter(val title: String, val place: Int, val level: Int)

/** [headings] stand in the text and are shown larger, [chapters] are the table of contents. */
class Book(val text: String, val headings: List<Chapter> = emptyList(), val chapters: List<Chapter> = headings)

// Marks that travel through the cleaning of a text and show where things were. Files must not bring their own.
private const val HEADING = '\uE000'
private const val HEADING_END = '\uE00F'
private const val ANCHOR = '\uE100'
private const val ANCHOR_LAST = '\uEFFF'
private val MARKS = Regex("[\uE000-\uEFFF]")

fun String.withoutMarks(): String = MARKS.replace(this, "")

/** The text of a heading with its marks. */
fun marked(title: String, level: Int) = "${HEADING + level.coerceIn(1, 6)}$title$HEADING_END\n"

/** The mark for the place [index] of a table of contents. */
fun anchor(index: Int): String = (ANCHOR + index).takeIf { it in ANCHOR..ANCHOR_LAST }?.toString().orEmpty()

/** Takes the marks out and notes where they stood. With [tidy], leaves one space or line break where there were many. */
fun bookOf(marked: String, tidy: Boolean = true, contents: List<Chapter> = emptyList()): Book {
    val out = StringBuilder(marked.length)
    val headings = mutableListOf<Chapter>()
    val anchors = HashMap<Int, Int>()
    // Marks stand for the next letter, not for the space before it.
    val waiting = mutableListOf<Char>()
    var from = 0
    var level = 0
    fun lineBreak() {
        if (out.isEmpty()) return
        if (out.last() == ' ') out.setLength(out.length - 1)
        if (out.isNotEmpty() && out.last() != '\n') out.append('\n')
    }
    for (c in marked) when {
        c in ANCHOR..ANCHOR_LAST -> waiting += c
        c == HEADING_END -> {
            if (level > 0 && from < out.length) {
                val title = out.substring(from).replace('\n', ' ').trim()
                if (title.isNotEmpty()) headings += Chapter(title, from, level)
            }
            level = 0
            waiting.removeAll { it < ANCHOR }
        }
        c in HEADING..HEADING_END -> waiting += c
        tidy && c == '\n' -> lineBreak()
        tidy && c.isWhitespace() -> if (out.isNotEmpty() && out.last() != ' ' && out.last() != '\n') out.append(' ')
        c.isWhitespace() -> out.append(c)
        else -> {
            for (mark in waiting) {
                if (mark < ANCHOR) {
                    lineBreak()
                    level = mark - HEADING
                    from = out.length
                } else {
                    anchors[mark - ANCHOR] = out.length
                }
            }
            waiting.clear()
            out.append(c)
        }
    }
    val text = out.toString().trimEnd()
    val listed = contents.mapIndexedNotNull { i, chapter -> anchors[i]?.let { chapter.copy(place = it) } }
    return Book(text, headings, if (listed.size > 1) listed else headings)
}

private val STRUCTURE = Regex("<(/?)(section|body|title(?=[\\s>])|text:h|h[1-6])\\b([^>]*)>", RegexOption.IGNORE_CASE)
private val OUTLINE = Regex("outline-level\\s*=\\s*[\"'](\\d)")
private val NOTES = Regex("name\\s*=\\s*[\"'](notes|comments|footnotes)", RegexOption.IGNORE_CASE)

/** Puts marks around the headings of HTML, FB2 and ODT. */
fun markHeadings(markup: String): String {
    var depth = 0
    var notes = false
    return STRUCTURE.replace(markup.withoutMarks()) { tag ->
        val (closing, name, rest) = tag.destructured
        val level = when (val kind = name.lowercase()) {
            "body" -> {
                // In FB2 every footnote has a title.
                notes = closing.isEmpty() && NOTES.containsMatchIn(rest)
                depth = 0
                0
            }
            "section" -> {
                depth = (depth + if (closing.isEmpty()) 1 else -1).coerceAtLeast(0)
                0
            }
            "title" -> depth.coerceAtLeast(1)
            "text:h" -> OUTLINE.find(rest)?.groupValues?.get(1)?.toInt() ?: 1
            else -> kind.last().digitToInt()
        }
        when {
            level == 0 || notes || rest.endsWith("/") -> tag.value
            closing.isEmpty() -> tag.value + (HEADING + level.coerceIn(1, 6))
            else -> "$HEADING_END${tag.value}"
        }
    }
}

private const val NUMBER = "(\\d|[IVXLCDM]+(?!\\p{L})|(?iu:перв|втор|трет|четв|пят|шест|седьм|восьм|девят|десят|одинн|двен|тринад|четырн|двадц)|\\p{Lu})"
private val NUMBERED = Regex("\\s*(?iu:глава|часть|книга|том|раздел|chapter|part|book)\\s+№?\\s*$NUMBER.*")
private val NAMED = Regex("\\s*(?iu:пролог|эпилог|предисловие|послесловие|введение|заключение|содержание|от автора|prologue|epilogue|introduction)\\s*[.:]?\\s*")
private val SHARPS = Regex("\\s{0,3}(#{1,6})\\s+(.+?)\\s*#*\\s*")

/** Finds the headings of a plain text by how they look. */
fun guessChapters(text: String, markdown: Boolean = false): Book {
    val found = mutableListOf<Chapter>()
    var start = 0
    while (start < text.length) {
        val end = text.indexOf('\n', start).let { if (it < 0) text.length else it }
        if (end - start in 3..90) {
            val line = text.substring(start, end)
            val sharps = if (markdown) SHARPS.matchEntire(line) else null
            if (sharps != null) {
                found += Chapter(sharps.groupValues[2], start, sharps.groupValues[1].length)
            } else if (!markdown && line.trimEnd().last().let { it != ',' && it != ';' && it != '-' } && (NUMBERED.matches(line) || NAMED.matches(line))) {
                found += Chapter(line.trim(), start, 1)
            }
        }
        start = end + 1
    }
    // One could be a chance; and a sentence on every other line is no book.
    return Book(text, if (found.size > 1) found else emptyList())
}

private val ATTRIBUTE = Regex("([\\w:-]+)\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)')")
private val WITH_ID = Regex("<[^>]*?\\s(?:xml:)?(?:id|name)\\s*=\\s*[\"']([^\"']+)[\"'][^>]*>")

private fun attributes(tag: String): Map<String, String> =
    ATTRIBUTE.findAll(tag).associate { it.groupValues[1].substringAfter(':') to plainText(it.groupValues[2] + it.groupValues[3]) }

private fun tags(name: String, xml: String) =
    Regex("<(?:\\w+:)?$name\\b([^>]*)>", RegexOption.IGNORE_CASE).findAll(xml).map { attributes(it.groupValues[1]) }

/** The file that [link] in the file [from] leads to. */
fun linked(from: String, link: String): String {
    val path = mutableListOf<String>()
    for (part in (from.substringBeforeLast('/', "") + "/" + percentDecoded(link)).split('/')) {
        if (part == "..") path.removeLastOrNull() else if (part.isNotEmpty() && part != ".") path += part
    }
    return path.joinToString("/")
}

private fun percentDecoded(text: String): String =
    if ('%' !in text) text else runCatching { java.net.URLDecoder.decode(text.replace("+", "%2B"), "UTF-8") }.getOrDefault(text)

private val CONTENTS = Regex("<(/?)(?:\\w+:)?(navPoint|ol|a|content|text)\\b([^>]*)>", RegexOption.IGNORE_CASE)

/** Entries of a table of contents in either format of EPUB, with links as they are written. */
fun epubContents(xml: String): List<Pair<Chapter, String>> {
    val nav = Regex("<nav\\b[^>]*type\\s*=\\s*[\"']toc[\"'][^>]*>(.*?)</nav>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)).find(xml)?.groupValues?.get(1)
    val source = nav ?: xml
    val out = mutableListOf<Pair<Chapter, String>>()
    var depth = 0
    var title = ""
    var begun = -1
    var link = ""
    for (tag in CONTENTS.findAll(source)) {
        val (closing, name, rest) = tag.destructured
        val opens = closing.isEmpty()
        when (name.lowercase()) {
            "navpoint", "ol" -> depth += if (opens) 1 else -1
            "text" -> if (opens) begun = tag.range.last + 1 else if (begun >= 0) title = plainText(source.substring(begun, tag.range.first)).also { begun = -1 }
            "content" -> if (opens && depth > 0) attributes(rest)["src"]?.let { out += Chapter(title, 0, depth) to it }
            "a" -> if (opens) {
                begun = tag.range.last + 1
                link = attributes(rest)["href"].orEmpty()
            } else if (begun >= 0) {
                out += Chapter(plainText(source.substring(begun, tag.range.first)), 0, depth.coerceAtLeast(1)) to link
                begun = -1
            }
        }
    }
    return out.filter { it.first.title.isNotEmpty() && it.second.isNotEmpty() }
}

/** Puts an EPUB together in the order of reading. [read] gives a file of the archive, or null. */
fun epubBook(names: List<String>, read: (String) -> String?): Book {
    val main = read("META-INF/container.xml")?.let { tags("rootfile", it).firstNotNullOfOrNull { a -> a["full-path"] } } ?: names.find { it.endsWith(".opf", true) }
    val description = main?.let(read).orEmpty()
    val files = tags("item", description).toList()
    fun path(item: Map<String, String>) = linked(main.orEmpty(), item["href"].orEmpty())
    val byId = files.associateBy { it["id"] }
    val spine = tags("itemref", description).mapNotNull { byId[it["idref"]] }.map(::path).toList()
    // A book without a readable description is still a heap of pages.
    val pages = spine.ifEmpty { names.filter { name -> listOf(".xhtml", ".html", ".htm").any { name.endsWith(it, true) } }.sortedBy { it } }
    val list = files.find { "nav" in it["properties"].orEmpty().split(' ') } ?: files.find { it["media-type"] == "application/x-dtbncx+xml" }
    val listPath = list?.let(::path)
    val contents = listPath?.let(read)?.let(::epubContents).orEmpty().take(ANCHOR_LAST - ANCHOR)
    val targets = contents.map { (_, link) -> linked(listPath.orEmpty(), link.substringBefore('#')) to percentDecoded(link.substringAfter('#', "")) }
    val marked = StringBuilder()
    for (page in pages) {
        // The table of contents is on the screen anyway.
        if (page == listPath && pages.size > 1) continue
        val source = markHeadings(read(page) ?: continue)
        val wanted = targets.withIndex().filter { it.value.first == page }.groupBy({ it.value.second }, { it.index }).toMutableMap()
        val withAnchors = WITH_ID.replace(source) { tag -> wanted.remove(tag.groupValues[1])?.joinToString("", transform = ::anchor).orEmpty() + tag.value }
        // Whatever was not found stands for the beginning of the page.
        marked.append(wanted.values.flatten().sorted().joinToString("", transform = ::anchor)).append(withoutTagsMarked(withAnchors)).append('\n')
    }
    return bookOf(marked.toString(), contents = contents.map { it.first })
}
