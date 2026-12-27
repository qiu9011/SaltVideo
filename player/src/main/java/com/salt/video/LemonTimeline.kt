package com.salt.video

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

@Composable
internal fun LemonSlice(modifier: Modifier = Modifier) {
    Canvas(modifier.drawWithCache {
        val r = size.minDimension / 2
        val center = Offset(size.width / 2f, size.height / 2f)
        val flesh = Rect(center, r * .80f)
        val segment = Path().apply {
            moveTo(center.x + .12f * r, center.y)
            arcTo(flesh, -20f, 40f, false)
            close()
        }
        val juice = Brush.radialGradient(
            listOf(Color(0xffffe875), Color(0xffffbf09)), center, .83f * r
        )
        onDrawBehind {
            drawCircle(Color.Black.copy(.26f), r * 1.05f, center + Offset(0f, .08f * r))
            drawCircle(Color(0xffffda35), r)
            drawCircle(Color(0xfffff9d9), .91f * r)
            repeat(8) { i ->
                rotate(i * 45f + 13f) {
                    drawPath(segment, juice)
                    drawLine(Color.White.copy(.48f), center + Offset(.56f * r, -.10f * r),
                        center + Offset(.67f * r, -.12f * r), r * .058f, StrokeCap.Round)
                }
            }
        }
    }) {}
}

internal fun timelinePosition(fraction: Float, duration: Long): Long {
    if (!fraction.isFinite() || duration <= 0L) return 0
    if (fraction >= 1f) return duration
    return (duration * fraction.coerceAtLeast(0f).toDouble()).toLong().coerceAtMost(duration)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LemonTimeline(
    position: Long,
    duration: Long,
    onPreview: (Long) -> Unit,
    onCommit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val dragged by interaction.collectIsDraggedAsState()
    val scale by animateFloatAsState(
        if (pressed || dragged) 1.5f else 1f,
        animationSpec = spring(dampingRatio = .72f, stiffness = 550f), label = "进度指示大小"
    )
    val length = duration.coerceAtLeast(1).toFloat()
    val fraction = (position / length).coerceIn(0f, 1f)
    val state = remember { SliderState(fraction) }
    LaunchedEffect(fraction) { state.value = fraction }
    Slider(
        state = state,
        onValueChange = {
            state.value = it
            onPreview(timelinePosition(it, duration))
        },
        onValueChangeFinished = onCommit,
        enabled = duration > 0,
        interactionSource = interaction,
        modifier = modifier.height(40.dp).semantics { contentDescription = "播放进度" },
        thumb = {
            if (duration > 0) LemonSlice(Modifier.size(16.dp).graphicsLayer {
                scaleX = scale
                scaleY = scale
                rotationZ = (scale - 1f) * 60f
            })
        },
        track = { slider ->
            Canvas(Modifier.fillMaxWidth().height(4.dp)) {
                val rtl = layoutDirection == LayoutDirection.Rtl
                val start = if (rtl) size.width else 0f
                val end = size.width - start
                val width = 2.4.dp.toPx() * (1f + (scale - 1f) * .7f)
                drawLine(Color.White.copy(.28f), Offset(start, center.y),
                    Offset(end, center.y), width, StrokeCap.Round)
                val played = slider.value
                if (played > 0f && duration > 0) {
                    drawLine(Color.White, Offset(start, center.y),
                        Offset(start + (end - start) * played, center.y), width, StrokeCap.Round)
                }
            }
        }
    )
}
