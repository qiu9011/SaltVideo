@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.salt.video

import androidx.media3.common.text.Cue

internal sealed interface Outcome {
    data object Ended : Outcome
    data class Failed(val message: String, val videoDecoder: Boolean) : Outcome
    data object NativeDolby : Outcome
    data object RangeRejected : Outcome
}

// Turns the callbacks of one backend into state, and at most one of them into an
// outcome. What happens next is decided by the session.
internal class DecoderEvents(
    private val attempt: PlaybackAttempts.Attempt,
    private val playback: PlaybackState,
    private val item: PlaybackItem,
    private val plan: BackendPlan,
    private val label: String,
    private var policy: HdrPolicy,
    private val debug: Boolean,
    private val conclude: (Outcome) -> Unit
) : PlaybackEvents {
    var backend: BackendPlayer? = null
    private val restore = item.choices.restore(item.awaitingSubtitle)
    private val direct = plan.route.directPlane(plan.toneMap)
    private val state get() = playback.state
    private var range: DynamicRange? = null
    private val active get() = attempt.active

    override fun ready(duration: Long, position: Long) {
        if (!active) return
        playback.loaded = true
        playback.publish(state.copy(loading = false, duration = duration.coerceAtLeast(0), position = position.coerceAtLeast(0)))
        playback.save()
    }

    override fun buffering() {
        if (active) playback.publish(state.copy(loading = true, position = playback.position()))
    }

    override fun ended() {
        if (!attempt.finish()) return
        if (debug) backend?.frameStats()?.let { android.util.Log.d("SaltPlayback", it) }
        playback.save(true)
        playback.loaded = false
        conclude(Outcome.Ended)
    }

    override fun failed(message: String, videoDecoder: Boolean) {
        if (attempt.finish()) conclude(Outcome.Failed(message, videoDecoder))
    }

    override fun rendered() { if (active) playback.state = state.copy(rendered = true) }
    override fun videoSize(width: Int, height: Int, aspect: Float) {
        if (active && width > 0 && height > 0 && aspect.isFinite() && aspect > 0)
            playback.state = state.copy(videoWidth = width, videoHeight = height, aspect = aspect)
    }

    override fun tracks(tracks: List<Track>) {
        if (!active) return
        playback.state = state.copy(tracks = tracks, subtitlePlane =
            direct && tracks.any { it.kind == "sub" && it.selected })
        item.choices.reconcile(restore, tracks, ::select)
        // From here on the remembered choices include the sidecar.
        if (tracks.any { it.external }) item.awaitingSubtitle = false
    }
    override fun cues(cues: List<Cue>) { if (active) playback.state = state.copy(cues = cues) }
    override fun preferNativeDolby() {
        if (!direct || !attempt.finish()) return
        item.range = DynamicRange.DOLBY
        conclude(Outcome.NativeDolby)
    }
    override fun dynamicRange(range: DynamicRange) {
        if (!active) return
        this.range = range
        item.range = range
        if (direct && !policy.permits(range)) {
            if (attempt.finish()) conclude(Outcome.RangeRejected)
        } else describe(range)
    }
    override fun info(info: String, hdr: Boolean) {
        if (!active) return
        playback.state = state.copy(info = info, hdr = hdr)
        if (debug) android.util.Log.d("SaltPlayback", "${state.playbackRoute} · $info")
    }

    // The HDR setting changed without touching this backend.
    fun policy(next: HdrPolicy) {
        policy = next
        if (active) range?.let(::describe)
    }

    private fun describe(range: DynamicRange) {
        val detail = when {
            plan.route == PlaybackRoute.EXO2 -> policy.description(range)
            range == DynamicRange.SDR -> ""
            else -> "${range.label} 输入"
        }
        playback.state = state.copy(playbackRoute = if (detail.isBlank()) label else "$label · $detail")
    }

    fun select(kind: String, id: Int) {
        restore.cancel(kind)
        if (kind == "sub") playback.state = state.copy(cues = emptyList())
        backend?.select(kind, id)
    }
}
