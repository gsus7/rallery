package com.winegrower.rallery.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.winegrower.rallery.core.MediaItem
import com.winegrower.rallery.core.dateHint
import com.winegrower.rallery.core.shiftedDates
import com.winegrower.rallery.ui.AppViewModel
import com.winegrower.rallery.ui.theme.Palette
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

private const val DAY_MS = 86_400_000L

/** Sets when photos were taken, one or many. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DateDialog(vm: AppViewModel, items: List<MediaItem>, onClose: () -> Unit, onDone: () -> Unit) {
    val zone = remember { ZoneId.systemDefault() }
    val old = remember(items) { items.map { it.taken } }
    val first = remember(items) { Instant.ofEpochMilli(old.minOrNull() ?: 0).atZone(zone) }
    val hint = remember(items) { items.firstNotNullOfOrNull { dateHint(it.path) } }
    var day by rememberSaveable { mutableStateOf(first.toLocalDate()) }
    var time by rememberSaveable { mutableStateOf(first.toLocalTime().withNano(0)) }
    var keepGaps by rememberSaveable { mutableStateOf(false) }
    var write by rememberSaveable { mutableStateOf(false) }
    var pickDay by rememberSaveable { mutableStateOf(false) }
    var pickTime by rememberSaveable { mutableStateOf(false) }
    val dates = remember(old, day, time, keepGaps) { shiftedDates(old, day.atTime(time).atZone(zone).toInstant().toEpochMilli(), keepGaps) }
    val future = dates.any { it > System.currentTimeMillis() + DAY_MS }

    AlertDialog(
        onDismissRequest = onClose,
        confirmButton = { TextButton(enabled = !future, onClick = { vm.setDates(items, dates, write); onDone() }) { Text("Сохранить") } },
        dismissButton = { TextButton(onClick = onClose) { Text("Отмена") } },
        title = { Text(if (items.size == 1) "Дата съёмки" else "Дата съёмки, файлов: ${items.size}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { pickDay = true }) { Text(day.format(DateTimeFormatter.ofPattern("d MMMM yyyy", Locale("ru")))) }
                    TextButton(onClick = { pickTime = true }) { Text(time.format(DateTimeFormatter.ofPattern("HH:mm"))) }
                }
                if (hint != null && hint.day.withDayOfMonth(1) != day.withDayOfMonth(1)) {
                    TextButton(onClick = { day = hint.day; pickDay = true }) { Text("Судя по названию, это ${hint.text}") }
                }
                if (items.size > 1) {
                    Choice("Всем одну дату", !keepGaps) { keepGaps = false }
                    Choice("Эту дату самому раннему, остальные сдвинуть", keepGaps) { keepGaps = true }
                }
                Row(Modifier.fillMaxWidth().toggleable(write) { write = it }.padding(horizontal = 12.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(write, null)
                    Text("Записать и в сами фото, чтобы дата осталась на другом телефоне", style = MaterialTheme.typography.bodyMedium)
                }
                if (future) Text("Дата ещё не наступила", color = MaterialTheme.colorScheme.error)
                if (items.any { it.chosen }) {
                    TextButton(onClick = { vm.resetDates(items.filter { it.chosen }); onDone() }) { Text("Взять дату из файла", color = Palette.sand) }
                }
            }
        },
    )
    if (pickDay) {
        // The picker counts in days of UTC.
        val state = rememberDatePickerState(initialSelectedDateMillis = day.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
        DatePickerDialog(
            onDismissRequest = { pickDay = false },
            confirmButton = {
                TextButton(onClick = {
                    state.selectedDateMillis?.let { day = LocalDate.ofEpochDay(it.floorDiv(DAY_MS)) }
                    pickDay = false
                }) { Text("Готово") }
            },
            dismissButton = { TextButton(onClick = { pickDay = false }) { Text("Отмена") } },
        ) { DatePicker(state) }
    }
    if (pickTime) {
        val state = rememberTimePickerState(time.hour, time.minute, is24Hour = true)
        AlertDialog(
            onDismissRequest = { pickTime = false },
            confirmButton = {
                TextButton(onClick = {
                    time = LocalTime.of(state.hour, state.minute)
                    pickTime = false
                }) { Text("Готово") }
            },
            dismissButton = { TextButton(onClick = { pickTime = false }) { Text("Отмена") } },
            text = { TimePicker(state) },
        )
    }
}

@Composable
private fun Choice(text: String, selected: Boolean, onSelect: () -> Unit) {
    Row(Modifier.fillMaxWidth().selectable(selected, onClick = onSelect), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected, onSelect)
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}
