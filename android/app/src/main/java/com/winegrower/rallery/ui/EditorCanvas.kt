package com.winegrower.rallery.ui

import android.graphics.Matrix
import android.graphics.RectF
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateRotation
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import com.winegrower.rallery.editor.EditorDocument
import com.winegrower.rallery.editor.EditorSession
import com.winegrower.rallery.editor.Layer
import com.winegrower.rallery.ui.theme.Palette

enum class EditorMode { View, Draw, Layers }

/** The edited photo as it will be saved, with gestures for the brush or for moving layers. */
@Composable
fun EditorCanvas(session: EditorSession, mode: EditorMode, modifier: Modifier) {
    Canvas(
        modifier.clipToBounds().pointerInput(session, mode) {
            when (mode) {
                EditorMode.View -> {}
                EditorMode.Draw -> brushGestures(session)
                EditorMode.Layers -> layerGestures(session)
            }
        },
    ) {
        val region = session.document.region()
        val box = fitted(Size(region.width(), region.height()), size)
        drawDocument(session, region, box)
        if (mode == EditorMode.Layers) {
            session.document.layer(session.selected)?.takeIf { it.visible }?.let { outline(it, session.document.onScreen(size)) }
        }
    }
}

/** Paints the part [area] of the turned photo into [box]. */
fun DrawScope.drawDocument(session: EditorSession, area: RectF, box: Rect) {
    val photo = session.photo ?: return
    session.strokeVersion
    val document = session.document
    clipRect(box.left, box.top, box.right, box.bottom) {
        drawRect(Color.Black)
        drawIntoCanvas { canvas ->
            val native = canvas.nativeCanvas
            val saved = native.save()
            native.translate(box.left, box.top)
            native.concat(document.view(area, box.width / area.width()))
            document.draw(native, photo, session::picture)
            native.restoreToCount(saved)
        }
    }
}

private fun EditorDocument.onScreen(space: Size): Matrix {
    val region = region()
    val box = fitted(Size(region.width(), region.height()), space)
    return view(region, box.width / region.width()).apply { postTranslate(box.left, box.top) }
}

private fun DrawScope.outline(layer: Layer, view: Matrix) {
    val edges = layer.bounds() ?: return
    val corners = floatArrayOf(
        edges.left, edges.top, edges.right, edges.top, edges.right, edges.bottom, edges.left, edges.bottom,
    )
    Matrix(view).apply { preConcat(layer.matrix) }.mapPoints(corners)
    val points = List(4) { Offset(corners[it * 2], corners[it * 2 + 1]) }
    for (i in 0..3) {
        drawLine(Color.Black.copy(alpha = 0.6f), points[i], points[(i + 1) % 4], 4.dp.toPx())
        drawLine(Palette.rust, points[i], points[(i + 1) % 4], 2.dp.toPx())
    }
}

private fun PointerInputScope.view(session: EditorSession) =
    session.document.onScreen(Size(size.width.toFloat(), size.height.toFloat()))

@OptIn(ExperimentalComposeUiApi::class)
private suspend fun PointerInputScope.brushGestures(session: EditorSession) = awaitEachGesture {
    val down = awaitFirstDown()
    if (session.saving) return@awaitEachGesture
    down.consume()
    val stroke = session.startStroke(
        view(session), down.position.x, down.position.y, session.brush.widthDp.dp.toPx(),
    ) ?: return@awaitEachGesture
    try {
        while (true) {
            val change = awaitPointerEvent().changes.find { it.id == down.id } ?: break
            if (!change.pressed) break
            // Points between two frames keep fast curves round.
            change.historical.forEach { stroke.extend(it.position.x, it.position.y) }
            stroke.extend(change.position.x, change.position.y)
            change.consume()
        }
    } finally {
        stroke.finish()
    }
}

/** A tap selects a layer, one finger moves the selected one, two fingers also resize and turn it. */
private suspend fun PointerInputScope.layerGestures(session: EditorSession) = awaitEachGesture {
    val start = awaitFirstDown().position
    var travelled = Offset.Zero
    var moving = false
    try {
        do {
            val event = awaitPointerEvent()
            if (session.saving) return@awaitEachGesture
            val fingers = event.changes.count { it.pressed }
            val pan = event.calculatePan()
            if (!moving) {
                travelled += pan
                if (fingers > 1 || travelled.getDistance() > viewConfiguration.touchSlop) {
                    moving = true
                    val view = view(session)
                    val current = session.document.layer(session.selected)
                    val holdsCurrent = current != null && (fingers > 1 || session.touches(current, view, start.x, start.y))
                    if (!holdsCurrent) session.layerAt(view, start.x, start.y)?.let { session.selected = it.id }
                }
            }
            if (moving) {
                val centre = event.calculateCentroid(useCurrent = false)
                if (centre.isSpecified) {
                    val gesture = Matrix().apply {
                        val zoom = event.calculateZoom()
                        postTranslate(-centre.x, -centre.y)
                        postScale(zoom, zoom)
                        postRotate(event.calculateRotation())
                        postTranslate(centre.x + pan.x, centre.y + pan.y)
                    }
                    session.transformSelected(view(session), gesture)
                }
                event.changes.forEach { it.consume() }
            }
        } while (event.changes.any { it.pressed })
        if (!moving) session.selected = session.layerAt(view(session), start.x, start.y)?.id
    } finally {
        session.seal()
    }
}
