package com.winegrower.rallery.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.winegrower.rallery.core.PersonItem
import com.winegrower.rallery.ui.AppViewModel
import com.winegrower.rallery.ui.Screen
import com.winegrower.rallery.ui.theme.Palette
import java.io.File

@Composable
fun PeopleScreen(vm: AppViewModel) {
    var selected by remember { mutableStateOf(setOf<String>()) }
    var showHidden by rememberSaveable { mutableStateOf(false) }
    // The last hidden person was brought back: there is nothing left to show here.
    val hiddenMode = showHidden && vm.hiddenPeople.isNotEmpty()
    BackHandler(enabled = hiddenMode) { showHidden = false; selected = emptySet() }
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { if (hiddenMode) { showHidden = false; selected = emptySet() } else vm.back() }) { Text("Назад") }
            Text(if (hiddenMode) "Скрытые люди" else "Люди", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
            if (selected.size >= 2) {
                TextButton(onClick = { vm.mergePeople(selected); selected = emptySet() }) { Text("Слить") }
            } else if (!hiddenMode && vm.hiddenPeople.isNotEmpty()) {
                TextButton(onClick = { showHidden = true; selected = emptySet() }) { Text("Скрытые (${vm.hiddenPeople.size})") }
            }
        }
        Text(vm.faceStatus, Modifier.padding(horizontal = 16.dp), color = Palette.sand)
        LazyVerticalGrid(GridCells.Adaptive(110.dp), Modifier.fillMaxSize().padding(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(if (hiddenMode) vm.hiddenPeople else vm.people, key = { it.id }) { person ->
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.clickable {
                        if (selected.isNotEmpty()) {
                            selected = if (person.id in selected) selected - person.id else selected + person.id
                        } else vm.open(Screen.Person(person))
                    },
                ) {
                    AsyncImage(
                        File(person.coverPath),
                        person.name,
                        Modifier.size(88.dp).clip(CircleShape).border(if (person.id in selected) 3.dp else 1.dp, Palette.rust, CircleShape),
                        contentScale = ContentScale.Crop,
                    )
                    Text(person.name)
                    Text("${person.count}", style = MaterialTheme.typography.bodySmall)
                    if (hiddenMode) {
                        TextButton(onClick = { vm.hidePerson(person.id, false) }) { Text("Вернуть") }
                    } else {
                        TextButton(onClick = { selected = selected + person.id }) { Text("Выбрать") }
                    }
                }
            }
        }
    }
}

@Composable
fun PersonScreen(vm: AppViewModel, opened: PersonItem) {
    // The entry holds a snapshot; take the current name after a rename.
    val person = (vm.people + vm.hiddenPeople).find { it.id == opened.id } ?: opened
    var selected by remember { mutableStateOf<Set<String>?>(null) }
    BackHandler(enabled = selected != null) { selected = null }
    var items by remember { mutableStateOf(emptyList<com.winegrower.rallery.core.MediaItem>()) }
    var rename by remember { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(person.id, vm.dataVersion) {
        items = vm.repo.personItems(person.id)
    }
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(8.dp)) {
            val chosen = selected
            if (chosen != null) {
                TextButton(onClick = { selected = null }) { Text("Отмена") }
                Text("Отметьте фото с другим человеком", Modifier.weight(1f).padding(top = 12.dp))
                TextButton(
                    enabled = chosen.isNotEmpty(),
                    onClick = {
                        vm.splitMedia(person.id, chosen)
                        selected = null
                    },
                ) { Text("Отделить (${chosen.size})") }
                return@Row
            }
            TextButton(onClick = { vm.back() }) { Text("Назад") }
            Text(person.name, Modifier.weight(1f).padding(top = 12.dp), maxLines = 1)
            TextButton(onClick = { rename = true }) { Text("Имя") }
            TextButton(enabled = items.size > 1, onClick = { selected = emptySet() }) { Text("Отделить") }
            TextButton(onClick = { vm.hidePerson(person.id, !person.hidden); vm.back() }) { Text(if (person.hidden) "Вернуть" else "Скрыть") }
        }
        GridScreen(
            vm,
            title = null,
            items,
            showStories = false,
            selected = selected,
            onSelect = { id -> selected = selected?.let { if (id in it) it - id else it + id } },
        )
    }
    if (rename) {
        var name by remember { mutableStateOf(if (person.named) person.name else "") }
        AlertDialog(
            onDismissRequest = { rename = false },
            confirmButton = { TextButton(onClick = { vm.namePerson(person.id, name); rename = false }) { Text("Сохранить") } },
            title = { Text("Имя человека") },
            text = { OutlinedTextField(name, { name = it }, singleLine = true) },
        )
    }
}
