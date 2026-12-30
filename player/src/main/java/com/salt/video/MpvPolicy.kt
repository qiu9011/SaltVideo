package com.salt.video

import com.edde746.mpv.MpvError

internal enum class MpvMode { DIRECT, TONE_MAP, SOFTWARE }

internal data class MpvSource(
    val codec: String, val profile: String = "", val bits: Int = 0,
    val dolby: Int? = null, val rotation: Int = 0, val still: Boolean = false
) {
    // The transfer is unknown before decoding. Only streams that cannot carry HDR may
    // use the driver's own YUV conversion; the rest keep exact 10-bit planes.
    val mayBeHdr get() = bits >= 10 || dolby != null || codec !in setOf("h264", "mpeg2video", "vp8") && bits == 0 &&
        (codec != "hevc" || !profile.startsWith("main"))
}

internal sealed interface MpvPlan {
    data object Native : MpvPlan
    data class Reject(val message: String) : MpvPlan
    data class Play(val vo: String, val hwdec: String) : MpvPlan
}

private const val INTEROP = "mediacodec,mediacodec-copy"

// Every Dolby profile but 5 carries a base layer the plain decoder can show. Profile 5
// needs its RPU: a platform Dolby decoder, or software frames reshaped by gpu-next.
// vo=mediacodec cannot rotate, so phone portraits go through GLES.
internal fun mpvPlan(
    mode: MpvMode, source: MpvSource, hardware: Boolean?, dolbyDisplay: Boolean, dolbyDecoder: Boolean
): MpvPlan {
    val hdrSafe = if (source.mayBeHdr) "mediacodec-copy" else INTEROP
    return when {
        source.still -> MpvPlan.Play("gpu", "no")
        mode == MpvMode.DIRECT && source.dolby != null && dolbyDisplay -> MpvPlan.Native
        source.dolby == 5 -> when {
            mode != MpvMode.DIRECT -> MpvPlan.Play("gpu-next", "no")
            dolbyDecoder -> MpvPlan.Native
            else -> MpvPlan.Reject("没有可用的杜比视界解码器")
        }
        mode == MpvMode.SOFTWARE -> MpvPlan.Play("gpu", "no")
        mode == MpvMode.TONE_MAP -> MpvPlan.Play("gpu", if (hardware == false) "no" else hdrSafe)
        hardware == false -> MpvPlan.Reject("没有可用的硬件解码器")
        source.rotation % 360 != 0 -> MpvPlan.Play("gpu", hdrSafe)
        else -> MpvPlan.Play("mediacodec", "mediacodec")
    }
}

// The direct video plane only accepts non-copying MediaCodec buffers. FFmpeg
// may keep audio running after choosing a CPU decoder with no drawable surface.
internal fun mpvNeedsGpu(direct: Boolean, hw: String?, hasVideo: Boolean) =
    direct && hasVideo && hw != "mediacodec"

// Some AV1 decoders tag only sequence-header frames as HDR and scan the rest out as SDR.
internal fun mpvLostHdr(direct: Boolean, codec: String?, seen: Boolean, gamma: String?) =
    direct && codec == "av1" && seen && gamma != null && mpvInputRange(false, gamma) == DynamicRange.SDR

internal fun mpvWantsPq(direct: Boolean, range: DynamicRange, display: Set<DynamicRange>?) =
    !direct && (range == DynamicRange.PQ || range == DynamicRange.HLG) && display?.contains(DynamicRange.PQ) == true

// PQ peaks vary per title and are often untagged, so follow the measured peak. HLG is
// relative with a fixed nominal peak: measuring it only makes brightness breathe.
internal fun mpvToneMap(range: DynamicRange, limited: Boolean): Map<String, String> =
    if (limited || range == DynamicRange.HLG) mapOf("tone-mapping" to "mobius", "hdr-compute-peak" to "no")
    else mapOf("tone-mapping" to "bt.2390", "hdr-compute-peak" to "auto")

// Authored layouts (ASS, PGS) keep their own margins unless the controls would cover them.
internal fun mpvSubtitlePosition(codec: String?, controls: Boolean) = when {
    controls -> 78
    codec in setOf("ass", "ssa", "hdmv_pgs_subtitle", "dvd_subtitle", "dvb_subtitle", "xsub") -> 100
    else -> 95
}

internal data class MpvFailure(val message: String, val video: Boolean = false)

// Only a video failure may trigger the software route. Decoding network, permission
// or audio failures again in software repeats them at a higher cost.
internal fun mpvFailure(error: MpvError?, direct: Boolean, hasVideo: Boolean, remote: Boolean) = when (error) {
    MpvError.VoInitFailed -> MpvFailure("视频输出初始化失败", true)
    MpvError.AoInitFailed -> MpvFailure("音频输出初始化失败")
    MpvError.LoadingFailed -> MpvFailure(if (remote) "网络媒体读取失败，请检查连接" else "媒体读取失败，请检查文件或授权")
    MpvError.UnknownFormat, MpvError.Unsupported -> MpvFailure("无法识别媒体格式")
    MpvError.NothingToPlay ->
        if (direct && hasVideo) MpvFailure("硬件解码没有输出画面", true) else MpvFailure("没有可播放的音视频")
    else -> MpvFailure("mpv 播放失败")
}

// mpv reports a dropped connection as a normal end of file. The slack covers
// containers with a slightly wrong duration and the sampling interval.
internal fun mpvEarlyEnd(remote: Boolean, position: Long, duration: Long, speed: Double) =
    remote && duration > 0 && duration - position > maxOf(15_000L, (6_000 * speed).toLong(), duration / 50)

internal data class SeekStep(val ms: Long, val exact: Boolean)

// One native seek at a time. A lone seek is exact; a burst previews keyframes and
// finishes with one exact seek to the last target. Confined to the command lane.
internal class SeekMerger(private val quiet: Long = 250L, private val patience: Long = 2_000L) {
    private var target: Long? = null
    private var active: SeekStep? = null
    private var requested = Long.MIN_VALUE / 2
    private var issued = 0L
    val idle get() = target == null
    val unsettled get() = target != null && active == null

    fun request(ms: Long, now: Long): SeekStep? {
        val burst = now - requested < quiet
        requested = now
        target = ms
        if (active != null && now - issued < patience) return null
        return issue(ms, !burst, now)
    }

    fun landed(now: Long): SeekStep? {
        val done = active ?: return null
        active = null
        if (done.exact && done.ms == target) target = null
        val next = target ?: return null
        return if (now - requested >= quiet) issue(next, true, now) else null
    }

    fun settle(now: Long): SeekStep? {
        val next = target ?: return null
        if (now - requested < quiet || active != null) return null
        return issue(next, true, now)
    }

    fun clear() { target = null; active = null }

    private fun issue(ms: Long, exact: Boolean, now: Long): SeekStep {
        issued = now
        return SeekStep(ms, exact).also { active = it }
    }
}

// A wedged MediaCodec reports nothing at all. Count only while a frame is due and
// packets are waiting, so pauses and slow networks never look like a dead decoder.
internal class StallWatch(private val limit: Long = 10_000L) {
    private var position = -1L
    private var since = 0L
    fun stuck(position: Long, now: Long, due: Boolean, cached: () -> Double?): Boolean {
        if (position != this.position || !due || (cached() ?: 0.0) < .5) {
            this.position = position
            since = now
            return false
        }
        return now - since >= limit
    }
}

// libmpv exposes drops but no presented-frame counter. Derive the rate from media time
// actually advanced, minus drops, and label it an estimate wherever it is shown.
internal class FrameMeter {
    private var position = -1L
    private var at = 0L
    private var drops = 0
    var rate: Double? = null
        private set
    var frames = 0.0
        private set

    fun reset() { position = -1; rate = null }
    fun observe(position: Long, now: Long, drops: Int, fps: Double?) {
        val elapsed = now - at
        val media = position - this.position
        rate = if (this.position < 0 || fps == null || elapsed <= 0 || media < 0 || media > elapsed * 8) null
        else {
            val shown = (media * fps / 1000 - (drops - this.drops).coerceAtLeast(0)).coerceAtLeast(0.0)
            frames += shown
            shown * 1000 / elapsed
        }
        this.position = position
        at = now
        this.drops = drops
    }
}

// Input and output are kept apart: a 10-bit PQ source shown on a GLES plane is not a PQ output.
internal fun mpvOutputLabel(direct: Boolean, hw: String?, range: DynamicRange, targetGamma: String?): String = when {
    hw == "mediacodec" && direct -> "Surface 直出"
    direct -> "等待直出"
    range == DynamicRange.SDR -> "GPU 合成"
    targetGamma == "pq" -> "GPU 合成 · 10bit PQ 输出"
    else -> "GPU 合成 · SDR 输出"
}

internal fun mpvSummary(
    hw: String?, label: String, bits: Int?, video: String?, audio: String?,
    dolby: Int?, decoder: String?, hdrProfile: Boolean?, hdr: Boolean,
): String = listOfNotNull(hw ?: "FFmpeg", label, bits?.let { "${it}bit 输入" }, video, audio,
    dolby?.let { if (it == 5) "杜比视界 5 重建" else "杜比视界 $it 基础层" },
    decoder?.let { "候选 $it" }, if (hdr && hdrProfile == false) "解码器未声明 HDR10 档次" else null,
).joinToString(" · ")

// Snapshot the worker's counters. Only format them when the info panel or a log asks.
internal class MpvStats(output: String, source: Double?, meter: FrameMeter, decoder: Int, late: Int, direct: Boolean) {
    private val rate = meter.rate
    private val frames = meter.frames.toLong()
    val label by lazy {
        fun fps(value: Double) = String.format(java.util.Locale.ROOT, "%.2f", value).trimEnd('0').trimEnd('.')
        listOfNotNull("mpv · $output", source?.let { "片源 ${fps(it)} fps" },
            rate?.let { "送显约 ${fps(it)} fps" }, frames.takeIf { it >= 1 }?.let { "累计约 $it 帧" },
            "解码丢弃 $decoder 帧", (if (direct) "迟到" else "渲染丢弃") + " $late 帧").joinToString(" · ")
    }
}
