@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.salt.video

import android.app.*
import android.content.*
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Looper
import androidx.media3.common.*
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.Futures
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow

class PlaybackService : MediaSessionService() {
    companion object { val current = MutableStateFlow<Engine?>(null) }
    private lateinit var session: MediaSession
    private lateinit var engine: Engine
    private val sound by lazy { getSystemService(AudioManager::class.java) }
    private var restore = false
    private val focus by lazy {
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(android.media.AudioAttributes.Builder()
                .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MOVIE).build())
            .setWillPauseWhenDucked(true)
            .setOnAudioFocusChangeListener { change ->
                if (change == AudioManager.AUDIOFOCUS_GAIN) {
                    if (restore) engine.pause(false)
                    restore = false
                } else {
                    restore = engine.ui.value.playing && change != AudioManager.AUDIOFOCUS_LOSS
                    engine.pause(true, true)
                }
            }.build()
    }
    fun acquire() = sound.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    fun abandon() {
        restore = false
        sound.abandonAudioFocusRequest(focus)
    }
    private val noisy = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) { engine.pause(true) }
    }
    override fun onCreate() {
        super.onCreate()
        engine = Engine(this)
        val adapter = SessionPlayer(engine)
        engine.invalidate = adapter::update
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java)
            .setAction("com.salt.video.PLAYER"), PendingIntent.FLAG_IMMUTABLE)
        session = MediaSession.Builder(this, adapter).setSessionActivity(open).build()
        androidx.core.content.ContextCompat.registerReceiver(this, noisy,
            IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
            androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
        current.value = engine
    }
    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = session
    override fun onTaskRemoved(rootIntent: Intent?) {
        if (!Prefs.state.value.background || !engine.ui.value.playing) {
            engine.stop()
            stopSelf()
        } else super.onTaskRemoved(rootIntent)
    }
    override fun onDestroy() {
        current.value = null
        unregisterReceiver(noisy)
        session.release()
        session.player.release()
        engine.destroy()
        super.onDestroy()
    }
}

private class SessionPlayer(val engine: Engine) : SimpleBasePlayer(Looper.getMainLooper()) {
    fun update() = invalidateState()
    override fun getState(): State {
        val s = engine.ui.value
        val clip = s.clip
        val commands = Player.Commands.Builder().addAll(
            COMMAND_PLAY_PAUSE, COMMAND_GET_CURRENT_MEDIA_ITEM, COMMAND_GET_METADATA,
            COMMAND_GET_TIMELINE, COMMAND_STOP, COMMAND_RELEASE)
        if (s.duration > 0) commands.addAll(COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
            COMMAND_SEEK_BACK, COMMAND_SEEK_FORWARD)
        if (s.index > 0) commands.add(COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
        if (s.index < s.queue.lastIndex) commands.add(COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
        val b = State.Builder().setAvailableCommands(commands.build())
            .setPlayWhenReady(s.playing, PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setPlaybackParameters(PlaybackParameters(s.speed.toFloat()))
        if (clip != null) {
            val item = MediaItem.Builder().setMediaId(s.index.toString())
                .setMediaMetadata(MediaMetadata.Builder().setTitle(clip.title).build()).build()
            val data = MediaItemData.Builder(s.index).setMediaItem(item)
                .setIsSeekable(s.duration > 0)
                .setDurationUs(if (s.duration > 0) s.duration * 1000 else C.TIME_UNSET).build()
            b.setPlaylist(listOf(data)).setContentPositionMs(s.position)
                .setPlaybackState(when {
                    s.error != null -> STATE_IDLE
                    s.ended -> STATE_ENDED
                    s.loading -> STATE_BUFFERING
                    else -> STATE_READY
                })
        }
        return b.build()
    }
    override fun handleSetPlayWhenReady(playWhenReady: Boolean) =
        Futures.immediateVoidFuture().also { engine.pause(!playWhenReady) }
    override fun handleStop() = Futures.immediateVoidFuture().also { engine.stop() }
    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int) =
        Futures.immediateVoidFuture().also {
            when (seekCommand) {
                COMMAND_SEEK_TO_NEXT_MEDIA_ITEM -> engine.step(1)
                COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> engine.step(-1)
                else -> engine.seek(positionMs.coerceAtLeast(0))
            }
        }
}
