package com.winegrower.rallery.ui.screens

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.winegrower.rallery.core.FileGroup
import com.winegrower.rallery.core.GroupBy
import com.winegrower.rallery.core.MediaItem
import com.winegrower.rallery.core.Order
import com.winegrower.rallery.core.Playlist
import com.winegrower.rallery.core.arranged
import com.winegrower.rallery.core.clock
import com.winegrower.rallery.core.counted
import com.winegrower.rallery.core.found
import com.winegrower.rallery.core.groupKey
import com.winegrower.rallery.core.grouped
import com.winegrower.rallery.core.groupsFound
import com.winegrower.rallery.core.lengthText
import com.winegrower.rallery.core.thumbRequest
import com.winegrower.rallery.ui.AppViewModel
import com.winegrower.rallery.ui.MediaActions
import com.winegrower.rallery.ui.Screen
import com.winegrower.rallery.ui.theme.Palette

private const val TRACKS = "tracks"
private const val PLAYLISTS = "playlists"
private const val FAVORITES = "favorites"
private val ORDERS = listOf(Order.Name, Order.New, Order.Length)
private val GROUPS = listOf(GroupBy.Artist to "Исполнители", GroupBy.Album to "Альбомы", GroupBy.Folder to "Папки")

@Composable
fun AudioScreen(vm: AppViewModel) {
    var chosen by rememberSaveable { mutableStateOf(TRACKS) }
    var query by rememberSaveable { mutableStateOf<String?>(null) }
    var order by rememberOrder("music_order", Order.Name)
    val options = remember(vm.audio) {
        buildList {
            add(TRACKS to "Треки")
            add(PLAYLISTS to "Плейлисты")
            for ((by, label) in GROUPS) add(by.name to label)
            if (vm.audio.any { it.favorite }) add(FAVORITES to "Избранное")
        }
    }
    val view = if (options.any { it.first == chosen }) chosen else TRACKS
    val by = GroupBy.entries.find { it.name == view }
    val shown = remember(vm.audio, view, query, order) {
        if (by != null || view == PLAYLISTS) emptyList() else vm.audio.filter { view == TRACKS || it.favorite }.found(query.orEmpty()).arranged(order)
    }
    var picked by rememberPicked(shown)
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        if (picked.isNotEmpty()) {
            SelectionBar(vm, shown, picked) { picked = emptySet() }
        } else {
            val hint = when (by) {
                GroupBy.Artist -> "Исполнитель"
                GroupBy.Album -> "Альбом или исполнитель"
                GroupBy.Folder -> "Название папки"
                null -> if (view == PLAYLISTS) "Название плейлиста" else "Песня, исполнитель или альбом"
            }
            ListHeader("Музыка", query, { query = it }, hint, onBack = null) {
                if (by == null && view != PLAYLISTS) OrderMenu(ORDERS, order) { order = it }
                LibraryMenu(vm) { close -> DropdownMenuItem({ Text("Эквалайзер") }, { close(); vm.open(Screen.Equalizer) }) }
            }
        }
        if (vm.scanning && vm.audio.isEmpty()) Text(vm.scanMessage, Modifier.padding(horizontal = 16.dp), color = Palette.sand)
        if (picked.isEmpty()) Chips(options, view) { chosen = it }
        if (view == PLAYLISTS) return@Column Playlists(vm, query.orEmpty())
        if (by != null) {
            val groups = remember(vm.audio, by, query) { vm.audio.grouped(by).groupsFound(query.orEmpty()) }
            if (groups.isEmpty()) return@Column Nothing(if (query.isNullOrBlank()) "Музыки пока нет" else "Ничего не найдено")
            // Every way of grouping has a scroll position of its own.
            val state = rememberSaveable(by, query, saver = LazyListState.Saver) { LazyListState() }
            LazyColumn(Modifier.fillMaxSize(), state) { items(groups, key = { it.key }) { GroupRow(vm, by, it) } }
            return@Column
        }
        if (shown.isEmpty()) return@Column Nothing(if (query.isNullOrBlank()) "Музыки пока нет" else "Ничего не найдено")
        val state = rememberSaveable(view, order, query, saver = LazyGridState.Saver) { LazyGridState() }
        TrackList(vm, shown, order, state, picked, within = null) { picked = it }
    }
}

/** The music of one artist, album or folder. */
@Composable
fun TracksScreen(vm: AppViewModel, screen: Screen.Tracks) {
    var query by rememberSaveable { mutableStateOf<String?>(null) }
    // An album has an order of its own.
    var order by rememberOrder("music_order", Order.Name)
    val sortable = screen.by != GroupBy.Album
    val all = remember(vm.audio, screen) { vm.audio.filter { it.groupKey(screen.by) == screen.key }.grouped(screen.by).firstOrNull()?.items.orEmpty() }
    val shown = remember(all, query, order) { all.found(query.orEmpty()).let { if (sortable) it.arranged(order) else it } }
    var picked by rememberPicked(shown)
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        if (picked.isNotEmpty()) {
            SelectionBar(vm, shown, picked) { picked = emptySet() }
        } else {
            ListHeader(screen.title, query, { query = it }, "Песня, исполнитель или альбом", { vm.back() }) {
                if (sortable) OrderMenu(ORDERS, order) { order = it }
            }
        }
        if (shown.isEmpty()) return@Column Nothing(if (query.isNullOrBlank()) "Здесь пусто" else "Ничего не найдено")
        val state = rememberSaveable(order, query, saver = LazyGridState.Saver) { LazyGridState() }
        TrackList(vm, shown, order, state, picked, within = screen.by) { picked = it }
    }
}

@Composable
private fun TrackList(vm: AppViewModel, tracks: List<MediaItem>, order: Order, state: LazyGridState, picked: Set<String>, within: GroupBy?, onPick: (Set<String>) -> Unit) {
    val playing = vm.music.state.track?.id
    FileList(tracks, order, state, headings = false, top = { PlayAll(vm, tracks) }) { track ->
        TrackRow(vm, track, within, playing = track.id == playing, selecting = picked.isNotEmpty(), selected = track.id in picked, { vm.music.play(track, tracks) }, { onPick(picked.toggled(track.id)) })
    }
}

/** How much there is, and buttons that play it. */
@Composable
fun PlayAll(vm: AppViewModel, tracks: List<MediaItem>) {
    Row(Modifier.fillMaxWidth().padding(16.dp, 4.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(counted(tracks.size, "трек", "трека", "треков"))
            Small(remember(tracks) { lengthText(tracks.sumOf { it.durationMs }) })
        }
        OutlinedButton(onClick = { vm.music.playAll(tracks, shuffled = true) }) { Icon(Icons.Filled.Shuffle, "Вперемешку") }
        Button(onClick = { vm.music.playAll(tracks, shuffled = false) }) {
            Icon(Icons.Filled.PlayArrow, null)
            Text("Играть")
        }
    }
}

/** [playlist] is the one the row stands in; [end] goes after the menu. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TrackRow(
    vm: AppViewModel,
    track: MediaItem,
    within: GroupBy?,
    playing: Boolean,
    selecting: Boolean,
    selected: Boolean,
    onPlay: () -> Unit,
    onPick: () -> Unit,
    modifier: Modifier = Modifier,
    playlist: Playlist? = null,
    end: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier
            .fillMaxWidth()
            .background(if (selected) Palette.card else Color.Transparent)
            .combinedClickable(onClick = { if (selecting) onPick() else onPlay() }, onLongClick = onPick)
            .padding(start = 16.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TrackCover(track, Icons.Filled.MusicNote, RoundedCornerShape(8.dp)) {
            if (selected) Shade { Icon(Icons.Filled.CheckCircle, "Выбрано", tint = Color.White) }
            else if (playing) Shade { Icon(Icons.AutoMirrored.Filled.VolumeUp, "Сейчас играет", tint = Color.White) }
        }
        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
            Text(track.name, maxLines = 1, overflow = TextOverflow.Ellipsis, color = if (playing) Palette.rust else Color.Unspecified)
            // What the title of the screen says already is not repeated.
            val about = listOf(track.artist.takeIf { within != GroupBy.Artist }, track.album.takeIf { within != GroupBy.Album }).filter { !it.isNullOrEmpty() }
            Small(about.joinToString(" · ").ifEmpty { track.bucket })
        }
        if (track.favorite) Icon(Icons.Filled.Favorite, "В избранном", Modifier.size(16.dp), tint = Palette.danger)
        if (track.durationMs > 0) Text(clock(track.durationMs), Modifier.padding(start = 8.dp), style = MaterialTheme.typography.bodySmall)
        if (!selecting) TrackMenu(vm, track, within, playlist) else if (end == null) Box(Modifier.size(48.dp))
        end?.invoke()
    }
}

@Composable
private fun Shade(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.5f)), contentAlignment = Alignment.Center) { content() }
}

@Composable
private fun TrackCover(track: MediaItem, icon: ImageVector, shape: Shape, over: @Composable () -> Unit = {}) {
    val context = LocalContext.current
    Box(Modifier.size(44.dp).clip(shape).background(Palette.card), contentAlignment = Alignment.Center) {
        Icon(icon, null, Modifier.size(22.dp), tint = Palette.rust)
        AsyncImage(remember(track.id, track.mtime) { thumbRequest(context, track) }, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        over()
    }
}

@Composable
private fun TrackMenu(vm: AppViewModel, track: MediaItem, within: GroupBy?, playlist: Playlist?) {
    val context = LocalContext.current
    var open by remember { mutableStateOf(false) }
    fun show(by: GroupBy, title: String) = vm.open(Screen.Tracks(by, track.groupKey(by), title))
    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.Filled.MoreVert, "Действия") }
        DropdownMenu(open, { open = false }) {
            DropdownMenuItem({ Text("Играть следующим") }, { open = false; vm.music.enqueue(listOf(track), next = true); vm.notify("Будет следующим") })
            DropdownMenuItem({ Text("В конец очереди") }, { open = false; vm.music.enqueue(listOf(track), next = false); vm.notify("Добавлено в очередь") })
            DropdownMenuItem({ Text(if (track.favorite) "Убрать из избранного" else "В избранное") }, { open = false; vm.favorite(listOf(track.id), !track.favorite) })
            DropdownMenuItem({ Text("В плейлист…") }, { open = false; vm.forPlaylist = listOf(track.id) })
            if (playlist != null) DropdownMenuItem({ Text("Убрать из плейлиста") }, { open = false; vm.removeFromPlaylist(playlist.id, listOf(track.id)) })
            if (within != GroupBy.Artist && track.artist.isNotEmpty()) DropdownMenuItem({ Text("К исполнителю") }, { open = false; show(GroupBy.Artist, track.artist) })
            if (within != GroupBy.Album && track.album.isNotEmpty()) DropdownMenuItem({ Text("К альбому") }, { open = false; show(GroupBy.Album, track.album) })
            if (within != GroupBy.Folder) DropdownMenuItem({ Text("К папке") }, { open = false; show(GroupBy.Folder, track.bucket) })
            DropdownMenuItem({ Text("Поделиться") }, { open = false; MediaActions.share(context, listOf(track)) })
            val stories by produceState(true) { value = vm.repo.trackStoryEnabled(track.id).optBoolean("enabled", true) }
            DropdownMenuItem({ Text(if (stories) "Не использовать в сторис" else "Использовать в сторис") }, { open = false; vm.setTrackStories(track.id, !stories) })
            DropdownMenuItem({ Text("В корзину") }, { open = false; vm.trash(listOf(track.id)) })
        }
    }
}

@Composable
private fun GroupRow(vm: AppViewModel, by: GroupBy, group: FileGroup) {
    var menu by remember { mutableStateOf(false) }
    val stories = by != GroupBy.Folder || vm.audioFolders.none { it.path == group.key && !it.storiesEnabled }
    Row(
        Modifier.fillMaxWidth().clickable { vm.open(Screen.Tracks(by, group.key, group.title)) }.padding(start = 16.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        when (by) {
            GroupBy.Artist -> TrackCover(group.items.first(), Icons.Filled.Person, CircleShape)
            GroupBy.Album -> TrackCover(group.items.first(), Icons.Filled.Album, RoundedCornerShape(8.dp))
            GroupBy.Folder -> Icon(Icons.Filled.Folder, null, Modifier.size(44.dp), tint = Palette.rust)
        }
        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
            Text(group.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val count = counted(group.items.size, "трек", "трека", "треков")
            Small(listOf(count, group.about, if (stories) "" else "не для сторис").filter { it.isNotEmpty() }.joinToString(" · "))
        }
        Box {
            IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "Действия") }
            DropdownMenu(menu, { menu = false }) {
                DropdownMenuItem({ Text("Играть") }, { menu = false; vm.music.playAll(group.items, shuffled = false) })
                DropdownMenuItem({ Text("Вперемешку") }, { menu = false; vm.music.playAll(group.items, shuffled = true) })
                DropdownMenuItem({ Text("В конец очереди") }, { menu = false; vm.music.enqueue(group.items, next = false); vm.notify("Добавлено в очередь") })
                DropdownMenuItem({ Text("В плейлист…") }, { menu = false; vm.forPlaylist = group.items.map { it.id } })
                if (by == GroupBy.Folder) {
                    DropdownMenuItem({ Text(if (stories) "Не использовать в сторис" else "Использовать в сторис") }, { menu = false; vm.setFolderStories(group.key, !stories) })
                }
            }
        }
    }
}

@Composable
fun EqualizerScreen(vm: AppViewModel) {
    val eq = vm.music.equalizer
    Column(Modifier.fillMaxSize().statusBarsPadding().padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { vm.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Назад") }
            Text("Эквалайзер", style = MaterialTheme.typography.headlineSmall)
        }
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
