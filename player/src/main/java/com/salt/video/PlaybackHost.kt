@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.salt.video

import android.content.pm.ApplicationInfo
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.Surface
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import okhttp3.OkHttpClient

internal interface BackendPlayer {
    val position: Long
    fun prepare()
    fun start()
    fun pause()
    fun seekTo(ms: Long)
    fun setSpeed(rate: Float, pitch: Boolean)
    fun setSurface(surface: Surface?)
    fun subtitleSurface(surface: Surface?)
    fun surfaceSize(width: Int, height: Int)
    fun subtitleSize(fraction: Float)
    fun controlsVisible(visible: Boolean)
    fun select(kind: String, id: Int)
    fun refreshTracks()
    fun formats(): List<Format>
    fun droppedFrames(): Int
    fun frameStats(): String?
    fun release()
}

// The platform side of PlaybackSession. The session keeps the ordering, which the
// JVM tests check against a fake host.
internal interface PlaybackHost {
    val debuggable: Boolean
    fun post(action: () -> Unit)
    fun acquireFocus(): Boolean
    fun abandonFocus()
    fun display(hdr: Boolean): HdrPolicy
    suspend fun awaitSurface(route: PlaybackRoute)
    fun create(route: PlaybackRoute, request: PlaybackRequest, policy: HdrPolicy, events: PlaybackEvents): BackendPlayer
    suspend fun resume(uri: String): Long
    suspend fun loadSubtitle(uri: Uri): MediaItem.SubtitleConfiguration?
    fun closeNetwork()
}

internal class ServiceHost(private val service: PlaybackService) : PlaybackHost {
    private val main = Handler(Looper.getMainLooper())
    private val http = OkHttpClient.Builder().followSslRedirects(false).build()
    private val sources = DefaultMediaSourceFactory(NetworkSources.dataSourceFactory(DefaultDataSource.Factory(service,
        OkHttpDataSource.Factory(http).setUserAgent("SaltVideo/0.4"))))

    override val debuggable get() = service.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
    override fun post(action: () -> Unit) { main.post(action) }
    override fun acquireFocus() = service.acquire()
    override fun abandonFocus() = service.abandon()
    override fun display(hdr: Boolean) = HdrPolicy.read(service, hdr)
    // mpv closes asynchronously. Do not let Exo2 bind the Surface until
    // all earlier closes finish, even across stop, cancellation or service recreation.
    override suspend fun awaitSurface(route: PlaybackRoute) {
        if (route == PlaybackRoute.EXO2) MpvReleaseBarrier.awaitIdle()
    }
    override fun create(route: PlaybackRoute, request: PlaybackRequest, policy: HdrPolicy, events: PlaybackEvents) =
        GsyBackendPlayer(GsyPlayerManager(service, events, sources, policy, route, request))
    override suspend fun resume(uri: String) = Library.resume(uri)
    override suspend fun loadSubtitle(uri: Uri) = service.loadPlaybackSubtitle(uri)
    override fun closeNetwork() = NetworkSources.close()
}

internal class GsyBackendPlayer(private val gsy: GsyPlayerManager) : BackendPlayer {
    override val position get() = gsy.currentPosition
    override fun prepare() = gsy.prepare()
    override fun start() = gsy.start()
    override fun pause() = gsy.pause()
    override fun seekTo(ms: Long) = gsy.seekTo(ms)
    override fun setSpeed(rate: Float, pitch: Boolean) = gsy.setSpeed(rate, pitch)
    override fun setSurface(surface: Surface?) = gsy.setSurface(surface)
    override fun subtitleSurface(surface: Surface?) = gsy.subtitleSurface(surface)
    override fun surfaceSize(width: Int, height: Int) = gsy.surfaceSize(width, height)
    override fun subtitleSize(fraction: Float) = gsy.subtitleSize(fraction)
    override fun controlsVisible(visible: Boolean) = gsy.controlsVisible(visible)
    override fun select(kind: String, id: Int) = gsy.select(kind, id)
    override fun refreshTracks() = gsy.refreshTracks()
    override fun formats() = gsy.formats()
    override fun droppedFrames() = gsy.droppedFrames()
    override fun frameStats() = gsy.frameStats()
    override fun release() = gsy.release()
}
