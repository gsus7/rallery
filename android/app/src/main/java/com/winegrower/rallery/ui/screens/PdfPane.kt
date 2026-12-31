package com.winegrower.rallery.ui.screens

import android.graphics.Bitmap
import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.splineBasedDecay
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.lifecycle.compose.LifecycleStartEffect
import com.winegrower.rallery.core.MediaItem
import com.winegrower.rallery.core.MediaRepository
import com.winegrower.rallery.docs.Area
import com.winegrower.rallery.docs.PdfPages
import com.winegrower.rallery.docs.PdfText
import com.winegrower.rallery.ui.theme.Palette
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

private const val MAX_SCALE = 8f
private const val DOUBLE_TAP_SCALE = 2.5f
private const val A4 = 0.707f
private val MARGIN = 8.dp

/**
 * How the pages are magnified. The list is laid out in a window [scale] times lower and then magnified as a whole:
 * this way only the pages on the screen are kept. [x] is where the left edge of the pages is.
 */
private class Zoom(val list: LazyListState) {
    var scale by mutableFloatStateOf(1f)
        private set
    var x by mutableFloatStateOf(0f)
        private set
    var window by mutableStateOf(Size.Zero)
    // The list moves by whole pixels; what is left over must not be lost.
    private var rest = 0f

    fun moveTo(left: Float) {
        x = left.coerceIn(window.width * (1 - scale), 0f)
    }

    /** Scales so that what is under [focus] stays there, then moves it by [pan]. */
    fun transform(newScale: Float, focus: Offset, pan: Offset = Offset.Zero) {
        val target = newScale.coerceIn(1f, MAX_SCALE)
        val inside = (focus.x - x) / scale
        val down = focus.y / scale - (focus.y + pan.y) / target + rest
        scale = target
        moveTo(focus.x + pan.x - inside * target)
        val whole = down.toInt()
        rest = down - whole
        if (whole != 0) list.requestScrollToItem(list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset + whole)
    }
}

/** A part of a page drawn as sharp as the screen allows. */
private class Detail(val area: Area, val picture: ImageBitmap)

/** What is known about the pages so far. */
private class Sheets {
    /** Width divided by height. */
    val shapes = mutableStateMapOf<Int, Float>()
    val details = mutableStateMapOf<Int, Detail>()
    /** Matches on a page: for each, the areas it takes. */
    val marks = mutableStateMapOf<Int, List<List<Area>>>()
    /** The number of the first match on every page. */
    var starts by mutableStateOf(IntArray(0))
    fun isCurrent(page: Int, match: Int, current: Int) = page < starts.size && starts[page] + match == current
    fun shape(index: Int) = shapes[index] ?: shapes.values.firstOrNull() ?: A4
}

@Composable
fun PdfPane(item: MediaItem, file: File, pages: PdfPages, repo: MediaRepository, finding: Finding, contents: Contents) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val place = remember { loadPlace(context, item, pages.count) }
    val list = rememberLazyListState(place.first, place.second)
    val zoom = remember(list) { Zoom(list) }
    val sheets = remember { Sheets() }
    val margin = with(LocalDensity.current) { MARGIN.toPx() }
    var choosing by remember { mutableStateOf(false) }
    LifecycleStartEffect(Unit) {
        onStopOrDispose { savePlace(context, item, "${list.firstVisibleItemIndex} ${list.firstVisibleItemScrollOffset}") }
    }
    // The page that takes the middle of the screen.
    val current by remember {
        derivedStateOf {
            val info = list.layoutInfo
            val middle = (info.viewportStartOffset + info.viewportEndOffset) / 2
            (info.visibleItemsInfo.lastOrNull { it.offset <= middle }?.index ?: list.firstVisibleItemIndex).coerceAtMost(pages.count - 1) + 1
        }
    }
    LaunchedEffect(Unit) {
        contents.chapters = withContext(Dispatchers.IO) {
            try {
                PdfText(context, file).use { it.chapters() }
            } catch (e: Throwable) {
                emptyList()
            }
        }.filter { it.place < pages.count }
    }
    ContentsSheet(contents, contents.chapters.indexOfLast { it.place < current }, { "${it.place + 1}" }) { scope.launch { list.scrollToItem(it.place) } }
    LaunchedEffect(Unit) { sharpen(zoom, sheets, pages, margin) }
    Matches(item, file, pages.count, repo, finding, zoom, sheets, margin)

    Box(Modifier.fillMaxSize().clipToBounds().onSizeChanged { zoom.window = it.toSize(); zoom.moveTo(zoom.x) }.zooming(zoom, scope)) {
        LazyColumn(
            Modifier.layout { measurable, limits ->
                val height = ceil(limits.maxHeight / zoom.scale).toInt()
                val content = measurable.measure(Constraints.fixed(limits.maxWidth, height))
                layout(limits.maxWidth, limits.maxHeight) {
                    content.placeWithLayer(0, 0) {
                        transformOrigin = TransformOrigin(0f, 0f)
                        scaleX = zoom.scale
                        scaleY = zoom.scale
                        translationX = zoom.x
                    }
                }
            },
            list,
            contentPadding = PaddingValues(bottom = 72.dp),
        ) {
            items(pages.count) { index -> Page(index, pages, zoom, sheets, finding) }
        }
        if (pages.count > 1) {
            Text(
                "$current из ${pages.count}",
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
            confirmButton = { TextButton(onClick = { choosing = false; scope.launch { list.scrollToItem(page - 1) } }) { Text("Перейти") } },
            dismissButton = { TextButton(onClick = { choosing = false }) { Text("Отмена") } },
            title = { Text("Страница $page из ${pages.count}") },
            text = {
                Slider(
                    page.toFloat(),
                    { page = it.roundToInt() },
                    Modifier.semantics { contentDescription = "Номер страницы" },
                    valueRange = 1f..pages.count.toFloat(),
                )
            },
        )
    }
}

@Composable
private fun Page(index: Int, pages: PdfPages, zoom: Zoom, sheets: Sheets, finding: Finding) {
    var whole by remember { mutableStateOf<ImageBitmap?>(null) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(index) {
        val width = snapshotFlow { zoom.window.width }.first { it > 0 }
        val drawn: Bitmap? = pages.draw(index, width.toInt().coerceIn(720, 1600))
        if (drawn != null) {
            sheets.shapes[index] = drawn.width / drawn.height.toFloat()
            whole = drawn.asImageBitmap()
        } else {
            failed = true
        }
    }
    DisposableEffect(index) { onDispose { sheets.details.remove(index) } }
    Box(
        Modifier
            .fillMaxWidth()
            .padding(MARGIN)
            // Keeps the room of a usual page, so that pages do not jump while they are drawn.
            .aspectRatio(sheets.shape(index))
            .background(Color.White.copy(alpha = 0.06f))
            .semantics { contentDescription = "Страница ${index + 1}" }
            .drawBehind {
                whole?.let { put(it, PdfPages.WHOLE) }
                sheets.details[index]?.let { put(it.picture, it.area) }
                sheets.marks[index]?.forEachIndexed { n, areas ->
                    val color = if (sheets.isCurrent(index, n, finding.current)) FOUND_CURRENT else FOUND
                    for (a in areas) {
                        drawRect(
                            color.copy(alpha = 0.4f),
                            Offset(a.left * size.width, a.top * size.height),
                            Size((a.right - a.left) * size.width, (a.bottom - a.top) * size.height),
                        )
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        if (failed) Text("Не удалось показать страницу")
    }
}

private fun DrawScope.put(picture: ImageBitmap, area: Area) = withTransform({
    translate(area.left * size.width, area.top * size.height)
    scale((area.right - area.left) * size.width / picture.width, (area.bottom - area.top) * size.height / picture.height, Offset.Zero)
}) { drawImage(picture) }

/** Once the pages stand still, draws the visible parts again if the magnified ones look blurred. */
private suspend fun sharpen(zoom: Zoom, sheets: Sheets, pages: PdfPages, margin: Float) {
    snapshotFlow { listOf(zoom.scale, zoom.x, zoom.window, zoom.list.firstVisibleItemIndex, zoom.list.firstVisibleItemScrollOffset, sheets.shapes.size) }
        .collectLatest {
            delay(120)
            val scale = zoom.scale
            val width = zoom.window.width - 2 * margin
            if (width * scale <= zoom.window.width.coerceIn(720f, 1600f) * 1.1f) {
                sheets.details.clear()
                return@collectLatest
            }
            val left = -zoom.x / scale - margin
            for (page in zoom.list.layoutInfo.visibleItemsInfo) {
                val height = page.size - 2 * margin
                val top = page.offset + margin
                val area = Area(
                    (left / width).coerceIn(0f, 1f),
                    (-top / height).coerceIn(0f, 1f),
                    ((left + zoom.window.width / scale) / width).coerceIn(0f, 1f),
                    ((zoom.window.height / scale - top) / height).coerceIn(0f, 1f),
                )
                if (area.right <= area.left || area.bottom <= area.top) continue
                pages.draw(page.index, (width * scale).roundToInt(), area)?.let { sheets.details[page.index] = Detail(area, it.asImageBitmap()) }
            }
        }
}

/** Two fingers magnify, a double tap does it at once; one finger moves magnified pages sideways, the list itself up and down. */
private fun Modifier.zooming(zoom: Zoom, scope: CoroutineScope): Modifier {
    var fling: Job? = null
    return pointerInput(zoom) {
        detectTapGestures(
            onDoubleTap = { tap ->
                val target = if (zoom.scale > 1f) 1f else DOUBLE_TAP_SCALE
                scope.launch { animate(zoom.scale, target) { value, _ -> zoom.transform(value, tap) } }
            },
        )
    }.pointerInput(zoom) {
        val slowing = splineBasedDecay<Float>(this)
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            fling?.cancel()
            var several = false
            var travelled = Offset.Zero
            var sideways: Boolean? = null
            val speed = VelocityTracker()
            do {
                // Before the list gets it: the list would take two fingers for scrolling.
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val pan = event.calculatePan()
                if (event.changes.count { it.pressed } > 1) several = true
                if (several) {
                    val centre = event.calculateCentroid(useCurrent = false)
                    if (centre.isSpecified) zoom.transform(zoom.scale * event.calculateZoom(), centre, pan)
                    event.changes.forEach { it.consume() }
                } else if (zoom.scale > 1f) {
                    travelled += pan
                    event.changes.firstOrNull()?.let { speed.addPosition(it.uptimeMillis, it.position) }
                    if (sideways == null && travelled.getDistance() > viewConfiguration.touchSlop) {
                        // Reading down a column, one does not want it to sway.
                        sideways = abs(travelled.x) > abs(travelled.y) * 0.6f
                    }
                    if (sideways == true) zoom.moveTo(zoom.x + pan.x)
                }
            } while (event.changes.any { it.pressed })
            if (!several && sideways == true) {
                val velocity = speed.calculateVelocity().x
                fling = scope.launch { AnimationState(zoom.x, velocity).animateDecay(slowing) { zoom.moveTo(value) } }
            }
        }
    }
}

/** Finds the matches, marks them on the pages in sight and brings the current one into view. */
@Composable
private fun Matches(item: MediaItem, file: File, pageCount: Int, repo: MediaRepository, finding: Finding, zoom: Zoom, sheets: Sheets, margin: Float) {
    val context = LocalContext.current
    val reader = remember { MarkReader { PdfText(context, file) } }
    DisposableEffect(Unit) { onDispose { reader.close() } }
    var texts by remember { mutableStateOf<List<String>?>(null) }
    var counts by remember { mutableStateOf(emptyList<Int>()) }
    LaunchedEffect(finding.text) {
        finding.count = null
        counts = emptyList()
        sheets.marks.clear()
        sheets.starts = IntArray(0)
        if (finding.text.isEmpty()) return@LaunchedEffect
        delay(250)
        val found = matchesByPage(repo, item, finding, texts)
        texts = found?.first
        val numbers = found?.second.orEmpty().take(pageCount)
        sheets.starts = numbers.runningFold(0, Int::plus).toIntArray()
        finding.current = sheets.starts.getOrElse(zoom.list.firstVisibleItemIndex) { 0 }.let { if (it >= numbers.sum()) 0 else it }
        counts = numbers
        finding.count = numbers.sum()
    }
    // Marks for the pages in sight.
    LaunchedEffect(counts) {
        if (counts.isEmpty()) return@LaunchedEffect
        snapshotFlow { zoom.list.layoutInfo.visibleItemsInfo.map { it.index } }.collect { visible ->
            for (index in visible) if (counts.getOrElse(index) { 0 } > 0 && index !in sheets.marks) sheets.marks[index] = reader.find(index, finding.text)
        }
    }
    LaunchedEffect(counts, finding.current) {
        val page = counts.indices.lastOrNull { sheets.starts[it] <= finding.current && counts[it] > 0 } ?: return@LaunchedEffect
        val window = zoom.window
        val area = reader.find(page, finding.text).getOrNull(finding.current - sheets.starts[page])?.firstOrNull()
        if (area == null) {
            // A scan: only the page is known.
            zoom.list.scrollToItem(page)
            return@LaunchedEffect
        }
        // The shape of a page that was not drawn yet is only a guess, so it is put right afterwards.
        suspend fun show() {
            val height = (window.width - 2 * margin) / sheets.shape(page)
            zoom.list.scrollToItem(page, (margin + area.top * height - window.height / zoom.scale / 3).roundToInt())
        }
        zoom.moveTo(window.width / 2 - zoom.scale * (margin + (area.left + area.right) / 2 * (window.width - 2 * margin)))
        val known = page in sheets.shapes
        show()
        if (!known && withTimeoutOrNull(3000) { snapshotFlow { page in sheets.shapes }.first { it } } == true) show()
    }
}

/** Opens the document for reading only when something was found in it. */
private class MarkReader(private val open: () -> PdfText) {
    private val mutex = Mutex()
    private var text: PdfText? = null
    private var closed = false
    private var last: Triple<Int, String, List<List<Area>>>? = null

    suspend fun find(page: Int, query: String): List<List<Area>> = withContext(Dispatchers.IO) {
        mutex.withLock {
            last?.let { (index, words, areas) -> if (index == page && words == query) return@withLock areas }
            if (closed) return@withLock emptyList()
            val areas = try {
                (text ?: open().also { text = it }).page(page).find(query)
            } catch (e: Throwable) {
                emptyList()
            }
            last = Triple(page, query, areas)
            areas
        }
    }

    fun close() {
        CoroutineScope(Dispatchers.IO).launch {
            mutex.withLock {
                text?.close()
                closed = true
            }
        }
    }
}
