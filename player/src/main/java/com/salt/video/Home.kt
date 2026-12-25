package com.salt.video

import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.navigationBars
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
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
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

@OptIn(UnstableSaltUiApi::class)
@Composable
fun Home(
    play: (List<Clip>, Int) -> Unit,
    openFile: () -> Unit,
    addTree: () -> Unit,
    requestAccess: () -> Unit,
) {
    val navigator = rememberSaltNavigator(
        configuration = homeNavigationConfiguration,
        initRoute = topSections.first().first,
        topLevelRoutes = topSections.map { it.first }.toSet(),
    )
    val selected = navigator.navBackStack.firstOrNull() as? HomeRoute
    val videos by Library.videos.collectAsState()
    val history by Library.history.collectAsState()
    val favorites by Library.favorites.collectAsState()
    val positions by Library.positions.collectAsState()
    val favoriteUris = remember(favorites) {
        favorites.mapTo(hashSetOf()) { it.uri }
    }
    val visuals = HomeMediaState(positions, favoriteUris)
    val choose = { route: HomeRoute -> navigator.navigate(route) }
    val colors = MaterialTheme.colorScheme

    BoxWithConstraints(
        Modifier.fillMaxSize()
            .background(colors.background)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)),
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
            Column(Modifier.weight(1f).fillMaxHeight()) {
                NavDisplay(
                    backStack = navigator.navBackStack,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    onBack = navigator::back,
                    transitionSpec = { fadeIn(tween(160)) togetherWith fadeOut(tween(120)) },
                    popTransitionSpec = { fadeIn(tween(160)) togetherWith fadeOut(tween(120)) },
                    entryProvider = { key ->
                        val route = key as HomeRoute
                        NavEntry(route) {
                            when (route.page) {
                                HomePage.Library -> HomeLibrary(
                                    videos, history, visuals, play, openFile, addTree, requestAccess,
                                    { choose(HomeRoute(HomePage.Search)) },
                                    { choose(HomeRoute(HomePage.Folder, it)) },
                                )
                                HomePage.Collections -> HomeCollections(history, favorites, visuals, play)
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
                if (!wide) {
                    val keyboardVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
                    if (!keyboardVisible) {
                        Surface(
                            color = colors.surfaceContainer,
                            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
                        ) {
                            Row(
                                Modifier.fillMaxWidth()
                                    .windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom))
                                    .selectableGroup()
                                    .padding(horizontal = 10.dp, vertical = 5.dp),
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                topSections.forEach { (route, icon) ->
                                    HomeNavLink(route.page.label, icon, route == selected, false, Modifier.weight(1f)) {
                                        choose(route)
                                    }
                                }
                            }
                        }
                    } else {
                        Spacer(Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)))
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
    val action = modifier.heightIn(min = 56.dp).clip(RoundedCornerShape(20.dp))
        .selectable(selected = active, role = Role.Tab, onClick = onClick)
    if (expanded) {
        Row(
            action
                .background(if (active) colors.primaryContainer else colors.surfaceContainer)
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
    Row(
        Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 16.dp, vertical = 4.dp),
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
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        actions()
    }
}
