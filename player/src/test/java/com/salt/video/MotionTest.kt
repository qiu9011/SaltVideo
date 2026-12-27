package com.salt.video

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.roundToInt
import kotlin.random.Random

class MotionTest {
    @Test fun returnsToLibraryOrientationRegardlessOfLastEpisode() {
        for ((home, expected) in listOf(
            Configuration.ORIENTATION_PORTRAIT to ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT,
            Configuration.ORIENTATION_LANDSCAPE to ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE,
        )) {
            assertEquals(expected, returnOrientation(home, windowed = false, external = false))
            assertNull(returnOrientation(home, windowed = true, external = false))
            assertNull(returnOrientation(home, windowed = false, external = true))
        }
        assertNull(returnOrientation(Configuration.ORIENTATION_UNDEFINED, false, false))
    }

    @Test fun draggingAcrossDockKeepsSelectionInBoundsAndMirrorsInRtl() {
        val random = Random(31)
        repeat(5000) {
            val count = random.nextInt(2, 10)
            val width = random.nextInt(100, 2500)
            val x = random.nextFloat() * width * 2 - width / 2f
            val position = dockPosition(x, width, count, false)
            assertTrue(position.roundToInt() in 0 until count)
            assertEquals(count - 1f - position, dockPosition(x, width, count, true), .0001f)
            val i = random.nextInt(count)
            assertEquals(i, dockPosition((i + .5f) * width / count, width, count, false).roundToInt())
        }
        assertEquals(0f, dockPosition(Float.NaN, 100, 4, false), 0f)
        assertEquals(0f, dockPosition(30f, 0, 4, true), 0f)
    }
}
