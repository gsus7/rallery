package com.winegrower.rallery.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.winegrower.rallery.core.MediaItem
import com.winegrower.rallery.safe.Safe
import com.winegrower.rallery.safe.SafeSource
import com.winegrower.rallery.ui.AppViewModel
import com.winegrower.rallery.ui.SafeRequest
import com.winegrower.rallery.ui.Screen
import com.winegrower.rallery.ui.ZoomableImage
import com.winegrower.rallery.ui.theme.Palette
import kotlinx.coroutines.launch

private const val SHORTEST_PASSWORD = 8

/** Stands before the closed safe: opens it with the lock of the phone, asks for the password or offers a new safe. */
@Composable
fun SafeDoor(vm: AppViewModel) {
    var tried by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        vm.openSafe()
        tried = true
    }
    BackHandler { vm.back() }
    if (!tried) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        return
    }
    Column(
        Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding().verticalScroll(rememberScrollState()).padding(32.dp),
        Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        Alignment.CenterHorizontally,
    ) {
        Icon(Icons.Filled.Lock, null, Modifier.size(56.dp), tint = Palette.rust)
        if (vm.safeExists == true) {
            Text("Сейф закрыт", style = MaterialTheme.typography.titleLarge)
            val scope = rememberCoroutineScope()
            var password by remember { mutableStateOf("") }
            var wrong by remember { mutableStateOf(false) }
            var busy by remember { mutableStateOf(false) }
            fun open() {
                if (busy || password.isEmpty()) return
                busy = true
                scope.launch {
                    wrong = !vm.openSafe(password)
                    busy = false
                }
            }
            PasswordField("Пароль от сейфа", password, ::open) { password = it; wrong = false }
            if (wrong) Text("Пароль не подходит", color = Palette.danger)
            Button(::open, enabled = !busy && password.isNotEmpty()) { Text(if (busy) "Проверяю…" else "Открыть") }
        } else {
            Text("Сейф", style = MaterialTheme.typography.titleLarge)
            Text(
                "Фото и видео в сейфе зашифрованы: другие галереи, приложения и компьютер их не откроют. " +
                    "Просто скрытые файлы не видны только в Rallery.",
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(vm::createSafe) { Text("Создать сейф") }
        }
        TextButton(onClick = { vm.back() }) { Text("Назад") }
    }
}

@Composable
fun SafeScreen(vm: AppViewModel) {
    var menu by remember { mutableStateOf(false) }
    GridScreen(
        vm,
        "Сейф",
        vm.safeItems,
        showStories = false,
        onBack = { vm.back() },
        onOpen = { vm.open(Screen.SafeViewer(vm.safeItems.indexOf(it).coerceAtLeast(0))) },
        selectionBar = { picked, close -> SafeSelection(vm, vm.safeItems.filter { it.id in picked }, close) },
    ) {
        Box {
            IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "Ещё") }
            DropdownMenu(menu, { menu = false }) {
                DropdownMenuItem({ Text("Сменить пароль") }, { menu = false; vm.requestSafe(SafeRequest.Kind.Change) })
                if (vm.safeDamaged > 0) DropdownMenuItem({ Text("Не читаются файлы: ${vm.safeDamaged}") }, { menu = false }, enabled = false)
            }
        }
    }
}

@Composable
private fun SafeSelection(vm: AppViewModel, chosen: List<MediaItem>, close: () -> Unit) {
    var deleting by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = close) { Icon(Icons.Filled.Close, "Отменить выбор") }
        Text("${chosen.size}", Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
        TextButton(onClick = { vm.fromSafe(chosen); close() }) { Text("Вернуть") }
        IconButton(onClick = { deleting = true }) { Icon(Icons.Filled.Delete, "Удалить навсегда") }
    }
    if (deleting) DeleteDialog(chosen.size, { deleting = false }) { vm.deleteFromSafe(chosen); deleting = false; close() }
}

@Composable
private fun DeleteDialog(count: Int, onClose: () -> Unit, onOk: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        confirmButton = { TextButton(onClick = onOk) { Text("Удалить", color = Palette.danger) } },
        dismissButton = { TextButton(onClick = onClose) { Text("Отмена") } },
        title = { Text("Удалить навсегда?") },
        text = { Text("Файлов: $count. Из сейфа файлы удаляются сразу, без корзины.") },
    )
}

@Composable
fun SafeViewer(vm: AppViewModel, index: Int) {
    val items = vm.safeItems
    val key = Safe.openKey
    if (items.isEmpty() || key == null) {
        // The last one has been taken out or deleted.
        LaunchedEffect(Unit) { vm.back() }
        return
    }
    val pager = rememberPagerState(index.coerceIn(0, items.lastIndex)) { items.size }
    var chrome by remember { mutableStateOf(true) }
    var menu by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    val source = remember(key) { SafeSource.Factory(key) }
    val item = items[pager.currentPage.coerceAtMost(items.lastIndex)]
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        HorizontalPager(pager, Modifier.fillMaxSize(), beyondViewportPageCount = 1, key = { items.getOrNull(it)?.id ?: it }) { page ->
            val current = items.getOrNull(page) ?: return@HorizontalPager
            if (current.kind == "video" && page == pager.settledPage) {
                VideoPane(current.path, source)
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
                        DropdownMenuItem({ Text("Информация") }, { menu = false; info = true })
                        DropdownMenuItem({ Text("Вернуть в галерею") }, { menu = false; vm.fromSafe(listOf(item)) })
                        DropdownMenuItem({ Text("Удалить навсегда") }, { menu = false; deleting = true })
                    }
                }
                if (item.kind == "video") Caption(item)
                Box(Modifier.weight(1f))
                if (item.kind != "video") Box(Modifier.navigationBarsPadding()) { Caption(item) }
            }
        }
    }
    if (info) InfoDialog(item) { info = false }
    if (deleting) DeleteDialog(1, { deleting = false }) { deleting = false; vm.deleteFromSafe(listOf(item)) }
}

/** What the safe has to ask or to show from any screen. */
@Composable
fun SafeDialogs(vm: AppViewModel) {
    vm.safeRequest?.let { request -> PasswordDialog(vm, request) }
    vm.safeMove?.let { move ->
        AlertDialog(
            onDismissRequest = {},
            confirmButton = { TextButton(onClick = vm::stopSafeMove) { Text("Остановить") } },
            title = { Text(if (move.inside) "Убираю в сейф" else "Возвращаю из сейфа") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Файл ${move.number} из ${move.count}")
                    LinearProgressIndicator({ move.part }, Modifier.fillMaxWidth())
                    if (move.inside) Text("Оригинал удаляется, только когда копия в сейфе проверена.", style = MaterialTheme.typography.bodySmall)
                }
            },
        )
    }
}

@Composable
private fun PasswordDialog(vm: AppViewModel, request: SafeRequest) {
    val scope = rememberCoroutineScope()
    val fresh = request.kind != SafeRequest.Kind.Open
    var password by remember(request) { mutableStateOf("") }
    var again by remember(request) { mutableStateOf("") }
    var trouble by remember(request) { mutableStateOf<String?>(null) }
    var busy by remember(request) { mutableStateOf(false) }
    fun answer() {
        trouble = when {
            fresh && password.length < SHORTEST_PASSWORD -> "Нужно не меньше $SHORTEST_PASSWORD знаков"
            fresh && password != again -> "Пароли не совпадают"
            else -> null
        }
        if (busy || trouble != null) return
        busy = true
        scope.launch {
            trouble = vm.answerSafe(request, password)
            busy = false
        }
    }
    AlertDialog(
        onDismissRequest = { if (!busy) vm.closeSafeRequest() },
        confirmButton = { TextButton(::answer, enabled = !busy && password.isNotEmpty()) { Text(if (busy) "Подождите…" else "Готово") } },
        dismissButton = { TextButton(vm::closeSafeRequest, enabled = !busy) { Text("Отмена") } },
        title = {
            Text(
                when (request.kind) {
                    SafeRequest.Kind.Create -> "Новый сейф"
                    SafeRequest.Kind.Open -> "Пароль от сейфа"
                    SafeRequest.Kind.Change -> "Новый пароль"
                },
            )
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(12.dp)) {
                PasswordField("Пароль", password, if (fresh) null else ::answer) { password = it; trouble = null }
                if (fresh) PasswordField("Ещё раз", again, ::answer) { again = it; trouble = null }
                trouble?.let { Text(it, color = Palette.danger) }
                if (request.kind == SafeRequest.Kind.Create) {
                    Text(
                        "Запомните или запишите пароль: без него сейф не открыть после переустановки Rallery или на новом телефоне, и восстановить его нельзя.",
                    )
                    Text(
                        "Сейф лежит в папке «${vm.safe.folder.name}» в памяти телефона. Не удаляйте её. " +
                            "Копии, которые уже есть в облаке или в других приложениях, останутся там.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
    )
}

@Composable
private fun PasswordField(label: String, value: String, onDone: (() -> Unit)?, onChange: (String) -> Unit) {
    var shown by remember { mutableStateOf(false) }
    OutlinedTextField(
        value,
        onChange,
        Modifier.fillMaxWidth(),
        label = { Text(label) },
        singleLine = true,
        visualTransformation = if (shown) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = if (onDone == null) ImeAction.Next else ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { onDone?.invoke() }),
        trailingIcon = {
            IconButton(onClick = { shown = !shown }) {
                Icon(if (shown) Icons.Filled.VisibilityOff else Icons.Filled.Visibility, if (shown) "Скрыть пароль" else "Показать пароль")
            }
        },
    )
}
