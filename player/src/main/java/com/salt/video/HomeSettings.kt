package com.salt.video

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.moriafly.salt.ui.Item
import com.moriafly.salt.ui.ItemOuterTitle
import com.moriafly.salt.ui.ItemSwitcher
import com.moriafly.salt.ui.ItemValue
import com.moriafly.salt.ui.RoundedColumn
import com.moriafly.salt.ui.SaltDynamicColors
import com.moriafly.salt.ui.SaltTheme

// Map SaltUI surfaces and text to the active palette. Switch colors stay stock: their off state needs a light thumb.
@Composable
private fun SettingsTheme(content: @Composable () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val mapped = SaltTheme.colors.copy(
        text = scheme.onSurface, subText = scheme.onSurfaceVariant,
        subBackground = scheme.surface.copy(alpha = .94f),
    )
    SaltTheme(configs = SaltTheme.configs, dynamicColors = SaltDynamicColors(mapped, mapped), content = content)
}

@Composable
internal fun HomeSettings(openFile: () -> Unit, addTree: () -> Unit, requestAccess: () -> Unit) = SettingsTheme {
    val options by Prefs.state.collectAsState()
    val status by Library.status.collectAsState()
    val context = LocalContext.current
    val version = remember(context) {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
    }
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        HomeHeader("设置")
        LazyColumn(
            Modifier.widthIn(max = 720.dp).fillMaxWidth(),
            contentPadding = PaddingValues(top = 4.dp, bottom = LocalHomeDockHeight.current + 24.dp),
        ) {
            item { AppearanceSettings(options) }
            item {
                ItemOuterTitle(text = "播放")
                RoundedColumn {
                    ItemSwitcher(
                        text = "记住播放位置",
                        sub = "再次打开视频时恢复进度",
                        state = options.resume,
                        onChange = { value -> Prefs.change { it.copy(resume = value) } },
                    )
                    ItemSwitcher(
                        text = "连续播放",
                        sub = "播放结束后切换到列表中的下一项",
                        state = options.continuous,
                        onChange = { value -> Prefs.change { it.copy(continuous = value) } },
                    )
                    ItemSwitcher(
                        text = "后台播放",
                        sub = "退到后台时继续播放声音",
                        state = options.background,
                        onChange = { value -> Prefs.change { it.copy(background = value) } },
                    )
                    ItemSwitcher(
                        text = "变速保持音调",
                        state = options.pitch,
                        onChange = { value -> Prefs.change { it.copy(pitch = value) } },
                    )
                }
            }
            item {
                ItemOuterTitle(text = "GSY 解码与画质")
                RoundedColumn {
                    ItemSwitcher(
                        text = "优先使用 mpv 解码",
                        sub = "支持更多格式和 ASS 字幕样式，默认使用 Media3。杜比视界仍优先走系统 HDR 输出",
                        state = options.preferMpv,
                        onChange = { value -> Prefs.change { it.copy(preferMpv = value) } },
                    )
                    ItemSwitcher(
                        text = "优先硬件解码",
                        sub = "关闭后优先使用可用的软件解码器",
                        state = options.hardware,
                        onChange = { value -> Prefs.change { it.copy(hardware = value) } },
                    )
                    ItemSwitcher(
                        text = "FFmpeg 视频软解回退",
                        sub = "硬解失败时改用软解，可能增加耗电和发热",
                        state = options.softwareFallback,
                        onChange = { value -> Prefs.change { it.copy(softwareFallback = value) } },
                    )
                    ItemSwitcher(
                        text = "优先高码率",
                        sub = "网络视频选择最高可用码率，可能增加流量和耗电",
                        state = options.quality,
                        onChange = { value -> Prefs.change { it.copy(quality = value) } },
                    )
                    ItemSwitcher(
                        text = "允许 HDR 画质",
                        sub = "关闭后优先选择 SDR 轨道，实际效果取决于屏幕和片源",
                        state = options.hdr,
                        onChange = { value -> Prefs.change { it.copy(hdr = value) } },
                    )
                }
            }
            item {
                ItemOuterTitle(text = "媒体库")
                RoundedColumn {
                    Item(onClick = requestAccess, text = "授权访问本地视频")
                    Item(onClick = addTree, text = "添加文件夹")
                    Item(onClick = openFile, text = "打开文件")
                    Item(onClick = { Library.scan() }, text = "刷新媒体库", sub = status.ifBlank { null })
                }
            }
            if (version.isNotBlank()) {
                item {
                    ItemOuterTitle(text = "关于")
                    RoundedColumn { ItemValue(text = "椒盐视频", sub = version) }
                    UpdateSettings(version)
                }
            }
        }
    }
}
