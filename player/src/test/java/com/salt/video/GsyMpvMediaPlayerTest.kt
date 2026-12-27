package com.salt.video

import androidx.media3.common.text.Cue
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import tv.danmaku.ijk.media.player.IMediaPlayer
import tv.danmaku.ijk.media.player.misc.ITrackInfo

class GsyMpvMediaPlayerTest {
    private val received = mutableListOf<String>()
    private val events = object : PlaybackEvents {
        override fun ready(duration: Long, position: Long) { received += "ready $duration $position" }
        override fun buffering() { received += "buffering" }
        override fun ended() { received += "ended" }
        override fun failed(message: String, videoDecoder: Boolean) { received += "error $videoDecoder" }
        override fun rendered() { received += "rendered" }
        override fun videoSize(width: Int, height: Int, aspect: Float) { received += "size $width $height" }
        override fun tracks(tracks: List<Track>) = Unit
        override fun cues(cues: List<Cue>) = Unit
        override fun info(info: String, hdr: Boolean) = Unit
    }
    private val request = PlaybackRequest(Clip("test", "test"), "test", 45, 1.0, true, true, null, null)
    private val player = GsyMpvMediaPlayer(events, request) { error("No native decoder in a JVM test") }

    @Test fun cancelledWaitDoesNotLosePendingNativeClose() = runBlocking {
        var drains = 0
        lateinit var barrier: DecoderReleaseBarrier
        barrier = DecoderReleaseBarrier {
            drains++
            if (drains == 1) awaitCancellation()
            if (drains == 2) barrier.markPending()
        }
        barrier.awaitIdle()
        assertEquals(0, drains)
        barrier.markPending()
        val opening = launch(start = CoroutineStart.UNDISPATCHED) { barrier.awaitIdle() }
        opening.cancelAndJoin()
        barrier.awaitIdle()
        barrier.awaitIdle()
        assertEquals(3, drains)
    }

    @Test fun gsyListenersDeliverStateAndStopAfterRelease() {
        val gsy: IMediaPlayer = player
        player.callbacks.ready(1000, 45)
        player.callbacks.videoSize(320, 180, 16f / 9)
        player.callbacks.rendered()
        player.callbacks.buffering()
        player.callbacks.ready(1000, 45)
        player.callbacks.ended()
        assertEquals(320, gsy.videoWidth)
        assertEquals(1000L, gsy.duration)
        gsy.release()
        player.callbacks.rendered()
        assertEquals(listOf("ready 1000 45", "size 320 180", "rendered", "buffering", "ready 1000 45", "ended"), received)
    }

    @Test fun gsyErrorsPreserveDecoderClassification() {
        player.callbacks.failed("network", false)
        player.callbacks.failed("decoder", true)
        assertEquals(listOf("error false", "error true"), received)
    }

    @Test fun gsyTracksDisambiguateOverlappingMpvIds() {
        player.callbacks.tracks(listOf(Track(1, "audio", "英语", true), Track(1, "sub", "中文", true)))
        val tracks = player.trackInfo
        assertEquals(ITrackInfo.MEDIA_TRACK_TYPE_AUDIO, tracks[0].trackType)
        assertEquals(ITrackInfo.MEDIA_TRACK_TYPE_SUBTITLE, tracks[1].trackType)
        assertEquals("中文", tracks[1].infoInline)
    }
}
