package com.winegrower.rallery.ui.screens

import android.graphics.RectF
import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Delete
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
import androidx.compose.ui.graphics.toArgb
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
import com.winegrower.rallery.editor.EditorSession
import com.winegrower.rallery.editor.Layer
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
                        EditorControls(session, !busy) { picking = true }
                    }
                }
            } else {
                Column(Modifier.fillMaxSize()) {
                    EditorPane(session, Modifier.weight(1f).fillMaxWidth().padding(12.dp))
                    EditorControls(session, !busy) { picking = true }
                    EditorTabs(session, !busy)
                }
            }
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
private fun EditorControls(session: EditorSession, enabled: Boolean, onPick: () -> Unit) = when (session.tab) {
    "crop" -> TextButton(
        enabled = enabled && session.document.crop != WHOLE,
        onClick = { session.edit { it.copy(crop = WHOLE) } },
        modifier = Modifier.padding(horizontal = 12.dp),
    ) { Text("Вернуть всё фото") }
    "draw" -> BrushControls(session, enabled)
    "layers" -> LayerControls(session, enabled, onPick)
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
        modifier.padding(12.dp),
        draw = { drawDocument(session, box, it) },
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
        Adjust("Поворот", value.rotate, -180f..180f) { copy(rotate = it) }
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
private fun BrushControls(session: EditorSession, enabled: Boolean) {
    val brush = session.brush
    Column(Modifier.padding(horizontal = 12.dp)) {
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            for ((name, color) in BRUSH_COLORS) {
                val chosen = !brush.erase && brush.color == color.toArgb()
                Box(
                    Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(color)
                        .border(if (chosen) 4.dp else 1.dp, if (chosen) Palette.rust else Color.Gray, CircleShape)
                        .clickable(enabled) { session.brush = brush.copy(color = color.toArgb(), erase = false) }
                        .semantics { contentDescription = name },
                )
            }
        }
        Setting("Толщина", brush.widthDp, 1f..60f, enabled) { session.brush = brush.copy(widthDp = it) }
        Row {
            TextButton(enabled = enabled, onClick = { session.brush = brush.copy(erase = !brush.erase) }) {
                Text("Ластик", color = if (brush.erase) Palette.rust else Palette.sand)
            }
            val target = session.document.layer(session.selected)
            if (target != null) Text(target.name, Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun LayerControls(session: EditorSession, enabled: Boolean, onPick: () -> Unit) {
    val layers = session.document.layers
    val selected = session.document.layer(session.selected)
    Column(Modifier.padding(horizontal = 12.dp)) {
        Row {
            TextButton(enabled = enabled, onClick = onPick) { Text("+ Картинка") }
            TextButton(enabled = enabled, onClick = session::addDrawing) { Text("+ Рисунок") }
        }
        // The top row is the layer closest to the viewer.
        LazyColumn(Modifier.heightIn(max = 208.dp)) {
            items(layers.asReversed(), key = { it.id }) { layer ->
                LayerRow(session, layer, layer.id == session.selected, enabled)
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

@Composable
private fun LayerRow(session: EditorSession, layer: Layer, chosen: Boolean, enabled: Boolean) {
    val layers = session.document.layers
    Row(
        Modifier.fillMaxWidth().background(if (chosen) Palette.card else Color.Transparent).clickable(enabled) { session.selected = layer.id },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(layer.name, Modifier.weight(1f).padding(start = 12.dp), color = if (chosen) Palette.rust else Color.Unspecified, maxLines = 1)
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
