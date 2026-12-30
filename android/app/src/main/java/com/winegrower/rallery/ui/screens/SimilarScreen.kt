package com.winegrower.rallery.ui.screens

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.winegrower.rallery.core.MediaItem
import com.winegrower.rallery.core.SimilarGroup
import com.winegrower.rallery.core.thumbRequest
import com.winegrower.rallery.ui.AppViewModel
import com.winegrower.rallery.ui.Screen
import com.winegrower.rallery.ui.theme.Palette
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Copies and series, to keep the best and send the rest to the trash. Nothing is chosen until the user asks. */
@Composable
fun SimilarScreen(vm: AppViewModel) {
    val groups = vm.similar
    var picked by rememberSaveable(stateSaver = listSaver<Set<String>, String>({ it.toList() }, { it.toSet() })) { mutableStateOf(emptySet()) }
    LaunchedEffect(vm.dataVersion) { vm.findSimilar() }
    LaunchedEffect(groups) {
        // Photos that are gone, or no longer in any group, must not stay chosen unseen.
        if (groups != null) picked = picked intersect groups.flatMap { group -> group.items.map { it.id } }.toSet()
    }
    val chosen = remember(groups, picked) { groups.orEmpty().flatMap { it.items }.filter { it.id in picked } }
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { vm.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Назад") }
            Text("Похожие фото", Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
            if (picked.isNotEmpty()) {
                TextButton(onClick = { picked = emptySet() }) { Text("Снять выбор") }
            } else if (!groups.isNullOrEmpty()) {
                TextButton(onClick = { picked = groups.flatMap { it.spare() }.toSet() }) { Text("Выбрать лишние") }
            }
        }
        if (vm.looksLeft > 0) Text("Просматриваю фото, осталось: ${vm.looksLeft}", Modifier.padding(horizontal = 16.dp), color = Palette.sand)
        if (groups.isNullOrEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text(if (groups == null || vm.looksLeft > 0) "Ищу одинаковые и похожие…" else "Похожих фото нет")
            }
            return@Column
        }
        Text(
            "Нажмите на фото, чтобы выбрать, или удержите, чтобы рассмотреть.",
            Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            style = MaterialTheme.typography.bodySmall,
        )
        LazyColumn(Modifier.weight(1f)) {
            items(groups, key = { it.items[0].id }) { group ->
                GroupRow(vm, group, picked) { picked = it }
            }
        }
        if (chosen.isNotEmpty()) {
            Button(
                onClick = { vm.trash(chosen.map { it.id }) },
                Modifier.fillMaxWidth().padding(16.dp, 8.dp),
            ) { Text("В корзину: ${chosen.size} · ${sizeText(chosen.sumOf { it.size })}") }
        }
    }
}

/** Everything but the best one; favourites are never offered for deletion. */
private fun SimilarGroup.spare() = items.drop(1).filter { !it.favorite }.map { it.id }

private fun sizeText(bytes: Long) = when {
    bytes >= 1_000_000_000 -> String.format(Locale("ru"), "%.1f ГБ", bytes / 1e9)
    bytes >= 10_000_000 -> "${bytes / 1_000_000} МБ"
    else -> String.format(Locale("ru"), "%.1f МБ", bytes / 1e6)
}

private val DAY = DateTimeFormatter.ofPattern("d MMMM yyyy", Locale("ru"))

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun GroupRow(vm: AppViewModel, group: SimilarGroup, picked: Set<String>, onPick: (Set<String>) -> Unit) {
    val context = LocalContext.current
    val ids = remember(group) { group.items.map { it.id } }
    val spare = remember(group) { group.spare().toSet() }
    val day = remember(group) { DAY.format(Instant.ofEpochMilli(group.items[0].taken).atZone(ZoneId.systemDefault())) }
    Column(Modifier.padding(bottom = 12.dp)) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("${if (group.copies) "Одинаковые" else "Похожие"} · $day", Modifier.weight(1f), color = Palette.sand)
            if (spare.isNotEmpty()) {
                TextButton(onClick = { onPick(picked - ids.toSet() + spare) }) { Text("Оставить лучшее") }
            }
        }
        LazyRow(contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(group.items, key = { it.id }) { item ->
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(
                        Modifier.size(132.dp).clip(RoundedCornerShape(8.dp)).background(Palette.card)
                            .border(if (item == group.items[0]) 2.dp else 0.dp, if (item == group.items[0]) Palette.rust else Color.Transparent, RoundedCornerShape(8.dp))
                            .combinedClickable(
                                onClick = { onPick(if (item.id in picked) picked - item.id else picked + item.id) },
                                onLongClick = { vm.open(Screen.Viewer(ids, ids.indexOf(item.id))) },
                            ),
                    ) {
                        AsyncImage(remember(item) { thumbRequest(context, item) }, item.name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                        if (item.favorite) Icon(Icons.Filled.Favorite, null, Modifier.align(Alignment.TopEnd).padding(6.dp).size(16.dp), tint = Palette.danger)
                        if (item.id in picked) {
                            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f)), contentAlignment = Alignment.Center) {
                                Icon(Icons.Filled.CheckCircle, "Выбрано", tint = Color.White)
                            }
                        }
                    }
                    Text(describe(item, item == group.items[0]), style = MaterialTheme.typography.labelSmall, color = if (item == group.items[0]) Palette.rust else Palette.sand)
                }
            }
        }
    }
}

private fun describe(item: MediaItem, best: Boolean): String {
    val size = "${item.width}×${item.height} · ${sizeText(item.size)}"
    return if (best) "Лучшее\n$size" else "\n$size"
}
