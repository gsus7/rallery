package com.winegrower.rallery.ui.screens

import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.RectF
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.winegrower.rallery.core.MediaItem
import com.winegrower.rallery.core.thumbRequest
import com.winegrower.rallery.map.City
import com.winegrower.rallery.map.Layer
import com.winegrower.rallery.map.TileKey
import com.winegrower.rallery.map.WorldMap
import com.winegrower.rallery.map.kilometres
import com.winegrower.rallery.map.mercatorX
import com.winegrower.rallery.map.mercatorY
import com.winegrower.rallery.ui.AppViewModel
import com.winegrower.rallery.ui.Screen
import com.winegrower.rallery.ui.theme.Palette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.floor
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.roundToInt

private const val MIN_ZOOM = 1.0
private const val MAX_ZOOM = 13.0
private const val MARKER_DP = 54

private val WATER = Color(0xFF0E1822)
private val LAND = Color(0xFF26303B)
private val RIVER = Color(0xFF1D3A52)
private val ROAD = Color(0xFF4A4238)
private val BORDER = Color(0xFF8A7560)
private val REGION = Color(0xFF3D4753)

private class Point(val item: MediaItem, val x: Double, val y: Double)

private class Cluster(val points: List<Point>) {
    val x = points.sumOf { it.x } / points.size
    val y = points.sumOf { it.y } / points.size
    val cover = points.maxBy { it.item.taken }.item
}

/** The visible part of the world: its middle in 0..1 and the zoom, where the world is 256 dp × 2^zoom wide. */
private class MapState(x: Double, y: Double, zoom: Double) {
    var x by mutableDoubleStateOf(x)
        private set
    var y by mutableDoubleStateOf(y)
        private set
    var zoom by mutableDoubleStateOf(zoom)
        private set
    var size by mutableStateOf(IntSize.Zero)
    var density = 1f
    val world: Double get() = 256 * density * 2.0.pow(zoom)

    fun show(x: Double, y: Double, zoom: Double) {
        this.zoom = zoom.coerceIn(MIN_ZOOM, MAX_ZOOM)
        this.x = x.coerceIn(0.0, 1.0)
        this.y = y.coerceIn(0.0, 1.0)
    }

    /** The place under [centre] stays under it. */
    fun move(centre: Offset, pan: Offset, factor: Float) {
        val dx = centre.x - size.width / 2.0
        val dy = centre.y - size.height / 2.0
        val atX = x + (dx - pan.x) / world
        val atY = y + (dy - pan.y) / world
        val next = (zoom + log2(factor.toDouble())).coerceIn(MIN_ZOOM, MAX_ZOOM)
        val scale = 256 * density * 2.0.pow(next)
        show(atX - dx / scale, atY - dy / scale, next)
    }

    fun zoomBy(steps: Double) = show(x, y, zoom + steps)
    fun screenX(at: Double) = ((at - x) * world + size.width / 2.0).toFloat()
    fun screenY(at: Double) = ((at - y) * world + size.height / 2.0).toFloat()

    fun sees(px: Double, py: Double, margin: Float = 0f): Boolean =
        screenX(px) in -margin..size.width + margin && screenY(py) in -margin..size.height + margin

    fun visibleTiles(): List<TileKey> {
        if (size == IntSize.Zero) return emptyList()
        val level = zoom.roundToInt()
        val n = 1 shl level
        val halfX = size.width / 2.0 / world
        val halfY = size.height / 2.0 / world
        fun range(from: Double, to: Double) = floor(from * n).toInt().coerceIn(0, n - 1)..floor(to * n).toInt().coerceIn(0, n - 1)
        return range(y - halfY, y + halfY).flatMap { ty -> range(x - halfX, x + halfX).map { TileKey(level, it, ty) } }
    }

    companion object {
        val Saver = listSaver<MapState?, Double>(
            save = { if (it == null) emptyList() else listOf(it.x, it.y, it.zoom) },
            restore = { MapState(it[0], it[1], it[2]) },
        )
    }
}

/** Photos that would cover each other on the screen become one marker. */
private fun cluster(points: List<Point>, level: Int): List<Cluster> {
    val cells = 4 * 2.0.pow(level)
    val rough = points.groupBy { floor(it.x * cells).toLong() to floor(it.y * cells).toLong() }
        .map { (cell, list) -> cell to Cluster(list) }.sortedByDescending { it.second.points.size }
    // Neighbouring cells may still hold one group of photos cut in two.
    val done = LinkedHashMap<Pair<Long, Long>, Cluster>()
    for ((cell, group) in rough) {
        val near = (-1L..1L).flatMap { dx -> (-1L..1L).map { dy -> cell.first + dx to cell.second + dy } }
            .firstOrNull { at -> done[at]?.let { maxOf(kotlin.math.abs(it.x - group.x), kotlin.math.abs(it.y - group.y)) * cells < 0.9 } == true }
        if (near != null) done[near] = Cluster(done.getValue(near).points + group.points) else done[cell] = group
    }
    return done.values.toList()
}

/** Shows as much of the library as fits, or the whole world when there is nothing to show. */
private fun startView(points: List<Point>, size: IntSize, density: Float, target: MediaItem?): MapState {
    points.find { it.item.id == target?.id }?.let { return MapState(it.x, it.y, 11.0) }
    if (points.isEmpty()) return MapState(0.6, 0.35, 2.0)
    val left = points.minOf { it.x }
    val right = points.maxOf { it.x }
    val top = points.minOf { it.y }
    val bottom = points.maxOf { it.y }
    val fit = minOf(
        size.width * 0.75 / density / 256 / (right - left).coerceAtLeast(1e-9),
        size.height * 0.55 / density / 256 / (bottom - top).coerceAtLeast(1e-9),
    )
    return MapState((left + right) / 2, (top + bottom) / 2, log2(fit).coerceIn(MIN_ZOOM, 10.0))
}

@Composable
fun MapScreen(vm: AppViewModel, target: MediaItem? = null) {
    val context = LocalContext.current
    val density = LocalDensity.current.density
    val focus = LocalFocusManager.current
    var world by remember { mutableStateOf<WorldMap?>(null) }
    LaunchedEffect(Unit) { world = withContext(Dispatchers.Default) { WorldMap.get(context) } }
    val points = remember(vm.photos, vm.videos) {
        val library = vm.photos + vm.videos
        // A hidden photo is shown on the map only when it was opened from there itself.
        val missing = target.takeIf { it != null && library.none { item -> item.id == it.id } }
        (library + listOfNotNull(missing)).mapNotNull { item ->
            val lat = item.lat ?: return@mapNotNull null
            val lon = item.lon ?: return@mapNotNull null
            Point(item, mercatorX(lon), mercatorY(lat))
        }
    }
    var size by remember { mutableStateOf(IntSize.Zero) }
    var saved by rememberSaveable(stateSaver = MapState.Saver) { mutableStateOf<MapState?>(null) }

    Box(Modifier.fillMaxSize().background(WATER).onSizeChanged { size = it }) {
        val map = world
        if (map == null || size == IntSize.Zero) {
            CircularProgressIndicator(Modifier.align(Alignment.Center))
            return@Box
        }
        val state = saved ?: startView(points, size, density, target).also { saved = it }
        state.density = density
        LaunchedEffect(size) { state.size = size }

        fun openPhotos(chosen: List<Point>, title: String) {
            vm.open(Screen.Place(title, chosen.sortedByDescending { it.item.taken }.map { it.item.id }))
        }

        Box(
            Modifier.fillMaxSize().clipToBounds()
                .pointerInput(state) { detectTransformGestures { centre, pan, zoom, _ -> state.move(centre, pan, zoom) } }
                .pointerInput(state) {
                    detectTapGestures(
                        onDoubleTap = { state.move(it, Offset.Zero, 2f) },
                        onTap = { focus.clearFocus() },
                    )
                },
        ) {
            MapCanvas(map, state)
            Markers(state, points, target?.id) { group ->
                openPhotos(group.points, map.cityAt(group.x, group.y)?.name ?: "Фото на карте")
            }
        }

        MapSearch(vm, map, points, Modifier.align(Alignment.TopCenter)) { city ->
            state.show(city.x, city.y, if (city.population > 500_000) 9.5 else 10.5)
        }
        Column(Modifier.align(Alignment.CenterEnd).padding(8.dp)) {
            FilledTonalIconButton(onClick = { state.zoomBy(1.0) }) { Icon(Icons.Filled.Add, "Приблизить") }
            FilledTonalIconButton(onClick = { state.zoomBy(-1.0) }) { Icon(Icons.Filled.Remove, "Отдалить") }
        }
        Column(Modifier.align(Alignment.BottomCenter).navigationBarsPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
            val visible by remember(state, points) { derivedStateOf { points.count { state.sees(it.x, it.y) } } }
            if (points.isEmpty()) {
                Text(
                    "У снимков нет отметок о месте. Их ставит камера, если в её настройках включена геометка.",
                    Modifier.padding(24.dp).background(Palette.card, RoundedCornerShape(12.dp)).padding(16.dp),
                )
            } else if (visible > 0) {
                Button(onClick = { openPhotos(points.filter { state.sees(it.x, it.y) }, "Фото на карте") }) {
                    Text("Показать всё на экране: $visible")
                }
            }
            Text("Natural Earth · GeoNames, CC BY 4.0", Modifier.background(WATER.copy(alpha = 0.8f)).padding(horizontal = 6.dp), color = Color.LightGray, style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
private fun MapSearch(vm: AppViewModel, map: WorldMap, points: List<Point>, modifier: Modifier, onPick: (City) -> Unit) {
    val focus = LocalFocusManager.current
    var text by rememberSaveable { mutableStateOf("") }
    var found by remember { mutableStateOf<List<Pair<City, Int>>>(emptyList()) }
    LaunchedEffect(text, points) {
        found = withContext(Dispatchers.Default) {
            map.find(text).map { city ->
                city to points.count { kilometres(it.x, it.y, city.x, city.y) < city.radiusKm + 10 }
            }.sortedByDescending { it.second > 0 }
        }
    }
    fun close() {
        text = ""
        focus.clearFocus()
    }
    Column(modifier.fillMaxWidth().background(Palette.background).statusBarsPadding()) {
        Row(Modifier.padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { vm.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Назад") }
            OutlinedTextField(
                text,
                { text = it },
                Modifier.weight(1f).padding(end = 8.dp),
                placeholder = { Text("Город") },
                singleLine = true,
                trailingIcon = { if (text.isNotEmpty()) IconButton(onClick = ::close) { Icon(Icons.Filled.Close, "Очистить") } },
            )
        }
        if (vm.query.isNotEmpty()) {
            Text("Только найденное по запросу «${vm.query}»", Modifier.padding(horizontal = 16.dp, vertical = 4.dp), color = Palette.sand)
        }
        if (text.isNotBlank()) {
            LazyColumn(Modifier.heightIn(max = 280.dp)) {
                items(found) { (city, count) ->
                    Column(Modifier.fillMaxWidth().clickable { onPick(city); close() }.padding(horizontal = 16.dp, vertical = 8.dp)) {
                        Text(city.name)
                        Text(
                            listOfNotNull(city.country.ifEmpty { null }, if (count > 0) "снимков рядом: $count" else null).joinToString(" · "),
                            color = if (count > 0) Palette.sand else Color.Gray,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun Markers(state: MapState, points: List<Point>, target: String?, onOpen: (Cluster) -> Unit) {
    val context = LocalContext.current
    val level by remember(state) { derivedStateOf { floor(state.zoom).toInt() } }
    var clusters by remember { mutableStateOf<List<Cluster>>(emptyList()) }
    LaunchedEffect(points, level) { clusters = withContext(Dispatchers.Default) { cluster(points, level) } }
    val half = with(LocalDensity.current) { MARKER_DP.dp.toPx() / 2 }
    val visible by remember(state) { derivedStateOf { clusters.filter { state.sees(it.x, it.y, half) } } }
    for (group in visible) {
        val chosen = group.points.find { it.item.id == target }?.item
        val cover = chosen ?: group.cover
        key(cover.id) {
            Box(
                Modifier
                    .offset { IntOffset((state.screenX(group.x) - half).roundToInt(), (state.screenY(group.y) - half).roundToInt()) }
                    .size(MARKER_DP.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Palette.card)
                    .border(if (chosen != null) 4.dp else 2.dp, if (chosen != null) Palette.sand else Palette.rust, RoundedCornerShape(12.dp))
                    .clickable { onOpen(group) },
            ) {
                AsyncImage(
                    remember(cover) { thumbRequest(context, cover) },
                    "Снимков здесь: ${group.points.size}",
                    Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                )
                if (group.points.size > 1) {
                    Text(
                        "${group.points.size}",
                        Modifier.align(Alignment.BottomEnd).background(Palette.rust, RoundedCornerShape(topStart = 8.dp)).padding(horizontal = 5.dp),
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
        }
    }
}

@Composable
private fun MapCanvas(map: WorldMap, state: MapState) {
    // A missing key is still being drawn, a null means open sea.
    val tiles = remember(map) { mutableStateMapOf<TileKey, ImageBitmap?>() }
    val wanted by remember(state) { derivedStateOf { state.visibleTiles() } }
    LaunchedEffect(wanted) {
        val base = TileKey(0, 0, 0)
        for (key in listOf(base) + wanted) {
            if (key !in tiles) tiles[key] = withContext(Dispatchers.Default) { render(map, key, state.density) }
        }
        if (tiles.size > 60) (tiles.keys - wanted.toSet() - base).forEach { tiles.remove(it) }
    }
    val labels = remember(map) { Labels(map) }
    Canvas(Modifier.fillMaxSize()) {
        for (key in wanted) drawTile(state, key, tiles)
        labels.draw(this, state)
    }
}

/** Until the tile itself is ready, the matching part of a rougher one is stretched over its place. */
private fun DrawScope.drawTile(state: MapState, key: TileKey, tiles: Map<TileKey, ImageBitmap?>) {
    var shift = 0
    while (shift < key.level && TileKey(key.level - shift, key.x shr shift, key.y shr shift) !in tiles) shift++
    val image = tiles[TileKey(key.level - shift, key.x shr shift, key.y shr shift)] ?: return
    val part = 1 shl shift
    val side = image.width / part
    if (side == 0) return
    val n = (1 shl key.level).toDouble()
    // Whole pixels, so that neighbours meet without a gap.
    val left = state.screenX(key.x / n).roundToInt()
    val top = state.screenY(key.y / n).roundToInt()
    drawImage(
        image,
        srcOffset = IntOffset((key.x and (part - 1)) * side, (key.y and (part - 1)) * side),
        srcSize = IntSize(side, side),
        dstOffset = IntOffset(left, top),
        dstSize = IntSize(state.screenX((key.x + 1) / n).roundToInt() - left, state.screenY((key.y + 1) / n).roundToInt() - top),
    )
}

/** Drawing the outlines on every frame is too slow for smooth movement, so it is done once per tile. */
private fun render(map: WorldMap, key: TileKey, density: Float): ImageBitmap? {
    val source = if (key.level < 2) 0 else if (key.level < 5) 3 else if (key.level < 8) 6 else 9
    val side = (256 * density).roundToInt()
    val shift = key.level - source
    val scale = side * 2f.pow(shift) / WorldMap.EXTENT
    val tile = map.tile(TileKey(source, key.x shr shift, key.y shr shift)) ?: return null
    val bitmap = Bitmap.createBitmap(side, side, Bitmap.Config.RGB_565)
    val canvas = android.graphics.Canvas(bitmap)
    canvas.drawColor(WATER.toArgb())
    val part = (1 shl shift) - 1
    canvas.translate(-(key.x and part) * side.toFloat(), -(key.y and part) * side.toFloat())
    canvas.scale(scale, scale)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND }
    for (layer in Layer.entries) {
        val (color, width) = when (layer) {
            Layer.LAND -> LAND to 0f
            Layer.LAKE -> WATER to 0f
            Layer.RIVER -> RIVER to 1f
            Layer.ROAD -> if (key.level < 6) continue else ROAD to 1.2f
            Layer.BORDER -> BORDER to 1f
            Layer.REGION -> REGION to 0.8f
        }
        paint.color = color.toArgb()
        paint.style = if (layer.filled) Paint.Style.FILL else Paint.Style.STROKE
        paint.strokeWidth = width * density / scale
        tile.paths[layer]?.let { canvas.drawPath(it, paint) }
    }
    return bitmap.asImageBitmap()
}

/** Names of countries and towns; the more important one wins where two would overlap. */
private class Labels(private val map: WorldMap) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val taken = ArrayList<RectF>()

    fun draw(scope: DrawScope, state: MapState) = with(scope) {
        taken.clear()
        val zoom = state.zoom
        drawIntoCanvas { canvas ->
            val native = canvas.nativeCanvas
            fun put(text: String, x: Float, y: Float, size: Float, color: Int, dot: Boolean) {
                paint.textSize = size.dp.toPx()
                val width = paint.measureText(text)
                val left = if (dot) x + 5.dp.toPx() else x - width / 2
                val gap = 6.dp.toPx()
                val box = RectF(left - gap, y - paint.textSize - gap / 2, left + width + gap, y + gap / 2)
                if (taken.any { RectF.intersects(it, box) }) return
                taken.add(box)
                val base = y + paint.textSize * 0.35f
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 3.dp.toPx()
                paint.color = 0xFF10141A.toInt()
                native.drawText(text, left, base, paint)
                paint.style = Paint.Style.FILL
                paint.color = color
                native.drawText(text, left, base, paint)
                if (dot) native.drawCircle(x, y, 2.dp.toPx(), paint)
            }
            if (zoom < 6.5) {
                for (country in map.countries) {
                    if (zoom + 1 >= country.minZoom && state.sees(country.x, country.y)) {
                        put(country.name, state.screenX(country.x), state.screenY(country.y), 13f, 0xFFE8C39E.toInt(), dot = false)
                    }
                }
            }
            if (zoom >= 2.5) {
                val smallest = 10.0.pow(6.9 - 0.5 * (zoom - 1))
                for (city in map.cities) {
                    if (zoom < 10 && city.population < smallest || taken.size >= 60) break
                    if (!state.sees(city.x, city.y)) continue
                    val size = if (city.population > 1_000_000) 14f else if (city.population > 100_000) 12.5f else 11f
                    put(city.name, state.screenX(city.x), state.screenY(city.y), size, 0xFFD5DCE4.toInt(), dot = true)
                }
            }
        }
    }
}
