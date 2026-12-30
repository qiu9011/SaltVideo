@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.salt.video

import androidx.media3.common.C
import androidx.media3.exoplayer.RendererCapabilities as Caps
import org.junit.Assert.*
import org.junit.Test

class LocalAacTest {
    private val local = "content://media/external_primary/video/media/42"
    private val software = Caps.create(C.FORMAT_HANDLED)

    @Test fun keepHardwareDirectOutputAndUnsupportedFormats() {
        val selection = LocalAacSelection()
        val hardware = software or Caps.HARDWARE_ACCELERATION_SUPPORTED
        val unsupported = Caps.create(C.FORMAT_UNSUPPORTED_SUBTYPE)
        assertFalse(selection.preferFfmpeg(hardware, false) { error("hardware") })
        assertFalse(selection.preferFfmpeg(software, true) { error("passthrough") })
        assertFalse(selection.preferFfmpeg(unsupported, false) { error("no platform fallback") })
        assertFalse(selection.preferFfmpeg(software, false) { unsupported })
        assertTrue(selection.preferFfmpeg(software, false) { software })
    }

    @Test fun retryOnceAndOnlyForTheFailedAudioRenderer() {
        val selection = LocalAacSelection()
        assertFalse(selection.retry(null))
        assertFalse(selection.retry("MediaCodecVideoRenderer"))
        assertTrue(selection.preferFfmpeg(software, false) { software })
        assertTrue(selection.retry("FfmpegAudioRenderer"))
        assertFalse(selection.preferFfmpeg(software, false) { error("retry") })
        assertFalse(selection.retry("FfmpegAudioRenderer"))
        assertTrue(LocalAacSelection().preferFfmpeg(software, false) { software })
    }

    @Test fun onlyLocalMediaStoreMp4() {
        assertTrue(localMp4(local, "clip.MP4"))
        assertTrue(localMp4("content://media/external/video/media/2", "clip.mp4"))
        assertFalse(localMp4(local, "clip.mkv"))
        assertFalse(localMp4(local, "clip.m4a"))
        for (uri in listOf("remote://video", "https://example.org/clip.mp4",
            "content://docs/video/media/42", "content://media/external/audio/media/42")) {
            assertFalse(localMp4(uri, "clip.mp4"))
        }
    }

    @Test fun onlyClearStereoLcWithKnownSampleRate() {
        fun supported(mime: String? = "audio/mp4a-latm", codec: String? = "mp4a.40.2",
            channels: Int = 2, rate: Int = 44100, encrypted: Boolean = false) =
            stereoAacLc(mime, codec, channels, rate, encrypted)
        assertTrue(supported())
        assertTrue(supported(rate = 48000))
        assertFalse(supported(encrypted = true))
        for (mime in listOf(null, "audio/opus", "audio/ac3", "video/avc")) assertFalse(supported(mime = mime))
        for (codec in listOf(null, "mp4a.40.5", "mp4a.40.29", "mp4a.40.42")) assertFalse(supported(codec = codec))
        for (channels in listOf(-1, 1, 6, 8)) assertFalse(supported(channels = channels))
        for (rate in listOf(-1, 24000, 32000, 96000)) assertFalse(supported(rate = rate))
    }
}
