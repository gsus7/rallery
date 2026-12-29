package com.winegrower.rallery.editor

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

/** One movement of the brush, in the coordinates of its layer. The path only grows while the finger is down. */
class BrushStroke(startX: Float, startY: Float, val width: Float, val color: Int, val erase: Boolean) {
    // The second point makes a single tap visible as a dot.
    val path = Path().apply { moveTo(startX, startY); lineTo(startX, startY) }
    private var lastX = startX
    private var lastY = startY

    fun extend(x: Float, y: Float) {
        path.quadTo(lastX, lastY, (lastX + x) / 2, (lastY + y) / 2)
        lastX = x
        lastY = y
    }

    fun finish() = path.lineTo(lastX, lastY)
}

sealed interface LayerContent {
    data class Drawing(val strokes: List<BrushStroke>) : LayerContent

    /** Another image, centred on zero; [width] and [height] are those of its preview. */
    data class Picture(val path: String, val width: Int, val height: Int) : LayerContent

    /**
     * Lines of text centred on zero, optionally with an outline around the letters or on a plate, which keep
     * them readable over any photo. [outline] is its thickness in parts of the letter size, zero for none.
     */
    data class Label(
        val text: String,
        val color: Int,
        val bold: Boolean,
        val plate: Boolean,
        val font: TextFont = TextFont.Plain,
        val outline: Float = 0f,
        val outlineColor: Int = Color.BLACK,
    ) : LayerContent {
        private val letters = layout(color)

        // Lies under the letters, so only the outer half of the line is seen.
        private val edges = if (outline > 0f) layout(outlineColor, outline * TEXT_SIZE * 2) else null

        private fun layout(color: Int, line: Float = 0f): StaticLayout {
            val paint = TextPaint(Paint.ANTI_ALIAS_FLAG)
            paint.textSize = TEXT_SIZE
            paint.color = color
            paint.typeface = font.typeface(bold)
            val width = ceil(Layout.getDesiredWidth(text, paint)).toInt().coerceAtLeast(1)
            if (line > 0f) {
                paint.style = Paint.Style.STROKE
                paint.strokeJoin = Paint.Join.ROUND
                paint.strokeWidth = line
            }
            return StaticLayout.Builder.obtain(text, 0, text.length, paint, width)
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .build()
        }

        fun bounds(): RectF {
            val width = letters.width + TEXT_SIZE * (0.6f + outline * 2)
            val height = letters.height + TEXT_SIZE * (0.3f + outline * 2)
            return RectF(-width / 2, -height / 2, width / 2, height / 2)
        }

        fun draw(canvas: Canvas) {
            if (plate) {
                val dark = Color.luminance(color) > 0.4f
                val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = if (dark) 0xCC000000.toInt() else 0xCCFFFFFF.toInt() }
                canvas.drawRoundRect(bounds(), TEXT_SIZE * 0.25f, TEXT_SIZE * 0.25f, fill)
            }
            canvas.translate(-letters.width / 2f, -letters.height / 2f)
            edges?.draw(canvas)
            letters.draw(canvas)
        }
    }

    private companion object {
        const val TEXT_SIZE = 100f
    }
}

/** [matrix] places the layer on the photo, so layers follow it when it is turned, mirrored or cropped. */
data class Layer(
    val id: Long,
    val name: String,
    val content: LayerContent,
    val matrix: Matrix = Matrix(),
    val opacity: Float = 1f,
    val visible: Boolean = true,
) {
    /** Edges in the layer's own coordinates, or null while there is nothing in it. */
    fun bounds(): RectF? = when (content) {
        is LayerContent.Picture ->
            RectF(-content.width / 2f, -content.height / 2f, content.width / 2f, content.height / 2f)
        is LayerContent.Label -> content.bounds()
        is LayerContent.Drawing -> {
            var all: RectF? = null
            for (stroke in content.strokes) {
                if (stroke.erase) continue
                val edges = RectF().also { stroke.path.computeBounds(it, true) }
                edges.inset(-stroke.width / 2, -stroke.width / 2)
                all = all?.apply { union(edges) } ?: edges
            }
            all
        }
    }
}

/** Fixed shape of the crop frame: [value] is its width divided by its height. */
data class CropRatio(val name: String, val value: Float)

/**
 * Everything done to a photo of [width] x [height] pixels. It never changes in place, so undo only has
 * to keep the previous versions. [crop] is in fractions of the turned photo.
 */
data class EditorDocument(
    val width: Int,
    val height: Int,
    val adjustments: Adjustments = Adjustments(),
    val crop: RectF = RectF(0f, 0f, 1f, 1f),
    val ratio: CropRatio? = null,
    val layers: List<Layer> = emptyList(),
) {
    /** The turned photo with nothing cut off, in pixels. */
    fun box(): RectF {
        val (w, h) = rotatedSize(width.toFloat(), height.toFloat(), adjustments.rotate)
        return RectF(0f, 0f, w.roundToInt().coerceAtLeast(1).toFloat(), h.roundToInt().coerceAtLeast(1).toFloat())
    }

    /** The part of [box] that stays after cropping. Whole pixels, so an unturned photo is copied exactly. */
    fun region(): RectF {
        val box = box()
        val left = (crop.left * box.right).roundToInt().coerceIn(0, box.right.toInt() - 1)
        val top = (crop.top * box.bottom).roundToInt().coerceIn(0, box.bottom.toInt() - 1)
        val right = (crop.right * box.right).roundToInt().coerceIn(left + 1, box.right.toInt())
        val bottom = (crop.bottom * box.bottom).roundToInt().coerceIn(top + 1, box.bottom.toInt())
        return RectF(left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat())
    }

    /** From photo pixels to [box]. */
    fun turn(): Matrix = Matrix().apply {
        val box = box()
        postTranslate(-width / 2f, -height / 2f)
        postRotate(adjustments.rotate)
        if (adjustments.flip) postScale(-1f, 1f)
        postTranslate(box.right / 2, box.bottom / 2)
    }

    /** From photo pixels to a picture of [area] (a part of [box]) enlarged by [scale]. */
    fun view(area: RectF, scale: Float): Matrix = turn().apply {
        postTranslate(-area.left, -area.top)
        postScale(scale, scale)
    }

    /** Turns clockwise to the next right angle; the crop frame keeps its content. */
    fun quarterTurn(): EditorDocument {
        val quarter = adjustments.rotate / 90f
        // The photo is mirrored after it is turned, so a mirrored one has to be turned the other way.
        val next = if (adjustments.flip) kotlin.math.ceil(quarter) - 1 else kotlin.math.floor(quarter) + 1
        val degrees = next * 90f
        return copy(
            adjustments = adjustments.copy(rotate = if (degrees > 180f) degrees - 360f else if (degrees < -180f) degrees + 360f else degrees),
            crop = RectF(1 - crop.bottom, crop.left, 1 - crop.top, crop.right),
            ratio = ratio?.let { it.copy(value = 1 / it.value) },
        )
    }

    /** Turns the photo by any angle. A frame of a fixed shape keeps its size in pixels, so it stays that shape. */
    fun rotate(degrees: Float): EditorDocument {
        val old = box()
        val turned = copy(adjustments = adjustments.copy(rotate = degrees))
        if (ratio == null) return turned
        return turned.copy(crop = turned.frame(crop.width() * old.right, crop.height() * old.bottom))
    }

    /** The largest frame of the given shape around the middle of the present one; null frees the shape. */
    fun withRatio(ratio: CropRatio?): EditorDocument {
        if (ratio == null) return copy(ratio = null)
        val box = box()
        return copy(ratio = ratio, crop = frame(box.bottom * ratio.value, box.bottom))
    }

    /** A crop frame of this size in pixels, shrunk and moved as little as needed to fit into the photo. */
    private fun frame(width: Float, height: Float): RectF {
        val box = box()
        val shrink = minOf(1f, box.right / width, box.bottom / height)
        val w = (width * shrink / box.right).coerceAtMost(1f)
        val h = (height * shrink / box.bottom).coerceAtMost(1f)
        val left = (crop.centerX() - w / 2).coerceIn(0f, 1 - w)
        val top = (crop.centerY() - h / 2).coerceIn(0f, 1 - h)
        return RectF(left, top, left + w, top + h)
    }

    fun mirror(): EditorDocument = copy(
        adjustments = adjustments.copy(flip = !adjustments.flip),
        crop = RectF(1 - crop.right, crop.top, 1 - crop.left, crop.bottom),
    )

    fun layer(id: Long?): Layer? = layers.find { it.id == id }

    fun withLayer(id: Long, change: (Layer) -> Layer): EditorDocument =
        copy(layers = layers.map { if (it.id == id) change(it) else it })

    /** Moves a layer one step towards the viewer ([by] = 1) or away from them (-1). */
    fun reorder(id: Long, by: Int): EditorDocument {
        val from = layers.indexOfFirst { it.id == id }
        val to = from + by
        if (from < 0 || to !in layers.indices) return this
        return copy(layers = layers.toMutableList().apply { add(to, removeAt(from)) })
    }

    /** Where a new layer of this size goes: upright in the middle of what is visible now. */
    fun placeInMiddle(width: Float, height: Float): Matrix {
        val region = region()
        val scale = minOf(region.width() / width, region.height() / height) * 0.5f
        return Matrix().apply {
            postScale(scale, scale)
            postTranslate(region.centerX(), region.centerY())
            postConcat(Matrix().also { turn().invert(it) })
        }
    }

    /**
     * Draws in photo pixels; the caller sets up the canvas with [view]. The screen and the saved file
     * share this code, so they cannot differ.
     */
    fun draw(canvas: Canvas, photo: Bitmap, picture: (Layer) -> Bitmap?) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        if (adjustments.recolors) paint.colorFilter = ColorMatrixColorFilter(adjustments.colorMatrix())
        canvas.drawBitmap(photo, null, RectF(0f, 0f, width.toFloat(), height.toFloat()), paint)
        for (layer in layers) if (layer.visible && layer.opacity > 0f) drawLayer(canvas, layer, picture)
    }

    private fun drawLayer(canvas: Canvas, layer: Layer, picture: (Layer) -> Bitmap?) {
        val alpha = (layer.opacity * 255).roundToInt()
        val restoreTo = canvas.save()
        canvas.concat(layer.matrix)
        when (val content = layer.content) {
            is LayerContent.Picture -> picture(layer)?.let {
                val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                paint.alpha = alpha
                canvas.drawBitmap(it, null, layer.bounds()!!, paint)
            }
            is LayerContent.Label -> {
                // As one piece: otherwise the plate would show through the letters.
                if (alpha < 255) canvas.saveLayerAlpha(null, alpha)
                content.draw(canvas)
            }
            is LayerContent.Drawing -> {
                // Apart from the photo: otherwise the eraser would wipe it, and crossing strokes would add up.
                if (alpha < 255 || content.strokes.any { it.erase }) canvas.saveLayerAlpha(null, alpha)
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    strokeCap = Paint.Cap.ROUND
                    strokeJoin = Paint.Join.ROUND
                }
                for (stroke in content.strokes) {
                    paint.strokeWidth = stroke.width
                    paint.color = stroke.color
                    paint.xfermode = if (stroke.erase) PorterDuffXfermode(PorterDuff.Mode.CLEAR) else null
                    canvas.drawPath(stroke.path, paint)
                }
            }
        }
        canvas.restoreToCount(restoreTo)
    }

    /** Longest side in saved pixels that [layer] takes, to read its image with enough detail. */
    fun sizeInPhoto(layer: Layer, picture: LayerContent.Picture): Float =
        layer.matrix.mapRadius(max(picture.width, picture.height).toFloat())
}
