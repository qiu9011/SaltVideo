package com.salt.video

import android.app.Activity
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.media.AudioManager
import android.hardware.display.DisplayManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

data class PlayerOrientation(
    val locked: Boolean,
    val rotate: () -> Unit,
    val toggleLock: () -> Unit
)

internal fun videoOrientation(width: Int, height: Int, aspect: Float): Int? = when {
    width <= 0 || height <= 0 || !aspect.isFinite() || aspect <= 0f -> null
    aspect > 1f -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    aspect < 1f -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
    else -> null
}

internal fun orientationTarget(pinned: Int?, manual: Int?, automatic: Int?, original: Int, loading: Boolean) =
    pinned ?: manual ?: automatic ?: original.takeUnless { loading }

@Composable
fun rememberPlayerOrientation(now: Now, allowRotation: Boolean): PlayerOrientation {
    val activity = checkNotNull(LocalActivity.current)
    val config = LocalConfiguration.current
    val original = remember(activity) { activity.requestedOrientation }
    var pinned by remember(activity) { mutableStateOf<Int?>(null) }
    var manual by remember(activity, now.clip?.uri, now.index) { mutableStateOf<Int?>(null) }
    val automatic = videoOrientation(now.videoWidth, now.videoHeight, now.aspect)
    // Keep the current direction during preparation, especially between consecutive episodes.
    val target = orientationTarget(pinned, manual, automatic, original, now.loading)
    val windowed = activity.isInPictureInPictureMode || activity.isInMultiWindowMode
    LaunchedEffect(activity, target, windowed, config.orientation, allowRotation) {
        if (allowRotation && !windowed && target != null && activity.requestedOrientation != target) {
            activity.requestedOrientation = target
        }
    }
    DisposableEffect(activity) {
        onDispose {
            if (activity.requestedOrientation != original) activity.requestedOrientation = original
        }
    }
    return PlayerOrientation(pinned != null, rotate = {
        val landscape = config.orientation == Configuration.ORIENTATION_LANDSCAPE
        if (pinned != null) {
            pinned = if (landscape) ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                else ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        } else {
            manual = if (landscape) ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
    }, toggleLock = {
        manual = null
        pinned = if (pinned == null) ActivityInfo.SCREEN_ORIENTATION_LOCKED else null
    })
}

internal fun shiftedPosition(start: Long, duration: Long, delta: Long): Long {
    if (duration <= 0) return 0
    val base = start.coerceIn(0L, duration)
    return base + delta.coerceIn(-base, duration - base)
}

internal fun scrubPosition(start: Long, duration: Long, fraction: Float): Long {
    if (duration <= 0) return 0
    val base = start.coerceIn(0L, duration)
    if (!fraction.isFinite()) return base
    val delta = (fraction.coerceIn(-1f, 1f) * minOf(duration, 180_000L)).roundToLong()
    return shiftedPosition(base, duration, delta)
}

private fun timeLabel(ms: Long): String {
    val s = ms.coerceAtLeast(0) / 1000
    return if (s >= 3600) String.format(Locale.ROOT, "%d:%02d:%02d", s/3600, s/60%60, s%60)
    else String.format(Locale.ROOT, "%02d:%02d", s/60, s%60)
}

private data class Hint(val icon: ImageVector, val label: String, val value: String, val level: Float? = null)

private fun Activity.brightness(): Float {
    val value = window.attributes.screenBrightness
    if (value >= 0f) return value
    val setting = Settings.System.getInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128)
    // OEMs can store screen_brightness on a vendor scale well above 255.
    if (Build.VERSION.SDK_INT >= 36 && Build.VERSION.SDK_INT_FULL >= Build.VERSION_CODES_FULL.BAKLAVA_1) {
        val current = runCatching {
            getSystemService(DisplayManager::class.java)
                .getBrightness(display.displayId, DisplayManager.BRIGHTNESS_UNIT_PERCENTAGE) / 100f
        }.getOrNull()
        if (current != null && current in 0f..1f) {
            val manual = Settings.System.getInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, -1) ==
                Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
            return initialWindowLevel(current, setting, manual)
        }
    }
    return legacyBrightness(setting)
}

// Only use a high-resolution manual setting if its scale agrees with the live display.
// Automatic mode can leave a stale manual setting behind.
internal fun initialWindowLevel(slider: Float, setting: Int, manual: Boolean): Float {
    val live = windowLevel(slider)
    if (!manual || setting <= 255 || live < .2f) return live
    val candidate = listOf(1023, 2047, 4095, 8191, 16383)
        .filter { setting <= it }.map { setting.toFloat() / it }
        .minByOrNull { abs(it - live) }
    return candidate?.takeIf { abs(it - live) <= .08f } ?: live
}

// DisplayManager percentages follow Android's perceptual HLG slider curve.
// WindowManager takes the linear fraction. Keep subsequent drags in window units.
internal fun windowLevel(slider: Float): Float {
    val x = slider.coerceIn(0f, 1f)
    val linear = if (x <= .5f) 4f * x * x
        else kotlin.math.exp((x - .55991073f) / .17883277f) + .28466892f
    return (linear / 12f).coerceIn(.01f, 1f)
}

internal fun legacyBrightness(setting: Int) = if (setting in 0..255) setting / 255f else .5f

private fun Activity.setWindowBrightness(value: Float) {
    window.attributes = window.attributes.apply { screenBrightness = value }
}

private class VolumeControl(private val audio: AudioManager) {
    private val stream = AudioManager.STREAM_MUSIC
    private val min = audio.getStreamMinVolume(stream)
    private val max = audio.getStreamMaxVolume(stream)
    private val initial = audio.getStreamVolume(stream)
    private var last = initial
    private var applied = initial

    fun adjust(delta: Float): Hint {
        val target = (initial + delta * (max - min)).roundToInt().coerceIn(min, max)
        if (target != last && !audio.isVolumeFixed) {
            last = target
            try {
                audio.setStreamVolume(stream, target, 0)
                applied = audio.getStreamVolume(stream)
            } catch (_: SecurityException) {
                last = applied
                return Hint(Icons.Rounded.VolumeOff, "音量", "系统限制")
            }
        }
        val level = (applied - min).toFloat() / (max - min).coerceAtLeast(1)
        return Hint(if (level <= 0) Icons.Rounded.VolumeOff else Icons.Rounded.VolumeUp,
            "媒体音量", if (audio.isVolumeFixed) "固定" else "${(level * 100).roundToInt()}%", level)
    }
}

private enum class Motion { Seek, Brightness, Volume, Fast }

@Composable
fun BoxScope.PlayerGestures(
    engine: PlaybackController, now: Now, onToggle: () -> Unit, onReveal: () -> Unit,
    onSeekPreview: (Long?) -> Unit
) {
    val activity = checkNotNull(LocalActivity.current)
    val audio = remember(activity) { checkNotNull(activity.getSystemService(AudioManager::class.java)) }
    val toggle by rememberUpdatedState(onToggle)
    val reveal by rememberUpdatedState(onReveal)
    val preview by rememberUpdatedState(onSeekPreview)
    val uri = now.clip?.uri
    val index = now.index
    var hint by remember(engine, uri, index) { mutableStateOf<Hint?>(null) }
    DisposableEffect(activity) {
        val original = activity.window.attributes.screenBrightness
        onDispose {
            if (activity.window.attributes.screenBrightness != original) activity.setWindowBrightness(original)
        }
    }
    Box(Modifier.matchParentSize().pointerInput(engine, uri, index) {
        coroutineScope {
            var hide: Job? = null
            var single: Job? = null
            var tapPoint = Offset.Zero
            var tapTime = 0L
            fun dismissLater() {
                hide?.cancel()
                hide = launch { delay(720); hint = null }
            }
            fun doubleTap(x: Float, width: Int) {
                val state = engine.ui.value
                val shift = when {
                    x < width * .3f -> -10_000L
                    x > width * .7f -> 10_000L
                    else -> 0L
                }
                if (shift == 0L) {
                    engine.pause(state.playing)
                } else if (state.duration > 0 && state.error == null) {
                    val target = shiftedPosition(engine.currentPosition(), state.duration, shift)
                    engine.seek(target)
                    hint = Hint(if (shift < 0) Icons.Rounded.Replay10 else Icons.Rounded.Forward10,
                        if (shift < 0) "后退" else "前进", timeLabel(target), target.toFloat() / state.duration)
                    dismissLater()
                }
                reveal()
            }
            awaitEachGesture {
                val down = awaitFirstDown()
                if (size.width <= 0 || size.height <= 0) return@awaitEachGesture
                down.consume()
                val origin = down.position
                val slop = viewConfiguration.touchSlop
                val second = single?.isActive == true &&
                    down.uptimeMillis - tapTime in viewConfiguration.doubleTapMinTimeMillis..viewConfiguration.doubleTapTimeoutMillis &&
                    (origin - tapPoint).getDistance() <= 64.dp.toPx()
                if (second) single?.cancel()
                val start = engine.ui.value.copy(position = engine.currentPosition())
                var motion: Motion? = null
                var target: Long? = null
                var previousSpeed = start.speed
                var fastSpeed = 2.0
                var light = 0f
                var volume: VolumeControl? = null
                var moved = false
                val hold = launch {
                    delay(viewConfiguration.longPressTimeoutMillis)
                    val state = engine.ui.value
                    if (!moved && state.playing && !state.loading && state.error == null &&
                        state.clip?.uri == uri && state.index == index) {
                        previousSpeed = state.speed
                        fastSpeed = if (previousSpeed < 2.0) 2.0 else minOf(4.0, previousSpeed + 1.0)
                        motion = Motion.Fast
                        engine.speed(fastSpeed)
                        hide?.cancel()
                        hint = Hint(Icons.Rounded.FastForward, "松开恢复", "${fastSpeed.toString().removeSuffix(".0")}×")
                    }
                }
                try {
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.singleOrNull() ?: break
                        if (change.id != down.id || change.isConsumed) break
                        val current = engine.ui.value
                        if (current.clip?.uri != uri || current.index != index) break
                        val offset = change.position - origin
                        change.consume()
                        if (!change.pressed) {
                            if (motion == Motion.Seek) target?.let(engine::seek)
                            else if (motion == null && !moved && offset.getDistance() < slop &&
                                change.uptimeMillis - down.uptimeMillis < viewConfiguration.longPressTimeoutMillis) {
                                if (second) doubleTap(origin.x, size.width)
                                else {
                                    tapTime = change.uptimeMillis
                                    tapPoint = origin
                                    single?.cancel()
                                    single = launch { delay(viewConfiguration.doubleTapTimeoutMillis); toggle() }
                                }
                            }
                            break
                        }
                        if (motion == Motion.Fast) continue
                        if (motion == null) {
                            if (offset.getDistance() < slop) continue
                            moved = true
                            hold.cancel()
                            val dx = abs(offset.x)
                            val dy = abs(offset.y)
                            // Lock the dominant axis once. Ignore diagonal jitter and system gesture edges.
                            val edge = 16.dp.toPx()
                            if (origin.x < edge || origin.x > size.width - edge ||
                                origin.y < edge || origin.y > size.height - edge) break
                            motion = when {
                                dx > dy * 1.25f -> {
                                    if (start.duration <= 0 || start.error != null) break
                                    reveal()
                                    Motion.Seek
                                }
                                dy <= dx * 1.25f -> continue
                                origin.x < size.width * .46f -> {
                                    light = activity.brightness()
                                    Motion.Brightness
                                }
                                origin.x > size.width * .54f -> {
                                    volume = VolumeControl(audio)
                                    Motion.Volume
                                }
                                else -> break
                            }
                            hide?.cancel()
                        }
                        val delta = -(offset.y - offset.y.coerceIn(-slop, slop)) / (size.height * .72f)
                        when (motion) {
                            Motion.Seek -> {
                                val position = scrubPosition(start.position, start.duration, offset.x / size.width)
                                target = position
                                preview(position)
                                hint = Hint(if (position < start.position) Icons.Rounded.FastRewind else Icons.Rounded.FastForward,
                                    timeLabel(position), "/ " + timeLabel(start.duration), position.toFloat() / start.duration)
                            }
                            Motion.Brightness -> {
                                val value = (light + delta).coerceIn(.01f, 1f)
                                if (value != activity.window.attributes.screenBrightness) activity.setWindowBrightness(value)
                                hint = Hint(Icons.Rounded.Brightness6, "亮度", "${(value * 100).roundToInt()}%", value)
                            }
                            Motion.Volume -> hint = volume?.adjust(delta)
                            else -> Unit
                        }
                    }
                } finally {
                    hold.cancel()
                    if (motion == Motion.Seek) preview(null)
                    if (motion == Motion.Fast) {
                        val state = engine.ui.value
                        if (state.clip?.uri == uri && state.index == index && state.speed == fastSpeed)
                            engine.speed(previousSpeed)
                        hint = null
                    } else if (motion != null) dismissLater()
                }
            }
        }
    })
    GestureHint(hint)
}

@Composable
private fun BoxScope.GestureHint(hint: Hint?) {
    var last by remember { mutableStateOf<Hint?>(null) }
    SideEffect { if (hint != null) last = hint }
    AnimatedVisibility(hint != null, Modifier.align(Alignment.Center).offset(y = (-42).dp),
        enter = fadeIn(tween(110)) + scaleIn(tween(140), initialScale = .94f),
        exit = fadeOut(tween(160))) {
        val item = hint ?: last ?: return@AnimatedVisibility
        val shape = RoundedCornerShape(22.dp)
        val accent = MaterialTheme.colorScheme.primary
        Column(Modifier.widthIn(min = 198.dp).background(Brush.verticalGradient(
            listOf(Color(0xDD292D35), Color(0xCF11141A))), shape)
            .border(1.dp, Color.White.copy(alpha = .15f), shape).padding(18.dp, 13.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(item.icon, null, Modifier.size(21.dp), tint = accent)
                Spacer(Modifier.width(10.dp))
                Text(item.label, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.width(12.dp))
                Text(item.value, color = accent, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            }
            item.level?.let { fraction ->
                Spacer(Modifier.height(10.dp))
                Box(Modifier.width(164.dp).height(5.dp).background(Color.White.copy(.18f), CircleShape)) {
                    Box(Modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).fillMaxHeight().background(accent, CircleShape))
                }
            }
        }
    }
}
