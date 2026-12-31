package com.winegrower.rallery.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.winegrower.rallery.core.MediaItem
import com.winegrower.rallery.core.Order
import com.winegrower.rallery.core.Playlist
import com.winegrower.rallery.core.arranged
import com.winegrower.rallery.core.counted
import com.winegrower.rallery.core.folded
import com.winegrower.rallery.core.found
import com.winegrower.rallery.core.lengthText
import com.winegrower.rallery.core.searchWords
import com.winegrower.rallery.ui.AppViewModel
import com.winegrower.rallery.ui.Screen
import com.winegrower.rallery.ui.theme.Palette
import kotlin.math.max
import kotlin.math.min

private fun Playlist.items(vm: AppViewModel): List<MediaItem> = vm.audio.associateBy { it.id }.let { known -> tracks.mapNotNull(known::get) }

/** All playlists, as a part of the music tab. */
@Composable
fun Playlists(vm: AppViewModel, query: String) {
    var making by remember { mutableStateOf(false) }
    val shown = remember(vm.playlists, query) {
        val words = searchWords(query)
        vm.playlists.filter { list -> words.all { it in list.name.folded() } }
    }
    LazyColumn(Modifier.fillMaxSize()) {
        if (query.isBlank()) {
            item {
                Row(Modifier.fillMaxWidth().clickable { making = true }.padding(16.dp, 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Add, null, Modifier.size(44.dp).padding(6.dp), tint = Palette.rust)
                    Text("Новый плейлист", Modifier.padding(start = 14.dp))
                }
            }
        }
        items(shown, key = { it.id }) { PlaylistRow(vm, it) }
    }
    if (making) RenameDialog("", { making = false }, "Новый плейлист") { making = false; vm.addToPlaylist(null, it, emptyList()) }
}

@Composable
private fun PlaylistRow(vm: AppViewModel, list: Playlist) {
    var menu by remember { mutableStateOf(false) }
    val items = remember(list, vm.audio) { list.items(vm) }
    Row(
        Modifier.fillMaxWidth().clickable { vm.open(Screen.PlaylistTracks(list.id)) }.padding(start = 16.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.AutoMirrored.Filled.PlaylistPlay, null, Modifier.size(44.dp), tint = Palette.rust)
        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
            Text(list.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Small(if (items.isEmpty()) "Пока пусто" else "${counted(items.size, "трек", "трека", "треков")} · ${lengthText(items.sumOf { it.durationMs })}")
        }
        Box {
            IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "Действия") }
            DropdownMenu(menu, { menu = false }) {
                if (items.isNotEmpty()) {
                    DropdownMenuItem({ Text("Играть") }, { menu = false; vm.music.playAll(items, shuffled = false) })
                    DropdownMenuItem({ Text("Вперемешку") }, { menu = false; vm.music.playAll(items, shuffled = true) })
                    DropdownMenuItem({ Text("В конец очереди") }, { menu = false; vm.music.enqueue(items, next = false); vm.notify("Добавлено в очередь") })
                }
                PlaylistActions(vm, list) { menu = false }
            }
        }
    }
}

/** Renaming and deleting. The dialogs outlive the menu, so they belong to the caller's place on the screen. */
@Composable
private fun PlaylistActions(vm: AppViewModel, list: Playlist, onDeleted: () -> Unit = {}, close: () -> Unit) {
    var rename by remember { mutableStateOf(false) }
    var delete by remember { mutableStateOf(false) }
    DropdownMenuItem({ Text("Переименовать") }, { rename = true })
    DropdownMenuItem({ Text("Удалить плейлист") }, { delete = true })
    if (rename) RenameDialog(list.name, { rename = false; close() }) { rename = false; close(); vm.renamePlaylist(list.id, it) }
    if (delete) {
        AlertDialog(
            onDismissRequest = { delete = false; close() },
            confirmButton = { TextButton(onClick = { delete = false; close(); onDeleted(); vm.deletePlaylist(list.id) }) { Text("Удалить") } },
            dismissButton = { TextButton(onClick = { delete = false; close() }) { Text("Отмена") } },
            title = { Text("Удалить «${list.name}»?") },
            text = { Text("Сами песни останутся на телефоне.") },
        )
    }
}

@Composable
fun PlaylistScreen(vm: AppViewModel, id: String) {
    val list = vm.playlists.find { it.id == id } ?: return Nothing("Плейлист удалён")
    val all = remember(list, vm.audio) { list.items(vm) }
    var query by rememberSaveable { mutableStateOf<String?>(null) }
    var menu by remember { mutableStateOf(false) }
    val state = rememberLazyListState()
    val moving = remember(state) { Moving(state) }
    // What was just dragged stays in place until the library says the same.
    LaunchedEffect(all) { if (moving.dragged == null) moving.order = null }
    val shown = moving.order?.takeIf { it.size == all.size && query.isNullOrBlank() } ?: remember(all, query) { all.found(query.orEmpty()) }
    var picked by rememberPicked(shown)
    val playing = vm.music.state.track?.id
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        if (picked.isNotEmpty()) {
            SelectionBar(vm, shown, picked, { close ->
                DropdownMenuItem({ Text("Убрать из плейлиста") }, { close(); vm.removeFromPlaylist(id, picked); picked = emptySet() })
            }) { picked = emptySet() }
        } else {
            ListHeader(list.name, query, { query = it }, "Песня, исполнитель или альбом", { vm.back() }) {
                IconButton(onClick = { vm.open(Screen.PlaylistAdd(id)) }) { Icon(Icons.Filled.Add, "Добавить треки") }
                Box {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "Ещё") }
                    DropdownMenu(menu, { menu = false }) { PlaylistActions(vm, list, onDeleted = { vm.back() }) { menu = false } }
                }
            }
        }
        if (all.isEmpty()) {
            Column(Modifier.fillMaxSize().padding(32.dp), Arrangement.spacedBy(16.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
                Text("Здесь пока пусто")
                Button(onClick = { vm.open(Screen.PlaylistAdd(id)) }) { Text("Добавить треки") }
            }
            return@Column
        }
        if (shown.isEmpty()) return@Column Nothing("Ничего не найдено")
        val latest by rememberUpdatedState(shown)
        val movable = query.isNullOrBlank() && picked.isEmpty() && shown.size > 1
        LazyColumn(Modifier.fillMaxSize(), state) {
            item(key = TOP) { PlayAll(vm, shown) }
            items(shown, key = { it.id }) { track ->
                val held = moving.dragged == track.id
                val place = if (held) Modifier.zIndex(1f).graphicsLayer { translationY = moving.shift } else Modifier.animateItem()
                TrackRow(
                    vm, track, within = null, playing = track.id == playing, selecting = picked.isNotEmpty(), selected = track.id in picked || held,
                    onPlay = { vm.music.play(track, shown) },
                    onPick = { picked = picked.toggled(track.id) },
                    modifier = place,
                    playlist = list,
                    end = if (movable) {
                        { Handle(track, moving, { latest }) { vm.orderPlaylist(id, it) } }
                    } else {
                        null
                    },
                )
            }
        }
        LaunchedEffect(moving.dragged) { if (moving.dragged != null) moving.follow() }
    }
}

/** Takes hold of the row at once: waiting for the finger to move would leave it to the long press that selects. */
@Composable
private fun Handle(track: MediaItem, moving: Moving, shown: () -> List<MediaItem>, onMoved: (List<String>) -> Unit) {
    Icon(
        Icons.Filled.DragHandle,
        "Передвинуть",
        Modifier.size(48.dp).pointerInput(track.id) {
            awaitEachGesture {
                val down = awaitFirstDown()
                down.consume()
                val before = shown()
                moving.start(track.id, before)
                try {
                    drag(down.id) {
                        moving.drag(it.positionChange().y)
                        it.consume()
                    }
                } finally {
                    val after = moving.end()
                    if (after != before.map { it.id }) onMoved(after) else moving.order = null
                }
            }
        }.padding(12.dp),
        tint = Palette.sand,
    )
}

private const val TOP = "top"

/** Moves a row of a list with a finger. */
private class Moving(private val list: LazyListState) {
    /** The rows as they are on the screen, once one of them was moved. */
    var order by mutableStateOf<List<MediaItem>?>(null)
    var dragged by mutableStateOf<String?>(null)
        private set
    /** How far the row is from its place. */
    var shift by mutableFloatStateOf(0f)
        private set

    fun start(id: String, items: List<MediaItem>) {
        order = items
        shift = 0f
        dragged = id
    }

    fun drag(by: Float) {
        shift += by
    }

    /** Swaps the row with the one it was pulled over. */
    private fun settle() {
        val id = dragged ?: return
        val items = order ?: return
        val rows = list.layoutInfo.visibleItemsInfo
        val own = rows.find { it.key == id } ?: return
        val from = items.indexOfFirst { it.id == id }
        // The last swap is not on the screen yet. The first row of the list is the header.
        if (own.index != from + 1) return
        val middle = own.offset + shift + own.size / 2
        val others = rows.filter { it.key != TOP }
        // Beyond the ends of the list, its last or first row counts.
        val over = others.find { middle < it.offset + it.size } ?: others.last()
        if (over.key == id) return
        val to = over.index - 1
        if (to !in items.indices) return
        // The list holds on to its first row; that must not drag the screen along.
        if (own.index == list.firstVisibleItemIndex || over.index == list.firstVisibleItemIndex) {
            list.requestScrollToItem(list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset)
        }
        order = items.toMutableList().apply { add(to, removeAt(from)) }
        shift += own.offset - (if (to > from) over.offset + over.size - own.size else over.offset)
    }

    /** Lets go of the row; returns the new order. */
    fun end(): List<String> {
        dragged = null
        shift = 0f
        return order.orEmpty().map { it.id }
    }

    /** Runs while a row is held: moves it to its new place, and the list along when it is pulled over an edge. */
    suspend fun follow() {
        while (true) {
            withFrameNanos { }
            settle()
            val info = list.layoutInfo
            val own = info.visibleItemsInfo.find { it.key == dragged } ?: continue
            // Begins before the very edge, which a finger can hardly reach.
            val above = own.offset + shift - info.viewportStartOffset - own.size / 2
            val below = own.offset + shift + own.size * 1.5f - info.viewportEndOffset
            val by = if (above < 0) max(above / 5, -24f) else if (below > 0) min(below / 5, 24f) else continue
            // The finger stays where it is, so the row has to go with the list.
            shift += list.scrollBy(by)
        }
    }
}

/** All music to choose from; what is in the playlist already is left out. */
@Composable
fun PlaylistAddScreen(vm: AppViewModel, id: String) {
    val list = vm.playlists.find { it.id == id } ?: return Nothing("Плейлист удалён")
    var query by rememberSaveable { mutableStateOf<String?>(null) }
    var order by rememberOrder("music_order", Order.Name)
    var chosen by remember { mutableStateOf(emptySet<String>()) }
    val rest = remember(vm.audio, list) { list.tracks.toSet().let { own -> vm.audio.filter { it.id !in own } } }
    val shown = remember(rest, query, order) { rest.found(query.orEmpty()).arranged(order) }
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        ListHeader("Добавить треки", query, { query = it }, "Песня, исполнитель или альбом", { vm.back() }) {
            OrderMenu(listOf(Order.Name, Order.New, Order.Length), order) { order = it }
        }
        Box(Modifier.weight(1f)) {
            if (shown.isEmpty()) {
                Nothing(if (query.isNullOrBlank()) "Вся музыка уже здесь" else "Ничего не найдено")
            } else {
                val state = rememberSaveable(order, query, saver = LazyGridState.Saver) { LazyGridState() }
                FileList(shown, order, state, headings = false) { track ->
                    val pick = { chosen = chosen.toggled(track.id) }
                    TrackRow(vm, track, null, playing = false, selecting = true, selected = track.id in chosen, onPlay = pick, onPick = pick) {
                        Checkbox(track.id in chosen, { pick() })
                    }
                }
            }
        }
        Button(
            onClick = {
                // In the order of the list, not of the taps.
                vm.addToPlaylist(id, null, rest.arranged(order).map { it.id }.filter { it in chosen })
                vm.back()
            },
            Modifier.fillMaxWidth().padding(16.dp, 8.dp),
            enabled = chosen.isNotEmpty(),
        ) { Text(if (chosen.isEmpty()) "Выберите треки" else "Добавить: ${chosen.size}") }
    }
}

/** Asks into which playlist the tracks go. */
@Composable
fun PlaylistDialog(vm: AppViewModel) {
    val tracks = vm.forPlaylist ?: return
    var making by remember { mutableStateOf(false) }
    fun put(id: String?, name: String?) {
        vm.forPlaylist = null
        vm.addToPlaylist(id, name, tracks)
    }
    if (making || vm.playlists.isEmpty()) {
        RenameDialog("", { vm.forPlaylist = null }, "Новый плейлист") { put(null, it) }
        return
    }
    AlertDialog(
        onDismissRequest = { vm.forPlaylist = null },
        confirmButton = { TextButton(onClick = { making = true }) { Text("Новый плейлист") } },
        dismissButton = { TextButton(onClick = { vm.forPlaylist = null }) { Text("Отмена") } },
        title = { Text("В какой плейлист?") },
        text = {
            LazyColumn(Modifier.heightIn(max = 360.dp)) {
                items(vm.playlists, key = { it.id }) { list ->
                    Text(list.name, Modifier.fillMaxWidth().clickable { put(list.id, null) }.padding(vertical = 14.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        },
    )
}
