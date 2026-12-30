package com.winegrower.rallery.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sin
import kotlin.random.Random

class PhotoLookTest {
    /** Waves in [size] x [size] pixels, with noise of up to [noise] steps. */
    private fun picture(size: Int, noise: Int = 0, random: Random = Random(1)) = IntArray(size * size) {
        val (x, y) = it % size / size.toDouble() to it / size / size.toDouble()
        val light = (127 + 90 * sin(x * 23 + y * 9) * sin(y * 17)).toInt() + random.nextInt(-noise, noise + 1)
        val value = light.coerceIn(0, 255)
        (255 shl 24) or (value shl 16) or (value shl 8) or value
    }

    private fun different(a: PhotoLook, b: PhotoLook) =
        a.hash.zip(b.hash).sumOf { (x, y) -> Integer.bitCount(x.digitToInt(16) xor y.digitToInt(16)) }

    @Test
    fun smallerNoisyCopyLooksTheSame() {
        val large = photoLook(picture(640), 640, 640)!!
        assertEquals(64, large.hash.length)
        assertEquals(96, large.tones.length)
        assertTrue(different(large, photoLook(picture(400, noise = 6), 400, 400)!!) <= 12)
        val turned = picture(640).let { pixels -> IntArray(pixels.size) { pixels[it % 640 * 640 + it / 640] } }
        assertTrue(different(large, photoLook(turned, 640, 640)!!) > 72)
    }

    @Test
    fun blurredPhotoIsLessSharp() {
        val sharp = picture(300, noise = 10)
        val blurred = IntArray(sharp.size) { at ->
            val mean = (0..4).sumOf { sharp[(at + it).coerceAtMost(sharp.lastIndex)] and 255 } / 5
            mean * 0x10101
        }
        assertTrue(photoLook(sharp, 300, 300)!!.sharp > 4 * photoLook(blurred, 300, 300)!!.sharp)
    }

    @Test
    fun tinyPicturesAreSkipped() = assertNull(photoLook(IntArray(100), 10, 10))
}
