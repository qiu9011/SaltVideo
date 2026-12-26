@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.salt.video

import android.content.Context
import android.media.MediaCodecInfo.CodecProfileLevel
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.provider.OpenableColumns
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.CodecSpecificDataUtil
import androidx.media3.common.util.MediaFormatUtil
import java.util.Locale

internal data class VideoInfoFile(
    val bytes: Long? = null,
    val mime: String? = null,
    val tracks: List<MediaFormat> = emptyList(),
    val mp4: List<Mp4Track> = emptyList()
)

// Use a descriptor instead of setDataSource(context, uri, ...) to prevent a URL fallback.
internal fun readVideoInfo(context: Context, uri: Uri): VideoInfoFile {
    if (uri.scheme !in listOf("content", "file")) return VideoInfoFile()
    val resolver = context.contentResolver
    var bytes: Long? = null
    val tracks = mutableListOf<MediaFormat>()
    var mp4 = emptyList<Mp4Track>()
    val mime = runCatching { resolver.getType(uri) }.getOrNull()
    runCatching {
        resolver.openAssetFileDescriptor(uri, "r")?.use { fd ->
            bytes = fd.length.takeIf { it > 0 }
            bytes?.let { length ->
                mp4 = runCatching {
                    Mp4Info(length) { offset, dest, size ->
                        android.system.Os.pread(fd.fileDescriptor, dest, 0, size, fd.startOffset + offset)
                    }.tracks()
                }.getOrDefault(emptyList())
            }
            val extractor = MediaExtractor()
            try {
                if (fd.declaredLength < 0) extractor.setDataSource(fd.fileDescriptor)
                else extractor.setDataSource(fd.fileDescriptor, fd.startOffset, fd.declaredLength)
                for (i in 0 until extractor.trackCount) tracks.add(extractor.getTrackFormat(i))
            } finally {
                extractor.release()
            }
        }
    }
    if (bytes == null && uri.scheme == "content") {
        bytes = runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use {
                if (it.moveToFirst()) it.getLong(0).takeIf { size -> size > 0 } else null
            }
        }.getOrNull()
    }
    return VideoInfoFile(bytes, mime, tracks, mp4)
}

private fun MediaFormat.number(key: String) = getNumber(key)?.toInt()?.takeIf { it > 0 }

private fun profileName(format: Format, extra: MediaFormat?): String? {
    val profile = extra?.number(MediaFormat.KEY_PROFILE)
        ?: extra?.number(MediaFormat.KEY_AAC_PROFILE)
        ?: runCatching { CodecSpecificDataUtil.getMediaCodecProfileAndLevel(format)?.profile }.getOrNull()
        ?: return null
    return when (format.sampleMimeType) {
        MimeTypes.VIDEO_H264 -> when (profile) {
            CodecProfileLevel.AVCProfileBaseline -> "Baseline"
            CodecProfileLevel.AVCProfileConstrainedBaseline -> "Constrained Baseline"
            CodecProfileLevel.AVCProfileMain -> "Main"
            CodecProfileLevel.AVCProfileExtended -> "Extended"
            CodecProfileLevel.AVCProfileHigh -> "High"
            CodecProfileLevel.AVCProfileConstrainedHigh -> "Constrained High"
            CodecProfileLevel.AVCProfileHigh10 -> "High 10"
            CodecProfileLevel.AVCProfileHigh422 -> "High 4:2:2"
            CodecProfileLevel.AVCProfileHigh444 -> "High 4:4:4"
            else -> null
        }
        MimeTypes.VIDEO_H265 -> when (profile) {
            CodecProfileLevel.HEVCProfileMain -> "Main"
            CodecProfileLevel.HEVCProfileMain10 -> "Main 10"
            CodecProfileLevel.HEVCProfileMain10HDR10 -> "Main 10 · HDR10"
            CodecProfileLevel.HEVCProfileMain10HDR10Plus -> "Main 10 · HDR10+"
            CodecProfileLevel.HEVCProfileMainStill -> "Main Still Picture"
            else -> null
        }
        MimeTypes.AUDIO_AAC -> when (profile) {
            CodecProfileLevel.AACObjectMain -> "Main"
            CodecProfileLevel.AACObjectLC -> "LC"
            CodecProfileLevel.AACObjectHE -> "HE-AAC"
            CodecProfileLevel.AACObjectHE_PS -> "HE-AAC v2"
            CodecProfileLevel.AACObjectLD -> "LD"
            CodecProfileLevel.AACObjectELD -> "ELD"
            CodecProfileLevel.AACObjectXHE -> "xHE-AAC"
            else -> null
        }
        else -> null
    }
}

internal fun codecName(mime: String?) = when (mime) {
    MimeTypes.VIDEO_H264 -> "H.264 / AVC"
    MimeTypes.VIDEO_H265 -> "H.265 / HEVC"
    MimeTypes.VIDEO_DOLBY_VISION -> "Dolby Vision"
    MimeTypes.VIDEO_AV1 -> "AV1"
    MimeTypes.VIDEO_VP9 -> "VP9"
    MimeTypes.VIDEO_VP8 -> "VP8"
    MimeTypes.AUDIO_AAC -> "AAC (Advanced Audio Coding)"
    MimeTypes.AUDIO_AC3 -> "AC-3 / Dolby Digital"
    MimeTypes.AUDIO_E_AC3 -> "E-AC-3 / Dolby Digital Plus"
    MimeTypes.AUDIO_E_AC3_JOC -> "Dolby Digital Plus · JOC"
    MimeTypes.AUDIO_TRUEHD -> "Dolby TrueHD"
    MimeTypes.AUDIO_MPEG -> "MP3"
    MimeTypes.AUDIO_RAW -> "PCM"
    MimeTypes.APPLICATION_MEDIA3_CUES -> "内嵌字幕"
    MimeTypes.APPLICATION_SUBRIP -> "SRT"
    MimeTypes.TEXT_SSA -> "SSA / ASS"
    MimeTypes.TEXT_VTT -> "WebVTT"
    else -> mime?.substringAfter('/')?.uppercase(Locale.ROOT)
}

internal data class VideoInfoSection(val name: String, val rows: List<Pair<String, String>>)

private fun infoSection(name: String, content: MutableMap<String, String?>.() -> Unit): VideoInfoSection {
    val rows = linkedMapOf<String, String?>().apply(content)
    return VideoInfoSection(name, rows.mapNotNull { (key, value) ->
        value?.takeIf { it.isNotBlank() }?.let { key to it }
    })
}

private val safeMime = Regex("[a-zA-Z0-9.+_-]+/[a-zA-Z0-9.+_-]+")
private val safeCodec = Regex("[a-zA-Z0-9._+, -]{1,128}")

private data class InfoTrack(val format: Format, val extra: MediaFormat?, val mp4: Mp4Track? = null) {
    val duration = extra?.getNumber(MediaFormat.KEY_DURATION)?.toLong()?.takeIf { it > 0 }?.div(1000)
    val rate = infoTotalRate(mp4?.bytes, duration ?: 0)
        ?: format.averageBitrate.takeIf { it > 0 }?.toLong()
        ?: extra?.number(MediaFormat.KEY_BIT_RATE)?.toLong()

    fun section(index: Int, estimatedRate: Long?, fileBytes: Long?) = infoSection("串流 #${index + 1}") {
        val mime = format.sampleMimeType?.takeIf { safeMime.matches(it) }
        this["类型"] = when {
            MimeTypes.isVideo(mime) -> "视频"
            MimeTypes.isAudio(mime) -> "音频"
            MimeTypes.isText(mime) -> "字幕"
            MimeTypes.isImage(mime) -> "图片"
            else -> "其他"
        }
        this["编码"] = if (mime == MimeTypes.APPLICATION_MEDIA3_CUES) "字幕文本或图像" else codecName(mime)
        this["配置"] = mp4?.dolby ?: profileName(format, extra)
        this["编码标识"] = format.codecs?.takeIf { safeCodec.matches(it) }
        this["时长"] = duration?.let(::infoDuration)
        if (fileBytes != null && fileBytes > 0) mp4?.bytes?.let {
            this["流大小"] = infoSize(it) + String.format(Locale.ROOT, "（%.1f%%）", 100.0 * it / fileBytes)
        }
        if (MimeTypes.isVideo(mime)) {
            val w = format.width.takeIf { it > 0 } ?: extra?.number(MediaFormat.KEY_WIDTH)
            val h = format.height.takeIf { it > 0 } ?: extra?.number(MediaFormat.KEY_HEIGHT)
            if (w != null && h != null) this["分辨率"] = "$w × $h"
            val fps = format.frameRate.takeIf { it > 0 } ?: extra?.getNumber(MediaFormat.KEY_FRAME_RATE)?.toFloat()
            this["帧率"] = fps?.takeIf { it > 0 && it.isFinite() }?.let { String.format(Locale.ROOT, "%.3f FPS", it) }
            if (rate != null && w != null && h != null && fps != null && fps > 0 && fps.isFinite()) {
                this["每像素每帧"] = String.format(Locale.ROOT, "%.3f bit", rate.toDouble() / w / h / fps)
            }
            this["色度抽样"] = mp4?.chroma
            this["旋转"] = format.rotationDegrees.takeIf { it > 0 }?.let { "$it°" }
            val color = format.colorInfo
            this["色彩标准"] = when (color?.colorSpace?.takeIf { it > 0 } ?: extra?.number(MediaFormat.KEY_COLOR_STANDARD)) {
                C.COLOR_SPACE_BT709 -> "BT.709"
                C.COLOR_SPACE_BT601, MediaFormat.COLOR_STANDARD_BT601_NTSC -> "BT.601"
                C.COLOR_SPACE_BT2020 -> "BT.2020"
                else -> null
            }
            this["色彩范围"] = when (color?.colorRange?.takeIf { it > 0 } ?: extra?.number(MediaFormat.KEY_COLOR_RANGE)) {
                C.COLOR_RANGE_FULL -> "全范围"
                C.COLOR_RANGE_LIMITED -> "有限范围"
                else -> null
            }
            this["传输特性"] = when (color?.colorTransfer?.takeIf { it > 0 } ?: extra?.number(MediaFormat.KEY_COLOR_TRANSFER)) {
                C.COLOR_TRANSFER_LINEAR -> "线性"
                C.COLOR_TRANSFER_SDR -> "SDR"
                C.COLOR_TRANSFER_ST2084 -> "PQ · SMPTE ST 2084"
                C.COLOR_TRANSFER_HLG -> "HLG"
                C.COLOR_TRANSFER_SRGB -> "sRGB"
                else -> null
            }
            this["亮度位深"] = (color?.lumaBitdepth?.takeIf { it > 0 } ?: mp4?.lumaDepth)?.let { "$it 位" }
            this["色度位深"] = (color?.chromaBitdepth?.takeIf { it > 0 } ?: mp4?.chromaDepth)?.let { "$it 位" }
        }
        if (MimeTypes.isAudio(mime)) {
            val channels = format.channelCount.takeIf { it > 0 } ?: extra?.number(MediaFormat.KEY_CHANNEL_COUNT)
            this["声道"] = when (channels) {
                1 -> "单声道"
                2 -> "立体声 · 2 声道"
                null -> null
                else -> "$channels 声道"
            }
            val hz = format.sampleRate.takeIf { it > 0 } ?: extra?.number(MediaFormat.KEY_SAMPLE_RATE)
            this["采样率"] = hz?.let { "$it Hz" }
        }
        this["码率"] = rate?.let(::infoRate) ?: estimatedRate?.let { "约 ${infoRate(it)}（估算）" }
        this["峰值码率"] = format.peakBitrate.takeIf { it > 0 }?.let { infoRate(it.toLong()) }
        this["语言"] = infoLanguage(format.language) ?: infoLanguage(extra?.getString(MediaFormat.KEY_LANGUAGE))
        if (format.selectionFlags and C.SELECTION_FLAG_DEFAULT != 0) this["默认轨道"] = "是"
    }
}

// Match on actual track IDs where possible. Don't mix metadata between indistinguishable audio tracks.
private fun infoTracks(formats: List<Format>, file: VideoInfoFile): List<InfoTrack> {
    if (formats.isEmpty()) return file.tracks.mapNotNull {
        runCatching { InfoTrack(MediaFormatUtil.createFormatFromMediaFormat(it), it) }.getOrNull()
    }
    fun kind(f: Format) = when {
        MimeTypes.isVideo(f.sampleMimeType) -> "vide"
        MimeTypes.isAudio(f.sampleMimeType) -> "soun"
        else -> null
    }
    val remaining = file.tracks.toMutableList()
    return formats.map { format ->
        val matches = remaining.filter { it.getString(MediaFormat.KEY_MIME) == format.sampleMimeType }
        val extra = matches.singleOrNull { it.number(MediaFormat.KEY_TRACK_ID)?.toString() == format.id && format.id != null }
            ?: matches.singleOrNull()?.takeIf { formats.count { f -> f.sampleMimeType == format.sampleMimeType } == 1 }
        if (extra != null) remaining.remove(extra)
        val candidates = file.mp4.filter { it.kind == kind(format) }
        val id = extra?.number(MediaFormat.KEY_TRACK_ID) ?: format.id?.toIntOrNull()
        val table = candidates.singleOrNull { it.id == id }
            ?: candidates.singleOrNull()?.takeIf { formats.count { f -> kind(f) == kind(format) } == 1 }
        InfoTrack(format, extra, table)
    }
}

internal fun videoInfoSections(clip: Clip, durationMs: Long, info: String, formats: List<Format>, file: VideoInfoFile) = buildList {
    val tracks = infoTracks(formats, file)
    val duration = durationMs.takeIf { it > 0 } ?: tracks.mapNotNull { it.duration }.maxOrNull() ?: 0L
    val total = infoTotalRate(file.bytes, duration)
    val local = clip.uri.startsWith("content://") || clip.uri.startsWith("file:")
    add(infoSection("文件") {
        this["名称"] = if (local) clip.title else "网络媒体"
        this["封装类型"] = (formats.firstNotNullOfOrNull { it.containerMimeType } ?: file.mime)?.takeIf { safeMime.matches(it) }
        this["文件大小"] = file.bytes?.let(::infoSize)
        this["时长"] = duration.takeIf { it > 0 }?.let(::infoDuration)
        this["总平均码率"] = total?.let { "约 ${infoRate(it)}（估算）" }
        this["当前解码器"] = info.split(" · ").filter { safeCodec.matches(it) || safeMime.matches(it) }.joinToString(" · ")
    })
    val unknownRate = tracks.singleOrNull { it.rate == null && MimeTypes.isVideo(it.format.sampleMimeType) }
    val estimate = total?.takeIf {
        tracks.count { MimeTypes.isVideo(it.format.sampleMimeType) } == 1 &&
            tracks.all { t -> t === unknownRate || (MimeTypes.isAudio(t.format.sampleMimeType) && t.rate != null) }
    }?.minus(tracks.sumOf { it.rate ?: 0L })?.takeIf { it > 0 }
    tracks.forEachIndexed { index, track ->
        add(track.section(index, estimate.takeIf { track === unknownRate }, file.bytes))
    }
}
