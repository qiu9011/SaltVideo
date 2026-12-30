package com.salt.video

import android.media.MediaCodecInfo.CodecProfileLevel as Profile
import com.edde746.mpv.MpvError
import com.edde746.mpv.MpvException
import org.junit.Assert.*
import org.junit.Test

class MpvPolicyTest {
    private val hevc = MpvSource("hevc", "main 10", 10)
    private val avc = MpvSource("h264", "high")
    private fun plan(mode: MpvMode, source: MpvSource, hardware: Boolean? = true, display: Boolean = false, decoder: Boolean = false) =
        mpvPlan(mode, source, hardware, display, decoder)

    @Test fun dolbyKeepsMedia3OnDolbyDisplaysAndUsesOnlyRealBaseLayers() {
        for (profile in listOf(5, 7, 8)) assertEquals(MpvPlan.Native,
            plan(MpvMode.DIRECT, hevc.copy(dolby = profile), display = true))
        for (profile in listOf(7, 8)) assertEquals(MpvPlan.Play("mediacodec", "mediacodec"),
            plan(MpvMode.DIRECT, hevc.copy(dolby = profile), decoder = true))
        val five = hevc.copy(dolby = 5)
        assertEquals(MpvPlan.Native, plan(MpvMode.DIRECT, five, decoder = true))
        assertTrue(plan(MpvMode.DIRECT, five) is MpvPlan.Reject)
        for (mode in listOf(MpvMode.TONE_MAP, MpvMode.SOFTWARE))
            assertEquals(MpvPlan.Play("gpu-next", "no"), plan(mode, five, display = true, decoder = true))
    }

    @Test fun planeNeverTakesWhatItCannotShow() {
        assertEquals(MpvPlan.Play("mediacodec", "mediacodec"), plan(MpvMode.DIRECT, avc, hardware = null))
        assertTrue(plan(MpvMode.DIRECT, avc, hardware = false) is MpvPlan.Reject)
        for (angle in listOf(90, 180, 270)) assertEquals(MpvPlan.Play("gpu", "mediacodec,mediacodec-copy"),
            plan(MpvMode.DIRECT, avc.copy(rotation = angle)))
        assertEquals(MpvPlan.Play("mediacodec", "mediacodec"), plan(MpvMode.DIRECT, avc.copy(rotation = 360)))
        assertEquals(MpvPlan.Play("gpu", "mediacodec-copy"), plan(MpvMode.DIRECT, hevc.copy(rotation = 90)))
        for (mode in MpvMode.entries) assertEquals(MpvPlan.Play("gpu", "no"),
            plan(mode, MpvSource("mjpeg", still = true), hardware = false))
    }

    @Test fun softwareStaysSoftwareAndToneMappingAvoidsBrokenDecoders() {
        assertEquals(MpvPlan.Play("gpu", "no"), plan(MpvMode.SOFTWARE, hevc))
        assertEquals(MpvPlan.Play("gpu", "no"), plan(MpvMode.TONE_MAP, hevc, hardware = false))
        assertEquals(MpvPlan.Play("gpu", "mediacodec-copy"), plan(MpvMode.TONE_MAP, hevc))
        assertFalse(MpvSource("hevc", "main").mayBeHdr)
        for (source in listOf(MpvSource("hevc"), MpvSource("hevc", "rext"), MpvSource("av1", "main"), avc.copy(dolby = 9)))
            assertTrue(source.mayBeHdr)
    }

    @Test fun pqWindowNeedsHdrSourceDisplayAndAGlesOutput() {
        val hdr10 = setOf(DynamicRange.PQ)
        for (range in listOf(DynamicRange.PQ, DynamicRange.HLG)) {
            assertTrue(mpvWantsPq(false, range, hdr10))
            assertFalse(mpvWantsPq(true, range, hdr10))
            for (display in listOf(null, emptySet(), setOf(DynamicRange.HLG))) assertFalse(mpvWantsPq(false, range, display))
        }
        assertFalse(mpvWantsPq(false, DynamicRange.SDR, hdr10))
    }

    @Test fun toneMappingMeasuresPqButNotHlgOrAHotPhone() {
        assertEquals("auto", mpvToneMap(DynamicRange.PQ, false)["hdr-compute-peak"])
        assertEquals("no", mpvToneMap(DynamicRange.HLG, false)["hdr-compute-peak"])
        assertEquals("no", mpvToneMap(DynamicRange.PQ, true)["hdr-compute-peak"])
    }

    @Test fun onlyAv1LosingItsHdrTagsLeavesThePlane() {
        assertTrue(mpvLostHdr(true, "av1", true, "bt.1886"))
        assertFalse(mpvLostHdr(true, "hevc", true, "bt.1886"))
        assertFalse(mpvLostHdr(true, "av1", false, "bt.1886"))
        assertFalse(mpvLostHdr(true, "av1", true, null))
        assertFalse(mpvLostHdr(true, "av1", true, "pq"))
        assertFalse(mpvLostHdr(false, "av1", true, "bt.1886"))
    }

    @Test fun onlyVideoFailuresMayStartSoftwareDecoding() {
        val video = MpvError.entries.filter { mpvFailure(it, direct = true, hasVideo = true, remote = false).video }
        assertEquals(setOf(MpvError.VoInitFailed, MpvError.NothingToPlay), video.toSet())
        assertFalse(mpvFailure(MpvError.NothingToPlay, direct = false, hasVideo = true, remote = false).video)
        assertFalse(mpvFailure(MpvError.NothingToPlay, direct = true, hasVideo = false, remote = false).video)
        assertFalse(mpvFailure(null, direct = true, hasVideo = true, remote = true).video)
        assertTrue(mpvFailure(MpvError.LoadingFailed, true, true, true).message.contains("网络"))
    }

    @Test fun droppedConnectionIsNotTheEndOfTheVideo() {
        assertTrue(mpvEarlyEnd(true, 60_000, 600_000, 1.0))
        assertFalse(mpvEarlyEnd(false, 60_000, 600_000, 1.0))
        assertFalse(mpvEarlyEnd(true, 595_000, 600_000, 1.0))
        assertFalse(mpvEarlyEnd(true, 580_000, 600_000, 4.0))
        assertFalse(mpvEarlyEnd(true, 60_000, 0, 1.0))
    }

    @Test fun authoredSubtitlesKeepTheirMarginsUntilControlsAppear() {
        assertEquals(95, mpvSubtitlePosition("subrip", false))
        for (codec in listOf("ass", "hdmv_pgs_subtitle")) assertEquals(100, mpvSubtitlePosition(codec, false))
        for (codec in listOf(null, "subrip", "ass", "hdmv_pgs_subtitle")) assertEquals(78, mpvSubtitlePosition(codec, true))
    }

    @Test fun singleSeekIsExactAndDragEndsExactlyOnce() {
        val seeks = SeekMerger()
        assertEquals(SeekStep(1000, true), seeks.request(1000, 0))
        assertNull(seeks.landed(300))
        assertTrue(seeks.idle)

        assertEquals(SeekStep(2000, true), seeks.request(2000, 1000))
        for (i in 1..20) assertNull(seeks.request(2000L + i, 1000L + i))
        assertNull(seeks.landed(1100))
        assertTrue(seeks.unsettled)
        assertNull(seeks.settle(1200))
        assertEquals(SeekStep(3000, false), seeks.request(3000, 1210))
        assertNull(seeks.settle(1500))
        assertEquals(SeekStep(3000, true), seeks.landed(1600))
        assertFalse(seeks.idle)
        assertNull(seeks.landed(1700))
        assertTrue(seeks.idle)
        assertNull(seeks.settle(9000))
    }

    @Test fun slowSeekIsNeverRestartedByItsOwnTimer() {
        val seeks = SeekMerger()
        seeks.request(5000, 0)
        for (now in 260L..30_000L step 260) assertNull(seeks.settle(now))
        assertEquals(SeekStep(7000, true), seeks.request(7000, 30_000))
        seeks.clear()
        assertTrue(seeks.idle)
        assertNull(seeks.landed(30_100))
    }

    @Test fun stallNeedsADueFrameAndWaitingPackets() {
        val watch = StallWatch(10_000)
        assertFalse(watch.stuck(500, 0, true) { error("progress needs no cache query") })
        assertFalse(watch.stuck(500, 9_999, true) { 5.0 })
        assertTrue(watch.stuck(500, 10_000, true) { 5.0 })
        assertFalse(watch.stuck(501, 10_001, true) { error("progress needs no cache query") })
        for (now in 11_000L..60_000L step 1000) {
            assertFalse(watch.stuck(501, now, false) { error("paused") })
            assertFalse(watch.stuck(501, now, true) { .1 })
            assertFalse(watch.stuck(501, now, true) { null })
        }
        assertFalse(watch.stuck(501, 61_000, true) { 5.0 })
    }

    @Test fun frameRateIsMeasuredFromProgressNotCopiedFromTheFile() {
        val meter = FrameMeter()
        meter.observe(0, 1000, 0, 60.0)
        assertNull(meter.rate)
        meter.observe(1000, 2000, 0, 60.0)
        assertEquals(60.0, meter.rate!!, .001)
        meter.observe(1500, 3000, 6, 60.0)
        assertEquals(24.0, meter.rate!!, .001)
        meter.observe(1500, 4000, 6, 60.0)
        assertEquals(0.0, meter.rate!!, .001)
        meter.observe(900_000, 5000, 6, 60.0)
        assertNull(meter.rate)
        meter.observe(1000, 6000, 6, 60.0)
        assertNull(meter.rate)
        assertEquals(84.0, meter.frames, .001)
        val snapshot = MpvStats("Surface 直出", 59.94, meter, 1, 2, true)
        meter.observe(2000, 7000, 6, 60.0)
        assertEquals("mpv · Surface 直出 · 片源 59.94 fps · 累计约 84 帧 · 解码丢弃 1 帧 · 迟到 2 帧",
            snapshot.label)
    }

    @Test fun missingTuningOptionIsSkippedButMissingOutputIsFatal() {
        val options = mpvOptions(MpvMode.DIRECT, false, false, 4, false, 1500, 1.0, true)
        val applied = mutableMapOf<String, String>()
        applyMpvOptions(options) { name, value ->
            if (name == "deband") throw MpvException("unknown option")
            applied[name] = value
        }
        assertEquals("mediacodec", applied["vo"])
        assertEquals("1.5", applied["start"])
        assertEquals("scale", applied["sub-ass-override"])
        assertFalse("target-trc" in applied || "cache" in applied)
        assertThrows(MpvException::class.java) {
            applyMpvOptions(options) { name, _ -> if (name == "vo") throw MpvException("no output") }
        }
        assertEquals(options.size, options.map { it.name }.toSet().size)
        val sdr = mpvOptions(MpvMode.SOFTWARE, true, false, 4, true, 0, 1.0, true).associate { it.name to it.value }
        assertEquals("bt.1886", sdr["target-trc"])
        assertEquals("yes", sdr["cache"])
        assertFalse("start" in sdr)
    }

    @Test fun routingPrefersThePendingTrackOverCoverArt() {
        val cover = Triple(0, 1, true)
        val movie = Triple(3, 2, false)
        val angle = Triple(4, 3, false)
        assertEquals(4, mpvVideoIndex(3, listOf(cover, movie, angle)))
        assertEquals(3, mpvVideoIndex(null, listOf(cover, movie, angle)))
        assertEquals(0, mpvVideoIndex(null, listOf(cover)))
        assertNull(mpvVideoIndex(1, emptyList()))
    }

    @Test fun vendorDataOnlyRulesOutProfileAndSize() {
        val good = DecoderOffer("c2.good", profile = true, size = true, rate = true, points = true, level = true)
        assertEquals(HardwareSupport(true, "c2.good"), hardwareSupport(listOf(good)))
        assertEquals(false, hardwareSupport(emptyList()).usable)
        for (bad in listOf(good.copy(profile = false), good.copy(size = false)))
            assertEquals(false, hardwareSupport(listOf(bad)).usable)
        for (doubt in listOf(good.copy(rate = false, points = null), good.copy(points = false), good.copy(level = false),
            good.copy(profile = null), DecoderOffer("c2.good", null, null, null)))
            assertEquals(HardwareSupport(null, "c2.good"), hardwareSupport(listOf(doubt)))
        assertEquals("c2.good", hardwareSupport(listOf(good.copy(name = "c2.doubt", points = false), good)).decoder)
        assertEquals(true, hardwareSupport(listOf(good.copy(rate = false))).usable)
    }

    @Test fun failuresAccumulateExpireAndClear() {
        val key = DecoderKey("phone", "hevc", "main 10", 10, 3840, 2160, 60.0)
        val failures = DecoderFailures(ttl = 1000, capacity = 2)
        assertFalse(failures.blocks(key, true, 0))
        failures.record(key, 0)
        assertFalse(failures.blocks(key, true, 1))
        assertTrue(failures.blocks(key, null, 1))
        failures.record(key, 10)
        assertTrue(failures.blocks(key, true, 11))
        assertFalse(failures.blocks(key.copy(fps = 24.0), true, 11))
        assertFalse(failures.blocks(key, true, 1010))
        failures.record(key, 2000)
        assertFalse(failures.blocks(key, true, 2001))
        failures.record(key, 2002)
        failures.clear(key)
        assertFalse(failures.blocks(key, null, 2003))
        repeat(3) { failures.record(key.copy(width = it), 3000) }
        assertFalse(failures.blocks(key.copy(width = 0), null, 3001))
        assertTrue(failures.blocks(key.copy(width = 2), null, 3001))
    }

    @Test fun requiredLevelsFollowSizeAndRate() {
        assertEquals(Profile.HEVCMainTierLevel41, requiredLevel("hevc", 1920, 1080, 60.0))
        assertEquals(Profile.HEVCMainTierLevel51, requiredLevel("hevc", 3840, 2160, 60.0))
        assertEquals(Profile.HEVCMainTierLevel5, requiredLevel("hevc", 2160, 3840, 0.0))
        assertEquals(Profile.AVCLevel52, requiredLevel("h264", 3840, 2160, 60.0))
        assertEquals(Profile.HEVCMainTierLevel62, requiredLevel("hevc", 30720, 17280, 60.0))
        assertNull(requiredLevel("av1", 3840, 2160, 60.0))
        assertNull(requiredLevel("hevc", 0, 2160, 60.0))
        val key = DecoderKey("phone", "hevc", "main 10", 10, 3840, 2160, 60.0)
        assertTrue(Profile.HEVCProfileMain10 in requiredProfiles(key)!!)
        assertNull(requiredProfiles(key.copy(bits = 8, profile = "main")))
        assertEquals(setOf(Profile.AVCProfileHigh422), requiredProfiles(key.copy(codec = "h264", profile = "high 4:2:2", bits = 10)))
    }
    @Test fun outputLabelsKeepInputAndOutputApart() {
        assertEquals("Surface 直出", mpvOutputLabel(true, "mediacodec", DynamicRange.PQ, null))
        assertEquals("等待直出", mpvOutputLabel(true, null, DynamicRange.SDR, null))
        assertEquals("GPU 合成", mpvOutputLabel(false, "mediacodec-copy", DynamicRange.SDR, "bt.1886"))
        assertEquals("GPU 合成 · 10bit PQ 输出", mpvOutputLabel(false, "mediacodec-copy", DynamicRange.HLG, "pq"))
        assertEquals("GPU 合成 · SDR 输出", mpvOutputLabel(false, "no", DynamicRange.PQ, "bt.1886"))
        // Tone-mapped HLG is still an SDR output even though the input was HDR.
        assertEquals("GPU 合成 · SDR 输出", mpvOutputLabel(false, "no", DynamicRange.HLG, null))
    }

    @Test fun summaryNamesOnlyWhatIsKnown() {
        val s = mpvSummary("mediacodec", "Surface 直出", 10, "hevc", "aac", 8, "c2.qti.hevc", false, true)
        assertEquals("mediacodec · Surface 直出 · 10bit 输入 · hevc · aac · 杜比视界 8 基础层 · 候选 c2.qti.hevc · 解码器未声明 HDR10 档次", s)
        assertEquals("FFmpeg · GPU 合成", mpvSummary(null, "GPU 合成", null, null, null, null, null, null, false))
        assertEquals("FFmpeg · GPU 合成 · 杜比视界 5 重建", mpvSummary(null, "GPU 合成", null, null, null, 5, null, false, false))
        // A missing HDR profile claim only matters when the input really is HDR.
        assertEquals("no · GPU 合成 · 8bit 输入", mpvSummary("no", "GPU 合成", 8, null, null, null, null, false, false))
    }
}
