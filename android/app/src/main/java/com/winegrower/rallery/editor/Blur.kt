package com.winegrower.rallery.editor

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import kotlin.math.max
import kotlin.math.roundToInt

/** [strength] goes from 0 to 1 and is relative to the size of the area, so a small face is hidden as well as a big one. */
data class BlurStyle(val oval: Boolean = false, val mosaic: Boolean = false, val strength: Float = 0.6f)

/** Blurred pieces of the photo, kept until something under them changes. For use by one thread. */
class BlurCache {
    /** To be changed when strokes grow in place, which the layers themselves do not show. */
    var version = 0

    private data class Key(
        val photo: Bitmap,
        val area: LayerContent.Blur,
        val matrix: Matrix,
        val adjustments: Adjustments,
        val below: List<Layer>,
        val backdrop: Backdrop?,
        val repairs: List<Repair>,
        val version: Int,
    )

    private var behind: Pair<List<Any>, Bitmap>? = null

    /** The background of the photo out of focus. */
    fun backdrop(photo: Bitmap, document: EditorDocument, mask: Bitmap, strength: Float): Bitmap {
        val key = listOf(photo, mask, strength, document.repairs)
        behind?.let { (old, bitmap) -> if (old == key) return bitmap }
        return blurBehind(photo, document, mask, strength).also { behind = key to it }
    }

    private val made = HashMap<Long, Pair<Key, Bitmap>>()

    /** What lies under [layer], blurred. [document] holds only the layers below it. */
    fun get(layer: Layer, area: LayerContent.Blur, document: EditorDocument, photo: Bitmap, picture: (String) -> Bitmap?): Bitmap? {
        val key = Key(photo, area, layer.matrix, document.adjustments, document.layers, document.backdrop, document.repairs, version)
        made[layer.id]?.let { (old, bitmap) -> if (old == key) return bitmap }
        val toLayer = Matrix()
        if (!layer.matrix.invert(toLayer)) return null
        val bitmap = blur(area) { canvas ->
            canvas.concat(toLayer)
            document.draw(canvas, photo, this, picture)
        }
        made[layer.id] = key to bitmap
        return bitmap
    }
}

private const val SIDE = 192

private fun mix(from: Float, to: Float, part: Float) = from + (to - from) * part

private fun blur(area: LayerContent.Blur, drawUnder: (Canvas) -> Unit): Bitmap {
    // Fine detail is about to be lost anyway, so a small copy is enough.
    val longest = max(area.width, area.height)
    val width = (area.width / longest * SIDE).roundToInt().coerceAtLeast(1)
    val height = (area.height / longest * SIDE).roundToInt().coerceAtLeast(1)
    val copy = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(copy)
    canvas.scale(width / area.width, height / area.height)
    canvas.translate(area.width / 2, area.height / 2)
    drawUnder(canvas)
    val pixels = IntArray(width * height)
    copy.getPixels(pixels, 0, width, 0, 0, width, height)
    copy.recycle()

    val strength = area.style.strength
    if (area.style.mosaic) {
        val cells = mix(20f, 4f, strength)
        val columns = (cells * width / SIDE).roundToInt().coerceIn(1, width)
        val rows = (cells * height / SIDE).roundToInt().coerceIn(1, height)
        return Bitmap.createBitmap(mosaic(pixels, width, height, columns, rows), columns, rows, Bitmap.Config.ARGB_8888)
    }
    smooth(pixels, width, height, (mix(0.02f, 0.16f, strength) * SIDE).roundToInt())
    return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
}

/** Blurs [photo] without what [mask] covers: otherwise the subject would glow into its surroundings. */
private fun blurBehind(photo: Bitmap, document: EditorDocument, mask: Bitmap, strength: Float): Bitmap {
    // The square makes the weak end of the slider finer.
    val spread = mix(0.004f, 0.06f, strength * strength)
    val longest = max(photo.width, photo.height)
    // The stronger the blur, the smaller a copy is enough.
    val side = (4 / spread).coerceIn(SIDE.toFloat(), 720f).coerceAtMost(longest.toFloat())
    val width = (photo.width * side / longest).roundToInt().coerceAtLeast(1)
    val height = (photo.height * side / longest).roundToInt().coerceAtLeast(1)
    val copy = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(copy)
    val all = Rect(0, 0, width, height)
    canvas.drawBitmap(photo, null, all, Paint(Paint.FILTER_BITMAP_FLAG))
    val saved = canvas.save()
    canvas.scale(width / document.width.toFloat(), height / document.height.toFloat())
    document.drawRepairs(canvas, Paint(Paint.FILTER_BITMAP_FLAG))
    canvas.restoreToCount(saved)
    canvas.drawBitmap(mask, null, all, Paint(Paint.FILTER_BITMAP_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT) })
    val pixels = IntArray(width * height)
    copy.getPixels(pixels, 0, width, 0, 0, width, height)
    copy.recycle()
    // Pixels on the edge already carry the colour of the subject.
    for (at in pixels.indices) if (pixels[at] ushr 24 < 250) pixels[at] = 0
    smooth(pixels, width, height, (spread * side).roundToInt().coerceAtLeast(1))
    return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
}

/** The average colour of every cell. */
fun mosaic(pixels: IntArray, width: Int, height: Int, columns: Int, rows: Int): IntArray {
    val sums = Array(4) { LongArray(columns * rows) }
    for (y in 0 until height) for (x in 0 until width) {
        val pixel = pixels[y * width + x]
        val cell = y * rows / height * columns + x * columns / width
        val alpha = pixel ushr 24
        sums[0][cell] += alpha.toLong()
        for (i in 1..3) sums[i][cell] += (alpha * (pixel ushr (24 - 8 * i) and 255)).toLong()
    }
    return IntArray(columns * rows) { cell -> solid(sums[0][cell].toFloat()) { sums[it][cell].toFloat() } }
}

/** Three passes of a plain average in each direction come close to a Gaussian blur. */
fun smooth(pixels: IntArray, width: Int, height: Int, radius: Int) {
    // Weighted by opacity: places outside the photo must not darken its edge.
    val channels = Array(4) { i ->
        FloatArray(pixels.size) { at ->
            val alpha = pixels[at] ushr 24
            if (i == 0) alpha.toFloat() else (alpha * (pixels[at] ushr (24 - 8 * i) and 255)).toFloat()
        }
    }
    val line = FloatArray(max(width, height))
    for (channel in channels) repeat(3) {
        for (y in 0 until height) average(channel, y * width, 1, width, radius, line)
        for (x in 0 until width) average(channel, x, width, height, radius, line)
    }
    for (at in pixels.indices) pixels[at] = solid(channels[0][at]) { channels[it][at] }
}

private fun average(values: FloatArray, start: Int, step: Int, count: Int, radius: Int, line: FloatArray) {
    for (i in 0 until count) line[i] = values[start + i * step]
    fun at(i: Int) = line[i.coerceIn(0, count - 1)]
    var sum = 0f
    for (i in -radius..radius) sum += at(i)
    for (i in 0 until count) {
        values[start + i * step] = sum / (radius * 2 + 1)
        sum += at(i + radius + 1) - at(i - radius)
    }
}

/** Opaque wherever there was anything, or the sharp photo would show through at its edge. */
private inline fun solid(alpha: Float, channel: (Int) -> Float): Int {
    if (alpha < 0.5f) return 0
    var color = 255
    for (i in 1..3) color = color shl 8 or (channel(i) / alpha).roundToInt().coerceIn(0, 255)
    return color
}
