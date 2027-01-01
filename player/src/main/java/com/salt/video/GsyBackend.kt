@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.salt.video

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.Surface
import androidx.media3.common.*
import androidx.media3.common.text.CueGroup
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import tv.danmaku.ijk.media.exo2.IjkExo2MediaPlayer

internal class SaltGSY(context: Context) : IjkExo2MediaPlayer(context) {
    val backend get() = mInternalPlayer
}

internal class GsyExoController(
    private val context: Context,
    private val events: PlaybackEvents,
    private val sources: DefaultMediaSourceFactory,
    private val policy: HdrPolicy
) : Player.Listener, AnalyticsListener {
    private val main = Handler(Looper.getMainLooper())
    val player = SaltGSY(context)
    private val choices = mutableMapOf<Int, TrackSelectionOverride>()
    private var released = false
    private var initialized = false
    private var playing = false
    private var expectVideo = false
    private var rate = 1.0
    private var pitch = true
    private var decoder = ""
    private var audioDecoder = ""
    private var localAudio: LocalAacRenderers? = null
    private var external: MediaItem.SubtitleConfiguration? = null

    fun configure(request: PlaybackRequest) {
        external = request.subtitle
        expectVideo = videoContainer(request.clip.title)
        rate = request.speed
        pitch = request.pitch
        val opts = Prefs.state.value
        val item = MediaItem.Builder().setUri(request.url).apply {
            if (request.clip.title.endsWith(".m3u8", true)) setMimeType(MimeTypes.APPLICATION_M3U8)
            request.subtitle?.let { setSubtitleConfigurations(listOf(it)) }
        }.build()
        val selector = DefaultTrackSelector(context)
        selector.parameters = selector.buildUponParameters()
            .setPreferredTextLanguages("zh", "en")
            .setForceHighestSupportedBitrate(opts.quality).build()
        player.trackSelector = selector
        localAudio = if (localMp4(request.url, request.clip.title)) LocalAacRenderers(context) else null
        player.rendererFactory = (localAudio ?: DefaultRenderersFactory(context)).setEnableDecoderFallback(true)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
            .setMediaCodecSelector { mime, secure, tunnel ->
                val codecs = MediaCodecSelector.DEFAULT.getDecoderInfos(mime, secure, tunnel)
                if (!MimeTypes.isVideo(mime)) codecs
                else codecs.sortedByDescending { it.hardwareAccelerated == opts.hardware }
            }
        player.mediaSource = sources.createMediaSource(item)
    }

    fun listen(position: Long) {
        // GSY creates the Media3 player in a posted main-loop task.
        main.post {
            if (released) return@post
            val backend = player.backend ?: return@post events.failed("GSY 初始化失败")
            backend.addListener(this)
            backend.addAnalyticsListener(this)
            // The visible player already keeps the screen on. Keep a CPU lock for
            // screen-off playback and sources that may be audio only.
            if (needsPlaybackWakeLock(expectVideo, Prefs.state.value.background)) {
                backend.setWakeMode(C.WAKE_MODE_LOCAL)
            }
            initialized = true
            if (rate != 1.0) speed(rate, pitch)
            if (position > 0) player.seekTo(position)
            if (playing) player.start()
        }
    }

    fun play() { playing = true; if (initialized) player.start() }
    fun pause() { playing = false; if (initialized) player.pause() }
    fun speed(rate: Double, correct: Boolean) {
        this.rate = rate
        pitch = correct
        if (initialized) player.setSpeed(rate.toFloat(), if (correct) 1f else rate.toFloat())
    }

    fun release() {
        released = true
        if (initialized) {
            player.backend.removeListener(this)
            player.backend.removeAnalyticsListener(this)
        }
        if (player.backend != null) player.release() else main.post { player.release() }
    }

    fun droppedFrames(): Int {
        val counters = player.backend?.videoDecoderCounters ?: return 0
        counters.ensureUpdated()
        return counters.droppedBufferCount
    }

    fun frameStats(): String? {
        val counters = player.backend?.videoDecoderCounters ?: return null
        counters.ensureUpdated()
        return "已渲染 ${counters.renderedOutputBufferCount} 帧 · 丢弃 ${counters.droppedBufferCount} 帧"
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
        when (playbackState) {
            Player.STATE_BUFFERING -> events.buffering()
            Player.STATE_READY -> {
                // Some extractors omit unsupported streams from Tracks altogether.
                val groups = player.backend.currentTracks.groups
                if (expectVideo && groups.none { it.type == C.TRACK_TYPE_VIDEO } &&
                    groups.any { it.type == C.TRACK_TYPE_AUDIO }) {
                    events.failed("未识别到视频轨道", videoDecoder = true)
                    return
                }
                events.ready(player.duration.coerceAtLeast(0), player.currentPosition.coerceAtLeast(0))
                refreshTracks()
                info()
            }
            Player.STATE_ENDED -> events.ended()
        }
    }

    override fun onPlayerError(error: PlaybackException) {
        if (!released && error is ExoPlaybackException && localAudio?.retryWithPlatform(error) == true) {
            player.backend.prepare()
            return
        }
        val mime = (error as? ExoPlaybackException)?.rendererFormat?.sampleMimeType
        val video = error.errorCode in 4001..4006 && mime?.let(MimeTypes::isVideo) == true
        val unsupported = expectVideo && (error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ||
            error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED)
        events.failed(when {
            video -> "视频解码失败"
            unsupported -> "无法识别媒体容器"
            error.errorCode == PlaybackException.ERROR_CODE_IO_NO_PERMISSION -> "读取权限已失效，请重新选择文件"
            error.errorCode in 2000..2099 -> "媒体读取失败，请检查文件或网络连接"
            else -> "播放失败 · " + error.errorCodeName.removePrefix("ERROR_CODE_")
        }, video || unsupported)
    }

    override fun onRenderedFirstFrame() = events.rendered()
    override fun onVideoSizeChanged(size: VideoSize) {
        if (size.width > 0 && size.height > 0)
            events.videoSize(size.width, size.height, size.width * size.pixelWidthHeightRatio / size.height)
    }

    override fun onVideoDecoderInitialized(eventTime: AnalyticsListener.EventTime, decoderName: String,
        initializedTimestampMs: Long, initializationDurationMs: Long) {
        decoder = decoderName
        info()
    }

    override fun onAudioDecoderInitialized(eventTime: AnalyticsListener.EventTime, decoderName: String,
        initializedTimestampMs: Long, initializationDurationMs: Long) {
        audioDecoder = decoderName
        info()
    }

    override fun onCues(cueGroup: CueGroup) = events.cues(cueGroup.cues)

    override fun onTracksChanged(tracks: Tracks) {
        val groups = tracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO }
        if (groups.isNotEmpty() && groups.none { it.isSelected || it.isSupported(true) }) {
            events.failed("没有可用的视频解码器", videoDecoder = true)
            return
        }
        val variants = groups.flatMapIndexed { groupIndex, group ->
            (0 until group.length).filter { group.isTrackSupported(it) || group.isTrackSelected(it) }.map {
                VideoVariant(groupIndex, it, group.getTrackFormat(it).dynamicRange(), group.isTrackSelected(it))
            }
        }
        val alternatives = policy.overrideCandidates(variants)
        if (alternatives.isNotEmpty()) {
            val group = groups[alternatives.first().group]
            val override = TrackSelectionOverride(group.mediaTrackGroup, alternatives.map { it.index })
            val params = player.backend.trackSelectionParameters
            if (params.overrides[group.mediaTrackGroup] != override)
                player.backend.trackSelectionParameters = params.buildUpon().setOverrideForType(override).build()
        }
        refreshTracks()
        info()
    }

    private fun info() {
        val video = player.backend.videoFormat
        val audio = player.backend.audioFormat
        val range = video?.dynamicRange()
        if (range != null) events.dynamicRange(range)
        events.info(listOfNotNull(video?.let { "${it.width}×${it.height}" }, video?.sampleMimeType,
            range?.takeIf { it != DynamicRange.SDR }?.label, decoder.ifEmpty { null },
            audio?.sampleMimeType, audioDecoder.ifEmpty { null },
            audio?.channelCount?.takeIf { it > 0 }?.let { "$it 声道输入" }).joinToString(" · "),
            range != null && range != DynamicRange.SDR)
    }

    fun formats() = player.backend?.currentTracks?.groups.orEmpty()
        .flatMap { group -> List(group.length, group::getTrackFormat) }

    fun refreshTracks() {
        val groups = player.backend?.currentTracks?.groups ?: return
        choices.clear()
        val result = mutableListOf<Track>()
        for (group in groups) {
            val kind = when (group.type) {
                C.TRACK_TYPE_AUDIO -> "audio"
                C.TRACK_TYPE_TEXT -> "sub"
                else -> continue
            }
            for (i in 0 until group.length) {
                if (!group.isTrackSupported(i)) continue
                val fmt = group.getTrackFormat(i)
                val id = result.size
                choices[id] = TrackSelectionOverride(group.mediaTrackGroup, i)
                val name = trackLabel(fmt.label, fmt.language, fmt.sampleMimeType, fmt.channelCount, kind == "sub")
                val sidecar = kind == "sub" && external != null &&
                    (fmt.id?.substringAfterLast(':') == external?.id || fmt.label == external?.label)
                result.add(Track(id, kind, name, group.isTrackSelected(i), sidecar))
            }
        }
        events.tracks(numberTracks(result))
    }

    fun select(kind: String, id: Int) {
        val backend = player.backend ?: return
        val type = if (kind == "audio") C.TRACK_TYPE_AUDIO else C.TRACK_TYPE_TEXT
        backend.trackSelectionParameters = backend.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(type).setTrackTypeDisabled(type, id < 0)
            .apply { choices[id]?.let { setOverrideForType(it) } }.build()
    }
}
