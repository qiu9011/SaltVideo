package com.salt.video

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
internal fun NetworkHistoryRow(
    record: NetworkRecord, enabled: Boolean, expanded: Boolean,
    expand: (Boolean) -> Unit, open: () -> Unit, edit: () -> Unit, pin: () -> Unit, remove: () -> Unit
) {
    val width = 216.dp
    val distance = with(LocalDensity.current) { width.toPx() }
    val pinLabel = if (record.pinned) "取消置顶" else "置顶"
    var drag by remember(record.identity) { mutableStateOf<Float?>(null) }
    val fraction by animateFloatAsState(drag ?: if (expanded) 1f else 0f,
        tween(if (drag == null) 210 else 45), label = "滑动操作")
    val gesture = rememberDraggableState { delta ->
        drag = ((drag ?: fraction) - delta / distance).coerceIn(0f, 1f)
    }
    Box(Modifier.fillMaxWidth().clip(SaltShapes.Tile)
        .draggable(gesture, Orientation.Horizontal, enabled = enabled,
            onDragStarted = { drag = fraction },
            onDragStopped = { velocity ->
                expand((drag ?: fraction) - velocity * .12f / distance > .45f)
                drag = null
            })) {
        if (fraction > 0f) {
            Box(Modifier.matchParentSize(), contentAlignment = Alignment.CenterEnd) {
                Row(Modifier.width(width).fillMaxHeight().graphicsLayer { alpha = fraction }) {
                    Box(Modifier.weight(1f).fillMaxHeight().background(Color(0xFF50B7F5))
                        .clickable(enabled = enabled && expanded, onClick = edit),
                        contentAlignment = Alignment.Center) {
                        Text("编辑", color = Color(0xFF0B3553), style = MaterialTheme.typography.labelLarge)
                    }
                    Box(Modifier.weight(1f).fillMaxHeight().background(Color(0xFF32CFA2))
                        .clickable(enabled = enabled && expanded, onClick = pin),
                        contentAlignment = Alignment.Center) {
                        Text(pinLabel, color = Color(0xFF043D30), style = MaterialTheme.typography.labelLarge)
                    }
                    Box(Modifier.weight(1f).fillMaxHeight().background(Color(0xFFC62828))
                        .clickable(enabled = enabled && expanded, onClick = remove),
                        contentAlignment = Alignment.Center) {
                        Text("删除", color = Color.White, style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().graphicsLayer { translationX = -fraction * distance }
            .background(MaterialTheme.colorScheme.surface)
            .semantics {
                if (enabled) customActions = listOf(
                    CustomAccessibilityAction("编辑") { edit(); true },
                    CustomAccessibilityAction(pinLabel) { pin(); true },
                    CustomAccessibilityAction("删除") { remove(); true }
                )
            }
            .clickable(enabled = enabled) { if (expanded) expand(false) else open() }
            .heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(record.title, maxLines = if (record.note.isBlank()) 2 else 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyLarge)
                if (record.note.isNotBlank()) Text(record.displayAddress,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (record.protocol != null) Text(record.detail,
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (record.pinned) Icon(Icons.Outlined.PushPin, "已置顶",
                Modifier.padding(start = 8.dp).size(20.dp), tint = MaterialTheme.colorScheme.primary)
        }
    }
}
