package com.salt.video

import org.junit.Assert.*
import org.junit.Test

class SessionRegressionTest {
    @Test fun secondSwitchBeforeTrackAcknowledgementRetainsChoice() {
        val choices = StreamChoices()
        choices.observe(listOf(Track(1,"audio","中",false), Track(2,"audio","英",true),
            Track(3,"sub","中",false)))
        val defaults = listOf(Track(4,"audio","中",true), Track(5,"audio","英",false), Track(6,"sub","中",true))
        repeat(2) {
            val calls = mutableListOf<Pair<String, Int>>()
            choices.reconcile(choices.restore(false), defaults) { k, id -> calls.add(k to id) }
            assertEquals(listOf("audio" to 5, "sub" to -1), calls)
        }
    }

    @Test fun queueNeverReopensLastItemOnInvalidStep() {
        var count = 0
        var current = Now(listOf(Clip("a","a"), Clip("b","b")))
        val queue = PlaybackQueue({current}) { item, _ -> current = item; count++ }
        queue.step(-1)
        queue.step(1)
        queue.step(1)
        queue.open(current.queue, 3, 0L)
        assertEquals("b", current.clip?.uri)
        assertEquals(1, count)
    }

    @Test fun retiredAndTerminalCallbacksCannotReplaceNewerMedia() {
        val attempts = PlaybackAttempts()
        val first = attempts.begin()
        assertTrue(first.finish())
        assertFalse(first.finish())
        assertFalse(first.active)
        assertTrue(first.current)
        repeat(1000) {
            val next = attempts.begin()
            assertTrue(next.active)
            assertFalse(first.current)
            attempts.invalidate()
            assertFalse(next.active)
            assertFalse(next.finish())
        }
    }

    @Test fun cacheSeparatesStreamsAndEvictsFailuresAndOldDevices() {
        var probes = 0
        val cache = DecoderCache(3)
        val key = DecoderKey("phone", "hevc", "main", 8, 1920, 1080, 24.0)
        for (variant in listOf(key.copy(device="new"), key.copy(codec="h264"),
            key.copy(profile="main10"), key.copy(bits=10), key.copy(width=3840),
            key.copy(height=2160), key.copy(fps=23.976))) {
            assertTrue(cache.supports(variant) { probes++; true }!!)
            assertTrue(cache.supports(variant) { error("duplicate probe") }!!)
        }
        assertEquals(7, probes)
        assertNull(cache.supports(key) { null })
        assertFalse(cache.supports(key) { false }!!)
        cache.invalidate(key)
        assertTrue(cache.supports(key) { true }!!)
        repeat(3) { i -> cache.supports(key.copy(width=i+1)) { true } }
        assertFalse(cache.supports(key) { false }!!)
    }

    @Test fun metadataIsConservativeAndVideoPlanesFollowActualRoute() {
        assertEquals(10, streamDepth("Main 10", null))
        assertEquals(10, streamDepth("High 10", "yuv420p10le"))
        assertEquals(12, streamDepth(null, "yuv444p12be"))
        assertEquals(0, streamDepth(null, "mediacodec"))
        assertEquals(8, streamDepth(null, "yuv420p"))
        assertFalse(PlaybackRoute.MPV_HARDWARE.directPlane(true))
        assertTrue(PlaybackRoute.MPV_HARDWARE.directPlane(false))
        assertFalse(PlaybackRoute.MPV_SOFTWARE.directPlane(false))
        assertFalse(PlaybackRoute.EXO2.directPlane(false))
    }

    @Test fun invalidQueueIndicesCannotWrapBackToValidSlots() {
        for (count in 0..32) for (index in -2..count+1) for (delta in listOf(-1,1,Int.MIN_VALUE,Int.MAX_VALUE)) {
            val target = index.toLong() + delta
            val expected = target.takeIf { index in 0 until count && it >= 0 && it < count }?.toInt()
            assertEquals(expected, nextQueueIndex(index, count, delta))
        }
    }

    @Test fun disabledSubtitlesSurvivePartialTrackReportsAndSecondFallback() {
        val choices = StreamChoices()
        choices.observe(listOf(Track(2,"sub","外挂",false,true), Track(5,"audio","中文",true)))
        choices.observe(listOf(Track(1,"audio","中文",true)))
        val restore = choices.restore(false)
        val calls = mutableListOf<Pair<String, Int>>()
        restore.apply(listOf(Track(2,"sub","外挂",true,true))) { k,id -> calls.add(k to id) }
        assertEquals(listOf("sub" to -1), calls)
    }
}
