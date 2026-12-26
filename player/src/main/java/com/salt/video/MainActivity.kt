package com.salt.video

import android.app.PictureInPictureParams
import android.content.*
import android.content.res.Configuration
import android.net.Uri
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
import androidx.lifecycle.lifecycleScope
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.moriafly.salt.ui.SaltConfigs
import com.moriafly.salt.ui.SaltTheme
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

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

class MainActivity : ComponentActivity() {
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
        lifecycleScope.launch {
            val title = withContext(Dispatchers.IO) {
                if (uri.scheme == "content") runCatching {
                    contentResolver.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)
                        ?.use { if (it.moveToFirst()) it.getString(0) else null }
                }.getOrNull() else uri.lastPathSegment
            }
            PlaybackService.current.filterNotNull().first().open(
                listOf(Clip(uri.toString(),title?.takeIf { it.isNotBlank() } ?: "外部媒体")),0)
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
        connection.addListener({
            if (runCatching { connection.get() }.isFailure)
                Toast.makeText(this,"播放器服务连接失败",Toast.LENGTH_LONG).show()
        },mainExecutor)
        if (externalOnly && (savedInstanceState == null || PlaybackService.current.value?.ui?.value?.clip == null)) {
            val uri = intent.data
            if (uri == null || uri.scheme !in setOf("content", "https", "http")) {
                finish()
                return
            }
            openUri(uri)
        }
        setContent {
            val prefs by Prefs.state.collectAsState()
            val dark = darkAppearance(prefs.theme, isSystemInDarkTheme())
            val engine by PlaybackService.current.collectAsState()
            val now = engine?.ui?.collectAsState()?.value ?: Now()
            val accent = if (dark) Color(0xff9ec5ff) else Color(0xff0966de)
            SaltTheme(configs=SaltConfigs.default(isDarkTheme=dark)) {
                MaterialTheme(colorScheme=if (prefs.studio) studioColors(dark) else if (dark) darkColorScheme(primary=accent,background=Color(0xff101114),
                    surface=Color(0xff1b1c20),surfaceContainer=Color(0xff20232a),primaryContainer=Color(0xff173c68),onPrimaryContainer=Color(0xffcfe5ff),secondaryContainer=Color(0xff26354c)) else lightColorScheme(primary=accent,background=Color(0xfff5f6fa),
                    surface=Color.White,surfaceContainer=Color(0xffedf1f7),surfaceContainerLow=Color(0xfff0f3f8),surfaceContainerHigh=Color(0xffe5ebf4),secondaryContainer=Color(0xffe4ecfa),primaryContainer=Color(0xffdceaff),onPrimaryContainer=Color(0xff064c9e))) {
                    Surface(color=MaterialTheme.colorScheme.background) {
                        // Keep the back stack, search and network state. Skip layout and drawing behind video.
                        val covered = now.clip != null
                        val motion = remember { Animatable(0f) }
                        var closing by remember(now.clip?.uri) { mutableStateOf(false) }
                        val active = engine
                        val close = { closing = true }
                        LaunchedEffect(covered, closing, pip, active) {
                            when {
                                !covered -> motion.snapTo(0f)
                                closing -> {
                                    motion.animateTo(0f, tween(255))
                                    active?.stop()
                                    if (intent.action == Intent.ACTION_VIEW) finish()
                                }
                                pip -> motion.snapTo(1f)
                                else -> motion.animateTo(1f, tween(325))
                            }
                        }
                        SideEffect {
                            if (!covered) WindowCompat.getInsetsController(window, window.decorView).apply {
                                isAppearanceLightStatusBars = !dark
                                isAppearanceLightNavigationBars = !dark
                            }
                        }
                        if (externalOnly) Box(Modifier.fillMaxSize().background(Color.Black))
                        if (!externalOnly) Box(Modifier.graphicsLayer {
                            scaleX = 1f - .055f * motion.value
                            scaleY = scaleX
                            alpha = 1f - .72f * motion.value
                        }.layout { measurable, constraints ->
                            if (covered && motion.value >= 1f) layout(constraints.minWidth, constraints.minHeight) {}
                            else {
                                val page = measurable.measure(constraints)
                                layout(page.width, page.height) { page.place(0, 0) }
                            }
                        }) {
                            LibraryBackdrop(prefs, dark)
                            ClipActionsHost {
                                Home(
                                    { q, i -> engine?.open(q, i) },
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
                            // Move the SurfaceView with its host. Alpha alone cannot fade
                            // the separately composed video layer on Android 12.
                            Box(Modifier.fillMaxSize().graphicsLayer {
                                translationY = size.height * (1f - motion.value)
                                clip = true
                            }) {
                                PlayerScreen(active, now, pip, close) {
                                    val ratio = now.aspect.coerceIn(1f / 2.38f, 2.38f)
                                    runCatching { enterPictureInPictureMode(PictureInPictureParams.Builder()
                                        .setAspectRatio(Rational((ratio * 10_000).roundToInt(),10_000)).build()) }
                                        .onFailure { Toast.makeText(this@MainActivity, "当前无法使用画中画", Toast.LENGTH_SHORT).show() }
                                }
                            }
                            if (closing || motion.value < 1f) Box(Modifier.fillMaxSize().pointerInput(Unit) {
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
            PlaybackService.current.value?.pause(true)
        pip = isInPictureInPictureMode
    }
    override fun onResume() {
        super.onResume()
        if (!externalOnly) Library.scan()
    }
    override fun onStop() {
        super.onStop()
        if (pauseOnStop(isChangingConfigurations, isInPictureInPictureMode, Prefs.state.value.background))
            PlaybackService.current.value?.pause(true)
        else PlaybackService.current.value?.save()
    }
    override fun onDestroy() {
        MediaController.releaseFuture(connection)
        super.onDestroy()
    }
}
