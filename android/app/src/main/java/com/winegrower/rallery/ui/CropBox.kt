package com.winegrower.rallery.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.winegrower.rallery.ui.theme.Palette
import kotlin.math.abs
import kotlin.math.min

private const val MIN_SIDE = 0.05f
private val TOUCH = 28.dp
private val SHADE = Color(0xAA000000)

/** Which sides of the frame follow the finger; none of them means the whole frame moves. */
private data class Grip(val left: Boolean, val top: Boolean, val right: Boolean, val bottom: Boolean) {
    val whole get() = !left && !top && !right && !bottom
}

/**
 * Crop frame over a picture of the given [content] size, painted by [draw] into the rectangle it receives.
 * [area] is in fractions of the picture, from 0 to 1. [ratio], if any, is the fixed width to height of the frame.
 */
@Composable
fun CropBox(
    content: Size,
    area: Rect,
    ratio: Float?,
    modifier: Modifier,
    draw: DrawScope.(Rect) -> Unit,
    onEnd: () -> Unit,
    onChange: (Rect) -> Unit,
) {
    val current by rememberUpdatedState(area)
    val shape by rememberUpdatedState(ratio?.let { it * content.height / content.width })
    val change by rememberUpdatedState(onChange)
    val end by rememberUpdatedState(onEnd)
    Canvas(
        modifier.pointerInput(content) {
            var grip: Grip? = null
            detectDragGestures(
                onDragStart = { start -> grip = gripAt(start, frame(current, fitted(content, size.toSizeF())), TOUCH.toPx()) },
                onDragEnd = { end() },
                onDragCancel = { end() },
                onDrag = { event, delta ->
                    grip?.let {
                        event.consume()
                        val box = fitted(content, size.toSizeF())
                        change(drag(current, it, delta.x / box.width, delta.y / box.height, shape))
                    }
                },
            )
        },
    ) {
        val box = fitted(content, size)
        draw(box)
        drawFrame(box, frame(area, box))
    }
}

private fun DrawScope.drawFrame(box: Rect, frame: Rect) {
    drawRect(SHADE, box.topLeft, Size(box.width, frame.top - box.top))
    drawRect(SHADE, Offset(box.left, frame.bottom), Size(box.width, box.bottom - frame.bottom))
    drawRect(SHADE, Offset(box.left, frame.top), Size(frame.left - box.left, frame.height))
    drawRect(SHADE, Offset(frame.right, frame.top), Size(box.right - frame.right, frame.height))
    for (i in 1..2) {
        val x = frame.left + frame.width * i / 3
        val y = frame.top + frame.height * i / 3
        drawLine(Color.White.copy(alpha = 0.5f), Offset(x, frame.top), Offset(x, frame.bottom))
        drawLine(Color.White.copy(alpha = 0.5f), Offset(frame.left, y), Offset(frame.right, y))
    }
    drawRect(Color.White, frame.topLeft, frame.size, style = Stroke(2.dp.toPx()))
    for (corner in listOf(frame.topLeft, frame.topRight, frame.bottomLeft, frame.bottomRight)) {
        drawCircle(Palette.rust, 9.dp.toPx(), corner)
    }
}

private fun IntSize.toSizeF() = Size(width.toFloat(), height.toFloat())

fun fitted(image: Size, space: Size): Rect {
    val scale = min(space.width / image.width, space.height / image.height)
    val size = Size(image.width * scale, image.height * scale)
    return Rect(Offset((space.width - size.width) / 2, (space.height - size.height) / 2), size)
}

private fun frame(area: Rect, box: Rect) = Rect(
    box.left + area.left * box.width,
    box.top + area.top * box.height,
    box.left + area.right * box.width,
    box.top + area.bottom * box.height,
)

private fun gripAt(point: Offset, frame: Rect, reach: Float): Grip? {
    if (!frame.inflate(reach).contains(point)) return null
    val left = abs(point.x - frame.left) <= reach
    val top = abs(point.y - frame.top) <= reach
    // In a very small frame both sides are in reach: take one, so it can still be stretched.
    return Grip(
        left = left && point.x < frame.center.x,
        top = top && point.y < frame.center.y,
        right = abs(point.x - frame.right) <= reach && point.x >= frame.center.x,
        bottom = abs(point.y - frame.bottom) <= reach && point.y >= frame.center.y,
    )
}

private fun drag(area: Rect, grip: Grip, dx: Float, dy: Float, shape: Float?): Rect {
    if (grip.whole) {
        return area.translate(dx.coerceIn(-area.left, 1f - area.right), dy.coerceIn(-area.top, 1f - area.bottom))
    }
    if (shape != null) return dragShaped(area, grip, dx, dy, shape)
    return Rect(
        left = if (grip.left) (area.left + dx).coerceIn(0f, area.right - MIN_SIDE) else area.left,
        top = if (grip.top) (area.top + dy).coerceIn(0f, area.bottom - MIN_SIDE) else area.top,
        right = if (grip.right) (area.right + dx).coerceIn(area.left + MIN_SIDE, 1f) else area.right,
        bottom = if (grip.bottom) (area.bottom + dy).coerceIn(area.top + MIN_SIDE, 1f) else area.bottom,
    )
}

/** Resizes around the opposite corner, or around the middle of the opposite side. [shape] is in fractions too. */
private fun dragShaped(area: Rect, grip: Grip, dx: Float, dy: Float, shape: Float): Rect {
    val byX = area.width + if (grip.left) -dx else if (grip.right) dx else 0f
    val byY = (area.height + if (grip.top) -dy else if (grip.bottom) dy else 0f) * shape
    val wanted = if (abs(byX - area.width) >= abs(byY - area.width)) byX else byY
    val roomX = if (grip.left) area.right else if (grip.right) 1f - area.left else 2 * min(area.center.x, 1f - area.center.x)
    val roomY = if (grip.top) area.bottom else if (grip.bottom) 1f - area.top else 2 * min(area.center.y, 1f - area.center.y)
    val most = min(roomX, roomY * shape)
    val width = wanted.coerceIn(min(most, MIN_SIDE * maxOf(1f, shape)), most)
    val height = width / shape
    val left = if (grip.left) area.right - width else if (grip.right) area.left else area.center.x - width / 2
    val top = if (grip.top) area.bottom - height else if (grip.bottom) area.top else area.center.y - height / 2
    return Rect(Offset(left, top), Size(width, height))
}
