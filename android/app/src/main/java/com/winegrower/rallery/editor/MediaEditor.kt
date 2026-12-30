package com.winegrower.rallery.editor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.RectF
import android.net.Uri
import android.os.Environment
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
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

/** Width and height of the box around a [width] x [height] image turned by [degrees]. */
fun rotatedSize(width: Float, height: Float, degrees: Float): Pair<Float, Float> {
    val angle = Math.toRadians(degrees.toDouble())
    val cos = abs(cos(angle)).toFloat()
    val sin = abs(sin(angle)).toFloat()
    return (width * cos + height * sin) to (width * sin + height * cos)
}

object MediaEditor {
    private const val PREVIEW_PX = 2048
    private const val MAX_PICTURE_PX = 4096
    private const val BAND_PX = 512
    private const val COLLAGE_PX = 3200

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

    /** Width and height of the photo turned the right way up. */
    suspend fun size(path: String): Pair<Int, Int>? = withContext(Dispatchers.IO) {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@withContext null
        val turned = RectF(0f, 0f, bounds.outWidth.toFloat(), bounds.outHeight.toFloat()).also { orientation(path).mapRect(it) }
        turned.width().roundToInt() to turned.height().roundToInt()
    }

    /** [preview] stands in for an image whose file is gone by now. */
    suspend fun saveDocument(original: File, taken: Long, document: EditorDocument, preview: (String) -> Bitmap?): File =
        saveFull(original, taken) { render(it, document, preview) }

    /** The whole result in a small size. */
    fun snapshot(photo: Bitmap, document: EditorDocument, maxSide: Int, preview: (String) -> Bitmap?): Bitmap {
        val region = document.region()
        val scale = minOf(1f, maxSide / max(region.width(), region.height()))
        val width = (region.width() * scale).roundToInt().coerceAtLeast(1)
        val height = (region.height() * scale).roundToInt().coerceAtLeast(1)
        val result = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        result.eraseColor(Color.BLACK)
        val canvas = Canvas(result)
        canvas.concat(document.view(region, scale))
        document.draw(canvas, photo, BlurCache(), preview)
        return result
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

    private fun render(photo: Bitmap, document: EditorDocument, preview: (String) -> Bitmap?): Bitmap {
        val region = document.region()
        // Below one only when the photo had to be halved to fit into memory.
        val scale = photo.width / document.width.toFloat()
        val width = (region.width() * scale).roundToInt().coerceAtLeast(1)
        val height = (region.height() * scale).roundToInt().coerceAtLeast(1)
        var out: Bitmap? = null
        val pictures = HashMap<String, Bitmap>()
        try {
            for ((path, side) in document.pictures()) {
                val full = decodePicture(path, side * scale)
                if (full != null) pictures[path] = full
                else checkNotNull(preview(path)) { "Не удалось прочитать добавленную картинку" }
            }
            val result = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { out = it }
            val canvas = Canvas(result)
            val view = document.view(region, scale)
            val blurs = BlurCache()
            // In bands: a layer that needs its own buffer then takes a strip of memory, not a second photo.
            for (top in 0 until height step BAND_PX) {
                val saved = canvas.save()
                canvas.clipRect(0, top, width, minOf(top + BAND_PX, height))
                canvas.concat(view)
                document.draw(canvas, photo, blurs) { path -> pictures[path] ?: preview(path) }
                canvas.restoreToCount(saved)
            }
            return result
        } catch (e: Throwable) {
            out?.recycle()
            throw e
        } finally {
            pictures.values.forEach { it.recycle() }
        }
    }

    /** The collage in a small size. */
    suspend fun snapshot(collage: Collage, maxSide: Int, picture: (Shot) -> Bitmap?): Bitmap = withContext(Dispatchers.Default) {
        val ratio = collage.ratio.value
        val result = Bitmap.createBitmap((maxSide * minOf(1f, ratio)).roundToInt(), (maxSide / max(1f, ratio)).roundToInt(), Bitmap.Config.ARGB_8888)
        collage.draw(Canvas(result), result.width.toFloat(), result.height.toFloat()) { shot, _ -> picture(shot) }
        result
    }

    /** Reads the originals one by one, so nine of them need no more memory than one. */
    suspend fun saveCollage(collage: Collage, preview: (Shot) -> Bitmap?): File = withContext(Dispatchers.IO) {
        val ratio = collage.ratio.value
        val width = (COLLAGE_PX * minOf(1f, ratio)).roundToInt()
        val height = (COLLAGE_PX / max(1f, ratio)).roundToInt()
        val result = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        var last: Bitmap? = null
        try {
            collage.draw(Canvas(result), width.toFloat(), height.toFloat()) { shot, side ->
                last?.recycle()
                val full = decodePicture(shot.path, side)
                last = full
                full ?: checkNotNull(preview(shot)) { "Не удалось прочитать фото" }
            }
            val folder = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "Rallery")
            check(folder.isDirectory || folder.mkdirs()) { "Не удалось создать папку для коллажей" }
            val time = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            publish(result, unique(folder, "collage_$time.jpg"))
        } catch (e: OutOfMemoryError) {
            throw IllegalStateException("Не хватает памяти для коллажа", e)
        } finally {
            last?.recycle()
            result.recycle()
        }
    }

    /** Reads an image so that it is still sharp when its longest side takes [side] pixels. */
    private fun decodePicture(path: String, side: Float): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        val longest = max(bounds.outWidth, bounds.outHeight)
        var sample = 1
        while (longest / (sample * 2) >= side || longest / sample > MAX_PICTURE_PX) sample *= 2
        return decode(path, sample)
    }

    private fun write(original: File, taken: Long, bitmap: Bitmap): File {
        val dest = unique(original.parentFile ?: original, original.nameWithoutExtension + "_edit.jpg")
        return publish(bitmap, dest) { CaptureInfo.copyPhoto(original, it, taken) }
    }

    private fun publish(bitmap: Bitmap, dest: File, finish: (File) -> Unit = {}): File {
        // Hidden until it is complete, so the gallery never shows half a photo.
        val draft = File(dest.parentFile, ".${dest.name}.tmp")
        try {
            val written = draft.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 92, it) }
            check(written) { "Не удалось сохранить фото" }
            finish(draft)
            check(draft.renameTo(dest)) { "Не удалось сохранить фото" }
            return dest
        } catch (e: Throwable) {
            draft.delete()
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
