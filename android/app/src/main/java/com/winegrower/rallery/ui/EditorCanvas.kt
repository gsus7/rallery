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
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import com.winegrower.rallery.editor.BackdropFill
import com.winegrower.rallery.editor.EditorDocument
import com.winegrower.rallery.editor.EditorSession
import com.winegrower.rallery.editor.Layer
import com.winegrower.rallery.editor.Zoom
import com.winegrower.rallery.editor.strokePaint
import com.winegrower.rallery.ui.theme.Palette

enum class EditorMode { View, Draw, Layers, Backdrop, Erase }

/** The edited photo as it will be saved, with gestures for the brush or for moving layers. */
@Composable
fun EditorCanvas(session: EditorSession, mode: EditorMode, modifier: Modifier) {
    Canvas(
        modifier.clipToBounds().pointerInput(session, mode) {
            when (mode) {
                EditorMode.View -> viewGestures(session)
                EditorMode.Draw -> brushGestures(session)
                EditorMode.Layers -> layerGestures(session)
                EditorMode.Backdrop -> backdropGestures(session)
                EditorMode.Erase -> drawGestures({ zoomBy(session, it) }) { at ->
                    val view = session.document.onScreen(space, session.zoom.within(session.document, space))
                    session.startMarking(view, at.x, at.y, session.markWidthDp.dp.toPx())
                }
            }
        },
    ) {
        val document = session.document
        val zoom = if (mode == EditorMode.Layers) Zoom() else session.zoom.within(document, size)
        val region = document.region()
        val edges = RectF(region).also { document.onScreen(size, zoom, turned = false).mapRect(it) }
        drawDocument(session, document.onScreen(size, zoom), Rect(edges.left, edges.top, edges.right, edges.bottom))
        if (mode == EditorMode.Erase) drawMarks(session, document.onScreen(size, zoom))
        if (mode == EditorMode.Layers) {
            document.layer(session.selected)?.takeIf { it.visible }?.let { outline(it, document.onScreen(size, zoom)) }
        }
    }
}

/** What is going to be removed, in one half transparent colour. */
private fun DrawScope.drawMarks(session: EditorSession, view: Matrix) {
    session.strokeVersion
    if (session.marks.isEmpty()) return
    drawIntoCanvas { canvas ->
        val native = canvas.nativeCanvas
        val saved = native.saveLayerAlpha(null, 150)
        native.concat(view)
        val paint = strokePaint().apply { color = android.graphics.Color.RED }
        for (stroke in session.marks) {
            paint.strokeWidth = stroke.width
            native.drawPath(stroke.path, paint)
        }
        native.restoreToCount(saved)
    }
}

/** Paints the document through [view], which maps photo pixels to the screen, inside [frame]. */
fun DrawScope.drawDocument(session: EditorSession, view: Matrix, frame: Rect) {
    val photo = session.photo ?: return
    session.blurs.version = session.strokeVersion
    clipRect(frame.left, frame.top, frame.right, frame.bottom) {
        drawRect(Color.Black)
        drawIntoCanvas { canvas ->
            val native = canvas.nativeCanvas
            val saved = native.save()
            native.concat(view)
            session.document.draw(native, photo, session.blurs, session::picture)
            native.restoreToCount(saved)
        }
    }
}

/** From photo pixels to the screen; with [turned] off, from pixels of the already turned photo. */
private fun EditorDocument.onScreen(space: Size, zoom: Zoom, turned: Boolean = true): Matrix {
    val region = region()
    val box = fitted(Size(region.width(), region.height()), space)
    val scale = box.width / region.width()
    val matrix = if (turned) view(region, scale) else Matrix().apply {
        postTranslate(-region.left, -region.top)
        postScale(scale, scale)
    }
    return matrix.apply {
        postTranslate(box.left, box.top)
        postScale(zoom.scale, zoom.scale, space.width / 2, space.height / 2)
        postTranslate(zoom.x, zoom.y)
    }
}

/** Keeps a picture of the size [content], fitted into [space], from being dragged off the screen. */
internal fun Zoom.within(content: Size, space: Size): Zoom {
    val box = fitted(content, space)
    val scale = scale.coerceIn(1f, MAX_ZOOM)
    val farX = ((box.width * scale - space.width) / 2).coerceAtLeast(0f)
    val farY = ((box.height * scale - space.height) / 2).coerceAtLeast(0f)
    return Zoom(scale, x.coerceIn(-farX, farX), y.coerceIn(-farY, farY))
}

private fun Zoom.within(document: EditorDocument, space: Size) = document.region().let { within(Size(it.width(), it.height()), space) }

/** Follows two fingers. */
internal fun Zoom.changedBy(event: PointerEvent, content: Size, space: Size): Zoom {
    val centre = event.calculateCentroid(useCurrent = false)
    if (!centre.isSpecified) return this
    val old = within(content, space)
    val scale = (old.scale * event.calculateZoom()).coerceIn(1f, MAX_ZOOM)
    val focus = centre - Offset(space.width / 2, space.height / 2)
    val moved = focus - (focus - Offset(old.x, old.y)) * (scale / old.scale) + event.calculatePan()
    return Zoom(scale, moved.x, moved.y).within(content, space)
}

private const val MAX_ZOOM = 10f

/** A longer stroke is not given up when another finger touches the screen by accident. */
private val STROKE_COMMITTED = 24.dp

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

internal val PointerInputScope.space get() = Size(size.width.toFloat(), size.height.toFloat())

private fun PointerInputScope.zoomBy(session: EditorSession, event: PointerEvent) {
    val region = session.document.region()
    session.zoom = session.zoom.changedBy(event, Size(region.width(), region.height()), space)
}

private suspend fun PointerInputScope.viewGestures(session: EditorSession) = awaitEachGesture {
    awaitFirstDown()
    do {
        val event = awaitPointerEvent()
        zoomBy(session, event)
        event.changes.forEach { it.consume() }
    } while (event.changes.any { it.pressed })
}

private suspend fun PointerInputScope.brushGestures(session: EditorSession) = drawGestures({ zoomBy(session, it) }) { at ->
    val view = session.document.onScreen(space, session.zoom.within(session.document, space))
    if (session.saving) null else session.startDrawing(view, at.x, at.y, session.brush.widthDp.dp.toPx())
}

/** One finger draws what [begin] starts, two fingers enlarge and move the photo. */
@OptIn(ExperimentalComposeUiApi::class)
internal suspend fun PointerInputScope.drawGestures(onZoom: (PointerEvent) -> Unit, begin: (Offset) -> EditorSession.Live?) = awaitEachGesture {
    val down = awaitFirstDown()
    down.consume()
    val stroke = begin(down.position)
    var zooming = false
    var length = 0f
    try {
        do {
            val event = awaitPointerEvent()
            if (!zooming && event.changes.count { it.pressed } > 1 && length < STROKE_COMMITTED.toPx()) {
                zooming = true
                stroke?.cancel()
            }
            if (zooming) {
                onZoom(event)
            } else {
                event.changes.find { it.id == down.id && it.pressed }?.let { change ->
                    length += (change.position - change.previousPosition).getDistance()
                    // Points between two frames keep fast curves round.
                    change.historical.forEach { stroke?.extend(it.position.x, it.position.y) }
                    stroke?.extend(change.position.x, change.position.y)
                }
            }
            event.changes.forEach { it.consume() }
        } while (event.changes.any { it.pressed })
    } finally {
        if (!zooming) stroke?.finish()
    }
}

/** Moves the image behind the subject; without one, enlarges the photo. */
private suspend fun PointerInputScope.backdropGestures(session: EditorSession) = awaitEachGesture {
    awaitFirstDown()
    try {
        do {
            val event = awaitPointerEvent()
            val fill = session.document.backdrop?.fill as? BackdropFill.Picture
            val centre = event.calculateCentroid(useCurrent = false)
            if (fill == null) {
                zoomBy(session, event)
            } else if (centre.isSpecified && !session.saving) {
                val back = Matrix()
                val view = session.document.onScreen(space, session.zoom.within(session.document, space))
                if (view.apply { preConcat(fill.upright) }.invert(back)) {
                    val pan = event.calculatePan()
                    val (focus, move) = floatArrayOf(centre.x, centre.y) to floatArrayOf(pan.x, pan.y)
                    back.mapPoints(focus)
                    back.mapVectors(move)
                    val framing = fill.framing.moved(
                        fill.width.toFloat(), fill.height.toFloat(), fill.frame,
                        event.calculateZoom(), focus[0], focus[1], move[0], move[1],
                    )
                    session.changeBackdrop { fill.copy(framing = framing) }
                }
            }
            event.changes.forEach { it.consume() }
        } while (event.changes.any { it.pressed })
    } finally {
        session.seal()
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
                    val view = session.document.onScreen(space, Zoom())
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
                    session.transformSelected(session.document.onScreen(space, Zoom()), gesture)
                }
                event.changes.forEach { it.consume() }
            }
        } while (event.changes.any { it.pressed })
        if (!moving) session.selected = session.layerAt(session.document.onScreen(space, Zoom()), start.x, start.y)?.id
    } finally {
        session.seal()
    }
}
