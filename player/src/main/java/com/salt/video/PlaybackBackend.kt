@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.salt.video

import android.view.Surface
import androidx.media3.common.MediaItem
import androidx.media3.common.text.Cue

internal data class PlaybackRequest(
    val clip: Clip,
    val url: String,
    val position: Long,
    val speed: Double,
    val pitch: Boolean,
    val software: Boolean,
    val subtitle: MediaItem.SubtitleConfiguration?,
    val surface: Surface?,
    val toneMap: Boolean = false
)

internal interface PlaybackEvents {
    fun ready(duration: Long, position: Long)
    fun buffering()
    fun ended()
    fun failed(message: String, videoDecoder: Boolean = false)
    fun rendered()
    fun videoSize(width: Int, height: Int, aspect: Float)
    fun tracks(tracks: List<Track>)
    fun cues(cues: List<Cue>)
    fun info(info: String, hdr: Boolean)
    fun dynamicRange(range: DynamicRange) {}
    fun preferNativeDolby() {}
    // Only mpv reports this: whether video and subtitles still use separate Surfaces.
    fun videoPlane(direct: Boolean) {}
}
