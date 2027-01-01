@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.salt.video

import android.content.res.Configuration
import androidx.compose.ui.platform.LocalConfiguration
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlinx.coroutines.delay
import java.util.Locale

private fun clock(ms: Long): String {
    val sec = ms.coerceAtLeast(0) / 1000
    return if (sec >= 3600) String.format(Locale.ROOT,"%d:%02d:%02d",sec/3600,sec/60%60,sec%60)
        else String.format(Locale.ROOT,"%02d:%02d",sec/60,sec%60)
}

// Equal-width digits keep the timeline from shifting every second.
private val clockStyle = TextStyle(color = Color.White, fontSize = 12.sp, fontFeatureSettings = "tnum")

@Composable
private fun Tool(icon: ImageVector, label: String, size: Dp = 23.dp, enabled: Boolean = true, action: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) .8f else 1f,
        spring(dampingRatio = .68f, stiffness = 650f), label = "操作反馈")
    IconButton(onClick = action, enabled = enabled, interactionSource = source, modifier = Modifier.size(48.dp)) {
        Crossfade(icon, animationSpec = tween(130), label = "切换图标") { image ->
            Icon(image, label, Modifier.size(size).graphicsLayer {
                scaleX = scale
                scaleY = scale
            }, tint = Color.White.copy(if (enabled) 1f else .38f))
        }
    }
}

// The ticking position is read here, so a running clock only recomposes this row.
@Composable
private fun TimelineRow(engine: PlaybackController, duration: Long, drag: Long?, onDrag: (Long?) -> Unit,
    onSeek: () -> Unit, waiting: Boolean) {
    val position by engine.progress.collectAsState()
    Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(clock(drag ?: position), style = clockStyle, maxLines = 1)
        LemonTimeline(drag ?: position, duration, onDrag, onSeek, Modifier.weight(1f).padding(horizontal = 8.dp))
        Text(if (duration > 0) clock(duration) else if (waiting) "--:--" else "直播", style = clockStyle, maxLines = 1)
    }
}

internal fun waitingForRotation(width: Int, height: Int, aspect: Float, orientation: Int): Boolean =
    when (videoOrientation(width, height, aspect)) {
        android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE -> orientation == Configuration.ORIENTATION_PORTRAIT
        android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT -> orientation == Configuration.ORIENTATION_LANDSCAPE
        else -> false
    }

// Keep a single, already decoded thumbnail above the native plane during the first resize.
// Once revealed, manual rotations and buffering must never bring the thumbnail back.
@Composable
private fun PlaybackCover(now: Now, pip: Boolean, closing: Boolean, windowed: Boolean) {
    val orientation = LocalConfiguration.current.orientation
    val mismatch = waitingForRotation(now.videoWidth, now.videoHeight, now.aspect, orientation)
    var revealed by remember(now.clip?.uri, now.index) { mutableStateOf(false) }
    LaunchedEffect(now.rendered, mismatch, pip, windowed, closing, now.clip?.uri, now.index) {
        if (!now.rendered || revealed || closing) return@LaunchedEffect
        if (mismatch && !pip && !windowed) delay(180) // Large screens may ignore orientation requests.
        withFrameNanos { }
        revealed = true
    }
    AnimatedVisibility(!now.rendered || now.error != null || !revealed || (closing && !pip),
        enter = if (closing) fadeIn(tween(120)) + scaleIn(tween(150), initialScale = 1.035f)
            else EnterTransition.None,
        exit = fadeOut(tween(155)) + scaleOut(tween(175), targetScale = 1.035f)) {
        val preview = rememberPreview(now.clip)
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = if (closing && now.rendered) .58f else 1f)),
            contentAlignment = Alignment.Center) {
            if (preview != null && now.error == null) Image(
                preview, contentDescription = null, modifier = Modifier.fillMaxSize(),
                contentScale = androidx.compose.ui.layout.ContentScale.Fit,
                alpha = if (closing && now.rendered) .32f else .88f)
        }
    }
}

@Composable
fun PlayerScreen(engine: PlaybackController, now: Now, pip: Boolean, closing: Boolean, fullyCovered: Boolean, close: () -> Unit, small: () -> Unit) {
    val activity = checkNotNull(LocalActivity.current)
    val window = activity.window
    val orientation = rememberPlayerOrientation(now, !closing && !pip)
    val frames = remember(activity) { VideoFrameCapture(activity as ComponentActivity) }
    val allowFrame = fullyCovered && !pip && !closing && now.hasFrame()
    DisposableEffect(activity, engine, allowFrame) {
        val host = activity as? MainActivity
        if (allowFrame) host?.captureFrame = { frames.capture(engine) }
        onDispose { host?.captureFrame = null }
    }
    var show by remember(now.clip?.uri, now.index) { mutableStateOf(true) }
    var panel by remember { mutableStateOf(PlayerPanel.Speed) }
    var panelOpen by remember(now.clip?.uri, now.index) { mutableStateOf(false) }
    var drag by remember(now.clip?.uri, pip) { mutableStateOf<Long?>(null) }
    var subtitleSize by remember { mutableFloatStateOf(.053f) }
    LaunchedEffect(engine, subtitleSize) { engine.subtitleSize(subtitleSize) }
    var previousSubtitle by remember(now.clip?.uri, now.index) { mutableStateOf<Track?>(null) }
    LaunchedEffect(now.tracks) {
        now.tracks.firstOrNull { it.kind == "sub" && it.selected }?.let { previousSubtitle = it }
    }
    var interaction by remember { mutableIntStateOf(0) }
    fun reveal() {
        show = true
        interaction++
    }
    fun open(target: PlayerPanel) {
        if (target == PlayerPanel.Tracks) engine.tracks()
        panel = target
        panelOpen = true
    }
    val dismiss = { panelOpen = false }
    val subtitle = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        acceptedDocument(uri)?.let(engine::subtitle)
    }
    DisposableEffect(window) {
        val bars = WindowCompat.getInsetsController(window,window.decorView)
        bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        bars.hide(WindowInsetsCompat.Type.systemBars())
        onDispose {
            bars.show(WindowInsetsCompat.Type.systemBars())
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }
    LaunchedEffect(pip, closing) { if (pip || closing) panelOpen = false }
    val controls = show && !panelOpen && !pip && !closing && fullyCovered
    DisposableEffect(engine, controls) {
        engine.showControls(controls)
        onDispose { engine.showControls(false) }
    }
    LaunchedEffect(now.playing) {
        if (now.playing) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            show = true
        }
    }
    LaunchedEffect(controls, now.playing, drag, now.loading, interaction) {
        if (controls && now.playing && drag == null && !now.loading) {
            delay(3600)
            show = false
        }
    }
    BackHandler(panelOpen, dismiss)
    val panelProgress by animateFloatAsState(if (panelOpen) 1f else 0f,
        tween(if (panelOpen) 230 else 165), label = "面板与磨砂背景")
    var videoView by remember { mutableStateOf<SurfaceView?>(null) }
    val shade = Color(0xFF050912)
    MaterialTheme(colorScheme = remember { darkColorScheme(primary = Color(0xffffda66)) }) {
        BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black)) {
            val width = when (panel) {
                PlayerPanel.Speed -> (maxWidth * .27f).coerceIn(220.dp, 340.dp).coerceAtMost(maxWidth * .88f)
                PlayerPanel.Info -> if (maxWidth > maxHeight) minOf(maxWidth * .58f, 480.dp) else 0.dp
                else -> minOf(380.dp, maxWidth * .9f)
            }
            AndroidView(factory = { ctx ->
                SurfaceView(ctx).apply {
                    videoView = this
                    holder.addCallback(object : SurfaceHolder.Callback {
                        override fun surfaceCreated(h: SurfaceHolder) = frames.attach(h.surface)
                        override fun surfaceChanged(h: SurfaceHolder, format: Int, w: Int, height: Int) =
                            engine.attach(h.surface, w, height)
                        override fun surfaceDestroyed(h: SurfaceHolder) {
                            frames.detach(h.surface)
                            engine.detach(h.surface)
                        }
                    })
                }
            }, modifier = Modifier.align(Alignment.Center).aspectRatio(now.aspect))
            // The native MediaCodec plane retains HDR metadata. libass draws into a
            // separate transparent layer only while an mpv subtitle is selected.
            if (now.subtitlePlane) AndroidView(factory = { ctx ->
                SurfaceView(ctx).apply {
                    setZOrderMediaOverlay(true)
                    holder.setFormat(android.graphics.PixelFormat.TRANSLUCENT)
                    holder.addCallback(object : SurfaceHolder.Callback {
                        override fun surfaceCreated(h: SurfaceHolder) = engine.attachSubtitles(h.surface)
                        override fun surfaceChanged(h: SurfaceHolder, format: Int, w: Int, height: Int) = Unit
                        override fun surfaceDestroyed(h: SurfaceHolder) = engine.attachSubtitles(null)
                    })
                }
            }, modifier = Modifier.align(Alignment.Center).aspectRatio(now.aspect))
            PlaybackCover(now, pip, closing, activity.isInMultiWindowMode)
            if (!pip && now.rendered) ControlGlass(engine, videoView,
                (controls || panelOpen) && !now.loading && now.error == null,
                now.clip?.uri, now.aspect, width, now.playing,
                now.hdr, bottomPanel = panel == PlayerPanel.Info && maxHeight >= maxWidth) { panelProgress }
            AndroidView(factory = { androidx.media3.ui.SubtitleView(it) },
                modifier = Modifier.align(Alignment.Center).aspectRatio(now.aspect), update = {
                    it.setFractionalTextSize(subtitleSize)
                    it.setBottomPaddingFraction(if (controls) .21f else .08f)
                    it.setCues(now.cues)
                })
            if (pip) return@BoxWithConstraints
            PlayerGestures(engine, now, { show = !show }, { reveal() }, { drag = it })
            if (now.loading && fullyCovered && !closing) CircularProgressIndicator(
                Modifier.align(Alignment.Center).size(38.dp), color = Color.White,
                trackColor = Color.White.copy(.2f), strokeWidth = 3.dp)
            if (now.error != null) Column(Modifier.align(Alignment.Center).padding(horizontal = 32.dp).widthIn(max = 380.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(Icons.Rounded.ErrorOutline, null, Modifier.size(34.dp), tint = MaterialTheme.colorScheme.primary)
                Text(now.error, color = Color.White, textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.bodyMedium, maxLines = 4, overflow = TextOverflow.Ellipsis)
                Button(onClick = { engine.open(now.queue, now.index) }) { Text("重新加载") }
            }
            val episodes = now.queue.size > 1
            val compact = maxWidth < (if (episodes) 380.dp else 284.dp)
            AnimatedVisibility(controls && allowFrame, modifier = Modifier.align(Alignment.CenterEnd)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.End)).padding(end = 12.dp),
                enter = fadeIn(tween(160)), exit = fadeOut(tween(130))) {
                Box(Modifier.background(shade.copy(alpha = .46f), androidx.compose.foundation.shape.CircleShape)) {
                    Tool(Icons.Rounded.PhotoCamera, "截取当前帧") {
                        if (allowFrame) frames.capture(engine)
                    }
                }
            }
            AnimatedVisibility(controls, modifier = Modifier.align(Alignment.TopCenter),
                enter = fadeIn(tween(160)) + slideInVertically(tween(220)) { -it / 3 },
                exit = if (closing) fadeOut(tween(85)) else fadeOut(tween(130)) + slideOutVertically(tween(180)) { -it / 3 }) {
                Row(Modifier.fillMaxWidth().background(Brush.verticalGradient(0f to shade.copy(.62f), .52f to shade.copy(.36f), 1f to Color.Transparent))
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top))
                    .padding(8.dp, 2.dp, 8.dp, 5.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Tool(Icons.AutoMirrored.Rounded.ArrowBack, "返回", action = close)
                    Text(now.clip?.title.orEmpty(), Modifier.weight(1f), color = Color.White,
                        fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (compact) Tool(Icons.Rounded.Subtitles, "字幕与音轨") { open(PlayerPanel.Tracks) }
                    Tool(if (orientation.locked) Icons.Rounded.Lock else Icons.Rounded.LockOpen,
                        if (orientation.locked) "解除方向锁定" else "锁定方向") {
                        orientation.toggleLock()
                        reveal()
                    }
                    Tool(Icons.Rounded.PictureInPictureAlt, "画中画", action = small)
                    Tool(Icons.Rounded.Info, "视频信息") { open(PlayerPanel.Info) }
                }
            }
            AnimatedVisibility(controls, modifier = Modifier.align(Alignment.BottomCenter),
                enter = fadeIn(tween(160)) + slideInVertically(tween(220)) { it / 3 },
                exit = if (closing) fadeOut(tween(85)) else fadeOut(tween(130)) + slideOutVertically(tween(180)) { it / 3 }) {
                Column(Modifier.fillMaxWidth().background(Brush.verticalGradient(0f to Color.Transparent, .24f to shade.copy(.35f), .67f to shade.copy(.5f), 1f to shade.copy(.7f)))
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
                    .padding(horizontal = if (compact) 4.dp else 12.dp).padding(bottom = 4.dp)) {
                    TimelineRow(engine, now.duration, drag, { drag = it }, { drag?.let(engine::seek); drag = null },
                        now.error != null || now.loading)
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        if (episodes) Tool(Icons.Rounded.SkipPrevious, "上一集", enabled = now.index > 0) {
                            engine.step(-1)
                        }
                        Tool(if (now.playing) Icons.Rounded.PauseCircleFilled else Icons.Rounded.PlayCircleFilled,
                            if (now.playing) "暂停" else "播放", 34.dp) { engine.pause(now.playing) }
                        if (episodes) Tool(Icons.Rounded.SkipNext, "下一集", enabled = now.index < now.queue.lastIndex) {
                            engine.step(1)
                        }
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = { open(PlayerPanel.Speed) },
                            contentPadding = PaddingValues(horizontal = 8.dp)) {
                            Crossfade(now.speed, animationSpec = tween(140), label = "当前倍速") { speed ->
                                Text(if (speed == 1.0) "倍速" else "${speed.toString().removeSuffix(".0")}×",
                                    color = Color.White, maxLines = 1)
                            }
                        }
                        if (!compact) Tool(Icons.Rounded.Subtitles, "字幕与音轨") { open(PlayerPanel.Tracks) }
                        Tool(Icons.AutoMirrored.Rounded.QueueMusic, "播放列表") { open(PlayerPanel.Queue) }
                        Tool(Icons.Rounded.ScreenRotation, "旋转屏幕") {
                            orientation.rotate()
                            reveal()
                        }
                    }
                }
            }
            if (panelOpen || panelProgress > 0f) {
                if (panel == PlayerPanel.Info) {
                    VideoInfoPanel(engine, now, { panelProgress }, dismiss)
                } else {
                    Box(Modifier.fillMaxSize().graphicsLayer { alpha = panelProgress }
                        .background(Color.Black.copy(.09f))
                        .clickable(remember { MutableInteractionSource() }, indication = null,
                            onClickLabel = "收起面板", onClick = dismiss))
                    LemonPanel(panel, now, engine, previousSubtitle, subtitleSize, { subtitleSize = it },
                        { launchDocument(activity) { subtitle.launch(arrayOf("*/*")) } }, dismiss,
                        Modifier.align(Alignment.CenterEnd).width(width).graphicsLayer {
                            translationX = size.width * (1f - panelProgress)
                            alpha = panelProgress
                        })
                }
            }
        }
    }
}
