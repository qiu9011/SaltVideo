package com.salt.video

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.navigation3.scene.Scene
import kotlin.math.roundToInt
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.LocalIndication
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsIgnoringVisibility
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.layout.union
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.produceState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Bookmarks
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.ui.NavDisplay
import androidx.savedstate.serialization.SavedStateConfiguration
import com.moriafly.salt.ui.UnstableSaltUiApi
import com.moriafly.salt.ui.navigation.rememberSaltNavigator
import kotlinx.serialization.Serializable
import kotlinx.serialization.modules.SerializersModule
import kotlinx.serialization.modules.polymorphic
import kotlinx.serialization.modules.subclass

@Serializable
private enum class HomePage(val label: String) {
    Library("视频"),
    Collections("收藏夹"),
    Network("网络"),
    Settings("设置"),
    Folder("文件夹"),
    Search("搜索"),
}

@Serializable
private data class HomeRoute(val page: HomePage, val folder: String? = null) : NavKey

private val topSections = listOf(
    HomeRoute(HomePage.Library) to Icons.Rounded.VideoLibrary,
    HomeRoute(HomePage.Collections) to Icons.Rounded.Bookmarks,
    HomeRoute(HomePage.Network) to Icons.Rounded.Language,
    HomeRoute(HomePage.Settings) to Icons.Rounded.Settings,
)
private val homeNavigationConfiguration = SavedStateConfiguration {
    serializersModule = SerializersModule {
        polymorphic(NavKey::class) {
            subclass(HomeRoute::class, HomeRoute.serializer())
        }
    }
}

// Only scrollable content needs this clearance at its end. Keep the viewport full height.
internal val LocalHomeDockHeight = compositionLocalOf { 0.dp }

// Keep the last snapshot and list positions while playback covers the library.
@Composable
private fun <T> StateFlow<T>.homeState(visible: Boolean) =
    produceState(remember(this) { value }, this, visible) {
        if (visible) collect { value = it }
    }

@OptIn(UnstableSaltUiApi::class)
@Composable
fun Home(
    play: (List<Clip>, Int) -> Unit,
    openFile: () -> Unit,
    addTree: () -> Unit,
    requestAccess: () -> Unit,
    visible: Boolean = true,
) {
    val options by Prefs.state.collectAsState()
    val navigator = rememberSaltNavigator(
        configuration = homeNavigationConfiguration,
        initRoute = topSections.first().first,
        topLevelRoutes = topSections.map { it.first }.toSet(),
    )
    val selected = navigator.navBackStack.firstOrNull() as? HomeRoute
    val videos by Library.videos.collectAsState()
    val history by Library.history.homeState(visible)
    val favorites by Library.favorites.homeState(visible)
    val positions by Library.positions.homeState(visible)
    val favoriteUris = remember(favorites) {
        favorites.mapTo(hashSetOf()) { it.uri }
    }
    val visuals = HomeMediaState(positions, favoriteUris)
    var showFolders by rememberSaveable { mutableStateOf(false) }
    var showFavorites by rememberSaveable { mutableStateOf(false) }
    val folderSort = folderOrders.find { it.name == options.folderSort } ?: HomeSort.Title
    // Keep the folder grid ready while browsing a child, including a cancelled back gesture.
    val folders by produceState(emptyList<Pair<String,Int>>(), videos, folderSort, showFolders) {
        if (showFolders) value = catalogRead(emptyList()) { withContext(Dispatchers.Default) { videos.foldersBy(folderSort) } }
    }
    val choose = { route: HomeRoute -> navigator.navigate(route) }
    val colors = MaterialTheme.colorScheme
    val backdrop = rememberGlassLayer()
    val page = rememberGlassLayer()

    Box(Modifier.fillMaxSize().glassSource(backdrop)) {
        LibraryBackdrop(options, darkAppearance(options.theme, isSystemInDarkTheme()))
    }
    BoxWithConstraints(
        Modifier.fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing.union(WindowInsets.statusBarsIgnoringVisibility).only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)),
    ) {
        val wide = maxWidth >= 720.dp
        val dockWidth = if (maxWidth >= 1000.dp) 192.dp else 88.dp
        Row(
            Modifier.fillMaxSize()
                .then(if (wide) Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)) else Modifier),
        ) {
            if (wide) {
                val expanded = dockWidth > 100.dp
                Column(
                    Modifier.width(dockWidth)
                        .fillMaxHeight()
                        .padding(start = 12.dp, end = 4.dp, top = 16.dp)
                        .clip(RoundedCornerShape(24.dp))
                        .background(colors.surfaceContainer)
                        .selectableGroup()
                        .padding(vertical = 12.dp, horizontal = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (expanded) {
                        Row(
                            Modifier.padding(start = 12.dp, top = 4.dp, bottom = 14.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            HomeMark(30)
                            Text("椒盐视频", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleMedium)
                        }
                    }
                    topSections.forEach { (route, icon) ->
                        HomeNavLink(route.page.label, icon, route == selected, expanded, Modifier.fillMaxWidth()) {
                            choose(route)
                        }
                    }
                }
            }
            val density = LocalDensity.current
            val showDock = !wide && WindowInsets.ime.getBottom(density) == 0
            // Start with the default geometry so empty-state actions don't jump on first draw.
            val bars = WindowInsets.navigationBarsIgnoringVisibility.getBottom(density)
            var dockHeight by remember(density, bars) {
                mutableStateOf(with(density) { bars.toDp() } + 54.dp + 5.dp * 2 + 8.dp + 19.dp)
            }
            Box(Modifier.weight(1f).fillMaxHeight().then(if (wide) Modifier else Modifier.imePadding())) {
                CompositionLocalProvider(LocalHomeDockHeight provides if (showDock) dockHeight else 0.dp) {
                    NavDisplay(
                        backStack = navigator.navBackStack,
                        modifier = Modifier.fillMaxSize().glassSource(page),
                        onBack = navigator::back,
                        transitionSpec = { homeTransition(initialState, targetState) },
                        popTransitionSpec = { homeTransition(initialState, targetState) },
                        // Override the platform's shrinking predictive pop, including cancelled swipes.
                        predictivePopTransitionSpec = { homeTransition(initialState, targetState) },
                        entryProvider = { key ->
                            val route = key as HomeRoute
                            NavEntry(route, metadata = mapOf(PageKey to route.page)) {
                                when (route.page) {
                                    HomePage.Library -> HomeLibrary(
                                        videos, history, visuals, play, openFile, addTree, requestAccess,
                                        showFolders, { showFolders = it }, folders, folderSort,
                                        { choose(HomeRoute(HomePage.Search)) },
                                        { choose(HomeRoute(HomePage.Folder, it)) },
                                    )
                                    HomePage.Collections -> HomeCollections(history, favorites, visuals, play,
                                        showFavorites, { showFavorites = it })
                                    HomePage.Network -> NetworkScreen(play)
                                    HomePage.Settings -> HomeSettings(openFile, addTree, requestAccess)
                                    HomePage.Folder -> HomeFolder(
                                        route.folder.orEmpty(), videos, visuals, play, navigator::back,
                                    )
                                    HomePage.Search -> HomeSearch(videos, history, favorites, visuals, play, navigator::back)
                                }
                            }
                        },
                    )
                }
                if (showDock) {
                    HomeDock(selected, options.studio, listOf(backdrop, page), choose, Modifier.align(Alignment.BottomCenter)
                        .onSizeChanged { dockHeight = with(density) { it.height.toDp() } })
                }
            }
        }
    }
}

private const val PageKey = "home.page"

private fun homeTransition(initialState: Scene<*>, targetState: Scene<*>): ContentTransform {
    val from = initialState.entries.lastOrNull()?.metadata?.get(PageKey) as? HomePage
    val to = targetState.entries.lastOrNull()?.metadata?.get(PageKey) as? HomePage
    val source = topSections.indexOfFirst { it.first.page == from }
    val target = topSections.indexOfFirst { it.first.page == to }
    // Slide both pages together so even a paused back gesture leaves no gap or overlap.
    val tabs = source >= 0 && target >= 0
    val forward = if (tabs) target > source else target < 0
    val direction = if (forward) 1 else -1
    val travel = tween<androidx.compose.ui.unit.IntOffset>(if (tabs) 310 else 270, easing = FastOutSlowInEasing)
    return (slideInHorizontally(travel) { direction * it } + fadeIn(tween(205), initialAlpha = .65f)) togetherWith
        (slideOutHorizontally(travel) { -direction * it } + fadeOut(tween(245), targetAlpha = .55f))
}

internal fun dockPosition(x: Float, width: Int, count: Int, rtl: Boolean): Float {
    if (width <= 0 || count < 2 || !x.isFinite()) return 0f
    val fraction = (x / width).coerceIn(0f, 1f)
    return ((if (rtl) 1f - fraction else fraction) * count - .5f).coerceIn(0f, count - 1f)
}

@Composable
private fun HomeDock(selected: HomeRoute?, studio: Boolean, glass: List<GlassLayer>, choose: (HomeRoute) -> Unit, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val active = topSections.indexOfFirst { it.first == selected }.coerceAtLeast(0)
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val select by rememberUpdatedState(choose)
    var drag by remember { mutableStateOf<Float?>(null) }
    val target = drag ?: active.toFloat()
    val position by animateFloatAsState(target, spring(.78f, if (drag == null) 460f else 1400f), label = "导航滑动")
    val focus = drag?.roundToInt() ?: active
    val shape = RoundedCornerShape(36.dp)
    Box(modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.navigationBarsIgnoringVisibility.only(WindowInsetsSides.Bottom))
        .padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 19.dp), contentAlignment = Alignment.Center) {
        val rim = Brush.verticalGradient(listOf(colors.surface.copy(.95f), colors.surface.copy(.35f)))
        Box(Modifier.widthIn(max = 400.dp).fillMaxWidth().shadow(3.dp, shape).border(1.dp, rim, shape)) {
            // Same white, blue and lemon as the page background, now over the blurred content.
            val wash = if (studio) Brush.horizontalGradient(listOf(
                colors.primaryContainer.copy(.52f), colors.surface.copy(.30f), colors.secondaryContainer.copy(.53f)))
                else Brush.horizontalGradient(listOf(colors.surfaceContainer.copy(.5f), colors.surface.copy(.3f)))
            Box(Modifier.glass(glass, shape, colors.background, colors.surface.copy(.60f), wash)
                .padding(5.dp).selectableGroup()
                .pointerInput(rtl) {
                    fun update(x: Float) { drag = dockPosition(x, size.width, topSections.size, rtl) }
                    detectHorizontalDragGestures(
                        onDragStart = { update(it.x) },
                        onHorizontalDrag = { change, _ -> change.consume(); update(change.position.x) },
                        onDragCancel = { drag = null },
                        onDragEnd = {
                            drag?.let { select(topSections[it.roundToInt()].first) }
                            drag = null
                        },
                    )
                }) {
                Box(Modifier.matchParentSize()) {
                    Box(Modifier.fillMaxWidth(1f / topSections.size).fillMaxHeight().graphicsLayer {
                        translationX = (if (rtl) -1 else 1) * size.width * position
                        val stretch = kotlin.math.abs(target - position).coerceAtMost(1f)
                        scaleX = 1f + .12f * stretch
                        scaleY = 1f - .06f * stretch
                    }.clip(shape).background(Brush.linearGradient(listOf(colors.primaryContainer.copy(.86f),
                        (if (studio) colors.secondaryContainer else colors.primaryContainer).copy(.86f)))))
                }
                Row(Modifier.fillMaxWidth()) {
                    topSections.forEachIndexed { index, (route, icon) ->
                        val highlighted = index == focus
                        val tint by animateColorAsState(if (highlighted) colors.onPrimaryContainer
                            else colors.onSurface.copy(.82f), tween(155), label = "导航颜色")
                        val lift by animateFloatAsState(if (highlighted) 1f else 0f, spring(.6f, 480f), label = "导航抬起")
                        Column(Modifier.weight(1f).heightIn(min = 54.dp).clip(shape)
                            .selectable(selected = active == index, role = Role.Tab, onClick = { choose(route) }),
                            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                            Icon(icon, null, tint = tint, modifier = Modifier.size(22.dp).graphicsLayer {
                                translationY = -1.5.dp.toPx() * lift
                                scaleX = 1f + .1f * lift
                                scaleY = scaleX
                            })
                            Text(route.page.label, style = MaterialTheme.typography.labelMedium, color = tint,
                                fontWeight = if (highlighted) FontWeight.Bold else FontWeight.Medium, maxLines = 1)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HomeNavLink(
    label: String,
    icon: ImageVector,
    active: Boolean,
    expanded: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val foreground = if (active) colors.primary else colors.onSurfaceVariant
    val indicatorWidth by animateDpAsState(
        targetValue = if (active) 48.dp else 28.dp,
        label = "导航指示宽度",
    )
    val source = remember { MutableInteractionSource() }
    val railColor by animateColorAsState(if (active) colors.primaryContainer else colors.surfaceContainer,
        tween(190),label="导航切换")
    val action = modifier.heightIn(min = 56.dp).pressScale(source, .92f).clip(RoundedCornerShape(20.dp)).selectable(
        selected = active, role = Role.Tab, onClick = onClick,
        interactionSource = source, indication = LocalIndication.current
    )
    if (expanded) {
        Row(
            action
                .background(railColor)
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(icon, contentDescription = null, tint = foreground, modifier = Modifier.size(22.dp))
            Text(label, color = foreground, style = MaterialTheme.typography.labelLarge)
        }
    } else {
        Column(action.padding(vertical = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.size(width = 48.dp, height = 29.dp)) {
                if (active || indicatorWidth > 28.dp) {
                    Box(
                        Modifier.size(width = indicatorWidth, height = 27.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(colors.primaryContainer),
                    )
                }
                Icon(icon, contentDescription = null, tint = foreground, modifier = Modifier.size(21.dp))
            }
            Text(label, color = foreground, style = MaterialTheme.typography.labelMedium, maxLines = 1)
        }
    }
}

@Composable
private fun HomeMark(size: Int) {
    Icon(
        painterResource(R.drawable.mark),
        contentDescription = null,
        tint = androidx.compose.ui.graphics.Color.Unspecified,
        modifier = Modifier.size(size.dp).clip(RoundedCornerShape(10.dp)),
    )
}

@Composable
internal fun HomeHeader(
    title: String,
    branded: Boolean = false,
    back: (() -> Unit)? = null,
    actions: @Composable () -> Unit = {},
) {
    val studio = Prefs.state.collectAsState().value.studio
    Row(
        Modifier.fillMaxWidth().heightIn(min = if (studio) 72.dp else 60.dp)
            .padding(start = if (back != null) 6.dp else SaltSpace.Edge, end = SaltSpace.Gap, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (back != null) {
            IconButton(onClick = back) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回")
            }
        } else if (branded) {
            HomeMark(33)
            Spacer(Modifier.width(3.dp))
        }
        Text(
            title,
            modifier = Modifier.weight(1f).semantics { heading() },
            // Folder names can be long; reserve the large style for the top-level pages.
            style = if (studio && back == null) MaterialTheme.typography.headlineMedium
                else MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        actions()
    }
}
