package com.winegrower.rallery.editor

import android.content.Context
import android.graphics.Bitmap
import org.tensorflow.lite.Interpreter
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import kotlin.math.exp

/** Finds people, pets, cars and some other things with the bundled DeepLab v3 model. */
object ObjectFinder {
    private const val SIDE = 257
    private const val CLASSES = 21

    /** For every pixel of the photo a hint for `NativeCore.cutOut`, or null if there is nothing the model knows. */
    fun find(context: Context, photo: Bitmap): ByteArray? {
        val chance = chances(context, photo)
        if (chance.count { it > 0.5f } < chance.size / 200) return null
        // The model is coarse: near the edge the colours of the photo have to decide.
        val sure = spread(chance, 3) { a, b -> minOf(a, b) }
        val possible = spread(chance, 6) { a, b -> maxOf(a, b) }
        val hint = ByteArray(chance.size) {
            if (sure[it] > 0.8f) 3 else if (possible[it] < 0.3f) 0 else if (chance[it] > 0.5f) 2 else 1
        }
        return ByteArray(photo.width * photo.height) { at ->
            hint[at / photo.width * SIDE / photo.height * SIDE + at % photo.width * SIDE / photo.width]
        }
    }

    private fun chances(context: Context, photo: Bitmap): FloatArray {
        val small = Bitmap.createScaledBitmap(photo, SIDE, SIDE, true)
        val pixels = IntArray(SIDE * SIDE)
        small.getPixels(pixels, 0, SIDE, 0, 0, SIDE, SIDE)
        if (small != photo) small.recycle()
        val input = ByteBuffer.allocateDirect(pixels.size * 3 * 4).order(ByteOrder.nativeOrder())
        for (pixel in pixels) for (shift in intArrayOf(16, 8, 0)) input.putFloat((pixel shr shift and 255) / 127.5f - 1)
        input.rewind()
        val output = ByteBuffer.allocateDirect(pixels.size * CLASSES * 4).order(ByteOrder.nativeOrder())
        val model = context.assets.openFd("deeplab_v3.tflite").use { file ->
            FileInputStream(file.fileDescriptor).channel.use { it.map(FileChannel.MapMode.READ_ONLY, file.startOffset, file.declaredLength) }
        }
        Interpreter(model, Interpreter.Options().setNumThreads(4)).use { it.run(input, output) }
        output.rewind()
        val scores = FloatArray(CLASSES)
        return FloatArray(pixels.size) {
            output.asFloatBuffer().get(scores)
            output.position(output.position() + CLASSES * 4)
            // The first class is the background.
            val top = scores.max()
            1 - exp(scores[0] - top) / scores.sumOf { exp(it - top).toDouble() }.toFloat()
        }
    }

    /** Takes the least or the greatest value within [radius] of every cell. */
    private fun spread(values: FloatArray, radius: Int, pick: (Float, Float) -> Float): FloatArray {
        fun pass(from: FloatArray, step: Int, place: (Int) -> Int) = FloatArray(from.size) { at ->
            var best = from[at]
            for (i in -radius..radius) if (place(at) + i in 0 until SIDE) best = pick(best, from[at + i * step])
            best
        }
        return pass(pass(values, 1) { it % SIDE }, SIDE) { it / SIDE }
    }
}
