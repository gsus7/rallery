package com.winegrower.rallery.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.winegrower.rallery.core.MediaItem
import com.winegrower.rallery.core.thumbRequest
import com.winegrower.rallery.editor.CollageLayout
import com.winegrower.rallery.ui.AppViewModel
import com.winegrower.rallery.ui.FastScroller
import com.winegrower.rallery.ui.HiddenLock
import com.winegrower.rallery.ui.MediaActions
import com.winegrower.rallery.ui.Screen
import com.winegrower.rallery.ui.theme.Palette
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** A screen opened over a tab passes [onBack]; without a [title] the caller draws the header itself. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun GridScreen(
    vm: AppViewModel,
    title: String?,
    items: List<MediaItem>,
    showStories: Boolean,
    selected: Set<String>? = null,
    onSelect: (String) -> Unit = {},
    onBack: (() -> Unit)? = null,
    onOpen: ((MediaItem) -> Unit)? = null,
    selectionBar: @Composable (picked: Set<String>, close: () -> Unit) -> Unit = { picked, close -> SelectionBar(vm, items, picked, close = close) },
    actions: @Composable () -> Unit = {},
) {
    val context = LocalContext.current
    var search by remember { mutableStateOf(vm.query.isNotEmpty()) }
    val ids = remember(items) { items.map { it.id } }
    // The caller may run its own selection; otherwise a long press starts the common one.
    var picked by remember { mutableStateOf(emptySet<String>()) }
    LaunchedEffect(ids) {
        // Files that left the list must not stay selected.
        if (picked.isNotEmpty()) picked = picked intersect ids.toSet()
    }
    BackHandler(enabled = picked.isNotEmpty()) { picked = emptySet() }
    val marked = selected ?: picked.takeIf { it.isNotEmpty() }
    val toggle: (String) -> Unit = { id ->
        if (selected != null) onSelect(id) else picked = if (id in picked) picked - id else picked + id
    }
    val grouped = remember(items) { groupByDay(items) }
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        if (picked.isNotEmpty()) {
            selectionBar(picked) { picked = emptySet() }
        } else if (onBack != null) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Назад") }
                Text(title.orEmpty(), Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                actions()
            }
        } else if (title != null) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f).padding(start = 8.dp))
                IconButton(onClick = {
                    search = !search
                    // A closed field must not keep filtering the library unnoticed.
                    if (!search && vm.query.isNotEmpty()) vm.search("")
                }) { Icon(Icons.Filled.Search, "Поиск") }
                if (showStories) IconButton(onClick = { vm.open(Screen.Map()) }) { Icon(Icons.Filled.Map, "Карта") }
                IconButton(onClick = { vm.open(Screen.Favorites) }) { Icon(Icons.Filled.Favorite, "Избранное") }
                IconButton(onClick = { vm.open(Screen.People) }) { Icon(Icons.Filled.People, "Люди") }
                IconButton(onClick = { vm.open(Screen.Hidden) }) { Icon(Icons.Filled.VisibilityOff, "Скрытые") }
                if (showStories) MoreMenu(vm) else IconButton(onClick = { vm.startScan() }) { Icon(Icons.Filled.Refresh, "Обновить") }
            }
        }
        if (search && title != null && onBack == null) {
            OutlinedTextField(
                value = vm.query,
                onValueChange = { vm.search(it) },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                placeholder = { Text(if (showStories) "Подпись, текст на фото, город, дата, имя" else "Подпись, имя, папка, дата или город") },
                singleLine = true,
            )
        }
        if (search && showStories && vm.wordsLeft > 0) {
            Text(
                "Текст на фото ещё читается, осталось: ${vm.wordsLeft}",
                Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                color = Palette.sand,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        if (vm.scanning) Text(vm.scanMessage, modifier = Modifier.padding(horizontal = 16.dp), color = Palette.sand)
        if (showStories && vm.stories.isNotEmpty()) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(vm.stories, key = { it.id }) { story ->
                    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.clickable { vm.open(Screen.Story(story)) }) {
                        AsyncImage(
                            model = File(story.coverPath),
                            contentDescription = story.title,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.size(72.dp).clip(CircleShape).border(2.dp, Palette.rust, CircleShape),
                        )
                        Text(story.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall, modifier = Modifier.size(width = 76.dp, height = 32.dp))
                    }
                }
            }
        }
        if (showStories && title != null && vm.backupDue && picked.isEmpty() && !search) BackupReminder(vm)
        else if (showStories && title != null && vm.stories.isNotEmpty() && !vm.noticesOffered && picked.isEmpty() && !search) NoticeOffer(vm)
        if (items.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("Пока пусто") }
        } else {
            val gridState = rememberLazyGridState()
            // Position of every date header, to name the place under the fast-scroll handle.
            val starts = remember(grouped) { grouped.runningFold(0) { at, (_, group) -> at + group.size + 1 }.dropLast(1) }
            Box(Modifier.fillMaxSize()) {
                LazyVerticalGrid(columns = GridCells.Adaptive(108.dp), state = gridState, modifier = Modifier.fillMaxSize()) {
                    grouped.forEach { (day, group) ->
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            val dayIds = remember(group) { group.map { it.id }.toSet() }
                            // While selecting, a tap on the date takes the whole day.
                            val pickDay = Modifier.clickable {
                                picked = if (picked.containsAll(dayIds)) picked - dayIds else picked + dayIds
                            }
                            Text(
                                day,
                                modifier = (if (picked.isNotEmpty()) pickDay else Modifier).padding(12.dp, 10.dp, 12.dp, 4.dp),
                                color = Palette.sand,
                            )
                        }
                        items(group, key = { it.id }) { item ->
                            Box(
                                Modifier
                                    .padding(2.dp)
                                    .aspectRatio(1f)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(Palette.card)
                                    .combinedClickable(
                                        onClick = {
                                            if (marked != null) toggle(item.id)
                                            else if (onOpen != null) onOpen(item)
                                            else if (item.kind == "document") vm.open(Screen.Document(item))
                                            else if (item.kind == "audio") vm.music.play(item, items.filter { it.kind == "audio" })
                                            else vm.open(Screen.Viewer(ids, ids.indexOf(item.id).coerceAtLeast(0)))
                                        },
                                        onLongClick = { toggle(item.id) },
                                    ),
                            ) {
                                if (item.kind == "image" || item.kind == "video") {
                                    AsyncImage(remember(item) { thumbRequest(context, item) }, item.name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                                } else {
                                    Text(item.name, Modifier.padding(8.dp).align(Alignment.Center), maxLines = 4, overflow = TextOverflow.Ellipsis)
                                }
                                if (item.favorite) {
                                    Icon(Icons.Filled.Favorite, null, tint = Palette.danger, modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).size(16.dp))
                                }
                                if (marked != null && item.id in marked) {
                                    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f)), contentAlignment = Alignment.Center) {
                                        Icon(Icons.Filled.CheckCircle, "Выбрано", tint = Color.White)
                                    }
                                }
                                if (item.kind == "video") {
                                    Text("▶", color = Color.White, modifier = Modifier.align(Alignment.BottomStart).padding(6.dp))
                                }
                            }
                        }
                    }
                }
                FastScroller(gridState) { index ->
                    val found = starts.binarySearch(index)
                    grouped[(if (found >= 0) found else -found - 2).coerceIn(grouped.indices)].first
                }
            }
        }
    }
}

@Composable
private fun MoreMenu(vm: AppViewModel) {
    var notices by remember { mutableStateOf(false) }
    if (notices) NoticeDialog(vm) { notices = false }
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.Filled.MoreVert, "Ещё") }
        DropdownMenu(open, { open = false }) {
            DropdownMenuItem({ Text("Похожие фото") }, { open = false; vm.open(Screen.Similar) })
            if (vm.undated.isNotEmpty()) DropdownMenuItem({ Text("Без даты съёмки: ${vm.undated.size}") }, { open = false; vm.open(Screen.Undated) })
            DropdownMenuItem({ Text("Уведомления о сторис") }, { open = false; notices = true })
            DropdownMenuItem({ Text("Резервная копия") }, { open = false; vm.open(Screen.Backup) })
            DropdownMenuItem({ Text("Обновить") }, { open = false; vm.startScan() })
        }
    }
}

@Composable
fun SelectionBar(vm: AppViewModel, items: List<MediaItem>, picked: Set<String>, more: @Composable (close: () -> Unit) -> Unit = {}, close: () -> Unit) {
    val context = LocalContext.current
    val chosen = remember(items, picked) { items.filter { it.id in picked } }
    val favorite = chosen.any { !it.favorite }
    val hide = chosen.any { !it.hidden }
    var menu by remember { mutableStateOf(false) }
    var redate by remember { mutableStateOf(false) }
    var captioning by remember { mutableStateOf(false) }
    if (redate) DateDialog(vm, chosen, { redate = false }) { redate = false; close() }
    if (captioning) CaptionDialog(chosen, { captioning = false }) { vm.caption(picked, it); captioning = false; close() }
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = close) { Icon(Icons.Filled.Close, "Отменить выбор") }
        Text("${chosen.size}", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
        IconButton(onClick = {
            runCatching { MediaActions.share(context, chosen) }
                .onSuccess { close() }
                .onFailure { vm.notify("Не удалось отправить: возможно, выбрано слишком много файлов") }
        }) { Icon(Icons.Filled.Share, "Поделиться") }
        IconButton(onClick = { vm.favorite(picked, favorite); close() }) {
            Icon(if (favorite) Icons.Filled.FavoriteBorder else Icons.Filled.Favorite, if (favorite) "В избранное" else "Убрать из избранного")
        }
        IconButton(onClick = { vm.trash(picked); close() }) { Icon(Icons.Filled.Delete, "В корзину") }
        // A narrow phone has no room for more icons.
        Box {
            IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "Ещё") }
            DropdownMenu(menu, { menu = false }) {
                if (chosen.all { it.kind == "image" }) {
                    DropdownMenuItem({ Text("Сделать коллаж") }, {
                        menu = false
                        if (chosen.size in CollageLayout.MIN..CollageLayout.MAX) {
                            vm.open(Screen.Collage(chosen))
                            close()
                        } else {
                            vm.notify("Для коллажа выберите от ${CollageLayout.MIN} до ${CollageLayout.MAX} фото")
                        }
                    })
                }
                if (chosen.all { it.kind == "image" || it.kind == "video" }) {
                    DropdownMenuItem({ Text("Изменить дату") }, { menu = false; redate = true })
                    DropdownMenuItem({ Text("Подписать") }, { menu = false; captioning = true })
                    DropdownMenuItem({ Text("В сейф") }, { menu = false; vm.toSafe(chosen); close() })
                }
                if (chosen.all { it.kind == "audio" }) {
                    DropdownMenuItem({ Text("В плейлист…") }, { menu = false; vm.forPlaylist = chosen.map { it.id }; close() })
                }
                more { menu = false }
                DropdownMenuItem({ Text(if (hide) "Скрыть" else "Показать") }, { menu = false; vm.hide(picked, hide); close() })
            }
        }
    }
}

/** Items come sorted by date, so the day boundaries are computed once per day, not per item. */
private fun groupByDay(items: List<MediaItem>): List<Pair<String, List<MediaItem>>> {
    val zone = ZoneId.systemDefault()
    val days = LinkedHashMap<LocalDate, MutableList<MediaItem>>()
    var start = 0L
    var end = 0L
    var group = mutableListOf<MediaItem>()
    for (item in items) {
        val ms = if (item.taken > 10_000_000_000) item.taken else item.taken * 1000
        if (ms !in start until end) {
            val day = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()
            start = day.atStartOfDay(zone).toInstant().toEpochMilli()
            end = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
            group = days.getOrPut(day) { mutableListOf() }
        }
        group.add(item)
    }
    val format = DateTimeFormatter.ofPattern("d MMMM yyyy", Locale("ru"))
    return days.map { (day, list) -> day.format(format) to list }
}

/** Whether hidden files are locked. It can be seen only from the inside, so nobody else turns it off. */
@Composable
fun HiddenMenu(lock: HiddenLock) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) { Icon(if (lock.active) Icons.Filled.Lock else Icons.Filled.LockOpen, "Защита") }
        DropdownMenu(open, { open = false }) {
            if (lock.available) {
                DropdownMenuItem(
                    { Text("Спрашивать отпечаток или код") },
                    // What was opened without the lock stays open until it is left.
                    { if (!lock.enabled) lock.opened = true; lock.enable(!lock.enabled) },
                    trailingIcon = { Checkbox(lock.enabled, null) },
                )
            } else {
                Text("Чтобы закрыть этот раздел, включите блокировку экрана в настройках телефона", Modifier.width(260.dp).padding(16.dp, 8.dp))
            }
        }
    }
}
