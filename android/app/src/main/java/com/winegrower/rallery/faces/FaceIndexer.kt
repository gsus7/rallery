package com.winegrower.rallery.faces

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.MediaMetadataRetriever
import android.util.Log
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.winegrower.rallery.core.MediaRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.tensorflow.lite.Interpreter
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import kotlin.math.max
import kotlin.math.min

class FaceIndexer(private val context: Context, private val repo: MediaRepository) {
    private val detector = FaceDetection.getClient(
        FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
            .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_NONE)
            .setMinFaceSize(0.08f)
            .build(),
    )
    private val interpreter: Interpreter? = runCatching {
        val afd = context.assets.openFd("mobile_facenet.tflite")
        FileInputStream(afd.fileDescriptor).channel.use { channel ->
            val mapped = channel.map(FileChannel.MapMode.READ_ONLY, afd.startOffset, afd.declaredLength)
            Interpreter(mapped)
        }
    }.getOrNull()

    suspend fun indexBatch(limit: Int = 10): Int = withContext(Dispatchers.Default) {
        val pending = repo.pendingFaces(limit)
        val items = pending.optJSONArray("items") ?: JSONArray()
        if (items.length() == 0) return@withContext 0
        val faces = JSONArray()
        val mediaIds = JSONArray()
        for (i in 0 until items.length()) {
            val obj = items.getJSONObject(i)
            val id = obj.getString("id")
            val path = obj.getString("path")
            val kind = obj.getString("kind")
            mediaIds.put(id)
            try {
                findFaces(id, path, kind).forEach { faces.put(it) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // One unreadable file must not stop the whole library.
                Log.w("FaceIndexer", "Skipped $id", e)
            }
        }
        repo.ingestFaces(JSONObject().put("faces", faces).put("mediaIds", mediaIds).toString())
        items.length()
    }

    private suspend fun findFaces(id: String, path: String, kind: String): List<JSONObject> {
        val bitmap = loadBitmap(path, kind) ?: return emptyList()
        try {
            return detector.process(InputImage.fromBitmap(bitmap, 0)).await().mapIndexedNotNull { index, face ->
                val box = face.boundingBox
                val crop = cropFace(bitmap, box.left, box.top, box.right, box.bottom) ?: return@mapIndexedNotNull null
                val embedding = embed(crop)
                crop.recycle()
                JSONObject()
                    .put("key", "$id:$index")
                    .put("mediaId", id)
                    .put("index", index)
                    .put("x", box.left.toFloat() / bitmap.width)
                    .put("y", box.top.toFloat() / bitmap.height)
                    .put("w", box.width().toFloat() / bitmap.width)
                    .put("h", box.height().toFloat() / bitmap.height)
                    .put("embedding", JSONArray().also { arr -> embedding.forEach { arr.put(it.toDouble()) } })
            }
        } finally {
            bitmap.recycle()
        }
    }

    fun close() {
        detector.close()
        interpreter?.close()
    }

    private fun loadBitmap(path: String, kind: String): Bitmap? = runCatching {
        if (kind == "video") {
            MediaMetadataRetriever().use { retriever ->
                retriever.setDataSource(path)
                retriever.getFrameAtTime(1_000_000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?: retriever.frameAtTime
            }
        } else {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            val sample = max(1, max(bounds.outWidth, bounds.outHeight) / 1280)
            BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
        }
    }.getOrNull()

    private fun cropFace(src: Bitmap, left: Int, top: Int, right: Int, bottom: Int): Bitmap? {
        val l = left.coerceIn(0, src.width - 1)
        val t = top.coerceIn(0, src.height - 1)
        val r = right.coerceIn(l + 1, src.width)
        val b = bottom.coerceIn(t + 1, src.height)
        val w = r - l
        val h = b - t
        if (w < 24 || h < 24) return null
        val cropped = Bitmap.createBitmap(src, l, t, w, h)
        val scaled = Bitmap.createScaledBitmap(cropped, 112, 112, true)
        if (scaled != cropped) cropped.recycle()
        return scaled
    }

    private fun embed(face: Bitmap): FloatArray {
        val interpreter = interpreter
        if (interpreter != null) {
            val input = bitmapBuffer(face, interpreter)
            val outShape = interpreter.getOutputTensor(0).shape()
            val output = Array(outShape[0]) { FloatArray(outShape.last()) }
            // The bundled model compares two images: give it the same face twice and take the first result.
            val inputs = Array<Any>(interpreter.inputTensorCount) { input.duplicate().order(ByteOrder.nativeOrder()) }
            interpreter.runForMultipleInputsOutputs(inputs, mapOf<Int, Any>(0 to output))
            return output[0]
        }
        return fallbackEmbedding(face)
    }

    private fun bitmapBuffer(bitmap: Bitmap, interpreter: Interpreter): ByteBuffer {
        val shape = interpreter.getInputTensor(0).shape()
        val nchw = shape.size == 4 && shape[1] == 3
        val buf = ByteBuffer.allocateDirect(112 * 112 * 3 * 4).order(ByteOrder.nativeOrder())
        val pixels = IntArray(112 * 112)
        bitmap.getPixels(pixels, 0, 112, 0, 0, 112, 112)
        if (nchw) {
            for (c in 0 until 3) {
                for (p in pixels) {
                    val v = when (c) {
                        0 -> (p shr 16) and 0xFF
                        1 -> (p shr 8) and 0xFF
                        else -> p and 0xFF
                    }
                    buf.putFloat((v - 127.5f) / 128f)
                }
            }
        } else {
            for (p in pixels) {
                buf.putFloat((((p shr 16) and 0xFF) - 127.5f) / 128f)
                buf.putFloat((((p shr 8) and 0xFF) - 127.5f) / 128f)
                buf.putFloat(((p and 0xFF) - 127.5f) / 128f)
            }
        }
        buf.rewind()
        return buf
    }

    private fun fallbackEmbedding(face: Bitmap): FloatArray {
        val small = Bitmap.createScaledBitmap(face, 16, 16, true)
        val out = FloatArray(16 * 16)
        val pixels = IntArray(256)
        small.getPixels(pixels, 0, 16, 0, 0, 16, 16)
        for (i in pixels.indices) {
            val p = pixels[i]
            out[i] = (((p shr 16) and 0xFF) * 0.3f + ((p shr 8) and 0xFF) * 0.59f + (p and 0xFF) * 0.11f) / 255f
        }
        if (small != face) small.recycle()
        return out
    }
}

private fun MediaMetadataRetriever.use(block: (MediaMetadataRetriever) -> Bitmap?): Bitmap? =
    try {
        block(this)
    } finally {
        release()
    }
