package com.winegrower.rallery.editor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

object MediaEditor {
    fun load(path: String): Bitmap? = BitmapFactory.decodeFile(path)

    fun apply(
        src: Bitmap,
        rotate: Float,
        flipH: Boolean,
        brightness: Float,
        contrast: Float,
        saturation: Float,
    ): Bitmap {
        val matrix = Matrix().apply {
            postRotate(rotate)
            if (flipH) postScale(-1f, 1f)
        }
        val rotated = Bitmap.createBitmap(src, 0, 0, src.width, src.height, matrix, true)
        val out = Bitmap.createBitmap(rotated.width, rotated.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val cm = ColorMatrix()
        cm.setSaturation(saturation)
        val c = contrast
        val t = brightness * 255f
        val scale = ColorMatrix(
            floatArrayOf(
                c, 0f, 0f, 0f, t,
                0f, c, 0f, 0f, t,
                0f, 0f, c, 0f, t,
                0f, 0f, 0f, 1f, 0f,
            ),
        )
        cm.postConcat(scale)
        paint.colorFilter = ColorMatrixColorFilter(cm)
        canvas.drawBitmap(rotated, 0f, 0f, paint)
        return out
    }

    fun saveCopy(original: File, bitmap: Bitmap): File {
        val dest = unique(original.parentFile ?: original, original.nameWithoutExtension + "_edit.jpg")
        dest.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 92, it) }
        return dest
    }

    suspend fun trimVideo(context: Context, source: File, startMs: Long, endMs: Long, mute: Boolean): File {
        val dest = unique(source.parentFile ?: source, source.nameWithoutExtension + "_trim.mp4")
        return suspendCancellableCoroutine { cont ->
            val transformer = Transformer.Builder(context).addListener(object : Transformer.Listener {
                override fun onCompleted(composition: androidx.media3.transformer.Composition, result: ExportResult) {
                    if (cont.isActive) cont.resume(dest)
                }
                override fun onError(
                    composition: androidx.media3.transformer.Composition,
                    result: ExportResult,
                    exception: ExportException,
                ) {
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
            cont.invokeOnCancellation { transformer.cancel() }
        }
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
