package com.salt.video

import org.junit.Assert.*
import org.junit.Test

class ControlGlassTest {
    @Test fun keepsFlatColorsAndClampsEvenTinyFrames() {
        for (w in listOf(1, 2, 96)) for (h in listOf(1, 3, 54)) {
            val original = IntArray(w*h) { 0xfff9cd15.toInt() }
            val image = original.copyOf()
            softenFrame(image, IntArray(w*h), w, h)
            assertArrayEquals(original, image)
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
