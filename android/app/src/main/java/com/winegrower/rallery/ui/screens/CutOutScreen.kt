package com.winegrower.rallery.ui.screens

import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.winegrower.rallery.editor.CutOutSession
import com.winegrower.rallery.editor.CutTool
import com.winegrower.rallery.editor.StickerStore
import com.winegrower.rallery.editor.Zoom
import com.winegrower.rallery.ui.AppViewModel
import com.winegrower.rallery.ui.changedBy
import com.winegrower.rallery.ui.drawGestures
import com.winegrower.rallery.ui.fitted
import com.winegrower.rallery.ui.space
import com.winegrower.rallery.ui.theme.Palette
import com.winegrower.rallery.ui.within

private const val NOTHING_FOUND = "Предмет не найден. Обведите его пальцем"

/** Cuts a person or an object out of a photo. It is kept as a sticker, unless the caller takes it with [onDone]. */
@Composable
fun CutOutScreen(vm: AppViewModel, session: CutOutSession, onClose: () -> Unit = { vm.back() }, onDone: (() -> Unit)? = null) {
    val context = LocalContext.current
    var finishing by rememberSaveable { mutableStateOf(false) }
    var leaving by remember { mutableStateOf(false) }
    val ready = session.photo != null && !session.busy
    fun close() {
        if (session.canUndo) leaving = true else onClose()
    }
    // Runs with the view model: turning the phone must not stop the search half way.
    LaunchedEffect(session) { vm.cutting(NOTHING_FOUND) { session.load(context.applicationContext) } }
    BackHandler { close() }

    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = ::close) { Text("Закрыть") }
            Box(Modifier.weight(1f))
            IconButton(enabled = ready && session.canUndo, onClick = session::undo) { Icon(Icons.AutoMirrored.Filled.Undo, "Отменить") }
            TextButton(enabled = ready && !session.empty, onClick = onDone ?: { finishing = true }) { Text("Готово") }
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            if (maxWidth > maxHeight) {
                Row(Modifier.fillMaxSize()) {
                    CutOutPane(vm, session, Modifier.weight(1f).fillMaxHeight().padding(12.dp))
                    CutOutControls(vm, session, ready, Modifier.width(360.dp).fillMaxHeight().verticalScroll(rememberScrollState()))
                }
            } else {
                Column(Modifier.fillMaxSize()) {
                    CutOutPane(vm, session, Modifier.weight(1f).fillMaxWidth().padding(12.dp))
                    CutOutControls(vm, session, ready, Modifier.fillMaxWidth())
                }
            }
        }
    }
    if (finishing && session.photo != null) StickerDialog(vm, session) { finishing = false }
    if (leaving) {
        AlertDialog(
            onDismissRequest = { leaving = false },
            confirmButton = { TextButton(onClick = { leaving = false; onClose() }) { Text("Выйти") } },
            dismissButton = { TextButton(onClick = { leaving = false }) { Text("Остаться") } },
            title = { Text("Выйти без сохранения?") },
            text = { Text(if (onDone == null) "Вырезанное пропадёт. Само фото не изменится." else "Поправки края пропадут.") },
        )
    }
}

@Composable
private fun CutOutPane(vm: AppViewModel, session: CutOutSession, modifier: Modifier) {
    Box(modifier, contentAlignment = Alignment.Center) {
        val photo = session.photo
        if (photo == null) {
            if (session.failed) Text("Не удалось открыть фото") else CircularProgressIndicator()
            return@Box
        }
        val size = Size(photo.width.toFloat(), photo.height.toFloat())
        fun view(space: Size): Matrix {
            val box = fitted(size, space)
            val zoom = session.zoom.within(size, space)
            return Matrix().apply {
                postScale(box.width / size.width, box.width / size.width)
                postTranslate(box.left, box.top)
                postScale(zoom.scale, zoom.scale, space.width / 2, space.height / 2)
                postTranslate(zoom.x, zoom.y)
            }
        }
        Canvas(
            Modifier.fillMaxSize().clipToBounds().pointerInput(session) {
                drawGestures({ session.zoom = session.zoom.changedBy(it, size, space) }) { at ->
                    session.startDrawing(view(space), at.x, at.y, session.widthDp.dp.toPx()) { hint ->
                        vm.cutting("Обведите предмет целиком") { session.apply(hint) }
                    }
                }
            },
        ) {
            session.version
            val mask = session.mask ?: return@Canvas
            drawIntoCanvas { canvas ->
                val native = canvas.nativeCanvas
                val saved = native.save()
                native.concat(view(this.size))
                native.drawBitmap(photo, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG))
                // Everything that stays behind is covered.
                native.saveLayer(0f, 0f, size.width, size.height, null)
                native.drawColor(0xD010141A.toInt())
                native.drawBitmap(mask, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT) })
                native.restore()
                session.outline?.let { path ->
                    val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        style = Paint.Style.STROKE
                        color = Palette.rust.toArgb()
                        strokeWidth = 3.dp.toPx() * size.width / (fitted(size, this@Canvas.size).width * session.zoom.scale)
                    }
                    native.drawPath(path, line)
                }
                native.restoreToCount(saved)
            }
        }
        if (session.busy) CircularProgressIndicator()
    }
}

@Composable
private fun CutOutControls(vm: AppViewModel, session: CutOutSession, enabled: Boolean, modifier: Modifier) {
    val context = LocalContext.current
    Column(modifier.padding(horizontal = 12.dp)) {
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            for (tool in CutTool.entries) {
                TextButton(enabled = enabled, onClick = { session.tool = tool }) {
                    Text(tool.title, color = if (session.tool == tool) Palette.rust else Palette.sand)
                }
            }
            if (session.zoom.scale > 1f) {
                TextButton(enabled = enabled, onClick = { session.zoom = Zoom() }) { Text("Показать целиком") }
            }
        }
        if (session.tool != CutTool.Outline) Setting("Толщина", session.widthDp, 4f..80f, enabled) { session.widthDp = it }
        Text(
            when (session.tool) {
                CutTool.Outline -> "Обведите предмет с небольшим запасом: край найдётся сам."
                CutTool.Add -> "Закрасьте то, что пропало. Двумя пальцами фото приближается."
                CutTool.Erase -> "Сотрите лишнее. Двумя пальцами фото приближается."
            },
            Modifier.padding(horizontal = 12.dp),
            style = MaterialTheme.typography.bodySmall,
        )
        Row {
            TextButton(enabled = enabled, onClick = { vm.cutting(NOTHING_FOUND) { session.find(context.applicationContext) } }) { Text("Найти самому") }
            TextButton(enabled = enabled && !session.empty, onClick = session::clear) { Text("Убрать всё") }
        }
    }
}

@Composable
private fun StickerDialog(vm: AppViewModel, session: CutOutSession, onClose: () -> Unit) {
    val context = LocalContext.current
    val store = remember { StickerStore(context) }
    var bordered by rememberSaveable { mutableStateOf(true) }
    var group by rememberSaveable { mutableStateOf<String?>(null) }
    val groups by produceState(emptyList<String>()) {
        value = store.groups().map { it.name }
        if (group == null) group = value.firstOrNull() ?: FIRST_GROUP
    }
    val sticker by produceState<Bitmap?>(null, bordered) { value = session.sticker(bordered) }
    AlertDialog(
        onDismissRequest = onClose,
        confirmButton = {
            TextButton(
                enabled = sticker != null && !group.isNullOrBlank(),
                onClick = {
                    onClose()
                    vm.saveSticker(session, group!!, sticker!!)
                },
            ) { Text("Сохранить") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Отмена") } },
        title = { Text("Новый стикер") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Box(Modifier.fillMaxWidth().height(180.dp).clip(RoundedCornerShape(12.dp)).background(Color(0xFF6F7780)), contentAlignment = Alignment.Center) {
                    sticker?.let { image -> Image(remember(image) { image.asImageBitmap() }, "Стикер", Modifier.fillMaxSize().padding(8.dp)) }
                }
                TextButton(onClick = { bordered = !bordered }) { Text("Белая кайма", color = if (bordered) Palette.rust else Palette.sand) }
                OutlinedTextField(group.orEmpty(), { group = it }, Modifier.fillMaxWidth(), label = { Text("Группа") }, singleLine = true)
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    for (name in groups) TextButton(onClick = { group = name }) { Text(name, color = if (name == group) Palette.rust else Palette.sand) }
                }
            }
        },
    )
}
