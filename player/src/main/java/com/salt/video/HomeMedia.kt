package com.salt.video

import androidx.core.net.toUri
import androidx.compose.runtime.produceState
import androidx.compose.runtime.key
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.video.videoFramePercent
import com.moriafly.salt.ui.Button as SaltButton

internal data class HomeMediaState(
    val positions: Map<String, Long>,
    val favoriteUris: Set<String>,
)

@Composable
internal fun HomeLibrary(
    videos: List<Clip>,
    history: List<Clip>,
    media: HomeMediaState,
    play: (List<Clip>, Int) -> Unit,
    openFile: () -> Unit,
    addTree: () -> Unit,
    requestAccess: () -> Unit,
    search: () -> Unit,
    openFolder: (String) -> Unit,
) {
    val scanning by Library.scanning.collectAsState()
    val status by Library.status.collectAsState()
    val options by Prefs.state.collectAsState()
    var showFolders by rememberSaveable { mutableStateOf(false) }
    val sort = videoOrders.find { it.name == options.sort } ?: HomeSort.Modified
    val folderSort = folderOrders.find { it.name == options.folderSort } ?: HomeSort.Title
    var openMenu by remember { mutableStateOf(false) }
    val lastIndex = if (options.resume) {
        history.indexOfFirst {
            val position = media.positions[it.uri] ?: 0
            position > 0 && (it.duration <= 0 || position < it.duration - 1_000)
        }
    } else {
        -1
    }

    Column(Modifier.fillMaxSize()) {
        val tablet = isWideWindow()
        HomeHeader(if (tablet) "视频" else "椒盐视频", branded = !tablet) {
            FilledTonalIconButton(onClick = search) {
                Icon(Icons.Rounded.Search, contentDescription = "搜索")
            }
            Box {
                IconButton(onClick = { openMenu = true }) {
                    Icon(Icons.Rounded.MoreHoriz, contentDescription = "媒体库操作")
                }
                DropdownMenu(expanded = openMenu, onDismissRequest = { openMenu = false }) {
                    listOf(
                        "打开文件" to openFile,
                        "添加文件夹" to addTree,
                        "授权访问本地视频" to requestAccess,
                        "刷新媒体库" to { Library.scan() },
                    ).forEach { (label, action) ->
                        DropdownMenuItem(
                            text = { Text(label) },
                            onClick = {
                                openMenu = false
                                action()
                            },
                        )
                    }
                }
            }
        }
        if (scanning) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 12.dp, top = 5.dp, bottom = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            HomeSegments(
                listOf("全部视频", "文件夹"),
                if (showFolders) 1 else 0,
                { showFolders = it == 1 },
                Modifier.weight(1f),
            )
            if (showFolders) HomeSortMenu(folderSort, folderOrders) { selected ->
                Prefs.change { it.copy(folderSort = selected.name) }
            } else HomeSortMenu(sort) { selected -> Prefs.change { it.copy(sort = selected.name) } }
        }
        if (videos.isEmpty() && (lastIndex < 0 || showFolders)) {
            HomeEmpty(
                icon = if (showFolders) Icons.Rounded.Folder else Icons.Rounded.VideoLibrary,
                title = when {
                    scanning -> "正在扫描视频"
                    showFolders -> "暂无视频文件夹"
                    else -> "暂无本地视频"
                },
                detail = when {
                    scanning -> "正在读取设备上的视频文件。"
                    status == "没有找到视频" -> "可以打开单个文件，或在菜单中添加其他目录。"
                    status.isNotBlank() -> status
                    else -> "授权读取设备视频，或从文件选择器打开。"
                },
            ) {
                SaltButton(onClick = if (showFolders) addTree else requestAccess, text = if (showFolders) "添加文件夹" else "授权访问")
                TextButton(onClick = openFile) { Text("打开文件") }
            }
        } else if (showFolders) {
            val folders by produceState(emptyList<Pair<String,Int>>(), videos, folderSort) {
                value = withContext(Dispatchers.Default) { videos.foldersBy(folderSort) }
            }
            LazyVerticalGrid(
                columns = GridCells.Adaptive(160.dp),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 18.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(folders, key = { (name, _) -> name }) { (name, count) ->
                    HomeFolderCard(name, count) { openFolder(name) }
                }
            }
        } else {
            val orderedVideos = orderedClips(videos, sort)
            HomeClipGrid(orderedVideos, media, play, hero = if (lastIndex >= 0) {
                {
                    val clip = history[lastIndex]
                    HomeResumeCard(clip, media.positions[clip.uri] ?: 0) { play(history, lastIndex) }
                    if (orderedVideos.isEmpty()) {
                        TextButton(onClick = openFile) { Text("打开文件") }
                    }
                }
            } else null)
        }
    }
}

@Composable
private fun orderedClips(videos: List<Clip>, sort: HomeSort, folder: String? = null): List<Clip> =
    key(folder) {
        val clips by produceState(emptyList<Clip>(), videos, sort) {
            value = withContext(Dispatchers.Default) {
                val source = if (folder == null) videos else videos.filter { it.folder == folder }
                // LibraryIndex already publishes natural order.
                if (sort == HomeSort.Title) source else source.sortedForHome(sort)
            }
        }
        clips
    }

@Composable
internal fun HomeFolder(
    folder: String,
    videos: List<Clip>,
    media: HomeMediaState,
    play: (List<Clip>, Int) -> Unit,
    back: () -> Unit,
) {
    val options by Prefs.state.collectAsState()
    val sort = videoOrders.find { it.name == options.sort } ?: HomeSort.Modified
    val clips = orderedClips(videos, sort, folder)
    Column(Modifier.fillMaxSize()) {
        HomeHeader(homeFolderTitle(folder), back = back) { HomeSortMenu(sort) { selected -> Prefs.change { it.copy(sort = selected.name) } } }
        if (clips.isEmpty()) {
            HomeEmpty(Icons.Rounded.Folder, "此文件夹暂无视频", "媒体库刷新后，文件夹的内容会同步更新。")
        } else {
            HomeClipGrid(clips, media, play)
        }
    }
}

@Composable
internal fun HomeCollections(
    history: List<Clip>,
    favorites: List<Clip>,
    media: HomeMediaState,
    play: (List<Clip>, Int) -> Unit,
) {
    var showFavorites by rememberSaveable { mutableStateOf(false) }
    val clips = if (showFavorites) favorites else history
    Column(Modifier.fillMaxSize()) {
        HomeHeader("收藏夹")
        HomeSegments(
            listOf("播放历史", "收藏视频"),
            if (showFavorites) 1 else 0,
            { showFavorites = it == 1 },
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
        )
        if (clips.isEmpty()) {
            HomeEmpty(
                if (showFavorites) Icons.Rounded.BookmarkBorder else Icons.Rounded.History,
                if (showFavorites) "还没有收藏" else "还没有播放记录",
                if (showFavorites) "点按视频卡片的书签，即可加入收藏。" else "播放过的视频会显示在这里。",
            )
        } else {
            HomeClipGrid(clips, media, play)
        }
    }
}

@Composable
internal fun HomeSearch(
    videos: List<Clip>,
    history: List<Clip>,
    favorites: List<Clip>,
    media: HomeMediaState,
    play: (List<Clip>, Int) -> Unit,
    back: () -> Unit,
) {
    var input by rememberSaveable { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val pool = remember(videos, history, favorites) { (videos + history + favorites).distinctBy { it.uri } }
    val query = input.trim()
    val matches = remember(pool, query) {
        if (query.isEmpty()) emptyList() else pool.filter {
            it.title.contains(query, ignoreCase = true) || it.folder.contains(query, ignoreCase = true)
        }
    }
    Column(Modifier.fillMaxSize()) {
        HomeHeader("搜索", back = back)
        OutlinedTextField(
            value = input,
            onValueChange = { input = it },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).focusRequester(focus),
            placeholder = { Text("视频名称或文件夹") },
            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
            trailingIcon = {
                if (input.isNotEmpty()) {
                    IconButton(onClick = { input = "" }) { Icon(Icons.Rounded.Close, "清空搜索") }
                }
            },
            singleLine = true,
            shape = RoundedCornerShape(18.dp),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
        )
        when {
            query.isEmpty() -> HomeEmpty(Icons.Rounded.Search, "查找视频", "输入视频名称或文件夹。")
            matches.isEmpty() -> HomeEmpty(Icons.Rounded.Search, "没有找到相关视频", "试试更短的关键词。")
            else -> HomeClipGrid(matches, media, play)
        }
    }
    LaunchedEffect(focus) { focus.requestFocus() }
}

@Composable
internal fun HomeSegments(
    labels: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier.clip(RoundedCornerShape(16.dp)).background(colors.surfaceContainer)
            .selectableGroup().padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        labels.forEachIndexed { index, label ->
            val active = selected == index
            val fill by animateColorAsState(
                if (active) colors.primaryContainer else colors.surfaceContainer,
                label = "分段选中背景",
            )
            Box(
                Modifier.weight(1f).heightIn(min = 44.dp).clip(RoundedCornerShape(12.dp))
                    .background(fill)
                    .selectable(selected = active, role = Role.Tab, onClick = { onSelect(index) })
                    .padding(horizontal = 8.dp, vertical = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label,
                    color = if (active) colors.onPrimaryContainer else colors.onSurfaceVariant,
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun HomeSortMenu(sort: HomeSort, choices: List<HomeSort> = videoOrders, onSort: (HomeSort) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) {
            Icon(Icons.AutoMirrored.Rounded.Sort, contentDescription = "排序，当前按${sort.label}")
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            choices.forEach { candidate ->
                DropdownMenuItem(
                    text = { Text(if (candidate == sort) "${candidate.label} · 当前" else candidate.label) },
                    onClick = {
                        open = false
                        onSort(candidate)
                    },
                )
            }
        }
    }
}

@Composable
private fun HomeClipGrid(
    clips: List<Clip>,
    media: HomeMediaState,
    play: (List<Clip>, Int) -> Unit,
    hero: (@Composable () -> Unit)? = null,
) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(if (isWideWindow()) 206.dp else 146.dp),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 18.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (hero != null) {
            item(key = "resume", span = { GridItemSpan(maxLineSpan) }) { Column { hero() } }
        }
        itemsIndexed(clips, key = { _, clip -> "clip:${clip.uri}" }) { index, clip ->
            HomeClipCard(
                clip,
                media.positions[clip.uri] ?: 0,
                clip.uri in media.favoriteUris,
                Modifier.animateItem(),
            ) { play(clips, index) }
        }
    }
}

@Composable
private fun Modifier.cardPress(source: MutableInteractionSource): Modifier {
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) .966f else 1f,
        spring(dampingRatio = .72f, stiffness = 620f), label = "媒体卡片轻按")
    return graphicsLayer { scaleX = scale; scaleY = scale }
}

@Composable
private fun HomeClipCard(
    clip: Clip,
    position: Long,
    favorite: Boolean,
    modifier: Modifier = Modifier,
    onPlay: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val studio = Prefs.state.collectAsState().value.studio
    val actions = LocalClipActions.current
    val shape = RoundedCornerShape(if (studio) 24.dp else 18.dp)
    val source = remember { MutableInteractionSource() }
    Column(
        modifier.cardPress(source).fillMaxWidth().clip(shape)
            .background(colors.surfaceContainer)
            .border(1.dp, colors.outlineVariant.copy(alpha = 0.4f), shape)
            .combinedClickable(interactionSource = source, indication = LocalIndication.current,
                role = Role.Button, onClickLabel = "播放", onLongClickLabel = "视频操作",
                onLongClick = { actions(clip) }, onClick = onPlay),
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(if (studio) .82f else 16f / 9f)) {
            HomeThumbnail(clip, Modifier.fillMaxSize())
            if (studio) {
                Box(Modifier.matchParentSize().background(Brush.verticalGradient(listOf(
                    Color.Black.copy(.32f), Color.Transparent, Color(0x2611346E), Color(0xF2082655)))))
                IconButton(onClick = { Library.favorite(clip) }, modifier = Modifier.align(Alignment.TopEnd)) {
                    Icon(if (favorite) Icons.Rounded.Bookmark else Icons.Rounded.BookmarkBorder,
                        if (favorite) "取消收藏" else "收藏", tint = if (favorite) Color(0xFFFFE969) else Color.White)
                }
                Column(Modifier.align(Alignment.BottomStart).padding(14.dp, 12.dp, 12.dp, 15.dp)) {
                    Text(clip.title.substringBeforeLast('.').ifBlank { clip.title }, color = Color.White,
                        style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(listOfNotNull(clip.title.substringAfterLast('.', "").uppercase().takeIf { it.length in 1..6 },
                        clip.duration.takeIf { it > 0 }?.let(::homeTime),
                        clip.bytes.takeIf { it > 0 }?.let(::infoSize)).joinToString("  ·  "),
                        color = Color(0xFFFFF194), style = MaterialTheme.typography.labelSmall,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (!studio && clip.duration > 0) {
                Text(
                    homeTime(clip.duration),
                    modifier = Modifier.align(Alignment.BottomEnd).padding(7.dp)
                        .clip(RoundedCornerShape(7.dp)).background(Color(0xDB101524))
                        .padding(horizontal = 6.dp, vertical = 3.dp),
                    color = Color.White,
                    style = MaterialTheme.typography.labelSmall,
                )
            }
            if (clip.duration > 0 && position > 0) {
                Box(
                    Modifier.align(Alignment.BottomStart).fillMaxWidth().height(3.dp)
                        .background(Color.Black.copy(alpha = 0.36f)),
                ) {
                    Spacer(
                        Modifier.fillMaxWidth((position.toDouble() / clip.duration).toFloat().coerceIn(0f, 1f))
                            .height(3.dp).background(if (studio) Color(0xFFFFE969) else colors.primary),
                    )
                }
            }
        }
        if (!studio) Row(
            Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(start = 10.dp, end = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f).padding(vertical = 9.dp)) {
                Text(
                    clip.title.substringBeforeLast('.').ifBlank { clip.title },
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (clip.folder.isNotBlank()) {
                    Text(
                        homeFolderTitle(clip.folder),
                        color = colors.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            IconButton(onClick = { Library.favorite(clip) }) {
                Icon(
                    if (favorite) Icons.Rounded.Bookmark else Icons.Rounded.BookmarkBorder,
                    contentDescription = if (favorite) "取消收藏 ${clip.title}" else "收藏 ${clip.title}",
                    tint = if (favorite) colors.primary else colors.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
internal fun HomeThumbnail(clip: Clip, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    val request = remember(context, clip.uri) {
        val uri = clip.uri.toUri()
        when (uri.scheme) {
            "content", "file" -> ImageRequest.Builder(context).data(uri)
                .videoFramePercent(0.15).crossfade(true).build()
            else -> null
        }
    }
    Box(
        modifier.background(Brush.linearGradient(listOf(colors.primaryContainer, colors.secondaryContainer))),
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.Rounded.PlayArrow, null, tint = colors.onPrimaryContainer.copy(alpha = 0.65f), modifier = Modifier.size(31.dp))
        if (request != null) {
            AsyncImage(model = request, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
    }
}

@Composable
private fun HomeResumeCard(clip: Clip, position: Long, onPlay: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val actions = LocalClipActions.current
    val source = remember { MutableInteractionSource() }
    Row(
        Modifier.cardPress(source).fillMaxWidth().clip(RoundedCornerShape(24.dp))
            .background(Brush.horizontalGradient(listOf(colors.primaryContainer, colors.secondaryContainer)))
            .clickable(interactionSource = source, indication = LocalIndication.current, role = Role.Button, onClick = onPlay)
            .padding(12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        HomeThumbnail(clip, Modifier.size(width = 96.dp, height = 66.dp).clip(RoundedCornerShape(13.dp)))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text("继续播放", style = MaterialTheme.typography.labelMedium, color = colors.onPrimaryContainer)
            Text(
                clip.title, style = MaterialTheme.typography.titleMedium, color = colors.onPrimaryContainer,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Text(
                if (clip.duration > 0) "${homeTime(position)} / ${homeTime(clip.duration)}" else homeTime(position),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onPrimaryContainer,
            )
        }
        Box(
            Modifier.size(40.dp).clip(RoundedCornerShape(14.dp)).background(colors.primary),
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Rounded.PlayArrow, null, tint = colors.onPrimary) }
    }
}

@Composable
private fun HomeFolderCard(path: String, count: Int, open: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val source = remember { MutableInteractionSource() }
    Column(
        Modifier.cardPress(source).fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(colors.surfaceContainer)
            .clickable(interactionSource = source, indication = LocalIndication.current, role = Role.Button, onClick = open).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Box(
            Modifier.size(41.dp).clip(RoundedCornerShape(14.dp)).background(colors.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Rounded.Folder, null, tint = colors.onPrimaryContainer, modifier = Modifier.size(22.dp))
        }
        Text(homeFolderTitle(path), fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text("$count 个视频", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
    }
}

@Composable
private fun HomeEmpty(
    icon: ImageVector,
    title: String,
    detail: String,
    actions: @Composable ColumnScope.() -> Unit = {},
) {
    val colors = MaterialTheme.colorScheme
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Column(
            Modifier.verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            Box(
                Modifier.size(68.dp).clip(RoundedCornerShape(23.dp)).background(colors.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Icon(icon, null, tint = colors.onPrimaryContainer, modifier = Modifier.size(30.dp))
            }
            Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
            Text(detail, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, textAlign = TextAlign.Center)
            Spacer(Modifier.height(6.dp))
            actions()
        }
    }
}

private fun homeFolderTitle(path: String): String = path.trimEnd('/', '\\')
    .substringAfterLast('/').substringAfterLast('\\').ifBlank { "未分类" }

@Composable
private fun isWideWindow(): Boolean {
    val width = LocalWindowInfo.current.containerSize.width
    return with(LocalDensity.current) { width.toDp() >= 720.dp }
}

private fun homeTime(milliseconds: Long): String {
    val seconds = milliseconds.coerceAtLeast(0) / 1_000
    val hours = seconds / 3_600
    val minutes = ((seconds / 60) % 60).toString().padStart(2, '0')
    val remainder = (seconds % 60).toString().padStart(2, '0')
    return if (hours > 0) "$hours:$minutes:$remainder" else "$minutes:$remainder"
}
