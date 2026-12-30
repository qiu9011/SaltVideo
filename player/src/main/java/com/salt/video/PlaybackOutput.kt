package com.salt.video

import android.view.Surface

internal class PlaybackOutput : VideoOutput {
    private var player: BackendPlayer? = null
    private val video = SurfaceSlot<Surface>()
    var visibility: (Boolean) -> Unit = {}
    var detached: () -> Unit = {}
    val surface get() = video.current?.takeIf { it.isValid }
    private var textSurface: Surface? = null
    private var surfaceWidth = 0
    private var surfaceHeight = 0
    private var subtitleFraction = .053f
    private var controlsVisible = false
    override fun showControls(visible: Boolean) {
        if (visible == controlsVisible) return
        controlsVisible = visible
        visibility(visible)
        player?.controlsVisible(visible)
    }
    override fun attach(s: Surface, width: Int, height: Int) {
        if (!s.isValid) return
        if (video.attach(s)) player?.setSurface(s)
        surfaceWidth = width
        surfaceHeight = height
        if (width > 0 && height > 0) player?.surfaceSize(width, height)
    }
    override fun attachSubtitles(surface: Surface?) {
        textSurface = surface
        player?.subtitleSurface(surface)
    }
    override fun detach(s: Surface?) {
        if (!video.detach(s)) return
        surfaceWidth = 0
        surfaceHeight = 0
        player?.setSurface(null)
        detached()
    }
    override fun subtitleSize(fraction: Float) {
        subtitleFraction = fraction
        player?.subtitleSize(fraction)
    }

    // initial is the surface the backend was created with.
    fun bind(backend: BackendPlayer, initial: Surface?) {
        player = backend
        video.bind(initial)
        textSurface?.takeIf { it.isValid }?.let(backend::subtitleSurface)
        if (surfaceWidth > 0 && surfaceHeight > 0) backend.surfaceSize(surfaceWidth, surfaceHeight)
        backend.subtitleSize(subtitleFraction)
        backend.controlsVisible(controlsVisible)
    }
    fun unbind() {
        player = null
        video.unbind()
    }

    fun clear() {
        unbind()
        video.detach(null)
        textSurface = null
        visibility = {}
        detached = {}
    }
}
