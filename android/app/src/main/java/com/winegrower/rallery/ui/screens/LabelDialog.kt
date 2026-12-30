package com.winegrower.rallery.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.FormatAlignLeft
import androidx.compose.material.icons.automirrored.filled.FormatAlignRight
import androidx.compose.material.icons.filled.FormatAlignCenter
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.winegrower.rallery.editor.EditorSession
import com.winegrower.rallery.editor.LayerContent
import com.winegrower.rallery.editor.TextAlign
import com.winegrower.rallery.editor.TextFont
import com.winegrower.rallery.ui.theme.Palette

@Composable
internal fun LabelDialog(session: EditorSession, old: LayerContent.Label?, onClose: () -> Unit, onDone: (LayerContent.Label) -> Unit) {
    var text by rememberSaveable(stateSaver = TextFieldValue.Saver) {
        val start = old?.text.orEmpty()
        mutableStateOf(TextFieldValue(start, TextRange(start.length)))
    }
    var color by rememberSaveable { mutableIntStateOf(old?.color ?: Color.White.toArgb()) }
    var bold by rememberSaveable { mutableStateOf(old?.bold ?: true) }
    var plate by rememberSaveable { mutableStateOf(old?.plate ?: false) }
    var font by rememberSaveable { mutableStateOf(old?.font ?: TextFont.Plain) }
    var outlined by rememberSaveable { mutableStateOf(old != null && old.outline > 0f) }
    var outline by rememberSaveable { mutableFloatStateOf(old?.outline?.takeIf { it > 0f } ?: 0.06f) }
    var shadow by rememberSaveable { mutableStateOf(old?.shadow ?: false) }
    var align by rememberSaveable { mutableStateOf(old?.align ?: TextAlign.Center) }
    // Until a colour is picked, the outline stands out from the letters whatever their colour is.
    var outlineColor by rememberSaveable { mutableStateOf(old?.outlineColor?.takeIf { old.outline > 0f }) }
    val edge = outlineColor ?: (if (Color(color).luminance() > 0.2f) Color.Black else Color.White).toArgb()
    val label = remember(text.text, color, bold, plate, font, outlined, outline, edge, shadow, align) {
        LayerContent.Label(text.text.trim(), color, bold, plate, font, if (outlined) outline else 0f, edge, shadow, align)
    }
    val focus = remember { FocusRequester() }
    AlertDialog(
        onDismissRequest = onClose,
        confirmButton = {
            TextButton(enabled = label.text.isNotEmpty(), onClick = { onDone(label) }) { Text("Готово") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Отмена") } },
        text = {
            Column {
                LabelPreview(if (label.text.isEmpty()) label.copy(text = "Текст") else label)
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth().focusRequester(focus), label = { Text("Текст") }, maxLines = 4)
                    // Here and not outside: the dialog puts its contents together later than itself.
                    LaunchedEffect(Unit) { focus.requestFocus() }
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        for (option in TextFont.entries) {
                            TextButton(onClick = { font = option }) {
                                Text(
                                    option.title,
                                    color = if (font == option) Palette.rust else Palette.sand,
                                    fontFamily = remember(option) { FontFamily(option.typeface(bold = false)) },
                                    fontSize = 18.sp,
                                )
                            }
                        }
                    }
                    ColorRow(session::snapshot, color, enabled = true) { color = it }
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        val icon = when (align) {
                            TextAlign.Center -> Icons.Filled.FormatAlignCenter
                            TextAlign.Left -> Icons.AutoMirrored.Filled.FormatAlignLeft
                            TextAlign.Right -> Icons.AutoMirrored.Filled.FormatAlignRight
                        }
                        // Every tap goes on to the next way.
                        IconButton(onClick = { align = TextAlign.entries[(align.ordinal + 1) % TextAlign.entries.size] }) {
                            Icon(icon, "Выравнивание: ${align.title}", tint = Palette.sand)
                        }
                        TextButton(enabled = font.hasBold, onClick = { bold = !bold }) {
                            Text("Жирный", color = if (!font.hasBold) Color.Gray else if (bold) Palette.rust else Palette.sand)
                        }
                        TextButton(onClick = { plate = !plate }) { Text("Подложка", color = if (plate) Palette.rust else Palette.sand) }
                        TextButton(onClick = { outlined = !outlined }) { Text("Обводка", color = if (outlined) Palette.rust else Palette.sand) }
                        TextButton(onClick = { shadow = !shadow }) { Text("Тень", color = if (shadow) Palette.rust else Palette.sand) }
                    }
                    if (outlined) {
                        ColorRow(session::snapshot, edge, enabled = true, purpose = "Обводка: ") { outlineColor = it }
                        Setting("Толщина обводки", outline, 0.01f..0.2f, enabled = true) { outline = it }
                    }
                }
            }
        },
    )
}

/** The text as it will look on the photo. The grey shows both white and black letters. */
@Composable
private fun LabelPreview(label: LayerContent.Label) {
    Canvas(Modifier.fillMaxWidth().height(96.dp).clip(RoundedCornerShape(8.dp)).background(Color(0xFF6F7780))) {
        val bounds = label.bounds()
        val scale = minOf(size.width / bounds.width(), size.height / bounds.height(), 0.5f * density) * 0.95f
        drawIntoCanvas { canvas ->
            val native = canvas.nativeCanvas
            val saved = native.save()
            native.translate(size.width / 2, size.height / 2)
            native.scale(scale, scale)
            label.draw(native)
            native.restoreToCount(saved)
        }
    }
}
