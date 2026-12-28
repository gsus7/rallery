package com.winegrower.rallery.ui.screens

import android.graphics.Bitmap
import android.view.LayoutInflater
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.canhub.cropper.CropImageView
import com.winegrower.rallery.R
import com.winegrower.rallery.core.MediaItem
import com.winegrower.rallery.editor.MediaEditor
import com.winegrower.rallery.ui.AppViewModel
import ja.burhanrashid52.photoeditor.PhotoEditor
import ja.burhanrashid52.photoeditor.PhotoEditorView
import kotlinx.coroutines.launch
import java.io.File

@Composable
fun EditorScreen(vm: AppViewModel, item: MediaItem) {
    if (item.kind == "video") VideoEditor(vm, item) else PhotoEditorPane(vm, item)
}

@Composable
private fun PhotoEditorPane(vm: AppViewModel, item: MediaItem) {
    val context = LocalContext.current
    var tab by remember { mutableStateOf("adjust") }
    var rotate by remember { mutableFloatStateOf(0f) }
    var flip by remember { mutableStateOf(false) }
    var brightness by remember { mutableFloatStateOf(0f) }
    var contrast by remember { mutableFloatStateOf(1f) }
    var saturation by remember { mutableFloatStateOf(1f) }
    val src = remember(item.path) { MediaEditor.load(item.path) }
    val preview = remember(src, rotate, flip, brightness, contrast, saturation) {
        src?.let { MediaEditor.apply(it, rotate, flip, brightness, contrast, saturation) }
    }
    var cropper by remember { mutableStateOf<CropImageView?>(null) }
    var editor by remember { mutableStateOf<PhotoEditor?>(null) }
    val scope = rememberCoroutineScope()

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(4.dp)) {
            TextButton(onClick = { vm.back() }) { Text("Закрыть") }
            TextButton(onClick = { tab = "adjust" }) { Text("Коррекция") }
            TextButton(onClick = { tab = "crop" }) { Text("Обрезка") }
            TextButton(onClick = { tab = "draw" }) { Text("Рисунок") }
        }
        when (tab) {
            "crop" -> AndroidView(
                factory = { ctx ->
                    CropImageView(ctx).apply {
                        setImageUriAsync(android.net.Uri.fromFile(File(item.path)))
                        cropper = this
                    }
                },
                modifier = Modifier.weight(1f).fillMaxWidth(),
            )
            "draw" -> AndroidView(
                factory = { ctx ->
                    val view = LayoutInflater.from(ctx).inflate(R.layout.photo_editor, null) as PhotoEditorView
                    view.source.setImageBitmap(src)
                    editor = PhotoEditor.Builder(ctx, view).build()
                    editor?.setBrushDrawingMode(true)
                    view
                },
                modifier = Modifier.weight(1f).fillMaxWidth(),
            )
            else -> Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(12.dp)) {
                preview?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxWidth()) }
                Text("Поворот")
                Slider(rotate, { rotate = it }, valueRange = -180f..180f)
                TextButton(onClick = { flip = !flip }) { Text(if (flip) "Отражено" else "Отразить") }
                Text("Яркость")
                Slider(brightness, { brightness = it }, valueRange = -0.5f..0.5f)
                Text("Контраст")
                Slider(contrast, { contrast = it }, valueRange = 0.5f..1.8f)
                Text("Насыщенность")
                Slider(saturation, { saturation = it }, valueRange = 0f..2f)
            }
        }
        Button(
            onClick = {
                scope.launch {
                    val original = File(item.path)
                    val saved = when (tab) {
                        "crop" -> {
                            val bmp = cropper?.croppedImage ?: return@launch
                            MediaEditor.saveCopy(original, bmp)
                        }
                        "draw" -> {
                            val bmp = editor?.saveAsBitmap() ?: preview ?: return@launch
                            MediaEditor.saveCopy(original, bmp)
                        }
                        else -> MediaEditor.saveCopy(original, preview ?: return@launch)
                    }
                    vm.repo.notifyMedia(listOf(saved.absolutePath))
                    vm.startScan()
                    vm.back()
                }
            },
            modifier = Modifier.fillMaxWidth().padding(12.dp),
        ) { Text("Сохранить копию") }
    }
}

@Composable
private fun VideoEditor(vm: AppViewModel, item: MediaItem) {
    val context = LocalContext.current
    var start by remember { mutableFloatStateOf(0f) }
    var end by remember { mutableFloatStateOf(item.durationMs.toFloat().coerceAtLeast(1000f)) }
    var mute by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxSize().statusBarsPadding().padding(16.dp)) {
        TextButton(onClick = { vm.back() }) { Text("Закрыть") }
        Text("Обрезка видео")
        Text("Начало: ${(start / 1000).toInt()} с")
        Slider(start, { start = it.coerceAtMost(end - 200f) }, valueRange = 0f..item.durationMs.toFloat().coerceAtLeast(1000f))
        Text("Конец: ${(end / 1000).toInt()} с")
        Slider(end, { end = it.coerceAtLeast(start + 200f) }, valueRange = 0f..item.durationMs.toFloat().coerceAtLeast(1000f))
        TextButton(onClick = { mute = !mute }) { Text(if (mute) "Без звука" else "Со звуком") }
        Button(onClick = {
            scope.launch {
                runCatching {
                    val out = MediaEditor.trimVideo(context, File(item.path), start.toLong(), end.toLong(), mute)
                    vm.repo.notifyMedia(listOf(out.absolutePath))
                    vm.startScan()
                    vm.back()
                }.onFailure { vm.notify(it.message ?: "Не удалось обрезать") }
            }
        }) { Text("Сохранить копию") }
    }
}
