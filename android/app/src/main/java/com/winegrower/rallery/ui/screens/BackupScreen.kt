package com.winegrower.rallery.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.winegrower.rallery.ui.AppViewModel
import com.winegrower.rallery.ui.BackupStep
import com.winegrower.rallery.ui.Screen
import com.winegrower.rallery.ui.theme.Palette
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private fun dayText(ms: Long): String =
    Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("d MMMM yyyy, HH:mm", Locale("ru")))

@Composable
fun BackupScreen(vm: AppViewModel) {
    var asking by remember { mutableStateOf(false) }
    // Whether the copy being saved was meant to have a password: that must not be forgotten on the way.
    var locked by rememberSaveable { mutableStateOf(false) }
    val step = vm.backupStep
    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { file ->
        if (file != null) vm.saveBackup(file, locked) else vm.backupPassword = null
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { file -> if (file != null) vm.fetchBackup(file) }
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { vm.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Назад") }
            Text("Резервная копия", style = MaterialTheme.typography.headlineSmall)
        }
        Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), Arrangement.spacedBy(16.dp)) {
            Text("Всё, что вы добавили в Rallery, можно сохранить в один файл: избранное, скрытые, подписи, даты, имена людей, плейлисты, стикеры, места чтения и настройки. Он пригодится на новом телефоне и после переустановки.")
            if (vm.lastBackup > 0) Text("Последняя копия: ${dayText(vm.lastBackup)}", color = Palette.sand)
            Button({ asking = true }, Modifier.fillMaxWidth(), enabled = step == null) { Text("Сохранить копию") }
            OutlinedButton({ open.launch(arrayOf("*/*")) }, Modifier.fillMaxWidth(), enabled = step == null) { Text("Загрузить из копии") }
            Row(
                Modifier.fillMaxWidth().toggleable(vm.backupReminds, role = Role.Switch, onValueChange = vm::remindOfBackup),
                Arrangement.spacedBy(16.dp),
                Alignment.CenterVertically,
            ) {
                Text("Напоминать о копии раз в месяц, если что-то изменилось", Modifier.weight(1f))
                Switch(vm.backupReminds, onCheckedChange = null)
            }
            Text(
                "Самих фото, видео, музыки и документов в копии нет: перенесите их на новый телефон сначала, а копию загрузите после. " +
                    "Файлы Rallery узнает по имени и размеру, даже в другой папке.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                "Сейф в копию не входит. Его переносят вместе с папкой «${vm.safe.folder.name}», и нужен пароль от него.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                "Загрузка только добавляет: то, что вы уже сделали на этом телефоне, останется.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    if (asking) {
        NewCopyDialog({ asking = false }) { password ->
            asking = false
            locked = password != null
            vm.backupPassword = password
            create.launch("Rallery ${LocalDate.now()}.rallery")
        }
    }
    when (step) {
        null -> {}
        is BackupStep.Working -> AlertDialog(
            onDismissRequest = {},
            confirmButton = {},
            title = { Text(step.text) },
            text = { LinearProgressIndicator(Modifier.fillMaxWidth()) },
        )
        is BackupStep.Password -> UnlockDialog(step.wrong, vm::closeBackup, vm::unlockBackup)
        is BackupStep.Done -> AlertDialog(
            onDismissRequest = vm::closeBackup,
            confirmButton = { TextButton(vm::closeBackup) { Text("Хорошо") } },
            title = { Text(step.title) },
            text = { Text(step.text, Modifier.verticalScroll(rememberScrollState())) },
        )
    }
}

/** Stands above the photos when it is time for a new copy. */
@Composable
fun BackupReminder(vm: AppViewModel) {
    Column(Modifier.fillMaxWidth().padding(12.dp, 4.dp).clip(RoundedCornerShape(12.dp)).background(Palette.card).padding(16.dp, 12.dp, 8.dp, 4.dp)) {
        Text(
            if (vm.lastBackup > 0) "Последней копии больше месяца, и с тех пор кое-что изменилось."
            else "Подписи, имена людей, избранное и плейлисты пропадут вместе с приложением. Сохраните их копию.",
            Modifier.padding(end = 8.dp),
        )
        Row(Modifier.align(Alignment.End)) {
            TextButton(vm::snoozeBackup) { Text("Позже") }
            TextButton({ vm.open(Screen.Backup) }) { Text("Сохранить копию") }
        }
    }
}

@Composable
private fun NewCopyDialog(onClose: () -> Unit, onChosen: (password: String?) -> Unit) {
    var password by remember { mutableStateOf("") }
    var again by remember { mutableStateOf("") }
    var trouble by remember { mutableStateOf<String?>(null) }
    fun answer() {
        trouble = when {
            password.isEmpty() && again.isEmpty() -> null
            password != again -> "Пароли не совпадают"
            password.length < SHORTEST_PASSWORD -> "Нужно не меньше $SHORTEST_PASSWORD знаков"
            else -> null
        }
        if (trouble == null) onChosen(password.ifEmpty { null })
    }
    AlertDialog(
        onDismissRequest = onClose,
        confirmButton = { TextButton(::answer) { Text(if (password.isEmpty() && again.isEmpty()) "Без пароля" else "Дальше") } },
        dismissButton = { TextButton(onClose) { Text("Отмена") } },
        title = { Text("Пароль для копии") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(12.dp)) {
                Text("В копии есть имена файлов, в том числе скрытых, подписи, имена и лица людей. С паролем файл зашифрован, и его можно спокойно хранить в облаке. Забытый пароль восстановить нельзя.")
                PasswordField("Пароль (необязательно)", password, null) { password = it; trouble = null }
                PasswordField("Ещё раз", again, ::answer) { again = it; trouble = null }
                trouble?.let { Text(it, color = Palette.danger) }
            }
        },
    )
}

@Composable
private fun UnlockDialog(wrong: Boolean, onClose: () -> Unit, onPassword: (String) -> Unit) {
    var password by remember { mutableStateOf("") }
    var changed by remember { mutableStateOf(false) }
    fun answer() {
        if (password.isNotEmpty()) onPassword(password)
    }
    AlertDialog(
        onDismissRequest = onClose,
        confirmButton = { TextButton(::answer, enabled = password.isNotEmpty()) { Text("Открыть") } },
        dismissButton = { TextButton(onClose) { Text("Отмена") } },
        title = { Text("Пароль от копии") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                PasswordField("Пароль", password, ::answer) { password = it; changed = true }
                if (wrong && !changed) Text("Пароль не подходит", color = Palette.danger)
            }
        },
    )
}
