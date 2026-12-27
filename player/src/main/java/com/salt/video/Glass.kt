package com.salt.video

import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.ceil

// Page content recorded once and shared by the floating controls above it. Everything stays in
// the GPU display list: no bitmap copy, and only the small area behind a control is blurred.
internal class GlassLayer(val layer: GraphicsLayer) {
    var origin by mutableStateOf(Offset.Zero)
}

// Android 12.0 does not reliably redraw a layer that is also drawn inside another layer.
internal val liveGlass = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S_V2

@Composable
internal fun rememberGlassLayer(): GlassLayer {
    val layer = rememberGraphicsLayer()
    return remember(layer) { GlassLayer(layer) }
}

internal fun Modifier.glassSource(glass: GlassLayer): Modifier = if (!liveGlass) this else
    onGloballyPositioned { glass.origin = it.positionInRoot() }.drawWithContent {
        glass.layer.record { this@drawWithContent.drawContent() }
        drawLayer(glass.layer)
    }

// The opaque base hides the sharp page underneath, so only its blurred copy shows through the tint.
@Composable
internal fun Modifier.glass(sources: List<GlassLayer>, shape: Shape, base: Color, tint: Color, brush: Brush,
    radius: Dp = 22.dp): Modifier {
    val blurred = rememberGraphicsLayer()
    var origin by remember { mutableStateOf(Offset.Zero) }
    return onGloballyPositioned { origin = it.positionInRoot() }.clip(shape).drawWithCache {
        val spread = radius.toPx()
        // Sample beyond the edge, otherwise the blur smears the border pixels inwards.
        val margin = ceil(spread * 2)
        val effect = BlurEffect(spread, spread, TileMode.Clamp)
        val area = IntSize(ceil(size.width + margin * 2).toInt(), ceil(size.height + margin * 2).toInt())
        onDrawBehind {
            drawRect(base)
            if (liveGlass) {
                blurred.renderEffect = effect
                blurred.record(size = area) {
                    drawRect(base)
                    for (source in sources) translate(source.origin.x - origin.x + margin, source.origin.y - origin.y + margin) {
                        drawLayer(source.layer)
                    }
                }
                translate(-margin, -margin) { drawLayer(blurred) }
            }
            drawRect(if (liveGlass) tint else tint.copy(alpha = .94f))
            drawRect(brush)
        }
    }
}
