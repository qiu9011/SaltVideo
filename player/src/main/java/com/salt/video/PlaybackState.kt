@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.salt.video

import androidx.media3.common.MediaItem
import androidx.media3.common.text.Cue
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlin.time.TimeSource

data class Now(
    val queue: List<Clip> = emptyList(), val index: Int = 0,
    val playing: Boolean = false, val loading: Boolean = false, val ended: Boolean = false,
    val error: String? = null, val position: Long = 0, val duration: Long = 0,
    val tracks: List<Track> = emptyList(), val speed: Double = 1.0,
    val videoWidth: Int = 0, val videoHeight: Int = 0, val externalSubtitle: String? = null,
    val subtitlePlane: Boolean = false, val rendered: Boolean = false, val hdr: Boolean = false, val info: String = "", val playbackRoute: String = "", val aspect: Float = 16f/9, val cues: List<Cue> = emptyList()
) { val clip get() = queue.getOrNull(index) }

// Everything that outlives a backend but not the queue item. Opening another item
// replaces the whole object, which also retires work that was still running for this one.
internal class PlaybackItem(val switch: BackendSwitch) {
    val choices = StreamChoices()
    var range: DynamicRange? = null
    // Why the current backend is not simply the preferred one.
    var reason = ""
    // The stored position has not been read yet; the visible 0 is a placeholder.
    var unresolved = false
    var subtitle: MediaItem.SubtitleConfiguration? = null
    // A sidecar was chosen, but no backend has listed it so far.
    var awaitingSubtitle = false
    var subtitleJob: Job? = null
}

internal class PlaybackState(
    scope: CoroutineScope,
    private val currentPosition: () -> Long,
    private val store: (Clip, Long, Boolean) -> Unit = Library::save,
    private val invalidate: () -> Unit
) {
    private val ui = MutableStateFlow(Now())
    private val events = MutableStateFlow(Now())
    private val clock = MutableStateFlow(0L)
    val snapshots = ui.asStateFlow()
    val status = events.asStateFlow()
    val progress = clock.asStateFlow()
    private val controlsVisible = MutableStateFlow(false)
    private var lastSave = 0L
    private var checkpoint = TimeSource.Monotonic.markNow()
    var loaded = false
    var state: Now
        get() = ui.value
        set(value) {
            ui.value = value
            events.value = value
            clock.value = value.position
        }

    fun publish(next: Now) {
        state = next
        invalidate()
    }
    fun position() = currentPosition()

    fun showControls(visible: Boolean) { controlsVisible.value = visible }

    // Keep the picture geometry of the same clip: a default 16:9 would resize the
    // Surface and turn the screen twice during every backend change.
    fun begin(previous: Now, position: Long, subtitle: String?, route: String) {
        lastSave = 0
        checkpoint = TimeSource.Monotonic.markNow()
        loaded = false
        publish(Now(previous.queue, previous.index, playing = previous.playing, loading = true,
            position = position.coerceAtLeast(0), duration = previous.duration.takeIf { it > 0 } ?: previous.clip?.duration ?: 0,
            videoWidth = previous.videoWidth, videoHeight = previous.videoHeight, aspect = previous.aspect,
            externalSubtitle = subtitle, speed = previous.speed, playbackRoute = route))
    }

    // Until a backend is ready its position says nothing, so there is nothing to store.
    fun save(completed: Boolean = false) {
        if (!loaded) return
        storePosition(if (completed) state.duration else currentPosition(), completed)
    }

    private fun storePosition(position: Long, completed: Boolean) {
        lastSave = position
        checkpoint = TimeSource.Monotonic.markNow()
        state.clip?.let { store(it.copy(duration=state.duration), lastSave, completed) }
    }

    init {
        scope.launch {
            combine(events, controlsVisible) { now, visible ->
                when {
                    !now.playing || now.loading || now.error != null -> 0L
                    visible -> 400L
                    else -> 15_000L
                }
            }.distinctUntilChanged().collectLatest { interval ->
                if (interval == 0L) return@collectLatest
                // Hiding the controls must neither write history nor restart the save timer.
                if (interval == 15_000L) delay(interval - checkpoint.elapsedNow().inWholeMilliseconds)
                while (isActive) {
                    // The session extrapolates progress between updates. Resume fast ticks on reveal.
                    if (loaded) {
                        val t = currentPosition()
                        ui.value = state.copy(position=t)
                        clock.value = t
                        val advanced = kotlin.math.abs(t - lastSave)
                        if (advanced >= 15_000 || (interval == 15_000L && advanced >= 1_000)) {
                            storePosition(t, false)
                            invalidate()
                        }
                    }
                    delay(interval)
                }
            }
        }
    }
}
