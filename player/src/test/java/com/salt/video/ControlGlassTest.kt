package com.salt.video

import org.junit.Assert.*
import org.junit.Test

class ControlGlassTest {
    @Test fun samplingBacksOffAndCanRecover() {
        val normal = renderBudget(false, 0, 0, false)
        for (thermal in 0..6) for (lost in 0..25) for (hdr in listOf(true,false)) {
            val budget = renderBudget(false, thermal, lost, hdr)
            assertTrue(budget.interval >= normal.interval)
            assertTrue(budget.edge <= normal.edge)
            if (thermal >= 3) assertFalse(budget.capture)
            if (thermal == 2 || lost >= 3) assertTrue(budget.interval >= 500)
        }
        assertTrue(renderBudget(true, 0, 0, false).interval >= 500)
        assertEquals(normal, renderBudget(false, 0, -100, false))
    }

    @Test fun bottomTickerCannotFlashTheWholeBand() {
        for (height in listOf(36, 54, 96)) {
            val width = 64
            val last = IntArray(width * height) { 0xff000000.toInt() }
            repeat(width) { x ->
                val frame = IntArray(last.size) { 0xff000000.toInt() }
                for (y in height * 9 / 10 until height) frame[y * width + x] = -1
                smoothGlass(frame, last, width, height, x == 0)
                assertTrue(last.all { (it and 255) <= 13 })
            }
        }
    }

    @Test fun keepsFlatColorsAndClampsEvenTinyFrames() {
        for (w in listOf(1, 2, 96)) for (h in listOf(1, 3, 54)) {
            val original = IntArray(w*h) { 0xfff9cd15.toInt() }
            val image = original.copyOf()
            softenFrame(image, IntArray(w*h), w, h)
            assertArrayEquals(original, image)
        }
    }

    @Test fun keepsBlurWithinTwoSamplePixelsOfAnEdge() {
        val width = 19
        val image = IntArray(width * width) { 0xff000000.toInt() }
        image[9 * width + 9] = -1
        softenFrame(image, IntArray(image.size), width, width)
        for (y in 0 until width) for (x in 0 until width) {
            val inside = x in 7..11 && y in 7..11
            assertEquals(if (inside) 0xff0a0a0a.toInt() else 0xff000000.toInt(), image[y * width + x])
        }
    }

    @Test fun blursInTwoDirectionsWithoutChannelLeak() {
        val image = IntArray(121) { 0xff000000.toInt() }
        image[60] = 0xffff0000.toInt()
        softenFrame(image, IntArray(121), 11, 11)
        assertTrue(image.all { it and 0xffff == 0 })
        assertEquals(image[59], image[49])
        assertTrue(image[59] > image[0])
        assertTrue(image[60] < 0xffff0000.toInt())
    }
}
