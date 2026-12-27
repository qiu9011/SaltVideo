@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.salt.video

import android.net.Uri
import androidx.media3.common.MimeTypes
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlin.coroutines.CoroutineContext

// Executes: one backend at a time, in a fixed order of release, network, Surface and
// creation. BackendSwitch decides which backend, FocusGate when sound may come back.
internal class PlaybackSession(
    private val host: PlaybackHost,
    private val options: OptionsStore,
    private val output: PlaybackOutput = PlaybackOutput(),
    context: CoroutineContext = Dispatchers.Main.immediate,
    store: (Clip, Long, Boolean) -> Unit = Library::save,
    settleMs: Long = 150
) : PlaybackController, VideoOutput by output {
    var invalidate: () -> Unit = {}
    private val scope = CoroutineScope(SupervisorJob() + context)
    private val attempts = PlaybackAttempts()
    private var pending: Job? = null
    private var events: DecoderEvents? = null
    private var player: BackendPlayer? = null
    private var item: PlaybackItem? = null
    private val playback = PlaybackState(scope, ::currentPosition, store) { invalidate() }
    override val ui = playback.snapshots
    override val status = playback.status
    override val progress = playback.progress
    private val state get() = playback.state
    private val settings get() = options.state.value.playbackSettings()

    override fun save(completed: Boolean) = playback.save(completed)
    override fun currentPosition(): Long =
        if (playback.loaded) player?.position?.coerceAtLeast(0) ?: state.position else state.position

    override fun droppedFrames() = player?.droppedFrames() ?: 0
    override fun frameStats() = player?.frameStats()
    override fun mediaFormats() = player?.formats().orEmpty()
    override fun tracks() { player?.refreshTracks() }

    private val queue = PlaybackQueue({ state }, scope, unavailable = { next, message ->
        item?.subtitleJob?.cancel()
        releasePlayer()
        item = null
        host.closeNetwork()
        host.abandonFocus()
        playback.publish(next.copy(playing = false, error = message))
    }) { next, at ->
        item?.subtitleJob?.cancel()
        start(PlaybackItem(BackendSwitch(settings, sourceTraits(host.display(true), null, null))), next, at)
    }

    init {
        output.visibility = playback::showControls
        output.detached = { save() }
        // Several quick changes end in one rebuild, or in none if they cancel out.
        scope.launch {
            options.state.map { it.playbackSettings() }.distinctUntilChanged().collectLatest {
                delay(settleMs)
                settingsChanged(it)
            }
        }
        scope.launch {
            options.state.map { it.pitch }.distinctUntilChanged().collect { player?.setSpeed(state.speed.toFloat(), it) }
        }
    }

    // Errors, the end of an item and an outcome already in the queue read the settings themselves.
    private fun settingsChanged(next: PlaybackSettings) {
        val item = item ?: return
        if (!attempts.active) return
        if (item.switch.change(next, traits(item)) == null) events?.policy(host.display(next.hdr))
        else {
            item.reason = ""
            restart(item)
        }
    }

    private fun traits(item: PlaybackItem): SourceTraits {
        val video = player?.takeIf { playback.loaded }?.formats()?.takeIf { it.isNotEmpty() }
            ?.filter { MimeTypes.isVideo(it.sampleMimeType) }?.map { it.dynamicRange() }
        return sourceTraits(host.display(true), item.range, video)
    }

    override fun open(queue: List<Clip>, index: Int, at: Long) = this.queue.open(queue, index, at)
    override fun step(delta: Int) = queue.step(delta)

    private fun restart(item: PlaybackItem) =
        start(item, state, if (item.unresolved) -1L else currentPosition())

    private fun start(item: PlaybackItem, previous: Now, at: Long) {
        val clip = previous.clip ?: return
        val plan = item.switch.plan
        releasePlayer()
        this.item = item
        if (!clip.uri.startsWith("remote://")) host.closeNetwork()
        val attempt = attempts.begin()
        val policy = host.display(item.switch.settings.hdr)
        val label = listOfNotNull(plan.route.label, item.reason.takeIf { it.isNotBlank() },
            if (plan.toneMap) "GPU 映射目标 SDR" else null).joinToString(" · ")
        item.unresolved = at < 0
        playback.begin(previous, at, item.subtitle?.label, label)
        pending = scope.launch {
            try {
                val pos = if (at >= 0) at else if (options.state.value.resume) host.resume(clip.uri) else 0
                host.awaitSurface(plan.route)
                ensureActive()
                // No suspension below: Surface callbacks and commands cannot interleave with creation.
                item.unresolved = false
                playback.state = state.copy(position = pos)
                if (state.playing && !host.acquireFocus()) {
                    fail("暂时无法获取音频焦点")
                    return@launch
                }
                val events = DecoderEvents(attempt, playback, item, plan, label, policy, host.debuggable) { outcome ->
                    // Avoid releasing a decoder from its own listener or resuming a stale queue item.
                    host.post { if (attempt.current) conclude(item, outcome) }
                }
                val surface = output.surface
                val backend = host.create(plan.route, PlaybackRequest(clip, clip.uri, pos, state.speed,
                    options.state.value.pitch, plan.route == PlaybackRoute.MPV_SOFTWARE, item.subtitle, surface,
                    plan.toneMap), policy, events)
                events.backend = backend
                this@PlaybackSession.events = events
                player = backend
                backend.prepare()
                output.bind(backend, surface)
                if (state.playing) backend.start()
            } catch (e: CancellationException) { throw e }
            catch (_: LinkageError) { if (attempt.current) fail("当前设备无法加载解码组件") }
            catch (_: Exception) { if (attempt.current) fail("无法打开媒体，请检查文件授权或网络连接") }
        }
    }

    private fun conclude(item: PlaybackItem, outcome: Outcome) {
        val prefs = options.state.value
        when (outcome) {
            Outcome.Ended -> if (prefs.continuous && state.index < state.queue.lastIndex) step(1) else {
                host.abandonFocus()
                playback.publish(state.copy(playing = false, ended = true, loading = false, position = state.duration))
            }
            is Outcome.Failed -> recover(item, item.switch.failed(outcome.videoDecoder, prefs.softwareFallback, traits(item)),
                "自动回退 · ${outcome.message}", outcome.message)
            Outcome.NativeDolby -> {
                val plan = item.switch.preferNativeDolby(prefs.softwareFallback, traits(item))
                recover(item, plan, if (plan?.route == PlaybackRoute.EXO2) "保留杜比视界输出"
                    else "自动回退 · Media3 无法解码杜比视界", "当前设备无法解码此杜比视界视频")
            }
            Outcome.RangeRejected -> recover(item, item.switch.rangeRejected(traits(item)),
                "屏幕不支持此 HDR 输入", "屏幕不支持此 HDR 输入")
        }
    }

    private fun recover(item: PlaybackItem, plan: BackendPlan?, reason: String, message: String) {
        if (plan == null) return fail(message)
        item.reason = reason
        restart(item)
    }

    private fun fail(message: String) {
        val position = currentPosition()
        releasePlayer()
        host.abandonFocus()
        playback.publish(state.copy(error = message, loading = false, playing = false, position = position))
    }

    private fun releasePlayer() {
        attempts.invalidate()
        output.unbind()
        events = null
        pending?.cancel()
        save()
        playback.loaded = false
        val old = player
        player = null
        old?.release()
    }

    override fun pause(value: Boolean, transient: Boolean) {
        if (state.clip == null) return
        if (!value && (state.ended || state.error != null)) {
            val item = item ?: return
            val before = item.switch.plan.route
            if (item.switch.replay(settings, traits(item)).route != before) item.reason = ""
            start(item, state.copy(playing = true), when {
                state.ended -> 0L
                item.unresolved -> -1L
                else -> state.position
            })
            return
        }
        if (value) {
            player?.pause()
            playback.state = state.copy(position = currentPosition())
            save()
            if (!transient) host.abandonFocus()
        } else if (host.acquireFocus()) player?.start() else return
        playback.publish(state.copy(playing = !value))
    }

    override fun seek(ms: Long) {
        if (!playback.loaded || state.duration <= 0) return
        val t = ms.coerceIn(0, state.duration)
        player?.seekTo(t)
        playback.publish(state.copy(position = t))
        save()
    }
    override fun speed(rate: Double, correct: Boolean?) {
        if (!rate.toFloat().isFinite() || rate.toFloat() <= 0) return
        player?.setSpeed(rate.toFloat(), correct ?: options.state.value.pitch)
        playback.publish(state.copy(speed = rate, position = currentPosition()))
    }
    override fun pitch(enabled: Boolean) = options.change { it.copy(pitch = enabled) }
    override fun select(kind: String, id: Int) {
        val item = item ?: return
        if (kind != "sub" && kind != "audio") return
        if (id >= 0 && state.tracks.none { it.id == id && it.kind == kind }) return
        item.choices.choose(kind, id, state.tracks)
        if (kind == "sub") item.awaitingSubtitle = false
        events?.select(kind, id)
    }

    // Belongs to the item, so a backend change while the file is checked does not lose it.
    override fun subtitle(uri: Uri) {
        val item = item?.takeIf { state.error == null } ?: return
        item.subtitleJob?.cancel()
        item.subtitleJob = scope.launch {
            val config = host.loadSubtitle(uri) ?: return@launch
            if (this@PlaybackSession.item !== item || state.error != null) return@launch
            item.subtitle = config
            item.awaitingSubtitle = true
            restart(item)
        }
    }
    override fun removeSubtitle() {
        val item = item ?: return
        item.subtitleJob?.cancel()
        if (item.subtitle == null) return
        item.choices.removeExternal()
        item.subtitle = null
        item.awaitingSubtitle = false
        restart(item)
    }

    // Retire the backend before its network source disappears: a read that fails while
    // closing then belongs to no attempt. Closing the source at once, not after the
    // asynchronous mpv close, unblocks that read and cannot hit a newer playlist.
    override fun stop() {
        queue.cancel()
        item?.subtitleJob?.cancel()
        releasePlayer()
        item = null
        host.closeNetwork()
        host.abandonFocus()
        playback.publish(Now())
    }
    fun destroy() {
        stop()
        output.clear()
        scope.cancel()
    }
}
