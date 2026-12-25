@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.salt.video

import android.app.Activity
import android.content.pm.ActivityInfo
import android.view.*
import androidx.activity.compose.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.*
import kotlinx.coroutines.delay
import java.util.Locale

private fun clock(ms: Long): String {
    val sec = ms.coerceAtLeast(0) / 1000
    return if (sec >= 3600) String.format(Locale.ROOT,"%d:%02d:%02d",sec/3600,sec/60%60,sec%60)
        else String.format(Locale.ROOT,"%02d:%02d",sec/60,sec%60)
}

@Composable
private fun Tool(icon: ImageVector, label: String, action: () -> Unit) {
    IconButton(onClick=action) { Icon(icon,label,tint=Color.White) }
}

@Composable
fun PlayerScreen(engine: Engine, now: Now, pip: Boolean, close: () -> Unit, small: () -> Unit) {
    val activity = checkNotNull(LocalActivity.current)
    val window = activity.window
    val prefs by Prefs.state.collectAsState()
    var show by remember { mutableStateOf(true) }
    var panel by remember { mutableStateOf("") }
    var drag by remember { mutableStateOf<Long?>(null) }
    var fast by remember { mutableStateOf(false) }
    var subtitleSize by remember { mutableFloatStateOf(0.053f) }
    val current by rememberUpdatedState(now)
    val subtitle = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) engine.subtitle(uri)
    }
    DisposableEffect(Unit) {
        val bars = WindowCompat.getInsetsController(window,window.decorView)
        bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        bars.hide(WindowInsetsCompat.Type.systemBars())
        onDispose {
            bars.show(WindowInsetsCompat.Type.systemBars())
            activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }
    LaunchedEffect(now.playing) {
        if (now.playing) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }
    LaunchedEffect(show,now.playing,panel,drag,now.loading) {
        if (show && now.playing && panel.isEmpty() && drag == null && !now.loading) {
            delay(3600)
            show = false
        }
        if (!now.playing) show = true
    }
    BackHandler(panel.isNotEmpty()) { panel = "" }
    var videoView by remember { mutableStateOf<SurfaceView?>(null) }
    val white = Color.White
    val shade = Color.Black.copy(alpha=.84f)
    MaterialTheme(colorScheme=darkColorScheme(primary=Color(0xff96c5ff))) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            AndroidView(factory={ ctx ->
                SurfaceView(ctx).apply {
                    videoView = this
                    holder.addCallback(object: SurfaceHolder.Callback {
                        override fun surfaceCreated(h: SurfaceHolder) = Unit
                        override fun surfaceChanged(h: SurfaceHolder, format: Int, w: Int, height: Int) =
                            engine.attach(h.surface)
                        override fun surfaceDestroyed(h: SurfaceHolder) = engine.detach()
                    })
                }
            },modifier=Modifier.align(Alignment.Center).aspectRatio(now.aspect))
            if (!now.rendered || now.error != null) Box(Modifier.fillMaxSize().background(Color.Black))
            if (!pip && now.rendered) ControlGlass(videoView,show && panel.isEmpty() && !now.loading &&
                !now.hdr && now.error==null && now.info.isNotBlank(), now.clip?.uri,now.aspect)
            AndroidView(factory={ androidx.media3.ui.SubtitleView(it) },
                modifier=Modifier.align(Alignment.Center).aspectRatio(now.aspect),update={
                    it.setFractionalTextSize(subtitleSize)
                    it.setCues(now.cues)
                })
            if (pip) return@Box
            Box(Modifier.fillMaxSize().pointerInput(engine) {
                detectTapGestures(
                    onTap={ show = !show },
                    onDoubleTap={ p ->
                        when {
                            p.x < size.width * .3 -> engine.seek(current.position-10000)
                            p.x > size.width * .7 -> engine.seek(current.position+10000)
                            else -> engine.pause(current.playing)
                        }
                        show = true
                    },
                    onLongPress={ fast=true; engine.speed(2.0) },
                    onPress={
                        val old = current.speed
                        try { tryAwaitRelease() } finally { if (fast) { fast=false; engine.speed(old) } }
                    })
            }.pointerInput(engine) {
                detectHorizontalDragGestures(onDragStart={ drag=current.position; show=true },
                    onDragCancel={ drag=null },onDragEnd={ drag?.let(engine::seek); drag=null }) { change, dx ->
                    change.consume()
                    drag=((drag ?: current.position)+dx*minOf(current.duration,180000L)/size.width).toLong()
                        .coerceIn(0L,current.duration.coerceAtLeast(0))
                }
            })
            if (now.loading) CircularProgressIndicator(Modifier.align(Alignment.Center),color=white)
            if (now.error != null) Column(Modifier.align(Alignment.Center).padding(24.dp),
                horizontalAlignment=Alignment.CenterHorizontally) {
                Text(now.error,color=white)
                TextButton(onClick={ engine.open(now.queue,now.index) }) { Text("重新加载") }
            }
            if (fast || drag != null) Text(if(fast) "快进  2×" else clock(drag!!),
                Modifier.align(Alignment.Center).background(shade,CircleShape).padding(18.dp,10.dp),color=white)
            AnimatedVisibility(show && panel.isEmpty(), modifier=Modifier.align(Alignment.TopCenter),
                enter=fadeIn()+slideInVertically { -it/3 },exit=fadeOut()+slideOutVertically { -it/3 }) {
                Row(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(shade,Color.Transparent)))
                    .displayCutoutPadding().padding(8.dp,12.dp,8.dp,24.dp),verticalAlignment=Alignment.CenterVertically) {
                    Tool(Icons.AutoMirrored.Rounded.ArrowBack,"返回",close)
                    Text(now.clip?.title.orEmpty(),Modifier.weight(1f),color=white,maxLines=1,overflow=TextOverflow.Ellipsis)
                    Tool(Icons.Rounded.PictureInPictureAlt,"画中画",small)
                    Tool(Icons.Rounded.ScreenRotation,"旋转") {
                        activity.requestedOrientation = if (activity.resources.configuration.orientation == 1)
                            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                    }
                    Tool(Icons.Rounded.Tune,"播放设置") { engine.tracks(); panel="设置" }
                }
            }
            AnimatedVisibility(show && panel.isEmpty(), modifier=Modifier.align(Alignment.BottomCenter),
                enter=fadeIn()+slideInVertically { it/3 },exit=fadeOut()+slideOutVertically { it/3 }) {
                Column(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent,shade)))
                    .displayCutoutPadding().padding(16.dp,24.dp,16.dp,14.dp)) {
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Text(clock(drag ?: now.position),color=white,fontSize=12.sp)
                        Slider(value=(drag ?: now.position).toFloat().coerceIn(0f,now.duration.coerceAtLeast(1).toFloat()),
                            onValueChange={ drag=it.toLong() },onValueChangeFinished={ drag?.let(engine::seek); drag=null },
                            valueRange=0f..now.duration.coerceAtLeast(1).toFloat(),enabled=now.duration>0,
                            modifier=Modifier.weight(1f).padding(horizontal=10.dp))
                        Text(if(now.duration>0) clock(now.duration) else if (now.error!=null || now.loading) "--:--" else "直播",color=white,fontSize=12.sp)
                    }
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                        Tool(if(now.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,"播放或暂停") { engine.pause(now.playing) }
                        if (now.index < now.queue.lastIndex) Tool(Icons.Rounded.SkipNext,"下一集") { engine.step(1) }
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick={panel="倍速"}) { Text("${now.speed}×",color=white) }
                        Tool(Icons.Rounded.Subtitles,"字幕与音轨") { engine.tracks(); panel="音轨与字幕" }
                        Tool(Icons.AutoMirrored.Rounded.QueueMusic,"播放列表") { panel="播放列表" }
                    }
                }
            }
            if (panel.isNotEmpty()) Box(Modifier.fillMaxSize().background(Color.Black.copy(.3f))
                .clickable { panel="" })
            AnimatedVisibility(panel.isNotEmpty(),modifier=Modifier.align(Alignment.CenterEnd),
                enter=slideInHorizontally { it }+fadeIn(),exit=slideOutHorizontally { it }+fadeOut()) {
                Surface(Modifier.widthIn(max=400.dp).fillMaxWidth().fillMaxHeight(),
                    color=Color(0xf51c1e23),contentColor=Color.White,shape=RoundedCornerShape(topStart=28.dp,bottomStart=28.dp)) {
                    LazyColumn(Modifier.displayCutoutPadding(), contentPadding=PaddingValues(18.dp)) {
                        item { Row(verticalAlignment=Alignment.CenterVertically) {
                            Text(panel,Modifier.weight(1f),style=MaterialTheme.typography.titleLarge)
                            Tool(Icons.Rounded.Close,"关闭") { panel="" }
                        } }
                        when(panel) {
                            "播放列表" -> itemsIndexed(now.queue) { i,clip ->
                                Choice(clip.title,i==now.index) { engine.open(now.queue,i); panel="" }
                            }
                            "倍速" -> {
                                item { Choice("变速不变调",prefs.pitch) { engine.pitch(!prefs.pitch) } }
                                items(listOf(0.5,0.75,1.0,1.25,1.5,1.75,2.0,2.5,3.0,4.0)) { rate ->
                                    Choice("$rate×",rate==now.speed) { engine.speed(rate); panel="" }
                                }
                            }
                            "音轨与字幕" -> {
                                item { Text("音轨",color=MaterialTheme.colorScheme.primary) }
                                items(now.tracks.filter { it.kind=="audio" }) { t ->
                                    Choice(t.name,t.selected) { engine.select(t.kind,t.id) }
                                }
                                item {
                                    Text("字幕",color=MaterialTheme.colorScheme.primary)
                                    Choice("关闭字幕",now.tracks.none { it.kind=="sub" && it.selected }) { engine.select("sub",-1) }
                                    Choice("载入外挂字幕",false) { subtitle.launch(arrayOf("*/*")) }
                                }
                                items(now.tracks.filter { it.kind=="sub" }) { t ->
                                    Choice(t.name,t.selected) { engine.select(t.kind,t.id) }
                                }
                                item {
                                    Text("字幕大小")
                                    Slider(subtitleSize,{ subtitleSize=it },valueRange=.03f..0.1f)
                                }
                            }
                            else -> item {
                                Text(now.info,Modifier.padding(vertical=12.dp),color=Color.LightGray)
                                Text("GSYVideoPlayer  ·  MediaCodec  ·  SurfaceView",style=MaterialTheme.typography.bodySmall,color=Color.LightGray)
                                if (now.clip?.uri?.startsWith("content://")==true) {
                                    val fav by Library.favorites.collectAsState()
                                    Choice("收藏视频",fav.any { it.uri==now.clip?.uri }) { Library.favorite(now.clip!!) }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Choice(label: String, selected: Boolean, action: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick=action).padding(vertical=16.dp),
        verticalAlignment=Alignment.CenterVertically) {
        Text(label,Modifier.weight(1f),color=if (selected) MaterialTheme.colorScheme.primary else Color.White)
        if (selected) Icon(Icons.Rounded.Check,null,tint=MaterialTheme.colorScheme.primary)
    }
}
