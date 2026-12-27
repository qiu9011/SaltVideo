package com.salt.video

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

internal object SaltShapes {
    val Card = RoundedCornerShape(24.dp)
    val Tile = RoundedCornerShape(18.dp)
    val Control = RoundedCornerShape(14.dp)
}

internal object SaltSpace {
    val Edge = 16.dp
    val Gap = 12.dp
}

internal val Lemon = Color(0xFFFFE969)
internal val LemonInk = Color(0xFF193C68)

@Composable
internal fun Modifier.pressScale(source: InteractionSource, pressedScale: Float = .966f): Modifier {
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) pressedScale else 1f,
        spring(dampingRatio = .72f, stiffness = 620f), label = "轻按反馈")
    return graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

@Composable
internal fun SaltGroup(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().clip(SaltShapes.Card)
        .background(MaterialTheme.colorScheme.surface.copy(alpha = .94f)), content = content)
}

@Composable
internal fun IconTile(icon: ImageVector, size: Dp = 42.dp, lemon: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    Box(Modifier.size(size).clip(RoundedCornerShape(size / 3))
        .background(if (lemon) Lemon else colors.primaryContainer), contentAlignment = Alignment.Center) {
        Icon(icon, null, Modifier.size(size * .52f), tint = if (lemon) LemonInk else colors.onPrimaryContainer)
    }
}

@Composable
internal fun ErrorNotice(message: String, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Row(modifier.fillMaxWidth().clip(SaltShapes.Control).background(colors.errorContainer)
        .semantics { liveRegion = LiveRegionMode.Polite }.padding(horizontal = 14.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Rounded.ErrorOutline, null, Modifier.size(20.dp), tint = colors.onErrorContainer)
        Text(message, Modifier.weight(1f), color = colors.onErrorContainer, style = MaterialTheme.typography.bodyMedium)
    }
}
