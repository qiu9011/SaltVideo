package com.salt.video

import android.content.Context
import android.os.BatteryManager
import android.os.PowerManager
import android.os.SystemClock
import android.view.Surface

internal enum class PowerTier { Full, Eased, Limited, Critical }

internal data class PowerSignals(
    val thermal: Int = PowerManager.THERMAL_STATUS_NONE, val headroom: Float = Float.NaN,
    val saver: Boolean = false, val charging: Boolean = false, val dropRate: Float = 0f,
    val fps: Float = 0f, val pixels: Int = 0, val hdr: Boolean = false, val refresh: Float = 0f
) {
    // 4K60, or 4K50 HDR. A charger removes the battery argument, never the thermal one.
    val heavy get() = !charging && pixels.toDouble() * fps * (if (hdr) 1.25 else 1.0) >= 480e6

    // A 120 fps clip on a 60 Hz panel has to skip frames. Only the excess signals load.
    val excessDrops: Float get() {
        val expected = if (refresh > 0f && fps > refresh) 1f - refresh / fps else 0f
        return (dropRate - expected).coerceAtLeast(0f)
    }
}

// leaving lowers the thresholds, so a reading near a boundary cannot toggle the tier.
internal fun powerTier(s: PowerSignals, leaving: Boolean = false): PowerTier {
    // Forecasts differ between vendors. They slow work down early but never stop it.
    val heat = (s.headroom.takeIf { it.isFinite() && it > 0f } ?: 0f) + if (leaving) .07f else 0f
    val drops = s.excessDrops * if (leaving) 2f else 1f
    return when {
        s.thermal >= PowerManager.THERMAL_STATUS_SEVERE -> PowerTier.Critical
        s.saver || s.thermal >= PowerManager.THERMAL_STATUS_MODERATE || heat >= .95f || drops >= .05f -> PowerTier.Limited
        s.thermal >= PowerManager.THERMAL_STATUS_LIGHT || heat >= .85f || drops >= .015f -> PowerTier.Eased
        else -> PowerTier.Full
    }
}

// Back off at once, recover one tier at a time after a calm period.
internal class PowerGovernor(private val hold: Long = 8_000, private val gap: Long = 20_000) {
    var tier = PowerTier.Full
        private set
    private var calmSince = -1L
    private var lastAt = -1L

    fun update(signals: PowerSignals, now: Long): PowerTier {
        val wanted = powerTier(signals)
        if (lastAt < 0 || now - lastAt > gap || wanted >= tier) {
            tier = wanted
            calmSince = -1
        } else if (powerTier(signals, leaving = true) >= tier) calmSince = -1
        else if (calmSince < 0) calmSince = now
        else if (now - calmSince >= hold) {
            tier = PowerTier.entries[tier.ordinal - 1]
            calmSince = now
        }
        lastAt = now
        return tier
    }
}

internal class DropWindow(private val span: Long = 6_000) {
    private class Mark(val at: Long, val count: Int)
    private val marks = ArrayDeque<Mark>()

    fun rate(now: Long, count: Int, fps: Float): Float {
        // Counters restart with each decoder. Losses during an unobserved gap are not recent.
        marks.lastOrNull()?.let { if (count < it.count || now - it.at > span) marks.clear() }
        marks.addLast(Mark(now, count))
        while (marks.size > 2 && now - marks[1].at >= span) marks.removeFirst()
        val first = marks.first()
        val elapsed = now - first.at
        if (elapsed < 1_500) return 0f
        val expected = (if (fps.isFinite() && fps > 0f) fps else 30f) * elapsed / 1000f
        return ((count - first.count) / expected).coerceIn(0f, 1f)
    }
}

// The platform answers NaN when polled too often or before its sensors have settled.
internal class HeadroomCache(private val read: () -> Float) {
    private var next = Long.MIN_VALUE
    private var validUntil = Long.MIN_VALUE
    private var last = Float.NaN

    fun value(now: Long): Float {
        if (now >= next) {
            next = now + 10_000
            val value = read()
            if (value.isFinite() && value > 0f) {
                last = value
                validUntil = now + 30_000
            }
        }
        return if (now <= validUntil) last else Float.NaN
    }
}

internal data class PowerPlan(val tier: PowerTier, val glass: RenderBudget, val decoder: DecoderBudget)

// fps includes the playback speed.
internal data class PlaybackLoad(val dropped: Int, val fps: Float, val pixels: Int, val refresh: Float)

internal class PowerMonitor(context: Context) {
    private val power = context.getSystemService(PowerManager::class.java)
    private val battery = context.getSystemService(BatteryManager::class.java)
    private val headroom = HeadroomCache { power.getThermalHeadroom(10) }
    private val drops = DropWindow()
    private val governor = PowerGovernor()
    private var plan: PowerPlan? = null
    private var planHdr = false
    private var next = 0L

    // The system and the player are asked at most every two seconds.
    fun plan(hdr: Boolean, load: () -> PlaybackLoad): PowerPlan {
        val now = SystemClock.elapsedRealtime()
        plan?.takeIf { now < next && planHdr == hdr }?.let { return it }
        next = now + 2_000
        planHdr = hdr
        val play = load()
        val signals = PowerSignals(power.currentThermalStatus, headroom.value(now), power.isPowerSaveMode,
            battery.isCharging, drops.rate(now, play.dropped, play.fps), play.fps, play.pixels, hdr, play.refresh)
        val tier = governor.update(signals, now)
        return PowerPlan(tier, glassBudget(tier, hdr, signals.heavy),
            decoderBudget(tier, Runtime.getRuntime().availableProcessors())).also { plan = it }
    }
}

internal fun needsPlaybackWakeLock(video: Boolean, background: Boolean) = background || !video

internal fun videoRate(fps: Float, speed: Double, playing: Boolean): Float {
    val rate = fps * speed.toFloat()
    return if (playing && rate.isFinite() && rate in 1f..480f) rate else 0f
}

// Media3 already votes for its own surface. This is for planes no player votes on; 0 withdraws the vote.
internal fun Surface.voteVideoRate(rate: Float) {
    try {
        if (isValid) setFrameRate(rate, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE,
            Surface.CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS)
    } catch (_: IllegalStateException) {
        // The surface may be released between the check and the vote.
    } catch (_: IllegalArgumentException) { }
}
