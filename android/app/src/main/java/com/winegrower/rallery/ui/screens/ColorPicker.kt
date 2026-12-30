package com.winegrower.rallery.ui.screens

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Colorize
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.winegrower.rallery.editor.EditorSession
import com.winegrower.rallery.ui.theme.Palette

private val READY_COLORS = listOf(
    "Красный" to Color(0xFFFF0000),
    "Оранжевый" to Color(0xFFFF8A00),
    "Жёлтый" to Color(0xFFFFE600),
    "Зелёный" to Color(0xFF16C147),
    "Голубой" to Color(0xFF19C8E8),
    "Синий" to Color(0xFF1F5BFF),
    "Фиолетовый" to Color(0xFF8B3DFF),
    "Розовый" to Color(0xFFFF4FA3),
    "Коричневый" to Color(0xFF8A5A34),
    "Белый" to Color.White,
    "Серый" to Color(0xFF808080),
    "Чёрный" to Color.Black,
)

/** Ready colours, then any other: from the palette or from the photo. [purpose] tells two rows apart when read aloud. */
@Composable
internal fun ColorRow(session: EditorSession, chosen: Int?, enabled: Boolean, purpose: String = "", onPick: (Int) -> Unit) {
    // Not kept when the phone is turned: the controls are laid out anew there, and a dialog would come back later by itself.
    var palette by remember { mutableStateOf(false) }
    var dropper by remember { mutableStateOf(false) }

    @Composable
    fun Dot(name: String, color: Color, selected: Boolean, icon: ImageVector? = null, onClick: () -> Unit) {
        Box(
            Modifier
                .size(36.dp)
                .clip(CircleShape)
                .background(color)
                .border(if (selected) 4.dp else 1.dp, if (selected) Palette.rust else Color.Gray, CircleShape)
                .clickable(enabled, onClick = onClick)
                .semantics { contentDescription = purpose + name },
            contentAlignment = Alignment.Center,
        ) {
            if (icon != null) Icon(icon, null, Modifier.size(20.dp), tint = Palette.sand)
        }
    }
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Dot("Пипетка", Palette.card, false, Icons.Filled.Colorize) { dropper = true }
        Dot("Палитра", Palette.card, false, Icons.Filled.Palette) { palette = true }
        if (chosen != null && READY_COLORS.none { it.second.toArgb() == chosen }) Dot("Свой цвет", Color(chosen), true) { palette = true }
        for ((name, color) in READY_COLORS) Dot(name, color, chosen == color.toArgb()) { onPick(color.toArgb()) }
    }
    if (palette) PaletteDialog(chosen ?: Color.Red.toArgb(), { palette = false }) { onPick(it); palette = false }
    if (dropper) DropperDialog(session, { dropper = false }) { onPick(it); dropper = false }
}

/** Reports every place the finger touches, in parts of the size. */
private fun Modifier.touched(onTouch: (Float, Float) -> Unit) = pointerInput(onTouch) {
    fun report(at: Offset) = onTouch((at.x / size.width).coerceIn(0f, 1f), (at.y / size.height).coerceIn(0f, 1f))
    awaitEachGesture {
        val down = awaitFirstDown()
        down.consume()
        report(down.position)
        do {
            val event = awaitPointerEvent()
            // Consumed, so that the dialog around does not scroll.
            event.changes.forEach { it.consume() }
            event.changes.find { it.id == down.id && it.pressed }?.let { report(it.position) }
        } while (event.changes.any { it.pressed })
    }
}

private fun DrawScope.ring(x: Float, y: Float) {
    drawCircle(Color.Black, 11.dp.toPx(), Offset(x, y), style = Stroke(4.dp.toPx()))
    drawCircle(Color.White, 11.dp.toPx(), Offset(x, y), style = Stroke(2.dp.toPx()))
}

@Composable
private fun ColorDialog(title: String, color: Int?, onClose: () -> Unit, onPick: (Int) -> Unit, content: @Composable () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        confirmButton = { TextButton(enabled = color != null, onClick = { onPick(color!!) }) { Text("Выбрать") } },
        dismissButton = { TextButton(onClick = onClose) { Text("Отмена") } },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(title, Modifier.weight(1f))
                    Box(Modifier.size(72.dp, 36.dp).clip(CircleShape).background(Color(color ?: 0)).border(1.dp, Color.Gray, CircleShape))
                }
                content()
            }
        },
    )
}

@Composable
private fun PaletteDialog(start: Int, onClose: () -> Unit, onPick: (Int) -> Unit) {
    val first = remember { FloatArray(3).also { android.graphics.Color.colorToHSV(start, it) } }
    var hue by rememberSaveable { mutableFloatStateOf(first[0]) }
    var saturation by rememberSaveable { mutableFloatStateOf(first[1]) }
    var value by rememberSaveable { mutableFloatStateOf(first[2]) }
    ColorDialog("Палитра", Color.hsv(hue, saturation, value).toArgb(), onClose, onPick) {
        Canvas(
            Modifier.fillMaxWidth().height(36.dp).clip(RoundedCornerShape(8.dp))
                .touched(remember { { x, _ -> hue = x * 359.9f } })
                .semantics { contentDescription = "Оттенок" },
        ) {
            drawRect(Brush.horizontalGradient(List(7) { Color.hsv(it * 60f % 360, 1f, 1f) }))
            ring(hue / 360 * size.width, size.height / 2)
        }
        Canvas(
            Modifier.fillMaxWidth().height(130.dp).clip(RoundedCornerShape(8.dp))
                .touched(remember { { x, y -> saturation = x; value = 1 - y } })
                .semantics { contentDescription = "Насыщенность и яркость" },
        ) {
            drawRect(Brush.horizontalGradient(listOf(Color.White, Color.hsv(hue, 1f, 1f))))
            drawRect(Brush.verticalGradient(listOf(Color.Transparent, Color.Black)))
            ring(saturation * size.width, (1 - value) * size.height)
        }
    }
}

/** Takes the colour under the finger from the photo as it looks now. */
@Composable
private fun DropperDialog(session: EditorSession, onClose: () -> Unit, onPick: (Int) -> Unit) {
    val picture by produceState<Bitmap?>(null, session) { value = session.snapshot() }
    var at by remember { mutableStateOf<Offset?>(null) }
    val color = picture?.let { image ->
        at?.let { image.getPixel((it.x * image.width).toInt().coerceAtMost(image.width - 1), (it.y * image.height).toInt().coerceAtMost(image.height - 1)) }
    }
    ColorDialog("Коснитесь фото", color, onClose, onPick) {
        Box(Modifier.fillMaxWidth().heightIn(min = 120.dp), contentAlignment = Alignment.Center) {
            val image = picture
            if (image == null) {
                CircularProgressIndicator()
            } else {
                Box(Modifier.heightIn(max = 360.dp).aspectRatio(image.width / image.height.toFloat())) {
                    Image(
                        remember(image) { image.asImageBitmap() },
                        "Фото для пипетки",
                        Modifier.matchParentSize().touched(remember { { x, y -> at = Offset(x, y) } }),
                    )
                    Canvas(Modifier.matchParentSize()) { at?.let { ring(it.x * size.width, it.y * size.height) } }
                }
            }
        }
    }
}
