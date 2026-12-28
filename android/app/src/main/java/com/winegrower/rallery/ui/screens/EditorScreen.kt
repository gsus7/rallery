package com.winegrower.rallery.ui.screens

import android.graphics.Bitmap
import android.graphics.RectF
import android.view.LayoutInflater
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.winegrower.rallery.R
import com.winegrower.rallery.core.MediaItem
import com.winegrower.rallery.editor.Adjustments
import com.winegrower.rallery.editor.MediaEditor
import com.winegrower.rallery.editor.rotatedSize
import com.winegrower.rallery.ui.AppViewModel
import com.winegrower.rallery.ui.CropBox
import com.winegrower.rallery.ui.theme.Palette
import ja.burhanrashid52.photoeditor.PhotoEditor
import ja.burhanrashid52.photoeditor.PhotoEditorView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.floor
import kotlin.math.min

@Composable
fun EditorScreen(vm: AppViewModel, item: MediaItem) {
    if (item.kind == "video") VideoEditor(vm, item) else PhotoEditorPane(vm, item)
}

@Composable
private fun PhotoEditorPane(vm: AppViewModel, item: MediaItem) {
    var tab by remember { mutableStateOf("adjust") }
    var adjustments by remember { mutableStateOf(Adjustments()) }
    var loading by remember { mutableStateOf(true) }
    var saving by remember { mutableStateOf(false) }
    var src by remember { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(item.path) {
        src = MediaEditor.preview(item.path)
        loading = false
    }
    var crop by remember { mutableStateOf(Rect(0.1f, 0.1f, 0.9f, 0.9f)) }
    var editor by remember { mutableStateOf<PhotoEditor?>(null) }
    val scope = rememberCoroutineScope()
    // Leaving now would drop the copy half way.
    BackHandler(enabled = saving) {}

    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(4.dp)) {
            TextButton(enabled = !saving, onClick = { vm.back() }) { Text("Закрыть") }
            for ((key, title) in listOf("adjust" to "Коррекция", "crop" to "Обрезка", "draw" to "Рисунок")) {
                TextButton(enabled = !saving, onClick = { tab = key }) {
                    Text(title, color = if (tab == key) Palette.rust else Palette.sand)
                }
            }
        }
        val bitmap = src
        if (bitmap == null) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                if (loading) CircularProgressIndicator() else Text("Не удалось открыть фото")
            }
            return@Column
        }
        when (tab) {
            "crop" -> CropBox(
                remember(bitmap) { bitmap.asImageBitmap() },
                crop,
                Modifier.weight(1f).fillMaxWidth().padding(24.dp),
            ) { if (!saving) crop = it }
            "draw" -> AndroidView(
                factory = { ctx ->
                    val view = LayoutInflater.from(ctx).inflate(R.layout.photo_editor, null) as PhotoEditorView
                    view.source.setImageBitmap(bitmap)
                    editor = PhotoEditor.Builder(ctx, view).build()
                    editor?.setBrushDrawingMode(true)
                    view
                },
                modifier = Modifier.weight(1f).fillMaxWidth(),
            )
            else -> {
                AdjustedPreview(bitmap, adjustments, Modifier.weight(1f).fillMaxWidth().padding(12.dp))
                AdjustControls(adjustments, enabled = !saving) { adjustments = it }
            }
        }
        Button(
            enabled = !saving,
            onClick = {
                saving = true
                scope.launch {
                    try {
                        val original = File(item.path)
                        val saved = when (tab) {
                            "crop" -> {
                                MediaEditor.saveCropped(original, item.taken, RectF(crop.left, crop.top, crop.right, crop.bottom))
                            }
                            "draw" -> MediaEditor.saveCopy(original, item.taken, checkNotNull(editor?.saveAsBitmap()) { "Не удалось сохранить рисунок" })
                            else -> MediaEditor.saveAdjusted(original, item.taken, adjustments)
                        }
                        vm.repo.notifyMedia(listOf(saved.absolutePath))
                        vm.notify("Сохранено: ${saved.name}")
                        vm.back()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        vm.notify(e.message ?: "Не удалось сохранить")
                    } finally {
                        saving = false
                    }
                }
            },
            modifier = Modifier.fillMaxWidth().padding(12.dp),
        ) { Text(if (saving) "Сохраняю…" else "Сохранить копию") }
    }
}

/** Drawn by the GPU, so moving a slider only repaints. Must match [MediaEditor.saveAdjusted]. */
@Composable
private fun AdjustedPreview(bitmap: Bitmap, adjustments: Adjustments, modifier: Modifier) {
    val image = remember(bitmap) { bitmap.asImageBitmap() }
    Canvas(modifier) {
        val (width, height) = rotatedSize(image.width.toFloat(), image.height.toFloat(), adjustments.rotate)
        val fit = min(size.width / width, size.height / height)
        val box = Size(width * fit, height * fit)
        drawRect(Color.Black, Offset((size.width - box.width) / 2, (size.height - box.height) / 2), box)
        withTransform({
            scale(if (adjustments.flip) -fit else fit, fit)
            rotate(adjustments.rotate)
        }) {
            drawImage(
                image,
                Offset((size.width - image.width) / 2, (size.height - image.height) / 2),
                colorFilter = ColorFilter.colorMatrix(ColorMatrix(adjustments.colorMatrix())),
            )
        }
    }
}

@Composable
private fun AdjustControls(value: Adjustments, enabled: Boolean, onChange: (Adjustments) -> Unit) {
    @Composable
    fun Setting(title: String, current: Float, range: ClosedFloatingPointRange<Float>, change: (Float) -> Unit) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.width(132.dp))
            Slider(current, change, Modifier.weight(1f), enabled = enabled, valueRange = range)
        }
    }
    Column(Modifier.padding(horizontal = 12.dp)) {
        Setting("Поворот", value.rotate, -180f..180f) { onChange(value.copy(rotate = it)) }
        Setting("Яркость", value.brightness, -0.5f..0.5f) { onChange(value.copy(brightness = it)) }
        Setting("Контраст", value.contrast, 0.5f..1.8f) { onChange(value.copy(contrast = it)) }
        Setting("Насыщенность", value.saturation, 0f..2f) { onChange(value.copy(saturation = it)) }
        Row {
            TextButton(enabled = enabled, onClick = { onChange(value.copy(rotate = quarterTurn(value.rotate))) }) { Text("Повернуть на 90°") }
            TextButton(enabled = enabled, onClick = { onChange(value.copy(flip = !value.flip)) }) { Text(if (value.flip) "Отражено" else "Отразить") }
        }
    }
}

/** Next multiple of 90 degrees within the slider range. */
private fun quarterTurn(rotate: Float): Float {
    val next = (floor(rotate / 90f) + 1f) * 90f
    return if (next > 180f) next - 360f else next
}

@Composable
private fun VideoEditor(vm: AppViewModel, item: MediaItem) {
    val context = LocalContext.current
    var start by remember { mutableFloatStateOf(0f) }
    var end by remember { mutableFloatStateOf(item.durationMs.toFloat().coerceAtLeast(1000f)) }
    var mute by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    BackHandler(enabled = saving) {}
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxSize().statusBarsPadding().padding(16.dp)) {
        TextButton(enabled = !saving, onClick = { vm.back() }) { Text("Закрыть") }
        Text("Обрезка видео")
        Text("Начало: ${(start / 1000).toInt()} с")
        Slider(start, { start = it.coerceAtMost(end - 200f) }, valueRange = 0f..item.durationMs.toFloat().coerceAtLeast(1000f))
        Text("Конец: ${(end / 1000).toInt()} с")
        Slider(end, { end = it.coerceAtLeast(start + 200f) }, valueRange = 0f..item.durationMs.toFloat().coerceAtLeast(1000f))
        TextButton(onClick = { mute = !mute }) { Text(if (mute) "Без звука" else "Со звуком") }
        Button(enabled = !saving, onClick = {
            saving = true
            scope.launch {
                try {
                    val out = MediaEditor.trimVideo(context, File(item.path), item.taken, start.toLong(), end.toLong(), mute)
                    vm.repo.notifyMedia(listOf(out.absolutePath))
                    vm.notify("Сохранено: ${out.name}")
                    vm.back()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    vm.notify(e.message ?: "Не удалось обрезать")
                } finally {
                    saving = false
                }
            }
        }) { Text(if (saving) "Сохраняю…" else "Сохранить копию") }
    }
}
