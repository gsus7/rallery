package com.winegrower.rallery.editor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import androidx.media3.common.MediaItem
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

/** Settings of the adjust tab. */
data class Adjustments(
    val rotate: Float = 0f,
    val flip: Boolean = false,
    val brightness: Float = 0f,
    val contrast: Float = 1f,
    val saturation: Float = 1f,
) {
    fun colorMatrix(): FloatArray {
        val t = brightness * 255f
        val c = contrast
        return ColorMatrix().apply {
            setSaturation(saturation)
            postConcat(
                ColorMatrix(
                    floatArrayOf(
                        c, 0f, 0f, 0f, t,
                        0f, c, 0f, 0f, t,
                        0f, 0f, c, 0f, t,
                        0f, 0f, 0f, 1f, 0f,
                    ),
                ),
            )
        }.array
    }
}

/** Width and height of the box around a [width] x [height] image turned by [degrees]. */
fun rotatedSize(width: Float, height: Float, degrees: Float): Pair<Float, Float> {
    val angle = Math.toRadians(degrees.toDouble())
    val cos = abs(cos(angle)).toFloat()
    val sin = abs(sin(angle)).toFloat()
    return (width * cos + height * sin) to (width * sin + height * cos)
}

object MediaEditor {
    private const val PREVIEW_PX = 2048

    /** A copy small enough to draw on every slider move. */
    suspend fun preview(path: String): Bitmap? = load(path, PREVIEW_PX)

    /** The photo turned the right way up, with neither side longer than [maxSide]; null if it cannot be read. */
    suspend fun load(path: String, maxSide: Int): Bitmap? = withContext(Dispatchers.IO) {
        runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            var sample = 1
            while (max(bounds.outWidth, bounds.outHeight) / sample > maxSide) sample *= 2
            decode(path, sample)
        }.getOrNull()
    }

    suspend fun saveAdjusted(original: File, taken: Long, adjustments: Adjustments): File =
        saveFull(original, taken) { render(it, adjustments) }

    /** Cuts [area], given in fractions of the width and height, out of the original. */
    suspend fun saveCropped(original: File, taken: Long, area: RectF): File = saveFull(original, taken) { src ->
        val left = (area.left * src.width).roundToInt().coerceIn(0, src.width - 1)
        val top = (area.top * src.height).roundToInt().coerceIn(0, src.height - 1)
        val right = (area.right * src.width).roundToInt().coerceIn(left + 1, src.width)
        val bottom = (area.bottom * src.height).roundToInt().coerceIn(top + 1, src.height)
        Bitmap.createBitmap(src, left, top, right - left, bottom - top)
    }

    /** Works on the original at full size; a very large one is halved if memory runs out. */
    private suspend fun saveFull(original: File, taken: Long, edit: (Bitmap) -> Bitmap): File = withContext(Dispatchers.IO) {
        val result = editFull(original, edit)
        write(original, taken, result).also { result.recycle() }
    }

    private fun editFull(original: File, edit: (Bitmap) -> Bitmap): Bitmap {
        var sample = 1
        while (true) {
            var src: Bitmap? = null
            var result: Bitmap? = null
            try {
                src = decode(original.path, sample) ?: error("Не удалось прочитать фото")
                result = edit(src)
                return result
            } catch (e: OutOfMemoryError) {
                if (sample >= 8) throw IllegalStateException("Не хватает памяти для этого фото", e)
                sample *= 2
            } finally {
                if (src != result) src?.recycle()
            }
        }
    }

    suspend fun saveCopy(original: File, taken: Long, bitmap: Bitmap): File =
        withContext(Dispatchers.IO) { write(original, taken, bitmap) }

    private fun decode(path: String, sample: Int): Bitmap? {
        val bitmap = BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        // The decoder ignores the orientation the camera wrote down.
        val matrix = orientation(path)
        if (matrix.isIdentity) return bitmap
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true).also {
            if (it != bitmap) bitmap.recycle()
        }
    }

    private fun orientation(path: String): Matrix {
        val value = runCatching {
            ExifInterface(path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        return Matrix().apply {
            when (value) {
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> postScale(-1f, 1f)
                ExifInterface.ORIENTATION_ROTATE_180 -> postRotate(180f)
                ExifInterface.ORIENTATION_FLIP_VERTICAL -> postScale(1f, -1f)
                ExifInterface.ORIENTATION_TRANSPOSE -> { postRotate(90f); postScale(-1f, 1f) }
                ExifInterface.ORIENTATION_ROTATE_90 -> postRotate(90f)
                ExifInterface.ORIENTATION_TRANSVERSE -> { postRotate(270f); postScale(-1f, 1f) }
                ExifInterface.ORIENTATION_ROTATE_270 -> postRotate(270f)
            }
        }
    }

    private fun render(src: Bitmap, adjustments: Adjustments): Bitmap {
        val (width, height) = rotatedSize(src.width.toFloat(), src.height.toFloat(), adjustments.rotate)
        val out = Bitmap.createBitmap(width.roundToInt().coerceAtLeast(1), height.roundToInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val matrix = Matrix().apply {
            postTranslate(-src.width / 2f, -src.height / 2f)
            postRotate(adjustments.rotate)
            if (adjustments.flip) postScale(-1f, 1f)
            postTranslate(out.width / 2f, out.height / 2f)
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        paint.colorFilter = ColorMatrixColorFilter(adjustments.colorMatrix())
        Canvas(out).drawBitmap(src, matrix, paint)
        return out
    }

    private fun write(original: File, taken: Long, bitmap: Bitmap): File {
        val dest = unique(original.parentFile ?: original, original.nameWithoutExtension + "_edit.jpg")
        try {
            val written = dest.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 92, it) }
            check(written) { "Не удалось сохранить фото" }
            CaptureInfo.copyPhoto(original, dest, taken)
            return dest
        } catch (e: Throwable) {
            // Do not leave a broken file in the gallery.
            dest.delete()
            throw e
        }
    }

    suspend fun trimVideo(context: Context, source: File, taken: Long, startMs: Long, endMs: Long, mute: Boolean): File {
        val dest = unique(source.parentFile ?: source, source.nameWithoutExtension + "_trim.mp4")
        suspendCancellableCoroutine { cont ->
            val transformer = Transformer.Builder(context).addListener(object : Transformer.Listener {
                override fun onCompleted(composition: androidx.media3.transformer.Composition, result: ExportResult) {
                    if (cont.isActive) cont.resume(Unit)
                }
                override fun onError(
                    composition: androidx.media3.transformer.Composition,
                    result: ExportResult,
                    exception: ExportException,
                ) {
                    dest.delete()
                    if (cont.isActive) cont.resumeWithException(exception)
                }
            }).build()
            val media = MediaItem.Builder()
                .setUri(Uri.fromFile(source))
                .setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder()
                        .setStartPositionMs(startMs)
                        .setEndPositionMs(endMs)
                        .build(),
                )
                .build()
            val edited = EditedMediaItem.Builder(media).setRemoveAudio(mute).build()
            transformer.start(edited, dest.absolutePath)
            cont.invokeOnCancellation {
                transformer.cancel()
                dest.delete()
            }
        }
        withContext(Dispatchers.IO) { CaptureInfo.copyVideo(source, dest, taken) }
        return dest
    }

    private fun unique(dir: File, name: String): File {
        var file = File(dir, name)
        var i = 1
        val stem = name.substringBeforeLast('.')
        val ext = name.substringAfterLast('.', "")
        while (file.exists()) {
            file = File(dir, if (ext.isEmpty()) "$stem ($i)" else "$stem ($i).$ext")
            i++
        }
        return file
    }
}
