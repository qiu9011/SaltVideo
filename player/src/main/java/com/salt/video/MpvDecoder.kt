@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.salt.video

import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.Surface
import androidx.media3.common.Format
import com.edde746.mpv.*
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToLong

internal fun mpvTime(seconds: Double?): Long? =
    seconds?.takeIf { it.isFinite() && it >= 0 }?.let { (it * 1000).roundToLong() }

// A single ordered command lane also serializes release → attach across rapid queue changes.
// No mpv call (including a property read or loading the native libraries) runs on main.
private val mpvCommands = Executors.newSingleThreadExecutor { task -> Thread(task, "Salt-mpv") }

internal suspend fun awaitMpvRelease() {
    val drained = kotlinx.coroutines.CompletableDeferred<Unit>()
    mpvCommands.execute { drained.complete(Unit) }
    drained.await()
}

// Session lifecycle and events. Fields without @Volatile belong to the command lane.
internal class MpvDecoder(
    private val service: PlaybackService,
    private val events: PlaybackEvents,
) : MpvPlayer.Listener {
    private val main = Handler(Looper.getMainLooper())
    private val input = MpvInput(service)
    private val pendingSeek = AtomicLong(-1)
    @Volatile private var retired = false
    @Volatile private var positionMs = 0L
    @Volatile private var drops = 0
    @Volatile private var stats: MpvStats? = null
    @Volatile private var mediaFormats = emptyList<Format>()
    private var player: MpvPlayer? = null

    private var parking: MpvPlaceholderSurface? = null
    private var output: Surface? = null
    private var running = false
    private var sourceFps: Double? = null
    private var votedRate = 0f

    private fun updateRate() {
        val surface = output ?: return
        if (surface === parking?.surface) return
        val vote = videoRate(sourceFps?.toFloat() ?: 0f, rate, running && !caching)
        if (vote != votedRate) {
            surface.voteVideoRate(vote)
            votedRate = vote
        }
    }

    private val power by lazy { service.getSystemService(PowerManager::class.java) }
    private var subtitleOutput: Surface? = null
    private var generation = 0L
    private var subtitleGeneration = 0L

    private var mode = MpvMode.DIRECT
    private var direct = false
    private var display: Set<DynamicRange>? = null
    private var source: MpvSource? = null
    private var stream: DecoderKey? = null
    private var range = DynamicRange.SDR
    private var hdrSeen = false
    private var pqOutput = false
    private var hasVideo = false
    private var remote = false

    private var duration = 0L
    private var rate = 1.0
    private var controls = false
    private var subtitleCodec: String? = null
    private var ready = false
    private var caching = false
    private var external: Pair<String, String>? = null
    private val seeks = SeekMerger()
    private val stall = StallWatch()
    private val meter = FrameMeter()
    private var stableSince = -1L
    private var blamed = false
    private var limitedMode = false
    private var lastStatsAt = 0L
    private var lastInfo = ""
    private var outputLabel = ""

    private fun post(block: PlaybackEvents.() -> Unit) {
        main.post { if (!retired) events.block() }
    }

    private fun dispatch(block: () -> Unit) {
        mpvCommands.execute {
            if (retired) return@execute
            try {
                block()
            } catch (_: LinkageError) {
                post { failed("设备无法加载 mpv 原生库") }
            } catch (_: SecurityException) {
                post { failed("无法读取媒体，请检查文件授权") }
            } catch (refused: NetworkIssue) {
                post { failed(refused.display, videoDecoder = false) }
            } catch (_: java.io.IOException) {
                post { failed(if (remote) "无法打开网络媒体，请检查连接" else "无法打开媒体文件") }
            } catch (_: Exception) {
                post { failed("mpv 初始化或播放失败") }
            }
        }
    }

    // A refused runtime adjustment leaves playback as it was. Only opening a file may fail it.
    private fun command(block: MpvPlayer.() -> Unit) = dispatch {
        try {
            player?.block()
        } catch (_: MpvException) {
        }
    }

    fun prepare(request: PlaybackRequest) {
        positionMs = request.position.coerceAtLeast(0)
        dispatch {
            remote = request.url.startsWith("remote://")
            val url = input.open(request.url)
            if (retired) return@dispatch
            external = request.subtitle?.let { input.local(it.uri) to (it.label ?: "外挂字幕") }
            val limited = budget(0)
            limitedMode = limited
            rate = request.speed
            mode = if (request.software) MpvMode.SOFTWARE else if (request.toneMap) MpvMode.TONE_MAP else MpvMode.DIRECT
            direct = mode == MpvMode.DIRECT
            display = if (request.toneMap) null else HdrPolicy.read(service, true).supported
            // Fontconfig otherwise attempts to write /var/cache and rescans the whole
            // system font catalogue on each libass initialization. App process only.
            FontCache.ensure(service.cacheDir)
            val options = mpvOptions(mode, request.toneMap, limited,
                mpvThreads(Runtime.getRuntime().availableProcessors(), limited),
                remote, request.position, request.speed, request.pitch)
            val instance = MpvPlayer.create(service, this, hookTimeoutMillis = 3000) {
                setLogLevel("no")
                applyMpvOptions(options, ::setOption)
            }
            player = instance
            if (retired) return@dispatch
            attach(instance, request.surface)
            for (name in listOf("paused-for-cache", "vo-format-rejected"))
                try { instance.observeProperty(name, PropertyFormat.Flag) } catch (_: MpvException) { }
            for (name in listOf("track-list", "video-params"))
                instance.observeProperty(name, PropertyFormat.None)
            instance.observeProperty("hwdec-current", PropertyFormat.String)
            instance.command("loadfile", url, "replace")
        }
    }

    private fun budget(newDrops: Int): Boolean {
        return renderBudget(power.isPowerSaveMode, power.currentThermalStatus, newDrops, false).limited
    }

    // The demuxer is open and no decoder exists yet: the one moment to route a file.
    override fun onHook(player: MpvPlayer, name: String, id: Long) {
        if (name != "on_preloaded") return player.continueHook(id)
        mpvCommands.execute {
            // After a handoff mpv must not open the Surface that Media3 is about to use.
            // Closing continues the hook, as does its timeout if nobody takes over.
            if (!retired && runCatching { route(player) }.getOrDefault(true)) player.continueHook(id)
        }
    }

    private fun route(p: MpvPlayer): Boolean {
        val (source, key) = readMpvSource(p) ?: return true
        this.source = source
        stream = key
        val plan = mpvPlan(mode, source, HardwareVideo.supports(key),
            dolbyDisplay = DynamicRange.DOLBY in display.orEmpty(),
            dolbyDecoder = GpuVoPolicy.nativeDvDecoder(MediaCodecQuery.dvDecoderCandidates, 5) != null)
        when (plan) {
            MpvPlan.Native -> post { preferNativeDolby() }
            is MpvPlan.Reject -> post { failed(plan.message, videoDecoder = true) }
            is MpvPlan.Play -> {
                p.setProperty("hwdec", plan.hwdec)
                if (plan.vo != p.getString("vo")) {
                    direct = plan.vo == "mediacodec"
                    subtitleOutput = null
                    output?.let { p.attachSurfaces(it, null, generation, ++subtitleGeneration, plan.vo) }
                    p.tune("framedrop", mpvFramedrop(direct, limitedMode))
                    post { videoPlane(direct) }
                }
                return true
            }
        }
        return false
    }

    private fun attach(p: MpvPlayer, surface: Surface?) {
        val output = surface?.takeIf { it.isValid } ?: (parking
            ?: MpvPlaceholderSurface.create().also { parking = it }).surface
        subtitleOutput = subtitleOutput?.takeIf { it.isValid }
        if (this.output !== output && votedRate != 0f) this.output?.voteVideoRate(0f)
        votedRate = 0f
        this.output = output
        p.attachSurfaces(output, subtitleOutput, ++generation, subtitleGeneration)
        updateRate()
    }

    fun setSurface(surface: Surface?) = command { attach(this, surface) }
    fun subtitleSurface(surface: Surface?) = command {
        if (!direct) return@command
        subtitleOutput = surface?.takeIf { it.isValid }
        val video = output?.takeIf { it.isValid } ?: return@command
        attachSurfaces(video, subtitleOutput, generation, ++subtitleGeneration)
    }
    fun surfaceSize(width: Int, height: Int) = command {
        if (width <= 0 || height <= 0) return@command
        tune("android-surface-size", "${width}x$height")
        // Both planes share one rectangle. A new value also redraws a paused subtitle,
        // which otherwise keeps its old resolution after a rotation.
        tune("vo-mediacodec-video-rect", "$width,$height,0,0,$width,$height")
    }

    fun volume(level: Float) = command { setProperty("volume", level.coerceIn(0f, 1f) * 100.0) }
    fun play() = command {
        setProperty("pause", false)
        running = true
        updateRate()
        tick()
    }
    fun pause() = command {
        setProperty("pause", true)
        running = false
        main.removeCallbacks(ticker)
        updateRate()
        sample(this)
        meter.reset()
    }
    fun speed(rate: Double, correct: Boolean) = command {
        this@MpvDecoder.rate = rate
        setProperty("audio-pitch-correction", correct)
        setProperty("speed", rate)
        updateRate()
        meter.reset()
    }

    // Dragging replaces the target still waiting for the lane instead of queueing behind it.
    fun seek(ms: Long) {
        positionMs = ms
        if (pendingSeek.getAndSet(ms) < 0) command {
            seeks.request(pendingSeek.getAndSet(-1), SystemClock.elapsedRealtime())?.let { issue(this, it) }
        }
        main.removeCallbacks(settle)
        main.postDelayed(settle, 260)
    }
    private val settle: Runnable = Runnable {
        command {
            seeks.settle(SystemClock.elapsedRealtime())?.let { issue(this, it) }
            if (seeks.unsettled) main.postDelayed(this@MpvDecoder.settle, 260)
        }
    }
    private fun issue(p: MpvPlayer, step: SeekStep) {
        meter.reset()
        try {
            p.command("seek", (step.ms / 1000.0).toString(), if (step.exact) "absolute+exact" else "absolute+keyframes")
        } catch (_: MpvException) {
            seeks.clear()
        }
    }

    fun controlsVisible(visible: Boolean) = command {
        if (controls == visible) return@command
        controls = visible
        placeSubtitles(this)
        if (ready) sample(this)
    }
    private fun placeSubtitles(p: MpvPlayer) { p.tune("sub-pos", mpvSubtitlePosition(subtitleCodec, controls).toString()) }
    fun subtitleSize(fraction: Float) = command {
        setProperty("sub-scale", (fraction / .053).coerceIn(.25, 4.0))
    }
    fun select(kind: String, id: Int) = command {
        setProperty(if (kind == "audio") "aid" else "sid", if (id < 0) "no" else id.toString())
        readTracks(this)
    }
    fun refreshTracks() = command { readTracks(this) }

    private fun readTracks(p: MpvPlayer) {
        val found = readMpvTracks(p, external?.second)
        hasVideo = found.hasVideo
        mediaFormats = found.formats
        sourceFps = if (hasVideo) p.getDouble("container-fps") else null
        updateRate()
        if (found.subtitle != subtitleCodec) {
            subtitleCodec = found.subtitle
            placeSubtitles(p)
        }
        post { tracks(found.tracks) }
    }

    private fun describe(p: MpvPlayer) {
        var width = p.getInt("dwidth") ?: 0
        var height = p.getInt("dheight") ?: 0
        // GLES outputs rotate while drawing and still report the coded orientation.
        if ((p.getInt("video-out-params/rotate") ?: 0) % 180 != 0) width = height.also { height = width }
        if (width > 0 && height > 0) post { videoSize(width, height, width.toFloat() / height) }
        val gamma = p.getString("video-params/gamma")
        val hw = p.getString("hwdec-current")?.takeUnless { it == "no" }
        if (mpvLostHdr(direct && hw == "mediacodec", stream?.codec, hdrSeen, gamma)) {
            fallback("硬件解码器丢失 HDR 信息")
            return
        }
        if (gamma != null) {
            range = mpvInputRange(source?.dolby == 5, gamma)
            hdrSeen = hdrSeen || range != DynamicRange.SDR
            if (!direct && range != DynamicRange.SDR) mpvToneMap(range, limitedMode).forEach { (name, value) -> p.tune(name, value) }
            if (!pqOutput && mpvWantsPq(direct, range, display)) pqOutput = MpvHdrSurface.enable(p)
        }
        val target = if (direct) null else p.getString("video-target-params/gamma")
        outputLabel = mpvOutputLabel(direct, hw, range, target)
        val bits = stream?.bits?.takeIf { it > 0 } ?: streamDepth(stream?.profile,
            p.getString("video-params/pixelformat")).takeIf { it > 0 }
        fun codec(key: String) = p.getString(key)?.takeIf { it.matches(Regex("[A-Za-z0-9_.+-]{1,64}")) }
        val support = HardwareVideo.detail(stream)?.takeIf { hw != null }
        val summary = mpvSummary(hw, outputLabel, bits, codec("video-format"), codec("audio-codec-name"),
            source?.dolby, support?.decoder, support?.hdrProfile, range != DynamicRange.SDR)
        val signature = summary + range
        if (signature != lastInfo) {
            lastInfo = signature
            val shown = range
            if (gamma != null) post { dynamicRange(shown) }
            post { info(summary, shown != DynamicRange.SDR) }
        }
    }

    // One broken session may be noticed several ways. It still counts as one failure.
    private fun blame() {
        if (!blamed) HardwareVideo.failed(stream)
        blamed = true
    }
    private fun fallback(message: String) {
        blame()
        post { failed(message, videoDecoder = true) }
    }

    private fun sample(p: MpvPlayer) {
        if (seeks.idle && pendingSeek.get() < 0) mpvTime(p.getDouble("time-pos"))?.let { positionMs = it }
        val now = SystemClock.elapsedRealtime()
        if (now - lastStatsAt < 950L) return
        lastStatsAt = now
        val late = p.getInt("frame-drop-count") ?: 0
        val decoder = p.getInt("decoder-frame-drop-count") ?: 0
        val limit = budget(late + decoder - drops)
        drops = late + decoder
        if (limit != limitedMode) {
            limitedMode = limit
            p.tune("demuxer-max-bytes", mpvCache(limit))
            p.tune("framedrop", mpvFramedrop(direct, limit))
            if (!direct && range != DynamicRange.SDR) mpvToneMap(range, limit).forEach { (name, value) -> p.tune(name, value) }
        }
        if (running && hasVideo && sourceFps == null) {
            sourceFps = p.getDouble("container-fps")
            updateRate()
        }
        meter.observe(positionMs, now, drops, p.getDouble("estimated-vf-fps") ?: sourceFps)
        stats = MpvStats(outputLabel, sourceFps, meter, decoder, late, direct)
        if (!direct || !hasVideo) return
        val playing = running && p.getFlag("pause") == false && p.getFlag("paused-for-cache") != true
        val stuck = stall.stuck(positionMs, now, playing) {
            if (p.getFlag("eof-reached") == true) null else p.getDouble("demuxer-cache-duration")
        }
        if (stuck) fallback("硬件解码器没有响应")
        // Only sustained playback proves a decoder; many fail minutes after a good first frame.
        if (!playing) stableSince = -1 else if (stableSince < 0) stableSince = now
        else if (now - stableSince >= 30_000 && !blamed) HardwareVideo.worked(stream)
    }

    // Poll on the worker only while playing. No per-frame JNI event stream.
    private val ticker: Runnable = object : Runnable {
        override fun run() {
            if (retired) return
            command {
                if (!running) return@command
                sample(this)
                if (!retired) main.postDelayed(this@MpvDecoder.ticker, if (controls) 340L else if (limitedMode) 2100L else 1500L)
            }
        }
    }
    private fun tick() {
        main.removeCallbacks(ticker)
        if (running) main.postDelayed(ticker, 380)
    }

    override fun onPropertyChange(change: PropertyChange) = command {
        when (change.name) {
            "track-list" -> if (ready) readTracks(this)
            "hwdec-current", "video-params" -> if (ready) describe(this)
            // The plane keeps the chain waiting for another output, so no restart event follows.
            "vo-format-rejected" -> if (direct && (change as? PropertyChange.Flag)?.value == true) fallback("硬件直出不支持当前视频")
            "paused-for-cache" -> {
                val waiting = (change as? PropertyChange.Flag)?.value == true
                if (waiting != caching && ready) {
                    if (waiting) post { buffering() } else post { ready(duration, positionMs) }
                }
                caching = waiting
                updateRate()
            }
        }
    }

    override fun onEvent(event: MpvEvent) = dispatch {
        val p = player ?: return@dispatch
        when (event) {
            is MpvEvent.FileLoaded -> loaded(p)
            is MpvEvent.PlaybackRestart -> restarted(p)
            is MpvEvent.EndFile -> ended(p, event)
            else -> Unit
        }
    }

    private fun loaded(p: MpvPlayer) {
        duration = mpvTime(p.getDouble("duration")) ?: 0L
        external?.let { (url, title) ->
            // A broken sidecar must not take the video down with it.
            try { p.command("sub-add", url, "select", title) } catch (_: MpvException) { }
        }
        input.loaded()
        ready = true
        readTracks(p)
        describe(p)
        if (!caching) post { ready(duration, positionMs) }
    }

    private fun restarted(p: MpvPlayer) {
        if (mpvNeedsGpu(direct, p.getString("hwdec-current"), hasVideo)) return fallback("硬件直出不支持当前视频")
        if (!direct && hasVideo && p.getString("current-vo") == null) {
            if (pqOutput) MpvHdrSurface.reject()
            post { failed("视频输出初始化失败", videoDecoder = true) }
            return
        }
        seeks.landed(SystemClock.elapsedRealtime())?.let { issue(p, it) }
        sample(p)
        describe(p)
        tick()
        post { rendered() }
    }

    private fun ended(p: MpvPlayer, event: MpvEvent.EndFile) {
        main.removeCallbacks(ticker)
        sourceFps = null
        updateRate()
        seeks.clear()
        when (event.reason) {
            EndFileReason.Eof -> {
                running = false
                sample(p)
                if (mpvEarlyEnd(remote, positionMs, duration, rate)) post { failed("网络连接中断，请重试") }
                else post { ended() }
            }
            EndFileReason.Error -> {
                val refused = if (!ready && event.error == MpvError.LoadingFailed) input.refusal() else null
                if (refused != null) {
                    post { failed(refused, videoDecoder = false) }
                    return
                }
                val retry = if (!ready && event.error == MpvError.LoadingFailed) input.fallback() else null
                if (retry != null) {
                    p.command("loadfile", retry, "replace")
                    return
                }
                val failure = mpvFailure(event.error, direct, hasVideo, remote)
                if (failure.video && direct) blame()
                if (failure.video && pqOutput) MpvHdrSurface.reject()
                post { failed(failure.message, failure.video) }
            }
            else -> Unit
        }
    }

    fun formats() = mediaFormats
    fun position() = positionMs
    fun droppedFrames() = drops
    fun frameStats() = stats?.label

    fun release() {
        retired = true
        java.util.concurrent.ForkJoinPool.commonPool().execute(input::cancel)
        main.removeCallbacks(ticker)
        main.removeCallbacks(settle)
        mpvCommands.execute {
            try {
                running = false
                updateRate()
                player?.close()
            } finally {
                player = null
                parking?.close()
                input.close()
            }
        }
    }
}
