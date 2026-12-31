package com.winegrower.rallery.ui.screens

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.winegrower.rallery.docs.Chapter
import com.winegrower.rallery.ui.theme.Palette

enum class Paper(val label: String, val back: Color, val ink: Color) {
    Dark("Тёмный", Palette.background, Color(0xFFE8EDF2)),
    Sepia("Бумага", Color(0xFFF4ECD8), Color(0xFF433422)),
    Light("Белый", Color.White, Color(0xFF1A1A1A)),
}

/** How texts are shown; the same for all of them and kept for the next time. */
class ReadingStyle(private val prefs: SharedPreferences) {
    var size by mutableIntStateOf(prefs.getInt("reading_size", 17))
        private set
    var paper by mutableStateOf(Paper.entries.find { it.name == prefs.getString("reading_paper", null) } ?: Paper.Dark)
        private set
    var serif by mutableStateOf(prefs.getBoolean("reading_serif", false))
        private set
    val font: FontFamily get() = if (serif) FontFamily.Serif else FontFamily.Default

    fun resize(by: Int) {
        size = (size + by).coerceIn(SIZES)
        prefs.edit().putInt("reading_size", size).apply()
    }

    fun choose(value: Paper) {
        paper = value
        prefs.edit().putString("reading_paper", value.name).apply()
    }

    fun chooseSerif(value: Boolean) {
        serif = value
        prefs.edit().putBoolean("reading_serif", value).apply()
    }

    companion object {
        val SIZES = 12..34
        fun of(context: Context) = ReadingStyle(context.getSharedPreferences("ui", Context.MODE_PRIVATE))
    }
}

/** The table of contents of the open document. The panes fill it in and follow what is chosen. */
class Contents {
    var chapters by mutableStateOf(emptyList<Chapter>())
    var open by mutableStateOf(false)
    /** How far one has read, for the header. */
    var progress by mutableStateOf("")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StyleSheet(style: ReadingStyle, onClose: () -> Unit) {
    // Without a veil the text shows at once what has changed.
    ModalBottomSheet(onClose, containerColor = Palette.card, scrimColor = Color.Transparent) {
        Column(Modifier.padding(horizontal = 24.dp).navigationBarsPadding().padding(bottom = 16.dp), Arrangement.spacedBy(16.dp)) {
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
                Text("Размер текста", Modifier.weight(1f))
                OutlinedButton({ style.resize(-1) }, enabled = style.size > ReadingStyle.SIZES.first) { Text("А−", Modifier.semantics { contentDescription = "Мельче" }) }
                Text("${style.size}")
                OutlinedButton({ style.resize(1) }, enabled = style.size < ReadingStyle.SIZES.last) { Text("А+", Modifier.semantics { contentDescription = "Крупнее" }) }
            }
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp)) {
                for (paper in Paper.entries) {
                    val chosen = style.paper == paper
                    Box(
                        Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(12.dp))
                            .background(paper.back)
                            .border(2.dp, if (chosen) Palette.rust else Color.Gray.copy(alpha = 0.4f), RoundedCornerShape(12.dp))
                            .clickable { style.choose(paper) }
                            .semantics { selected = chosen; role = Role.RadioButton }
                            .padding(vertical = 14.dp),
                        contentAlignment = Alignment.Center,
                    ) { Text(paper.label, color = paper.ink) }
                }
            }
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                Text("Шрифт", Modifier.weight(1f))
                FilterChip(!style.serif, { style.chooseSerif(false) }, { Text("Обычный") })
                FilterChip(style.serif, { style.chooseSerif(true) }, { Text("Книжный", fontFamily = FontFamily.Serif) })
            }
        }
    }
}

/** [current] is the number of the chapter one is in, or -1. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ContentsSheet(contents: Contents, current: Int, label: (Chapter) -> String?, onChoose: (Chapter) -> Unit) {
    if (!contents.open) return
    ModalBottomSheet({ contents.open = false }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Palette.card) {
        Text("Оглавление", Modifier.padding(horizontal = 24.dp).padding(bottom = 8.dp), style = MaterialTheme.typography.titleLarge)
        val state = rememberLazyListState((current - 3).coerceAtLeast(0))
        LazyColumn(Modifier.navigationBarsPadding(), state) {
            itemsIndexed(contents.chapters) { i, chapter ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable { contents.open = false; onChoose(chapter) }
                        .padding(start = (24 + 16 * (chapter.level - 1).coerceAtMost(4)).dp, end = 24.dp, top = 12.dp, bottom = 12.dp),
                    Arrangement.spacedBy(12.dp),
                ) {
                    val here = i == current
                    Text(
                        chapter.title,
                        Modifier.weight(1f),
                        color = if (here) Palette.rust else Color.Unspecified,
                        fontWeight = if (here) FontWeight.Bold else null,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                    label(chapter)?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
            }
        }
    }
}
