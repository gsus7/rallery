package com.winegrower.rallery.ui.screens

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem as Media3Item
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import com.winegrower.rallery.core.MediaItem
import com.winegrower.rallery.core.StoryItem
import com.winegrower.rallery.ui.AppViewModel
import kotlinx.coroutines.delay
import java.io.File

@Composable
fun StoryPlayerScreen(vm: AppViewModel, story: StoryItem) {
    var items by remember { mutableStateOf<List<MediaItem>>(emptyList()) }
    var index by remember { mutableIntStateOf(0) }
    val context = LocalContext.current
    LaunchedEffect(story.id) {
        items = vm.repo.storyItems(story.itemIds)
    }
    val music = remember(story.musicPath) {
        story.musicPath?.let { path ->
            ExoPlayer.Builder(context).build().apply {
                setMediaItem(Media3Item.fromUri(path))
                repeatMode = ExoPlayer.REPEAT_MODE_ALL
                prepare()
                playWhenReady = true
            }
        }
    }
    DisposableEffect(music) { onDispose { music?.release() } }

    val current = items.getOrNull(index)
    LaunchedEffect(index, items) {
        if (items.isEmpty()) return@LaunchedEffect
        val duration = if (current?.kind == "video") (current.durationMs.coerceIn(2500, 8000)) else 3500L
        delay(duration)
        if (index < items.lastIndex) index++ else vm.back()
    }

    val zoom = rememberInfiniteTransition(label = "ken")
    val scale by zoom.animateFloat(1f, 1.08f, infiniteRepeatable(tween(3500, easing = LinearEasing), RepeatMode.Restart), label = "z")

    Box(
        Modifier.fillMaxSize().background(Color.Black).pointerInput(items, index) {
            detectTapGestures { offset ->
                if (offset.x < size.width / 3f) {
                    if (index > 0) index--
                } else {
                    if (index < items.lastIndex) index++ else vm.back()
                }
            }
        },
    ) {
        if (current != null) {
            if (current.kind == "video") {
                val player = remember(current.path) {
                    ExoPlayer.Builder(context).build().apply {
                        setMediaItem(Media3Item.fromUri(current.path))
                        volume = if (story.musicPath != null) 0f else 1f
                        prepare()
                        playWhenReady = true
                    }
                }
                DisposableEffect(player) { onDispose { player.release() } }
                AndroidView({ PlayerView(it).apply { this.player = player; useController = false } }, Modifier.fillMaxSize())
            } else {
                AsyncImage(File(current.path), current.name, Modifier.fillMaxSize().scale(scale), contentScale = ContentScale.Crop)
            }
        }
        Column(Modifier.fillMaxWidth().statusBarsPadding().padding(8.dp)) {
            Row(Modifier.fillMaxWidth()) {
                items.forEachIndexed { i, _ ->
                    LinearProgressIndicator(
                        progress = { if (i < index) 1f else if (i == index) 0.6f else 0f },
                        modifier = Modifier.weight(1f).padding(horizontal = 2.dp).height(3.dp),
                        color = Color.White,
                        trackColor = Color.White.copy(alpha = 0.3f),
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { vm.back() }) { Text("Закрыть", color = Color.White) }
                Text(story.title, color = Color.White)
            }
        }
    }
}
