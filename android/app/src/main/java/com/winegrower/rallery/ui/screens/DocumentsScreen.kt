package com.winegrower.rallery.ui.screens

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.winegrower.rallery.core.DocType
import com.winegrower.rallery.core.FileGroup
import com.winegrower.rallery.core.GroupBy
import com.winegrower.rallery.core.InsideDocument
import com.winegrower.rallery.core.MediaItem
import com.winegrower.rallery.core.Order
import com.winegrower.rallery.core.arranged
import com.winegrower.rallery.core.counted
import com.winegrower.rallery.core.dayOf
import com.winegrower.rallery.core.extension
import com.winegrower.rallery.core.found
import com.winegrower.rallery.core.grouped
import com.winegrower.rallery.core.groupsFound
import com.winegrower.rallery.core.namedLike
import com.winegrower.rallery.core.occurrences
import com.winegrower.rallery.core.sizeText
import com.winegrower.rallery.ui.AppViewModel
import com.winegrower.rallery.ui.MediaActions
import com.winegrower.rallery.ui.Screen
import com.winegrower.rallery.ui.theme.Palette
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import java.time.format.DateTimeFormatter

private const val ALL = "all"
private const val RECENT = "recent"
private const val FAVORITES = "favorites"
private const val FOLDERS = "folders"
private val ORDERS = listOf(Order.New, Order.Name, Order.Size)

/** All documents, or those of one [folder]. */
@Composable
fun DocumentsScreen(vm: AppViewModel, folder: Screen.DocumentFolder? = null) {
    var chosen by rememberSaveable { mutableStateOf(ALL) }
    var query by rememberSaveable { mutableStateOf<String?>(null) }
    var order by rememberOrder("documents_order", Order.New)
    val all = remember(vm.documents, folder) { if (folder == null) vm.documents else vm.documents.filter { it.bucketPath == folder.path } }
    val options = remember(all, vm.recentDocuments, folder) {
        val paths = all.mapTo(HashSet()) { it.path }
        buildList {
            add(ALL to "Все")
            if (folder == null) {
                if (vm.recentDocuments.any { it in paths }) add(RECENT to "Недавние")
                if (all.any { it.favorite }) add(FAVORITES to "Избранное")
                add(FOLDERS to "Папки")
            }
            val types = all.groupingBy { DocType.of(it.path) }.eachCount()
            if (types.size > 1) for (type in DocType.entries) types[type]?.let { add(type.name to "${type.label} $it") }
        }
    }
    // The last file of its kind may have gone.
    val view = if (options.any { it.first == chosen }) chosen else ALL
    val inside by insideDocuments(vm, query.orEmpty())
    val shown = remember(all, view, query, order, vm.recentDocuments, inside) {
        val part = when (view) {
            ALL, FOLDERS -> all
            RECENT -> all.associateBy { it.path }.let { known -> vm.recentDocuments.mapNotNull(known::get) }
            FAVORITES -> all.filter { it.favorite }
            else -> all.filter { DocType.of(it.path).name == view }
        }
        part.found(query.orEmpty(), inside).let { if (view == RECENT) it else it.arranged(order) }
    }
    var picked by rememberPicked(shown)
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        if (picked.isNotEmpty()) {
            SelectionBar(vm, shown, picked) { picked = emptySet() }
        } else {
            ListHeader(folder?.name ?: "Документы", query, { query = it }, if (view == FOLDERS) "Название папки" else "Имя, дата или слова из текста", folder?.let { { vm.back() } }) {
                if (view != RECENT && view != FOLDERS) OrderMenu(ORDERS, order) { order = it }
                if (folder == null) LibraryMenu(vm)
            }
        }
        if (vm.scanning && all.isEmpty()) Text(vm.scanMessage, Modifier.padding(horizontal = 16.dp), color = Palette.sand)
        if (options.size > 1 && picked.isEmpty()) Chips(options, view) { chosen = it }
        if (view == FOLDERS) {
            val folders = remember(all, query) { all.grouped(GroupBy.Folder).groupsFound(query.orEmpty()) }
            if (folders.isEmpty()) return@Column Nothing("Ничего не найдено")
            LazyColumn(Modifier.fillMaxSize()) {
                items(folders, key = { it.key }) { FolderRow(it) { vm.open(Screen.DocumentFolder(it.key, it.title)) } }
            }
            return@Column
        }
        if (!query.isNullOrBlank() && vm.textsLeft > 0) {
            Text("Ещё читаю документы: ${vm.textsLeft}", Modifier.padding(16.dp, 8.dp), color = Palette.sand, style = MaterialTheme.typography.bodySmall)
        }
        if (shown.isEmpty()) return@Column Nothing(if (query.isNullOrBlank()) "Документов пока нет" else "Ничего не найдено")
        val state = rememberSaveable(view, order, query, saver = LazyGridState.Saver) { LazyGridState() }
        FileList(shown, order, state, headings = view != RECENT) { item ->
            // Found by its name, a document opens where one stopped reading.
            val text = remember(item, query, inside) { inside[item.id]?.takeUnless { item.namedLike(query.orEmpty()) } }
            val open = { vm.open(Screen.Document(item, query?.takeIf { text != null })) }
            DocumentRow(vm, item, text?.to(query.orEmpty()), showFolder = folder == null, selecting = picked.isNotEmpty(), selected = item.id in picked, onOpen = open) { picked = picked.toggled(item.id) }
        }
    }
}

/** Documents with words of [query] in their text. The last answer stays until the next one is there. */
@Composable
private fun insideDocuments(vm: AppViewModel, query: String): State<Map<String, InsideDocument>> {
    val found = remember { mutableStateOf(emptyMap<String, InsideDocument>()) }
    // While documents are still being read, looks again now and then.
    LaunchedEffect(query, vm.documents, (vm.textsLeft + 9) / 10) {
        if (query.trim().length < 3) {
            found.value = emptyMap()
            return@LaunchedEffect
        }
        delay(200)
        found.value = try {
            vm.repo.findInDocuments(query)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyMap()
        }
    }
    return found
}

/** The found words stand out in the line. */
@Composable
private fun Snippet(text: String, query: String) {
    val marked = remember(text, query) {
        AnnotatedString(text, occurrences(text, query).map { AnnotatedString.Range(SpanStyle(color = Palette.rust, fontWeight = FontWeight.Bold), it.first, it.last + 1) })
    }
    Text(marked, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun FolderRow(folder: FileGroup, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(16.dp, 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Filled.Folder, null, Modifier.size(40.dp), tint = Palette.rust)
        Column(Modifier.weight(1f).padding(start = 14.dp)) {
            Text(folder.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Small("${counted(folder.items.size, "документ", "документа", "документов")} · ${folder.about}")
        }
    }
}

@Composable
fun Small(text: String) {
    Text(text, maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
}

private val DAY = DateTimeFormatter.ofPattern("dd.MM.yyyy")

private fun colorOf(type: DocType) = when (type) {
    DocType.Pdf -> Color(0xFFC0453B)
    DocType.Word -> Color(0xFF3A6FC4)
    DocType.Table -> Color(0xFF2F8A57)
    DocType.Slides -> Color(0xFFC46A2B)
    DocType.Book -> Color(0xFF7D55B5)
    DocType.Text -> Color(0xFF5B6773)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DocumentRow(vm: AppViewModel, item: MediaItem, inside: Pair<InsideDocument, String>?, showFolder: Boolean, selecting: Boolean, selected: Boolean, onOpen: () -> Unit, onPick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(if (selected) Palette.card else Color.Transparent)
            .combinedClickable(onClick = { if (selecting) onPick() else onOpen() }, onLongClick = onPick)
            .padding(start = 16.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(44.dp).clip(RoundedCornerShape(8.dp)).background(colorOf(DocType.of(item.path))), contentAlignment = Alignment.Center) {
            if (selected) Icon(Icons.Filled.CheckCircle, "Выбрано", tint = Color.White)
            else Text(item.path.extension().uppercase().take(5), color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1)
        }
        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
            // The end of a long name tells files apart as often as its beginning.
            Text(item.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Small(listOfNotNull(DAY.format(dayOf(item.mtime)), sizeText(item.size), item.bucket.takeIf { showFolder && it.isNotEmpty() }).joinToString(" · "))
            if (inside != null) Snippet(inside.first.snippet, inside.second)
        }
        if (item.favorite) Icon(Icons.Filled.Favorite, "В избранном", Modifier.size(16.dp), tint = Palette.danger)
        if (selecting) Box(Modifier.size(48.dp)) else DocumentMenu(vm, item, showFolder)
    }
}

@Composable
private fun DocumentMenu(vm: AppViewModel, item: MediaItem, showFolder: Boolean) {
    val context = LocalContext.current
    var open by remember { mutableStateOf(false) }
    var rename by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.Filled.MoreVert, "Действия") }
        DropdownMenu(open, { open = false }) {
            DropdownMenuItem({ Text("Поделиться") }, { open = false; MediaActions.share(context, listOf(item)) })
            DropdownMenuItem({ Text("Открыть через…") }, { open = false; MediaActions.openWith(context, item) })
            DropdownMenuItem({ Text(if (item.favorite) "Убрать из избранного" else "В избранное") }, { open = false; vm.favorite(listOf(item.id), !item.favorite) })
            DropdownMenuItem({ Text("Переименовать") }, { open = false; rename = true })
            if (showFolder) DropdownMenuItem({ Text("Показать папку") }, { open = false; vm.open(Screen.DocumentFolder(item.bucketPath, item.bucket)) })
            DropdownMenuItem({ Text("В корзину") }, { open = false; vm.trash(listOf(item.id)) })
        }
    }
    if (rename) {
        // Without its ending the file would not be a document any more.
        val file = item.path.substringAfterLast('/')
        val ending = file.substringAfterLast('.', "")
        RenameDialog(file.removeSuffix(".$ending"), { rename = false }) {
            rename = false
            if (it.isNotBlank()) vm.rename(item.id, "${it.trim()}.$ending")
        }
    }
}
