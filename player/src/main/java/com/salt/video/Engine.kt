@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.salt.video

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.view.Surface
import androidx.media3.common.*
import androidx.media3.common.text.Cue
import androidx.media3.common.text.CueGroup
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import okhttp3.OkHttpClient
import tv.danmaku.ijk.media.exo2.IjkExo2MediaPlayer

data class Track(val id: Int, val kind: String, val name: String, val selected: Boolean)
data class Now(
    val queue: List<Clip> = emptyList(), val index: Int = 0,
    val playing: Boolean = false, val loading: Boolean = false, val ended: Boolean = false,
    val error: String? = null, val position: Long = 0, val duration: Long = 0,
    val tracks: List<Track> = emptyList(), val speed: Double = 1.0,
    val rendered: Boolean = false, val hdr: Boolean = false, val info: String = "", val aspect: Float = 16f/9, val cues: List<Cue> = emptyList()
) { val clip get() = queue.getOrNull(index) }

// GSY creates its Media3 player in a posted main-loop task. Access it only after that task.
private class SaltGSY(context: Context) : IjkExo2MediaPlayer(context) {
    val backend get() = mInternalPlayer
    fun discard() {
        if (backend != null) release() else Handler(Looper.getMainLooper()).post { release() }
    }
}

class Engine(private val service: PlaybackService) {
    val ui = MutableStateFlow(Now())
    var invalidate: () -> Unit = {}
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val http = OkHttpClient.Builder().followSslRedirects(false).build()
    private val sources = DefaultMediaSourceFactory(DefaultDataSource.Factory(service,
        OkHttpDataSource.Factory(http).setUserAgent("SaltVideo/0.2")))
    private var surface: Surface? = null
    private var pending: Job? = null
    private var player: SaltGSY? = null
    private var loaded = false
    private var lastSave = 0L
    private var decoder = ""
    private var external: MediaItem.SubtitleConfiguration? = null
    private val choices = mutableMapOf<Int,TrackSelectionOverride>()
    private val state get() = ui.value
    private fun publish(s: Now) { ui.value = s; invalidate() }

    init {
        scope.launch {
            while (isActive) {
                delay(if (state.playing && surface != null) 400 else 1200)
                val p = player ?: continue
                if (loaded && state.playing) {
                    val t = p.currentPosition.coerceAtLeast(0)
                    ui.value = state.copy(position=t)
                    if (kotlin.math.abs(t-lastSave) >= 5000) { save(); invalidate() }
                }
            }
        }
    }
    fun attach(s: Surface) {
        if (!s.isValid || surface === s) return
        surface = s
        player?.setSurface(s)
    }
    fun detach() {
        surface = null
        player?.setSurface(null)
        save()
    }
    fun save(completed: Boolean = false) {
        if (!loaded) return
        lastSave = state.position
        state.clip?.let { Library.save(it.copy(duration=state.duration), state.position, completed) }
    }
    private fun releasePlayer() {
        pending?.cancel()
        save()
        loaded = false
        val old = player
        player = null
        old?.discard()
        choices.clear()
        decoder = ""
    }
    fun open(queue: List<Clip>, index: Int, at: Long = -1L, keepSubtitle: Boolean = false, softwareRetry: Boolean = false) {
        if (index !in queue.indices) return
        releasePlayer()
        if (!clipIsRemote(queue[index])) NetworkSources.close()
        if (!keepSubtitle) external = null
        val clip = queue[index]
        lastSave = 0
        publish(Now(queue,index,playing=true,loading=true,duration=clip.duration))
        pending = scope.launch {
            try {
                val opts = Prefs.state.value
                val pos = if (at >= 0) at else if (opts.resume) Library.resume(clip.uri) else 0
                val url = withContext(Dispatchers.IO) { NetworkSources.resolve(clip.uri) }
                val item = MediaItem.Builder().setUri(url).apply {
                    if (clip.title.endsWith(".m3u8",true)) setMimeType(MimeTypes.APPLICATION_M3U8)
                    external?.let { setSubtitleConfigurations(listOf(it)) }
                }.build()
                val p = SaltGSY(service)
                player = p
                val selector = DefaultTrackSelector(service)
                selector.parameters = selector.buildUponParameters()
                    .setPreferredTextLanguages("zh","en")
                    .setForceHighestSupportedBitrate(opts.quality)
                    .build()
                p.trackSelector = selector
                p.rendererFactory = DefaultRenderersFactory(service).setEnableDecoderFallback(true)
                    .setMediaCodecSelector { mime,secure,tunnel ->
                        val codecs = MediaCodecSelector.DEFAULT.getDecoderInfos(mime,secure,tunnel)
                        when {
                            !MimeTypes.isVideo(mime) -> codecs
                            softwareRetry -> codecs.filter { it.softwareOnly || it.name.startsWith("c2.android.") }
                            else -> codecs.sortedByDescending { it.hardwareAccelerated == opts.hardware }
                        }
                    }
                p.mediaSource = sources.createMediaSource(item)
                p.setSurface(surface)
                p.prepareAsync()
                Handler(Looper.getMainLooper()).post {
                    if (player !== p) return@post
                    val backend = p.backend ?: return@post fail("GSY 初始化失败")
                    val listener = Listener(p,softwareRetry)
                    backend.addListener(listener)
                    backend.addAnalyticsListener(listener)
                    backend.setWakeMode(C.WAKE_MODE_LOCAL)
                    if (pos > 0) p.seekTo(pos)
                    ui.value = state.copy(position=pos)
                    if (state.playing) {
                        if (!service.acquire()) fail("暂时无法获取音频焦点")
                        else p.start()
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { fail("无法打开媒体，请检查文件授权或网络连接") }
        }
    }
    private fun fail(message: String) {
        service.abandon()
        loaded = false
        player?.pause()
        publish(state.copy(error=message,loading=false,playing=false))
    }
    private inner class Listener(val p: SaltGSY, val softwareRetry: Boolean) : Player.Listener, AnalyticsListener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            if (player !== p) return
            when (playbackState) {
                Player.STATE_BUFFERING -> publish(state.copy(loading=true))
                Player.STATE_READY -> {
                    loaded = true
                    publish(state.copy(loading=false,duration=p.duration.coerceAtLeast(0),position=p.currentPosition.coerceAtLeast(0)))
                    tracks()
                    save()
                    info()
                }
                Player.STATE_ENDED -> {
                    save(true)
                    loaded = false
                    if (Prefs.state.value.continuous && state.index < state.queue.lastIndex) step(1)
                    else {
                        service.abandon()
                        publish(state.copy(playing=false,ended=true,loading=false,position=state.duration))
                    }
                }
            }
        }
        override fun onPlayerError(error: PlaybackException) {
            if (player !== p) return
            // A decoder can accept configure() and still reject the first Main10 frame.
            if (!softwareRetry && error.errorCode in 4001..4006) {
                Handler(Looper.getMainLooper()).post {
                    if (player === p) open(state.queue,state.index,state.position,true,true)
                }
                return
            }
            fail(when {
                softwareRetry -> "设备无法解码该视频，软件解码也不可用"
                error.errorCode == PlaybackException.ERROR_CODE_IO_NO_PERMISSION -> "读取权限已失效，请重新选择文件"
                error.errorCode in 2000..2099 -> "媒体读取失败，请检查文件或网络连接"
                else -> "播放失败 · "+error.errorCodeName.removePrefix("ERROR_CODE_")
            })
        }
        override fun onRenderedFirstFrame() {
            if (player === p) ui.value = state.copy(rendered=true)
        }
        override fun onVideoSizeChanged(size: VideoSize) {
            if (player === p && size.width > 0 && size.height > 0)
                ui.value = state.copy(aspect=size.width * size.pixelWidthHeightRatio / size.height)
        }
        override fun onVideoDecoderInitialized(eventTime: AnalyticsListener.EventTime, decoderName: String,
            initializedTimestampMs: Long, initializationDurationMs: Long) {
            if (player === p) { decoder=decoderName; info() }
        }
        override fun onCues(cueGroup: CueGroup) {
            if (player === p) ui.value = state.copy(cues=cueGroup.cues)
        }
        override fun onTracksChanged(tracks: Tracks) {
            if (player !== p) return
            val group = tracks.groups.firstOrNull { it.type==C.TRACK_TYPE_VIDEO && it.isSelected }
            if (group != null && !Prefs.state.value.hdr) {
                val sdr = (0 until group.length).filter { group.isTrackSupported(it) &&
                    group.getTrackFormat(it).colorInfo?.colorTransfer !in listOf(C.COLOR_TRANSFER_ST2084,C.COLOR_TRANSFER_HLG) &&
                    group.getTrackFormat(it).sampleMimeType != MimeTypes.VIDEO_DOLBY_VISION }
                if (sdr.isNotEmpty() && sdr.size < group.length && sdr.none { group.isTrackSelected(it) }) {
                    p.backend.trackSelectionParameters = p.backend.trackSelectionParameters.buildUpon()
                        .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup,sdr)).build()
                }
            }
            tracks()
            info()
        }
        private fun info() {
            val v = p.backend.videoFormat
            val transfer = when {
                v?.sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION -> "Dolby Vision"
                v?.colorInfo?.colorTransfer == C.COLOR_TRANSFER_ST2084 -> "HDR PQ"
                v?.colorInfo?.colorTransfer == C.COLOR_TRANSFER_HLG -> "HLG"
                else -> null
            }
            ui.value = state.copy(hdr=transfer!=null,info=listOfNotNull(v?.let { "${it.width}×${it.height}" },v?.sampleMimeType,
                transfer,decoder.ifEmpty { null },p.backend.audioFormat?.sampleMimeType).joinToString(" · "))
        }
    }

    fun pause(value: Boolean, transient: Boolean = false) {
        if (state.clip == null) return
        if (!value && (state.ended || state.error != null)) { open(state.queue,state.index,0,true); return }
        if (value) {
            player?.pause()
            save()
            if (!transient) service.abandon()
        } else if (service.acquire()) player?.start() else return
        publish(state.copy(playing=!value))
    }
    fun seek(ms: Long) {
        if (!loaded || state.duration <= 0) return
        val t = ms.coerceIn(0,state.duration)
        player?.seekTo(t)
        publish(state.copy(position=t))
        save()
    }
    fun speed(rate: Double, correct: Boolean = Prefs.state.value.pitch) {
        player?.setSpeed(rate.toFloat(),if (correct) 1f else rate.toFloat())
        publish(state.copy(speed=rate))
    }
    fun pitch(enabled: Boolean) {
        Prefs.change { it.copy(pitch=enabled) }
        speed(state.speed,enabled)
    }
    fun step(delta: Int) = open(state.queue,state.index+delta)
    fun tracks() {
        val groups = player?.backend?.currentTracks?.groups ?: return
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
                choices[id] = TrackSelectionOverride(group.mediaTrackGroup,i)
                val name = listOfNotNull(fmt.label,fmt.language,fmt.sampleMimeType?.substringAfter('/'))
                    .distinct().joinToString(" · ").ifBlank { "#${id+1}" }
                result.add(Track(id,kind,name,group.isTrackSelected(i)))
            }
        }
        ui.value = state.copy(tracks=result)
    }
    fun select(kind: String, id: Int) {
        val backend = player?.backend ?: return
        val type = if (kind=="audio") C.TRACK_TYPE_AUDIO else C.TRACK_TYPE_TEXT
        backend.trackSelectionParameters = backend.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(type).setTrackTypeDisabled(type,id<0)
            .apply { choices[id]?.let { setOverrideForType(it) } }.build()
    }
    fun subtitle(uri: Uri) {
        val origin = player
        scope.launch {
            val name = withContext(Dispatchers.IO) { runCatching {
                service.contentResolver.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)
                    ?.use { if (it.moveToFirst()) it.getString(0) else null }
            }.getOrNull() } ?: uri.lastPathSegment.orEmpty()
            if (player !== origin) return@launch
            val mime = when (name.substringAfterLast('.').lowercase()) {
                "ass","ssa" -> MimeTypes.TEXT_SSA
                "vtt" -> MimeTypes.TEXT_VTT
                "ttml","xml" -> MimeTypes.APPLICATION_TTML
                "srt" -> MimeTypes.APPLICATION_SUBRIP
                else -> {
                    android.widget.Toast.makeText(service,"支持 SRT、ASS、SSA、VTT 和 TTML 字幕",android.widget.Toast.LENGTH_SHORT).show()
                    return@launch
                }
            }
            external = MediaItem.SubtitleConfiguration.Builder(uri).setMimeType(mime)
                .setLabel(name).setSelectionFlags(C.SELECTION_FLAG_DEFAULT).build()
            open(state.queue,state.index,state.position,true)
        }
    }
    private fun clipIsRemote(clip: Clip) = clip.uri.startsWith("remote://")

    fun stop() {
        releasePlayer()
        NetworkSources.close()
        service.abandon()
        publish(Now())
    }
    fun destroy() {
        stop()
        surface = null
        scope.cancel()
    }
}
