package com.winegrower.rallery.editor

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Shader
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot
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

    fun bounds(): RectF {
        val edges = RectF().also { path.computeBounds(it, true) }
        edges.inset(-width / 2, -width / 2)
        return edges
    }
}

/** For drawing the path of a [BrushStroke]. */
fun strokePaint() = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    strokeCap = Paint.Cap.ROUND
    strokeJoin = Paint.Join.ROUND
}

enum class ShapeKind(val hasInside: Boolean) { Arrow(false), Line(false), Frame(true), Oval(true) }

enum class TextAlign(val title: String, val layout: Layout.Alignment) {
    Center("по центру", Layout.Alignment.ALIGN_CENTER),
    Left("по левому краю", Layout.Alignment.ALIGN_NORMAL),
    Right("по правому краю", Layout.Alignment.ALIGN_OPPOSITE),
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
        val shadow: Boolean = false,
        val align: TextAlign = TextAlign.Center,
    ) : LayerContent {
        private val letters = layout(color)

        // Lies under the letters, so only the outer half of the line is seen.
        private val edges = if (outline > 0f) layout(outlineColor, outline * TEXT_SIZE * 2) else null

        // All of it goes first, or the shadow of one line would fall on the line above.
        private val shade = when {
            !shadow -> null
            outline > 0f -> layout(outlineColor, outline * TEXT_SIZE * 2, shaded = true)
            else -> layout(color, shaded = true)
        }

        private fun layout(color: Int, line: Float = 0f, shaded: Boolean = false): StaticLayout {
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
            if (shaded) {
                // Dark letters get a light glow: a dark shadow would only smear them.
                val dark = Color.luminance(color) < 0.05f
                val below = if (dark) 0f else TEXT_SIZE * 0.05f
                paint.setShadowLayer(TEXT_SIZE * 0.1f, below, below, if (dark) 0xE6FFFFFF.toInt() else 0xCC000000.toInt())
            }
            return StaticLayout.Builder.obtain(text, 0, text.length, paint, width)
                .setAlignment(align.layout)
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
            shade?.draw(canvas)
            edges?.draw(canvas)
            letters.draw(canvas)
        }
    }

    /** A line, an arrow or a frame from one corner to the opposite one, [dx] and [dy] away; its middle is at zero. */
    data class Shape(
        val kind: ShapeKind,
        val dx: Float,
        val dy: Float,
        val line: Float,
        val color: Int,
        val filled: Boolean,
    ) : LayerContent {
        fun bounds(): RectF {
            // A thin line gets some room around it, so that a finger can take it.
            val room = if (kind == ShapeKind.Arrow || kind == ShapeKind.Line) line * 2 else if (filled) 0f else line / 2
            val (width, height) = abs(dx) / 2 + room to abs(dy) / 2 + room
            return RectF(-width, -height, width, height)
        }

        fun draw(canvas: Canvas) {
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            paint.color = color
            paint.strokeWidth = line
            paint.strokeCap = Paint.Cap.ROUND
            paint.style = if (filled) Paint.Style.FILL else Paint.Style.STROKE
            val area = RectF(-abs(dx) / 2, -abs(dy) / 2, abs(dx) / 2, abs(dy) / 2)
            when (kind) {
                ShapeKind.Line -> canvas.drawLine(-dx / 2, -dy / 2, dx / 2, dy / 2, paint)
                ShapeKind.Frame -> canvas.drawRect(area, paint)
                ShapeKind.Oval -> canvas.drawOval(area, paint)
                ShapeKind.Arrow -> {
                    val length = hypot(dx, dy)
                    if (length == 0f) return
                    val head = minOf(line * 4, length)
                    val (ux, uy) = dx / length to dy / length
                    val (tipX, tipY) = dx / 2 to dy / 2
                    val (baseX, baseY) = tipX - ux * head to tipY - uy * head
                    if (length > head) canvas.drawLine(-tipX, -tipY, baseX + ux * head * 0.2f, baseY + uy * head * 0.2f, paint)
                    paint.style = Paint.Style.FILL
                    canvas.drawPath(
                        Path().apply {
                            moveTo(tipX, tipY)
                            lineTo(baseX - uy * head / 2, baseY + ux * head / 2)
                            lineTo(baseX + uy * head / 2, baseY - ux * head / 2)
                            close()
                        },
                        paint,
                    )
                }
            }
        }
    }

    /** Hides what lies under it; its middle is at zero. */
    data class Blur(val width: Float, val height: Float, val style: BlurStyle) : LayerContent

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
        is LayerContent.Shape -> content.bounds()
        is LayerContent.Blur -> RectF(-content.width / 2, -content.height / 2, content.width / 2, content.height / 2)
        is LayerContent.Drawing -> {
            var all: RectF? = null
            for (stroke in content.strokes) {
                if (stroke.erase) continue
                val edges = stroke.bounds()
                all = all?.apply { union(edges) } ?: edges
            }
            all
        }
    }
}

/** What is seen behind the subject of the photo. */
sealed interface BackdropFill {
    /** The photo's own background out of focus; [strength] goes from 0 to 1. */
    data class Blurred(val strength: Float = 0.5f) : BackdropFill

    data class Plain(val color: Int) : BackdropFill

    /**
     * Another image over the whole photo. [upright] turns it the way the photo was turned when it was chosen;
     * its zero is the middle of the photo. [width] and [height] are those of its preview.
     */
    data class Picture(
        val path: String,
        val width: Int,
        val height: Int,
        val upright: Matrix,
        val frame: Area,
        val framing: Framing = Framing(),
    ) : BackdropFill {
        fun place(): Area = framing.place(width.toFloat(), height.toFloat(), frame)
    }
}

/** [mask] is opaque where the photo stays; it covers the whole photo and never changes. */
data class Backdrop(val mask: Bitmap, val fill: BackdropFill)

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
    val backdrop: Backdrop? = null,
    val repairs: List<Repair> = emptyList(),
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
    fun draw(canvas: Canvas, photo: Bitmap, blurs: BlurCache, picture: (String) -> Bitmap?) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        if (adjustments.recolors) paint.colorFilter = ColorMatrixColorFilter(adjustments.colorMatrix())
        canvas.drawBitmap(photo, null, RectF(0f, 0f, width.toFloat(), height.toFloat()), paint)
        drawRepairs(canvas, paint)
        if (backdrop != null) drawBackdrop(canvas, photo, backdrop, paint, blurs, picture)
        layers.forEachIndexed { at, layer ->
            if (!layer.visible || layer.opacity <= 0f) return@forEachIndexed
            val blurred = (layer.content as? LayerContent.Blur)?.let {
                blurs.get(layer, it, copy(layers = layers.take(at)), photo, picture)
            }
            drawLayer(canvas, layer, blurred, picture)
        }
    }

    /** Covers what was removed from the photo itself. */
    fun drawRepairs(canvas: Canvas, paint: Paint) {
        for (repair in repairs) canvas.drawBitmap(repair.image, null, repair.area, paint)
    }

    /** Goes over the photo with a hole for the subject: cutting out the subject itself fails on a canvas in memory. */
    private fun drawBackdrop(
        canvas: Canvas,
        photo: Bitmap,
        backdrop: Backdrop,
        recolored: Paint,
        blurs: BlurCache,
        picture: (String) -> Bitmap?,
    ) {
        val area = RectF(0f, 0f, width.toFloat(), height.toFloat())
        val fill = backdrop.fill
        val image = if (fill is BackdropFill.Picture) picture(fill.path) ?: return else null
        val restoreTo = canvas.save()
        canvas.clipRect(area)
        canvas.saveLayer(area, null)
        when (fill) {
            is BackdropFill.Blurred -> canvas.drawBitmap(blurs.backdrop(photo, this, backdrop.mask, fill.strength), null, area, recolored)
            is BackdropFill.Plain -> canvas.drawColor(fill.color)
            is BackdropFill.Picture -> {
                val place = fill.place()
                canvas.save()
                canvas.concat(fill.upright)
                canvas.drawBitmap(image!!, null, RectF(place.left, place.top, place.right, place.bottom), recolored)
                canvas.restore()
            }
        }
        val hole = Paint(Paint.FILTER_BITMAP_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT) }
        canvas.drawBitmap(backdrop.mask, null, area, hole)
        canvas.restoreToCount(restoreTo)
    }

    private fun drawLayer(canvas: Canvas, layer: Layer, blurred: Bitmap?, picture: (String) -> Bitmap?) {
        val alpha = (layer.opacity * 255).roundToInt()
        val restoreTo = canvas.save()
        canvas.concat(layer.matrix)
        when (val content = layer.content) {
            is LayerContent.Picture -> picture(content.path)?.let {
                val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                paint.alpha = alpha
                canvas.drawBitmap(it, null, layer.bounds()!!, paint)
            }
            is LayerContent.Label -> {
                // As one piece: otherwise the plate would show through the letters.
                if (alpha < 255) canvas.saveLayerAlpha(null, alpha)
                content.draw(canvas)
            }
            is LayerContent.Shape -> {
                if (alpha < 255) canvas.saveLayerAlpha(null, alpha)
                content.draw(canvas)
            }
            is LayerContent.Blur -> if (blurred != null) {
                val area = layer.bounds()!!
                val paint = Paint(Paint.ANTI_ALIAS_FLAG)
                paint.isFilterBitmap = !content.style.mosaic
                paint.alpha = alpha
                paint.shader = BitmapShader(blurred, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                    setLocalMatrix(
                        Matrix().apply {
                            setScale(area.width() / blurred.width, area.height() / blurred.height)
                            postTranslate(area.left, area.top)
                        },
                    )
                }
                if (content.style.oval) canvas.drawOval(area, paint) else canvas.drawRect(area, paint)
            }
            is LayerContent.Drawing -> {
                // Apart from the photo: otherwise the eraser would wipe it, and crossing strokes would add up.
                if (alpha < 255 || content.strokes.any { it.erase }) canvas.saveLayerAlpha(null, alpha)
                val paint = strokePaint()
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

    /** The images it is made of, each with the longest side in photo pixels that it takes. */
    fun pictures(): Map<String, Float> {
        val sizes = HashMap<String, Float>()
        fun use(path: String, side: Float) = sizes.merge(path, side, ::maxOf)
        (backdrop?.fill as? BackdropFill.Picture)?.let { fill -> fill.place().let { use(fill.path, max(it.width, it.height)) } }
        for (layer in layers) {
            val picture = layer.content as? LayerContent.Picture ?: continue
            if (layer.visible) use(picture.path, layer.matrix.mapRadius(max(picture.width, picture.height).toFloat()))
        }
        return sizes
    }

    /** An image behind the subject, upright and covering the photo as it is turned now. */
    fun backdropPicture(path: String, picture: Bitmap): BackdropFill.Picture {
        val quarters = (adjustments.rotate / 90).roundToInt()
        val upright = Matrix().apply {
            if (adjustments.flip) postScale(-1f, 1f)
            postRotate(-90f * quarters)
            postTranslate(width / 2f, height / 2f)
        }
        val (w, h) = if (quarters % 2 == 0) width / 2f to height / 2f else height / 2f to width / 2f
        return BackdropFill.Picture(path, picture.width, picture.height, upright, Area(-w, -h, w, h))
    }
}
