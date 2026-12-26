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
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.foundation.layout.Box
import kotlin.math.roundToInt
import androidx.lifecycle.lifecycleScope
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.moriafly.salt.ui.SaltConfigs
import com.moriafly.salt.ui.SaltTheme
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

class MainActivity : ComponentActivity() {
    private val connection by lazy {
        MediaController.Builder(this, SessionToken(this, ComponentName(this, PlaybackService::class.java)))
            .buildAsync()
    }
    private var pip by mutableStateOf(false)
    private val file = registerForActivityResult(OpenDocument()) { it?.let { u ->
        runCatching { contentResolver.takePersistableUriPermission(u,Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        openUri(u)
    } }
    private val folder = registerForActivityResult(OpenDocumentTree()) { it?.let(Library::addTree) }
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
        if (intent.action == Intent.ACTION_VIEW) intent.data?.let(::openUri)
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        connection.addListener({
            if (runCatching { connection.get() }.isFailure)
                Toast.makeText(this,"播放器服务连接失败",Toast.LENGTH_LONG).show()
        },mainExecutor)
        if (intent.action == Intent.ACTION_VIEW && savedInstanceState == null) intent.data?.let(::openUri)
        setContent {
            val dark = isSystemInDarkTheme()
            val engine by PlaybackService.current.collectAsState()
            val now = engine?.ui?.collectAsState()?.value ?: Now()
            val accent = if (dark) Color(0xff9ec5ff) else Color(0xff0966de)
            SaltTheme(configs=SaltConfigs.default(isDarkTheme=dark)) {
                MaterialTheme(colorScheme=if (dark) darkColorScheme(primary=accent,background=Color(0xff101114),
                    surface=Color(0xff1b1c20),surfaceContainer=Color(0xff20232a),primaryContainer=Color(0xff173c68),onPrimaryContainer=Color(0xffcfe5ff),secondaryContainer=Color(0xff26354c)) else lightColorScheme(primary=accent,background=Color(0xfff5f6fa),
                    surface=Color.White,surfaceContainer=Color(0xffedf1f7),surfaceContainerLow=Color(0xfff0f3f8),surfaceContainerHigh=Color(0xffe5ebf4),secondaryContainer=Color(0xffe4ecfa),primaryContainer=Color(0xffdceaff),onPrimaryContainer=Color(0xff064c9e))) {
                    Surface(color=MaterialTheme.colorScheme.background) {
                        // Keep the back stack, search and network state. Skip layout and drawing behind video.
                        val covered = now.clip != null
                        val reveal by animateFloatAsState(if (covered) 0f else 1f,
                            tween(if (covered) 0 else 190), label = "返回媒体库")
                        Box(Modifier.graphicsLayer {
                            alpha = reveal
                            scaleX = .98f + .02f * reveal
                            scaleY = scaleX
                        }.layout { measurable, constraints ->
                            if (covered) layout(0, 0) {}
                            else {
                                val page = measurable.measure(constraints)
                                layout(page.width, page.height) { page.place(0, 0) }
                            }
                        }) {
                            Home({ q,i -> engine?.open(q,i) },{ file.launch(arrayOf("video/*","audio/*","application/x-matroska")) },
                                { folder.launch(null) },::ask)
                        }
                        val active = engine
                        if (active != null && now.clip != null) {
                            BackHandler { active.stop(); if (intent.action == Intent.ACTION_VIEW) finish() }
                            PlayerScreen(active,now,pip,{ active.stop(); if (intent.action == Intent.ACTION_VIEW) finish() }) {
                                val ratio = now.aspect.coerceIn(1f / 2.38f, 2.38f)
                                runCatching { enterPictureInPictureMode(PictureInPictureParams.Builder()
                                    .setAspectRatio(Rational((ratio * 10_000).roundToInt(),10_000)).build()) }
                                    .onFailure { Toast.makeText(this, "当前无法使用画中画", Toast.LENGTH_SHORT).show() }
                            }
                        }
                    }
                }
            }
        }
    }
    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode,newConfig)
        pip = isInPictureInPictureMode
    }
    override fun onResume() {
        super.onResume()
        Library.scan()
    }
    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations && !isInPictureInPictureMode && !Prefs.state.value.background)
            PlaybackService.current.value?.pause(true)
        else PlaybackService.current.value?.save()
    }
    override fun onDestroy() {
        MediaController.releaseFuture(connection)
        super.onDestroy()
    }
}
