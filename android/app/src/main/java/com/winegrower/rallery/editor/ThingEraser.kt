package com.winegrower.rallery.editor

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import com.winegrower.rallery.core.NativeCore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** A piece that covers something removed from the photo; [area] is in photo pixels. */
data class Repair(val image: Bitmap, val area: RectF)

/** Replaces what the user painted over with what is around it. */
object ThingEraser {
    /** Detail beyond this is not worth the memory. */
    private const val PHOTO_PX = 4096
    private const val PIECE_PX = 2048
    private const val TILE = 768

    /** Pieces overlap a little, so that no line shows between them. */
    private const val OVERLAP = 8

    /** [strokes] are in the pixels of the photo. */
    suspend fun erase(path: String, document: EditorDocument, strokes: List<BrushStroke>): List<Repair> = withContext(Dispatchers.Default) {
        val photo = checkNotNull(MediaEditor.load(path, PHOTO_PX)) { "Не удалось открыть фото" }
        try {
            val scale = photo.width / document.width.toFloat()
            val marked = RectF()
            for (stroke in strokes) stroke.bounds().let { if (marked.isEmpty) marked.set(it) else marked.union(it) }
            val area = Rect(
                (marked.left * scale).toInt() - OVERLAP, (marked.top * scale).toInt() - OVERLAP,
                (marked.right * scale).toInt() + OVERLAP, (marked.bottom * scale).toInt() + OVERLAP,
            )
            check(area.intersect(0, 0, photo.width, photo.height)) { "Закрасьте то, что нужно убрать" }
            // A wire across the whole photo goes piece by piece, or it would have to be done in low detail.
            val long = max(area.width(), area.height()) > TILE * 3 / 2
            val tiles = if (long && share(strokes, area, scale) < 0.3f) tiles(area) else listOf(area)
            val made = ArrayList<Repair>()
            for (at in tiles.indices) {
                ensureActive()
                piece(photo, scale, document.repairs + made, strokes, tiles, at)?.let(made::add)
            }
            check(made.isNotEmpty()) { "Закрашено слишком много: нечем заменить" }
            made
        } finally {
            photo.recycle()
        }
    }

    private fun tiles(area: Rect): List<Rect> {
        val columns = (area.width() + TILE - 1) / TILE
        val rows = (area.height() + TILE - 1) / TILE
        return List(columns * rows) {
            val (x, y) = it % columns to it / columns
            Rect(
                area.left + area.width() * x / columns, area.top + area.height() * y / rows,
                area.left + area.width() * (x + 1) / columns, area.top + area.height() * (y + 1) / rows,
            )
        }
    }

    /** The painted part of [area]. */
    private fun share(strokes: List<BrushStroke>, area: Rect, scale: Float): Float {
        val small = 200f / max(area.width(), area.height())
        val mask = paint(strokes, area, scale, small)
        return mask.count { it.toInt() != 0 } / mask.size.toFloat()
    }

    private fun size(area: Rect, zoom: Float) =
        (area.width() * zoom).roundToInt().coerceAtLeast(1) to (area.height() * zoom).roundToInt().coerceAtLeast(1)

    /** Opacity of the strokes in [area] of the photo, enlarged by [zoom]. */
    private fun paint(strokes: List<BrushStroke>, area: Rect, scale: Float, zoom: Float): ByteArray {
        val (width, height) = size(area, zoom)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ALPHA_8)
        val canvas = Canvas(bitmap)
        canvas.scale(zoom, zoom)
        canvas.translate(-area.left.toFloat(), -area.top.toFloat())
        canvas.scale(scale, scale)
        val brush = strokePaint()
        for (stroke in strokes) {
            brush.strokeWidth = stroke.width
            canvas.drawPath(stroke.path, brush)
        }
        val rows = ByteArray(bitmap.rowBytes * height).also { bitmap.copyPixelsToBuffer(ByteBuffer.wrap(it)) }
        val stride = bitmap.rowBytes
        bitmap.recycle()
        return if (stride == width) rows else ByteArray(width * height) { rows[it / width * stride + it % width] }
    }

    private fun piece(photo: Bitmap, scale: Float, repairs: List<Repair>, strokes: List<BrushStroke>, tiles: List<Rect>, at: Int): Repair? {
        val tile = tiles[at]
        val room = max(max(tile.width(), tile.height()) * 3 / 4, 256)
        val area = Rect(
            max(0, tile.left - room), max(0, tile.top - room),
            min(photo.width, tile.right + room), min(photo.height, tile.bottom + room),
        )
        val zoom = min(1f, PIECE_PX / max(area.width(), area.height()).toFloat())
        val (width, height) = size(area, zoom)
        val opacity = paint(strokes, area, scale, zoom)
        var found = false
        // 0 stays, 1 was replaced by an earlier piece, 2 has to go (see `rust/src/erase.rs`).
        val mask = ByteArray(opacity.size) { i ->
            if (opacity[i].toInt() and 255 < 128) return@ByteArray 0
            val (x, y) = area.left + (i % width / zoom).toInt() to area.top + (i / width / zoom).toInt()
            val owner = tiles.indexOfFirst { it.contains(x, y) }
            if (owner == at) found = true
            if (owner in 0 until at) 1 else 2
        }
        if (!found) return null

        val copy = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(copy)
        canvas.scale(zoom, zoom)
        canvas.translate(-area.left.toFloat(), -area.top.toFloat())
        val smooth = Paint(Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(photo, 0f, 0f, smooth)
        canvas.scale(scale, scale)
        for (repair in repairs) canvas.drawBitmap(repair.image, null, repair.area, smooth)
        val pixels = IntArray(width * height)
        copy.getPixels(pixels, 0, width, 0, 0, width, height)
        copy.recycle()
        val result = NativeCore.erase(pixels, width, height, mask) ?: return null

        val left = (((tile.left - area.left) * zoom).toInt() - OVERLAP).coerceAtLeast(0)
        val top = (((tile.top - area.top) * zoom).toInt() - OVERLAP).coerceAtLeast(0)
        val right = (((tile.right - area.left) * zoom).roundToInt() + OVERLAP).coerceAtMost(width)
        val bottom = (((tile.bottom - area.top) * zoom).roundToInt() + OVERLAP).coerceAtMost(height)
        val image = Bitmap.createBitmap(result, top * width + left, width, right - left, bottom - top, Bitmap.Config.ARGB_8888)
        fun back(value: Int, start: Int) = (value / zoom + start) / scale
        return Repair(image, RectF(back(left, area.left), back(top, area.top), back(right, area.left), back(bottom, area.top)))
    }
}
