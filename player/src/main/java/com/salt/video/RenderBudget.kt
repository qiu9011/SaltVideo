package com.salt.video

import android.os.PowerManager

// interval separates two PixelCopy requests. Each capture is eased on screen in steps updates.
internal data class RenderBudget(
    val edge: Int, val interval: Long, val capture: Boolean, val limited: Boolean, val steps: Int = 1
)

internal data class DecoderBudget(val threads: Int, val readAheadMiB: Int, val dropEarly: Boolean)

// Callers without history get the instantaneous tier. PowerMonitor adds ratios and hysteresis.
internal fun renderBudget(saver: Boolean, thermal: Int, drops: Int, hdr: Boolean): RenderBudget = glassBudget(when {
    thermal >= PowerManager.THERMAL_STATUS_SEVERE -> PowerTier.Critical
    saver || thermal >= PowerManager.THERMAL_STATUS_MODERATE || drops >= 3 -> PowerTier.Limited
    thermal >= PowerManager.THERMAL_STATUS_LIGHT || drops > 0 -> PowerTier.Eased
    else -> PowerTier.Full
}, hdr)

internal fun glassBudget(tier: PowerTier, hdr: Boolean, heavy: Boolean = false): RenderBudget = when (tier) {
    PowerTier.Critical -> RenderBudget(40, 2000, false, true)
    PowerTier.Limited -> RenderBudget(48, if (hdr) 960 else 650, true, true)
    PowerTier.Eased -> RenderBudget(64, if (hdr) 840 else 440, true, false, 2)
    PowerTier.Full -> when {
        hdr -> RenderBudget(64, 620, true, false, 2)
        heavy -> RenderBudget(96, 330, true, false, 3)
        else -> RenderBudget(96, 220, true, false, 2)
    }
}

internal fun decoderBudget(tier: PowerTier, cores: Int): DecoderBudget {
    val limited = tier >= PowerTier.Limited
    return DecoderBudget((cores - 1).coerceIn(1, if (limited) 3 else 6), if (limited) 16 else 48, limited)
}
