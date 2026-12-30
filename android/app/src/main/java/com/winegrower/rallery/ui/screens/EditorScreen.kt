package com.winegrower.rallery.ui.screens

import android.graphics.Bitmap
import android.graphics.RectF
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.winegrower.rallery.core.MediaItem
import com.winegrower.rallery.core.thumbRequest
import com.winegrower.rallery.editor.Adjustments
import com.winegrower.rallery.editor.BackdropFill
import com.winegrower.rallery.editor.BlurStyle
import com.winegrower.rallery.editor.CropRatio
import com.winegrower.rallery.editor.DrawTool
import com.winegrower.rallery.editor.EditorSession
import com.winegrower.rallery.editor.Layer
import com.winegrower.rallery.editor.LayerContent
import com.winegrower.rallery.editor.PhotoFilter
import com.winegrower.rallery.editor.Zoom
import com.winegrower.rallery.faces.findFaceBoxes
import com.winegrower.rallery.ui.AppViewModel
import com.winegrower.rallery.ui.CropBox
import com.winegrower.rallery.ui.EditorCanvas
import com.winegrower.rallery.ui.EditorMode
import com.winegrower.rallery.ui.drawDocument
import com.winegrower.rallery.ui.theme.Palette
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private val TABS = listOf("adjust" to "Коррекция", "filter" to "Фильтры", "crop" to "Обрезка", "erase" to "Убрать", "backdrop" to "Фон", "draw" to "Рисунок", "layers" to "Слои")

@Composable
fun EditorScreen(vm: AppViewModel, item: MediaItem) {
    if (item.kind == "video") VideoEditor(vm, item) else PhotoEditor(vm, remember(item.path) { vm.editorFor(item) })
}

@Composable
private fun PhotoEditor(vm: AppViewModel, session: EditorSession) {
    val scope = rememberCoroutineScope()
    var leaving by remember { mutableStateOf(false) }
    var picking by rememberSaveable { mutableStateOf(false) }
    var pickingBackdrop by rememberSaveable { mutableStateOf(false) }
    var sticking by rememberSaveable { mutableStateOf(false) }
    // The layer whose text is being changed, or NEW_LABEL.
    var labelled by rememberSaveable { mutableStateOf<Long?>(null) }
    val busy = session.saving || session.finding || session.erasing
    LaunchedEffect(session) { session.load() }
    fun close() {
        if (session.changed || session.marks.isNotEmpty()) leaving = true else vm.back()
    }
    // Leaving while saving would drop the copy half way.
    BackHandler { if (!busy) close() }

    fun add(path: String, kind: String) = scope.launch {
        try {
            session.addPicture(path, kind)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            vm.notify(e.message ?: "Не удалось открыть картинку")
        }
    }
    if (picking) {
        PicturePicker(vm, onClose = { picking = false }) { picking = false; add(it.path, "Картинка") }
        return
    }
    if (pickingBackdrop) {
        PicturePicker(vm, onClose = { pickingBackdrop = false }) {
            pickingBackdrop = false
            vm.setBackdrop(session) { session.backdropPicture(it.path) }
        }
        return
    }
    if (session.correcting) {
        CutOutScreen(vm, session.cutOut, onClose = { session.endCorrecting(false) }) { session.endCorrecting(true) }
        return
    }
    if (sticking) {
        StickerPicker(vm, onClose = { sticking = false }) { sticking = false; add(it.path, "Стикер") }
        return
    }

    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(enabled = !busy, onClick = ::close) { Text("Закрыть") }
            Box(Modifier.weight(1f))
            Tool(Icons.AutoMirrored.Filled.Undo, "Отменить", !busy && session.canUndo, session::undo)
            Tool(Icons.AutoMirrored.Filled.Redo, "Вернуть", !busy && session.canRedo, session::redo)
            TextButton(enabled = !busy && session.changed, onClick = { vm.saveEdit(session) }) {
                Text(if (session.saving) "Сохраняю…" else "Сохранить")
            }
        }
        if (session.photo == null) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                if (session.failed) Text("Не удалось открыть фото") else CircularProgressIndicator()
            }
            return@Column
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            if (maxWidth > maxHeight) {
                Row(Modifier.fillMaxSize()) {
                    EditorPane(session, Modifier.weight(1f).fillMaxHeight().padding(12.dp))
                    Column(Modifier.width(360.dp).fillMaxHeight().verticalScroll(rememberScrollState())) {
                        EditorTabs(session, !busy)
                        EditorControls(vm, session, !busy, onPick = { picking = true }, onPickBackdrop = { pickingBackdrop = true }, onStick = { sticking = true }, onLabel = { labelled = it })
                    }
                }
            } else {
                Column(Modifier.fillMaxSize()) {
                    EditorPane(session, Modifier.weight(1f).fillMaxWidth().padding(12.dp))
                    EditorControls(vm, session, !busy, onPick = { picking = true }, onPickBackdrop = { pickingBackdrop = true }, onStick = { sticking = true }, onLabel = { labelled = it })
                    EditorTabs(session, !busy)
                }
            }
        }
    }

    labelled?.let { id ->
        LabelDialog(session, session.document.layer(id)?.content as? LayerContent.Label, onClose = { labelled = null }) { label ->
            session.putLabel(id.takeIf { it != NEW_LABEL }, label)
            labelled = null
        }
    }
    if (leaving) {
        AlertDialog(
            onDismissRequest = { leaving = false },
            confirmButton = { TextButton(onClick = { leaving = false; vm.back() }) { Text("Выйти") } },
            dismissButton = { TextButton(onClick = { leaving = false }) { Text("Остаться") } },
            title = { Text("Выйти без сохранения?") },
            text = { Text("Все изменения этого фото пропадут.") },
        )
    }
}

@Composable
private fun EditorPane(session: EditorSession, modifier: Modifier) = when (session.tab) {
    "crop" -> CropPane(session, modifier)
    "erase" -> Box(modifier, contentAlignment = Alignment.Center) {
        EditorCanvas(session, EditorMode.Erase, Modifier.fillMaxSize())
        if (session.erasing) CircularProgressIndicator()
    }
    "backdrop" -> Box(modifier, contentAlignment = Alignment.Center) {
        EditorCanvas(session, EditorMode.Backdrop, Modifier.fillMaxSize())
        if (session.finding) CircularProgressIndicator()
    }
    "draw" -> EditorCanvas(session, EditorMode.Draw, modifier)
    "layers" -> EditorCanvas(session, EditorMode.Layers, modifier)
    else -> EditorCanvas(session, EditorMode.View, modifier)
}

@Composable
private fun EditorControls(
    vm: AppViewModel,
    session: EditorSession,
    enabled: Boolean,
    onPick: () -> Unit,
    onPickBackdrop: () -> Unit,
    onStick: () -> Unit,
    onLabel: (Long) -> Unit,
) = when (session.tab) {
    "crop" -> CropControls(session, enabled)
    "filter" -> FilterControls(session, enabled)
    "erase" -> EraseControls(vm, session, enabled)
    "backdrop" -> BackdropControls(vm, session, enabled, onPickBackdrop)
    "draw" -> DrawControls(vm, session, enabled)
    "layers" -> LayerControls(session, enabled, onPick, onStick, onLabel)
    else -> AdjustControls(session, enabled)
}

@Composable
private fun EditorTabs(session: EditorSession, enabled: Boolean) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(4.dp)) {
        for ((key, title) in TABS) {
            TextButton(enabled = enabled, onClick = { session.tab = key }, contentPadding = PaddingValues(horizontal = 9.dp)) {
                Text(title, color = if (session.tab == key) Palette.rust else Palette.sand)
            }
        }
    }
}

private val WHOLE = RectF(0f, 0f, 1f, 1f)

@Composable
private fun Tool(icon: ImageVector, title: String, enabled: Boolean, onClick: () -> Unit) {
    IconButton(enabled = enabled, onClick = onClick) { Icon(icon, title) }
}

@Composable
private fun CropPane(session: EditorSession, modifier: Modifier) {
    val box = session.document.box()
    val crop = session.document.crop
    CropBox(
        Size(box.width(), box.height()),
        Rect(crop.left, crop.top, crop.right, crop.bottom),
        session.document.ratio?.value,
        modifier.padding(12.dp),
        draw = { frame ->
            val view = session.document.view(box, frame.width / box.width()).apply { postTranslate(frame.left, frame.top) }
            drawDocument(session, view, frame)
        },
        onEnd = session::seal,
    ) { area ->
        if (!session.saving) session.edit("crop") { it.copy(crop = RectF(area.left, area.top, area.right, area.bottom)) }
    }
}

@Composable
internal fun Setting(
    title: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    enabled: Boolean,
    onEnd: () -> Unit = {},
    onChange: (Float) -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.width(132.dp))
        Slider(
            value,
            onChange,
            Modifier.weight(1f).semantics { contentDescription = title },
            enabled = enabled,
            valueRange = range,
            onValueChangeFinished = onEnd,
        )
    }
}

private val RATIOS = listOf(1 to 1, 4 to 3, 3 to 2, 16 to 9)

@Composable
private fun CropControls(session: EditorSession, enabled: Boolean) {
    val document = session.document
    val box = document.box()
    val chosen = document.ratio

    @Composable
    fun Shape(title: String, selected: Boolean, onClick: () -> Unit) {
        TextButton(enabled = enabled, onClick = onClick) { Text(title, color = if (selected) Palette.rust else Palette.sand) }
    }
    Column(Modifier.padding(horizontal = 12.dp)) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
            Shape("Свободно", chosen == null) { session.edit { it.withRatio(null) } }
            Shape("Как у фото", chosen?.name == "photo") {
                session.edit { it.withRatio(CropRatio("photo", box.right / box.bottom)) }
            }
            for ((long, short) in RATIOS) {
                val name = "$long:$short"
                val selected = chosen?.name == name
                val wide = if (selected) chosen!!.value >= 1 else box.right >= box.bottom
                val title = if (wide) name else "$short:$long"
                // A second tap turns the frame on its side.
                Shape(if (selected && long != short) "$title ⇄" else title, selected) {
                    val lying = if (selected) !wide else wide
                    val value = if (lying) long / short.toFloat() else short / long.toFloat()
                    session.edit { it.withRatio(CropRatio(name, value)) }
                }
            }
        }
        TextButton(
            enabled = enabled && document.crop != WHOLE,
            onClick = { session.edit { it.copy(crop = WHOLE, ratio = null) } },
        ) { Text("Вернуть всё фото") }
    }
}

@Composable
private fun AdjustControls(session: EditorSession, enabled: Boolean) {
    val value = session.document.adjustments

    @Composable
    fun Adjust(title: String, current: Float, range: ClosedFloatingPointRange<Float>, change: Adjustments.(Float) -> Adjustments) {
        Setting(title, current, range, enabled, session::seal) { new ->
            session.edit(title) { it.copy(adjustments = it.adjustments.change(new)) }
        }
    }
    Column(Modifier.padding(horizontal = 12.dp)) {
        Setting("Поворот", value.rotate, -180f..180f, enabled, session::seal) { new -> session.edit("rotate") { it.rotate(new) } }
        Adjust("Яркость", value.brightness, -0.5f..0.5f) { copy(brightness = it) }
        Adjust("Контраст", value.contrast, 0.5f..1.8f) { copy(contrast = it) }
        Adjust("Насыщенность", value.saturation, 0f..2f) { copy(saturation = it) }
        Adjust("Теплота", value.warmth, -1f..1f) { copy(warmth = it) }
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            TextButton(enabled = enabled, onClick = session::improve) { Text("Улучшить") }
            TextButton(enabled = enabled, onClick = { session.edit { it.quarterTurn() } }) { Text("Повернуть на 90°") }
            TextButton(enabled = enabled, onClick = { session.edit { it.mirror() } }) { Text("Отразить") }
        }
    }
}

/** Removes a passer-by, a wire or a spot. */
@Composable
private fun EraseControls(vm: AppViewModel, session: EditorSession, enabled: Boolean) {
    val marked = session.marks.isNotEmpty()
    Column(Modifier.padding(horizontal = 12.dp)) {
        Setting("Толщина", session.markWidthDp, 6f..80f, enabled) { session.markWidthDp = it }
        Text(
            when {
                session.erasing -> "Убираю…"
                marked -> "Закрасьте предмет целиком, вместе с тенью, не задевая соседние."
                else -> "Закрасьте лишнее. Двумя пальцами фото приближается."
            },
            Modifier.padding(horizontal = 12.dp),
            style = MaterialTheme.typography.bodySmall,
        )
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            TextButton(enabled = enabled && marked, onClick = { vm.eraseMarked(session) }) { Text("Убрать закрашенное") }
            TextButton(enabled = enabled && marked, onClick = session::clearMarks) { Text("Сбросить") }
            if (session.zoom.scale > 1f) {
                TextButton(enabled = enabled, onClick = { session.zoom = Zoom() }) { Text("Показать целиком") }
            }
        }
    }
}

/** What is seen behind the person or thing in the photo. */
@Composable
private fun BackdropControls(vm: AppViewModel, session: EditorSession, enabled: Boolean, onPick: () -> Unit) {
    val fill = session.document.backdrop?.fill
    Column(Modifier.padding(horizontal = 12.dp)) {
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            Choice("Свой", fill == null, enabled) { vm.setBackdrop(session) { null } }
            Choice("Размыть", fill is BackdropFill.Blurred, enabled) {
                if (fill !is BackdropFill.Blurred) vm.setBackdrop(session) { BackdropFill.Blurred() }
            }
            Choice("Цвет", fill is BackdropFill.Plain, enabled) {
                if (fill !is BackdropFill.Plain) vm.setBackdrop(session) { BackdropFill.Plain(android.graphics.Color.WHITE) }
            }
            Choice("Картинка", fill is BackdropFill.Picture, enabled, onPick)
        }
        when (fill) {
            is BackdropFill.Blurred -> Setting("Сила", fill.strength, 0f..1f, enabled, session::seal) { value ->
                session.changeBackdrop { BackdropFill.Blurred(value) }
            }
            is BackdropFill.Plain -> ColorRow(session::snapshot, fill.color, enabled) { color ->
                session.seal()
                session.changeBackdrop { BackdropFill.Plain(color) }
                session.seal()
            }
            else -> Text(
                when {
                    session.finding -> "Ищу, кто или что на фото…"
                    fill == null -> "Человек или предмет останется, а фон за ним изменится."
                    else -> "Фон можно двигать пальцем и приближать двумя."
                },
                Modifier.padding(12.dp),
                style = MaterialTheme.typography.bodySmall,
            )
        }
        if (fill != null) TextButton(enabled = enabled, onClick = session::correct) { Text("Поправить край") }
    }
}

/** Every filter is shown on the photo itself, with the other colour settings applied. */
@Composable
private fun FilterControls(session: EditorSession, enabled: Boolean) {
    val value = session.document.adjustments
    val photo = session.photo ?: return
    val small = remember(photo) {
        val scale = 160f / minOf(photo.width, photo.height)
        Bitmap.createScaledBitmap(photo, (photo.width * scale).roundToInt(), (photo.height * scale).roundToInt(), true).asImageBitmap()
    }
    Column(Modifier.padding(horizontal = 12.dp)) {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 4.dp)) {
            items(PhotoFilter.entries) { filter ->
                val chosen = value.filter == filter
                Column(
                    Modifier.width(76.dp).clickable(enabled) {
                        session.edit { it.copy(adjustments = it.adjustments.copy(filter = filter, filterStrength = 1f)) }
                    },
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Image(
                        small,
                        null,
                        Modifier.size(72.dp).clip(RoundedCornerShape(8.dp))
                            .border(if (chosen) 3.dp else 0.dp, if (chosen) Palette.rust else Color.Transparent, RoundedCornerShape(8.dp)),
                        contentScale = ContentScale.Crop,
                        colorFilter = ColorFilter.colorMatrix(ColorMatrix(value.copy(filter = filter, filterStrength = 1f).colorMatrix())),
                    )
                    Text(filter.title, color = if (chosen) Palette.rust else Palette.sand, style = MaterialTheme.typography.labelSmall, maxLines = 1)
                }
            }
        }
        if (value.filter != PhotoFilter.None) {
            Setting("Сила фильтра", value.filterStrength, 0f..1f, enabled, session::seal) { new ->
                session.edit("filter") { it.copy(adjustments = it.adjustments.copy(filterStrength = new)) }
            }
        }
    }
}

@Composable
internal fun Choice(title: String, chosen: Boolean, enabled: Boolean, onClick: () -> Unit) {
    TextButton(enabled = enabled, onClick = onClick) { Text(title, color = if (chosen) Palette.rust else Palette.sand) }
}

@Composable
private fun DrawControls(vm: AppViewModel, session: EditorSession, enabled: Boolean) {
    val brush = session.brush
    val tool = brush.tool
    Column(Modifier.padding(horizontal = 12.dp)) {
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            for (option in DrawTool.entries) Choice(option.title, tool == option, enabled) { session.brush = brush.copy(tool = option) }
        }
        if (tool == DrawTool.Blur) {
            BlurSettings(brush.blur, enabled) { session.brush = brush.copy(blur = it) }
            FacesButton(vm, session, enabled)
        } else {
            if (tool != DrawTool.Eraser) ColorRow(session::snapshot, brush.color, enabled) { session.brush = brush.copy(color = it) }
            Setting("Толщина", brush.widthDp, 1f..60f, enabled) { session.brush = brush.copy(widthDp = it) }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (tool.shape?.hasInside == true) {
                Choice("Закрасить", brush.filled, enabled) { session.brush = brush.copy(filled = !brush.filled) }
            }
            if (session.zoom.scale > 1f) {
                TextButton(enabled = enabled, onClick = { session.zoom = Zoom() }) { Text("Показать целиком") }
            }
            val target = session.document.layer(session.selected)
            val hint = when {
                tool.shape != null -> "Проведите пальцем по фото. Подвинуть фигуру можно в «Слоях»."
                tool == DrawTool.Blur -> "Обведите пальцем то, что нужно скрыть."
                target?.content is LayerContent.Drawing -> target.name
                else -> null
            }
            if (hint != null) Text(hint, Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun BlurSettings(style: BlurStyle, enabled: Boolean, onEnd: () -> Unit = {}, onChange: (BlurStyle) -> Unit) {
    Setting("Сила", style.strength, 0f..1f, enabled, onEnd) { onChange(style.copy(strength = it)) }
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        Choice("Мозаика", style.mosaic, enabled) { onChange(style.copy(mosaic = !style.mosaic)); onEnd() }
        Choice("Овалом", style.oval, enabled) { onChange(style.copy(oval = !style.oval)); onEnd() }
    }
}

@Composable
private fun FacesButton(vm: AppViewModel, session: EditorSession, enabled: Boolean) {
    val scope = rememberCoroutineScope()
    var looking by remember { mutableStateOf(false) }
    TextButton(
        enabled = enabled && !looking,
        onClick = {
            val photo = session.photo ?: return@TextButton
            looking = true
            scope.launch {
                try {
                    val scale = session.document.width / photo.width.toFloat()
                    val faces = findFaceBoxes(photo).map { face ->
                        // The detector's box leaves out hair and chin.
                        face.inset(-face.width() * 0.15f, -face.height() * 0.2f)
                        RectF(face.left * scale, face.top * scale, face.right * scale, face.bottom * scale)
                    }
                    if (session.saving) return@launch
                    session.addBlurs(faces)
                    vm.notify(if (faces.isEmpty()) "Лица не найдены. Обведите их пальцем" else "Скрыто лиц: ${faces.size}. Проверьте, все ли")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    vm.notify("Не удалось найти лица")
                } finally {
                    looking = false
                }
            }
        },
    ) { Text(if (looking) "Ищу лица…" else "Скрыть все лица") }
}

@Composable
private fun LayerControls(session: EditorSession, enabled: Boolean, onPick: () -> Unit, onStick: () -> Unit, onLabel: (Long) -> Unit) {
    val layers = session.document.layers
    val selected = session.document.layer(session.selected)
    Column(Modifier.padding(horizontal = 12.dp)) {
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            TextButton(enabled = enabled, onClick = { onLabel(NEW_LABEL) }) { Text("+ Текст") }
            TextButton(enabled = enabled, onClick = onStick) { Text("+ Стикер") }
            TextButton(enabled = enabled, onClick = onPick) { Text("+ Картинка") }
            TextButton(enabled = enabled, onClick = session::addDrawing) { Text("+ Рисунок") }
        }
        // The top row is the layer closest to the viewer.
        LazyColumn(Modifier.heightIn(max = 208.dp)) {
            items(layers.asReversed(), key = { it.id }) { layer ->
                LayerRow(session, layer, layer.id == session.selected, enabled) { onLabel(layer.id) }
            }
            item {
                Text("Фото", Modifier.fillMaxWidth().clickable(enabled) { session.selected = null }.padding(12.dp), color = Palette.sand)
            }
        }
        val content = selected?.content
        if (content is LayerContent.Shape) {
            ColorRow(session::snapshot, content.color, enabled) { color ->
                session.edit { doc -> doc.withLayer(selected.id) { it.copy(content = content.copy(color = color)) } }
            }
        }
        if (content is LayerContent.Blur) {
            // A half transparent blur would hide nothing, so its strength is offered instead.
            BlurSettings(content.style, enabled, session::seal) { style ->
                session.edit("blur:${selected.id}") { doc -> doc.withLayer(selected.id) { it.copy(content = content.copy(style = style)) } }
            }
        } else if (selected != null) {
            Setting("Непрозрачность", selected.opacity, 0f..1f, enabled, session::seal) { value ->
                session.edit("opacity:${selected.id}") { doc -> doc.withLayer(selected.id) { it.copy(opacity = value) } }
            }
        }
    }
}

private const val NEW_LABEL = -1L

@Composable
private fun LayerRow(session: EditorSession, layer: Layer, chosen: Boolean, enabled: Boolean, onEditText: () -> Unit) {
    val layers = session.document.layers
    Row(
        Modifier.fillMaxWidth().background(if (chosen) Palette.card else Color.Transparent).clickable(enabled) { session.selected = layer.id },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(layer.name, Modifier.weight(1f).padding(start = 12.dp), color = if (chosen) Palette.rust else Color.Unspecified, maxLines = 1)
        if (layer.content is LayerContent.Label) Tool(Icons.Filled.Edit, "Изменить текст", enabled, onEditText)
        Tool(if (layer.visible) Icons.Filled.Visibility else Icons.Filled.VisibilityOff, if (layer.visible) "Скрыть слой" else "Показать слой", enabled) {
            session.edit { doc -> doc.withLayer(layer.id) { it.copy(visible = !it.visible) } }
        }
        Tool(Icons.Filled.KeyboardArrowUp, "Выше", enabled && layers.last() != layer) { session.edit { it.reorder(layer.id, 1) } }
        Tool(Icons.Filled.KeyboardArrowDown, "Ниже", enabled && layers.first() != layer) { session.edit { it.reorder(layer.id, -1) } }
        Tool(Icons.Filled.Delete, "Удалить слой", enabled) { session.removeLayer(layer.id) }
    }
}

@Composable
internal fun PicturePicker(vm: AppViewModel, onClose: () -> Unit, onPick: (MediaItem) -> Unit) {
    val context = LocalContext.current
    BackHandler(onBack = onClose)
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onClose) { Text("Назад") }
            Text("Выберите картинку", style = MaterialTheme.typography.titleMedium)
        }
        LazyVerticalGrid(
            GridCells.Adaptive(100.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            items(vm.photos, key = { it.id }) { photo ->
                AsyncImage(
                    remember(photo) { thumbRequest(context, photo) },
                    photo.name,
                    Modifier.aspectRatio(1f).clickable { onPick(photo) },
                    contentScale = ContentScale.Crop,
                )
            }
        }
    }
}
