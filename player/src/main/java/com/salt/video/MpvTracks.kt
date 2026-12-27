@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.salt.video

import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import com.edde746.mpv.MpvPlayer

internal fun mpvMime(type: String, codec: String?): String? = when (codec) {
    "h264" -> MimeTypes.VIDEO_H264
    "hevc" -> MimeTypes.VIDEO_H265
    "av1" -> MimeTypes.VIDEO_AV1
    "vp9" -> MimeTypes.VIDEO_VP9
    "aac" -> MimeTypes.AUDIO_AAC
    "ac3" -> MimeTypes.AUDIO_AC3
    "eac3" -> MimeTypes.AUDIO_E_AC3
    "truehd" -> MimeTypes.AUDIO_TRUEHD
    "mp3" -> MimeTypes.AUDIO_MPEG
    "ass", "ssa" -> MimeTypes.TEXT_SSA
    "subrip", "srt" -> MimeTypes.APPLICATION_SUBRIP
    "webvtt" -> MimeTypes.TEXT_VTT
    else -> codec?.takeIf { type in setOf("video", "audio") && it.matches(Regex("[a-zA-Z0-9_+-]{1,32}")) }
        ?.let { "$type/$it" }
}

internal class MpvTracks(val tracks: List<Track>, val formats: List<Format>, val hasVideo: Boolean, val subtitle: String?)

private fun MpvPlayer.trackCount() = (getInt("track-list/count") ?: 0).coerceIn(0, 512)

internal fun readMpvTracks(p: MpvPlayer, externalTitle: String?): MpvTracks {
    val formats = mutableListOf<Format>()
    var video = false
    var subtitle: String? = null
    val tracks = (0 until p.trackCount()).mapNotNull { i ->
        val key = "track-list/$i/"
        val kind = p.getString(key + "type") ?: return@mapNotNull null
        val id = p.getInt(key + "id") ?: return@mapNotNull null
        val sidecar = p.getFlag(key + "external") == true
        val selected = p.getFlag(key + "selected") == true
        val title = if (sidecar) externalTitle else p.getString(key + "title")
        val language = p.getString(key + "lang")
        val codec = p.getString(key + "codec")
        val channels = p.getInt(key + "demux-channel-count") ?: 0
        val mime = mpvMime(kind, codec)
        if (kind == "video") video = true
        if (kind == "sub" && selected) subtitle = codec
        if (mime != null) formats += Format.Builder().setSampleMimeType(mime).setId("$kind:$id")
            .setLanguage(language).setLabel(title).apply {
                if (kind == "video") {
                    p.getInt(key + "demux-w")?.let(::setWidth)
                    p.getInt(key + "demux-h")?.let(::setHeight)
                    p.getInt(key + "demux-rotation")?.let(::setRotationDegrees)
                    p.getDouble(key + "demux-fps")?.takeIf { it.isFinite() && it > 0 }?.let { setFrameRate(it.toFloat()) }
                } else if (kind == "audio") {
                    if (channels > 0) setChannelCount(channels)
                    p.getInt(key + "demux-samplerate")?.let(::setSampleRate)
                }
            }.build()
        if (kind != "sub" && kind != "audio") return@mapNotNull null
        Track(id, kind, trackLabel(title, language, mime ?: codec, channels, kind == "sub"), selected, sidecar)
    }
    return MpvTracks(numberTracks(tracks), formats, video, subtitle)
}

// Nothing is selected inside on_preloaded. pending-vid is the choice mpv is about to make.
internal fun mpvVideoIndex(pending: Int?, videos: List<Triple<Int, Int, Boolean>>): Int? =
    (videos.firstOrNull { it.second == pending } ?: videos.firstOrNull { !it.third } ?: videos.firstOrNull())?.first

internal fun readMpvSource(p: MpvPlayer): Pair<MpvSource, DecoderKey>? {
    val videos = (0 until p.trackCount()).filter { p.getString("track-list/$it/type") == "video" }
        .map { Triple(it, p.getInt("track-list/$it/id") ?: -1, p.getFlag("track-list/$it/albumart") == true) }
    val index = mpvVideoIndex(p.getInt("pending-vid"), videos) ?: return null
    val key = "track-list/$index/"
    val codec = p.getString(key + "codec") ?: return null
    val stream = HardwareVideo.stream(p, index, codec)
    return MpvSource(codec, stream.profile, stream.bits, p.getInt(key + "dolby-vision-profile")?.takeIf { it > 0 },
        p.getInt(key + "demux-rotation") ?: 0, videos.first { it.first == index }.third) to stream
}
