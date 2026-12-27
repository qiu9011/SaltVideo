@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.salt.video

import android.content.Context
import android.net.Uri
import android.view.Surface
import android.view.SurfaceHolder
import tv.danmaku.ijk.media.player.AbstractMediaPlayer
import tv.danmaku.ijk.media.player.IMediaPlayer
import tv.danmaku.ijk.media.player.MediaInfo
import tv.danmaku.ijk.media.player.misc.ITrackInfo
import tv.danmaku.ijk.media.player.misc.IMediaFormat
import java.io.FileDescriptor

// GSY owns the media lifecycle. Only the native command lane knows about libmpv.
internal class GsyMpvMediaPlayer(
    private val events: PlaybackEvents,
    private var request: PlaybackRequest,
    private val createDecoder: (PlaybackEvents) -> MpvDecoder
) : AbstractMediaPlayer() {
    private var decoder: MpvDecoder? = null
    private var prepared = false
    private var playing = false
    private var looping = false
    private var seeking = false
    private var width = 0
    private var height = 0
    private var durationMs = 0L
    private var volume = 1f
    private var errorMessage = ""
    private var aspect = 1f
    private var tracks = emptyList<Track>()

    init {
        setOnPreparedListener { events.ready(it.duration, it.currentPosition) }
        setOnCompletionListener { events.ended() }
        setOnVideoSizeChangedListener { _, w, h, _, _ -> events.videoSize(w, h, aspect) }
        setOnInfoListener { mp, what, _ ->
            when (what) {
                IMediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START -> events.rendered()
                IMediaPlayer.MEDIA_INFO_BUFFERING_START -> events.buffering()
                IMediaPlayer.MEDIA_INFO_BUFFERING_END -> events.ready(mp.duration, mp.currentPosition)
            }
            true
        }
        setOnErrorListener { _, what, _ ->
            events.failed(errorMessage, what == IMediaPlayer.MEDIA_ERROR_UNSUPPORTED)
            true
        }
    }

    internal val callbacks: PlaybackEvents = object : PlaybackEvents by events {
        override fun ready(duration: Long, position: Long) {
            durationMs = duration
            if (prepared) notifyOnInfo(IMediaPlayer.MEDIA_INFO_BUFFERING_END, 0)
            else {
                prepared = true
                notifyOnPrepared()
            }
        }
        override fun buffering() { notifyOnInfo(IMediaPlayer.MEDIA_INFO_BUFFERING_START, 0) }
        override fun rendered() {
            if (seeking) {
                seeking = false
                notifyOnSeekComplete()
            }
            notifyOnInfo(IMediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START, 0)
        }
        override fun ended() {
            playing = false
            if (looping) {
                seekTo(0)
                start()
            } else notifyOnCompletion()
        }
        override fun failed(message: String, videoDecoder: Boolean) {
            playing = false
            errorMessage = message
            notifyOnError(if (videoDecoder) IMediaPlayer.MEDIA_ERROR_UNSUPPORTED else IMediaPlayer.MEDIA_ERROR_UNKNOWN, 0)
        }
        override fun videoSize(width: Int, height: Int, aspect: Float) {
            this@GsyMpvMediaPlayer.width = width
            this@GsyMpvMediaPlayer.height = height
            this@GsyMpvMediaPlayer.aspect = aspect
            notifyOnVideoSizeChanged(width, height, 1, 1)
        }
        override fun tracks(tracks: List<Track>) {
            this@GsyMpvMediaPlayer.tracks = tracks
            events.tracks(tracks)
        }
    }

    override fun setDataSource(path: String) { request = request.copy(url = path) }
    override fun setDataSource(context: Context, uri: Uri) = setDataSource(uri.toString())
    override fun setDataSource(context: Context, uri: Uri, headers: MutableMap<String, String>?) {
        require(headers.isNullOrEmpty()) { "Authenticated media must use NetworkSources" }
        setDataSource(context, uri)
    }
    override fun setDataSource(fd: FileDescriptor) {
        throw UnsupportedOperationException("Supply a content URI to preserve descriptor ownership")
    }
    override fun getDataSource() = request.url
    override fun prepareAsync() {
        check(decoder == null)
        val next = createDecoder(callbacks)
        decoder = next
        next.prepare(request)
        if (volume != 1f) next.volume(volume)
    }
    override fun start() { playing = true; decoder?.play() }
    override fun pause() { playing = false; decoder?.pause() }
    override fun stop() = reset()
    override fun reset() {
        decoder?.let {
            it.release()
            MpvReleaseBarrier.markPending()
        }
        decoder = null
        playing = false
        prepared = false
        seeking = false
        durationMs = 0
        width = 0
        height = 0
        tracks = emptyList()
    }
    override fun release() {
        reset()
        resetListeners()
        request = request.copy(surface = null)
    }
    override fun seekTo(ms: Long) {
        seeking = true
        decoder?.seek(ms)
    }
    override fun setSurface(surface: Surface?) {
        request = request.copy(surface = surface)
        decoder?.setSurface(surface)
    }
    override fun setDisplay(holder: SurfaceHolder?) = setSurface(holder?.surface)
    override fun getVideoWidth() = width
    override fun getVideoHeight() = height
    override fun getVideoSarNum() = 1
    override fun getVideoSarDen() = 1
    override fun getCurrentPosition() = decoder?.position() ?: request.position
    override fun getDuration() = durationMs
    override fun isPlaying() = playing
    override fun isPlayable() = prepared
    override fun setLooping(value: Boolean) { looping = value }
    override fun isLooping() = looping
    override fun setVolume(left: Float, right: Float) {
        volume = ((left + right) / 2).coerceIn(0f, 1f)
        decoder?.volume(volume)
    }
    override fun getMediaInfo() = MediaInfo().apply { mMediaPlayerName = "GSY mpv" }
    override fun getTrackInfo(): Array<ITrackInfo> = Array(tracks.size) { index ->
        val track = tracks[index]
        val metadata = formats().firstOrNull { it.id == "${track.kind}:${track.id}" }
        object : ITrackInfo {
            override fun getInfoInline() = track.name
            override fun getTrackType() = if (track.kind == "audio") ITrackInfo.MEDIA_TRACK_TYPE_AUDIO else ITrackInfo.MEDIA_TRACK_TYPE_SUBTITLE
            override fun getLanguage() = metadata?.language ?: "und"
            override fun getFormat() = object : IMediaFormat {
                override fun getString(key: String): String? = when (key) {
                    IMediaFormat.KEY_MIME -> metadata?.sampleMimeType
                    "language" -> metadata?.language
                    "title" -> track.name
                    else -> null
                }
                override fun getInteger(key: String) = when (key) {
                    "channel-count" -> metadata?.channelCount
                    "sample-rate" -> metadata?.sampleRate
                    else -> null
                } ?: 0
            }
        }
    }

    // Audio focus, display wakefulness and background policy belong to PlaybackService/Activity.
    override fun getAudioSessionId() = 0
    override fun setScreenOnWhilePlaying(value: Boolean) = Unit
    override fun setAudioStreamType(type: Int) = Unit
    override fun setKeepInBackground(value: Boolean) = Unit
    override fun setWakeMode(context: Context, mode: Int) = Unit
    override fun setLogEnabled(enabled: Boolean) = Unit

    fun speed(rate: Double, pitch: Boolean) {
        request = request.copy(speed = rate, pitch = pitch)
        decoder?.speed(rate, pitch)
    }
    fun subtitleSurface(surface: Surface?) { decoder?.subtitleSurface(surface) }
    fun surfaceSize(width: Int, height: Int) { decoder?.surfaceSize(width, height) }
    fun select(kind: String, id: Int) { decoder?.select(kind, id) }
    fun controlsVisible(visible: Boolean) { decoder?.controlsVisible(visible) }
    fun subtitleSize(fraction: Float) { decoder?.subtitleSize(fraction) }
    fun refreshTracks() { decoder?.refreshTracks() }
    fun formats() = decoder?.formats().orEmpty()
    fun frameStats() = decoder?.frameStats()
    fun droppedFrames() = decoder?.droppedFrames() ?: 0
}

// All writes happen on main, while native closes share a single FIFO. A cancelled
// opener must not consume the barrier needed by the next item.
internal class DecoderReleaseBarrier(private val drain: suspend () -> Unit) {
    private var generation = 0L
    private var completed = 0L
    fun markPending() { generation++ }
    suspend fun awaitIdle() {
        while (completed != generation) {
            val target = generation
            drain()
            if (generation == target) completed = target
        }
    }
}

internal val MpvReleaseBarrier = DecoderReleaseBarrier { awaitMpvRelease() }
