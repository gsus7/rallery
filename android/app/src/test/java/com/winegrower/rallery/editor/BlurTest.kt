package com.winegrower.rallery.editor

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BlurTest {
    private val black = 0xFF000000.toInt()
    private val white = 0xFFFFFFFF.toInt()
    private val grey = 0xFF808080.toInt()

    @Test
    fun mosaicAveragesCells() {
        val pixels = intArrayOf(black, white, white, white, black, white, white, white)
        assertArrayEquals(intArrayOf(grey, white), mosaic(pixels, 4, 2, 2, 1))
    }

    @Test
    fun blurSpreadsAndLeavesNothingSharp() {
        val pixels = IntArray(40 * 40) { if (it % 40 < 20) black else white }
        smooth(pixels, 40, 40, 6)
        val row = pixels.slice(0 until 40).map { it and 255 }
        assertTrue(row.zipWithNext().all { (a, b) -> b - a in 0..20 })
        assertEquals(127.0, (row[19] + row[20]) / 2.0, 2.0)
    }

    @Test
    fun placesOutsideThePhotoDoNotDarkenIt() {
        val pixels = IntArray(20 * 20) { if (it % 20 < 10) 0 else white }
        smooth(pixels, 20, 20, 3)
        assertTrue(pixels.all { it == 0 || it == white })
        assertEquals(white, pixels[10])
    }

    @Test
    fun groupNamesAreSafeFolders() {
        assertEquals("Коты и собаки", groupFolder(" Коты и собаки "))
        assertEquals("а б", groupFolder("../а/б").trim())
        for (bad in listOf("", "  ", "..", "/")) assertThrows(IllegalArgumentException::class.java) { groupFolder(bad) }
    }
}
