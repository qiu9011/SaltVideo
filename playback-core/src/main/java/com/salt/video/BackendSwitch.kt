package com.salt.video

data class PlaybackSettings(val preferMpv: Boolean, val hardware: Boolean, val hdr: Boolean) {
    val route get() = PlaybackRoute.initial(preferMpv, hardware)
}

// What is known about the current item. The defaults mean "not reported yet" and
// must stay on the side that rebuilds, so an unknown never hides a changed setting.
data class SourceTraits(
    val video: Boolean = true,
    val sdr: Boolean = false,
    // The display cannot take this range even while HDR output is allowed.
    val rejected: Boolean = false,
    val nativeDolby: Boolean = false,
    // Media3 has both permitted and forbidden ranges to choose from.
    val mixedRanges: Boolean = true
)

// toneMap is an mpv input. Media3 instead takes the two preferences directly.
data class BackendPlan(
    val route: PlaybackRoute, val toneMap: Boolean = false,
    val hardware: Boolean = true, val hdr: Boolean = true
) {
    // Drop every input that cannot change what this item looks or sounds like.
    internal fun effective(source: SourceTraits) = when {
        !source.video -> BackendPlan(if (route == PlaybackRoute.EXO2) route else PlaybackRoute.MPV_SOFTWARE)
        route == PlaybackRoute.EXO2 -> copy(hdr = hdr || !source.mixedRanges)
        else -> copy(toneMap = toneMap && !source.sdr)
    }
}

// Chooses the backend for one queue item. Main-thread only. Automatic moves never
// revisit a plan, so any chain of fallbacks ends; only a user action starts a new chain.
class BackendSwitch(settings: PlaybackSettings, source: SourceTraits = SourceTraits()) {
    var settings = settings
        private set
    private val broken = mutableSetOf<PlaybackRoute>()
    private var fellBack = false
    var plan = design(settings.route, settings, source)
        private set
    private val tried = mutableSetOf(plan.route to plan.toneMap)

    // null keeps the running backend.
    fun change(next: PlaybackSettings, source: SourceTraits): BackendPlan? {
        val target = target(next, source)
        if (target.effective(source) != plan.effective(source)) return restart(next, target)
        settings = next
        return null
    }

    // After an error or the end there is no backend to keep.
    fun replay(next: PlaybackSettings, source: SourceTraits) = restart(next, target(next, source))

    // null means that the error has to be shown.
    fun failed(videoDecoder: Boolean, fallback: Boolean, source: SourceTraits): BackendPlan? {
        if (videoDecoder) broken += plan.route
        val route = plan.route.retry(videoDecoder, fallback) ?: return null
        return advance(design(route, settings, source))?.also { fellBack = true }
    }

    fun preferNativeDolby(fallback: Boolean, source: SourceTraits): BackendPlan? =
        if (PlaybackRoute.EXO2 in broken) failed(true, fallback, source)
        else advance(design(PlaybackRoute.EXO2, settings, source))

    fun rangeRejected(source: SourceTraits) = advance(design(plan.route, settings, source))

    // A setting that does not choose another decoder must not undo a working fallback.
    private fun target(next: PlaybackSettings, source: SourceTraits) =
        design(if (fellBack && next.route == settings.route) plan.route else next.route, next, source)

    private fun design(route: PlaybackRoute, settings: PlaybackSettings, source: SourceTraits): BackendPlan {
        if (route == PlaybackRoute.EXO2) return BackendPlan(route, hardware = settings.hardware, hdr = settings.hdr)
        val toneMap = source.rejected || !settings.hdr
        // mpv would open the stream only to hand Dolby Vision straight back to Media3.
        if (route.directPlane(toneMap) && source.nativeDolby && PlaybackRoute.EXO2 !in broken)
            return design(PlaybackRoute.EXO2, settings, source)
        return BackendPlan(route, toneMap)
    }

    private fun restart(next: PlaybackSettings, target: BackendPlan): BackendPlan {
        fellBack = fellBack && next.route == settings.route
        settings = next
        plan = target
        tried.clear()
        tried += target.route to target.toneMap
        return target
    }

    private fun advance(target: BackendPlan): BackendPlan? {
        if (!tried.add(target.route to target.toneMap)) return null
        plan = target
        return target
    }
}

// Resume only what a temporary interruption paused, never what the user, an
// unplugged headset or another player stopped in the meantime.
class FocusGate {
    private var resume = false
    fun lost(permanent: Boolean, playing: Boolean) { resume = !permanent && (resume || playing) }
    fun regained() = resume.also { resume = false }
    fun release() { resume = false }
}

// Views own surfaces and may be replaced before the old one is destroyed; backends
// come and go independently. Each attach is delivered once to the backend in use.
class SurfaceSlot<S : Any> {
    var current: S? = null
        private set
    private var given: S? = null
    private var bound = false

    fun bind(initial: S?) {
        bound = true
        given = initial
    }
    fun unbind() {
        bound = false
        given = null
    }
    // true: tell the backend.
    fun attach(surface: S): Boolean {
        current = surface
        if (!bound || given === surface) return false
        given = surface
        return true
    }
    // false: a late callback from a view that no longer provides the output.
    fun detach(surface: S?): Boolean {
        if (surface != null && surface !== current) return false
        current = null
        given = null
        return true
    }
}
