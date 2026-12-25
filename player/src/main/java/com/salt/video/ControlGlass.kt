package com.salt.video

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.SurfaceView
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

// Sample only on reveal. No frame callbacks, timers or full-resolution bitmaps during playback.
@Composable
internal fun BoxScope.ControlGlass(view: SurfaceView?, visible: Boolean, clip: String?, aspect: Float) {
    var sample by remember(clip,view,aspect) { mutableStateOf<ImageBitmap?>(null) }
    val alpha by animateFloatAsState(if (sample != null && visible) .72f else 0f,label="控制栏模糊")
    LaunchedEffect(clip,view,visible,aspect) {
        sample = null
        if (!visible || view == null || !view.holder.surface.isValid) return@LaunchedEffect
        delay(120)
        if (view.width < 1 || view.height < 1) return@LaunchedEffect
        val ratio = 192f / maxOf(view.width, view.height)
        val bitmap = Bitmap.createBitmap((view.width*ratio).toInt().coerceAtLeast(1),
            (view.height*ratio).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val job = coroutineContext[kotlinx.coroutines.Job]!!
        runCatching {
            PixelCopy.request(view,bitmap,{ result ->
                if (!job.isCancelled && result == PixelCopy.SUCCESS) sample = bitmap.asImageBitmap()
            },Handler(Looper.getMainLooper()))
        }
    }
    val image = sample ?: return
    Box(Modifier.matchParentSize().graphicsLayer {
        compositingStrategy = CompositingStrategy.Offscreen
        this.alpha = alpha
    }.drawWithContent {
        drawContent()
        val top = (94.dp.toPx() / size.height).coerceAtMost(.4f)
        val bottom = (146.dp.toPx() / size.height).coerceAtMost(.45f)
        drawRect(Brush.verticalGradient(0f to Color.Black, top to Color.Transparent,
            1f-bottom to Color.Transparent,1f to Color.Black),blendMode=BlendMode.DstIn)
    }) {
        Image(image,null,Modifier.align(androidx.compose.ui.Alignment.Center).aspectRatio(aspect)
            .blur(20.dp),contentScale=ContentScale.FillBounds)
    }
}
