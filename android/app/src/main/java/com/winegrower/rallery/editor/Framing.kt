package com.winegrower.rallery.editor

import kotlin.math.max

data class Area(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width get() = right - left
    val height get() = bottom - top
    val centerX get() = (left + right) / 2
    val centerY get() = (top + bottom) / 2

    fun contains(x: Float, y: Float) = x >= left && x < right && y >= top && y < bottom
}

/**
 * Which part of a picture is seen in a frame that it always fills. [zoom] is 1 when the picture just covers
 * the frame; [x] and [y] go from -1 to 1, from one edge of the picture to the other.
 */
data class Framing(val zoom: Float = 1f, val x: Float = 0f, val y: Float = 0f) {
    /** Where a picture of [width] x [height] lies so that [frame] shows the chosen part. */
    fun place(width: Float, height: Float, frame: Area): Area {
        val scale = max(frame.width / width, frame.height / height) * zoom
        val (halfW, halfH) = width * scale / 2 to height * scale / 2
        val centerX = frame.centerX + x * (halfW - frame.width / 2)
        val centerY = frame.centerY + y * (halfH - frame.height / 2)
        return Area(centerX - halfW, centerY - halfH, centerX + halfW, centerY + halfH)
    }

    /** Follows the fingers: enlarged by [by] around a point and moved, all in the coordinates of [frame]. */
    fun moved(width: Float, height: Float, frame: Area, by: Float, focusX: Float, focusY: Float, dx: Float, dy: Float): Framing {
        val old = place(width, height, frame)
        val next = (zoom * by).coerceIn(1f, MAX_ZOOM)
        val grown = next / zoom
        fun shift(center: Float, focus: Float, move: Float, middle: Float, size: Float, visible: Float): Float {
            val spare = (size * grown - visible) / 2
            if (spare < visible * 0.0001f) return 0f
            return ((focus + (center - focus) * grown + move - middle) / spare).coerceIn(-1f, 1f)
        }
        return Framing(
            next,
            shift(old.centerX, focusX, dx, frame.centerX, old.width, frame.width),
            shift(old.centerY, focusY, dy, frame.centerY, old.height, frame.height),
        )
    }

    private companion object {
        const val MAX_ZOOM = 8f
    }
}
