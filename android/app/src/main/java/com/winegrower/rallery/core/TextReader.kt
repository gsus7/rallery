package com.winegrower.rallery.core

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.util.Log
import com.winegrower.rallery.editor.MediaEditor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.tensorflow.lite.Interpreter
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Part of a long picture, from [start] to [end] along its long side. */
data class Stretch(val start: Int, val end: Int, private val ownStart: Float, private val ownEnd: Float) {
    /** Neighbours overlap; each line belongs to only one of them. */
    fun owns(middle: Float) = middle >= ownStart && middle < ownEnd
}

/** Cuts a picture that is too long to be looked at in one go, like a scrolled screenshot. */
fun stretches(long: Int, short: Int): List<Stretch> {
    if (long <= short * 2.5f) return listOf(Stretch(0, long, Float.NEGATIVE_INFINITY, Float.POSITIVE_INFINITY))
    val length = short * 2
    val count = ceil((long - length) / (length * 0.85f)).toInt() + 1
    val starts = List(count) { ((long - length).toLong() * it / (count - 1)).toInt() }
    fun border(i: Int) = (starts[i] + length + starts[i + 1]) / 2f
    return starts.mapIndexed { i, start ->
        Stretch(
            start,
            start + length,
            if (i == 0) Float.NEGATIVE_INFINITY else border(i - 1),
            if (i == count - 1) Float.POSITIVE_INFINITY else border(i),
        )
    }
}

/**
 * Where to cut a line so that pieces are at most [limit] wide: in the emptiest places.
 * [ink] tells how much there is in every column. Returns the ends of the pieces.
 */
fun lineCuts(ink: FloatArray, limit: Int): List<Int> {
    val cuts = mutableListOf<Int>()
    var from = 0
    while (ink.size - from > limit) {
        val emptiest = (from + limit / 2 until from + limit).minByOrNull { at ->
            // A gap between words is wider than one between letters. The later one wins a draw.
            (-4..4).sumOf { ink.getOrElse(at + it) { 0f }.toDouble() } - at * 1e-6
        }!!
        cuts += emptiest
        from = emptiest
    }
    return cuts + ink.size
}

/** Takes the likeliest letter of every step; a letter that lasts for several steps counts once. Null if unsure. */
fun spell(chances: FloatArray, steps: Int, letters: List<String>): Pair<String, Float>? {
    val classes = letters.size
    var last = 0
    var sure = 0f
    var count = 0
    val text = buildString {
        for (step in 0 until steps) {
            var best = 0
            for (i in 1 until classes) if (chances[step * classes + i] > chances[step * classes + best]) best = i
            if (best != 0 && best != last) {
                append(letters[best])
                sure += chances[step * classes + best]
                count++
            }
            last = best
        }
    }
    return if (count == 0) null else text to sure / count
}

/** Reads Russian, Ukrainian, Belarusian and English text in photos with two bundled PP-OCRv5 models. */
class TextReader(private val context: Context) {
    private class Models(val detector: Interpreter, val reader: Interpreter, val letters: List<String>)

    private var models: Models? = null
    private val mutex = Mutex()
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)

    /** The lines from top to bottom; empty if there are none or the file is no readable picture. */
    suspend fun read(path: String): String = withContext(Dispatchers.Default) {
        mutex.withLock {
            // Fails for every photo alike, so it must not look like a photo without text.
            val models = models ?: load().also { models = it }
            try {
                val size = MediaEditor.size(path) ?: return@withLock ""
                val length = max(size.first, size.second) / min(size.first, size.second).toFloat()
                val photo = MediaEditor.load(path, if (length > 2.5f) (MAX_PX * length / 2).roundToInt().coerceAtMost(8192) else MAX_PX)
                    ?: return@withLock ""
                try {
                    read(models, photo) { ensureActive() }
                } finally {
                    photo.recycle()
                }
            } catch (e: OutOfMemoryError) {
                Log.w("TextReader", "No memory for $path")
                ""
            }
        }
    }

    /** The same for a picture that is not in a file; it stays with the caller. */
    suspend fun read(picture: Bitmap): String = withContext(Dispatchers.Default) {
        mutex.withLock {
            val models = models ?: load().also { models = it }
            try {
                read(models, picture) { ensureActive() }
            } catch (e: OutOfMemoryError) {
                Log.w("TextReader", "No memory for a page")
                ""
            }
        }
    }

    suspend fun close() = mutex.withLock {
        models?.run {
            detector.close()
            reader.close()
        }
        models = null
    }

    private fun load(): Models {
        fun model(name: String): Interpreter {
            val file = context.assets.openFd("text/$name").use { file ->
                FileInputStream(file.fileDescriptor).channel.use { it.map(FileChannel.MapMode.READ_ONLY, file.startOffset, file.declaredLength) }
            }
            return Interpreter(file, Interpreter.Options().setNumThreads(4).setUseXNNPACK(true))
        }
        val letters = context.assets.open("text/letters.txt").bufferedReader().use { it.readText().trimEnd('\n').split('\n') }
        // The first class means "no letter", the last one is the space.
        return Models(model("detector.tflite"), model("reader.tflite"), listOf("") + letters + " ")
    }

    private fun read(models: Models, photo: Bitmap, check: () -> Unit): String {
        val rows = mutableListOf<MutableList<String>>()
        val upright = photo.height >= photo.width
        for (stretch in stretches(max(photo.width, photo.height), min(photo.width, photo.height))) {
            check()
            val left = if (upright) 0 else stretch.start
            val top = if (upright) stretch.start else 0
            val width = if (upright) photo.width else stretch.end - stretch.start
            val height = if (upright) stretch.end - stretch.start else photo.height
            var row = -1f
            for (line in lines(models, photo, left, top, width, height).take(MAX_LINES)) {
                val along = (0..3).map { line[it * 2 + if (upright) 1 else 0] }.average().toFloat()
                if (!stretch.owns(along)) continue
                check()
                val text = readLine(models, photo, line) ?: continue
                if (line[8] != row) rows += mutableListOf<String>()
                row = line[8]
                rows.last() += text
            }
        }
        return rows.joinToString("\n") { it.joinToString(" ") }
    }

    /** Lines in this part of the photo as `NativeCore.textLines` gives them, but in pixels of the photo. */
    private fun lines(models: Models, photo: Bitmap, left: Int, top: Int, width: Int, height: Int): List<FloatArray> {
        val scale = min(1f, SIDE / max(width, height).toFloat())
        val columns = (width * scale).roundToInt().coerceIn(1, SIDE)
        val rows = (height * scale).roundToInt().coerceIn(1, SIDE)
        // Twice as large at first: shrinking in one go would lose thin letters.
        val large = Bitmap.createBitmap(columns * 2, rows * 2, Bitmap.Config.ARGB_8888)
        Canvas(large).drawBitmap(
            photo,
            Matrix().apply {
                setTranslate(-left.toFloat(), -top.toFloat())
                postScale(columns * 2f / width, rows * 2f / height)
            },
            paint,
        )
        val pixels = IntArray(large.width * large.height)
        large.getPixels(pixels, 0, large.width, 0, 0, large.width, large.height)
        large.recycle()
        val small = shrink(pixels, columns * 2, 2)
        // What the photo does not cover stays zero.
        val input = FloatArray(SIDE * SIDE * 3)
        for (y in 0 until rows) for (x in 0 until columns) for (i in 0..2) {
            input[(y * SIDE + x) * 3 + i] = (small[(y * columns + x) * 3 + i] / 255 - MEAN[i]) / SPREAD[i]
        }
        val map = run(models.detector, input, SIDE * SIDE)
        val found = NativeCore.textLines(map, SIDE, SIDE) ?: return emptyList()
        return List(found.size / 9) { n ->
            FloatArray(9) { i ->
                val value = found[n * 9 + i]
                if (i == 8) value else if (i % 2 == 0) value * width / columns + left else value * height / rows + top
            }
        }
    }

    private fun readLine(models: Models, photo: Bitmap, line: FloatArray): String? {
        fun side(a: Int, b: Int) = hypot(line[a * 2] - line[b * 2], line[a * 2 + 1] - line[b * 2 + 1])
        var width = max(side(0, 1), side(3, 2))
        var height = max(side(0, 3), side(1, 2))
        var corners = line.copyOf(8)
        if (height > width * 1.5f) {
            // Text that runs upwards: its first corner is the one at the top right.
            corners = floatArrayOf(line[2], line[3], line[4], line[5], line[6], line[7], line[0], line[1])
            width = height.also { height = width }
        }
        if (height < 4) return null
        val columns = (width * HEIGHT / height).roundToInt().coerceIn(8, HEIGHT * 120)
        val fine = (height / HEIGHT).roundToInt().coerceIn(1, 4).let { if (columns * it > 16_000) 1 else it }
        val w = columns.toFloat() * fine
        val h = HEIGHT.toFloat() * fine
        val matrix = Matrix()
        if (!matrix.setPolyToPoly(corners, 0, floatArrayOf(0f, 0f, w, 0f, w, h, 0f, h), 0, 4)) return null
        val large = Bitmap.createBitmap(columns * fine, HEIGHT * fine, Bitmap.Config.ARGB_8888)
        Canvas(large).drawBitmap(photo, matrix, paint)
        val pixels = IntArray(large.width * large.height)
        large.getPixels(pixels, 0, large.width, 0, 0, large.width, large.height)
        large.recycle()
        val colors = shrink(pixels, columns * fine, fine)

        val pieces = mutableListOf<Pair<String, Float>>()
        var from = 0
        for (end in lineCuts(ink(colors, columns), READ_WIDTH)) {
            val input = FloatArray(READ_WIDTH * HEIGHT * 3)
            for (y in 0 until HEIGHT) for (x in from until end) for (i in 0..2) {
                input[(y * READ_WIDTH + x - from) * 3 + i] = colors[(y * columns + x) * 3 + i] / 127.5f - 1
            }
            spell(run(models.reader, input, STEPS * models.letters.size), STEPS, models.letters)?.let { pieces += it }
            from = end
        }
        val letters = pieces.sumOf { it.first.length }
        if (letters == 0 || pieces.sumOf { it.first.length * it.second.toDouble() } / letters < SURE) return null
        return pieces.joinToString(" ") { it.first.trim() }.trim().ifEmpty { null }
    }

    /** How much the brightness varies within every column. */
    private fun ink(colors: FloatArray, columns: Int) = FloatArray(columns) { x ->
        var sum = 0f
        var squares = 0f
        val rows = HEIGHT / 8 until HEIGHT - HEIGHT / 8
        for (y in rows) {
            val at = (y * columns + x) * 3
            val light = (colors[at] + colors[at + 1] + colors[at + 2]) / 3
            sum += light
            squares += light * light
        }
        val mean = sum / rows.count()
        squares / rows.count() - mean * mean
    }

    /** Means of [fine] x [fine] pixels as blue, green and red: the order both models were trained with. */
    private fun shrink(pixels: IntArray, width: Int, fine: Int): FloatArray {
        val columns = width / fine
        val out = FloatArray(columns * (pixels.size / width / fine) * 3)
        for (at in pixels.indices) {
            val to = (at / width / fine * columns + at % width / fine) * 3
            for (i in 0..2) out[to + i] += (pixels[at] ushr (8 * i) and 255).toFloat()
        }
        val count = (fine * fine).toFloat()
        for (i in out.indices) out[i] /= count
        return out
    }

    private fun run(model: Interpreter, input: FloatArray, size: Int): FloatArray {
        val from = ByteBuffer.allocateDirect(input.size * 4).order(ByteOrder.nativeOrder())
        from.asFloatBuffer().put(input)
        val to = ByteBuffer.allocateDirect(size * 4).order(ByteOrder.nativeOrder())
        model.run(from, to)
        to.rewind()
        return FloatArray(size).also { to.asFloatBuffer().get(it) }
    }

    private companion object {
        /** The detector sees a square, the reader a strip. */
        const val SIDE = 960
        const val HEIGHT = 48
        const val READ_WIDTH = 640
        const val STEPS = 80
        /** Large enough for small print, small enough for the memory. */
        const val MAX_PX = 3200
        const val MAX_LINES = 400
        const val SURE = 0.5
        val MEAN = floatArrayOf(0.485f, 0.456f, 0.406f)
        val SPREAD = floatArrayOf(0.229f, 0.224f, 0.225f)
    }
}
