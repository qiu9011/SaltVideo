package com.salt.video

import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import kotlin.math.roundToInt

internal enum class PlayerPanel(val title: String) {
    Speed("倍速"), Tracks("字幕与音轨"), Queue("播放列表"), Info("视频信息")
}

private val speeds = listOf(.25, .5, .75, 1.0, 1.25, 1.5, 1.75, 2.0, 2.5, 3.0, 3.5, 4.0)

@Composable
internal fun LemonPanel(
    panel: PlayerPanel,
    now: Now,
    engine: PlaybackController,
    previousSubtitle: Track?,
    subtitleSize: Float,
    onSize: (Float) -> Unit,
    onLoad: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier.fillMaxHeight().semantics { paneTitle = panel.title },
        color = Color.Transparent, contentColor = Color.White
    ) {
        Column(Modifier.background(Brush.horizontalGradient(listOf(
            Color(0xb914141a), Color(0xd607070b)
        ))).windowInsetsPadding(WindowInsets.safeDrawing.only(
            WindowInsetsSides.Vertical + WindowInsetsSides.End
        ))) {
            Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 6.dp, top = 8.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(panel.title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
                if (panel == PlayerPanel.Queue && now.queue.size > 1) Text(
                    "${now.index + 1} / ${now.queue.size}", Modifier.padding(start = 10.dp),
                    style = MaterialTheme.typography.labelMedium, color = Color.White.copy(.68f))
                Spacer(Modifier.weight(1f))
                IconButton(onClick = onDismiss) { Icon(Icons.Rounded.Close, "关闭") }
            }
            HorizontalDivider(Modifier.padding(horizontal = 18.dp), color = Color.White.copy(.12f))
            when (panel) {
                PlayerPanel.Speed -> SpeedList(engine, now.speed, onDismiss)
                PlayerPanel.Queue -> LazyColumn(
                    // Leave the previous item visible for context.
                    state = rememberLazyListState((now.index - 1).coerceAtLeast(0)),
                    contentPadding = PaddingValues(top = 6.dp, bottom = 18.dp)) {
                    itemsIndexed(now.queue) { index, clip ->
                        TrackChoice(clip.title.substringBeforeLast('.').ifBlank { clip.title }, index == now.index,
                            detail = clip.duration.takeIf { it > 0 }?.let(::homeTime)) {
                            if (index != now.index) engine.open(now.queue, index)
                            onDismiss()
                        }
                    }
                }
                PlayerPanel.Tracks -> TrackList(engine, now, previousSubtitle, subtitleSize, onSize, onLoad)
                PlayerPanel.Info -> Unit // VideoInfoPanel owns its responsive layout.
            }
        }
    }
}

@Composable
private fun SpeedList(engine: PlaybackController, speed: Double, onDismiss: () -> Unit) {
    val prefs by Prefs.state.collectAsState()
    val first = (speeds.indexOf(speed) - 2).coerceAtLeast(0)
    LazyColumn(state = rememberLazyListState(if (speed <= 1.25) 0 else first),
        contentPadding = PaddingValues(vertical = 8.dp)) {
        items(speeds) { rate ->
            val selected = speed == rate
            val color by animateColorAsState(if (selected) MaterialTheme.colorScheme.primary else Color.White.copy(.88f),
                label = "倍速选中")
            Row(
                Modifier.fillMaxWidth().selectable(selected, role = Role.RadioButton) {
                    engine.speed(rate)
                    onDismiss()
                }.heightIn(min = 48.dp).padding(horizontal = 18.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(String.format(Locale.ROOT, "×%.2f", rate), color = color, fontSize = 17.sp,
                    style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
                AnimatedVisibility(selected, enter = scaleIn() + fadeIn(), exit = fadeOut()) {
                    LemonSlice(Modifier.padding(start = 10.dp).size(15.dp))
                }
            }
        }
        item {
            HorizontalDivider(Modifier.padding(horizontal = 18.dp), color = Color.White.copy(.12f))
            ToggleRow("变速保持音调", prefs.pitch, engine::pitch)
        }
    }
}

@Composable
private fun TrackList(
    engine: PlaybackController, now: Now, previous: Track?, size: Float,
    onSize: (Float) -> Unit, onLoad: () -> Unit,
) {
    val subs = now.tracks.filter { it.kind == "sub" }
    val embedded = subs.filterNot { it.external }
    val external = subs.firstOrNull { it.external }
    val audio = now.tracks.filter { it.kind == "audio" }
    val active = subs.firstOrNull { it.selected }
    LazyColumn(contentPadding = PaddingValues(bottom = 18.dp)) {
        if (subs.isNotEmpty()) item {
            ToggleRow("显示字幕", active != null) { enabled ->
                val restore = subs.find { previous != null && it.id == previous.id && it.name == previous.name && it.external == previous.external }
                engine.select("sub", if (enabled) (restore ?: external ?: subs.first()).id else -1)
            }
        }
        item { GroupLabel("外挂字幕") }
        item {
            if (external != null) {
                TrackChoice(now.externalSubtitle ?: external.name, external.selected) {
                    if (!external.selected) engine.select("sub", external.id)
                }
            } else if (now.externalSubtitle != null) {
                Text(now.externalSubtitle, Modifier.padding(horizontal = 18.dp), color = Color.LightGray)
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
                TextButton(onClick = onLoad) {
                    Text(if (now.externalSubtitle == null) "载入字幕文件" else "更换文件")
                }
                if (now.externalSubtitle != null) {
                    TextButton(onClick = { engine.removeSubtitle() }) { Text("卸载字幕") }
                }
            }
        }
        item { GroupLabel("内嵌字幕") }
        if (embedded.isEmpty()) item {
            Text(if (now.loading) "正在读取…" else "没有内嵌字幕轨",
                Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
                color = Color.LightGray, style = MaterialTheme.typography.bodyMedium)
        }
        items(embedded) { track ->
            TrackChoice(track.name, track.selected) { if (!track.selected) engine.select("sub", track.id) }
        }
        item {
            Row(verticalAlignment = Alignment.Bottom) {
                GroupLabel("字幕大小")
                Spacer(Modifier.weight(1f))
                Text("${(size / .053f * 100).roundToInt()}%", Modifier.padding(end = 18.dp, bottom = 4.dp),
                    style = MaterialTheme.typography.labelMedium, color = Color.White.copy(.68f))
            }
            Slider(size, onSize, Modifier.padding(horizontal = 18.dp).semantics { contentDescription = "字幕大小" },
                valueRange = .03f..0.1f)
        }
        if (audio.isNotEmpty()) item { GroupLabel("音轨") }
        items(audio) { track ->
            TrackChoice(track.name, track.selected) { if (!track.selected) engine.select("audio", track.id) }
        }
    }
}

@Composable
private fun GroupLabel(text: String) {
    Text(text, Modifier.padding(start = 18.dp, top = 16.dp, bottom = 4.dp).semantics { heading() },
        style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
}

@Composable
private fun ToggleRow(label: String, checked: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(checked, role = Role.Switch, onValueChange = change)
        .heightIn(min = 56.dp).padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(checked, onCheckedChange = null)
    }
}

@Composable
private fun TrackChoice(label: String, selected: Boolean, detail: String? = null, action: () -> Unit) {
    val accent = MaterialTheme.colorScheme.primary
    val tint by animateColorAsState(if (selected) accent else Color.White, tween(160), label = "选轨")
    val fill by animateColorAsState(if (selected) accent.copy(.10f) else Color.Transparent,
        tween(180), label = "选中背景")
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp).clip(SaltShapes.Control).background(fill)
        .selectable(selected, role = Role.RadioButton, onClick = action)
        .heightIn(min = 48.dp).padding(horizontal = 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 8.dp)) {
            Text(label, color = tint, maxLines = 3, overflow = TextOverflow.Ellipsis)
            if (detail != null) Text(detail, color = Color.White.copy(.62f), style = MaterialTheme.typography.labelSmall)
        }
        Box(Modifier.size(24.dp)) {
            androidx.compose.animation.AnimatedVisibility(selected, enter = fadeIn() + scaleIn(initialScale = .55f),
                exit = fadeOut(tween(100)) + scaleOut()) {
                Icon(Icons.Rounded.Check, null, tint = accent)
            }
        }
    }
}
