package com.salt.video

import android.net.Uri
import android.view.Surface
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import kotlin.coroutines.ContinuationInterceptor

class PlaybackSessionTest {
    private val log = mutableListOf<String>()
    private val posted = ArrayDeque<() -> Unit>()
    private val prefs = object : OptionsStore {
        override val state = MutableStateFlow(Options())
        override suspend fun awaitReady() = Unit
        override fun change(edit: (Options) -> Options) { state.value = edit(state.value) }
    }

    private inner class FakePlayer(val route: PlaybackRoute, val request: PlaybackRequest, val events: PlaybackEvents) : BackendPlayer {
        override var position = request.position
        var playing = false
        var released = false
        var speed = request.speed.toFloat() to request.pitch
        val selected = mutableListOf<Pair<String, Int>>()
        override fun prepare() { log += "prepare $route" }
        override fun start() { playing = true }
        override fun pause() { playing = false }
        override fun seekTo(ms: Long) { position = ms }
        override fun setSpeed(rate: Float, pitch: Boolean) { speed = rate to pitch }
        override fun setSurface(surface: Surface?) = Unit
        override fun subtitleSurface(surface: Surface?) = Unit
        override fun surfaceSize(width: Int, height: Int) = Unit
        override fun subtitleSize(fraction: Float) = Unit
        override fun controlsVisible(visible: Boolean) = Unit
        override fun select(kind: String, id: Int) { selected += kind to id }
        override fun refreshTracks() = Unit
        override fun formats() = emptyList<androidx.media3.common.Format>()
        override fun droppedFrames() = 0
        override fun frameStats(): String? = null
        override fun release() { released = true; log += "release $route" }
        fun ready(at: Long = position) {
            events.ready(100_000, at)
            events.rendered()
        }
    }

    private val players = mutableListOf<FakePlayer>()
    private var focusGranted = true
    private var resumeGate: CompletableDeferred<Long>? = null
    private var surfaceGate: CompletableDeferred<Unit>? = null
    private val host = object : PlaybackHost {
        override val debuggable = false
        override fun post(action: () -> Unit) { posted += action }
        override fun acquireFocus() = focusGranted
        override fun abandonFocus() { log += "abandon" }
        override fun display(hdr: Boolean) = HdrPolicy(hdr, setOf(DynamicRange.PQ, DynamicRange.DOLBY))
        override suspend fun awaitSurface(route: PlaybackRoute) { surfaceGate?.await() }
        override fun create(route: PlaybackRoute, request: PlaybackRequest, policy: HdrPolicy, events: PlaybackEvents) =
            FakePlayer(route, request, events).also { players += it }
        override suspend fun resume(uri: String) = resumeGate?.await() ?: 0L
        override suspend fun loadSubtitle(uri: Uri) = null
        override fun closeNetwork() { log += "network" }
    }
    private val sessions = mutableListOf<PlaybackSession>()
    private fun session(context: CoroutineDispatcher = Dispatchers.Unconfined, settle: Long = 0) =
        PlaybackSession(host, prefs, context = context, store = { clip, at, done -> log += "save ${clip.uri} $at $done" },
            settleMs = settle).also { sessions += it }
    private val clips = List(4) { Clip("remote://$it", "$it.mkv", duration = 100_000) }
    private fun drain() { while (posted.isNotEmpty()) posted.removeFirst()() }
    private val player get() = players.last()

    @Test fun removedOrFailedPageNeverStartsAnEmptyUriAndCanBeRetried() {
        for (missing in listOf(true, false)) {
            val session = session()
            val count = players.size
            var fail = true
            val queue = ClipQueue(4) {
                if (fail && !missing) error("read")
                List(4) { i -> clips[i].takeUnless { fail && i == 2 } }
            }
            session.open(queue, 2)
            assertEquals(count, players.size)
            assertNotNull(session.status.value.error)
            assertFalse(session.status.value.playing)
            fail = false
            session.open(queue, if (missing) 3 else 2)
            assertEquals(count + 1, players.size)
            assertEquals(clips[if (missing) 3 else 2], player.request.clip)
            session.stop()
        }
    }

    @After fun close() = sessions.forEach { it.destroy() }

    @Test fun switchingKeepsPositionIntentSpeedTracksAndGeometry() {
        val session = session()
        session.open(clips, 1, 0)
        val first = player
        first.ready()
        first.events.videoSize(1080, 1920, 9f / 16)
        first.events.tracks(listOf(Track(0, "audio", "中文", true), Track(1, "audio", "英文", false), Track(2, "sub", "中文", true)))
        session.select("audio", 1)
        session.select("sub", -1)
        session.speed(1.5)
        session.pause(true)
        first.position = 42_000
        prefs.change { it.copy(preferMpv = true) }

        val now = session.ui.value
        assertEquals(PlaybackRoute.MPV_HARDWARE, player.route)
        assertTrue(first.released)
        assertEquals(42_000L, player.request.position)
        assertEquals(1.5, player.request.speed, 0.0)
        assertFalse(player.playing || now.playing)
        assertEquals(clips[1], now.clip)
        assertEquals(listOf(1080, 1920), listOf(now.videoWidth, now.videoHeight))
        assertEquals(9f / 16, now.aspect, 0f)
        player.ready()
        player.events.tracks(listOf(Track(4, "audio", "中文", true), Track(5, "audio", "英文", false), Track(6, "sub", "中文", true)))
        assertEquals(listOf("audio" to 5, "sub" to -1), player.selected)
    }

    @Test fun settingsThatDoNotMatterLeaveThePlayerAlone() {
        val session = session()
        prefs.change { it.copy(preferMpv = true) }
        session.open(clips, 0, 0)
        player.ready()
        player.events.dynamicRange(DynamicRange.SDR)
        prefs.change { it.copy(hdr = false) }
        prefs.change { it.copy(softwareFallback = false, quality = true, background = true, theme = "dark") }
        assertEquals(1, players.size)
        session.pitch(false)
        assertEquals(1f to false, player.speed)
        assertEquals(1, players.size)
        // The kept backend must still follow the new setting if the stream turns HDR.
        player.events.dynamicRange(DynamicRange.PQ)
        drain()
        assertEquals(2, players.size)
        assertTrue(player.request.toneMap)
    }

    @Test fun quickChangesRunOnlyTheLastOne() = runBlocking {
        val session = session(coroutineContext[ContinuationInterceptor] as CoroutineDispatcher, settle = 40)
        yield()
        session.open(clips, 0, 0)
        withTimeout(5000) { while (players.isEmpty()) delay(5) }
        player.ready()
        player.events.dynamicRange(DynamicRange.SDR)
        repeat(6) { i -> prefs.change { it.copy(preferMpv = i % 2 == 0) }; yield() } // ends where it began
        delay(120)
        assertEquals(1, players.size)
        for (hardware in listOf(false, true, false)) { prefs.change { it.copy(preferMpv = true, hardware = hardware) }; yield() }
        delay(120)
        assertEquals(listOf(PlaybackRoute.EXO2, PlaybackRoute.MPV_SOFTWARE), players.map { it.route })
        session.destroy()
    }

    @Test fun retiredBackendCannotTouchItsReplacement() {
        val session = session()
        session.open(clips, 0, 0)
        val old = player
        old.ready()
        session.step(1)
        val expected = session.ui.value
        old.ready(99_000)
        old.events.ended()
        old.events.failed("late", true)
        old.events.videoSize(1, 1, 1f)
        old.events.preferNativeDolby()
        drain()
        assertEquals(expected, session.ui.value)
        assertEquals(2, players.size)
    }

    @Test fun anOutcomeAlreadyQueuedLosesAgainstAUserCommand() {
        val session = session()
        session.open(clips, 0, 0)
        player.ready()
        player.events.ended()          // would advance to 1
        session.step(1)                // the user got there first
        drain()
        assertEquals(1, session.ui.value.index)
        assertEquals(2, players.size)
        player.events.failed("decoder", true)
        session.step(1)
        drain()
        assertEquals(PlaybackRoute.EXO2, player.route)
        player.events.failed("decoder", true)
        session.stop()
        drain()
        assertNull(session.ui.value.clip)
        assertEquals(3, players.size)
    }

    @Test fun rapidEpisodesOnlyPrepareTheLastOne() {
        surfaceGate = CompletableDeferred()
        val session = session()
        session.open(clips, 0, 0)
        repeat(3) { session.step(1) }
        session.step(1) // past the end
        assertTrue(players.isEmpty())
        surfaceGate!!.complete(Unit)
        assertEquals(listOf("remote://3"), players.map { it.request.clip.uri })
        assertTrue(player.playing)
    }

    @Test fun loadingNeverStoresAPositionOrForgetsToResume() {
        resumeGate = CompletableDeferred()
        val session = session()
        session.open(clips, 0)
        prefs.change { it.copy(preferMpv = true) } // rebuilt before the stored position is known
        session.save()
        session.seek(5)
        resumeGate!!.complete(30_000)
        assertEquals(30_000L, player.request.position)
        prefs.change { it.copy(preferMpv = false) } // rebuilt again before it is ready
        assertEquals(30_000L, player.request.position)
        session.step(1)
        assertTrue(log.none { it.startsWith("save") })
    }

    @Test fun failureBeforeResumeIsKnownDoesNotRestartAtZero() {
        resumeGate = CompletableDeferred<Long>().apply { completeExceptionally(IllegalStateException()) }
        val session = session()
        session.open(clips, 0)
        assertNotNull(session.ui.value.error)
        resumeGate = CompletableDeferred(30_000L)
        session.pause(false)
        assertEquals(30_000L, player.request.position)
    }

    @Test fun stopSavesThenReleasesThenClosesTheSource() {
        val session = session()
        session.open(clips, 0, 0)
        player.ready()
        player.position = 12_000
        log.clear()
        session.stop()
        assertEquals(listOf("save remote://0 12000 false", "release EXO2", "network", "abandon"), log)
        assertEquals(Now(), session.ui.value)
        log.clear()
        session.pause(false)
        session.stop()
        assertEquals(listOf("network", "abandon"), log)
        assertEquals(1, players.size)
    }

    @Test fun stoppedWhileWaitingForTheSurfaceNeverCreatesAPlayer() {
        surfaceGate = CompletableDeferred()
        val session = session()
        session.open(clips, 0, 0)
        session.stop()
        surfaceGate!!.complete(Unit)
        assertTrue(players.isEmpty())
        assertNull(session.ui.value.clip)
    }

    @Test fun pausedDuringPreparationStaysPaused() {
        surfaceGate = CompletableDeferred()
        val session = session()
        session.open(clips, 0, 0)
        session.pause(true)
        surfaceGate!!.complete(Unit)
        player.ready()
        assertFalse(player.playing || session.ui.value.playing)
        focusGranted = false
        session.pause(false)
        assertFalse(player.playing || session.ui.value.playing)
        focusGranted = true
        session.pause(false)
        assertTrue(player.playing && session.ui.value.playing)
    }

    @Test fun decoderFailureFallsBackOnceAndThenReports() {
        val session = session()
        session.open(clips, 0, 0)
        player.ready()
        player.position = 20_000
        player.events.failed("视频解码失败", true)
        drain()
        assertEquals(PlaybackRoute.MPV_SOFTWARE, player.route)
        assertEquals(20_000L, player.request.position)
        assertTrue("自动回退" in session.ui.value.playbackRoute)
        player.events.failed("仍然失败", true)
        drain()
        assertEquals(2, players.size)
        assertEquals("仍然失败", session.ui.value.error)
        assertEquals(20_000L, session.ui.value.position)
        assertTrue(players.all { it.released })
    }

    @Test fun endingAdvancesOrStopsAccordingToTheSetting() {
        val session = session()
        session.open(clips, 2, 0)
        player.ready()
        player.events.ended()
        drain()
        assertEquals(3, session.ui.value.index)
        assertTrue(player.playing)
        player.ready()
        player.events.ended()
        drain()
        assertTrue(session.ui.value.ended)
        assertTrue("save remote://3 100000 true" in log)
        prefs.change { it.copy(preferMpv = true) } // nothing to rebuild until it is replayed
        assertEquals(2, players.size)
        session.pause(false)
        assertEquals(PlaybackRoute.MPV_HARDWARE, player.route)
        assertEquals(0L, player.request.position)
    }

    @Test fun hidingControlsDoesNotFlushHistoryButPauseStillDoes() {
        val session = session()
        session.open(clips, 0, 0)
        player.ready()
        log.clear()
        repeat(3) {
            session.showControls(true)
            player.position += 2_000
            session.showControls(false)
        }
        assertTrue(log.none { it.startsWith("save") })
        session.pause(true)
        assertEquals(1, log.count { it == "save remote://0 6000 false" })
    }

    @Test fun repeatedVisibilityNotificationsDoNotReachTheBackendTwice() {
        val output = PlaybackOutput()
        val changes = mutableListOf<Boolean>()
        output.visibility = { changes += it }
        output.showControls(true)
        output.showControls(false)
        output.showControls(false)
        assertEquals(listOf(true, false), changes)
    }

    @Test fun ticksReachProgressWithoutChangingStatus() = runBlocking {
        val session = session(coroutineContext[ContinuationInterceptor] as CoroutineDispatcher)
        session.open(clips, 0, 0)
        yield()
        player.ready()
        val before = session.status.value
        session.showControls(true)
        player.position = 700
        withTimeout(5000) { while (session.progress.value != 700L) delay(10) }
        assertEquals(700L, session.ui.value.position)
        assertSame(before, session.status.value)
        session.destroy()
    }

    @Test fun sidecarSurvivesASwitchBeforeItIsListed() {
        val item = PlaybackItem(BackendSwitch(PlaybackSettings(false, true, true)))
        item.choices.observe(listOf(Track(1, "sub", "内嵌", true)))
        item.awaitingSubtitle = true
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val playback = PlaybackState(scope, { 0L }) {}
        val attempts = PlaybackAttempts()
        fun events() = DecoderEvents(attempts.begin(), playback, item, item.switch.plan, "", HdrPolicy(true, null), false) {}
        val request = PlaybackRequest(clips[0], "", 0, 1.0, true, false, null, null)
        events() // replaced before it reported any track
        val second = events()
        val backend = FakePlayer(PlaybackRoute.EXO2, request, second).also { second.backend = it }
        second.tracks(listOf(Track(3, "sub", "内嵌", true), Track(4, "sub", "外挂", false, true)))
        assertEquals(listOf("sub" to 4), backend.selected)
        assertFalse(item.awaitingSubtitle)
        scope.cancel()
    }
}
