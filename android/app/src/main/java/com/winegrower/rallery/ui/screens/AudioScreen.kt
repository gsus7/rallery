package com.winegrower.rallery.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Equalizer
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.winegrower.rallery.ui.AppViewModel
import com.winegrower.rallery.ui.Screen
import com.winegrower.rallery.ui.theme.Palette

@Composable
fun AudioScreen(vm: AppViewModel) {
    var folders by remember { mutableStateOf(true) }
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Аудио", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f).padding(start = 8.dp))
            Text(if (folders) "Папки" else "Треки", Modifier.clickable { folders = !folders }.padding(8.dp), color = Palette.sand)
            IconButton(onClick = { vm.open(Screen.Equalizer) }) { Icon(Icons.Filled.Equalizer, null) }
        }
        vm.nowPlaying?.let { Text("Сейчас: ${it.name}", Modifier.padding(horizontal = 16.dp), color = Palette.sand) }
        vm.faceStatus.takeIf { it.isNotBlank() }?.let { Text(it, Modifier.padding(horizontal = 16.dp)) }
        if (folders) {
            LazyColumn {
                items(vm.audioFolders, key = { it.path }) { folder ->
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).clickable { vm.open(Screen.Folder("audio", folder.path, folder.name)) }) {
                            Text(folder.name)
                            Text("${folder.count} треков", color = Palette.sand, style = MaterialTheme.typography.bodySmall)
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            Text("Для сторис", style = MaterialTheme.typography.labelSmall)
                            Switch(folder.storiesEnabled, { vm.setFolderStories(folder.path, it) })
                        }
                    }
                }
            }
        } else {
            LazyColumn {
                items(vm.audio, key = { it.id }) { track ->
                    var menu by remember { mutableStateOf(false) }
                    Row(
                        Modifier.fillMaxWidth().clickable { vm.playAudio(track) }.padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(track.name, maxLines = 1)
                            Text(track.bucket, color = Palette.sand, style = MaterialTheme.typography.bodySmall)
                        }
                        IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, null) }
                        DropdownMenu(menu, { menu = false }) {
                            DropdownMenuItem({ Text("Использовать в сторис") }, {
                                menu = false
                                vm.setTrackStories(track.id, true)
                            })
                            DropdownMenuItem({ Text("Не использовать в сторис") }, {
                                menu = false
                                vm.setTrackStories(track.id, false)
                            })
                            DropdownMenuItem({ Text("В корзину") }, { menu = false; vm.trash(listOf(track.id)) })
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun EqualizerScreen(vm: AppViewModel) {
    val eq = vm.audioService?.equalizer
    Column(Modifier.fillMaxSize().statusBarsPadding().padding(16.dp)) {
        Text("Эквалайзер", style = MaterialTheme.typography.headlineSmall)
        androidx.compose.material3.TextButton(onClick = { vm.back() }) { Text("Назад") }
        if (eq == null) {
            Text("Запустите трек, чтобы открыть эквалайзер.")
            return
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Включить", Modifier.weight(1f))
            androidx.compose.material3.Switch(eq.enabled, { eq.enabled = it })
        }
        if (!eq.supported()) {
            Text("Это устройство не поддерживает системный эквалайзер.")
            return
        }
        eq.presets().forEachIndexed { i, name ->
            Text(name, Modifier.fillMaxWidth().clickable { eq.usePreset(i) }.padding(8.dp), color = Palette.sand)
        }
        eq.bands().forEach { band ->
            Text("${band.centerHz} Гц")
            androidx.compose.material3.Slider(
                value = band.level.toFloat(),
                onValueChange = { eq.setBand(band.index, it.toInt()) },
                valueRange = band.min.toFloat()..band.max.toFloat(),
            )
        }
    }
}
