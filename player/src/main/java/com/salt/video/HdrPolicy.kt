@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.salt.video

import android.content.Context
import android.hardware.display.DisplayManager
import android.view.Display
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes

internal enum class DynamicRange(val label: String) {
    SDR("SDR"), PQ("HDR PQ"), HLG("HLG"), DOLBY("Dolby Vision")
}

internal fun mpvInputRange(dolby: Boolean, gamma: String?) = when {
    dolby -> DynamicRange.DOLBY
    gamma == "hlg" || gamma == "arib-std-b67" -> DynamicRange.HLG
    gamma == "pq" || gamma == "st2084" || gamma == "smpte2084" -> DynamicRange.PQ
    else -> DynamicRange.SDR
}

internal fun Format.dynamicRange(): DynamicRange = when {
    sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION -> DynamicRange.DOLBY
    colorInfo?.colorTransfer == C.COLOR_TRANSFER_ST2084 -> DynamicRange.PQ
    colorInfo?.colorTransfer == C.COLOR_TRANSFER_HLG -> DynamicRange.HLG
    else -> DynamicRange.SDR
}

internal data class HdrPolicy(val enabled: Boolean, val supported: Set<DynamicRange>?) {
    // Missing capability data is different from a display explicitly reporting no HDR.
    fun permits(range: DynamicRange) = range == DynamicRange.SDR ||
        (enabled && (supported == null || range in supported))

    fun toneMap(source: DynamicRange?) = !enabled || supported?.isEmpty() == true ||
        (source != null && !permits(source))

    fun description(range: DynamicRange) = when {
        range == DynamicRange.SDR -> ""
        !permits(range) -> "${range.label} · 无可用 SDR 轨，交由系统处理"
        supported == null -> "${range.label} · 屏幕能力未知"
        else -> "${range.label} · 屏幕支持"
    }

    companion object {
        @Suppress("DEPRECATION")
        fun read(context: Context, enabled: Boolean): HdrPolicy {
            val types = runCatching {
                val display = context.getSystemService(DisplayManager::class.java)
                    ?.getDisplay(Display.DEFAULT_DISPLAY)
                if (android.os.Build.VERSION.SDK_INT >= 34) display?.mode?.supportedHdrTypes
                else display?.hdrCapabilities?.supportedHdrTypes
            }.getOrNull()
            val ranges = types?.asSequence()?.mapNotNullTo(mutableSetOf<DynamicRange>()) {
                when (it) {
                    Display.HdrCapabilities.HDR_TYPE_HDR10, Display.HdrCapabilities.HDR_TYPE_HDR10_PLUS -> DynamicRange.PQ
                    Display.HdrCapabilities.HDR_TYPE_HLG -> DynamicRange.HLG
                    Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION -> DynamicRange.DOLBY
                    else -> null
                }
            }
            return HdrPolicy(enabled, ranges)
        }
    }
}

// Keep adaptive switching within the current group whenever possible.
internal data class VideoVariant(val group: Int, val index: Int, val range: DynamicRange, val selected: Boolean)
internal fun HdrPolicy.overrideCandidates(variants: List<VideoVariant>): List<VideoVariant> {
    val rejected = variants.firstOrNull { it.selected && !permits(it.range) } ?: return emptyList()
    val eligible = variants.filter { permits(it.range) }
    val group = eligible.firstOrNull { it.group == rejected.group }?.group
        ?: eligible.firstOrNull()?.group ?: return emptyList()
    return eligible.filter { it.group == group }
}
