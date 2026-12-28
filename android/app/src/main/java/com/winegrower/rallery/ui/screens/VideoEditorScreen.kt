package com.winegrower.rallery.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.winegrower.rallery.core.MediaItem
import com.winegrower.rallery.editor.MediaEditor
import com.winegrower.rallery.ui.AppViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.io.File

@Composable
fun VideoEditor(vm: AppViewModel, item: MediaItem) {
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
