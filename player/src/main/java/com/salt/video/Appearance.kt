package com.salt.video

import android.content.Intent
import androidx.core.net.toUri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.moriafly.salt.ui.ItemOuterTitle
import kotlin.math.roundToInt

internal fun studioColors(dark: Boolean) = if (dark) darkColorScheme(
    primary = Color(0xFF97C8FF), onPrimary = Color(0xFF072F60),
    background = Color(0xFF0A1424), surface = Color(0xFF111F33),
    surfaceContainer = Color(0xFF192C46), onSurface = Color(0xFFF0F7FF),
    primaryContainer = Color(0xFF204576), onPrimaryContainer = Color(0xFFD9EBFF),
    secondaryContainer = Color(0xFF4D4520), onSecondaryContainer = Color(0xFFFFEF8A),
    onSurfaceVariant = Color(0xFFB6C9E3), onBackground = Color(0xFFF0F7FF),
    secondary = Color(0xFFFFE05C), onSecondary = Color(0xFF3A3000),
    surfaceVariant = Color(0xFF22364F), surfaceContainerLow = Color(0xFF152539),
    surfaceContainerHigh = Color(0xFF20344F), surfaceContainerHighest = Color(0xFF294060),
    outline = Color(0xFF7E95B4), outlineVariant = Color(0xFF38506F)
) else lightColorScheme(
    primary = Color(0xFF0963D9), onPrimary = Color.White,
    background = Color(0xFFF3F9FF), surface = Color.White,
    surfaceContainer = Color(0xFFEDF5FF), onSurface = Color(0xFF112F54),
    primaryContainer = Color(0xFFD9EBFF), onPrimaryContainer = Color(0xFF094EAC),
    secondaryContainer = Color(0xFFFFF4A5), onSecondaryContainer = Color(0xFF413810),
    onSurfaceVariant = Color(0xFF4B6688), onBackground = Color(0xFF112F54),
    secondary = Color(0xFF6B5D00), onSecondary = Color.White,
    surfaceVariant = Color(0xFFDFEBF9), surfaceContainerLow = Color(0xFFF5FAFF),
    surfaceContainerHigh = Color(0xFFE4EFFC), surfaceContainerHighest = Color(0xFFDAE8F9),
    outline = Color(0xFF6D86A6), outlineVariant = Color(0xFFC3D5EA)
)

@Composable
internal fun LibraryBackdrop(prefs: Options, dark: Boolean) {
    val colors = MaterialTheme.colorScheme
    if (prefs.studio) Box(Modifier.fillMaxSize().background(Brush.linearGradient(listOf(
        colors.primaryContainer.copy(.56f), colors.background, colors.secondaryContainer.copy(.6f)))))
    if (prefs.wallpaper.isBlank()) return
    AsyncImage(model = prefs.wallpaper.toUri(), contentDescription = null,
        modifier = Modifier.fillMaxSize().blur(prefs.blur.dp), contentScale = ContentScale.Crop)
    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(
        colors.background.copy(.86f), colors.background.copy(if (dark) .45f else .57f),
        colors.background.copy(.72f)))))
}

@Composable
internal fun AppearanceSettings(prefs: Options) {
    val context = LocalContext.current
    val picker = rememberLauncherForActivityResult(OpenDocument()) { result ->
        acceptedDocument(result)?.let { uri ->
            runCatching {
                require(uri.scheme == "content" && context.contentResolver.getType(uri)?.startsWith("image/") == true)
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                Prefs.change { it.copy(wallpaper = uri.toString()) }
            }.onFailure { Toast.makeText(context, "无法保存图片授权，请换一张本地图片", Toast.LENGTH_SHORT).show() }
        }
    }
    ItemOuterTitle(text = "外观")
    SaltGroup(Modifier.padding(horizontal = SaltSpace.Edge)) {
        Column(Modifier.padding(SaltSpace.Edge), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SettingLabel("界面风格")
            HomeSegments(listOf("经典椒盐", "柠檬晴空"), if (prefs.studio) 1 else 0, { index ->
                Prefs.change { it.copy(studio = index == 1) }
            }, Modifier.fillMaxWidth())
            Spacer(Modifier.height(2.dp))
            SettingLabel("明暗模式")
            val modes = listOf("system", "light", "dark")
            HomeSegments(listOf("跟随系统", "浅色", "深色"), modes.indexOf(prefs.theme).coerceAtLeast(0),
                { i -> Prefs.change { it.copy(theme = modes[i]) } }, Modifier.fillMaxWidth())
            Spacer(Modifier.height(2.dp))
            SettingLabel("背景壁纸")
            if (prefs.wallpaper.isNotEmpty()) WallpaperPreview(prefs)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(onClick = {
                    runCatching { picker.launch(arrayOf("image/*")) }.onFailure {
                        Toast.makeText(context, "系统图片选择器不可用", Toast.LENGTH_SHORT).show()
                    }
                }) { Text(if (prefs.wallpaper.isEmpty()) "选择壁纸" else "更换壁纸") }
                if (prefs.wallpaper.isNotEmpty()) TextButton(onClick = {
                    Prefs.change { it.copy(wallpaper = "") }
                }) { Text("恢复默认背景") }
            }
        }
    }
}

@Composable
private fun SettingLabel(text: String) =
    Text(text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)

@Composable
private fun WallpaperPreview(prefs: Options) {
    val colors = MaterialTheme.colorScheme
    var blur by remember(prefs.blur) { mutableFloatStateOf(prefs.blur.toFloat()) }
    var failed by remember(prefs.wallpaper) { mutableStateOf(false) }
    AsyncImage(model = prefs.wallpaper.toUri(), contentDescription = "壁纸预览",
        modifier = Modifier.fillMaxWidth().height(128.dp).clip(SaltShapes.Tile).blur(blur.dp),
        contentScale = ContentScale.Crop, onError = { failed = true }, onSuccess = { failed = false })
    if (failed) ErrorNotice("无法读取壁纸，请重新选择")
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text("模糊度", style = MaterialTheme.typography.bodyMedium, color = colors.onSurface)
        Text("${blur.roundToInt()} dp", style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
    }
    Slider(blur, { blur = it }, Modifier.semantics { contentDescription = "壁纸模糊度" },
        valueRange = 0f..40f, onValueChangeFinished = {
            val level = blur.roundToInt()
            Prefs.change { it.copy(blur = level) }
        })
}
