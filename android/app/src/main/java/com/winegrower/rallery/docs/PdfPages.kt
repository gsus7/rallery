package com.winegrower.rallery.docs

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

/** Draws the pages of a PDF, one at a time: the system allows no more. */
class PdfPages private constructor(private val renderer: PdfRenderer) {
    private val mutex = Mutex()
    private var closed = false
    val count: Int = renderer.pageCount

    /** Draws the [area] of a page; the whole page would be [width] pixels wide. Null if it cannot be drawn. */
    suspend fun draw(index: Int, width: Int, area: Area = WHOLE): Bitmap? = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (closed) return@withLock null
            try {
                renderer.openPage(index).use { page ->
                    val scale = width / page.width.toFloat()
                    val height = page.height * scale
                    val bitmap = Bitmap.createBitmap(
                        ((area.right - area.left) * width).roundToInt().coerceAtLeast(1),
                        ((area.bottom - area.top) * height).roundToInt().coerceIn(1, MAX_SIDE),
                        Bitmap.Config.ARGB_8888,
                    )
                    bitmap.eraseColor(Color.WHITE)
                    val matrix = Matrix().apply {
                        setScale(scale, scale)
                        postTranslate(-area.left * width, -area.top * height)
                    }
                    page.render(bitmap, null, matrix, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    bitmap
                }
            } catch (e: Exception) {
                null
            } catch (e: OutOfMemoryError) {
                null
            }
        }
    }

    /** Waits for the page that is being drawn, without holding up the caller. */
    fun close() {
        CoroutineScope(Dispatchers.IO).launch {
            mutex.withLock {
                if (!closed) renderer.close()
                closed = true
            }
        }
    }

    companion object {
        val WHOLE = Area(0f, 0f, 1f, 1f)
        private const val MAX_SIDE = 8000

        fun open(file: File): PdfPages {
            val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            // The renderer closes the file, but only if it could be made.
            return runCatching { PdfPages(PdfRenderer(descriptor)) }.onFailure { descriptor.close() }.getOrThrow()
        }
    }
}
