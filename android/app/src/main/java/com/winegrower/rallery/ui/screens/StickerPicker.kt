package com.winegrower.rallery.ui.screens

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.DriveFileMove
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.winegrower.rallery.editor.StickerGroup
import com.winegrower.rallery.editor.StickerStore
import com.winegrower.rallery.ui.AppViewModel
import com.winegrower.rallery.ui.Screen
import com.winegrower.rallery.ui.theme.Palette
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.io.File
import java.time.LocalDate

internal const val FIRST_GROUP = "Мои стикеры"

/** What the user is asked about at the moment. */
private enum class Question { NewGroup, Rename, DeleteGroup, DeleteStickers, Move }

/** The user's stickers by groups. A tap takes one, a long press starts selection. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun StickerPicker(vm: AppViewModel, onClose: () -> Unit, onPick: (File) -> Unit) {
    val context = LocalContext.current
    val store = remember { StickerStore(context) }
    val scope = rememberCoroutineScope()
    var groups by remember { mutableStateOf<List<StickerGroup>?>(null) }
    var chosen by rememberSaveable { mutableStateOf<String?>(null) }
    var picked by remember { mutableStateOf(emptySet<File>()) }
    var cutting by rememberSaveable { mutableStateOf(false) }
    var question by rememberSaveable { mutableStateOf<Question?>(null) }
    val group = groups?.let { all -> all.find { it.name == chosen } ?: all.firstOrNull() }

    /** Does the work, then shows how things are now, whether it went well or not. */
    fun act(work: suspend () -> Unit) {
        question = null
        scope.launch {
            try {
                work()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                vm.notify(e.message ?: "Не получилось")
            }
            groups = store.groups()
            picked = emptySet()
        }
    }
    LaunchedEffect(store) { groups = store.groups() }
    BackHandler { if (picked.isNotEmpty()) picked = emptySet() else onClose() }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { images ->
        if (images.isEmpty()) return@rememberLauncherForActivityResult
        act {
            // The list may not be loaded again yet after a turn of the phone.
            val target = chosen ?: store.groups().firstOrNull()?.name ?: FIRST_GROUP
            val failed = store.add(target, images)
            chosen = target
            vm.notify(if (failed == 0) "Добавлено: ${images.size}" else "Добавлено: ${images.size - failed}, не удалось прочитать: $failed")
        }
    }
    val copyTo = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { file ->
        if (file != null) act { vm.notify("В копии стикеров: ${store.backUp(file)}") }
    }
    val copyFrom = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { file ->
        if (file != null) act {
            val added = store.restore(file)
            vm.notify(if (added > 0) "Добавлено: $added" else "Все стикеры из копии уже есть")
        }
    }
    if (cutting) {
        PicturePicker(vm, onClose = { cutting = false }) { cutting = false; vm.open(Screen.CutOut(it)) }
        return
    }
    fun addImages() = files.launch(arrayOf("image/png", "image/webp"))

    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            if (picked.isEmpty()) {
                IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Назад") }
                Text("Стикеры", Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
                IconButton(onClick = ::addImages) { Icon(Icons.Filled.AddPhotoAlternate, "Добавить PNG") }
                IconButton(onClick = { cutting = true }) { Icon(Icons.Filled.ContentCut, "Вырезать из фото") }
                StickerMenu(
                    group != null,
                    onAsk = { question = it },
                    onBackUp = { copyTo.launch("rallery-stickers-${LocalDate.now()}.zip") }.takeIf { groups.orEmpty().any { it.stickers.isNotEmpty() } },
                    onRestore = { copyFrom.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")) },
                )
            } else {
                IconButton(onClick = { picked = emptySet() }) { Icon(Icons.Filled.Close, "Отменить выбор") }
                Text("${picked.size}", Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
                if (groups.orEmpty().size > 1) {
                    IconButton(onClick = { question = Question.Move }) { Icon(Icons.AutoMirrored.Filled.DriveFileMove, "Перенести в группу") }
                }
                IconButton(onClick = { question = Question.DeleteStickers }) { Icon(Icons.Filled.Delete, "Удалить стикеры") }
            }
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp)) {
            for (each in groups.orEmpty()) {
                TextButton(onClick = { chosen = each.name; picked = emptySet() }) {
                    Text("${each.name} · ${each.stickers.size}", color = if (each.name == group?.name) Palette.rust else Palette.sand)
                }
            }
            TextButton(onClick = { question = Question.NewGroup }) { Text("+ Группа") }
        }
        val stickers = group?.stickers.orEmpty()
        if (groups != null && stickers.isEmpty()) {
            Column(Modifier.fillMaxSize().padding(32.dp), Arrangement.Center, Alignment.CenterHorizontally) {
                Text("Добавьте картинки PNG или WebP с прозрачным фоном. Они сохранятся в приложении. Ещё стикер можно вырезать из своего фото.")
                Button(onClick = ::addImages, Modifier.padding(top = 16.dp)) { Text("Добавить") }
            }
        }
        LazyVerticalGrid(
            GridCells.Adaptive(92.dp),
            contentPadding = PaddingValues(12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            itemsIndexed(stickers, key = { _, file -> file.path }) { index, file ->
                val toggle = { picked = if (file in picked) picked - file else picked + file }
                Box(
                    // The grey shows both light and dark pictures.
                    Modifier.aspectRatio(1f).clip(RoundedCornerShape(12.dp)).background(Color(0xFF6F7780))
                        .combinedClickable(onLongClick = toggle) { if (picked.isEmpty()) onPick(file) else toggle() },
                    contentAlignment = Alignment.Center,
                ) {
                    AsyncImage(file, "Стикер ${index + 1}", Modifier.fillMaxSize().padding(8.dp), contentScale = ContentScale.Fit)
                    if (file in picked) {
                        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f)), contentAlignment = Alignment.Center) {
                            Icon(Icons.Filled.CheckCircle, "Выбрано", tint = Color.White)
                        }
                    }
                }
            }
        }
    }

    val close = { question = null }
    when (question) {
        null -> Unit
        Question.NewGroup -> NameDialog("Новая группа", "", close) { name -> act { chosen = store.create(name) } }
        Question.Rename -> if (group != null) {
            NameDialog("Название группы", group.name, close) { name -> act { chosen = store.rename(group.name, name) } }
        }
        Question.DeleteGroup -> if (group != null) {
            val count = group.stickers.size
            SureDialog("Удалить группу «${group.name}»?", if (count > 0) "Вместе с ней удалятся стикеры: $count. Вернуть их будет нельзя." else null, close) {
                act { store.deleteGroup(group.name); chosen = null }
            }
        }
        // After a turn of the phone nothing is selected any more.
        Question.DeleteStickers -> if (picked.isNotEmpty()) {
            SureDialog("Удалить стикеры: ${picked.size}?", "Вернуть их будет нельзя. На сохранённых фото они останутся.", close) { act { store.delete(picked) } }
        }
        Question.Move -> if (picked.isNotEmpty()) {
            AlertDialog(
                onDismissRequest = close,
                confirmButton = { TextButton(onClick = close) { Text("Отмена") } },
                title = { Text("Перенести в группу") },
                text = {
                    Column {
                        for (each in groups.orEmpty()) if (each.name != group?.name) {
                            TextButton(onClick = { act { store.move(picked, each.name) } }) { Text(each.name) }
                        }
                    }
                },
            )
        }
    }
}

@Composable
private fun StickerMenu(hasGroup: Boolean, onAsk: (Question) -> Unit, onBackUp: (() -> Unit)?, onRestore: () -> Unit) {
    var open by remember { mutableStateOf(false) }

    @Composable
    fun Line(title: String, onClick: () -> Unit) = DropdownMenuItem({ Text(title) }, onClick = { open = false; onClick() })
    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.Filled.MoreVert, "Ещё") }
        DropdownMenu(open, onDismissRequest = { open = false }) {
            if (hasGroup) {
                Line("Переименовать группу") { onAsk(Question.Rename) }
                Line("Удалить группу") { onAsk(Question.DeleteGroup) }
            }
            if (onBackUp != null) Line("Сохранить копию всех стикеров", onBackUp)
            Line("Загрузить из копии", onRestore)
        }
    }
}

@Composable
private fun NameDialog(title: String, start: String, onClose: () -> Unit, onDone: (String) -> Unit) {
    var name by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue(start, TextRange(start.length))) }
    AlertDialog(
        onDismissRequest = onClose,
        confirmButton = { TextButton(enabled = name.text.isNotBlank(), onClick = { onDone(name.text) }) { Text("Готово") } },
        dismissButton = { TextButton(onClick = onClose) { Text("Отмена") } },
        title = { Text(title) },
        text = { OutlinedTextField(name, { name = it }, label = { Text("Название") }, singleLine = true) },
    )
}

@Composable
private fun SureDialog(title: String, text: String?, onClose: () -> Unit, onDelete: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        confirmButton = { TextButton(onClick = onDelete) { Text("Удалить", color = Palette.danger) } },
        dismissButton = { TextButton(onClick = onClose) { Text("Отмена") } },
        title = { Text(title) },
        text = text?.let { { Text(it) } },
    )
}
