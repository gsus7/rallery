package com.winegrower.rallery.ui.screens

import android.content.Context
import android.net.Uri
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.videoFrameMillis
import coil.size.Scale
import com.winegrower.rallery.audio.PLAYBACK_AUDIO
import com.winegrower.rallery.core.MediaItem
import com.winegrower.rallery.core.StoryItem
import com.winegrower.rallery.ui.AppViewModel
import com.winegrower.rallery.ui.Film
import com.winegrower.rallery.ui.MediaActions
import com.winegrower.rallery.ui.theme.Palette
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import java.io.File
import androidx.media3.common.MediaItem as Media3Item

private const val PHOTO_MS = 3500L
private const val FADE_MS = 350

/** A story page that is ready to be shown: a decoded photo or the first frame of a video. */
private class Slide(val index: Int, val item: MediaItem, val image: ImageBitmap)

/** Decodes the neighbours of the current page ahead of time. */
private class SlideLoader(private val context: Context, private val scope: CoroutineScope, private val items: List<MediaItem>) {
    private val loading = HashMap<Int, Deferred<ImageBitmap?>>()

    suspend fun load(index: Int): Slide? {
        val image = request(index).await() ?: return null
        return Slide(index, items[index], image)
    }

    fun prepareAround(index: Int) {
        val near = (index - 1..index + 2).filter { it in items.indices }
        loading.keys.filter { it !in near }.forEach { loading.remove(it)?.cancel() }
        near.forEach { request(it) }
    }

    private fun request(index: Int) = loading.getOrPut(index) {
        scope.async {
            val item = items[index]
            val screen = context.resources.displayMetrics
            val request = ImageRequest.Builder(context)
                .data(File(item.path))
                .size(screen.widthPixels, screen.heightPixels)
                .scale(if (item.kind == "video") Scale.FIT else Scale.FILL)
                .videoFrameMillis(0)
                .build()
            val drawable = context.imageLoader.execute(request).drawable
            runCatching { drawable?.toBitmap()?.asImageBitmap() }.getOrNull()
        }
    }
}

@Composable
fun StoryPlayerScreen(vm: AppViewModel, story: StoryItem) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var items by remember { mutableStateOf<List<MediaItem>>(emptyList()) }
    var wanted by rememberSaveable { mutableIntStateOf(0) }
    var shown by remember { mutableStateOf<Slide?>(null) }
    // Stays underneath until the new page has fully appeared, so there is never a black gap.
    var leaving by remember { mutableStateOf<Slide?>(null) }
    var forward by remember { mutableStateOf(true) }
    // A touch stops the page at once, but the sound only when it lasts: a tap that turns the page must not cut the music.
    var held by remember { mutableStateOf(false) }
    var paused by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(story.id) {
        items = vm.repo.storyItems(story.itemIds).filter { !it.trashed }
        if (items.isEmpty()) vm.back()
    }
    val loader = remember(items) { SlideLoader(context, scope, items) }

    fun step(by: Int) {
        forward = by > 0
        val next = wanted + by
        if (next > items.lastIndex) vm.back() else wanted = next.coerceAtLeast(0)
    }

    var musicPath by rememberSaveable { mutableStateOf(story.musicPath) }
    // The page waits while music is chosen, but the music plays on: it has to be heard.
    var choosing by rememberSaveable { mutableStateOf(false) }
    val filming = vm.film != null
    val music = remember(musicPath) {
        musicPath?.let { path ->
            ExoPlayer.Builder(context).setAudioAttributes(PLAYBACK_AUDIO, true).build().apply {
                setMediaItem(Media3Item.fromUri(Uri.fromFile(File(path))))
                repeatMode = Player.REPEAT_MODE_ALL
                prepare()
            }
        }
    }
    var visible by remember { mutableStateOf(true) }
    LifecycleStartEffect(Unit) {
        visible = true
        onStopOrDispose { visible = false }
    }
    DisposableEffect(music) { onDispose { music?.release() } }
    LaunchedEffect(music, paused, visible, filming) { music?.playWhenReady = !paused && visible && !filming }
    val waiting by rememberUpdatedState(choosing || filming)

    // Half of it is enough: whoever leaves then has seen what it is about. A slideshow is no story.
    val seen = items.isNotEmpty() && (wanted + 1) * 2 >= items.size && story.id != "slideshow"
    LaunchedEffect(seen) { if (seen) vm.storySeen(story) }

    LaunchedEffect(wanted, items) {
        if (items.isEmpty()) return@LaunchedEffect
        val slide = loader.load(wanted)
        if (slide == null) {
            // Unreadable file: go on in the same direction.
            if (!forward && wanted == 0) forward = true
            step(if (forward) 1 else -1)
            return@LaunchedEffect
        }
        loader.prepareAround(wanted)
        if (slide.index != shown?.index) {
            leaving = shown
            shown = slide
        }
        progress = 0f
        val length = if (slide.item.kind == "video") slide.item.durationMs.coerceIn(2500, 15_000) else PHOTO_MS
        var played = 0L
        var last = withFrameMillis { it }
        while (played < length) {
            val now = withFrameMillis { it }
            if (!held && !waiting && visible) played += now - last
            last = now
            progress = played / length.toFloat()
        }
        step(1)
    }

    Box(
        Modifier.fillMaxSize().background(Color.Black).pointerInput(items) {
            detectTapGestures(
                // Holding a finger stops the story, like everywhere else.
                onPress = {
                    held = true
                    tryAwaitRelease()
                    held = false
                    paused = false
                },
                onLongPress = { paused = true },
                onTap = { step(if (it.x < size.width / 3f) -1 else 1) },
            )
        },
    ) {
        for (slide in listOfNotNull(leaving, shown)) {
            key(slide.index) {
                SlideView(slide, first = leaving == null, playing = slide === shown && !paused && !waiting && visible, silent = music != null) {
                    if (slide === shown) leaving = null
                }
            }
        }
        Column(Modifier.fillMaxWidth().background(Color(0x55000000)).statusBarsPadding().padding(8.dp)) {
            Row(Modifier.fillMaxWidth()) {
                items.indices.forEach { i ->
                    LinearProgressIndicator(
                        progress = { if (i < wanted) 1f else if (i == wanted) progress.coerceIn(0f, 1f) else 0f },
                        modifier = Modifier.weight(1f).padding(horizontal = 1.dp).height(3.dp),
                        color = Color.White,
                        trackColor = Color.White.copy(alpha = 0.3f),
                        gapSize = 0.dp,
                        drawStopIndicator = {},
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { vm.back() }) { Text("Закрыть", color = Color.White) }
                Text(story.title, Modifier.weight(1f), color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                TextButton(onClick = { choosing = true }) { Text("Музыка", color = Color.White) }
                IconButton(onClick = { vm.saveFilm(story.title, items, musicPath) }, enabled = items.isNotEmpty()) {
                    Icon(Icons.Filled.Movie, "Сохранить как видео", tint = Color.White)
                }
            }
        }
        vm.film?.let { FilmDialog(vm, it) }
        if (choosing) {
            MusicSheet(vm, musicPath, { choosing = false }) { path ->
                musicPath = path
                if (story.id != "slideshow") vm.chooseStoryMusic(story, path)
            }
        }
    }
}

@Composable
private fun FilmDialog(vm: AppViewModel, film: Film) {
    val context = LocalContext.current
    val view = LocalView.current
    val file = film.file
    // A phone that falls asleep would stop the work.
    DisposableEffect(file == null) {
        view.keepScreenOn = file == null
        onDispose { view.keepScreenOn = false }
    }
    AlertDialog(
        onDismissRequest = { if (file != null) vm.closeFilm() },
        confirmButton = {
            if (file != null) TextButton(onClick = { MediaActions.shareFile(context, file, "video/mp4"); vm.closeFilm() }) { Text("Поделиться") }
        },
        dismissButton = { TextButton(onClick = { vm.closeFilm() }) { Text(if (file == null) "Отмена" else "Закрыть") } },
        title = { Text(if (file == null) "Собираю видео" else "Видео готово") },
        text = {
            Column {
                if (file == null) {
                    LinearProgressIndicator(progress = { film.progress }, modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp))
                    Text("${(film.progress * 100).toInt()}%. Не сворачивайте приложение, пока видео не готово.")
                } else {
                    Text("Сохранено в Movies/Rallery: ${file.name}")
                }
            }
        },
    )
}

/** Every tap is heard at once; the list stays open until it is closed. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MusicSheet(vm: AppViewModel, current: String?, onClose: () -> Unit, onChoose: (String?) -> Unit) {
    // Not the list of the audio tab: a search there would thin it out.
    var tracks by remember { mutableStateOf<List<MediaItem>?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(Unit) { tracks = runCatching { vm.repo.list("audio").items.sortedBy { it.name.lowercase() } }.getOrDefault(emptyList()) }
    val all = tracks ?: return
    val shown = remember(all, query) { all.filter { it.name.contains(query.trim(), true) || it.bucket.contains(query.trim(), true) } }
    ModalBottomSheet(onDismissRequest = onClose) {
        if (all.size > 8) {
            OutlinedTextField(
                query,
                { query = it },
                Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                placeholder = { Text("Название или папка") },
                singleLine = true,
            )
        }
        LazyColumn(Modifier.fillMaxWidth()) {
            item { TrackRow("Без музыки", "", current == null) { onChoose(null) } }
            items(shown, key = { it.id }) { track -> TrackRow(track.name, track.bucket, track.path == current) { onChoose(track.path) } }
        }
        if (all.isEmpty()) Text("На телефоне не нашлось музыки", Modifier.padding(16.dp))
    }
}

@Composable
private fun TrackRow(name: String, folder: String, current: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().selectable(current, onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(name, color = if (current) Palette.rust else Color.Unspecified, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (folder.isNotEmpty()) Text(folder, color = Palette.sand, style = MaterialTheme.typography.bodySmall, maxLines = 1)
        }
        if (current) Icon(Icons.Filled.Check, "Выбрано", tint = Palette.rust)
    }
}

/** Fades in over whatever is below; the very [first] page appears at once. */
@Composable
private fun SlideView(slide: Slide, first: Boolean, playing: Boolean, silent: Boolean, onAppeared: () -> Unit) {
    val alpha = remember { Animatable(if (first) 1f else 0f) }
    val zoom = remember { Animatable(1f) }
    var appeared by remember { mutableStateOf(false) }
    var started by remember { mutableStateOf(false) }
    val video = slide.item.kind == "video"
    LaunchedEffect(slide) {
        alpha.animateTo(1f, tween(FADE_MS))
        appeared = true
        onAppeared()
    }
    if (!video) {
        LaunchedEffect(Unit) { zoom.animateTo(1.08f, tween((PHOTO_MS + FADE_MS).toInt(), easing = LinearEasing)) }
    }
    // The player's surface cannot fade, so it starts underneath once the first frame has covered the screen.
    if (video && appeared) StoryVideo(slide.item, playing, silent) { started = true }
    if (!started) {
        Box(Modifier.fillMaxSize().graphicsLayer { this.alpha = alpha.value }.background(Color.Black)) {
            Image(
                slide.image,
                slide.item.name,
                Modifier.fillMaxSize().graphicsLayer { scaleX = zoom.value; scaleY = zoom.value },
                contentScale = if (video) ContentScale.Fit else ContentScale.Crop,
            )
        }
    }
}

@Composable
private fun StoryVideo(item: MediaItem, playing: Boolean, silent: Boolean, onFirstFrame: () -> Unit) {
    val context = LocalContext.current
    val player = remember(item.path) {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(Media3Item.fromUri(Uri.fromFile(File(item.path))))
            addListener(object : Player.Listener {
                override fun onRenderedFirstFrame() = onFirstFrame()
            })
            prepare()
        }
    }
    DisposableEffect(player) { onDispose { player.release() } }
    LaunchedEffect(player, silent) {
        player.setAudioAttributes(PLAYBACK_AUDIO, !silent)
        player.volume = if (silent) 0f else 1f
    }
    LaunchedEffect(player, playing) { player.playWhenReady = playing }
    AndroidView({ PlayerView(it).apply { this.player = player; useController = false } }, Modifier.fillMaxSize())
}
