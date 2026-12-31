package com.winegrower.rallery.ui.screens

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import com.winegrower.rallery.core.MediaItem
import com.winegrower.rallery.docs.DocumentReader
import com.winegrower.rallery.ui.MediaActions
import com.winegrower.rallery.ui.theme.Palette
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Where the reader stopped: a page with an offset, or for text the share of it above the screen. */
private fun places(context: Context) = context.getSharedPreferences("document_places", Context.MODE_PRIVATE)

private fun savePlace(context: Context, item: MediaItem, place: String) {
    val prefs = places(context)
    prefs.edit().apply { if (prefs.all.size > 500) clear() }.putString(item.placeKey(), place).apply()
}

private fun MediaItem.placeKey() = "$path:$size"

@Composable
fun DocumentScreen(item: MediaItem, onBack: () -> Unit, onTrash: (() -> Unit)? = null) {
    val context = LocalContext.current
    val file = remember(item.path) { File(item.path) }
    val isPdf = item.path.endsWith(".pdf", true) || item.name.endsWith(".pdf", true)
    // Null while it is being read.
    var pages by remember { mutableStateOf<Int?>(null) }
    var text by remember { mutableStateOf<String?>(null) }
    var menu by remember { mutableStateOf(false) }
    LaunchedEffect(item.path) {
        withContext(Dispatchers.IO) {
            if (isPdf) pages = runCatching { DocumentReader.pdfPageCount(file) }.getOrDefault(0)
            else text = DocumentReader.readText(file)
        }
    }
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Назад") }
            Text(item.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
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
        val count = pages
        val content = text
        when {
            isPdf && count == 0 -> Nothing("Не удалось открыть файл")
            isPdf && count != null -> Pages(item, file, count)
            !isPdf && content != null -> Words(item, content)
            else -> Nothing("Загрузка…")
        }
    }
}

@Composable
private fun Pages(item: MediaItem, file: File, count: Int) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val saved = remember { places(context).getString(item.placeKey(), null)?.split(' ')?.mapNotNull(String::toIntOrNull).orEmpty() }
    val state = rememberLazyListState((saved.getOrNull(0) ?: 0).coerceIn(0, count - 1), saved.getOrNull(1) ?: 0)
    var choosing by remember { mutableStateOf(false) }
    LifecycleStartEffect(Unit) {
        onStopOrDispose { savePlace(context, item, "${state.firstVisibleItemIndex} ${state.firstVisibleItemScrollOffset}") }
    }
    // The page that takes the middle of the screen.
    val current by remember {
        derivedStateOf {
            val info = state.layoutInfo
            val middle = (info.viewportStartOffset + info.viewportEndOffset) / 2
            (info.visibleItemsInfo.lastOrNull { it.offset <= middle }?.index ?: state.firstVisibleItemIndex) + 1
        }
    }
    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), state, contentPadding = PaddingValues(bottom = 72.dp)) {
            items(count) { index ->
                val page by produceState<Bitmap?>(null, index) {
                    value = withContext(Dispatchers.IO) { runCatching { DocumentReader.renderPdfPage(file, index, 1080) }.getOrNull() }
                }
                val shown = page
                val space = Modifier.fillMaxWidth().padding(8.dp)
                // Keeps the room of a usual page, so that pages do not jump while they are drawn.
                if (shown == null) Box(space.aspectRatio(0.707f).background(Color.White.copy(alpha = 0.06f)))
                else Image(shown.asImageBitmap(), "Страница ${index + 1}", space, contentScale = ContentScale.FillWidth)
            }
        }
        if (count > 1) {
            Text(
                "$current из $count",
                Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = 16.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(Palette.card.copy(alpha = 0.92f))
                    .clickable(onClickLabel = "Перейти к странице") { choosing = true }
                    .padding(horizontal = 18.dp, vertical = 10.dp),
            )
        }
    }
    if (choosing) {
        var page by remember { mutableIntStateOf(current) }
        AlertDialog(
            onDismissRequest = { choosing = false },
            confirmButton = { TextButton(onClick = { choosing = false; scope.launch { state.scrollToItem(page - 1) } }) { Text("Перейти") } },
            dismissButton = { TextButton(onClick = { choosing = false }) { Text("Отмена") } },
            title = { Text("Страница $page из $count") },
            text = {
                Slider(
                    page.toFloat(),
                    { page = it.roundToInt() },
                    Modifier.semantics { contentDescription = "Номер страницы" },
                    valueRange = 1f..count.toFloat(),
                )
            },
        )
    }
}

@Composable
private fun Words(item: MediaItem, text: String) {
    val context = LocalContext.current
    val state = rememberScrollState()
    var restored by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        val place = places(context).getString(item.placeKey(), null)?.toFloatOrNull() ?: 0f
        if (place > 0 && state.value == 0) {
            // How long the text is becomes known once it is laid out.
            val length = snapshotFlow { state.maxValue }.first { it != Int.MAX_VALUE }
            state.scrollTo((place * length).roundToInt())
        }
        restored = true
    }
    LifecycleStartEffect(Unit) {
        onStopOrDispose { if (restored && state.maxValue in 1 until Int.MAX_VALUE) savePlace(context, item, "${state.value / state.maxValue.toFloat()}") }
    }
    SelectionContainer {
        Text(text, Modifier.fillMaxSize().verticalScroll(state).padding(16.dp).navigationBarsPadding())
    }
}
