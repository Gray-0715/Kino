package com.vela.player.ui.navigation

import android.net.Uri
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.runtime.CompositionLocalProvider
import com.vela.player.ui.components.LocalAnimatedVisibilityScope
import com.vela.player.ui.components.LocalSharedTransitionScope
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.vela.player.data.preferences.UserPreferencesRepository
import com.vela.player.data.preferences.UserSettings
import com.vela.player.ui.downloads.DownloadsScreen
import com.vela.player.ui.home.HomeScreen
import com.vela.player.ui.library.LibraryScreen
import com.vela.player.ui.onboarding.OnboardingScreen
import com.vela.player.ui.player.PlayerScreen
import com.vela.player.ui.series.SeriesDetailScreen
import com.vela.player.ui.settings.SettingsScreen
import com.vela.player.ui.theme.VelaNavPillBg
import com.vela.player.ui.theme.VelaTheme

object VelaRoutes {
    const val ONBOARDING = "onboarding"
    const val HOME = "home"
    const val LIBRARY = "library"
    const val DOWNLOADS = "downloads"
    const val SETTINGS = "settings"
    const val SERIES = "series/{seriesId}"
    const val PLAYER_FP = "player/fp/{fingerprint}?restart={restart}"
    const val PLAYER_URI = "player/uri/{encodedUri}"

    fun series(seriesId: String) = "series/${Uri.encode(seriesId)}"
    fun playerFingerprint(fingerprint: String, restart: Boolean = false) =
        "player/fp/${Uri.encode(fingerprint)}?restart=$restart"
    fun playerExternalUri(uri: Uri) = "player/uri/${Uri.encode(uri.toString())}"
}

sealed interface DeepLinkRequest {
    data class ResumeFingerprint(val fingerprint: String) : DeepLinkRequest
    data class OpenExternalUri(val uri: Uri) : DeepLinkRequest
    data class OpenTorrent(val magnetOrUri: String) : DeepLinkRequest
    data object OpenDownloadsTab : DeepLinkRequest
}

private data class BottomNavTab(
    val route: String,
    val label: String,
    val icon: ImageVector
)

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun VelaApp(
    preferencesRepository: UserPreferencesRepository,
    pendingDeepLink: DeepLinkRequest?,
    onDeepLinkConsumed: () -> Unit,
    isInPipMode: Boolean,
    onPlayerVisibilityChanged: (Boolean) -> Unit,
    onRequestPip: () -> Unit
) {
    val settingsState = preferencesRepository.settingsFlow.collectAsStateWithLifecycle(initialValue = null)
    val settings = settingsState.value

    VelaTheme(
        themeMode = settings?.themeMode ?: UserSettings().themeMode,
        dynamicColor = settings?.dynamicColor ?: false
    ) {
        if (settings == null) {
            // Brief splash/theme mount wait (<1 frame)
            return@VelaTheme
        }

        val navController = rememberNavController()
        val startDestination = remember {
            if (settings.onboardingCompleted) VelaRoutes.HOME else VelaRoutes.ONBOARDING
        }

        val backStackEntry by navController.currentBackStackEntryAsState()
        val currentRoute = backStackEntry?.destination?.route
        val isPlayerActive = currentRoute?.startsWith("player/") == true

        LaunchedEffect(isPlayerActive) {
            onPlayerVisibilityChanged(isPlayerActive)
        }

        var pendingTorrentPayload by remember { mutableStateOf<String?>(null) }

        // Dispatch deep links (Open with, magnet/.torrent, dynamic shortcut, widget tap, or auto-open last video)
        LaunchedEffect(pendingDeepLink) {
            val req = pendingDeepLink ?: return@LaunchedEffect
            if (navController.currentDestination?.route?.startsWith("player/") == true) navController.popBackStack()
            when (req) {
                is DeepLinkRequest.ResumeFingerprint -> {
                    navController.navigate(VelaRoutes.playerFingerprint(req.fingerprint, restart = false)) {
                        launchSingleTop = true
                    }
                }
                is DeepLinkRequest.OpenExternalUri -> {
                    navController.navigate(VelaRoutes.playerExternalUri(req.uri)) {
                        launchSingleTop = true
                    }
                }
                is DeepLinkRequest.OpenTorrent -> {
                    pendingTorrentPayload = req.magnetOrUri
                    navController.navigate(VelaRoutes.DOWNLOADS) {
                        popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                        launchSingleTop = true
                        restoreState = true
                    }
                }
                DeepLinkRequest.OpenDownloadsTab -> {
                    navController.navigate(VelaRoutes.DOWNLOADS) {
                        popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                        launchSingleTop = true
                        restoreState = true
                    }
                }
            }
            onDeepLinkConsumed()
        }

        val topLevelTabs = remember {
            listOf(
                BottomNavTab(VelaRoutes.HOME, "Home", Icons.Rounded.Home),
                BottomNavTab(VelaRoutes.LIBRARY, "Library", Icons.Rounded.VideoLibrary),
                BottomNavTab(VelaRoutes.DOWNLOADS, "Downloads", Icons.Rounded.Download),
                BottomNavTab(VelaRoutes.SETTINGS, "Settings", Icons.Rounded.Settings)
            )
        }
        val showTopLevelNav = currentRoute in setOf(VelaRoutes.HOME, VelaRoutes.LIBRARY, VelaRoutes.DOWNLOADS, VelaRoutes.SETTINGS)
        val isTablet = LocalConfiguration.current.screenWidthDp >= 600
        val showBottomBar = showTopLevelNav && !isTablet
        val showNavRail = showTopLevelNav && isTablet

        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = MaterialTheme.colorScheme.background,
            bottomBar = {
                if (showBottomBar) {
                    NavigationBar(
                        containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f),
                        tonalElevation = 0.dp
                    ) {
                        val dest = backStackEntry?.destination
                        topLevelTabs.forEach { tab ->
                            val selected = dest?.hierarchy?.any { it.route == tab.route } == true
                            NavigationBarItem(
                                selected = selected,
                                onClick = {
                                    navController.navigate(tab.route) {
                                        popUpTo(navController.graph.findStartDestination().id) {
                                            saveState = true
                                        }
                                        launchSingleTop = true
                                        restoreState = true
                                    }
                                },
                                icon = { Icon(tab.icon, contentDescription = tab.label) },
                                label = { Text(tab.label) },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = MaterialTheme.colorScheme.primary,
                                    selectedTextColor = MaterialTheme.colorScheme.onSurface,
                                    indicatorColor = VelaNavPillBg,
                                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(modifier = Modifier.fillMaxSize()) {
                if (showNavRail) {
                    NavigationRail(
                        containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f),
                        modifier = Modifier.statusBarsPadding()
                    ) {
                        val dest = backStackEntry?.destination
                        topLevelTabs.forEach { tab ->
                            val selected = dest?.hierarchy?.any { it.route == tab.route } == true
                            NavigationRailItem(
                                selected = selected,
                                onClick = {
                                    navController.navigate(tab.route) {
                                        popUpTo(navController.graph.findStartDestination().id) {
                                            saveState = true
                                        }
                                        launchSingleTop = true
                                        restoreState = true
                                    }
                                },
                                icon = { Icon(tab.icon, contentDescription = tab.label) },
                                label = { Text(tab.label) },
                                colors = NavigationRailItemDefaults.colors(
                                    selectedIconColor = MaterialTheme.colorScheme.primary,
                                    selectedTextColor = MaterialTheme.colorScheme.onSurface,
                                    indicatorColor = VelaNavPillBg,
                                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            )
                        }
                    }
                }
                Box(modifier = Modifier.weight(1f).fillMaxSize()) {
                    SharedTransitionLayout {
                        CompositionLocalProvider(LocalSharedTransitionScope provides this) {
                            NavHost(
                                navController = navController,
                                startDestination = startDestination,
                                enterTransition = { fadeIn(tween(200)) },
                                exitTransition = { fadeOut(tween(180)) }
                            ) {
                        composable(VelaRoutes.ONBOARDING) {
                            OnboardingScreen(
                                preferencesRepository = preferencesRepository,
                                onFinished = {
                                    navController.navigate(VelaRoutes.HOME) {
                                        popUpTo(VelaRoutes.ONBOARDING) { inclusive = true }
                                    }
                                }
                            )
                        }

                        composable(VelaRoutes.HOME) {
                            CompositionLocalProvider(LocalAnimatedVisibilityScope provides this) {
                                HomeScreen(
                                    onPlayMedia = { fp ->
                                        navController.navigate(VelaRoutes.playerFingerprint(fp, restart = false))
                                    },
                                    onOpenSeries = { sid ->
                                        navController.navigate(VelaRoutes.series(sid))
                                    },
                                    onOpenSettings = {
                                        navController.navigate(VelaRoutes.SETTINGS)
                                    },
                                    bottomBarPadding = innerPadding
                                )
                            }
                        }

                        composable(VelaRoutes.LIBRARY) {
                            CompositionLocalProvider(LocalAnimatedVisibilityScope provides this) {
                                LibraryScreen(
                                    onPlayMedia = { fp ->
                                        navController.navigate(VelaRoutes.playerFingerprint(fp, restart = false))
                                    },
                                    onOpenSeries = { sid ->
                                        navController.navigate(VelaRoutes.series(sid))
                                    },
                                    bottomBarPadding = innerPadding
                                )
                            }
                        }

                        composable(VelaRoutes.DOWNLOADS) {
                            DownloadsScreen(
                                incomingMagnetOrUri = pendingTorrentPayload,
                                onIncomingConsumed = { pendingTorrentPayload = null },
                                onWatchFile = { uri ->
                                    navController.navigate(VelaRoutes.playerExternalUri(uri))
                                },
                                bottomBarPadding = innerPadding
                            )
                        }

                        composable(VelaRoutes.SETTINGS) {
                            SettingsScreen(
                                onPlayFromHistory = { fp ->
                                    navController.navigate(VelaRoutes.playerFingerprint(fp, restart = false))
                                },
                                bottomBarPadding = innerPadding
                            )
                        }

                        composable(
                            route = VelaRoutes.SERIES,
                            arguments = listOf(navArgument("seriesId") { type = NavType.StringType }),
                            enterTransition = {
                                slideIntoContainer(AnimatedContentTransitionScope.SlideDirection.Start, tween(260)) + fadeIn(tween(220))
                            },
                            exitTransition = { fadeOut(tween(180)) },
                            popEnterTransition = { fadeIn(tween(200)) },
                            popExitTransition = {
                                slideOutOfContainer(AnimatedContentTransitionScope.SlideDirection.End, tween(240)) + fadeOut(tween(180))
                            }
                        ) {
                            CompositionLocalProvider(LocalAnimatedVisibilityScope provides this) {
                                SeriesDetailScreen(
                                    onBack = { navController.popBackStack() },
                                    onPlayEpisode = { fp, restart ->
                                        navController.navigate(VelaRoutes.playerFingerprint(fp, restart = restart))
                                    }
                                )
                            }
                        }

                        composable(
                            route = VelaRoutes.PLAYER_FP,
                            arguments = listOf(
                                navArgument("fingerprint") { type = NavType.StringType },
                                navArgument("restart") {
                                    type = NavType.BoolType
                                    defaultValue = false
                                }
                            )
                        ) { entry ->
                            val fp = Uri.decode(entry.arguments?.getString("fingerprint").orEmpty())
                            val restart = entry.arguments?.getBoolean("restart") ?: false
                            PlayerScreen(
                                fingerprint = fp,
                                externalUri = null,
                                startFromBeginning = restart,
                                isInPipMode = isInPipMode,
                                onEnterPip = onRequestPip,
                                onBack = { navController.popBackStack() }
                            )
                        }

                        composable(
                            route = VelaRoutes.PLAYER_URI,
                            arguments = listOf(navArgument("encodedUri") { type = NavType.StringType })
                        ) { entry ->
                            val uriStr = entry.arguments?.getString("encodedUri").orEmpty()
                            PlayerScreen(
                                fingerprint = null,
                                externalUri = Uri.parse(uriStr),
                                startFromBeginning = false,
                                isInPipMode = isInPipMode,
                                onEnterPip = onRequestPip,
                                onBack = {
                                    if (!navController.popBackStack()) {
                                        navController.navigate(VelaRoutes.HOME) {
                                            popUpTo(0)
                                        }
                                    }
                                }
                            )
                        }
                    }
                }
            }
                }
            }
        }
    }
}
