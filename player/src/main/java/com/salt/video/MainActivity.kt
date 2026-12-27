package com.salt.video

import android.app.PictureInPictureParams
import android.content.*
import android.content.res.Configuration
import android.net.Uri
import android.content.pm.ActivityInfo
import android.view.WindowManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.dp
import android.os.*
import android.provider.OpenableColumns
import android.util.Rational
import android.widget.Toast
import androidx.activity.*
import androidx.activity.compose.*
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.foundation.layout.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.animation.core.Animatable
import androidx.core.view.WindowCompat
import kotlin.math.roundToInt
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.moriafly.salt.ui.SaltConfigs
import com.moriafly.salt.ui.SaltTheme
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

internal fun launchDocument(context: Context, action: () -> Unit) {
    try { action() } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, "系统文件选择器不可用", Toast.LENGTH_SHORT).show()
    } catch (_: SecurityException) {
        Toast.makeText(context, "没有访问文件选择器的权限", Toast.LENGTH_SHORT).show()
    }
}

internal fun acceptedDocument(uri: Uri?) = uri?.takeIf { it.scheme == "content" && !it.authority.isNullOrBlank() }

internal fun pauseOnStop(changing: Boolean, pip: Boolean, background: Boolean) =
    !changing && !pip && !background

internal fun darkAppearance(theme: String, system: Boolean) = when (theme) {
    "dark" -> true
    "light" -> false
    else -> system
}

internal fun returnOrientation(home: Int, windowed: Boolean, external: Boolean): Int? = when {
    windowed || external -> null
    home == Configuration.ORIENTATION_PORTRAIT -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
    home == Configuration.ORIENTATION_LANDSCAPE -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    else -> null
}

// Ticks stop here instead of recomposing the theme, the library and the transition.
@Composable
private fun LivePlayer(player: PlaybackController, pip: Boolean, closing: Boolean, fullyCovered: Boolean,
    close: () -> Unit, small: () -> Unit) {
    val now by player.ui.collectAsState()
    PlayerScreen(player, now, pip, closing, fullyCovered, close, small)
}

class MainActivity : ComponentActivity() {
    private val playback by viewModels<PlaybackViewModel> { PlaybackViewModel.Factory }
    private val options get() = (application as VideoApp).options
    private val connection by lazy {
        MediaController.Builder(this, SessionToken(this, ComponentName(this, PlaybackService::class.java)))
            .buildAsync()
    }
    private var externalOnly by mutableStateOf(false)
    private var pip by mutableStateOf(false)
    private val file = registerForActivityResult(OpenDocument()) { acceptedDocument(it)?.let { u ->
        runCatching { contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        openUri(u)
    } }
    private val folder = registerForActivityResult(OpenDocumentTree()) { acceptedDocument(it)?.let(Library::addTree) }
    private val access = registerForActivityResult(RequestMultiplePermissions()) { Library.scan() }
    private fun ask() = access.launch(when {
        Build.VERSION.SDK_INT >= 34 -> arrayOf("android.permission.READ_MEDIA_VIDEO","android.permission.READ_MEDIA_VISUAL_USER_SELECTED")
        Build.VERSION.SDK_INT >= 33 -> arrayOf("android.permission.READ_MEDIA_VIDEO")
        else -> arrayOf("android.permission.READ_EXTERNAL_STORAGE")
    })
    private fun openUri(uri: Uri) {
        if (uri.scheme !in setOf("content","https","http")) return
        if (uri.scheme != "content" && networkHttpUrl(uri.toString()) == null) {
            Toast.makeText(this, "网络地址无效，请通过服务器表单填写账号", Toast.LENGTH_SHORT).show()
            if (externalOnly) finish()
            return
        }
        val resolver = applicationContext.contentResolver
        playback.open {
            val title = withContext(Dispatchers.IO) {
                if (uri.scheme == "content") runCatching {
                    resolver.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)
                        ?.use { if (it.moveToFirst()) it.getString(0) else null }
                }.getOrNull() else uri.lastPathSegment
            }
            listOf(Clip(uri.toString(),title?.takeIf { it.isNotBlank() } ?: "外部媒体")) to 0
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.action != Intent.ACTION_VIEW) { externalOnly = false; Library.scan() }
        if (intent.action == Intent.ACTION_VIEW) intent.data?.let(::openUri)
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        externalOnly = intent.action == Intent.ACTION_VIEW
        enableEdgeToEdge()
        window.attributes = window.attributes.apply {
            rotationAnimation = WindowManager.LayoutParams.ROTATION_ANIMATION_CROSSFADE
        }
        connection.addListener({
            if (runCatching { connection.get() }.isFailure)
                Toast.makeText(this,"播放器服务连接失败",Toast.LENGTH_LONG).show()
        },mainExecutor)
        if (externalOnly && (savedInstanceState == null || playback.idle)) {
            val uri = intent.data
            if (uri == null || uri.scheme !in setOf("content", "https", "http")) {
                finish()
                return
            }
            openUri(uri)
        }
        setContent {
            val prefs by options.state.collectAsState()
            val dark = darkAppearance(prefs.theme, isSystemInDarkTheme())
            val screen by playback.state.collectAsState()
            val (engine, now) = screen
            val accent = if (dark) Color(0xff9ec5ff) else Color(0xff0966de)
            SaltTheme(configs=SaltConfigs.default(isDarkTheme=dark)) {
                MaterialTheme(colorScheme=if (prefs.studio) studioColors(dark) else if (dark) darkColorScheme(primary=accent,background=Color(0xff101114),
                    surface=Color(0xff1b1c20),surfaceContainer=Color(0xff20232a),primaryContainer=Color(0xff173c68),onPrimaryContainer=Color(0xffcfe5ff),secondaryContainer=Color(0xff26354c)) else lightColorScheme(primary=accent,background=Color(0xfff5f6fa),
                    surface=Color.White,surfaceContainer=Color(0xffedf1f7),surfaceContainerLow=Color(0xfff0f3f8),surfaceContainerHigh=Color(0xffe5ebf4),secondaryContainer=Color(0xffe4ecfa),primaryContainer=Color(0xffdceaff),onPrimaryContainer=Color(0xff064c9e))) {
                    Surface(color=MaterialTheme.colorScheme.background) {
                        // Keep the back stack, search and network state. Skip layout and drawing behind video.
                        val covered = now.clip != null
                        val motion = remember { Animatable(0f) }
                        val fullyCovered by remember { derivedStateOf { motion.value >= 1f } }
                        val currentOrientation = LocalConfiguration.current.orientation
                        // Capture once for the whole queue, including automatic and manual rotations.
                        val homeOrientation = remember(covered) { currentOrientation }
                        val measuredOrientation = remember { mutableIntStateOf(currentOrientation) }
                        var closing by remember(now.clip?.uri) { mutableStateOf(false) }
                        val active = engine
                        val close = { closing = true }
                        LaunchedEffect(covered, closing, pip, active) {
                            when {
                                !covered -> motion.snapTo(0f)
                                closing -> {
                                    playback.pause()
                                    val restore = returnOrientation(homeOrientation, pip || isInMultiWindowMode, externalOnly)
                                    if (restore != null) {
                                        // Keep the SurfaceView covering Home until the window actually resizes.
                                        requestedOrientation = restore
                                        if (measuredOrientation.intValue != homeOrientation) {
                                            motion.snapTo(1f)
                                            // Some tablets ignore orientation requests. Never trap the user.
                                            withTimeoutOrNull(700) {
                                                snapshotFlow { measuredOrientation.intValue }.first { it == homeOrientation }
                                            }
                                            withFrameNanos { }
                                        }
                                    }
                                    motion.animateTo(0f, tween(235, easing = CubicBezierEasing(.38f, 0f, .28f, 1f)))
                                    playback.stop()
                                    if (intent.action == Intent.ACTION_VIEW) finish()
                                }
                                pip -> motion.snapTo(1f)
                                else -> motion.animateTo(1f, tween(295, easing = CubicBezierEasing(.20f, .72f, .22f, 1f)))
                            }
                        }
                        SideEffect {
                            if (!covered) WindowCompat.getInsetsController(window, window.decorView).apply {
                                isAppearanceLightStatusBars = !dark
                                isAppearanceLightNavigationBars = !dark
                            }
                        }
                        if (externalOnly) Box(Modifier.fillMaxSize().background(Color.Black))
                        if (!externalOnly) Box(Modifier.fillMaxSize().layout { measurable, constraints ->
                            if (covered && fullyCovered) layout(constraints.maxWidth, constraints.maxHeight) {}
                            else {
                                val page = measurable.measure(constraints)
                                layout(page.width, page.height) { page.place(0, 0) }
                            }
                        }) {
                            ClipActionsHost {
                                Home(
                                    { q, i -> playback.open(q, i) },
                                    { launchDocument(this@MainActivity) {
                                        file.launch(arrayOf("video/*","audio/*","application/x-matroska"))
                                    } },
                                    { launchDocument(this@MainActivity) { folder.launch(null) } },
                                    ::ask
                                )
                            }
                        }
                        if (active != null && now.clip != null) {
                            BackHandler(onBack = close)
                            Box(Modifier.fillMaxSize().graphicsLayer { alpha = motion.value * .35f }.background(Color.Black))
                            // Move the SurfaceView with its host. Alpha alone cannot fade
                            // the separately composed video layer on Android 12.
                            Box(Modifier.fillMaxSize().onSizeChanged {
                                measuredOrientation.intValue = if (it.width > it.height)
                                    Configuration.ORIENTATION_LANDSCAPE else Configuration.ORIENTATION_PORTRAIT
                            }.graphicsLayer {
                                val remaining = 1f - motion.value
                                translationY = size.height * remaining
                                val radius = 28.dp * (remaining * 4f).coerceAtMost(1f)
                                shape = RoundedCornerShape(topStart = radius, topEnd = radius)
                                clip = true
                            }) {
                                LivePlayer(active, pip, closing, fullyCovered, close) {
                                    val ratio = now.aspect.coerceIn(1f / 2.38f, 2.38f)
                                    runCatching { enterPictureInPictureMode(PictureInPictureParams.Builder()
                                        .setAspectRatio(Rational((ratio * 10_000).roundToInt(),10_000)).build()) }
                                        .onFailure { Toast.makeText(this@MainActivity, "当前无法使用画中画", Toast.LENGTH_SHORT).show() }
                                }
                            }
                            if (closing || !fullyCovered) Box(Modifier.fillMaxSize().pointerInput(Unit) {
                                awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } }
                            })
                        }
                    }
                }
            }
        }
    }
    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode,newConfig)
        if (pip && !isInPictureInPictureMode && !lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED))
            playback.onBackground(pause = true)
        pip = isInPictureInPictureMode
    }
    override fun onResume() {
        super.onResume()
        if (!externalOnly) Library.scan()
    }
    override fun onStop() {
        super.onStop()
        playback.onBackground(pauseOnStop(isChangingConfigurations, isInPictureInPictureMode, options.state.value.background))
    }
    override fun onDestroy() {
        MediaController.releaseFuture(connection)
        super.onDestroy()
    }
}
