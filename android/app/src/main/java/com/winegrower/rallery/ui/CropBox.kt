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
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.winegrower.rallery.ui.theme.Palette
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

private const val MIN_SIDE = 0.05f
private val TOUCH = 28.dp
private val SHADE = Color(0xAA000000)

/** Which sides of the frame follow the finger; none of them means the whole frame moves. */
private data class Grip(val left: Boolean, val top: Boolean, val right: Boolean, val bottom: Boolean) {
    val whole get() = !left && !top && !right && !bottom
}

/** Image with a crop frame. [area] is in fractions of the image, from 0 to 1. */
@Composable
fun CropBox(image: ImageBitmap, area: Rect, modifier: Modifier, onChange: (Rect) -> Unit) {
    val current by rememberUpdatedState(area)
    val change by rememberUpdatedState(onChange)
    Canvas(
        modifier.pointerInput(image) {
            var grip: Grip? = null
            detectDragGestures(
                onDragStart = { start -> grip = gripAt(start, frame(current, fitted(image, size.toSizeF())), TOUCH.toPx()) },
                onDrag = { event, delta ->
                    grip?.let {
                        event.consume()
                        val box = fitted(image, size.toSizeF())
                        change(drag(current, it, delta.x / box.width, delta.y / box.height))
                    }
                },
            )
        },
    ) {
        val box = fitted(image, size)
        drawImage(
            image,
            dstOffset = IntOffset(box.left.roundToInt(), box.top.roundToInt()),
            dstSize = IntSize(box.width.roundToInt(), box.height.roundToInt()),
        )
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

private fun fitted(image: ImageBitmap, space: Size): Rect {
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

private fun drag(area: Rect, grip: Grip, dx: Float, dy: Float): Rect {
    if (grip.whole) {
        return area.translate(dx.coerceIn(-area.left, 1f - area.right), dy.coerceIn(-area.top, 1f - area.bottom))
    }
    return Rect(
        left = if (grip.left) (area.left + dx).coerceIn(0f, area.right - MIN_SIDE) else area.left,
        top = if (grip.top) (area.top + dy).coerceIn(0f, area.bottom - MIN_SIDE) else area.top,
        right = if (grip.right) (area.right + dx).coerceIn(area.left + MIN_SIDE, 1f) else area.right,
        bottom = if (grip.bottom) (area.bottom + dy).coerceIn(area.top + MIN_SIDE, 1f) else area.bottom,
    )
}
