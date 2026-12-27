package com.salt.video

import android.media.MediaCodecInfo
import android.media.MediaCodecInfo.CodecProfileLevel as Profile
import android.media.MediaCodecInfo.VideoCapabilities
import android.media.MediaCodecList
import android.os.Build
import android.os.SystemClock
import com.edde746.mpv.MediaCodecQuery
import com.edde746.mpv.MpvPlayer
import kotlin.math.ceil

// The formats this FFmpeg build wraps in MediaCodec. MPEG-4 ASP stays in software.
internal val HARDWARE_CODECS = listOf("h264", "hevc", "mpeg2video", "vp8", "vp9", "av1")

internal object HardwareVideo {
    private val cache = DecoderCache()
    private val failures = DecoderFailures()
    private val details = java.util.concurrent.ConcurrentHashMap<DecoderKey, HardwareSupport>()
    private val codecs by lazy { MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos }

    fun stream(player: MpvPlayer, index: Int, codec: String): DecoderKey {
        val key = "track-list/$index/"
        val profile = player.getString(key + "codec-profile").orEmpty().lowercase()
        val bits = if (codec == "vp9" && profile in setOf("profile 2", "profile 3")) 10 else streamDepth(profile, null)
        return DecoderKey(Build.FINGERPRINT, codec, profile, bits,
            player.getInt(key + "demux-w") ?: 0, player.getInt(key + "demux-h") ?: 0,
            player.getDouble(key + "demux-fps")?.takeIf { it.isFinite() && it > 0 } ?: 0.0)
    }

    fun failed(key: DecoderKey?) { key?.let { failures.record(it, SystemClock.elapsedRealtime()) } }
    fun worked(key: DecoderKey?) { key?.let(failures::clear) }
    fun detail(key: DecoderKey?): HardwareSupport? = key?.let(details::get)

    // False: use software. Null: undeclared or unreadable, so let the decoder prove itself.
    fun supports(key: DecoderKey): Boolean? {
        val declared = cache.supports(key) { runCatching { inspect(key).usable }.getOrNull() }
        return if (failures.blocks(key, declared, SystemClock.elapsedRealtime())) false else declared
    }

    private fun inspect(key: DecoderKey): HardwareSupport {
        val mime = key.codec.takeIf { it in HARDWARE_CODECS }?.let(MediaCodecQuery::mimeTypeForCodec)
            ?: return HardwareSupport(false)
        val offers = codecs.filter { !it.isEncoder && MediaCodecQuery.isHardwareAccelerated(it) && mime in it.supportedTypes }
            .map { info ->
                runCatching { offer(info, info.getCapabilitiesForType(mime), key) }
                    .getOrDefault(DecoderOffer(info.name, null, null, null))
            }
        return hardwareSupport(offers).also {
            if (details.size >= 96) details.clear()
            details[key] = it
        }
    }

    private fun offer(info: MediaCodecInfo, caps: MediaCodecInfo.CodecCapabilities, key: DecoderKey): DecoderOffer {
        val levels = caps.profileLevels.orEmpty()
        val needed = requiredProfiles(key)
        val matching = if (needed == null) levels.toList() else levels.filter { it.profile in needed }
        val minimum = requiredLevel(key.codec, key.width, key.height, key.fps)
        val video = caps.videoCapabilities
        val sized = video != null && key.width > 0 && key.height > 0
        return DecoderOffer(info.name,
            profile = if (levels.isEmpty()) null else matching.isNotEmpty(),
            size = when {
                !sized -> null
                video.isSizeSupported(key.width, key.height) -> true
                // Some vendors declare landscape only and decode portrait anyway.
                video.isSizeSupported(key.height, key.width) -> null
                else -> false
            },
            rate = if (sized && key.fps > 0) video.areSizeAndRateSupported(key.width, key.height, key.fps) else null,
            points = if (sized && key.fps > 0) video.covers(key) else null,
            level = if (minimum == null || matching.isEmpty()) null else matching.maxOf { it.level } >= minimum,
            hdrProfile = if (levels.isEmpty()) null else levels.any { it.profile in HDR_PROFILES[key.codec].orEmpty() })
    }

    private fun VideoCapabilities.covers(key: DecoderKey): Boolean? {
        val points = supportedPerformancePoints?.takeIf { it.isNotEmpty() } ?: return null
        val wanted = VideoCapabilities.PerformancePoint(key.width, key.height, ceil(key.fps).toInt())
        return points.any { it.covers(wanted) }
    }
}

private val HDR_PROFILES = mapOf(
    "hevc" to setOf(Profile.HEVCProfileMain10HDR10, Profile.HEVCProfileMain10HDR10Plus),
    "vp9" to setOf(Profile.VP9Profile2HDR, Profile.VP9Profile3HDR, Profile.VP9Profile2HDR10Plus, Profile.VP9Profile3HDR10Plus),
    "av1" to setOf(Profile.AV1ProfileMain10HDR10, Profile.AV1ProfileMain10HDR10Plus))

// Null when the profile puts no constraint worth checking on the declared list.
internal fun requiredProfiles(key: DecoderKey): Set<Int>? = when {
    key.codec == "h264" && "4:4:4" in key.profile -> setOf(Profile.AVCProfileHigh444)
    key.codec == "h264" && "4:2:2" in key.profile -> setOf(Profile.AVCProfileHigh422)
    key.bits < 10 -> null
    key.codec == "h264" -> setOf(Profile.AVCProfileHigh10)
    key.codec == "hevc" -> setOf(Profile.HEVCProfileMain10) + HDR_PROFILES.getValue("hevc")
    key.codec == "vp9" -> setOf(Profile.VP9Profile2, Profile.VP9Profile3) + HDR_PROFILES.getValue("vp9")
    key.codec == "av1" -> setOf(Profile.AV1ProfileMain10) + HDR_PROFILES.getValue("av1")
    else -> null
}

private class LevelLimit(val level: Int, val picture: Long, val rate: Long)

// H.264 counts macroblocks, HEVC luma samples. Main-tier constants order below High tier.
private val AVC_LEVELS = listOf(
    LevelLimit(Profile.AVCLevel31, 3_600, 108_000), LevelLimit(Profile.AVCLevel4, 8_192, 245_760),
    LevelLimit(Profile.AVCLevel42, 8_704, 522_240), LevelLimit(Profile.AVCLevel5, 22_080, 589_824),
    LevelLimit(Profile.AVCLevel51, 36_864, 983_040), LevelLimit(Profile.AVCLevel52, 36_864, 2_073_600),
    LevelLimit(Profile.AVCLevel6, 139_264, 4_177_920), LevelLimit(Profile.AVCLevel61, 139_264, 8_355_840),
    LevelLimit(Profile.AVCLevel62, 139_264, 16_711_680))
private val HEVC_LEVELS = listOf(
    LevelLimit(Profile.HEVCMainTierLevel31, 983_040, 33_177_600), LevelLimit(Profile.HEVCMainTierLevel4, 2_228_224, 66_846_720),
    LevelLimit(Profile.HEVCMainTierLevel41, 2_228_224, 133_693_440), LevelLimit(Profile.HEVCMainTierLevel5, 8_912_896, 267_386_880),
    LevelLimit(Profile.HEVCMainTierLevel51, 8_912_896, 534_773_760), LevelLimit(Profile.HEVCMainTierLevel52, 8_912_896, 1_069_547_520),
    LevelLimit(Profile.HEVCMainTierLevel6, 35_651_584, 1_069_547_520), LevelLimit(Profile.HEVCMainTierLevel61, 35_651_584, 2_139_095_040),
    LevelLimit(Profile.HEVCMainTierLevel62, 35_651_584, 4_278_190_080))

// mpv does not expose the stream's level, so derive the lowest one its size and rate allow.
internal fun requiredLevel(codec: String, width: Int, height: Int, fps: Double): Int? {
    if (width <= 0 || height <= 0) return null
    val (levels, picture) = when (codec) {
        "h264" -> AVC_LEVELS to ((width + 15L) / 16) * ((height + 15L) / 16)
        "hevc" -> HEVC_LEVELS to width.toLong() * height
        else -> return null
    }
    val rate = picture * fps.coerceAtLeast(0.0)
    return (levels.firstOrNull { picture <= it.picture && rate <= it.rate } ?: levels.last()).level
}
