package com.winegrower.rallery.docs

import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/** Plain text out of files that keep it among markup. */

private val WINDOWS_1251: Charset = Charset.forName("windows-1251")
private val DECLARED = Regex("(?:encoding|charset)\\s*=\\s*[\"']?([\\w-]+)", RegexOption.IGNORE_CASE)

/** Old Russian files are not in UTF-8 and seldom say so. */
fun decode(bytes: ByteArray): String {
    fun starts(vararg mark: Int) = bytes.size >= mark.size && mark.indices.all { bytes[it] == mark[it].toByte() }
    if (starts(0xEF, 0xBB, 0xBF)) return String(bytes, 3, bytes.size - 3)
    if (starts(0xFF, 0xFE)) return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
    if (starts(0xFE, 0xFF)) return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
    val strict = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
    runCatching { strict.decode(ByteBuffer.wrap(bytes)).toString() }.onSuccess { return it }
    val declared = DECLARED.find(String(bytes, 0, minOf(bytes.size, 1024), Charsets.ISO_8859_1))?.groupValues?.get(1)
    val charset = declared?.takeUnless { it.equals("utf-8", true) }?.let { runCatching { Charset.forName(it) }.getOrNull() }
    return String(bytes, charset ?: WINDOWS_1251)
}

private val UNSEEN = Regex("<(style|script|binary|head|office:automatic-styles)\\b[^>]*>.*?</\\1>|<!--.*?-->", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
private val BREAK = Regex("</(p|div|h\\d|li|tr|title|v|text:p|text:h|table:table-row|section|subtitle)>|<(br|empty-line|text:line-break)\\b[^>]*>", RegexOption.IGNORE_CASE)
private val CELL = Regex("</(td|th|table:table-cell)>|<text:(tab|s)\\b[^>]*>", RegexOption.IGNORE_CASE)
private val TAG = Regex("<[^>]*>")
private val ENTITY = Regex("&(#x?[0-9a-fA-F]+|\\w+);")
private val ENTITIES = mapOf(
    "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to " ", "shy" to "", "mdash" to "—", "ndash" to "–",
    "laquo" to "«", "raquo" to "»", "hellip" to "…", "copy" to "©", "ldquo" to "“", "rdquo" to "”", "bdquo" to "„", "rsquo" to "’", "lsquo" to "‘",
)

/** HTML, FB2 and the like without tags, a paragraph on a line. */
fun withoutTags(markup: String): String = bookOf(withoutTagsMarked(markup.withoutMarks())).text

/** The same with its headings. */
fun bookFromTags(markup: String): Book = bookOf(withoutTagsMarked(markHeadings(markup)))

/** Leaves spaces and marks as they are; [bookOf] deals with them. */
fun withoutTagsMarked(markup: String): String =
    entities(UNSEEN.replace(markup, " ").replace('\n', ' ').let { BREAK.replace(it, "\n") }.let { CELL.replace(it, "\t") }.let { TAG.replace(it, "") })

/** A title that may have tags in it. */
fun plainText(markup: String): String = entities(TAG.replace(markup, "")).replace(Regex("\\s+"), " ").trim()

private fun entities(text: String) = ENTITY.replace(text) { found ->
    val name = found.groupValues[1]
    val code = when {
        name.startsWith("#x", true) -> name.drop(2).toIntOrNull(16)
        name.startsWith("#") -> name.drop(1).toIntOrNull()
        else -> return@replace ENTITIES[name] ?: found.value
    }
    if (code != null && Character.isValidCodePoint(code)) String(Character.toChars(code)) else ""
}

/** Groups that hold no text of the document. */
private val RTF_UNSEEN = setOf("fonttbl", "colortbl", "stylesheet", "info", "pict", "listtable", "listoverridetable", "rsidtbl", "themedata", "header", "footer")

/** The text of an RTF file; its codes are left out. */
fun rtfText(rtf: String): String {
    val out = StringBuilder()
    val hidden = ArrayDeque<Boolean>()
    var skip = false
    var charset = WINDOWS_1251
    // How many characters stand in for one that old programs do not know.
    var spare = 1
    var ignore = 0
    fun put(c: String) {
        if (ignore > 0) ignore-- else if (!skip) out.append(c)
    }
    var i = 0
    while (i < rtf.length) {
        val c = rtf[i++]
        when {
            c == '{' -> hidden.addLast(skip)
            c == '}' -> { skip = hidden.removeLastOrNull() ?: false; ignore = 0 }
            c == '\n' || c == '\r' -> {}
            c != '\\' -> put(c.toString())
            i >= rtf.length -> {}
            rtf[i] == '\'' -> {
                rtf.substring(i + 1, minOf(i + 3, rtf.length)).toIntOrNull(16)?.let { put(String(byteArrayOf(it.toByte()), charset)) }
                i += 3
            }
            rtf[i] == '*' -> { skip = true; i++ }
            rtf[i] == '~' -> { put(" "); i++ }
            !rtf[i].isLetter() -> { if (rtf[i] in "\\{}") put(rtf[i].toString()); i++ }
            else -> {
                val from = i
                while (i < rtf.length && rtf[i].isLetter()) i++
                val word = rtf.substring(from, i)
                val number = i
                if (i < rtf.length && rtf[i] == '-') i++
                while (i < rtf.length && rtf[i].isDigit()) i++
                val value = rtf.substring(number, i).toIntOrNull()
                if (i < rtf.length && rtf[i] == ' ') i++
                when (word) {
                    in RTF_UNSEEN -> skip = true
                    "par", "line", "row", "sect", "page" -> if (!skip) out.append('\n')
                    "tab", "cell" -> if (!skip) out.append('\t')
                    "emdash" -> put("—")
                    "endash" -> put("–")
                    "ansicpg" -> value?.let { runCatching { Charset.forName("windows-$it") }.getOrNull() }?.let { charset = it }
                    "uc" -> spare = value ?: 1
                    "u" -> if (value != null) { put(value.toChar().toString()); ignore = spare }
                }
            }
        }
    }
    return out.toString().trim()
}
