package com.winegrower.rallery.editor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.winegrower.rallery.core.MediaItem
import com.winegrower.rallery.core.NativeCore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

enum class CutTool(val title: String) { Outline("Обвести"), Add("Добавить"), Erase("Стереть") }

/** A photo out of which a sticker is being cut. Kept by the view model, so turning the phone loses nothing. */
class CutOutSession(val item: MediaItem) {
    var photo by mutableStateOf<Bitmap?>(null)
        private set
    var failed by mutableStateOf(false)
        private set

    /** Opaque where the photo goes into the sticker. Painted in place; [version] tells when. */
    var mask: Bitmap? = null
        private set
    var version by mutableIntStateOf(0)
        private set

    /** The outline being drawn right now, in pixels of the photo. */
    var outline: Path? = null
        private set
    var busy by mutableStateOf(false)
        private set
    var empty by mutableStateOf(true)
        private set
    var tool by mutableStateOf(CutTool.Outline)
    var widthDp by mutableStateOf(24f)
    var zoom by mutableStateOf(Zoom())
    private var loading = false
    private var past by mutableStateOf<List<ByteArray>>(emptyList())
    val canUndo get() = past.isNotEmpty()

    /**
     * Opens the photo and looks for an object at once; returns false if nothing was found.
     * What was removed in [document] is not found any more.
     */
    suspend fun load(context: Context, document: EditorDocument? = null): Boolean {
        if (photo != null || failed || loading) return true
        loading = true
        var loaded = MediaEditor.load(item.path, PHOTO_PX)
        if (loaded == null) {
            failed = true
            return true
        }
        if (document != null && document.repairs.isNotEmpty()) {
            loaded = loaded.copy(Bitmap.Config.ARGB_8888, true)!!
            val canvas = Canvas(loaded)
            canvas.scale(loaded.width / document.width.toFloat(), loaded.height / document.height.toFloat())
            document.drawRepairs(canvas, Paint(Paint.FILTER_BITMAP_FLAG))
        }
        mask = Bitmap.createBitmap(loaded.width, loaded.height, Bitmap.Config.ALPHA_8)
        photo = loaded
        return find(context)
    }

    /** The photo has changed: the next [load] starts anew. */
    fun forget() {
        photo = null
        mask = null
        past = emptyList()
        empty = true
        loading = false
    }

    /** Goes on from an earlier [result], or from nothing. */
    fun start(from: Bitmap?) {
        val mask = mask ?: return
        past = emptyList()
        zoom = Zoom()
        if (from == null) write(ByteArray(mask.rowBytes * mask.height)) else {
            mask.eraseColor(Color.TRANSPARENT)
            Canvas(mask).drawBitmap(from, 0f, 0f, null)
            changed()
        }
    }

    /** What is cut out now, as a copy that no longer changes. */
    fun result(): Bitmap = mask!!.copy(Bitmap.Config.ALPHA_8, false)

    suspend fun find(context: Context): Boolean = change { photo -> ObjectFinder.find(context, photo) }

    /** Adds what [hint] points at. */
    private suspend fun change(hint: (Bitmap) -> ByteArray?): Boolean {
        val photo = photo ?: return false
        val old = read()
        busy = true
        try {
            val cut = withContext(Dispatchers.Default) {
                val known = hint(photo) ?: return@withContext null
                val pixels = IntArray(photo.width * photo.height)
                photo.getPixels(pixels, 0, photo.width, 0, 0, photo.width, photo.height)
                val found = NativeCore.cutOut(pixels, photo.width, photo.height, known) ?: return@withContext null
                ByteArray(old.size) { max(old[it].toInt() and 255, found[it].toInt() and 255).toByte() }
            } ?: return false
            past = (past + old).takeLast(UNDO)
            write(cut)
            return true
        } finally {
            busy = false
        }
    }

    fun undo() {
        val last = past.lastOrNull() ?: return
        past = past.dropLast(1)
        write(last)
    }

    fun clear() {
        val old = read()
        past = (past + old).takeLast(UNDO)
        write(ByteArray(old.size))
    }

    private fun read(): ByteArray {
        val mask = mask!!
        return ByteArray(mask.rowBytes * mask.height).also { mask.copyPixelsToBuffer(ByteBuffer.wrap(it)) }
    }

    private fun write(values: ByteArray) {
        mask!!.copyPixelsFromBuffer(ByteBuffer.wrap(values))
        changed()
    }

    private fun changed() {
        empty = bounds() == null
        version++
    }

    /** [view] maps the photo to the screen; [onOutline] gets the hint once an outline is closed. */
    fun startDrawing(view: Matrix, x: Float, y: Float, width: Float, onOutline: ((Bitmap) -> ByteArray?) -> Unit): EditorSession.Live? {
        val mask = mask ?: return null
        val back = Matrix()
        if (busy || !view.invert(back)) return null
        val at = floatArrayOf(x, y).also(back::mapPoints)
        val stroke = BrushStroke(at[0], at[1], back.mapRadius(width), Color.BLACK, tool == CutTool.Erase)
        val old = read()
        val outlining = tool == CutTool.Outline
        val paint = strokePaint().apply {
            strokeWidth = stroke.width
            if (stroke.erase) xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
        }

        fun show() {
            if (outlining) outline = stroke.path else Canvas(mask).drawPath(stroke.path, paint)
            version++
        }
        show()
        return object : EditorSession.Live {
            override fun extend(x: Float, y: Float) {
                val to = floatArrayOf(x, y).also(back::mapPoints)
                stroke.extend(to[0], to[1])
                show()
            }

            override fun finish() {
                stroke.finish()
                if (outlining) {
                    outline = null
                    version++
                    onOutline { photo -> inside(stroke.path, photo) }
                } else {
                    show()
                    past = (past + old).takeLast(UNDO)
                    changed()
                }
            }

            override fun cancel() {
                outline = null
                write(old)
            }
        }
    }

    suspend fun apply(hint: (Bitmap) -> ByteArray?): Boolean = change(hint)

    /** A hint made of a closed outline: the object is somewhere in it, and nothing outside is. */
    private fun inside(path: Path, photo: Bitmap): ByteArray? {
        val area = Bitmap.createBitmap(photo.width, photo.height, Bitmap.Config.ALPHA_8)
        Canvas(area).drawPath(path, Paint())
        val filled = ByteArray(area.rowBytes * area.height).also { area.copyPixelsToBuffer(ByteBuffer.wrap(it)) }
        area.recycle()
        // A tap or a line encloses nothing.
        if (filled.count { it.toInt() != 0 } < filled.size / 2000) return null
        return ByteArray(filled.size) { if (filled[it].toInt() != 0) 2 else 0 }
    }

    /** The edges of the visible part, or null if there is none. */
    private fun bounds(): Rect? {
        val mask = mask ?: return null
        val values = read()
        val all = Rect(mask.width, mask.height, 0, 0)
        for (y in 0 until mask.height) for (x in 0 until mask.width) {
            if (values[y * mask.rowBytes + x].toInt() and 255 < 32) continue
            all.left = minOf(all.left, x)
            all.right = maxOf(all.right, x + 1)
            all.top = minOf(all.top, y)
            all.bottom = maxOf(all.bottom, y + 1)
        }
        return all.takeIf { it.left < it.right }
    }

    /** The finished sticker, with a white edge around it if [bordered]. */
    suspend fun sticker(bordered: Boolean): Bitmap? = withContext(Dispatchers.Default) {
        val photo = photo ?: return@withContext null
        val mask = mask ?: return@withContext null
        val area = bounds() ?: return@withContext null
        val edge = if (bordered) max(area.width(), area.height()) * 0.025f + 1 else 0f
        val room = (edge + 1).roundToInt()
        val result = Bitmap.createBitmap(area.width() + room * 2, area.height() + room * 2, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(result)
        canvas.translate((room - area.left).toFloat(), (room - area.top).toFloat())
        if (bordered) {
            // The shape itself, shifted all around, makes an even edge.
            val white = Paint(Paint.FILTER_BITMAP_FLAG).apply { color = Color.WHITE }
            for (i in 0 until 48) {
                val angle = i * Math.PI / 24
                canvas.drawBitmap(mask, (cos(angle) * edge).toFloat(), (sin(angle) * edge).toFloat(), white)
            }
            canvas.drawBitmap(mask, 0f, 0f, white)
        }
        // Pixel by pixel: a canvas in memory leaves alone what a mask does not touch, so it could not take the rest away.
        val opacity = read()
        val pixels = IntArray(area.width() * area.height())
        photo.getPixels(pixels, 0, area.width(), area.left, area.top, area.width(), area.height())
        for (i in pixels.indices) {
            val alpha = opacity[(area.top + i / area.width()) * mask.rowBytes + area.left + i % area.width()].toInt() and 255
            pixels[i] = pixels[i] and 0xFFFFFF or (alpha shl 24)
        }
        canvas.drawBitmap(Bitmap.createBitmap(pixels, area.width(), area.height(), Bitmap.Config.ARGB_8888), area.left.toFloat(), area.top.toFloat(), null)
        result
    }

    private companion object {
        const val PHOTO_PX = 1536
        const val UNDO = 12
    }
}
