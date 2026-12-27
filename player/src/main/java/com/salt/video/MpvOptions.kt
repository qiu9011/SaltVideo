package com.salt.video

import com.edde746.mpv.MpvException
import com.edde746.mpv.MpvPlayer

internal fun mpvThreads(cores: Int, constrained: Boolean): Int =
    (cores.coerceAtLeast(1) - 1).coerceIn(1, if (constrained) 3 else 6)

internal fun mpvCache(limited: Boolean) = if (limited) "16MiB" else "48MiB"

// The plane shows late frames at the next vsync by itself. "decoder" lets MediaCodec shed
// unreferenced frames when behind; a software decoder would mistime them.
internal fun mpvFramedrop(direct: Boolean, limited: Boolean) = if (direct || limited) "decoder+vo" else "vo"

internal data class MpvOption(val name: String, val value: String, val required: Boolean = false)

internal fun mpvOptions(mode: MpvMode, toSdr: Boolean, limited: Boolean, threads: Int, remote: Boolean,
    position: Long, speed: Double, pitch: Boolean): List<MpvOption> = buildList {
    fun set(name: String, value: String) = add(MpvOption(name, value))
    fun need(name: String, value: String) = add(MpvOption(name, value, true))
    val direct = mode == MpvMode.DIRECT
    set("config", "no")
    set("load-scripts", "no")
    set("ytdl", "no")
    set("sub-auto", "no")
    set("audio-file-auto", "no")
    need("idle", "yes")
    need("pause", "yes")
    need("vo", if (direct) "mediacodec" else "gpu")
    need("gpu-context", "android")
    need("gpu-api", "opengl")
    need("hwdec", when (mode) {
        MpvMode.DIRECT -> "mediacodec"
        MpvMode.TONE_MAP -> "mediacodec-copy"
        MpvMode.SOFTWARE -> "no"
    })
    set("hwdec-codecs", HARDWARE_CODECS.joinToString(","))
    // Dolby output belongs to Media3. Here the HDR10/HLG base layer must reach a plain
    // HEVC decoder; a Dolby decoder without a Dolby display converts it arbitrarily.
    set("vd-lavc-o", "dolby_vision=0")
    set("vd-lavc-threads", threads.toString())
    set("framedrop", mpvFramedrop(direct, limited))
    set("interpolation", "no")
    set("deband", "no")
    for (scaler in listOf("scale", "cscale", "dscale")) set(scaler, "bilinear")
    set("network-timeout", "12")
    if (remote) set("cache", "yes")
    set("demuxer-max-bytes", mpvCache(limited))
    set("demuxer-max-back-bytes", "8MiB")
    set("slang", "zh,chi,zho,en")
    set("sub-font", "sans-serif")
    set("sub-codepage", "auto")
    set("sub-ass", "yes")
    // "yes" ignores sub-scale for ASS, leaving the size control without effect.
    set("sub-ass-override", "scale")
    set("sub-font-size", "38")
    set("sub-outline-size", "2")
    set("sub-shadow-offset", "1")
    set("sub-pos", "95")
    for ((name, value) in mpvToneMap(DynamicRange.PQ, limited)) set(name, value)
    set("audio-pitch-correction", if (pitch) "yes" else "no")
    set("speed", speed.toString())
    if (position > 0) set("start", (position / 1000.0).toString())
    if (toSdr) {
        need("target-prim", "bt.709")
        need("target-trc", "bt.1886")
        set("target-peak", "203")
    }
}

// A renamed or removed tuning option must not stop playback; a missing output must.
internal fun applyMpvOptions(options: List<MpvOption>, set: (String, String) -> Unit) {
    for (option in options) try {
        set(option.name, option.value)
    } catch (failure: MpvException) {
        if (option.required) throw failure
    }
}

internal fun MpvPlayer.tune(name: String, value: String) = try {
    setProperty(name, value)
    true
} catch (_: MpvException) { false }

internal object FontCache {
    private var prepared = false
    fun ensure(cache: java.io.File) {
        if (prepared) return
        prepared = runCatching {
            val root = java.io.File(cache, "mpv-fonts")
            check(root.isDirectory || root.mkdirs())
            android.system.Os.setenv("XDG_CACHE_HOME", root.path, false)
            true
        }.getOrDefault(false)
    }
}
