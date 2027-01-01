package com.salt.video

import org.junit.Assert.*
import org.junit.Test

class PowerPolicyTest {
    @Test fun foregroundVideoCanUseTheWindowLockAlone() {
        assertFalse(needsPlaybackWakeLock(video = true, background = false))
        assertTrue(needsPlaybackWakeLock(video = true, background = true))
        assertTrue(needsPlaybackWakeLock(video = false, background = false))
        assertTrue(needsPlaybackWakeLock(video = false, background = true))
    }

    @Test fun eachSignalSelectsItsTier() {
        assertEquals(PowerTier.Full, powerTier(PowerSignals()))
        for ((thermal, tier) in listOf(1 to PowerTier.Eased, 2 to PowerTier.Limited, 3 to PowerTier.Critical, 6 to PowerTier.Critical))
            for (charging in listOf(true, false)) assertEquals(tier, powerTier(PowerSignals(thermal, charging = charging)))
        assertEquals(PowerTier.Limited, powerTier(PowerSignals(saver = true)))
        assertEquals(PowerTier.Eased, powerTier(PowerSignals(headroom = .86f)))
        assertEquals(PowerTier.Limited, powerTier(PowerSignals(headroom = 9f)))
        for (bad in listOf(Float.NaN, Float.POSITIVE_INFINITY, -1f, 0f))
            assertEquals(PowerTier.Full, powerTier(PowerSignals(headroom = bad)))
        assertEquals(PowerTier.Eased, powerTier(PowerSignals(dropRate = .02f)))
        assertEquals(PowerTier.Limited, powerTier(PowerSignals(dropRate = .06f)))
    }

    @Test fun framesThePanelCannotShowAreNotOverload() {
        val clip = PowerSignals(dropRate = .5f, fps = 120f, refresh = 60f)
        assertEquals(PowerTier.Full, powerTier(clip))
        assertEquals(PowerTier.Limited, powerTier(clip.copy(dropRate = .56f)))
        assertEquals(PowerTier.Limited, powerTier(clip.copy(refresh = 120f)))
    }

    @Test fun batteryPlaybackOfHeavyVideoCapturesLessWithTheSameMotion() {
        val uhd = 3840 * 2160
        assertTrue(PowerSignals(fps = 60f, pixels = uhd).heavy)
        assertTrue(PowerSignals(fps = 50f, pixels = uhd, hdr = true).heavy)
        assertFalse(PowerSignals(fps = 50f, pixels = uhd).heavy)
        assertFalse(PowerSignals(fps = 60f, pixels = uhd, charging = true).heavy)
        val full = glassBudget(PowerTier.Full, false)
        val heavy = glassBudget(PowerTier.Full, false, true)
        assertTrue(heavy.interval > full.interval)
        assertEquals(full.interval / full.steps, heavy.interval / heavy.steps)
        for (hdr in listOf(true, false)) for (load in listOf(true, false)) {
            val budgets = PowerTier.entries.map { glassBudget(it, hdr, load) }
            for ((a, b) in budgets.zipWithNext()) assertTrue(a.interval <= b.interval && a.edge >= b.edge)
            assertEquals(listOf(true, true, true, false), budgets.map { it.capture })
        }
    }

    @Test fun backsOffAtOnceAndRecoversOneTierAtATime() {
        val governor = PowerGovernor()
        assertEquals(PowerTier.Full, governor.update(PowerSignals(), 0))
        assertEquals(PowerTier.Critical, governor.update(PowerSignals(thermal = 3), 2_000))
        val seen = (2..30).map { governor.update(PowerSignals(), it * 2_000L) }
        assertEquals(PowerTier.Critical, seen[3])
        assertEquals(listOf(PowerTier.Critical, PowerTier.Limited, PowerTier.Eased, PowerTier.Full), seen.distinct())
        assertTrue(seen.zipWithNext().all { (a, b) -> a >= b })
    }

    @Test fun readingsAroundAThresholdDoNotToggle() {
        for ((low, high) in listOf(
            PowerSignals(headroom = .83f) to PowerSignals(headroom = .86f),
            PowerSignals(dropRate = .012f) to PowerSignals(dropRate = .018f),
            PowerSignals() to PowerSignals(thermal = 1))) {
            val governor = PowerGovernor()
            val seen = (0..200).map { governor.update(if (it % 2 == 0) high else low, it * 2_000L) }
            assertEquals(setOf(PowerTier.Eased), seen.toSet())
        }
        val governor = PowerGovernor()
        governor.update(PowerSignals(headroom = .86f), 0)
        for (i in 1..100) assertEquals(PowerTier.Eased, governor.update(PowerSignals(headroom = .80f), i * 2_000L))
    }

    @Test fun aLongUnobservedGapStartsAgain() {
        val governor = PowerGovernor()
        governor.update(PowerSignals(thermal = 3), 0)
        assertEquals(PowerTier.Full, governor.update(PowerSignals(), 60_000))
    }

    @Test fun dropsAreARatioOfTheRecentWindow() {
        val drops = DropWindow()
        assertEquals(0f, drops.rate(0, 500, 60f), 0f)
        assertEquals(6 / 120f, drops.rate(2_000, 506, 60f), .001f)
        assertEquals(6 / 240f, drops.rate(4_000, 506, 60f), .001f)
        for (t in 6..14 step 2) drops.rate(t * 1_000L, 506, 60f)
        assertEquals(0f, drops.rate(16_000, 506, 60f), 0f)
        // Another decoder starts from zero, and an old burst is not recent.
        assertEquals(0f, drops.rate(18_000, 2, 60f), 0f)
        assertEquals(0f, drops.rate(60_000, 900, 60f), 0f)
        assertEquals(1f, drops.rate(62_000, 9000, Float.NaN), 0f)
    }

    @Test fun headroomIsPolledSlowlyAndSurvivesNaN() {
        var reading = .6f
        var reads = 0
        val cache = HeadroomCache { reads++; reading }
        assertEquals(.6f, cache.value(0), 0f)
        reading = Float.NaN
        for (t in 1..30) assertEquals(.6f, cache.value(t * 1_000L), 0f)
        assertEquals(4, reads)
        assertTrue(cache.value(31_000).isNaN())
        reading = .7f
        assertEquals(.7f, cache.value(40_000), 0f)
    }

    @Test fun decoderBudgetMatchesTheExistingMpvLimits() {
        for (cores in 1..16) for (tier in PowerTier.entries) {
            val budget = decoderBudget(tier, cores)
            val limited = tier >= PowerTier.Limited
            assertEquals(mpvThreads(cores, limited), budget.threads)
            assertEquals(if (limited) 16 else 48, budget.readAheadMiB)
            assertEquals(limited, budget.dropEarly)
        }
    }

    @Test fun frameRateVoteFollowsSpeedAndIsWithdrawn() {
        assertEquals(23.976f, videoRate(23.976f, 1.0, true), 0f)
        assertEquals(60f, videoRate(30f, 2.0, true), 0f)
        for (rate in listOf(videoRate(30f, 1.0, false), videoRate(Float.NaN, 1.0, true),
            videoRate(-1f, 1.0, true), videoRate(0f, 1.0, true))) assertEquals(0f, rate, 0f)
    }
}
