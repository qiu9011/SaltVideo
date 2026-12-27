package com.salt.video

import org.junit.Assert.*
import org.junit.Test

class BackendSwitchTest {
    private val media3 = PlaybackSettings(preferMpv = false, hardware = true, hdr = true)
    private val mpv = media3.copy(preferMpv = true)
    private val display = HdrPolicy(true, setOf(DynamicRange.PQ, DynamicRange.DOLBY))
    private fun source(range: DynamicRange?, video: List<DynamicRange>? = range?.let(::listOf), on: HdrPolicy = display) =
        sourceTraits(on, range, video)

    @Test fun hdrSettingOnlyRebuildsWhenTheSourceCanTellTheDifference() {
        for (range in listOf(DynamicRange.SDR, DynamicRange.PQ, DynamicRange.DOLBY)) {
            // Media3 has a single range: there is nothing else to select.
            val exo = BackendSwitch(media3)
            assertNull(exo.change(media3.copy(hdr = false), source(range)))
            assertFalse(exo.settings.hdr)
        }
        val variants = listOf(DynamicRange.SDR, DynamicRange.PQ)
        assertFalse(BackendSwitch(media3).change(media3.copy(hdr = false), source(DynamicRange.PQ, variants))!!.hdr)
        // The display has no HLG, so that variant was never eligible.
        assertNull(BackendSwitch(media3).change(media3.copy(hdr = false),
            source(DynamicRange.SDR, listOf(DynamicRange.SDR, DynamicRange.HLG))))

        assertNull(BackendSwitch(mpv).change(mpv.copy(hdr = false), source(DynamicRange.SDR)))
        assertEquals(BackendPlan(PlaybackRoute.MPV_HARDWARE, toneMap = true),
            BackendSwitch(mpv).change(mpv.copy(hdr = false), source(DynamicRange.PQ)))
        // Mapped either way on a display without HDR.
        val plain = source(DynamicRange.PQ, on = HdrPolicy(true, emptySet()))
        assertNull(BackendSwitch(mpv, plain).change(mpv.copy(hdr = false), plain))
    }

    @Test fun unknownSourceNeverHidesAChangedSetting() {
        assertNotNull(BackendSwitch(media3).change(media3.copy(hdr = false), source(null)))
        assertNotNull(BackendSwitch(mpv).change(mpv.copy(hdr = false), source(null)))
        assertNotNull(BackendSwitch(media3).change(media3.copy(hardware = false), source(null)))
    }

    @Test fun decoderPreferenceRebuildsVideoButNotAudio() {
        assertEquals(BackendPlan(PlaybackRoute.EXO2, hardware = false),
            BackendSwitch(media3).change(media3.copy(hardware = false), source(DynamicRange.SDR)))
        assertEquals(PlaybackRoute.MPV_SOFTWARE,
            BackendSwitch(mpv).change(mpv.copy(hardware = false), source(DynamicRange.SDR))?.route)
        val audio = source(null, emptyList())
        assertNull(BackendSwitch(media3).change(media3.copy(hardware = false, hdr = false), audio))
        assertNull(BackendSwitch(mpv).change(mpv.copy(hardware = false, hdr = false), audio))
        assertNotNull(BackendSwitch(media3).change(mpv, audio))
    }

    @Test fun togglingBackBeforeTheRebuildIsNoChange() {
        val switch = BackendSwitch(media3)
        assertNull(switch.change(media3, source(DynamicRange.PQ)))
        assertEquals(PlaybackRoute.EXO2, switch.plan.route)
    }

    @Test fun unrelatedSettingsKeepAWorkingFallback() {
        val switch = BackendSwitch(media3)
        val pq = source(DynamicRange.PQ)
        assertEquals(PlaybackRoute.MPV_SOFTWARE, switch.failed(true, true, pq)?.route)
        // Media3 already failed here. Its decoder preference is no reason to try it again.
        assertNull(switch.change(media3.copy(hardware = false), pq))
        assertEquals(BackendPlan(PlaybackRoute.MPV_SOFTWARE, toneMap = true),
            switch.change(media3.copy(hardware = false, hdr = false), pq))
        // Asking for another decoder is.
        assertEquals(PlaybackRoute.MPV_HARDWARE, switch.change(mpv, pq)?.route)
    }

    @Test fun fallbackRespectsItsSettingAndTheKindOfError() {
        for (settings in listOf(media3, mpv)) {
            assertNull(BackendSwitch(settings).failed(false, true, source(null)))
            assertNull(BackendSwitch(settings).failed(true, false, source(null)))
        }
        val software = BackendSwitch(mpv.copy(hardware = false))
        assertNull(software.failed(true, true, source(null)))
    }

    @Test fun dolbyReturnsToMedia3OnceAndIsRememberedForLaterSwitches() {
        val dolby = source(DynamicRange.DOLBY)
        val switch = BackendSwitch(mpv)
        assertEquals(PlaybackRoute.EXO2, switch.preferNativeDolby(true, dolby)?.route)
        // Already playing what mpv would hand back.
        assertNull(switch.change(media3, dolby))
        assertNull(switch.change(mpv, dolby))
        // SDR output was requested explicitly, which Media3 cannot map.
        assertEquals(BackendPlan(PlaybackRoute.MPV_HARDWARE, toneMap = true), switch.change(mpv.copy(hdr = false), dolby))
        assertEquals(PlaybackRoute.EXO2, switch.change(mpv, dolby)?.route)

        // A display without Dolby Vision keeps the mpv preference.
        val other = source(DynamicRange.DOLBY, on = HdrPolicy(true, setOf(DynamicRange.PQ)))
        assertEquals(BackendPlan(PlaybackRoute.MPV_HARDWARE, toneMap = true), BackendSwitch(media3).change(mpv, other))
    }

    @Test fun dolbyDoesNotReturnToAFailedMedia3() {
        val dolby = source(DynamicRange.DOLBY)
        for (fallback in listOf(true, false)) {
            val switch = BackendSwitch(media3)
            switch.failed(true, fallback, dolby)
            // Without the memory this would go Media3 → failure again.
            assertEquals(PlaybackRoute.MPV_HARDWARE, switch.change(mpv, dolby)?.route)
            assertEquals(if (fallback) PlaybackRoute.MPV_SOFTWARE else null, switch.preferNativeDolby(fallback, dolby)?.route)
        }
    }

    @Test fun everyAutomaticChainEnds() {
        val ranges = listOf(null) + DynamicRange.entries
        for (settings in listOf(media3, mpv, mpv.copy(hardware = false), mpv.copy(hdr = false)))
            for (range in ranges) for (on in listOf(display, HdrPolicy(true, null), HdrPolicy(true, emptySet())))
                for (seed in 0 until 81) {
                    val traits = source(range, on = on)
                    val switch = BackendSwitch(settings, traits)
                    val digits = listOf(seed % 3, seed / 3 % 3, seed / 9 % 3, seed / 27)
                    var moves = 0
                    while (true) {
                        val next = when (digits[moves % 4]) {
                            0 -> switch.failed(true, true, traits)
                            1 -> switch.preferNativeDolby(true, traits)
                            else -> switch.rangeRejected(traits)
                        } ?: break
                        assertEquals(next, switch.plan)
                        assertTrue("$settings $range $seed", ++moves < 6)
                    }
                }
    }

    @Test fun replayKeepsTheLastBackendUnlessTheChoiceChanged() {
        val pq = source(DynamicRange.PQ)
        val switch = BackendSwitch(media3)
        switch.failed(true, true, pq)
        assertEquals(PlaybackRoute.MPV_SOFTWARE, switch.replay(media3, pq).route)
        assertEquals(PlaybackRoute.MPV_HARDWARE, switch.replay(mpv, pq).route)
        assertEquals(PlaybackRoute.EXO2, switch.replay(media3, pq).route)
    }

    @Test fun focusResumesOnlyWhatTheInterruptionPaused() {
        val gate = FocusGate()
        gate.lost(permanent = false, playing = true)
        gate.lost(permanent = false, playing = false) // a second transient loss while paused
        assertTrue(gate.regained())
        assertFalse(gate.regained())
        gate.lost(permanent = false, playing = false)
        assertFalse(gate.regained())
        gate.lost(permanent = false, playing = true)
        gate.lost(permanent = true, playing = false)
        assertFalse(gate.regained())
        gate.lost(permanent = false, playing = true)
        gate.release() // paused by hand, headset unplugged, stopped or failed
        assertFalse(gate.regained())
    }

    @Test fun lateSurfaceCallbacksCannotDetachTheReplacement() {
        val slot = SurfaceSlot<String>()
        assertFalse(slot.attach("old")) // no backend yet
        slot.bind("old")
        assertFalse(slot.attach("old"))
        assertTrue(slot.attach("new"))
        assertFalse(slot.detach("old"))
        assertEquals("new", slot.current)
        slot.unbind()
        assertTrue(slot.detach("new")) // destroyed while the next backend is being prepared
        slot.bind(slot.current)
        assertTrue(slot.attach("new")) // the same object is valid again after returning from background
        assertTrue(slot.detach(null))
        assertNull(slot.current)
    }

    @Test fun surfaceSkippedAtCreationIsDeliveredLater() {
        val slot = SurfaceSlot<String>()
        slot.attach("s")
        slot.bind(null)
        assertTrue(slot.attach("s"))
        assertFalse(slot.attach("s"))
    }
}
