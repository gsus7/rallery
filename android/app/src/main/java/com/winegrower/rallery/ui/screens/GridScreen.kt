package com.winegrower.rallery.ui.screens

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.winegrower.rallery.core.MediaItem
import com.winegrower.rallery.core.thumbRequest
import com.winegrower.rallery.ui.AppViewModel
import com.winegrower.rallery.ui.Screen
import com.winegrower.rallery.ui.theme.Palette
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun GridScreen(
    vm: AppViewModel,
    title: String,
    items: List<MediaItem>,
    showStories: Boolean,
    documents: Boolean = false,
    selected: Set<String>? = null,
    onSelect: (String) -> Unit = {},
) {
    val context = LocalContext.current
    var search by remember { mutableStateOf(vm.query.isNotEmpty()) }
    val ids = remember(items) { items.map { it.id } }
    val grouped = remember(items) { groupByDay(items) }
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f).padding(start = 8.dp))
            IconButton(onClick = {
                search = !search
                // A closed field must not keep filtering the library unnoticed.
                if (!search && vm.query.isNotEmpty()) vm.search("")
            }) { Icon(Icons.Filled.Search, null) }
            IconButton(onClick = { vm.open(Screen.Favorites) }) { Icon(Icons.Filled.Favorite, null) }
            IconButton(onClick = { vm.open(Screen.People) }) { Icon(Icons.Filled.People, null) }
            IconButton(onClick = { vm.open(Screen.Hidden) }) { Icon(Icons.Filled.VisibilityOff, null) }
            IconButton(onClick = { vm.startScan() }) { Icon(Icons.Filled.Refresh, null) }
        }
        if (search) {
            OutlinedTextField(
                value = vm.query,
                onValueChange = { vm.search(it) },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                placeholder = { Text("Имя, папка или дата") },
                singleLine = true,
            )
        }
        if (vm.scanning) Text(vm.scanMessage, modifier = Modifier.padding(horizontal = 16.dp), color = Palette.sand)
        if (showStories && vm.stories.isNotEmpty()) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(vm.stories, key = { it.id }) { story ->
                    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.clickable { vm.open(Screen.Story(story)) }) {
                        AsyncImage(
                            model = File(story.coverPath),
                            contentDescription = story.title,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.size(72.dp).clip(CircleShape).border(2.dp, Palette.rust, CircleShape),
                        )
                        Text(story.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall, modifier = Modifier.size(width = 76.dp, height = 32.dp))
                    }
                }
            }
        }
        if (items.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("Пока пусто") }
        } else {
            LazyVerticalGrid(columns = GridCells.Adaptive(if (documents) 140.dp else 108.dp), modifier = Modifier.fillMaxSize()) {
                grouped.forEach { (day, group) ->
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Text(day, modifier = Modifier.padding(12.dp, 10.dp, 12.dp, 4.dp), color = Palette.sand)
                    }
                    items(group, key = { it.id }) { item ->
                        Box(
                            Modifier
                                .padding(2.dp)
                                .aspectRatio(1f)
                                .clip(RoundedCornerShape(8.dp))
                                .background(Palette.card)
                                .combinedClickable(
                                    onClick = {
                                        if (selected != null) onSelect(item.id)
                                        else if (item.kind == "document") vm.open(Screen.Document(item))
                                        else if (item.kind == "audio") vm.playAudio(item)
                                        else vm.open(Screen.Viewer(ids, ids.indexOf(item.id).coerceAtLeast(0)))
                                    },
                                    onLongClick = { if (selected == null) vm.favorite(listOf(item.id), !item.favorite) },
                                ),
                        ) {
                            if (item.kind == "image" || item.kind == "video") {
                                AsyncImage(remember(item) { thumbRequest(context, item) }, item.name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                            } else {
                                Text(item.name, Modifier.padding(8.dp).align(Alignment.Center), maxLines = 4, overflow = TextOverflow.Ellipsis)
                            }
                            if (item.favorite) {
                                Icon(Icons.Filled.Favorite, null, tint = Palette.danger, modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).size(16.dp))
                            }
                            if (selected != null && item.id in selected) {
                                Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f)), contentAlignment = Alignment.Center) {
                                    Icon(Icons.Filled.CheckCircle, "Выбрано", tint = Color.White)
                                }
                            }
                            if (item.kind == "video") {
                                Text("▶", color = Color.White, modifier = Modifier.align(Alignment.BottomStart).padding(6.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Items come sorted by date, so the day boundaries are computed once per day, not per item. */
private fun groupByDay(items: List<MediaItem>): List<Pair<String, List<MediaItem>>> {
    val zone = ZoneId.systemDefault()
    val days = LinkedHashMap<LocalDate, MutableList<MediaItem>>()
    var start = 0L
    var end = 0L
    var group = mutableListOf<MediaItem>()
    for (item in items) {
        val ms = if (item.taken > 10_000_000_000) item.taken else item.taken * 1000
        if (ms !in start until end) {
            val day = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()
            start = day.atStartOfDay(zone).toInstant().toEpochMilli()
            end = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
            group = days.getOrPut(day) { mutableListOf() }
        }
        group.add(item)
    }
    val format = DateTimeFormatter.ofPattern("d MMMM yyyy", Locale("ru"))
    return days.map { (day, list) -> day.format(format) to list }
}
