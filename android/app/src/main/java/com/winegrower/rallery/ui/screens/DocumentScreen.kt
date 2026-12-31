package com.winegrower.rallery.ui.screens

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FormatSize
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.LifecycleStartEffect
import com.winegrower.rallery.core.MediaItem
import com.winegrower.rallery.core.MediaRepository
import com.winegrower.rallery.core.occurrences
import com.winegrower.rallery.core.paragraphs
import com.winegrower.rallery.docs.Book
import com.winegrower.rallery.docs.DocumentReader
import com.winegrower.rallery.docs.PdfPages
import com.winegrower.rallery.ui.MediaActions
import com.winegrower.rallery.ui.activity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/** Where the reader stopped: a page with an offset, or a letter of a text, "c1234". */
private fun places(context: Context) = context.getSharedPreferences("document_places", Context.MODE_PRIVATE)

private fun MediaItem.placeKey() = "$path:$size"

/** The letter where the text was left. Before, a share of the length was kept, "0.53", then a paragraph with an offset. */
private fun loadLetter(context: Context, item: MediaItem, text: String): Int {
    val saved = places(context).getString(item.placeKey(), null) ?: return 0
    val letter = saved.removePrefix("c").toIntOrNull().takeIf { saved.startsWith("c") }
        ?: saved.substringBefore(' ').toIntOrNull()?.let { paragraphs(text, 600).getOrNull(it)?.first }
        ?: ((saved.toFloatOrNull() ?: 0f) * text.length).toInt()
    return letter.coerceIn(0, text.length)
}

fun loadPlace(context: Context, item: MediaItem, count: Int): Pair<Int, Int> {
    val saved = places(context).getString(item.placeKey(), null) ?: return 0 to 0
    val numbers = saved.split(' ').mapNotNull(String::toIntOrNull)
    return (numbers.getOrNull(0) ?: 0).coerceIn(0, (count - 1).coerceAtLeast(0)) to (numbers.getOrNull(1) ?: 0)
}

fun savePlace(context: Context, item: MediaItem, place: String) {
    val prefs = places(context)
    prefs.edit().apply { if (prefs.all.size > 500) clear() }.putString(item.placeKey(), place).apply()
}

/** The search inside the open document. The panes set [count]; [current] starts from 0. */
class Finding(query: String?) {
    /** Null while nothing is searched for. */
    var query by mutableStateOf(query)
    var current by mutableIntStateOf(0)
    /** Null until it is known. */
    var count by mutableStateOf<Int?>(null)
    var status by mutableStateOf("")

    val text: String get() = query.orEmpty().trim()

    fun step(by: Int) {
        val all = count ?: return
        if (all > 0) current = (current + by).mod(all)
    }
}

@Composable
fun DocumentScreen(item: MediaItem, repo: MediaRepository, find: String? = null, onBack: () -> Unit, onTrash: (() -> Unit)? = null) {
    val context = LocalContext.current
    val file = remember(item.path) { File(item.path) }
    val isPdf = DocumentReader.isPdf(item.path) || DocumentReader.isPdf(item.name)
    var pdf by remember { mutableStateOf<PdfPages?>(null) }
    var failed by remember { mutableStateOf(false) }
    var book by remember { mutableStateOf<Book?>(null) }
    val contents = remember { Contents() }
    val style = remember { ReadingStyle.of(context) }
    var styling by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    // Survives turning the phone.
    var searched by rememberSaveable { mutableStateOf(find) }
    val finding = remember { Finding(searched) }
    searched = finding.query
    LaunchedEffect(item.path) {
        withContext(Dispatchers.IO) {
            if (isPdf) runCatching { PdfPages.open(file) }.onSuccess { pdf = it }.onFailure { failed = true }
            else book = DocumentReader.readBook(file)
        }
    }
    DisposableEffect(item.path) { onDispose { pdf?.close() } }
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        if (finding.query != null) {
            FindBar(finding, typing = find == null)
        } else {
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Назад") }
                Column(Modifier.weight(1f)) {
                    Text(item.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                    if (contents.progress.isNotEmpty()) Small(contents.progress)
                }
                if (contents.chapters.isNotEmpty()) {
                    IconButton(onClick = { contents.open = true }) { Icon(Icons.AutoMirrored.Filled.List, "Оглавление") }
                }
                if (book != null) IconButton(onClick = { styling = true }) { Icon(Icons.Filled.FormatSize, "Вид текста") }
                IconButton(onClick = { finding.query = "" }) { Icon(Icons.Filled.Search, "Найти в документе") }
                Box {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "Ещё") }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem({ Text("Поделиться") }, { menu = false; MediaActions.share(context, listOf(item)) })
                        DropdownMenuItem({ Text("Открыть через…") }, { menu = false; MediaActions.openWith(context, item) })
                        if (onTrash != null) DropdownMenuItem({ Text("В корзину") }, { menu = false; onTrash() })
                        book?.let { DropdownMenuItem({ Text("Печать") }, { menu = false; MediaActions.printText(context, item.name, it.text) }) }
                    }
                }
            }
        }
        val pages = pdf
        val content = book
        when {
            failed || pages?.count == 0 -> Nothing("Не удалось открыть файл")
            pages != null -> PdfPane(item, file, pages, repo, finding, contents)
            content != null -> Words(item, content, finding, contents, style)
            else -> Nothing("Загрузка…")
        }
    }
    if (styling) StyleSheet(style) { styling = false }
}

@Composable
private fun FindBar(finding: Finding, typing: Boolean) {
    val keys = LocalFocusManager.current
    val focus = remember { FocusRequester() }
    // A search that came with the document is there to be read, not typed.
    LaunchedEffect(Unit) { if (typing && finding.text.isEmpty()) focus.requestFocus() }
    BackHandler { finding.query = null }
    OutlinedTextField(
        value = finding.query.orEmpty(),
        onValueChange = { finding.query = it },
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp).focusRequester(focus),
        placeholder = { Text("Слово или фраза") },
        leadingIcon = { Icon(Icons.Filled.Search, null) },
        trailingIcon = { IconButton(onClick = { finding.query = null }) { Icon(Icons.Filled.Close, "Закрыть поиск") } },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { keys.clearFocus() }),
        singleLine = true,
    )
    Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        val count = finding.count
        val found = when {
            finding.text.isEmpty() -> ""
            count == null -> finding.status.ifEmpty { "Поиск…" }
            count == 0 -> "Ничего не найдено"
            else -> "${finding.current + 1} из $count"
        }
        Text(found, Modifier.weight(1f))
        val several = (count ?: 0) > 1 && finding.text.isNotEmpty()
        IconButton(onClick = { keys.clearFocus(); finding.step(-1) }, enabled = several) { Icon(Icons.Filled.KeyboardArrowUp, "Предыдущее") }
        IconButton(onClick = { keys.clearFocus(); finding.step(1) }, enabled = several) { Icon(Icons.Filled.KeyboardArrowDown, "Следующее") }
    }
}

val FOUND = Color(0x66FFD200)
val FOUND_CURRENT = Color(0xB3FF7A00)

private val HEADING_SPACE = 24.dp

@Composable
private fun Words(item: MediaItem, book: Book, finding: Finding, contents: Contents, style: ReadingStyle) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val text = book.text
    val prose = remember { DocumentReader.isProse(item.name) || DocumentReader.isProse(item.path) }
    // Whole paragraphs where they are read, unless one is as long as a chapter.
    val pieces = remember(text) { paragraphs(text, if (prose) 4000 else 600) }
    val state = remember { LazyListState() }
    // Every size and font breaks the lines in its own way.
    val layouts = remember(style.size, style.serif) { HashMap<Int, TextLayoutResult>() }
    val headingSpace = with(LocalDensity.current) { HEADING_SPACE.roundToPx() }
    /** The first letter on the screen; null until the last place is found again. */
    var top by remember { mutableStateOf<Int?>(null) }
    fun pieceAt(place: Int) = pieces.binarySearchBy(place) { it.first }.let { if (it < 0) -it - 2 else it }.coerceAtLeast(0)
    val headings = remember(book) { book.headings.associate { pieceAt(it.place) to it.level } }
    fun space(piece: Int) = if (piece in headings && piece > 0) headingSpace else 0

    /** Brings the line with this letter to the top, or a quarter of the screen below it. */
    suspend fun show(letter: Int, lower: Boolean = false) {
        if (pieces.isEmpty()) return
        val piece = pieceAt(letter)
        // How the paragraph is broken into lines is known only once it is there.
        state.scrollToItem(piece)
        val layout = withTimeoutOrNull(1000) {
            while (layouts[piece] == null) withFrameNanos { }
            layouts[piece]
        }
        val inside = (letter - pieces[piece].first).coerceIn(0, pieces[piece].second - pieces[piece].first)
        val line = if (layout == null || inside == 0) 0 else space(piece) + layout.getLineTop(layout.getLineForOffset(inside)).toInt()
        state.scrollToItem(piece, line - if (lower) state.layoutInfo.viewportSize.height / 4 else 0)
    }

    /** Set in another size, the text goes on from the same letter. */
    LaunchedEffect(style.size, style.serif) {
        val letter = top ?: loadLetter(context, item, text)
        show(letter)
        top = letter
        // The letter stays the same until the reader moves on, or every new size would shift it to the start of a line.
        snapshotFlow { state.firstVisibleItemIndex to state.firstVisibleItemScrollOffset }.drop(1).collect { (index, offset) ->
            val inside = (offset - space(index)).toFloat()
            // The line that is mostly to be seen, or going back and forth would creep upwards.
            val before = layouts[index]?.takeIf { inside > 0 }?.let { it.getLineStart(it.getLineForVerticalPosition(inside + 1)) } ?: 0
            top = (pieces.getOrNull(index)?.first ?: 0) + before
        }
    }
    LifecycleStartEffect(Unit) {
        onStopOrDispose { top?.let { savePlace(context, item, "c$it") } }
    }
    val chapter by remember(book) {
        derivedStateOf {
            val here = pieces.getOrNull(state.firstVisibleItemIndex)?.second ?: 0
            book.chapters.indexOfLast { it.place < here }
        }
    }
    val percent by remember(book) {
        derivedStateOf {
            val here = pieces.getOrNull(state.firstVisibleItemIndex)?.first ?: 0
            if (!state.canScrollForward) 100 else (here * 100L / text.length.coerceAtLeast(1)).toInt()
        }
    }
    LaunchedEffect(book) { contents.chapters = book.chapters }
    LaunchedEffect(percent, chapter) {
        // A note that fits on the screen has nothing to count.
        val counted = "$percent %".takeIf { state.canScrollForward || state.canScrollBackward }
        contents.progress = listOfNotNull(counted, book.chapters.getOrNull(chapter)?.title).joinToString(" · ")
    }
    ContentsSheet(contents, chapter, { null }) { scope.launch { show(it.place) } }
    LightBars(style.paper)
    var found by remember { mutableStateOf(emptyList<IntRange>()) }
    LaunchedEffect(finding.text) {
        finding.count = null
        found = emptyList()
        if (finding.text.isEmpty()) return@LaunchedEffect
        delay(200)
        val all = withContext(Dispatchers.Default) { occurrences(text, finding.text) }
        // Goes on from where one is reading.
        val here = pieces.getOrNull(state.firstVisibleItemIndex)?.first ?: 0
        found = all
        finding.current = all.indexOfFirst { it.first >= here }.coerceAtLeast(0)
        finding.count = all.size
    }
    val current = found.getOrNull(finding.current)
    LaunchedEffect(current) {
        if (current == null) return@LaunchedEffect
        show(current.first, lower = true)
    }
    SelectionContainer {
        LazyColumn(Modifier.fillMaxSize().background(style.paper.back), state, contentPadding = PaddingValues(20.dp, 16.dp, 20.dp, 64.dp)) {
            itemsIndexed(pieces) { index, (start, end) ->
                val marks = remember(found, start) {
                    val first = found.binarySearchBy(start) { it.last }.let { if (it < 0) -it - 1 else it }
                    found.subList(first, found.size).takeWhile { it.first < end }
                }
                val shown = remember(marks, current, start) {
                    AnnotatedString(
                        text.substring(start, end),
                        marks.map {
                            val color = if (it == current) FOUND_CURRENT else FOUND
                            AnnotatedString.Range(SpanStyle(background = color), (it.first - start).coerceAtLeast(0), (it.last + 1 - start).coerceAtMost(end - start))
                        },
                    )
                }
                val level = headings[index]
                val size = if (level == null) style.size.toFloat() else style.size * (1.5f - 0.1f * level.coerceAtMost(4))
                // Long paragraphs are cut into pieces, which must not look like paragraphs.
                val last = end >= text.length || text[end] == '\n'
                Text(
                    shown,
                    Modifier.fillMaxWidth().padding(top = if (level != null && index > 0) HEADING_SPACE else 0.dp, bottom = if (prose && last) 8.dp else 0.dp),
                    color = style.paper.ink,
                    fontSize = size.sp,
                    lineHeight = (size * 1.45f).sp,
                    fontFamily = style.font,
                    fontWeight = if (level != null) FontWeight.Bold else null,
                    onTextLayout = { layouts[index] = it },
                )
            }
        }
    }
}

/** Dark buttons of the system on light paper. */
@Composable
private fun LightBars(paper: Paper) {
    val window = LocalContext.current.activity()?.window ?: return
    DisposableEffect(paper) {
        val bars = WindowCompat.getInsetsController(window, window.decorView)
        bars.isAppearanceLightNavigationBars = paper != Paper.Dark
        onDispose { bars.isAppearanceLightNavigationBars = false }
    }
}

/** The number of matches on every page. */
suspend fun matchesByPage(repo: MediaRepository, item: MediaItem, finding: Finding, known: List<String>?): Pair<List<String>, List<Int>>? = try {
    val pages = known ?: repo.documentPages(item) { index, count -> withContext(Dispatchers.Main) { finding.status = "Чтение: ${index + 1} из $count" } }
    pages to withContext(Dispatchers.Default) { pages.map { occurrences(it, finding.text).size } }
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    null
}
