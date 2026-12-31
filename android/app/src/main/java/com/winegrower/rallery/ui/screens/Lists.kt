package com.winegrower.rallery.ui.screens

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.winegrower.rallery.core.MediaItem
import com.winegrower.rallery.core.Order
import com.winegrower.rallery.core.dayOf
import com.winegrower.rallery.core.periodOf
import com.winegrower.rallery.core.sizeText
import com.winegrower.rallery.core.clock
import com.winegrower.rallery.ui.AppViewModel
import com.winegrower.rallery.ui.FastScroller
import com.winegrower.rallery.ui.Screen
import com.winegrower.rallery.ui.theme.Palette
import java.time.LocalDate

/** What the lists of documents and of music have in common. */

/** Kept until it is changed again, also when the app is closed. */
@Composable
fun rememberOrder(key: String, default: Order): MutableState<Order> {
    val prefs = LocalContext.current.getSharedPreferences("ui", Context.MODE_PRIVATE)
    val state = remember(key) { mutableStateOf(Order.entries.find { it.name == prefs.getString(key, null) } ?: default) }
    LaunchedEffect(state.value) { prefs.edit().putString(key, state.value.name).apply() }
    return state
}

/** The title with buttons; while searching, the field takes their place. A null [query] means no search. */
@Composable
fun ListHeader(title: String, query: String?, onQuery: (String?) -> Unit, hint: String, onBack: (() -> Unit)?, actions: @Composable () -> Unit) {
    if (query != null) {
        val focus = remember { FocusRequester() }
        // Coming back to the list with a search in it must not bring the keyboard up.
        var asked by rememberSaveable { mutableStateOf(false) }
        LaunchedEffect(Unit) {
            if (!asked) focus.requestFocus()
            asked = true
        }
        BackHandler { onQuery(null) }
        OutlinedTextField(
            value = query,
            onValueChange = onQuery,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp).focusRequester(focus),
            placeholder = { Text(hint, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            leadingIcon = { Icon(Icons.Filled.Search, null) },
            trailingIcon = { IconButton(onClick = { onQuery(null) }) { Icon(Icons.Filled.Close, "Закрыть поиск") } },
            singleLine = true,
        )
        return
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (onBack != null) IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Назад") }
        Text(
            title,
            Modifier.weight(1f).padding(start = if (onBack == null) 12.dp else 0.dp),
            style = MaterialTheme.typography.headlineSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        IconButton(onClick = { onQuery("") }) { Icon(Icons.Filled.Search, "Поиск") }
        actions()
    }
}

@Composable
fun OrderMenu(options: List<Order>, current: Order, onChoose: (Order) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.AutoMirrored.Filled.Sort, "Порядок") }
        DropdownMenu(open, { open = false }) {
            for (order in options) {
                DropdownMenuItem(
                    { Text(order.label) },
                    { open = false; onChoose(order) },
                    trailingIcon = { if (order == current) Icon(Icons.Filled.Check, "Выбрано") },
                )
            }
        }
    }
}

/** Every option is one tap away; [options] are keys with labels. */
@Composable
fun Chips(options: List<Pair<String, String>>, current: String, onChoose: (String) -> Unit) {
    LazyRow(contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(options, key = { it.first }) { (key, label) -> FilterChip(key == current, { onChoose(key) }, { Text(label) }) }
    }
}

/** Selected files; the ones that leave the list are not selected any more. */
@Composable
fun rememberPicked(items: List<MediaItem>): MutableState<Set<String>> {
    val picked = remember { mutableStateOf(emptySet<String>()) }
    LaunchedEffect(items) {
        if (picked.value.isNotEmpty()) picked.value = picked.value intersect items.mapTo(HashSet()) { it.id }
    }
    BackHandler(enabled = picked.value.isNotEmpty()) { picked.value = emptySet() }
    return picked
}

fun Set<String>.toggled(id: String): Set<String> = if (id in this) this - id else this + id

private fun labelOf(item: MediaItem, order: Order, today: LocalDate): String = when (order) {
    Order.New -> periodOf(dayOf(item.mtime), today)
    Order.Name -> item.name.trim().take(1).uppercase()
    Order.Size -> sizeText(item.size)
    Order.Length -> clock(item.durationMs)
}

/** Rows, two or more side by side on a wide screen. With [headings], files sorted by date are split by it. */
@Composable
fun FileList(
    items: List<MediaItem>,
    order: Order,
    state: LazyGridState,
    headings: Boolean,
    top: (@Composable () -> Unit)? = null,
    row: @Composable (MediaItem) -> Unit,
) {
    val today = LocalDate.now()
    val sections = remember(items, order, headings, today) {
        if (headings && order == Order.New) items.groupBy { labelOf(it, order, today) }.toList() else listOf("" to items)
    }
    // What stands at every place, to name it under the fast-scroll handle.
    val places = remember(sections, top != null) {
        buildList<MediaItem?> {
            if (top != null) add(null)
            for ((title, files) in sections) {
                if (title.isNotEmpty()) add(files.first())
                addAll(files)
            }
        }
    }
    Box(Modifier.fillMaxSize()) {
        LazyVerticalGrid(GridCells.Adaptive(340.dp), Modifier.fillMaxSize(), state) {
            if (top != null) item(span = { GridItemSpan(maxLineSpan) }) { top() }
            for ((title, files) in sections) {
                if (title.isNotEmpty()) {
                    item(span = { GridItemSpan(maxLineSpan) }) { Text(title, Modifier.padding(16.dp, 12.dp, 16.dp, 4.dp), color = Palette.sand) }
                }
                items(files, key = { it.id }) { row(it) }
            }
        }
        FastScroller(state) { index -> places.getOrNull(index)?.let { labelOf(it, order, today) }.orEmpty() }
    }
}

/** The menu both lists have for the rest. */
@Composable
fun LibraryMenu(vm: AppViewModel, more: @Composable (close: () -> Unit) -> Unit = {}) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.Filled.MoreVert, "Ещё") }
        DropdownMenu(open, { open = false }) {
            more { open = false }
            DropdownMenuItem({ Text("Скрытые") }, { open = false; vm.open(Screen.Hidden) })
            DropdownMenuItem({ Text("Резервная копия") }, { open = false; vm.open(Screen.Backup) })
            DropdownMenuItem({ Text("Обновить") }, { open = false; vm.startScan() })
        }
    }
}

@Composable
fun Nothing(text: String) {
    Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) { Text(text) }
}
