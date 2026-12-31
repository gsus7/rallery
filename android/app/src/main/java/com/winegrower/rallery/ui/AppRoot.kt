package com.winegrower.rallery.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import com.winegrower.rallery.core.hasAllFilesAccess
import com.winegrower.rallery.ui.screens.AudioScreen
import com.winegrower.rallery.ui.screens.DocumentScreen
import com.winegrower.rallery.ui.screens.BackupScreen
import com.winegrower.rallery.ui.screens.CollageScreen
import com.winegrower.rallery.ui.screens.CutOutScreen
import com.winegrower.rallery.ui.screens.DocumentsScreen
import com.winegrower.rallery.ui.screens.EditorScreen
import com.winegrower.rallery.ui.screens.EqualizerScreen
import com.winegrower.rallery.ui.screens.GridScreen
import com.winegrower.rallery.ui.screens.HiddenMenu
import com.winegrower.rallery.ui.screens.MapScreen
import com.winegrower.rallery.ui.screens.MiniPlayer
import com.winegrower.rallery.ui.screens.PeopleScreen
import com.winegrower.rallery.ui.screens.PersonScreen
import com.winegrower.rallery.ui.screens.PlayerScreen
import com.winegrower.rallery.ui.screens.PlaylistAddScreen
import com.winegrower.rallery.ui.screens.PlaylistDialog
import com.winegrower.rallery.ui.screens.PlaylistScreen
import com.winegrower.rallery.ui.screens.SafeDialogs
import com.winegrower.rallery.ui.screens.SafeDoor
import com.winegrower.rallery.ui.screens.SafeScreen
import com.winegrower.rallery.ui.screens.SafeViewer
import com.winegrower.rallery.ui.screens.SimilarScreen
import com.winegrower.rallery.ui.screens.StoryPlayerScreen
import com.winegrower.rallery.ui.screens.TracksScreen
import com.winegrower.rallery.ui.screens.TrashScreen
import com.winegrower.rallery.ui.screens.ViewerScreen

@Composable
fun AppRoot(vm: AppViewModel = viewModel()) {
    val context = LocalContext.current
    var granted by remember { mutableStateOf(hasAllFilesAccess(context)) }
    LifecycleResumeEffect(Unit) {
        granted = hasAllFilesAccess(context)
        vm.setForeground(true)
        onPauseOrDispose { vm.setForeground(false) }
    }
    if (!granted) {
        PermissionScreen {
            granted = hasAllFilesAccess(context)
            vm.setForeground(true)
        }
        return
    }

    if (vm.placesHidden) AskForLocationTags(onGranted = vm::readDetails)
    val snack = remember { SnackbarHostState() }
    LaunchedEffect(Unit) {
        vm.messages.collect { snack.showSnackbar(it) }
    }
    BackHandler(enabled = vm.stack.isNotEmpty()) { vm.back() }

    // Keeps scroll position and pager page of every screen that is covered by another one.
    val saved = rememberSaveableStateHolder()
    val known = remember { mutableSetOf<Long>() }
    LaunchedEffect(vm.stack) {
        val open = vm.stack.map { it.id }.toSet()
        (known - open).forEach { saved.removeState(it) }
        known.clear()
        known.addAll(open)
    }

    if (vm.insideHidden) GuardHidden(vm.hiddenLock, always = vm.insideSafe, onLeave = vm::lockSafe)
    Box(Modifier.fillMaxSize()) {
        val entry = vm.stack.lastOrNull()
        if (vm.insideHidden && vm.hiddenLock.active && !vm.hiddenLock.opened) {
            LockScreen(vm.hiddenLock, onLeave = vm::leaveHidden)
        } else if (vm.insideSafe && !vm.safeOpen) {
            SafeDoor(vm)
        } else if (entry != null) {
            saved.SaveableStateProvider(entry.id) { Overlay(vm, entry.screen) }
        } else {
            Tabs(vm, saved)
        }
        PlaylistDialog(vm)
        SafeDialogs(vm)
        SnackbarHost(
            snack,
            // Above the tabs, and above the player, whose buttons it would cover.
            Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = if (vm.music.state.track == null) 80.dp else 148.dp),
        )
    }
}

/** Asked once: without this permission the system may cut geotags out of every file the app reads. */
@Composable
private fun AskForLocationTags(onGranted: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("ui", Context.MODE_PRIVATE) }
    var ask by remember { mutableStateOf(!prefs.getBoolean("asked_location_tags", false)) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { if (it) onGranted() }
    fun close() {
        ask = false
        prefs.edit().putBoolean("asked_location_tags", true).apply()
    }
    if (ask) {
        AlertDialog(
            onDismissRequest = ::close,
            confirmButton = { TextButton(onClick = { close(); launcher.launch(Manifest.permission.ACCESS_MEDIA_LOCATION) }) { Text("Продолжить") } },
            dismissButton = { TextButton(onClick = ::close) { Text("Не нужно") } },
            title = { Text("Место съёмки") },
            text = {
                Text(
                    "Похоже, Android скрывает, где сделаны снимки. Без этого не собрать сторис о поездках, " +
                        "а копии фото теряют отметку о месте. Чтобы открыть её для Rallery, выберите в следующем окне «Разрешить все».",
                )
            },
        )
    }
}

@Composable
private fun Overlay(vm: AppViewModel, screen: Screen) {
    when (screen) {
        is Screen.Viewer -> ViewerScreen(vm, screen)
        is Screen.Story -> StoryPlayerScreen(vm, screen.story)
        is Screen.Document -> DocumentScreen(screen.item, vm.repo, screen.find, onBack = { vm.back() }) {
            vm.trash(listOf(screen.item.id))
            vm.back()
        }
        is Screen.Editor -> EditorScreen(vm, screen.item)
        is Screen.CutOut -> CutOutScreen(vm, remember(screen) { vm.cutOutFor(screen.item) })
        is Screen.Collage -> CollageScreen(vm, remember(screen) { vm.collageFor(screen) })
        is Screen.Person -> PersonScreen(vm, screen.person)
        Screen.Similar -> SimilarScreen(vm)
        Screen.Backup -> BackupScreen(vm)
        Screen.People -> PeopleScreen(vm)
        Screen.Hidden -> GridScreen(vm, "Скрытые", vm.hidden, showStories = false, onBack = { vm.back() }) {
            TextButton(onClick = { vm.open(Screen.Safe) }) { Text("Сейф") }
            HiddenMenu(vm.hiddenLock)
        }
        Screen.Safe -> SafeScreen(vm)
        is Screen.SafeViewer -> SafeViewer(vm, screen.index)
        Screen.Favorites -> GridScreen(vm, "Избранное", vm.favorites, showStories = false, onBack = { vm.back() })
        Screen.Undated -> GridScreen(vm, "Без даты съёмки", vm.undated, showStories = false, onBack = { vm.back() })
        Screen.Equalizer -> EqualizerScreen(vm)
        Screen.Player -> PlayerScreen(vm)
        is Screen.Map -> MapScreen(vm, screen.item)
        is Screen.Place -> {
            val items = remember(vm.photos, vm.videos, screen) {
                val known = (vm.photos + vm.videos).associateBy { it.id }
                screen.ids.mapNotNull(known::get)
            }
            GridScreen(vm, screen.title, items, showStories = false, onBack = { vm.back() })
        }
        is Screen.DocumentFolder -> DocumentsScreen(vm, screen)
        is Screen.Tracks -> Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f)) { TracksScreen(vm, screen) }
            MiniPlayer(vm, Modifier.navigationBarsPadding())
        }
        is Screen.PlaylistTracks -> Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f)) { PlaylistScreen(vm, screen.id) }
            MiniPlayer(vm, Modifier.navigationBarsPadding())
        }
        is Screen.PlaylistAdd -> Box(Modifier.navigationBarsPadding().imePadding()) { PlaylistAddScreen(vm, screen.id) }
        else -> {}
    }
}

@Composable
private fun Tabs(vm: AppViewModel, saved: SaveableStateHolder) {
    Scaffold(
        bottomBar = {
            Column {
                MiniPlayer(vm)
                NavigationBar {
                    NavigationBarItem(vm.tab == Screen.Photos, { vm.selectTab(Screen.Photos) }, { Icon(Icons.Filled.Image, null) }, label = { Text("Фото") })
                    NavigationBarItem(vm.tab == Screen.Videos, { vm.selectTab(Screen.Videos) }, { Icon(Icons.Filled.Movie, null) }, label = { Text("Видео") })
                    NavigationBarItem(vm.tab == Screen.Documents, { vm.selectTab(Screen.Documents) }, { Icon(Icons.Filled.Description, null) }, label = { Text("Документы", softWrap = false, overflow = TextOverflow.Visible) })
                    NavigationBarItem(vm.tab == Screen.Audio, { vm.selectTab(Screen.Audio) }, { Icon(Icons.Filled.AudioFile, null) }, label = { Text("Музыка") })
                    NavigationBarItem(vm.tab == Screen.Trash, { vm.selectTab(Screen.Trash) }, { Icon(Icons.Filled.Delete, null) }, label = { Text("Корзина") })
                }
            }
        },
    ) { padding ->
        Box(Modifier.padding(padding).consumeWindowInsets(padding).fillMaxSize()) {
            saved.SaveableStateProvider("tab:${vm.tab}") {
                when (vm.tab) {
                    Screen.Photos -> GridScreen(vm, "Фото", vm.photos, showStories = true)
                    Screen.Videos -> GridScreen(vm, "Видео", vm.videos, showStories = false)
                    Screen.Documents -> DocumentsScreen(vm)
                    Screen.Audio -> AudioScreen(vm)
                    Screen.Trash -> TrashScreen(vm)
                    else -> GridScreen(vm, "Фото", vm.photos, showStories = true)
                }
            }
        }
    }
}

@Composable
private fun PermissionScreen(onResult: () -> Unit) {
    val context = LocalContext.current
    val legacy = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { onResult() }
    Column(
        Modifier.fillMaxSize().navigationBarsPadding().padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("Rallery нужен доступ к файлам, чтобы показать фото, видео, документы и музыку и собрать локальные сторис.")
        Spacer(Modifier.height(16.dp))
        Button(onClick = {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                context.startActivity(
                    Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).setData(Uri.parse("package:${context.packageName}")),
                )
            } else {
                legacy.launch(
                    arrayOf(
                        Manifest.permission.READ_EXTERNAL_STORAGE,
                        Manifest.permission.WRITE_EXTERNAL_STORAGE,
                    ),
                )
            }
        }) { Text("Разрешить доступ") }
        if (Build.VERSION.SDK_INT >= 33) {
            Spacer(Modifier.height(8.dp))
            Button(onClick = {
                legacy.launch(
                    arrayOf(
                        Manifest.permission.READ_MEDIA_IMAGES,
                        Manifest.permission.READ_MEDIA_VIDEO,
                        Manifest.permission.READ_MEDIA_AUDIO,
                        Manifest.permission.POST_NOTIFICATIONS,
                    ),
                )
            }) { Text("Разрешить медиа и уведомления") }
        }
        Spacer(Modifier.height(8.dp))
        Text("Каталог: ${Environment.getExternalStorageDirectory().absolutePath}")
    }
}
