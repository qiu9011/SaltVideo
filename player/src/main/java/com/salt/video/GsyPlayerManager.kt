@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.salt.video

import android.content.Context
import android.os.Message
import android.view.Surface
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.shuyu.gsyvideoplayer.cache.ICacheManager
import com.shuyu.gsyvideoplayer.model.GSYModel
import com.shuyu.gsyvideoplayer.model.VideoOptionModel
import com.shuyu.gsyvideoplayer.player.BasePlayerManager
import tv.danmaku.ijk.media.player.IMediaPlayer

// One GSY manager per PlaybackService item. Avoid process-wide PlayerFactory mutations:
// a late callback from the previous item must never target the replacement decoder.
internal class GsyPlayerManager(
    private val service: PlaybackService,
    private val events: PlaybackEvents,
    private val sources: DefaultMediaSourceFactory,
    private val policy: HdrPolicy,
    private val route: PlaybackRoute,
    private val request: PlaybackRequest
) : BasePlayerManager() {
    private var exo: GsyExoController? = null
    private var mpv: GsyMpvMediaPlayer? = null
    private var released = false
    private var level = 1f

    fun prepare() {
        val model = GSYModel(request.url, emptyMap(), false, request.speed.toFloat(), false, null, null)
        model.isMediaCodecDisabled = request.software
        val message = Message.obtain().apply { obj = model }
        try {
            initVideoPlayer(service, message, null, null)
        } finally {
            message.recycle()
        }
        setSurface(request.surface)
        mediaPlayer.prepareAsync()
        exo?.listen(request.position)
    }

    override fun initVideoPlayer(context: Context, msg: Message, options: MutableList<VideoOptionModel>?, cache: ICacheManager?) {
        check(!released && exo == null && mpv == null)
        val model = msg.obj as GSYModel
        val input = request.copy(url = model.url, software = model.isMediaCodecDisabled, speed = model.speed.toDouble())
        if (route == PlaybackRoute.EXO2) {
            val controller = GsyExoController(context, events, sources, policy)
            exo = controller
            controller.configure(input)
        } else {
            val player = GsyMpvMediaPlayer(events, input) { MpvDecoder(service, it) }
            mpv = player
            player.setDataSource(model.url)
            player.isLooping = model.isLooping
        }
        initSuccess(model)
    }

    override fun getMediaPlayer(): IMediaPlayer = checkNotNull(exo?.player ?: mpv)
    fun setSurface(surface: Surface?) {
        val msg = Message.obtain().apply { obj = surface }
        try { showDisplay(msg) } finally { msg.recycle() }
    }
    override fun showDisplay(msg: Message) { mediaPlayer.setSurface(msg.obj as? Surface) }
    override fun releaseSurface() { if (!released) mediaPlayer.setSurface(null) }
    override fun release() {
        if (released) return
        released = true
        exo?.release()
        mpv?.release()
        exo = null
        mpv = null
    }
    override fun start() { exo?.play() ?: mediaPlayer.start() }
    override fun pause() { exo?.pause() ?: mediaPlayer.pause() }
    override fun stop() = mediaPlayer.stop()
    override fun isPlaying() = mediaPlayer.isPlaying
    override fun getVideoWidth() = mediaPlayer.videoWidth
    override fun getVideoHeight() = mediaPlayer.videoHeight
    override fun getVideoSarNum() = mediaPlayer.videoSarNum
    override fun getVideoSarDen() = mediaPlayer.videoSarDen
    override fun getDuration() = mediaPlayer.duration
    override fun getCurrentPosition() = mediaPlayer.currentPosition.coerceAtLeast(0)
    override fun seekTo(ms: Long) = mediaPlayer.seekTo(ms)
    override fun setSpeedPlaying(rate: Float, pitch: Boolean) = setSpeed(rate, pitch)
    override fun setSpeed(rate: Float, pitch: Boolean) {
        exo?.speed(rate.toDouble(), pitch)
        mpv?.speed(rate.toDouble(), pitch)
    }
    override fun setNeedMute(mute: Boolean) {
        val gain = if (mute) 0f else level
        mediaPlayer.setVolume(gain, gain)
    }
    override fun setVolume(left: Float, right: Float) {
        level = (left + right) / 2
        mediaPlayer.setVolume(left, right)
    }
    override fun getBufferedPercentage() = exo?.player?.backend?.bufferedPercentage ?: 0
    override fun getNetSpeed() = 0L
    override fun isSurfaceSupportLockCanvas() = false

    fun subtitleSurface(surface: Surface?) { mpv?.subtitleSurface(surface) }
    fun surfaceSize(width: Int, height: Int) { mpv?.surfaceSize(width, height) }
    fun controlsVisible(visible: Boolean) { mpv?.controlsVisible(visible) }
    fun subtitleSize(fraction: Float) { mpv?.subtitleSize(fraction) }
    fun refreshTracks() { exo?.refreshTracks() ?: mpv?.refreshTracks() }
    fun select(kind: String, id: Int) { exo?.select(kind, id) ?: mpv?.select(kind, id) }
    fun formats() = exo?.formats() ?: mpv?.formats().orEmpty()
    fun droppedFrames() = exo?.droppedFrames() ?: mpv?.droppedFrames() ?: 0
    fun frameStats() = exo?.frameStats() ?: mpv?.frameStats()
}
