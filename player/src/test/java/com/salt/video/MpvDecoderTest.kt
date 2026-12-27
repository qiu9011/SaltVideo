package com.salt.video

import androidx.media3.common.MimeTypes
import org.junit.Assert.*
import org.junit.Test

class MpvDecoderTest {
    @Test fun dolbyMetadataSurvivesMissingTransferOnCopyPath() {
        for (gamma in listOf(null, "pq", "hlg", "bt.1886"))
            assertEquals(DynamicRange.DOLBY, mpvInputRange(true, gamma))
        assertEquals(DynamicRange.HLG, mpvInputRange(false, "arib-std-b67"))
        assertEquals(DynamicRange.PQ, mpvInputRange(false, "st2084"))
        assertEquals(DynamicRange.SDR, mpvInputRange(false, "bt.1886"))
    }

    @Test fun boundedThreadBudget() {
        for (cores in 1..256) {
            val normal = mpvThreads(cores, false)
            val hot = mpvThreads(cores, true)
            assertTrue(normal in 1..minOf(cores, 6))
            assertTrue(hot in 1..minOf(normal, 3))
        }
    }

    @Test fun timestampsAreFiniteMonotonicAndRoundedToMillis() {
        listOf(null, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, -1.0)
            .forEach { assertNull(mpvTime(it)) }
        for (ms in 0L..86_400_000L step 12347) {
            assertEquals(ms, mpvTime(ms / 1000.0))
            assertEquals(ms + 1, mpvTime((ms + .7) / 1000.0))
        }
    }

    @Test fun directPlaneRefusesSoftwareFramesButAllowsAudioOnly() {
        for (hw in listOf(null, "no", "mediacodec-copy", "mediacodec")) {
            assertEquals(hw != "mediacodec", mpvNeedsGpu(true, hw, true))
            assertFalse(mpvNeedsGpu(false, hw, true))
            assertFalse(mpvNeedsGpu(true, hw, false))
        }
    }

    @Test fun mediaMetadataHasConsistentMimeTypes() {
        assertEquals(MimeTypes.TEXT_SSA, mpvMime("sub", "ass"))
        assertEquals(MimeTypes.APPLICATION_SUBRIP, mpvMime("sub", "subrip"))
        assertEquals(MimeTypes.AUDIO_E_AC3, mpvMime("audio", "eac3"))
        assertEquals("video/ffv1", mpvMime("video", "ffv1"))
        listOf("x/y", "a".repeat(33), "", "video test").forEach {
            assertNull(mpvMime("video", it))
        }
    }
}
