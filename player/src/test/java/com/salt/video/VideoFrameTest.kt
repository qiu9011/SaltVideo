package com.salt.video

import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class VideoFrameTest {
    @Test fun onlyCaptureAnAvailableVideoEvenWhenPaused() {
        val paused = Now(rendered = true, videoWidth = 1080, videoHeight = 1920)
        assertTrue(paused.hasFrame())
        assertTrue(paused.copy(playing = true).hasFrame())
        assertFalse(paused.copy(rendered = false).hasFrame())
        assertFalse(paused.copy(loading = true).hasFrame())
        assertFalse(paused.copy(error = "加载失败").hasFrame())
        assertFalse(paused.copy(videoWidth = 0).hasFrame())
        assertFalse(paused.copy(videoHeight = 0).hasFrame())
    }

    @Test fun boundFullSizeFramesWithoutIntegerOverflow() {
        val budget = 3840L * 2160 * 4
        assertTrue(frameFits(3840, 2160, budget))
        assertTrue(frameFits(2160, 3840, budget))
        assertFalse(frameFits(3840, 2160, budget - 1))
        assertFalse(frameFits(Int.MAX_VALUE, Int.MAX_VALUE, Long.MAX_VALUE))
        assertFalse(frameFits(-1, 1, budget))
        assertFalse(frameFits(1080, 0, budget))
    }

    @Test fun publishOnlyAfterCompleteWrite() {
        val log = mutableListOf<String>()
        publishFrame({ log.add("write") }, { log.add("publish") }, { fail("discarded a valid image") })
        assertEquals(listOf("write", "publish"), log)
    }

    @Test fun failedWriteOrPublishDiscardsThePendingImageOnce() {
        for (failure in listOf("write", "close", "publish", "permission")) {
            var discarded = 0
            var published = false
            val error = runCatching {
                publishFrame({
                    if (failure == "close") throw IOException()
                    failure != "write"
                }, {
                    published = true
                    if (failure == "permission") throw SecurityException()
                    false
                }, { discarded++ })
            }.exceptionOrNull()
            assertTrue(error is IOException || error is SecurityException)
            assertEquals(failure == "publish" || failure == "permission", published)
            assertEquals(1, discarded)
        }
    }
}
