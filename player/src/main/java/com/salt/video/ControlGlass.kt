@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.salt.video

import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas as NativeCanvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.ComposeShader
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.Shader
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.PixelCopy
import android.view.Surface
import android.view.SurfaceView
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withClip
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.*
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.flow.*

// PixelCopy blocks its caller through Android 13, so requests stay off the main thread.
// The same thread owns every pixel array.
private val glassHandler by lazy { Handler(HandlerThread("SaltGlass").apply { start() }.looper) }
private val glassWorker by lazy { glassHandler.asCoroutineDispatcher() }

private class GlassTarget(val w: Int, val h: Int) {
    private var copy: Bitmap? = null
    private val raw = IntArray(w * h)
    private val scratch = IntArray(w * h)
    private val soft = IntArray(w * h)
    private val history = IntArray(w * h)
    private val shown = IntArray(w * h)
    private var softArea: GlassArea? = null
    private var historyArea: GlassArea? = null
    private val bitmaps = arrayOfNulls<Bitmap>(3)
    val slots = GlassSlots(bitmaps.size)
    var loaded = false
        private set

    // Downscale a copy of the player's own video surface. Keep video on its native SurfaceView.
    // The whole frame is requested: cost is per request, and two bands would need two of them.
    suspend fun capture(surface: Surface): Boolean {
        // PixelCopy has no request cancellation. A cancelled request keeps its bitmap for good.
        val target = copy ?: createBitmap(w, h)
        copy = null
        val done = suspendCancellableCoroutine { continuation ->
            try {
                PixelCopy.request(surface, target, { result ->
                    if (continuation.isActive) continuation.resume(result == PixelCopy.SUCCESS)
                }, glassHandler)
            } catch (_: IllegalArgumentException) {
                continuation.resume(false)
            }
        }
        copy = target
        if (done) {
            target.getPixels(raw, 0, w, 0, 0, w, h)
            softArea = null
            loaded = true
        }
        return done
    }

    // Returns false when the result looks the same as the bitmap already on screen.
    fun render(slot: Int, area: GlassArea, restart: Boolean): Boolean {
        if (softArea?.covers(area) != true) {
            softenFrame(raw, scratch, w, h, soft, area)
            softArea = area
        }
        val fresh = restart || historyArea?.covers(area) != true
        smoothGlass(soft, history, w, h, fresh, area)
        historyArea = area
        if (!fresh && !glassDiffers(history, shown, w, h, area)) return false
        history.copyInto(shown)
        val bitmap = bitmaps[slot] ?: createBitmap(w, h).also { bitmaps[slot] = it }
        bitmap.setPixels(history, 0, w, 0, 0, w, h)
        return true
    }

    fun acquire(): Int = slots.acquire().takeIf { it >= 0 }
        ?: slots.steal().also { if (it >= 0) bitmaps[it] = null }
    fun bitmap(slot: Int) = checkNotNull(bitmaps[slot])
}

private class GlassFrame(val target: GlassTarget, val bitmap: Bitmap, val area: GlassArea, val serial: Long)

private class GlassSampler(private val aspect: Float, private val hdr: Boolean, private val debug: Boolean) {
    var frame by mutableStateOf<GlassFrame?>(null)
        private set
    var ready by mutableStateOf(false)
        private set
    // Heat or a protected surface: a plain tint replaces the picture.
    var still by mutableStateOf(false)
        private set
    private var target: GlassTarget? = null
    private var shownShape: GlassGeometry? = null
    private var shownAt = 0L
    private val copyTimes = SampleTimes()
    private val filterTimes = SampleTimes()
    private var captures = 0
    private var updates = 0

    fun clear() {
        frame = null
        ready = false
        still = false
        shownShape = null
        target = null
    }

    private fun plain() {
        still = true
        ready = true
    }

    private fun target(edge: Int): GlassTarget {
        val w = min(edge.toFloat(), edge * aspect).roundToInt().coerceAtLeast(1)
        val h = min(edge.toFloat(), edge / aspect).roundToInt().coerceAtLeast(1)
        return target?.takeIf { it.w == w && it.h == h } ?: GlassTarget(w, h).also { target = it }
    }

    private suspend fun show(t: GlassTarget, shape: GlassGeometry, restart: Boolean = false): Boolean {
        shownShape = shape
        val slot = t.acquire()
        if (slot < 0) return false
        var changed = false
        try {
            val area = shape.area(t.w, t.h)
            changed = withContext(glassWorker) {
                val begin = SystemClock.elapsedRealtimeNanos()
                t.render(slot, area, restart).also {
                    if (debug) filterTimes.add((SystemClock.elapsedRealtimeNanos() - begin) / 1e6f)
                }
            }
            shownAt = SystemClock.uptimeMillis()
            if (changed) {
                frame = GlassFrame(t, t.bitmap(slot), area, t.slots.publish(slot))
                ready = true
                updates++
            }
        } finally {
            t.slots.release(slot)
        }
        return changed
    }

    // An opening panel is filled from the last capture instead of waiting for the next one.
    private suspend fun hold(until: Long, t: GlassTarget, shape: () -> GlassGeometry?) {
        while (true) {
            val left = until - SystemClock.uptimeMillis()
            if (left <= 0) return
            withTimeoutOrNull(left) {
                snapshotFlow(shape).first { it != null && it != shownShape }
                true
            } ?: return
            shape()?.let { show(t, it) }
        }
    }

    // A paused picture only changes after a seek.
    private suspend fun waitForSeek(t: GlassTarget, engine: PlaybackController, shape: () -> GlassGeometry?) {
        val from = engine.ui.value.position
        while (true) {
            val seek = merge(
                snapshotFlow(shape).filter { it != null && it != shownShape }.map { false },
                engine.ui.filter { it.position != from }.map { true }
            ).first()
            if (seek) return delay(250)
            val next = shape() ?: continue
            if (t.loaded) show(t, next) else shownShape = next
        }
    }

    suspend fun run(
        view: SurfaceView, engine: PlaybackController, playing: Boolean,
        shape: () -> GlassGeometry?, power: () -> PowerPlan
    ) {
        var failures = 0
        var quiet = 0
        target?.takeIf { it.loaded }?.let { t ->
            shape()?.takeIf { it != shownShape }?.let { show(t, it) }
        }
        if (playing) delay(if (hdr) 180L else 65L)
        while (true) {
            // Controls over black bars need no picture at all.
            val wanted = shape() ?: snapshotFlow(shape).filterNotNull().first()
            val plan = power()
            val budget = plan.glass
            val begin = SystemClock.uptimeMillis()
            if (!budget.capture) {
                plain()
                delay(budget.interval)
                continue
            }
            val t = target(budget.edge)
            val surface = view.holder.surface
            val copied = view.isShown && surface.isValid && withContext(glassWorker) {
                val start = SystemClock.elapsedRealtimeNanos()
                t.capture(surface).also {
                    if (debug && it) copyTimes.add((SystemClock.elapsedRealtimeNanos() - start) / 1e6f)
                }
            }
            if (!copied) {
                if (++failures >= 4) {
                    plain()
                    if (!playing) waitForSeek(t, engine, shape) else delay(900)
                }
                delay(110)
                continue
            }
            failures = 0
            var changed = show(t, shape() ?: wanted, !playing || begin - shownAt > 1500)
            still = false
            if (debug) report(t, plan, playing, quiet)
            if (!playing) {
                waitForSeek(t, engine, shape)
                continue
            }
            val interval = glassInterval(budget, SystemClock.uptimeMillis() - begin, quiet)
            // Easing towards the held capture keeps motion smooth at half the PixelCopy rate.
            for (step in 1..budget.steps) {
                hold(begin + interval * step / budget.steps, t, shape)
                if (step == budget.steps || (!changed && quiet > 0)) continue
                shape()?.let { if (show(t, it)) changed = true }
            }
            quiet = if (changed) 0 else quiet + 1
        }
    }

    private fun report(t: GlassTarget, plan: PowerPlan, playing: Boolean, quiet: Int) {
        if (captures++ % 24 != 0) return
        val copy = copyTimes.summary()
        val filter = filterTimes.summary()
        Log.d("SaltGlass", String.format(Locale.ROOT,
            "sample=%dx%d hdr=%b playing=%b count=%d updates=%d tier=%s every=%dms quiet=%d area=%d copy=%.2f/%.2fms filter=%.2f/%.2fms (mean/p95)",
            t.w, t.h, hdr, playing, captures, updates, plan.tier, plan.glass.interval, quiet,
            frame?.area?.pixels(t.w, t.h) ?: 0, copy.first, copy.second, filter.first, filter.second))
    }
}

// Gradients change with the layout, bitmap shaders with each published frame. Nothing is built per draw.
private class GlassBrush {
    private class Masks(val shape: GlassGeometry) {
        private fun fade(start: Float, end: Float, alphas: IntArray, stops: FloatArray) = LinearGradient(
            0f, start, 0f, end, IntArray(alphas.size) { alphas[it] shl 24 }, stops, Shader.TileMode.CLAMP)
        // Blend into the black bars outside the video. Fading inside exposes
        // high-contrast scrolling text at both edges of the transport bar.
        val bleed = min(shape.fade, shape.left.coerceAtLeast(0f))
        val sides = if (bleed > 1f) {
            val part = bleed / (shape.videoWidth + 2 * bleed)
            LinearGradient(shape.left - bleed, 0f, shape.left + shape.videoWidth + bleed, 0f,
                intArrayOf(0, -1, -1, 0), floatArrayOf(0f, part, 1f - part, 1f), Shader.TileMode.CLAMP)
        } else null
        val upper = fade(0f, shape.upperBar, intArrayOf(212, 182, 102, 18, 0), floatArrayOf(0f, .37f, .69f, .91f, 1f))
        val lower = fade(shape.height - shape.lowerBar, shape.height, intArrayOf(0, 24, 142, 234, 255, 255),
            floatArrayOf(0f, .07f, .19f, .33f, .49f, 1f))
        val sheet = fade(shape.height * .30f, shape.height * .59f, intArrayOf(0, 255), floatArrayOf(0f, 1f))
    }
    private class Layer(val frame: GlassFrame?, val masks: Masks, val base: Shader) {
        private fun masked(shader: Shader, mask: Shader) = ComposeShader(shader, mask, PorterDuff.Mode.DST_IN)
        private val framed by lazy(LazyThreadSafetyMode.NONE) { masks.sides?.let { masked(base, it) } ?: base }
        val upper by lazy(LazyThreadSafetyMode.NONE) { masked(framed, masks.upper) }
        val lower by lazy(LazyThreadSafetyMode.NONE) { masked(framed, masks.lower) }
        val sheet by lazy(LazyThreadSafetyMode.NONE) { masked(base, masks.sheet) }
    }

    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    // Retain the local hue, but compress saturated highlights under white text.
    private val neutral = ColorMatrixColorFilter(ColorMatrix().apply {
        setSaturation(.53f)
        postConcat(ColorMatrix(floatArrayOf(
            .72f, 0f, 0f, 0f, 5f,
            0f, .74f, 0f, 0f, 8f,
            0f, 0f, .77f, 0f, 13f,
            0f, 0f, 0f, 1f, 0f,
        )))
    })
    private var masks: Masks? = null
    private var picture: Layer? = null
    private var tint: Layer? = null

    // Without a frame the control shade colour fills the same shape.
    fun draw(canvas: NativeCanvas, shape: GlassGeometry, frame: GlassFrame?, progress: Float, opacity: Float) {
        val edges = masks?.takeIf { it.shape == shape } ?: Masks(shape).also { masks = it }
        val layer = (if (frame != null) picture else tint)?.takeIf { it.frame === frame && it.masks === edges }
            ?: Layer(frame, edges, if (frame != null) texture(frame, shape) else
                LinearGradient(0f, 0f, 0f, 1f, TINT, TINT, Shader.TileMode.CLAMP))
                .also { if (frame != null) picture = it else tint = it }
        fun fill(shader: Shader, left: Float, start: Float, end: Float) {
            paint.shader = shader
            canvas.drawRect(left, start, shape.width, end, paint)
        }
        paint.colorFilter = null
        paint.alpha = (opacity * 255).roundToInt()
        if (shape.panel > 0f) {
            fill(layer.base, shape.width - shape.panel * progress, 0f, shape.height)
        } else if (shape.sheet) {
            paint.alpha = (paint.alpha * progress).roundToInt()
            fill(layer.sheet, 0f, shape.height * .30f, shape.height * .59f)
            fill(layer.base, 0f, shape.height * .59f, shape.height)
        } else {
            val x = shape.left - edges.bleed
            canvas.withClip(x, shape.top, shape.width - x, shape.top + shape.videoHeight) {
                if (frame != null) paint.colorFilter = neutral
                fill(layer.upper, 0f, 0f, shape.upperBar)
                fill(layer.lower, 0f, shape.height - shape.lowerBar, shape.height)
            }
        }
    }

    // A reused bitmap needs a new shader, or the GPU keeps drawing its cached texture.
    private fun texture(frame: GlassFrame, shape: GlassGeometry) =
        BitmapShader(frame.bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
            setLocalMatrix(Matrix().apply {
                setScale(shape.videoWidth / frame.target.w, shape.videoHeight / frame.target.h)
                postTranslate(shape.left, shape.top)
            })
        }

    private companion object { const val TINT = 0x94050912.toInt() }
}

@Composable
internal fun BoxScope.ControlGlass(
    engine: PlaybackController, view: SurfaceView?, visible: Boolean, clip: String?, aspect: Float,
    panelWidth: Dp, playing: Boolean, hdr: Boolean, bottomPanel: Boolean, panelProgress: () -> Float
) {
    val host = LocalView.current
    val density = LocalDensity.current
    val insets by rememberUpdatedState(WindowInsets.safeDrawing)
    val progress by rememberUpdatedState(panelProgress)
    var size by remember { mutableStateOf(IntSize.Zero) }
    val shape = remember(aspect, panelWidth, bottomPanel, density) {
        derivedStateOf {
            val width = size.width.toFloat()
            val height = size.height.toFloat()
            if (width <= 0f || height <= 0f || !aspect.isFinite() || aspect <= 0f) return@derivedStateOf null
            val open = progress() > 0f
            with(density) {
                GlassGeometry(width, height, aspect,
                    min(height * .18f, 55.dp.toPx() + insets.getTop(this)),
                    min(height * .235f, 81.dp.toPx() + insets.getBottom(this)), 28.dp.toPx(),
                    if (open) panelWidth.toPx() else 0f, open && bottomPanel)
            }.takeIf { it.visible }
        }
    }
    val shapeNow by rememberUpdatedState(shape)
    val sampler = remember(clip, view, aspect, hdr) {
        GlassSampler(aspect, hdr, (host.context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0)
    }
    val power = remember { PowerMonitor(host.context.applicationContext) }
    val opacity by animateFloatAsState(if (sampler.ready && visible) 1f else 0f, tween(125), label = "控制栏模糊")
    val tint by animateFloatAsState(if (sampler.still) 1f else 0f, tween(400), label = "磨砂降级")
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val started = lifecycle.isAtLeast(Lifecycle.State.STARTED)
    LaunchedEffect(sampler, visible, playing, started) {
        if (!started) return@LaunchedEffect sampler.clear()
        if (!visible || view == null || !aspect.isFinite() || aspect <= 0f) return@LaunchedEffect
        sampler.run(view, engine, playing, { shapeNow.value }) {
            power.plan(hdr) {
                val now = engine.ui.value
                val fps = engine.mediaFormats().firstOrNull { it.sampleMimeType?.startsWith("video/") == true }?.frameRate ?: 0f
                PlaybackLoad(engine.droppedFrames(), fps.coerceAtLeast(0f) * now.speed.toFloat(),
                    now.videoWidth * now.videoHeight, view.display?.refreshRate ?: 0f)
            }
        }
    }
    val brush = remember { GlassBrush() }
    val committed = remember { arrayOfNulls<GlassFrame>(1) }
    // Its own layer keeps a glass update from re-recording the controls around it.
    Canvas(Modifier.matchParentSize().onSizeChanged { size = it }.graphicsLayer { }) {
        if (opacity <= .01f) return@Canvas
        val layout = shape.value ?: return@Canvas
        val open = progress().coerceIn(0f, 1f)
        val canvas = drawContext.canvas.nativeCanvas
        val frame = sampler.frame
        if (frame != null && tint < 1f && frame.area.covers(layout.area(frame.target.w, frame.target.h))) {
            brush.draw(canvas, layout, frame, open, opacity * (1f - tint))
            if (committed[0] !== frame) {
                committed[0] = frame
                host.viewTreeObserver.registerFrameCommitCallback { frame.target.slots.committed(frame.serial) }
            }
        }
        if (tint > 0f) brush.draw(canvas, layout, null, open, opacity * tint)
    }
}
