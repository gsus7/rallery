package com.winegrower.rallery.ui.screens

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import com.winegrower.rallery.core.MediaItem
import com.winegrower.rallery.core.MediaRepository
import com.winegrower.rallery.core.occurrences
import com.winegrower.rallery.core.paragraphs
import com.winegrower.rallery.docs.DocumentReader
import com.winegrower.rallery.docs.PdfPages
import com.winegrower.rallery.ui.MediaActions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

/** Where the reader stopped: a page or paragraph with an offset. */
private fun places(context: Context) = context.getSharedPreferences("document_places", Context.MODE_PRIVATE)

private fun MediaItem.placeKey() = "$path:$size"

/** Texts used to be kept as a share of the length, "0.53". */
fun loadPlace(context: Context, item: MediaItem, count: Int): Pair<Int, Int> {
    val saved = places(context).getString(item.placeKey(), null) ?: return 0 to 0
    val numbers = saved.split(' ').mapNotNull(String::toIntOrNull)
    val index = numbers.getOrNull(0) ?: ((saved.toFloatOrNull() ?: 0f) * count).toInt()
    return index.coerceIn(0, (count - 1).coerceAtLeast(0)) to (numbers.getOrNull(1) ?: 0)
}

fun savePlace(context: Context, item: MediaItem, index: Int, offset: Int) {
    val prefs = places(context)
    prefs.edit().apply { if (prefs.all.size > 500) clear() }.putString(item.placeKey(), "$index $offset").apply()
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
    var text by remember { mutableStateOf<String?>(null) }
    var menu by remember { mutableStateOf(false) }
    // Survives turning the phone.
    var searched by rememberSaveable { mutableStateOf(find) }
    val finding = remember { Finding(searched) }
    searched = finding.query
    LaunchedEffect(item.path) {
        withContext(Dispatchers.IO) {
            if (isPdf) runCatching { PdfPages.open(file) }.onSuccess { pdf = it }.onFailure { failed = true }
            else text = DocumentReader.readText(file)
        }
    }
    DisposableEffect(item.path) { onDispose { pdf?.close() } }
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        if (finding.query != null) {
            FindBar(finding, typing = find == null)
        } else {
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Назад") }
                Text(item.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                IconButton(onClick = { finding.query = "" }) { Icon(Icons.Filled.Search, "Найти в документе") }
                Box {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "Ещё") }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem({ Text("Поделиться") }, { menu = false; MediaActions.share(context, listOf(item)) })
                        DropdownMenuItem({ Text("Открыть через…") }, { menu = false; MediaActions.openWith(context, item) })
                        if (onTrash != null) DropdownMenuItem({ Text("В корзину") }, { menu = false; onTrash() })
                        text?.let { DropdownMenuItem({ Text("Печать") }, { menu = false; MediaActions.printText(context, item.name, it) }) }
                    }
                }
            }
        }
        val pages = pdf
        val content = text
        when {
            failed || pages?.count == 0 -> Nothing("Не удалось открыть файл")
            pages != null -> PdfPane(item, file, pages, repo, finding)
            content != null -> Words(item, content, finding)
            else -> Nothing("Загрузка…")
        }
    }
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

@Composable
private fun Words(item: MediaItem, text: String, finding: Finding) {
    val context = LocalContext.current
    val pieces = remember(text) { paragraphs(text) }
    val place = remember { loadPlace(context, item, pieces.size) }
    val state = rememberLazyListState(place.first, place.second)
    LifecycleStartEffect(Unit) {
        onStopOrDispose { savePlace(context, item, state.firstVisibleItemIndex, state.firstVisibleItemScrollOffset) }
    }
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
        val piece = pieces.binarySearchBy(current.first) { it.first }.let { if (it < 0) -it - 2 else it }.coerceAtLeast(0)
        state.scrollToItem(piece, -state.layoutInfo.viewportSize.height / 4)
    }
    SelectionContainer {
        LazyColumn(Modifier.fillMaxSize(), state, contentPadding = PaddingValues(16.dp, 16.dp, 16.dp, 64.dp)) {
            itemsIndexed(pieces) { _, (start, end) ->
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
                Text(shown, Modifier.fillMaxWidth())
            }
        }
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
