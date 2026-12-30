package com.winegrower.rallery.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.winegrower.rallery.editor.Area
import com.winegrower.rallery.editor.Collage
import com.winegrower.rallery.editor.CollageLayout
import com.winegrower.rallery.editor.CollageRatio
import com.winegrower.rallery.editor.CollageSession
import com.winegrower.rallery.editor.MediaEditor
import com.winegrower.rallery.ui.AppViewModel
import com.winegrower.rallery.ui.fitted
import com.winegrower.rallery.ui.space
import com.winegrower.rallery.ui.theme.Palette
import kotlin.math.min

private const val NEW_SHOT = -1

/** Puts several photos into one picture. */
@Composable
fun CollageScreen(vm: AppViewModel, session: CollageSession) {
    var leaving by remember { mutableStateOf(false) }
    // The cell a photo is being chosen for, or NEW_SHOT.
    var picking by rememberSaveable { mutableStateOf<Int?>(null) }
    val collage = session.collage
    val enabled = !session.saving
    LaunchedEffect(session) { vm.loadCollage(session) }
    fun close() {
        if (session.changed) leaving = true else vm.back()
    }
    // Leaving while saving would hide whether it worked.
    BackHandler { if (enabled) close() }
    picking?.let { at ->
        PicturePicker(vm, onClose = { picking = null }) {
            picking = null
            vm.putIntoCollage(session, it.path, at.takeIf { it != NEW_SHOT })
        }
        return
    }

    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(enabled = enabled, onClick = ::close) { Text("Закрыть") }
            Box(Modifier.weight(1f))
            TextButton(enabled = enabled && collage != null, onClick = { vm.saveCollage(session) }) {
                Text(if (enabled) "Сохранить" else "Сохраняю…")
            }
        }
        if (collage == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                if (session.failed) Text("Не удалось открыть фото") else CircularProgressIndicator()
            }
            return@Column
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            if (maxWidth > maxHeight) {
                Row(Modifier.fillMaxSize()) {
                    CollagePane(session, collage, Modifier.weight(1f).fillMaxHeight().padding(12.dp))
                    CollageControls(session, collage, enabled, Modifier.width(360.dp).fillMaxHeight().verticalScroll(rememberScrollState())) { picking = it }
                }
            } else {
                Column(Modifier.fillMaxSize()) {
                    CollagePane(session, collage, Modifier.weight(1f).fillMaxWidth().padding(12.dp))
                    CollageControls(session, collage, enabled, Modifier.fillMaxWidth()) { picking = it }
                }
            }
        }
    }
    if (leaving) {
        AlertDialog(
            onDismissRequest = { leaving = false },
            confirmButton = { TextButton(onClick = { leaving = false; vm.back() }) { Text("Выйти") } },
            dismissButton = { TextButton(onClick = { leaving = false }) { Text("Остаться") } },
            title = { Text("Выйти без сохранения?") },
            text = { Text("Коллаж пропадёт. Сами фото не изменятся.") },
        )
    }
}

private fun Collage.box(space: Size): Rect = fitted(Size(ratio.value, 1f), space)

@Composable
private fun CollagePane(session: CollageSession, collage: Collage, modifier: Modifier) {
    Canvas(modifier.semantics { contentDescription = "Коллаж" }.pointerInput(session) { collageGestures(session) }) {
        val box = collage.box(size)
        translate(box.left, box.top) {
            drawIntoCanvas { canvas ->
                collage.draw(canvas.nativeCanvas, box.width, box.height) { shot, _ -> session.picture(shot) }
            }
            session.selected?.let(collage.frames(box.width, box.height)::getOrNull)?.let { frame ->
                val corner = min(collage.round * min(box.width, box.height), min(frame.width, frame.height) / 2)
                drawRoundRect(
                    Palette.rust,
                    Offset(frame.left, frame.top),
                    Size(frame.width, frame.height),
                    CornerRadius(corner),
                    Stroke(3.dp.toPx()),
                )
            }
        }
    }
}

/** A tap chooses a photo; fingers move and enlarge the one they started on. */
private suspend fun PointerInputScope.collageGestures(session: CollageSession) = awaitEachGesture {
    val start = awaitFirstDown().also { it.consume() }.position
    val box = session.collage?.box(space) ?: return@awaitEachGesture
    fun frames() = session.collage!!.frames(box.width, box.height)
    val at = frames().indexOfFirst { it.contains(start.x - box.left, start.y - box.top) }
    var travelled = Offset.Zero
    var moving = false
    do {
        val event = awaitPointerEvent()
        val pan = event.calculatePan()
        travelled += pan
        if (event.changes.count { it.pressed } > 1 || travelled.getDistance() > viewConfiguration.touchSlop) moving = true
        val centre = event.calculateCentroid(useCurrent = false)
        if (moving && centre.isSpecified) {
            val zoom = event.calculateZoom()
            session.edit { old ->
                // The photos may have been changed by a button meanwhile.
                val shot = old.shots.getOrNull(at) ?: return@edit old
                val framing = shot.framing.moved(
                    shot.width.toFloat(), shot.height.toFloat(), frames()[at],
                    zoom, centre.x - box.left, centre.y - box.top, pan.x, pan.y,
                )
                old.copy(shots = old.shots.toMutableList().apply { this[at] = shot.copy(framing = framing) })
            }
        }
        event.changes.forEach { it.consume() }
    } while (event.changes.any { it.pressed })
    if (!moving && !session.saving) session.tap(at.takeIf { it >= 0 })
}

@Composable
private fun CollageControls(session: CollageSession, collage: Collage, enabled: Boolean, modifier: Modifier, onPick: (Int) -> Unit) {
    val selected = session.selected?.takeIf { it in collage.shots.indices }
    Column(modifier.padding(horizontal = 12.dp)) {
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            if (selected == null) {
                TextButton(enabled = enabled && collage.shots.size < CollageLayout.MAX, onClick = { onPick(NEW_SHOT) }) { Text("+ Фото") }
            } else {
                TextButton(enabled = enabled, onClick = { onPick(selected) }) { Text("Заменить") }
                Choice("Поменять местами", session.swapping, enabled) { session.swapping = !session.swapping }
                TextButton(enabled = enabled && collage.shots.size > CollageLayout.MIN, onClick = { session.remove(selected) }) { Text("Убрать") }
            }
        }
        Text(
            when {
                selected == null -> "Нажмите на фото, чтобы заменить или убрать его. Пальцем фото двигается, двумя — приближается."
                session.swapping -> "Теперь нажмите на другое фото."
                else -> "Нажмите на фото ещё раз, чтобы снять выбор."
            },
            Modifier.padding(horizontal = 12.dp),
            style = MaterialTheme.typography.bodySmall,
        )
        Row(
            Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            CollageLayout.forCount(collage.shots.size).forEachIndexed { at, layout ->
                LayoutIcon(layout, collage.ratio.value, layout == collage.layout, "Сетка ${at + 1}", enabled) {
                    session.edit { it.copy(layout = layout) }
                }
            }
        }
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            for (ratio in CollageRatio.entries) Choice(ratio.title, ratio == collage.ratio, enabled) { session.edit { it.copy(ratio = ratio) } }
        }
        Setting("Отступы", collage.gap, 0f..0.08f, enabled) { value -> session.edit { it.copy(gap = value) } }
        Setting("Скругление", collage.round, 0f..0.15f, enabled) { value -> session.edit { it.copy(round = value) } }
        ColorRow({ MediaEditor.snapshot(collage, 1024, session::picture) }, collage.color, enabled, "Фон: ") { color ->
            session.edit { it.copy(color = color) }
        }
    }
}

@Composable
private fun LayoutIcon(layout: CollageLayout, ratio: Float, chosen: Boolean, title: String, enabled: Boolean, onClick: () -> Unit) {
    Canvas(Modifier.size(44.dp).clickable(enabled, onClick = onClick).semantics { contentDescription = title }) {
        val box = fitted(Size(ratio, 1f), size)
        val gap = 1.dp.toPx()
        fun Area.inBox() = Rect(
            box.left + left * box.width + gap, box.top + top * box.height + gap,
            box.left + right * box.width - gap, box.top + bottom * box.height - gap,
        )
        for (cell in layout.cells) {
            val area = cell.inBox()
            drawRect(if (chosen) Palette.rust else Palette.sand, area.topLeft, area.size)
        }
    }
}
