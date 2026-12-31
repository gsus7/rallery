package com.winegrower.rallery.ui.screens

import android.Manifest
import android.app.TimePickerDialog
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.winegrower.rallery.ui.AppViewModel
import com.winegrower.rallery.ui.theme.Palette
import java.time.LocalTime

/** Turns the notifications on, asking the system first if it has to be asked. */
@Composable
private fun rememberTurnOn(vm: AppViewModel): () -> Unit {
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { vm.setNotices(true) }
    return { if (Build.VERSION.SDK_INT >= 33 && !vm.noticesAllowed) launcher.launch(Manifest.permission.POST_NOTIFICATIONS) else vm.setNotices(true) }
}

/** Asks once, above the photos. */
@Composable
fun NoticeOffer(vm: AppViewModel) {
    val turnOn = rememberTurnOn(vm)
    Column(Modifier.fillMaxWidth().padding(12.dp, 4.dp).clip(RoundedCornerShape(12.dp)).background(Palette.card).padding(16.dp, 12.dp, 8.dp, 4.dp)) {
        Text("Присылать уведомление, когда есть что вспомнить в этот день? Не чаще раза в день.", Modifier.padding(end = 8.dp))
        Row(Modifier.align(Alignment.End)) {
            TextButton({ vm.setNotices(false) }) { Text("Не нужно") }
            TextButton(turnOn) { Text("Присылать") }
        }
    }
}

@Composable
fun NoticeDialog(vm: AppViewModel, onClose: () -> Unit) {
    val context = LocalContext.current
    val turnOn = rememberTurnOn(vm)
    // Perhaps back from the settings of the phone.
    LifecycleResumeEffect(Unit) {
        vm.checkNotices()
        onPauseOrDispose { }
    }
    AlertDialog(
        onDismissRequest = onClose,
        confirmButton = { TextButton(onClose) { Text("Готово") } },
        title = { Text("Уведомления о сторис") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Row(
                    Modifier.fillMaxWidth().toggleable(vm.noticesOn, role = Role.Switch) { if (it) turnOn() else vm.setNotices(false) },
                    Arrangement.spacedBy(16.dp),
                    Alignment.CenterVertically,
                ) {
                    Text("Присылать воспоминания", Modifier.weight(1f))
                    Switch(vm.noticesOn, onCheckedChange = null)
                }
                if (vm.noticesOn && !vm.noticesAllowed) {
                    Text("Телефон не пропускает уведомления Rallery.", color = Palette.danger)
                    OutlinedButton({
                        context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
                    }) { Text("Открыть настройки") }
                }
                if (vm.noticesOn) {
                    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
                        Text("Время", Modifier.weight(1f))
                        OutlinedButton({
                            TimePickerDialog(context, { _, hour, minute -> vm.setNotices(true, LocalTime.of(hour, minute)) }, vm.noticeTime.hour, vm.noticeTime.minute, true).show()
                        }) { Text(vm.noticeTime.toString()) }
                    }
                }
                Text(
                    "Не чаще раза в день: сторис «В этот день», а если таких нет неделю, другое воспоминание. " +
                        "Скрытые фото в них не попадают, а на заблокированном экране снимок не виден, если в телефоне скрыто содержимое уведомлений.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
    )
}
