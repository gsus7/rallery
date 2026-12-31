package com.winegrower.rallery.ui.screens

import android.os.Environment
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.QrCode
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.media3.common.MediaItem as Media3Item
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import coil.imageLoader
import com.winegrower.rallery.audio.PLAYBACK_AUDIO
import com.winegrower.rallery.core.Find
import com.winegrower.rallery.core.MediaItem
import com.winegrower.rallery.core.findInText
import com.winegrower.rallery.core.readCodes
import com.winegrower.rallery.core.thumbRequest
import com.winegrower.rallery.safe.SAFE_ID
import com.winegrower.rallery.ui.AppViewModel
import com.winegrower.rallery.ui.MediaActions
import com.winegrower.rallery.ui.Screen
import com.winegrower.rallery.ui.ZoomableImage
import com.winegrower.rallery.ui.theme.Palette
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun ViewerScreen(vm: AppViewModel, screen: Screen.Viewer) {
    val items by remember(vm, screen) {
        derivedStateOf {
            val byId = HashMap<String, MediaItem>()
            for (list in listOf(vm.photos, vm.videos, vm.favorites, vm.hidden)) {
                for (entry in list) byId.putIfAbsent(entry.id, entry)
            }
            screen.ids.mapNotNull { byId[it] }
        }
    }
    if (items.isEmpty()) {
        Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) { Text("Нет файла") }
        return
    }
    val pager = rememberPagerState(initialPage = screen.index.coerceIn(0, items.lastIndex), pageCount = { items.size })
    var chrome by remember { mutableStateOf(true) }
    var menu by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf(false) }
    var rename by remember { mutableStateOf(false) }
    var redate by remember { mutableStateOf<MediaItem?>(null) }
    var captioned by remember { mutableStateOf<MediaItem?>(null) }
    var words by remember { mutableStateOf<MediaItem?>(null) }
    var dest by remember { mutableStateOf<String?>(null) }
    val item = items[pager.currentPage.coerceAtMost(items.lastIndex)]
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    // Warm up thumbnails beyond the composed neighbours so fast swiping never lands on a black page.
    LaunchedEffect(pager.currentPage) {
        for (distance in 2..4) {
            for (page in listOf(pager.currentPage + distance, pager.currentPage - distance)) {
                items.getOrNull(page)?.let { context.imageLoader.enqueue(thumbRequest(context, it)) }
            }
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        HorizontalPager(pager, Modifier.fillMaxSize(), beyondViewportPageCount = 1) { page ->
            val current = items.getOrNull(page) ?: return@HorizontalPager
            // Neighbouring pages are composed ahead of time: only the settled one may own a player.
            if (current.kind == "video" && page == pager.settledPage) {
                VideoPane(current.path)
            } else {
                ZoomableImage(current, active = page == pager.settledPage) { chrome = !chrome }
            }
        }
        if (chrome) {
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().background(Color(0x88000000)).statusBarsPadding().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { vm.back() }) { Text("Назад", color = Color.White) }
                    Text(item.name, color = Color.White, modifier = Modifier.weight(1f), maxLines = 1)
                    IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "Ещё", tint = Color.White) }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem({ Text(if (item.caption.isEmpty()) "Подписать" else "Изменить подпись") }, { menu = false; captioned = item })
                        DropdownMenuItem({ Text("Информация") }, { menu = false; info = true })
                        if (item.lat != null && item.lon != null) {
                            DropdownMenuItem({ Text("На карте") }, { menu = false; vm.open(Screen.Map(item)) })
                        }
                        if (item.kind == "image") {
                            DropdownMenuItem({ Text("Текст и QR-коды") }, { menu = false; words = item })
                            DropdownMenuItem({ Text("Вырезать стикер") }, { menu = false; vm.open(Screen.CutOut(item)) })
                            DropdownMenuItem({ Text("Использовать как обои") }, { menu = false; vm.setWallpaper(item) })
                            DropdownMenuItem({ Text("Фото контакта") }, { menu = false; MediaActions.setContactPhoto(context, item) })
                        }
                        DropdownMenuItem({ Text("Копировать") }, { menu = false; dest = "copy" })
                        DropdownMenuItem({ Text("Переместить") }, { menu = false; dest = "move" })
                        DropdownMenuItem({ Text("Изменить дату") }, { menu = false; redate = item })
                        DropdownMenuItem({ Text("Переименовать") }, { menu = false; rename = true })
                        DropdownMenuItem({ Text("Слайдшоу") }, {
                            menu = false
                            vm.open(Screen.Story(com.winegrower.rallery.core.StoryItem("slideshow", "Слайдшоу", item.id, item.path, items.size, items.map { it.id }, null, null)))
                        })
                        if (item.kind == "image") {
                            DropdownMenuItem({ Text("Печать") }, {
                                menu = false
                                scope.launch {
                                    try {
                                        MediaActions.printImage(context, item)
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        vm.notify(e.message ?: "Не удалось напечатать")
                                    }
                                }
                            })
                        }
                        DropdownMenuItem({ Text(if (item.hidden) "Показать" else "Скрыть") }, { menu = false; vm.hide(listOf(item.id), !item.hidden) })
                        DropdownMenuItem({ Text("В сейф") }, { menu = false; vm.toSafe(listOf(item)) })
                        DropdownMenuItem({ Text("Открыть через…") }, { menu = false; MediaActions.openWith(context, item) })
                    }
                }
                // At the bottom of a video are the buttons of the player.
                if (item.kind == "video") Caption(item)
                Box(Modifier.weight(1f))
                if (item.kind != "video") Caption(item) { captioned = item }
                Row(
                    Modifier.fillMaxWidth().background(Color(0x88000000)).navigationBarsPadding().padding(8.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                ) {
                    IconButton(onClick = { vm.favorite(listOf(item.id), !item.favorite) }) {
                        Icon(if (item.favorite) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder, null, tint = Color.White)
                    }
                    IconButton(onClick = { MediaActions.share(context, listOf(item)) }) { Icon(Icons.Filled.Share, null, tint = Color.White) }
                    IconButton(onClick = { vm.open(Screen.Editor(item)) }) { Icon(Icons.Filled.Edit, null, tint = Color.White) }
                    IconButton(onClick = { vm.trash(listOf(item.id)); vm.back() }) { Icon(Icons.Filled.Delete, null, tint = Color.White) }
                }
            }
        }
    }

    redate?.let { shown -> DateDialog(vm, listOf(shown), { redate = null }) { redate = null } }
    captioned?.let { shown -> CaptionDialog(listOf(shown), { captioned = null }) { vm.caption(listOf(shown.id), it); captioned = null } }
    words?.let { shown -> WordsDialog(vm, shown) { words = null } }
    if (info) InfoDialog(item) { info = false }
    if (rename) RenameDialog(item.name, { rename = false }) { vm.rename(item.id, it); rename = false }
    dest?.let { mode ->
        DestDialog(mode, { dest = null }) { folder ->
            if (mode == "copy") vm.copy(item.id, folder) else vm.move(item.id, folder)
            dest = null
        }
    }
}

/** Plays a video or audio file given by path or content address. [from] knows how to read it if it is not an ordinary one. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
fun VideoPane(source: String, from: DataSource.Factory? = null) {
    val context = LocalContext.current
    var position by rememberSaveable(source) { mutableLongStateOf(0L) }
    val player = remember(source) {
        // Taking the audio focus pauses music that is already playing.
        ExoPlayer.Builder(context).setAudioAttributes(PLAYBACK_AUDIO, true).apply { if (from != null) setMediaSourceFactory(DefaultMediaSourceFactory(from)) }.build().apply {
            setMediaItem(Media3Item.fromUri(source))
            seekTo(position)
            prepare()
            playWhenReady = true
        }
    }
    // Declared first, so it is released after the effect below has read the position.
    DisposableEffect(player) { onDispose { player.release() } }
    // Do not keep playing behind other apps, and continue from the same place after a rotation.
    LifecycleStartEffect(player) {
        onStopOrDispose {
            position = player.currentPosition
            player.pause()
        }
    }
    AndroidView(factory = { PlayerView(it) }, modifier = Modifier.fillMaxSize(), update = { it.player = player })
}

@Composable
private fun WordsDialog(vm: AppViewModel, item: MediaItem, onClose: () -> Unit) {
    val clipboard = LocalClipboardManager.current
    // Null while it is being read.
    var text by remember(item.id) { mutableStateOf<String?>(null) }
    var failed by remember(item.id) { mutableStateOf(false) }
    var codes by remember(item.id) { mutableStateOf<List<Find>>(emptyList()) }
    val finds = remember(codes, text) { (codes + findInText(text.orEmpty())).distinctBy { it.kind to it.target.lowercase() } }
    LaunchedEffect(item.id) {
        codes = runCatching { readCodes(item.path) }.getOrDefault(emptyList())
    }
    LaunchedEffect(item.id) {
        val read = vm.wordsOf(item)
        failed = read == null
        text = read.orEmpty()
    }
    AlertDialog(
        onDismissRequest = onClose,
        confirmButton = {
            if (!text.isNullOrEmpty()) TextButton(onClick = { clipboard.setText(AnnotatedString(text.orEmpty())); onClose() }) { Text("Копировать всё") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Закрыть") } },
        title = { Text("Текст и QR-коды") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
            for (find in finds) FindRow(vm, find)
            when {
                text == null -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    CircularProgressIndicator(Modifier.size(24.dp))
                    Text("Читаю…")
                }
                failed -> Text("Не удалось прочитать")
                text.isNullOrEmpty() -> if (codes.isEmpty()) Text("Текст не найден")
                else -> SelectionContainer(Modifier.padding(top = if (finds.isEmpty()) 0.dp else 12.dp)) { Text(text.orEmpty()) }
            }
            }
        },
    )
}

/** A tap uses what was found; the button copies it. */
@Composable
private fun FindRow(vm: AppViewModel, find: Find) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    fun copy() {
        clipboard.setText(AnnotatedString(find.target))
        vm.notify(if (find.kind == Find.Kind.Wifi) "Пароль скопирован" else "Скопировано")
    }
    val (icon, action) = when (find.kind) {
        Find.Kind.Phone -> Icons.Filled.Call to "Позвонить"
        Find.Kind.Link -> Icons.Filled.Link to "Открыть"
        Find.Kind.Mail -> Icons.Filled.Email to "Написать"
        Find.Kind.Wifi -> Icons.Filled.Wifi to "Скопировать пароль"
        Find.Kind.Code -> Icons.Filled.QrCode to "Скопировать"
    }
    Row(
        Modifier.fillMaxWidth().clickable(onClickLabel = action) { if (!MediaActions.use(context, find)) copy() }.padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(icon, action, tint = Palette.rust)
        // Shown in full: one should see where a link leads.
        Text(find.label, Modifier.weight(1f), color = Palette.sand)
        IconButton(onClick = ::copy) { Icon(Icons.Filled.ContentCopy, "Скопировать") }
    }
}

@Composable
fun Caption(item: MediaItem, onClick: (() -> Unit)? = null) {
    if (item.caption.isEmpty()) return
    Box(Modifier.fillMaxWidth().heightIn(max = 160.dp).background(Color(0x88000000)).then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)) {
        Text(item.caption, Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 10.dp), color = Color.White)
    }
}

@Composable
fun CaptionDialog(items: List<MediaItem>, onClose: () -> Unit, onOk: (String) -> Unit) {
    val before = remember { items.map { it.caption }.distinct() }
    var text by rememberSaveable { mutableStateOf(before.singleOrNull().orEmpty()) }
    val focus = remember { FocusRequester() }
    AlertDialog(
        onDismissRequest = onClose,
        confirmButton = { TextButton(onClick = { onOk(text) }, enabled = text.isNotBlank() || before.singleOrNull()?.isNotEmpty() == true) { Text("Сохранить") } },
        dismissButton = { TextButton(onClick = onClose) { Text("Отмена") } },
        title = { Text(if (items.size == 1) "Подпись" else "Подпись для ${items.size} файлов") },
        text = {
            Column {
                OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth().focusRequester(focus), placeholder = { Text("Кто, где, что происходит") }, maxLines = 6)
                LaunchedEffect(Unit) { focus.requestFocus() }
                if (before.size > 1) Text("Заменит прежние подписи", Modifier.padding(top = 8.dp), color = Palette.sand, style = MaterialTheme.typography.bodySmall)
            }
        },
    )
}

@Composable
fun InfoDialog(item: MediaItem, onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        confirmButton = { TextButton(onClick = onClose) { Text("Закрыть") } },
        title = { Text("Информация") },
        text = {
            Text(
                listOf(
                    "Имя: ${item.name}",
                    "Путь: ${if (item.id.startsWith(SAFE_ID)) item.originalPath else item.path}",
                    "Тип: ${item.mime}",
                    "Размер: ${item.size} байт",
                    "Снято: ${SimpleDateFormat("d MMMM yyyy, HH:mm", Locale("ru")).format(Date(item.taken))}" + if (item.inferred) " (примерно, по соседним кадрам)" else "",
                    "Разрешение: ${item.width}×${item.height}",
                    if (item.durationMs > 0) "Длительность: ${item.durationMs / 1000} с" else "",
                    if (item.lat != null) "GPS: ${item.lat}, ${item.lon}" else "",
                    "Папка: ${item.bucket}",
                    if (item.caption.isNotEmpty()) "Подпись: ${item.caption}" else "",
                ).filter { it.isNotBlank() }.joinToString("\n"),
            )
        },
    )
}

@Composable
fun RenameDialog(current: String, onClose: () -> Unit, title: String = "Переименовать", onOk: (String) -> Unit) {
    var name by remember { mutableStateOf(current) }
    AlertDialog(
        onDismissRequest = onClose,
        confirmButton = { TextButton(onClick = { onOk(name) }, enabled = name.isNotBlank()) { Text("Сохранить") } },
        dismissButton = { TextButton(onClick = onClose) { Text("Отмена") } },
        title = { Text(title) },
        text = { OutlinedTextField(name, { name = it }, singleLine = true) },
    )
}

@Composable
fun DestDialog(mode: String, onClose: () -> Unit, onOk: (String) -> Unit) {
    var path by remember {
        mutableStateOf(File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "Rallery").absolutePath)
    }
    AlertDialog(
        onDismissRequest = onClose,
        confirmButton = { TextButton(onClick = { onOk(path) }) { Text(if (mode == "copy") "Копировать" else "Переместить") } },
        dismissButton = { TextButton(onClick = onClose) { Text("Отмена") } },
        title = { Text("Папка назначения") },
        text = { OutlinedTextField(path, { path = it }, singleLine = true) },
    )
}
