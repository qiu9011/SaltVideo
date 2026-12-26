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

// Limit the influence of high-contrast captions in the bottom video band.
// Extend the nearby scene colour downwards, then filter over time in RGB.
internal fun smoothGlass(frame: IntArray, history: IntArray, width: Int, height: Int, fresh: Boolean) {
    val anchor = (height * .72f).toInt().coerceIn(0, height - 1)
    for (y in 0 until height) {
        val mix = ((y - anchor) * 7f / height).coerceIn(0f, .95f)
        for (x in 0 until width) {
            val i = y * width + x
            fun channel(shift: Int): Int {
                val value = (frame[i] ushr shift) and 255
                val scene = (frame[anchor * width + x] ushr shift) and 255
                val target = value + (scene - value) * mix
                val old = (history[i] ushr shift) and 255
                return (if (fresh) target else old + (target - old) * .32f).roundToInt()
            }
            history[i] = (255 shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
        }
    }
}

@Composable
internal fun BoxScope.ControlGlass(
    engine: Engine, view: SurfaceView?, visible: Boolean, clip: String?, aspect: Float,
    panelWidth: Dp, playing: Boolean, hdr: Boolean, bottomPanel: Boolean, panelProgress: () -> Float
) {
    var sample by remember(clip,view,aspect,hdr) { mutableStateOf<Bitmap?>(null) }
    val opacity by animateFloatAsState(if (sample != null && visible) 1f else 0f, tween(125), label="控制栏模糊")
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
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
        val w = min(edge, edge * aspect).roundToInt().coerceAtLeast(1)
        val h = min(edge, edge / aspect).roundToInt().coerceAtLeast(1)
        val capture = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        if (playing) delay(if (hdr) 180L else 65L)
        val rgba = IntArray(w*h)
        val temp = IntArray(w*h)
        val history = IntArray(w*h)
        var count = 0
        var failures = 0
        var nextCheck = 0L
        var drops = engine.droppedFrames()
        var slow = false
        while (isActive) {
            val begin = SystemClock.uptimeMillis()
            if (begin >= nextCheck) {
                if (!allowCopy()) {
                    sample = null
                    return@LaunchedEffect
                }
                val current = engine.droppedFrames()
                slow = current - drops >= 3
                drops = current
                nextCheck = begin + 2500
            }
            if (!view.isShown || !view.holder.surface.isValid || !sampleFrame(view,capture)) {
                if (++failures >= 4) {
                    sample = null
                    break
                }
                delay(110)
                continue
            }
            failures = 0
            sample = withContext(Dispatchers.Default) {
                capture.getPixels(rgba,0,w,0,0,w,h)
                softenFrame(rgba,temp,w,h)
                smoothGlass(rgba,history,w,h,count == 0)
                Bitmap.createBitmap(history,w,h,Bitmap.Config.ARGB_8888)
            }
            count++
            if ((count == 1 || count % 24 == 0) &&
                (view.context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0)
                android.util.Log.d("SaltGlass", "sample=${w}x${h} hdr=$hdr playing=$playing count=$count")
            if (!playing) break
            val spent = SystemClock.uptimeMillis() - begin
            val interval = if (slow) 600L else if (hdr) 210L else 95L
            delay(max(interval, spent * 4L))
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
        val progress = panelProgress().coerceIn(0f, 1f)
        val panel = panelWidth.toPx() * progress
        if (panel > 0f) {
            paint.shader = shader
            canvas.drawRect(size.width-panel,0f,size.width,size.height,paint)
        } else {
            fun strip(start: Float, end: Float, first: Int, last: Int) {
                val mask = LinearGradient(0f,start,0f,end,first,last,Shader.TileMode.CLAMP)
                paint.shader = ComposeShader(shader,mask,PorterDuff.Mode.DST_IN)
                canvas.drawRect(0f,start,size.width,end,paint)
            }
            if (bottomPanel && progress > 0f) {
                paint.alpha = (paint.alpha * progress).roundToInt()
                strip(size.height*.30f,size.height*.59f,0,-1)
                paint.shader = shader
                canvas.drawRect(0f,size.height*.59f,size.width,size.height,paint)
            } else {
                strip(0f,min(size.height*.38f,100.dp.toPx()),-1,0)
                val start = max(size.height*.55f,size.height-150.dp.toPx())
                val solid = max(start + 1f, size.height - 91.dp.toPx())
                strip(start,solid,0,-1)
                paint.shader = shader
                canvas.drawRect(0f,solid,size.width,size.height,paint)
            }
        }
    }
}
