package com.winegrower.rallery.ui.screens

import android.graphics.RectF
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.winegrower.rallery.core.MediaItem
import com.winegrower.rallery.core.thumbRequest
import com.winegrower.rallery.editor.Adjustments
import com.winegrower.rallery.editor.CropRatio
import com.winegrower.rallery.editor.EditorSession
import com.winegrower.rallery.editor.Layer
import com.winegrower.rallery.editor.LayerContent
import com.winegrower.rallery.editor.TextFont
import com.winegrower.rallery.editor.Zoom
import com.winegrower.rallery.ui.AppViewModel
import com.winegrower.rallery.ui.CropBox
import com.winegrower.rallery.ui.EditorCanvas
import com.winegrower.rallery.ui.EditorMode
import com.winegrower.rallery.ui.drawDocument
import com.winegrower.rallery.ui.theme.Palette
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private val TABS = listOf("adjust" to "Коррекция", "crop" to "Обрезка", "draw" to "Рисунок", "layers" to "Слои")

private val BRUSH_COLORS = listOf(
    "Красный" to Color(0xFFFF0000),
    "Оранжевый" to Color(0xFFFF8A00),
    "Жёлтый" to Color(0xFFFFE600),
    "Зелёный" to Color(0xFF16C147),
    "Голубой" to Color(0xFF19C8E8),
    "Синий" to Color(0xFF1F5BFF),
    "Фиолетовый" to Color(0xFF8B3DFF),
    "Розовый" to Color(0xFFFF4FA3),
    "Коричневый" to Color(0xFF8A5A34),
    "Белый" to Color.White,
    "Серый" to Color(0xFF808080),
    "Чёрный" to Color.Black,
)

@Composable
fun EditorScreen(vm: AppViewModel, item: MediaItem) {
    if (item.kind == "video") VideoEditor(vm, item) else PhotoEditor(vm, remember(item.path) { vm.editorFor(item) })
}

@Composable
private fun PhotoEditor(vm: AppViewModel, session: EditorSession) {
    val scope = rememberCoroutineScope()
    var leaving by remember { mutableStateOf(false) }
    var picking by rememberSaveable { mutableStateOf(false) }
    // The layer whose text is being changed, or NEW_LABEL.
    var labelled by rememberSaveable { mutableStateOf<Long?>(null) }
    val busy = session.saving
    LaunchedEffect(session) { session.load() }
    fun close() {
        if (session.canUndo) leaving = true else vm.back()
    }
    // Leaving while saving would drop the copy half way.
    BackHandler { if (!busy) close() }

    if (picking) {
        PicturePicker(vm, onClose = { picking = false }) { picked ->
            picking = false
            scope.launch {
                try {
                    session.addPicture(picked.path)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    vm.notify(e.message ?: "Не удалось открыть картинку")
                }
            }
        }
        return
    }

    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(enabled = !busy, onClick = ::close) { Text("Закрыть") }
            Box(Modifier.weight(1f))
            Tool(Icons.AutoMirrored.Filled.Undo, "Отменить", !busy && session.canUndo, session::undo)
            Tool(Icons.AutoMirrored.Filled.Redo, "Вернуть", !busy && session.canRedo, session::redo)
            TextButton(enabled = !busy && session.canUndo, onClick = { vm.saveEdit(session) }) {
                Text(if (busy) "Сохраняю…" else "Сохранить")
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
                        EditorControls(session, !busy, onPick = { picking = true }, onLabel = { labelled = it })
                    }
                }
            } else {
                Column(Modifier.fillMaxSize()) {
                    EditorPane(session, Modifier.weight(1f).fillMaxWidth().padding(12.dp))
                    EditorControls(session, !busy, onPick = { picking = true }, onLabel = { labelled = it })
                    EditorTabs(session, !busy)
                }
            }
        }
    }

    labelled?.let { id ->
        LabelDialog(session.document.layer(id)?.content as? LayerContent.Label, onClose = { labelled = null }) { label ->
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
    "draw" -> EditorCanvas(session, EditorMode.Draw, modifier)
    "layers" -> EditorCanvas(session, EditorMode.Layers, modifier)
    else -> EditorCanvas(session, EditorMode.View, modifier)
}

@Composable
private fun EditorControls(session: EditorSession, enabled: Boolean, onPick: () -> Unit, onLabel: (Long) -> Unit) = when (session.tab) {
    "crop" -> CropControls(session, enabled)
    "draw" -> BrushControls(session, enabled)
    "layers" -> LayerControls(session, enabled, onPick, onLabel)
    else -> AdjustControls(session, enabled)
}

@Composable
private fun EditorTabs(session: EditorSession, enabled: Boolean) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(4.dp)) {
        for ((key, title) in TABS) {
            TextButton(enabled = enabled, onClick = { session.tab = key }) {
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
private fun Setting(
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
        Row {
            TextButton(enabled = enabled, onClick = { session.edit { it.quarterTurn() } }) { Text("Повернуть на 90°") }
            TextButton(enabled = enabled, onClick = { session.edit { it.mirror() } }) { Text("Отразить") }
        }
    }
}

@Composable
private fun ColorRow(chosen: Int?, enabled: Boolean, purpose: String = "", onPick: (Int) -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for ((name, color) in BRUSH_COLORS) {
            val selected = chosen == color.toArgb()
            Box(
                Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(color)
                    .border(if (selected) 4.dp else 1.dp, if (selected) Palette.rust else Color.Gray, CircleShape)
                    .clickable(enabled) { onPick(color.toArgb()) }
                    .semantics { contentDescription = purpose + name },
            )
        }
    }
}

@Composable
private fun BrushControls(session: EditorSession, enabled: Boolean) {
    val brush = session.brush
    Column(Modifier.padding(horizontal = 12.dp)) {
        ColorRow(brush.color.takeIf { !brush.erase }, enabled) { session.brush = brush.copy(color = it, erase = false) }
        Setting("Толщина", brush.widthDp, 1f..60f, enabled) { session.brush = brush.copy(widthDp = it) }
        Row {
            TextButton(enabled = enabled, onClick = { session.brush = brush.copy(erase = !brush.erase) }) {
                Text("Ластик", color = if (brush.erase) Palette.rust else Palette.sand)
            }
            if (session.zoom.scale > 1f) {
                TextButton(enabled = enabled, onClick = { session.zoom = Zoom() }) { Text("Показать целиком") }
            }
            val target = session.document.layer(session.selected)
            if (target != null) Text(target.name, Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun LayerControls(session: EditorSession, enabled: Boolean, onPick: () -> Unit, onLabel: (Long) -> Unit) {
    val layers = session.document.layers
    val selected = session.document.layer(session.selected)
    Column(Modifier.padding(horizontal = 12.dp)) {
        Row {
            TextButton(enabled = enabled, onClick = onPick) { Text("+ Картинка") }
            TextButton(enabled = enabled, onClick = session::addDrawing) { Text("+ Рисунок") }
            TextButton(enabled = enabled, onClick = { onLabel(NEW_LABEL) }) { Text("+ Текст") }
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
        if (selected != null) {
            Setting("Непрозрачность", selected.opacity, 0f..1f, enabled, session::seal) { value ->
                session.edit("opacity:${selected.id}") { doc -> doc.withLayer(selected.id) { it.copy(opacity = value) } }
            }
        }
    }
}

private const val NEW_LABEL = -1L

@Composable
private fun LabelDialog(old: LayerContent.Label?, onClose: () -> Unit, onDone: (LayerContent.Label) -> Unit) {
    var text by rememberSaveable(stateSaver = TextFieldValue.Saver) {
        val start = old?.text.orEmpty()
        mutableStateOf(TextFieldValue(start, TextRange(start.length)))
    }
    var color by rememberSaveable { mutableIntStateOf(old?.color ?: Color.White.toArgb()) }
    var bold by rememberSaveable { mutableStateOf(old?.bold ?: true) }
    var plate by rememberSaveable { mutableStateOf(old?.plate ?: false) }
    var font by rememberSaveable { mutableStateOf(old?.font ?: TextFont.Plain) }
    var outlined by rememberSaveable { mutableStateOf(old != null && old.outline > 0f) }
    var outline by rememberSaveable { mutableFloatStateOf(old?.outline?.takeIf { it > 0f } ?: 0.06f) }
    // Until a colour is picked, the outline stands out from the letters whatever their colour is.
    var outlineColor by rememberSaveable { mutableStateOf(old?.outlineColor?.takeIf { old.outline > 0f }) }
    val edge = outlineColor ?: (if (Color(color).luminance() > 0.2f) Color.Black else Color.White).toArgb()
    val label = remember(text.text, color, bold, plate, font, outlined, outline, edge) {
        LayerContent.Label(text.text.trim(), color, bold, plate, font, if (outlined) outline else 0f, edge)
    }
    val focus = remember { FocusRequester() }
    AlertDialog(
        onDismissRequest = onClose,
        confirmButton = {
            TextButton(enabled = label.text.isNotEmpty(), onClick = { onDone(label) }) { Text("Готово") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Отмена") } },
        text = {
            Column {
                LabelPreview(if (label.text.isEmpty()) label.copy(text = "Текст") else label)
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth().focusRequester(focus), label = { Text("Текст") }, maxLines = 4)
                    // Here and not outside: the dialog puts its contents together later than itself.
                    LaunchedEffect(Unit) { focus.requestFocus() }
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        for (option in TextFont.entries) {
                            TextButton(onClick = { font = option }) {
                                Text(
                                    option.title,
                                    color = if (font == option) Palette.rust else Palette.sand,
                                    fontFamily = remember(option) { FontFamily(option.typeface(bold = false)) },
                                    fontSize = 18.sp,
                                )
                            }
                        }
                    }
                    ColorRow(color, enabled = true) { color = it }
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        TextButton(enabled = font.hasBold, onClick = { bold = !bold }) {
                            Text("Жирный", color = if (!font.hasBold) Color.Gray else if (bold) Palette.rust else Palette.sand)
                        }
                        TextButton(onClick = { plate = !plate }) { Text("Подложка", color = if (plate) Palette.rust else Palette.sand) }
                        TextButton(onClick = { outlined = !outlined }) { Text("Обводка", color = if (outlined) Palette.rust else Palette.sand) }
                    }
                    if (outlined) {
                        ColorRow(edge, enabled = true, purpose = "Обводка: ") { outlineColor = it }
                        Setting("Толщина обводки", outline, 0.01f..0.2f, enabled = true) { outline = it }
                    }
                }
            }
        },
    )
}

/** The text as it will look on the photo. The grey shows both white and black letters. */
@Composable
private fun LabelPreview(label: LayerContent.Label) {
    Canvas(Modifier.fillMaxWidth().height(96.dp).clip(RoundedCornerShape(8.dp)).background(Color(0xFF6F7780))) {
        val bounds = label.bounds()
        val scale = minOf(size.width / bounds.width(), size.height / bounds.height(), 0.5f * density) * 0.95f
        drawIntoCanvas { canvas ->
            val native = canvas.nativeCanvas
            val saved = native.save()
            native.translate(size.width / 2, size.height / 2)
            native.scale(scale, scale)
            label.draw(native)
            native.restoreToCount(saved)
        }
    }
}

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
private fun PicturePicker(vm: AppViewModel, onClose: () -> Unit, onPick: (MediaItem) -> Unit) {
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
