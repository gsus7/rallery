package com.winegrower.rallery.editor

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import kotlin.math.max
import kotlin.math.min

/** Cells of a collage in parts of its size; together they cover it without overlapping. */
data class CollageLayout(val cells: List<Area>) {
    companion object {
        const val MIN = 2
        const val MAX = 9

        /** Rows from top to bottom with [counts] cells in each; [weights] are their heights. */
        private fun rows(vararg counts: Int, weights: List<Int> = counts.map { 1 }): CollageLayout {
            val whole = weights.sum().toFloat()
            var above = 0
            return CollageLayout(
                counts.flatMapIndexed { row, count ->
                    val (top, bottom) = above / whole to (above + weights[row]) / whole
                    above += weights[row]
                    List(count) { Area(it / count.toFloat(), top, (it + 1) / count.toFloat(), bottom) }
                },
            )
        }

        private fun columns(vararg counts: Int, weights: List<Int> = counts.map { 1 }) =
            CollageLayout(rows(*counts, weights = weights).cells.map { Area(it.top, it.left, it.bottom, it.right) })

        /** One big cell in the corner and five small ones around it. */
        private val corner = (1 / 3f).let { third ->
            CollageLayout(
                listOf(Area(0f, 0f, 2 * third, 2 * third), Area(2 * third, 0f, 1f, third), Area(2 * third, third, 1f, 2 * third)) +
                    List(3) { Area(it * third, 2 * third, if (it == 2) 1f else (it + 1) * third, 1f) },
            )
        }

        fun forCount(count: Int): List<CollageLayout> = when (count) {
            2 -> listOf(rows(2), rows(1, 1), columns(1, 1, weights = listOf(2, 1)), rows(1, 1, weights = listOf(2, 1)))
            3 -> listOf(rows(1, 2), columns(1, 2), rows(2, 1), columns(2, 1), rows(3), rows(1, 1, 1))
            4 -> listOf(
                rows(2, 2), rows(1, 3, weights = listOf(2, 1)), columns(1, 3, weights = listOf(2, 1)),
                rows(3, 1, weights = listOf(1, 2)), columns(3, 1, weights = listOf(1, 2)), rows(1, 2, 1), rows(4), rows(1, 1, 1, 1),
            )
            5 -> listOf(
                rows(2, 3), columns(2, 3), rows(3, 2), columns(3, 2), rows(1, 2, 2), columns(1, 2, 2),
                rows(1, 4, weights = listOf(3, 1)), columns(1, 4, weights = listOf(3, 1)),
            )
            6 -> listOf(rows(3, 3), rows(2, 2, 2), corner, rows(1, 2, 3), columns(1, 2, 3), rows(3, 2, 1), rows(2, 1, 3))
            7 -> listOf(rows(2, 3, 2), columns(2, 3, 2), rows(1, 3, 3), columns(1, 3, 3), rows(3, 1, 3), rows(2, 2, 3))
            8 -> listOf(rows(3, 2, 3), columns(3, 2, 3), rows(2, 3, 3), rows(4, 4), rows(2, 2, 2, 2), rows(1, 3, 4))
            9 -> listOf(rows(3, 3, 3), rows(2, 3, 4), columns(2, 3, 4), rows(1, 4, 4), rows(4, 1, 4), rows(3, 2, 4))
            else -> emptyList()
        }

        /** The layout that cuts the least off photos of these [shapes] (width divided by height). */
        fun best(shapes: List<Float>, ratio: Float): CollageLayout = forCount(shapes.size).minBy { layout ->
            layout.cells.indices.sumOf { at ->
                val cell = layout.cells[at]
                val fit = shapes[at] / (cell.width / cell.height * ratio)
                // Weighted by size: what is lost in a big cell is seen more.
                ((1 - min(fit, 1 / fit)) * (cell.width * cell.height)).toDouble()
            }
        }
    }
}

/** A photo in a cell; [width] and [height] only tell its shape. */
data class Shot(val path: String, val width: Int, val height: Int, val framing: Framing = Framing())

enum class CollageRatio(val title: String, val value: Float) {
    Square("1:1", 1f),
    Portrait("4:5", 4 / 5f),
    Tall("3:4", 3 / 4f),
    Story("9:16", 9 / 16f),
    Wide("4:3", 4 / 3f),
    Screen("16:9", 16 / 9f),
}

/** [gap] and [round] are in parts of the shorter side. Shot number n goes into cell number n. */
data class Collage(
    val shots: List<Shot>,
    val ratio: CollageRatio = CollageRatio.Square,
    val layout: CollageLayout = CollageLayout.best(shots.map { it.width / it.height.toFloat() }, ratio.value),
    val gap: Float = 0.02f,
    val round: Float = 0f,
    val color: Int = Color.WHITE,
) {
    /** For a new set of photos: another number of them needs another layout. */
    fun withShots(shots: List<Shot>): Collage =
        if (shots.size == this.shots.size) copy(shots = shots) else Collage(shots, ratio, gap = gap, round = round, color = color)

    fun swap(a: Int, b: Int) = copy(shots = shots.toMutableList().apply { this[a] = shots[b]; this[b] = shots[a] })

    /** The cells of a collage [width] x [height] pixels large. The gap is the same inside and along the edge. */
    fun frames(width: Float, height: Float): List<Area> {
        val gap = gap * min(width, height)
        return layout.cells.map {
            Area(
                it.left * (width - gap) + gap,
                it.top * (height - gap) + gap,
                it.right * (width - gap),
                it.bottom * (height - gap),
            )
        }
    }

    /** Shared by the screen and the saved file. [picture] is asked for each shot right before it is drawn. */
    fun draw(canvas: Canvas, width: Float, height: Float, picture: (Shot, Float) -> Bitmap?) {
        canvas.drawRect(0f, 0f, width, height, Paint().apply { color = this@Collage.color })
        frames(width, height).forEachIndexed { at, frame ->
            val shot = shots[at]
            val place = shot.framing.place(shot.width.toFloat(), shot.height.toFloat(), frame)
            val bitmap = picture(shot, max(place.width, place.height)) ?: return@forEachIndexed
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            paint.shader = BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                setLocalMatrix(
                    Matrix().apply {
                        setScale(place.width / bitmap.width, place.height / bitmap.height)
                        postTranslate(place.left, place.top)
                    },
                )
            }
            val corner = min(round * min(width, height), min(frame.width, frame.height) / 2)
            canvas.drawRoundRect(RectF(frame.left, frame.top, frame.right, frame.bottom), corner, corner, paint)
        }
    }
}
