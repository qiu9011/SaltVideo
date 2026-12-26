package com.salt.video

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.ComposeShader
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.Shader
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.PixelCopy
import android.view.SurfaceView
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import kotlin.coroutines.resume
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

// Downscale a copy of the player's own video surface. Keep video on its native SurfaceView.
// PixelCopy has no request cancellation, so never recycle a target while the system owns it.
private suspend fun sampleFrame(view: SurfaceView, bitmap: Bitmap): Boolean =
    suspendCancellableCoroutine { continuation ->
        try {
            PixelCopy.request(view, bitmap, { result ->
                if (continuation.isActive) continuation.resume(result == PixelCopy.SUCCESS)
            }, Handler(Looper.getMainLooper()))
        } catch (_: IllegalArgumentException) {
            continuation.resume(false)
        }
    }

// Two tiny separable box blurs before GPU scaling. Each pass reuses its scratch array.
internal fun softenFrame(pixels: IntArray, scratch: IntArray, w: Int, h: Int) {
    fun pass(input: IntArray, output: IntArray, direction: Int, span: Int, lines: Int, step: Int) {
        repeat(lines) { line ->
            val base = line * step
            var rb = 0
            var green = 0
            fun accumulate(index: Int, sign: Int) {
                val c = input[base + index.coerceIn(0, span - 1) * direction]
                rb += (c and 0xff00ff) * sign
                green += (c and 0x00ff00) * sign
            }
            for (i in -2..2) accumulate(i, 1)
            repeat(span) { x ->
                val r = (rb ushr 16) / 5
                val b = (rb and 0xffff) / 5
                output[base + x * direction] = (0xff shl 24) or (r shl 16) or
                    ((green / 5) and 0xff00) or b
                accumulate(x - 2,-1)
                accumulate(x + 3,1)
            }
        }
    }
    repeat(2) {
        pass(pixels,scratch,1,w,h,w)
        pass(scratch,pixels,w,h,w,1)
    }
}

@Composable
internal fun BoxScope.ControlGlass(
    engine: Engine, view: SurfaceView?, visible: Boolean, clip: String?, aspect: Float,
    panelWidth: Dp, playing: Boolean, hdr: Boolean, bottomPanel: Boolean
) {
    var sample by remember(clip,view,aspect,hdr) { mutableStateOf<Bitmap?>(null) }
    val opacity by animateFloatAsState(if (sample != null && visible) .93f else 0f, label="控制栏模糊")
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val width by animateDpAsState(panelWidth, tween(if (panelWidth > 0.dp) 250 else 200), label = "侧栏模糊")
    LaunchedEffect(clip,view,visible,aspect,playing,hdr,lifecycle) {
        if (!lifecycle.isAtLeast(Lifecycle.State.STARTED)) {
            sample = null
            return@LaunchedEffect
        }
        if (!visible || view == null || !aspect.isFinite() || aspect <= 0f) return@LaunchedEffect
        val power = view.context.getSystemService(PowerManager::class.java)
        fun allowCopy() = !power.isPowerSaveMode && power.currentThermalStatus < PowerManager.THERMAL_STATUS_MODERATE
        if (!allowCopy()) {
            sample = null
            return@LaunchedEffect
        }
        val edge = if (hdr) 64f else 96f
        val w = min(edge,edge * aspect).roundToInt().coerceAtLeast(1)
        val h = min(edge,edge / aspect).roundToInt().coerceAtLeast(1)
        val capture = Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888)
        val rgba = IntArray(w*h)
        val temp = IntArray(w*h)
        // Let the decoder settle after preparation and orientation changes.
        if (playing) delay(if (hdr) 300L else 90L)
        val initialDrops = engine.droppedFrames()
        var first = true
        var failures = 0
        var nextCheck = SystemClock.uptimeMillis() + 3000
        while (isActive) {
            if (SystemClock.uptimeMillis() >= nextCheck) {
                if (!allowCopy()) {
                    sample = null
                    break
                }
                nextCheck = SystemClock.uptimeMillis() + 3000
            }
            if (!view.isShown || !view.holder.surface.isValid) {
                if (++failures > 6) break
                delay(100)
                continue
            }
            val begin = SystemClock.uptimeMillis()
            if (!sampleFrame(view,capture)) {
                if (++failures > 3) {
                    sample = null
                    break
                }
                delay(150)
                continue
            }
            failures = 0
            sample = withContext(Dispatchers.Default) {
                capture.getPixels(rgba,0,w,0,0,w,h)
                softenFrame(rgba,temp,w,h)
                // Immutable, so RenderThread can finish drawing the previous frame asynchronously.
                Bitmap.createBitmap(rgba,w,h,Bitmap.Config.ARGB_8888)
            }
            if (first && (view.context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
                android.util.Log.d("SaltGlass", "sample=${w}x${h} hdr=$hdr playing=$playing")
                first = false
            }
            if (!playing) break
            // One request at a time. Reduce cadence on slow GPU readback.
            val spent = SystemClock.uptimeMillis() - begin
            // Freeze only the backdrop if playback is falling behind.
            if (spent >= 150L || engine.droppedFrames() - initialDrops >= 3) break
            delay(max(if (hdr) 240L else 115L,spent*4L))
        }
    }
    val frame = sample ?: return
    Canvas(Modifier.matchParentSize()) {
        if (opacity <= .01f || size.width <= 0 || size.height <= 0) return@Canvas
        val vw = min(size.width, size.height * aspect)
        val vh = min(size.height, size.width / aspect)
        val left = (size.width-vw)/2
        val top = (size.height-vh)/2
        val shader = BitmapShader(frame,Shader.TileMode.CLAMP,Shader.TileMode.CLAMP).apply {
            setLocalMatrix(Matrix().apply { setScale(vw/frame.width,vh/frame.height); postTranslate(left,top) })
        }
        val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply { alpha=(opacity*255).roundToInt() }
        val canvas = drawContext.canvas.nativeCanvas
        val panel = width.toPx()
        if (panel > 0f) {
            paint.shader = shader
            canvas.drawRect(size.width-panel,0f,size.width,size.height,paint)
        } else {
            fun strip(start: Float, end: Float, first: Int, last: Int) {
                val mask = LinearGradient(0f,start,0f,end,first,last,Shader.TileMode.CLAMP)
                paint.shader = ComposeShader(shader,mask,PorterDuff.Mode.DST_IN)
                canvas.drawRect(0f,start,size.width,end,paint)
            }
            if (bottomPanel) {
                strip(size.height*.30f,size.height*.59f,0,-1)
                paint.shader = shader
                canvas.drawRect(0f,size.height*.59f,size.width,size.height,paint)
            } else {
                strip(0f,min(size.height*.38f,100.dp.toPx()),-1,0)
                strip(max(size.height*.55f,size.height-142.dp.toPx()),size.height,0,-1)
            }
        }
    }
}
