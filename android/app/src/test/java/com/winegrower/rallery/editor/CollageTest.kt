package com.winegrower.rallery.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.max
import kotlin.math.min

class CollageTest {
    @Test
    fun everyLayoutCoversTheWholeCollageOnce() {
        for (count in CollageLayout.MIN..CollageLayout.MAX) {
            val layouts = CollageLayout.forCount(count)
            assertEquals(layouts.size, layouts.distinct().size)
            for ((cells) in layouts) {
                assertEquals(count, cells.size)
                assertEquals(1.0, cells.sumOf { (it.width * it.height).toDouble() }, 1e-4)
                for (a in cells) for (b in cells) if (a !== b) {
                    val overlap = max(0f, min(a.right, b.right) - max(a.left, b.left)) * max(0f, min(a.bottom, b.bottom) - max(a.top, b.top))
                    assertEquals(0f, overlap, 1e-5f)
                }
            }
        }
    }

    @Test
    fun tallPhotosStandSideBySide() {
        val best = CollageLayout.best(listOf(0.5f, 0.5f), 1f)
        assertEquals(listOf(0f, 0.5f), best.cells.map { it.left })
        assertEquals(listOf(0f, 0.5f), CollageLayout.best(listOf(2f, 2f), 1f).cells.map { it.top })
    }

    @Test
    fun gapsAreEqualInsideAndAlongTheEdge() {
        val collage = Collage(List(4) { Shot("$it", 1, 1) }, layout = CollageLayout.forCount(4)[0], gap = 0.1f, color = 0)
        val frames = collage.frames(200f, 100f)
        assertEquals(10f, frames[0].left, 0.01f)
        assertEquals(10f, frames[1].left - frames[0].right, 0.01f)
        assertEquals(10f, 200 - frames[1].right, 0.01f)
        assertEquals(10f, frames[2].top - frames[0].bottom, 0.01f)
    }

    @Test
    fun pictureAlwaysFillsItsFrame() {
        val frame = Area(10f, 20f, 110f, 220f)
        var framing = Framing()
        // Thrown far to one side, enlarged, thrown back, made smaller again.
        for ((zoom, move) in listOf(1f to 5000f, 3f to 0f, 1f to -9000f, 0.1f to 40f)) {
            framing = framing.moved(400f, 300f, frame, zoom, 50f, 50f, move, move)
            val place = framing.place(400f, 300f, frame)
            assertTrue(place.left <= 10.01f && place.top <= 20.01f && place.right >= 109.99f && place.bottom >= 219.99f)
        }
        assertEquals(1f, framing.zoom, 0f)
    }

    @Test
    fun pictureFollowsTheFinger() {
        val frame = Area(0f, 0f, 100f, 100f)
        val before = Framing(2f).place(200f, 100f, frame)
        val after = Framing(2f).moved(200f, 100f, frame, 1.5f, 30f, 40f, 7f, -5f).place(200f, 100f, frame)
        // The point under the fingers stays under them.
        assertEquals((30 - before.left) / before.width, (37 - after.left) / after.width, 1e-4f)
        assertEquals((40 - before.top) / before.height, (35 - after.top) / after.height, 1e-4f)
    }
}
