package com.salt.video

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.junit.Assert.*
import org.junit.Test

class PlaybackPolicyTest {
    @Test fun backendReloadRetainsQueueIntentAndClearsStaleFrames() {
        val scope = CoroutineScope(Dispatchers.Unconfined)
        try {
            var invalidations = 0
            val playback = PlaybackState(scope, { 0L }) { invalidations++ }
            val queue = listOf(Clip("one", "first"), Clip("two", "second", duration = 10000))
            val previous = Now(queue, 1, playing = false, speed = 1.5, rendered = true, hdr = true,
                info = "old", tracks = listOf(Track(1, "audio", "中文", true)))
            playback.begin(previous, 4500, "字幕.srt", "mpv")
            val current = playback.snapshots.value
            assertEquals(queue[1], current.clip)
            assertEquals(10000L, current.duration)
            assertEquals(4500L, current.position)
            assertEquals(1.5, current.speed, 0.0)
            assertEquals("字幕.srt", current.externalSubtitle)
            assertEquals("mpv", current.playbackRoute)
            assertEquals(1, invalidations)
            assertTrue(current.loading)
            assertFalse(current.playing || current.rendered || current.hdr)
            assertTrue(current.info.isEmpty() && current.tracks.isEmpty())
        } finally {
            scope.cancel()
        }
    }

    @Test fun defaultsToGsyAndOnlyRetriesOnce() {
        assertEquals(PlaybackRoute.EXO2, PlaybackRoute.initial(false, true))
        assertEquals(PlaybackRoute.EXO2, PlaybackRoute.initial(false, false))
        assertEquals(PlaybackRoute.MPV_HARDWARE, PlaybackRoute.initial(true, true))
        assertEquals(PlaybackRoute.MPV_SOFTWARE, PlaybackRoute.initial(true, false))
        for (route in listOf(PlaybackRoute.EXO2, PlaybackRoute.MPV_HARDWARE)) {
            assertNull(route.retry(videoFailure = false, fallback = true))
            assertNull(route.retry(videoFailure = true, fallback = false))
            val retry = route.retry(videoFailure = true, fallback = true)
            assertEquals(PlaybackRoute.MPV_SOFTWARE, retry)
            assertNull(retry?.retry(videoFailure = true, fallback = true))
        }
    }

    @Test fun detectOmittedVideoOnlyForVideoContainers() {
        assertTrue(videoContainer("test.MKV"))
        assertFalse(videoContainer("live.m3u8"))
        assertFalse(videoContainer("audio.m4a"))
        assertFalse(videoContainer("unknown"))
    }

    @Test fun queueStopsAtBothEnds() {
        assertNull(nextQueueIndex(0, 0, 1))
        assertNull(nextQueueIndex(0, 2, -1))
        assertEquals(1, nextQueueIndex(0, 2, 1))
        assertEquals(0, nextQueueIndex(1, 2, -1))
        assertNull(nextQueueIndex(1, 2, 1))
    }

    @Test fun backendSwitchRestoresAudioByLabelAndKeepsSubtitlesOff() {
        val old = listOf(Track(0, "audio", "中文", true), Track(1, "sub", "英文", false))
        val new = listOf(Track(1, "audio", "英语", true), Track(2, "audio", "中文", false),
            Track(3, "sub", "英文", true))
        val restore = TrackRestore(old, loadExternal = false, keepSubtitles = true)
        val calls = mutableListOf<Pair<String, Int>>()
        repeat(2) { restore.apply(new) { kind, id -> calls.add(kind to id) } }
        assertEquals(listOf("audio" to 2, "sub" to -1), calls)
    }

    @Test fun externalSubtitleMayAppearAfterEmbeddedTracks() {
        val restore = TrackRestore(emptyList(), loadExternal = true, keepSubtitles = false)
        val embedded = Track(8, "sub", "内嵌", true)
        val external = Track(9, "sub", "外挂", false, true)
        val calls = mutableListOf<Int>()
        restore.apply(listOf(embedded)) { _, id -> calls.add(id) }
        restore.apply(listOf(embedded, external)) { _, id -> calls.add(id) }
        assertEquals(listOf(9), calls)
    }

    @Test fun explicitUserChoiceWinsOverDelayedRestore() {
        val restore = TrackRestore(listOf(Track(1, "audio", "英文", true)), true, false)
        restore.cancel("sub")
        restore.cancel("audio")
        restore.apply(listOf(Track(2, "audio", "英文", false), Track(9, "sub", "外挂", false, true))) {
            _, _ -> fail("Manual selection must not be overwritten")
        }
    }

    @Test fun codecNamesMayDifferButAudioOrderMatches() {
        val restore = TrackRestore(listOf(Track(0, "audio", "AAC", false), Track(1, "audio", "AC3", true)), false, true)
        val calls = mutableListOf<Int>()
        restore.apply(listOf(Track(1, "audio", "aac", true), Track(2, "audio", "ac-3", false))) {
            _, id -> calls.add(id)
        }
        assertEquals(listOf(2), calls)
    }
}
