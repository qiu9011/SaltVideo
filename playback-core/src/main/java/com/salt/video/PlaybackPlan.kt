package com.salt.video

data class Track(val id: Int, val kind: String, val name: String, val selected: Boolean, val external: Boolean = false)

enum class PlaybackRoute(val label: String) {
    EXO2("GSY · Exo2 · Media3"),
    MPV_HARDWARE("GSY · mpv · 硬解优先"),
    MPV_SOFTWARE("GSY · mpv · FFmpeg 软解");

    fun directPlane(toneMap: Boolean) = this == MPV_HARDWARE && !toneMap

    fun retry(videoFailure: Boolean, fallback: Boolean): PlaybackRoute? =
        if (this != MPV_SOFTWARE && videoFailure && fallback) MPV_SOFTWARE else null

    companion object {
        fun initial(preferMpv: Boolean, hardware: Boolean) = when {
            !preferMpv -> EXO2
            hardware -> MPV_HARDWARE
            else -> MPV_SOFTWARE
        }
    }
}

fun nextQueueIndex(index: Int, count: Int, delta: Int): Int? =
    (index.toLong() + delta).takeIf { index in 0 until count && it in 0L until count.toLong() }?.toInt()

// Track IDs are local to one backend. Prefer an exact label; fall back to stream order
// when different decoders describe the same stream with different codec names.
class TrackRestore(previous: List<Track>, loadExternal: Boolean, keepSubtitles: Boolean) {
    private val audio = previous.filter { it.kind == "audio" }
    private val subs = previous.filter { it.kind == "sub" && !it.external }
    private var restoreAudio = audio.any { it.selected }
    private var restoreSub = loadExternal || keepSubtitles && previous.any { it.kind == "sub" }
    private val external = loadExternal || previous.any { it.kind == "sub" && it.external && it.selected }

    fun cancel(kind: String) {
        if (kind == "audio") restoreAudio = false
        if (kind == "sub") restoreSub = false
    }

    fun apply(tracks: List<Track>, select: (String, Int) -> Unit) {
        fun match(prior: List<Track>, available: List<Track>): Track? {
            val index = prior.indexOfFirst { it.selected }
            val previous = prior.getOrNull(index) ?: return null
            return available.singleOrNull { it.name == previous.name }
                ?: available.getOrNull(index)?.takeIf { available.size == prior.size }
        }
        if (restoreAudio) match(audio, tracks.filter { it.kind == "audio" })?.let {
            restoreAudio = false
            if (!it.selected) select("audio", it.id)
        }
        if (!restoreSub) return
        val available = tracks.filter { it.kind == "sub" }
        if (available.isEmpty()) return
        if (!external && subs.none { it.selected }) {
            restoreSub = false
            select("sub", -1)
            return
        }
        val target = if (external) available.firstOrNull { it.external }
            else match(subs, available.filterNot { it.external })
        target?.let {
            restoreSub = false
            if (!it.selected) select("sub", it.id)
        }
    }
}

// A Matroska extractor may drop an unknown video codec but still expose audio.
// Exclude playlists and audio files, for which an audio-only period is expected.
fun videoContainer(title: String) =
    title.substringAfterLast('.', "").lowercase() in setOf("mkv", "mp4", "mov", "webm", "avi", "m4v")

// Main-thread only. A terminal event consumes the right to schedule a transition,
// while a newer command also invalidates transitions already in the main queue.
class PlaybackAttempts {
    private var latest: Attempt? = null
    val active get() = latest?.active == true
    fun begin() = Attempt().also { latest = it }
    fun invalidate() { latest = null }
    inner class Attempt internal constructor() {
        private var terminal = false
        val current get() = latest === this
        val active get() = current && !terminal
        fun finish(): Boolean {
            if (!active) return false
            terminal = true
            return true
        }
    }
}

class StreamChoices {
    private var audio = emptyList<Track>()
    private var subtitles = emptyList<Track>()
    fun observe(tracks: List<Track>) {
        tracks.filter { it.kind == "audio" }.takeIf { it.any(Track::selected) }?.let { audio = it }
        tracks.filter { it.kind == "sub" }.takeIf { it.isNotEmpty() }?.let { subtitles = it }
    }
    fun reconcile(restore: TrackRestore, tracks: List<Track>, select: (String, Int) -> Unit) {
        observe(tracks)
        restore.apply(tracks) { kind, id ->
            choose(kind, id, tracks)
            select(kind, id)
        }
    }
    fun choose(kind: String, id: Int, tracks: List<Track>) {
        observe(tracks.filter { it.kind == kind }.map { it.copy(selected = it.id == id) })
    }
    fun restore(loadExternal: Boolean) = TrackRestore(audio + subtitles, loadExternal, !loadExternal)
    fun removeExternal() { subtitles = subtitles.filterNot { it.external } }
}
