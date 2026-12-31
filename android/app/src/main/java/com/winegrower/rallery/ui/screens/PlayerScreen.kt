package com.winegrower.rallery.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Equalizer
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import coil.compose.AsyncImage
import com.winegrower.rallery.audio.MusicPlayer
import com.winegrower.rallery.audio.Track
import com.winegrower.rallery.core.clock
import com.winegrower.rallery.ui.AppViewModel
import com.winegrower.rallery.ui.Screen
import com.winegrower.rallery.ui.theme.Palette
import kotlinx.coroutines.delay
import java.nio.ByteBuffer

/** Follows the playback position while the caller is on the screen. */
@Composable
private fun rememberPosition(music: MusicPlayer): Long {
    var position by remember { mutableLongStateOf(music.positionMs) }
    LaunchedEffect(music.state) {
        while (true) {
            position = music.positionMs
            if (!music.state.playing) break
            delay(250)
        }
    }
    return position
}

/** The bar with the current track; stays at the bottom while something is loaded. */
@Composable
fun MiniPlayer(vm: AppViewModel, modifier: Modifier = Modifier) {
    val state = vm.music.state
    val track = state.track ?: return
    val position = rememberPosition(vm.music)
    Column(modifier.fillMaxWidth().background(Palette.card).clickable { vm.open(Screen.Player) }) {
        LinearProgressIndicator(
            progress = { if (state.durationMs > 0) position / state.durationMs.toFloat() else 0f },
            modifier = Modifier.fillMaxWidth(),
            drawStopIndicator = {},
        )
        Row(Modifier.padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Cover(state.cover, 40.dp)
            Column(Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 8.dp)) {
                Text(track.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(track.about, maxLines = 1, color = Palette.sand, style = MaterialTheme.typography.bodySmall)
            }
            PlayButton(vm.music)
            IconButton(enabled = state.hasNext, onClick = vm.music::next) { Icon(Icons.Filled.SkipNext, "Следующий трек") }
            IconButton(onClick = vm.music::stop) { Icon(Icons.Filled.Close, "Остановить музыку") }
        }
    }
}

@Composable
private fun PlayButton(music: MusicPlayer) {
    IconButton(onClick = music::toggle) {
        Icon(if (music.state.playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, if (music.state.playing) "Пауза" else "Играть")
    }
}

@Composable
private fun Cover(cover: ByteArray?, size: Dp) {
    Box(Modifier.size(size).clip(RoundedCornerShape(size / 8)).background(Palette.background), contentAlignment = Alignment.Center) {
        Icon(Icons.Filled.MusicNote, null, Modifier.size(size / 2), tint = Palette.rust)
        if (cover != null) {
            AsyncImage(remember(cover) { ByteBuffer.wrap(cover) }, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
    }
}

@Composable
fun PlayerScreen(vm: AppViewModel) {
    val music = vm.music
    val state = music.state
    val track = state.track
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { vm.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Назад") }
            Text("Плеер", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            if (track != null) IconButton(onClick = { vm.forPlaylist = listOf(track.id) }) { Icon(Icons.AutoMirrored.Filled.PlaylistAdd, "В плейлист") }
            IconButton(onClick = { vm.open(Screen.Equalizer) }) { Icon(Icons.Filled.Equalizer, "Эквалайзер") }
        }
        if (track == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("Ничего не играет") }
            return@Column
        }
        BoxWithConstraints(Modifier.fillMaxSize()) {
            if (maxWidth > maxHeight) {
                Row { Controls(music, track, 96.dp, Modifier.weight(1f)); Queue(music, Modifier.weight(1f)) }
            } else {
                Column { Controls(music, track, 200.dp, Modifier.fillMaxWidth()); Queue(music, Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun Controls(music: MusicPlayer, track: Track, coverSize: Dp, modifier: Modifier) {
    val state = music.state
    Column(modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Cover(state.cover, coverSize)
        Text(track.title, Modifier.padding(top = 16.dp), style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(track.about, color = Palette.sand, maxLines = 1)
        SeekBar(music)
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceEvenly, Alignment.CenterVertically) {
            IconButton(onClick = music::toggleShuffle) {
                Icon(Icons.Filled.Shuffle, "Вперемешку", tint = if (state.shuffle) Palette.rust else Color.Gray)
            }
            IconButton(onClick = music::previous) { Icon(Icons.Filled.SkipPrevious, "Предыдущий трек", Modifier.size(36.dp)) }
            FilledIconButton(onClick = music::toggle, modifier = Modifier.size(64.dp)) {
                Icon(if (state.playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, if (state.playing) "Пауза" else "Играть", Modifier.size(36.dp))
            }
            IconButton(enabled = state.hasNext, onClick = music::next) { Icon(Icons.Filled.SkipNext, "Следующий трек", Modifier.size(36.dp)) }
            IconButton(onClick = music::cycleRepeat) {
                Icon(
                    if (state.repeat == Player.REPEAT_MODE_ONE) Icons.Filled.RepeatOne else Icons.Filled.Repeat,
                    when (state.repeat) {
                        Player.REPEAT_MODE_ONE -> "Повтор трека"
                        Player.REPEAT_MODE_ALL -> "Повтор списка"
                        else -> "Без повтора"
                    },
                    tint = if (state.repeat == Player.REPEAT_MODE_OFF) Color.Gray else Palette.rust,
                )
            }
        }
    }
}

@Composable
private fun Queue(music: MusicPlayer, modifier: Modifier) {
    val state = music.state
    val list = rememberLazyListState(state.current.coerceAtLeast(0))
    LazyColumn(modifier.padding(top = 12.dp), list) {
        itemsIndexed(state.queue) { index, item ->
            Row(Modifier.fillMaxWidth().clickable { music.jumpTo(index) }.padding(start = 24.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(item.title, color = if (index == state.current) Palette.rust else Color.Unspecified, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(item.about, color = Palette.sand, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                }
                IconButton(onClick = { music.remove(index) }) { Icon(Icons.Filled.Close, "Убрать из очереди", tint = Color.Gray) }
            }
        }
    }
}

@Composable
private fun SeekBar(music: MusicPlayer) {
    val duration = music.state.durationMs
    val position = rememberPosition(music)
    // While the thumb is held, it shows the finger's place, not the player's.
    var held by remember { mutableStateOf<Float?>(null) }
    Slider(
        value = held ?: if (duration > 0) (position / duration.toFloat()).coerceIn(0f, 1f) else 0f,
        onValueChange = { held = it },
        onValueChangeFinished = {
            held?.let { music.seekTo((it * duration).toLong()) }
            held = null
        },
        enabled = duration > 0,
        modifier = Modifier.semantics { contentDescription = "Место в треке" },
    )
    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
        Text(clock(held?.let { (it * duration).toLong() } ?: position), style = MaterialTheme.typography.bodySmall)
        Text(clock(duration), style = MaterialTheme.typography.bodySmall)
    }
}
