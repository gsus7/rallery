package com.winegrower.rallery.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.winegrower.rallery.ui.AppViewModel
import com.winegrower.rallery.ui.theme.Palette

@Composable
fun TrashScreen(vm: AppViewModel) {
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(8.dp)) {
            Text("Корзина", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f).padding(8.dp))
            TextButton(onClick = { vm.emptyTrash() }) { Text("Очистить") }
        }
        Text(
            "Файлы хранятся 30 дней, затем удаляются навсегда",
            Modifier.padding(horizontal = 16.dp).padding(bottom = 8.dp),
            style = MaterialTheme.typography.bodySmall,
            color = Palette.sand,
        )
        LazyColumn {
            items(vm.trash, key = { it.id }) { item ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Column(Modifier.weight(1f)) {
                        // The name alone may tell too much.
                        if (item.hidden && vm.hiddenLock.active) {
                            Text("Скрытый файл")
                        } else {
                            Text(item.name)
                            Text(item.originalPath, style = MaterialTheme.typography.bodySmall)
                        }
                        Text(
                            if (item.daysLeft > 1) "Осталось дней: ${item.daysLeft}" else "Удалится в ближайшие сутки",
                            style = MaterialTheme.typography.bodySmall,
                            color = Palette.sand,
                        )
                    }
                    TextButton(onClick = { vm.restore(listOf(item.id)) }) { Text("Вернуть") }
                    TextButton(onClick = { vm.deleteForever(listOf(item.id)) }) { Text("Удалить") }
                }
            }
        }
    }
}
