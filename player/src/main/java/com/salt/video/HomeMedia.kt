package com.salt.video

import androidx.core.net.toUri
import androidx.compose.runtime.produceState
import androidx.compose.runtime.key
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.BitmapImage
import android.graphics.Bitmap
import android.text.format.Formatter
import android.util.LruCache
import java.lang.ref.WeakReference
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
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
    videos: Catalog,
    history: List<Clip>,
    media: HomeMediaState,
    play: (List<Clip>, Int) -> Unit,
    openFile: () -> Unit,
    addTree: () -> Unit,
    requestAccess: () -> Unit,
    showFolders: Boolean,
    selectFolders: (Boolean) -> Unit,
    folders: List<Pair<String, Int>>,
    folderSort: HomeSort,
    search: () -> Unit,
    openFolder: (String) -> Unit,
) {
    val scanning by Library.scanning.collectAsState()
    val status by Library.status.collectAsState()
    val options by Prefs.state.collectAsState()
    val sort = videoOrders.find { it.name == options.sort } ?: HomeSort.Modified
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
                DropdownMenu(expanded = openMenu, onDismissRequest = { openMenu = false }, shape = SaltShapes.Tile) {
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
                { selectFolders(it == 1) },
                Modifier.weight(1f),
            )
            if (showFolders) HomeSortMenu(folderSort, folderOrders) { selected ->
                Prefs.change { it.copy(folderSort = selected.name) }
            } else HomeSortMenu(sort) { selected -> Prefs.change { it.copy(sort = selected.name) } }
        }
        TabBody(showFolders) { folderTab ->
            if (videos.isEmpty() && (lastIndex < 0 || folderTab)) {
                HomeEmpty(
                    icon = if (folderTab) Icons.Rounded.Folder else Icons.Rounded.VideoLibrary,
                    title = when {
                        scanning -> "正在扫描视频"
                        folderTab -> "暂无视频文件夹"
                        else -> "暂无本地视频"
                    },
                    detail = when {
                        scanning -> "正在读取设备上的视频文件。"
                        status == "没有找到视频" -> "可以打开单个文件，或在菜单中添加其他目录。"
                        status.isNotBlank() -> status
                        else -> "授权读取设备视频，或从文件选择器打开。"
                    },
                ) {
                    SaltButton(onClick = if (folderTab) addTree else requestAccess, text = if (folderTab) "添加文件夹" else "授权访问")
                    TextButton(onClick = openFile) { Text("打开文件") }
                }
            } else if (folderTab) {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(160.dp),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = LocalHomeDockHeight.current + 18.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(folders, key = { (name, _) -> name }) { (name, count) ->
                        HomeFolderCard(name, count) { openFolder(name) }
                    }
                }
            } else {
                val orderedVideos = orderedClips(videos, sort)
                if (orderedVideos == null) LoadingHint("正在整理视频")
                else HomeClipGrid(orderedVideos, videos, media, play, hero = if (lastIndex >= 0) {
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
}

@Composable
private fun orderedClips(videos: Catalog, sort: HomeSort, folder: String? = null): ClipPages? =
    // A rescan keeps the current page and scroll position until its replacement is ready.
    key(folder, sort) {
        val clips by produceState<ClipPages?>(null, videos) {
            value = catalogRead(ClipPages.empty) { videos.ordered(sort, folder) }
        }
        clips
    }

@Composable
internal fun HomeFolder(
    folder: String,
    videos: Catalog,
    media: HomeMediaState,
    play: (List<Clip>, Int) -> Unit,
    back: () -> Unit,
) {
    val options by Prefs.state.collectAsState()
    val sort = videoOrders.find { it.name == options.sort } ?: HomeSort.Modified
    val clips = orderedClips(videos, sort, folder)
    Column(Modifier.fillMaxSize()) {
        HomeHeader(homeFolderTitle(folder), back = back) { HomeSortMenu(sort) { selected -> Prefs.change { it.copy(sort = selected.name) } } }
        if (clips == null) {
            LoadingHint("正在整理视频")
        } else if (clips.isEmpty()) {
            HomeEmpty(Icons.Rounded.Folder, "此文件夹暂无视频", "媒体库刷新后，文件夹的内容会同步更新。")
        } else {
            HomeClipGrid(clips, videos, media, play)
        }
    }
}

@Composable
internal fun HomeCollections(
    history: List<Clip>,
    favorites: List<Clip>,
    media: HomeMediaState,
    play: (List<Clip>, Int) -> Unit,
    showFavorites: Boolean,
    selectFavorites: (Boolean) -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        HomeHeader("收藏夹")
        HomeSegments(
            listOf("播放历史", "收藏视频"),
            if (showFavorites) 1 else 0,
            { selectFavorites(it == 1) },
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
        )
        TabBody(showFavorites) { favoritesTab ->
            val clips = if (favoritesTab) favorites else history
            if (clips.isEmpty()) {
                HomeEmpty(
                    if (favoritesTab) Icons.Rounded.BookmarkBorder else Icons.Rounded.History,
                    if (favoritesTab) "还没有收藏" else "还没有播放记录",
                    if (favoritesTab) "点按视频卡片的书签，即可加入收藏。" else "播放过的视频会显示在这里。",
                )
            } else {
                HomeClipGrid(clips, media, play)
            }
        }
    }
}

@Composable
internal fun HomeSearch(
    videos: Catalog,
    history: List<Clip>,
    favorites: List<Clip>,
    media: HomeMediaState,
    play: (List<Clip>, Int) -> Unit,
    back: () -> Unit,
) {
    var input by rememberSaveable { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val query = input.trim()
    val matches by produceState<ClipPages?>(null, videos, query, history, favorites) {
        if (query.isEmpty()) value = null
        else {
            kotlinx.coroutines.delay(140)
            value = catalogRead(ClipPages.empty) { videos.search(query, history + favorites) }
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
        val found = matches
        when {
            query.isEmpty() -> HomeEmpty(Icons.Rounded.Search, "查找视频", "输入视频名称或文件夹。")
            found == null -> LoadingHint("正在搜索")
            found.isEmpty() -> HomeEmpty(Icons.Rounded.Search, "没有找到相关视频", "试试更短的关键词，或检查文件夹名称。")
            else -> HomeClipGrid(found, videos, media, play)
        }
    }
    LaunchedEffect(focus) { focus.requestFocus() }
}

// Fast reads finish before this appears, so switching pages never flashes an indicator.
@Composable
private fun LoadingHint(label: String) {
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(260)
        visible = true
    }
    if (visible) Column(
        Modifier.fillMaxSize().padding(bottom = LocalHomeDockHeight.current),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(SaltSpace.Gap, Alignment.CenterVertically),
    ) {
        CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 3.dp)
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun TabBody(second: Boolean, content: @Composable (Boolean) -> Unit) {
    AnimatedContent(second, modifier = Modifier.fillMaxSize(), transitionSpec = {
        val direction = if (targetState) 1 else -1
        (slideInHorizontally(tween(225)) { direction * it / 8 } + fadeIn(tween(160, 55))) togetherWith
            (slideOutHorizontally(tween(175)) { -direction * it / 10 } + fadeOut(tween(95)))
    }, label = "分段内容") { tab -> content(tab) }
}

@Composable
internal fun HomeSegments(
    labels: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val position by animateFloatAsState(selected.toFloat(), spring(.82f, 520f), label = "分段滑动")
    Box(modifier.clip(SaltShapes.Tile).background(colors.surfaceContainer.copy(alpha = .92f))
        .border(1.dp, colors.outlineVariant.copy(alpha = .45f), SaltShapes.Tile)
        .selectableGroup().padding(4.dp)) {
        Box(Modifier.matchParentSize()) {
            Box(Modifier.fillMaxWidth(1f / labels.size).fillMaxHeight().graphicsLayer {
                translationX = (if (rtl) -1 else 1) * size.width * position
            }.clip(SaltShapes.Control).background(colors.primaryContainer))
        }
        Row(Modifier.fillMaxWidth()) {
            labels.forEachIndexed { index, label ->
                val active = selected == index
                val tint by animateColorAsState(if (active) colors.onPrimaryContainer else colors.onSurfaceVariant,
                    tween(160), label = "分段文字")
                Box(
                    Modifier.weight(1f).heightIn(min = 48.dp).clip(SaltShapes.Control)
                        .selectable(selected = active, role = Role.Tab, onClick = { onSelect(index) })
                        .padding(horizontal = 6.dp, vertical = 10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(label, color = tint, style = MaterialTheme.typography.labelLarge,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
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
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, shape = SaltShapes.Tile) {
            choices.forEach { candidate ->
                DropdownMenuItem(
                    modifier = Modifier.semantics { selected = candidate == sort },
                    text = {
                        Text(candidate.label, color = if (candidate == sort) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurface)
                    },
                    trailingIcon = if (candidate == sort) {
                        { Icon(Icons.Rounded.Check, null, tint = MaterialTheme.colorScheme.primary) }
                    } else null,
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
    clips: ClipPages,
    catalog: Catalog,
    media: HomeMediaState,
    play: (List<Clip>, Int) -> Unit,
    hero: (@Composable () -> Unit)? = null,
) {
    val scope = rememberCoroutineScope()
    var pending by remember(clips) { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    LazyVerticalGrid(
        columns = GridCells.Adaptive(if (isWideWindow()) 206.dp else 146.dp),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = LocalHomeDockHeight.current + 18.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (hero != null) {
            item(key = "resume", span = { GridItemSpan(maxLineSpan) }) { Column { hero() } }
        }
        items(clips.size, key = clips::key) { index ->
            val clip = key(clips, index) {
                val row by produceState<Clip?>(null) {
                    value = catalogRead(null) { clips.item(index) }
                }
                row
            }
            if (clip == null) ClipPlaceholder()
            else HomeClipCard(clip, media.positions[clip.uri] ?: 0, clip.uri in media.favoriteUris,
                Modifier.animateItem()) {
                pending?.cancel()
                pending = scope.launch {
                    val queue = catalogRead(emptyList()) { clips.queue(index) }
                    if (queue.getOrNull(index)?.uri == clip.uri && Library.videos.value === catalog) play(queue, index)
                }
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
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = LocalHomeDockHeight.current + 18.dp),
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
private fun ClipPlaceholder() {
    val studio = Prefs.state.collectAsState().value.studio
    val fill = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = .6f)
    Column(Modifier.fillMaxWidth().clip(if (studio) SaltShapes.Card else SaltShapes.Tile).background(fill)) {
        Spacer(Modifier.fillMaxWidth().aspectRatio(if (studio) StudioCardRatio else 16f / 9f))
        if (!studio) Spacer(Modifier.height(64.dp))
    }
}

private const val StudioCardRatio = .9f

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
    val shape = if (studio) SaltShapes.Card else SaltShapes.Tile
    val source = remember { MutableInteractionSource() }
    Column(
        modifier.pressScale(source).fillMaxWidth().clip(shape)
            .background(colors.surfaceContainer)
            .border(1.dp, colors.outlineVariant.copy(alpha = 0.4f), shape)
            .combinedClickable(interactionSource = source, indication = LocalIndication.current,
                role = Role.Button, onClickLabel = "播放", onLongClickLabel = "视频操作",
                onLongClick = { actions(clip) }, onClick = onPlay),
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(if (studio) StudioCardRatio else 16f / 9f)) {
            HomeThumbnail(clip, Modifier.fillMaxSize())
            if (studio) {
                Box(Modifier.matchParentSize().background(Brush.verticalGradient(
                    0f to Color.Black.copy(.30f), .26f to Color.Transparent, .46f to Color.Transparent,
                    .72f to Color(0xA6082655), 1f to Color(0xF2082655))))
                IconButton(onClick = { Library.favorite(clip) }, modifier = Modifier.align(Alignment.TopEnd)) {
                    Icon(if (favorite) Icons.Rounded.Bookmark else Icons.Rounded.BookmarkBorder,
                        if (favorite) "取消收藏 ${clip.title}" else "收藏 ${clip.title}",
                        tint = if (favorite) Lemon else Color.White)
                }
                Column(Modifier.align(Alignment.BottomStart).padding(14.dp, 12.dp, 14.dp, 14.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(clip.title.substringBeforeLast('.').ifBlank { clip.title }, color = Color.White,
                        style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    // Duration first: it survives truncation in a narrow column or at a large font size.
                    Text(listOfNotNull(clip.duration.takeIf { it > 0 }?.let(::homeTime),
                        clip.title.substringAfterLast('.', "").uppercase().takeIf { it.length in 1..6 },
                        clip.bytes.takeIf { it > 0 }?.let { Formatter.formatShortFileSize(LocalContext.current, it) })
                        .joinToString(" · "),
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
                            .height(3.dp).background(if (studio) Lemon else colors.primary),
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

// Only borrow a thumbnail already displayed by Coil. Never decode a second frame or
// keep a bitmap alive after the grid and image loader have released it.
private val previews by lazy { LruCache<Clip, WeakReference<Bitmap>>(32) }

@Composable
internal fun rememberPreview(clip: Clip?): ImageBitmap? = remember(clip) {
    clip?.let { previews.get(it)?.get()?.takeUnless { image -> image.isRecycled }?.asImageBitmap() }
}

@Composable
internal fun HomeThumbnail(clip: Clip, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    val request = remember(context, clip.uri, clip.modified) {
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
            AsyncImage(model = request, contentDescription = null, modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop, onSuccess = { state ->
                    val image = state.result.image as? BitmapImage
                    if (image != null) previews.put(clip, WeakReference(image.bitmap))
                })
        }
    }
}

@Composable
private fun HomeResumeCard(clip: Clip, position: Long, onPlay: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val actions = LocalClipActions.current
    val source = remember { MutableInteractionSource() }
    Row(
        Modifier.pressScale(source).fillMaxWidth().clip(SaltShapes.Card)
            .background(Brush.horizontalGradient(listOf(colors.primaryContainer, colors.secondaryContainer)))
            .clickable(interactionSource = source, indication = LocalIndication.current, role = Role.Button, onClick = onPlay)
            .padding(12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        HomeThumbnail(clip, Modifier.size(width = 104.dp, height = 68.dp).clip(SaltShapes.Control))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("继续播放", style = MaterialTheme.typography.labelMedium, color = colors.onPrimaryContainer)
            Text(
                clip.title.substringBeforeLast('.').ifBlank { clip.title },
                style = MaterialTheme.typography.titleMedium, color = colors.onPrimaryContainer,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Text(
                if (clip.duration > 0) "${homeTime(position)} / ${homeTime(clip.duration)}" else homeTime(position),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onPrimaryContainer,
            )
            if (clip.duration > 0) {
                val played = (position.toDouble() / clip.duration).toFloat().coerceIn(0f, 1f)
                Box(Modifier.fillMaxWidth().height(4.dp).clip(CircleShape)
                    .background(colors.onPrimaryContainer.copy(alpha = .16f))) {
                    Box(Modifier.fillMaxWidth(played).fillMaxHeight().clip(CircleShape).background(colors.primary))
                }
            }
        }
        Box(
            Modifier.size(42.dp).clip(CircleShape).background(colors.primary),
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Rounded.PlayArrow, null, tint = colors.onPrimary) }
    }
}

@Composable
private fun HomeFolderCard(path: String, count: Int, open: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val source = remember { MutableInteractionSource() }
    Column(
        Modifier.pressScale(source).fillMaxWidth().clip(SaltShapes.Card).background(colors.surfaceContainer.copy(alpha = .94f))
            .border(1.dp, colors.outlineVariant.copy(alpha = .3f), SaltShapes.Card)
            .clickable(interactionSource = source, indication = LocalIndication.current, role = Role.Button, onClick = open).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        IconTile(Icons.Rounded.Folder)
        Text(homeFolderTitle(path), fontWeight = FontWeight.SemiBold, maxLines = 2,
            overflow = TextOverflow.Ellipsis)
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
            Modifier.widthIn(max = 360.dp).verticalScroll(rememberScrollState()).padding(bottom = LocalHomeDockHeight.current),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            IconTile(icon, 68.dp)
            Spacer(Modifier.height(4.dp))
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

internal fun homeTime(milliseconds: Long): String {
    val seconds = milliseconds.coerceAtLeast(0) / 1_000
    val hours = seconds / 3_600
    val minutes = ((seconds / 60) % 60).toString().padStart(2, '0')
    val remainder = (seconds % 60).toString().padStart(2, '0')
    return if (hours > 0) "$hours:$minutes:$remainder" else "$minutes:$remainder"
}
