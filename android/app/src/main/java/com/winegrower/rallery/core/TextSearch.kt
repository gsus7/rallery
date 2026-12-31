package com.winegrower.rallery.core

/** Search inside a text. `rust/src/texts.rs` folds letters the same way. */

/** Every character stays one character, so places in both texts are the same. */
fun String.folded(): String = String(CharArray(length) { i ->
    val c = this[i]
    when {
        c == 'ё' || c == 'Ё' -> 'е'
        c.isWhitespace() -> ' '
        else -> c.lowercaseChar()
    }
})

fun searchWords(query: String): List<String> = query.folded().split(' ').filter { it.isNotEmpty() }

/** Where the words of [query] stand together, or else where each of them stands. */
fun occurrences(text: String, query: String): List<IntRange> {
    val words = searchWords(query)
    if (words.isEmpty()) return emptyList()
    val folded = text.folded()
    val together = Regex(words.joinToString(" +") { Regex.escape(it) }).findAll(folded).map { it.range }.toList()
    if (together.isNotEmpty() || words.size == 1) return together
    // The longest first: "договора" must not be taken for "договор".
    return Regex(words.sortedByDescending { it.length }.joinToString("|") { Regex.escape(it) }).findAll(folded).map { it.range }.toList()
}

/** Cuts a text into paragraphs, and long ones into pieces of at most [limit] characters. The ends are exclusive. */
fun paragraphs(text: String, limit: Int = 600): List<Pair<Int, Int>> = buildList {
    var start = 0
    while (start < text.length) {
        val line = text.indexOf('\n', start).let { if (it < 0) text.length else it }
        if (line - start <= limit) {
            add(start to line)
            start = line + 1
        } else {
            val space = text.lastIndexOf(' ', start + limit)
            val end = if (space > start) space + 1 else start + limit
            add(start to end)
            start = end
        }
    }
}
