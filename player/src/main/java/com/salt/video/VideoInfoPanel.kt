@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.salt.video

import androidx.core.net.toUri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable
fun BoxScope.VideoInfoPanel(engine: PlaybackController, now: Now, progress: () -> Float, onDismiss: () -> Unit) {
    val clip = now.clip ?: return
    val context = LocalContext.current.applicationContext
    key(clip.uri) {
        val file by produceState<VideoInfoFile?>(null) {
            value = withContext(Dispatchers.IO) { readVideoInfo(context, clip.uri.toUri()) }
        }
        // Media3 only allows reading currentTracks on its application thread.
        val formats = remember(engine, now.tracks, now.info, now.loading) { engine.mediaFormats() }
        val sections by produceState<List<VideoInfoSection>>(
            emptyList(), formats, file, now.duration, now.info
        ) {
            val details = file ?: VideoInfoFile()
            value = withContext(Dispatchers.Default) {
                runCatching { videoInfoSections(clip, now.duration, now.info, formats, details) }
                    .getOrElse { videoInfoSections(clip, now.duration, now.info, formats, VideoInfoFile()) }
            }
        }
        BoxWithConstraints(Modifier.fillMaxSize().graphicsLayer { alpha = progress() }) {
            val wide = maxWidth > maxHeight
            val shade = listOf(
                0f to Color.Transparent, .38f to Color(0xC4060A12), 1f to Color(0xEB060A12)
            ).toTypedArray()
            val brush = if (wide) Brush.horizontalGradient(*shade) else Brush.verticalGradient(*shade)
            Box(
                Modifier.fillMaxSize().background(brush).clickable(
                    interactionSource = remember { MutableInteractionSource() }, indication = null,
                    onClickLabel = "关闭视频信息"
                ) { onDismiss() }
            )
            val placement = if (wide) Modifier.align(Alignment.CenterEnd)
                .width(minOf(maxWidth * .58f, 480.dp)).fillMaxHeight()
            else Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(.60f)
            Column(
                placement.graphicsLayer {
                    val distance = (1f - progress()) * 36.dp.toPx()
                    if (wide) translationX = distance else translationY = distance
                }.pointerInput(Unit) {
                    // Keep taps in the sheet from falling through to the dismiss target.
                    awaitPointerEventScope { while (true) awaitPointerEvent() }
                }.windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = 16.dp)
            ) {
                Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { onDismiss() }) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, "返回", tint = Color.White)
                    }
                    Text("视频信息", Modifier.weight(1f).semantics { heading() }, color = Color.White,
                        fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                    if (clip.uri.startsWith("content://")) {
                        val favorites by Library.favorites.collectAsState()
                        val favorite = favorites.any { it.uri == clip.uri }
                        IconButton(onClick = { Library.favorite(clip) }) {
                            Icon(if (favorite) Icons.Rounded.Bookmark else Icons.Rounded.BookmarkBorder,
                                if (favorite) "取消收藏" else "收藏视频",
                                tint = if (favorite) MaterialTheme.colorScheme.primary else Color.White)
                        }
                    }
                }
                LazyColumn(Modifier.fillMaxWidth().weight(1f), contentPadding = PaddingValues(12.dp, 4.dp, 12.dp, 28.dp)) {
                    if (now.playbackRoute.isNotBlank()) item {
                        Text(now.playbackRoute, color = MaterialTheme.colorScheme.primary,
                            style = MaterialTheme.typography.labelLarge,
                            modifier = Modifier.padding(bottom = 4.dp).clip(SaltShapes.Control)
                                .background(MaterialTheme.colorScheme.primary.copy(.12f))
                                .padding(horizontal = 12.dp, vertical = 7.dp))
                    }
                    item { RenderStats(engine, now.playing) }
                    items(sections, key = { it.name }) { section ->
                        Column(Modifier.fillMaxWidth().padding(bottom = 14.dp)) {
                            Text(section.name, Modifier.semantics { heading() }.padding(vertical = 8.dp),
                                color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                            for ((label, value) in section.rows) {
                                Row(Modifier.fillMaxWidth().padding(vertical = 5.dp).semantics(mergeDescendants = true) {}) {
                                    Text(label, Modifier.weight(.31f).padding(end = 8.dp),
                                        color = Color(0xFFCACBD1), fontSize = 14.sp, lineHeight = 21.sp)
                                    Text(value, Modifier.weight(.69f), color = Color.White,
                                        fontSize = 15.sp, lineHeight = 21.sp)
                                }
                            }
                        }
                    }
                    if (file == null || sections.isEmpty() || (now.loading && sections.size == 1)) {
                        item { Text("正在读取媒体信息…", color = Color.White) }
                    } else if (sections.size == 1) {
                        item { Text("暂时没有可用的轨道信息", color = Color.White) }
                    }
                }
            }
        }
    }
}

@Composable
private fun RenderStats(engine: PlaybackController, playing: Boolean) {
    val stats by produceState(engine.frameStats(), engine, playing) {
        do {
            value = engine.frameStats()
            if (playing) delay(1000)
        } while (playing)
    }
    stats?.let {
        Text(it, Modifier.padding(vertical = 8.dp), color = Color.White.copy(.86f),
            style = LocalTextStyle.current.copy(fontSize = 14.sp, lineHeight = 21.sp, fontFeatureSettings = "tnum"))
    }
}
