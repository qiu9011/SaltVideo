package com.salt.video

import android.content.pm.ActivityInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlayerGesturesTest {
    @Test fun calibratesOnlyConsistentManualReadings() {
        assertEquals(3093f / 4095, initialWindowLevel(.935f, 3093, true), .001f)
        assertEquals(windowLevel(.935f), initialWindowLevel(.935f, 3093, false), .001f)
        assertEquals(windowLevel(.935f), initialWindowLevel(.935f, 90000, true), .001f)
        assertEquals(windowLevel(.3f), initialWindowLevel(.3f, 3093, true), .001f)
    }

    @Test fun convertsSliderToWindowLevel() {
        assertEquals(.01f, windowLevel(0f), .001f)
        assertEquals(1f/12, windowLevel(.5f), .001f)
        assertEquals(.76f, windowLevel(.95f), .01f)
        assertEquals(1f, windowLevel(1f), .001f)
    }

    @Test fun avoidsMaximumBrightnessOnUnknownScales() {
        assertEquals(.5f, legacyBrightness(3093), .001f)
        assertEquals(1f, legacyBrightness(255), .001f)
        assertEquals(0f, legacyBrightness(0), .001f)
    }

    @Test
    fun waitsForRealVideoDimensionsAndIgnoresInvalidRatios() {
        assertNull(videoOrientation(0, 0, 16f/9))
        assertNull(videoOrientation(1280, 0, 16f/9))
        assertNull(videoOrientation(0, 720, 16f/9))
        assertNull(videoOrientation(1080, 1080, 1f))
        assertNull(videoOrientation(720, 1280, Float.NaN))
        assertNull(videoOrientation(720, 1280, Float.POSITIVE_INFINITY))
        assertNull(videoOrientation(720, 1280, -1f))
    }

    @Test
    fun usesDisplayAspectIncludingNonSquarePixels() {
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE, videoOrientation(1920, 1080, 16f/9))
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT, videoOrientation(1080, 1920, 9f/16))
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE, videoOrientation(544, 576, 4f/3))
    }

    @Test
    fun scrubbingIsRelativeToTouchDownAndBoundedByDuration() {
        assertEquals(0L, scrubPosition(3000, 0, .5f))
        assertEquals(0L, scrubPosition(3000, 60_000, -.5f))
        assertEquals(33_000L, scrubPosition(3000, 60_000, .5f))
        assertEquals(60_000L, scrubPosition(55_000, 60_000, .5f))
        assertEquals(590_000L, scrubPosition(500_000, 3_600_000, .5f))
        assertEquals(320_000L, scrubPosition(500_000, 3_600_000, -2f))
    }
}
