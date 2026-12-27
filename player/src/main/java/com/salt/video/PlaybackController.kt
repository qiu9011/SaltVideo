package com.salt.video

import android.net.Uri
import android.view.Surface
import androidx.media3.common.Format
import kotlinx.coroutines.flow.StateFlow

interface PlaybackCommands {
    // Everything, including each progress tick.
    val ui: StateFlow<Now>
    // The same without ticks: position is only as fresh as the last event. Prefer this
    // together with progress, so that a running clock does not recompose a whole screen.
    val status: StateFlow<Now>
    val progress: StateFlow<Long>
    fun open(queue: List<Clip>, index: Int, at: Long = -1L)
    fun pause(value: Boolean, transient: Boolean = false)
    fun seek(ms: Long)
    fun step(delta: Int)
    // null follows the saved pitch setting.
    fun speed(rate: Double, correct: Boolean? = null)
    fun pitch(enabled: Boolean)
    fun save(completed: Boolean = false)
    fun stop()
    fun select(kind: String, id: Int)
    fun subtitle(uri: Uri)
    fun removeSubtitle()
    fun tracks()
    fun currentPosition(): Long
    fun droppedFrames(): Int
    fun frameStats(): String?
    fun mediaFormats(): List<Format>
}

interface VideoOutput {
    fun attach(s: Surface, width: Int, height: Int)
    fun attachSubtitles(surface: Surface?)
    // Pass the destroyed surface, so a replaced view cannot detach its successor.
    fun detach(s: Surface? = null)
    fun subtitleSize(fraction: Float)
    fun showControls(visible: Boolean)
}

interface PlaybackController : PlaybackCommands, VideoOutput
