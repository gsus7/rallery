package com.winegrower.rallery.core

import android.graphics.BitmapFactory
import kotlin.math.abs
import kotlin.math.max

/** A small fingerprint of a photo; `rust/src/similar.rs` compares them. */
data class PhotoLook(val hash: String, val tones: String, val sharp: Float)

private const val SIDE = 16
private const val FIELDS = 4

/** Reads a small version of the file; null if it is not a readable picture. */
fun readPhotoLook(path: String): PhotoLook? = runCatching {
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(path, options)
    val longest = max(options.outWidth, options.outHeight)
    options.inJustDecodeBounds = false
    options.inSampleSize = 1
    while (longest / (options.inSampleSize * 2) >= 512) options.inSampleSize *= 2
    val bitmap = BitmapFactory.decodeFile(path, options) ?: return null
    val pixels = IntArray(bitmap.width * bitmap.height)
    bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
    photoLook(pixels, bitmap.width, bitmap.height).also { bitmap.recycle() }
}.getOrNull()

fun photoLook(pixels: IntArray, width: Int, height: Int): PhotoLook? {
    if (width <= SIDE || height < SIDE) return null
    fun channel(pixel: Int, i: Int) = pixel ushr (16 - 8 * i) and 255
    val light = IntArray(pixels.size) { (channel(pixels[it], 0) * 77 + channel(pixels[it], 1) * 150 + channel(pixels[it], 2) * 29) shr 8 }

    /** Mean values of [columns] x [rows] equal fields. */
    fun means(columns: Int, rows: Int, value: (Int) -> Int): FloatArray {
        val sums = LongArray(columns * rows)
        val counts = IntArray(columns * rows)
        for (y in 0 until height) for (x in 0 until width) {
            val field = y * rows / height * columns + x * columns / width
            sums[field] += value(y * width + x).toLong()
            counts[field]++
        }
        return FloatArray(sums.size) { sums[it] / counts[it].toFloat() }
    }

    val cells = means(SIDE + 1, SIDE) { light[it] }
    val hash = buildString {
        for (y in 0 until SIDE) for (nibble in 0 until SIDE / 4) {
            var bits = 0
            for (x in nibble * 4 until nibble * 4 + 4) {
                val at = y * (SIDE + 1) + x
                // The step keeps the noise of flat areas out.
                bits = bits * 2 + if (cells[at + 1] - cells[at] > 1.5f) 1 else 0
            }
            append(bits.toString(16))
        }
    }
    val colors = List(3) { i -> means(FIELDS, FIELDS) { channel(pixels[it], i) } }
    val tones = buildString {
        for (field in 0 until FIELDS * FIELDS) for (color in colors) append((color[field].toInt() + 256).toString(16).takeLast(2))
    }
    // Blur weakens fine detail: count how strongly pixels differ from the mean of their neighbours.
    var detail = 0L
    for (y in 1 until height - 1) for (x in 1 until width - 1) {
        val at = y * width + x
        val difference = abs(4 * light[at] - light[at - 1] - light[at + 1] - light[at - width] - light[at + width])
        detail += difference.toLong() * difference
    }
    return PhotoLook(hash, tones, detail / ((width - 2) * (height - 2)).toFloat())
}
