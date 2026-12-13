package com.kino.desktop

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.*
import com.kino.desktop.data.local.AppPaths
import com.kino.desktop.data.local.KinoDatabase
import com.kino.desktop.data.preferences.ThemeMode
import com.kino.desktop.data.preferences.UserPreferencesRepository
import com.kino.desktop.data.preferences.WindowBounds
import com.kino.desktop.data.repository.LibraryRepository
import com.kino.desktop.data.scanner.BackupManager
import com.kino.desktop.data.scanner.FolderWatcher
import com.kino.desktop.data.scanner.LibraryScanner
import com.kino.desktop.data.scanner.ThumbnailGenerator
import com.kino.desktop.data.sync.DesktopSyncManager
import com.kino.desktop.data.tmdb.TmdbMetadataFetcher
import com.kino.desktop.data.torrent.DesktopTorrentEngine
import com.kino.desktop.domain.model.HomeLibraryData
import com.kino.desktop.domain.parser.FilenameParser
import com.kino.desktop.platform.BuildInfo
import com.kino.desktop.platform.KinoSystemTray
import com.kino.desktop.platform.SingleInstanceBridge
import com.kino.desktop.platform.WindowsIntegration
import com.kino.desktop.platform.WindowsMediaKeyListener
import com.kino.desktop.playback.MpvPlayerController
import com.kino.desktop.playback.SkikoGlBridge
import com.kino.desktop.playback.SkikoGlHandles
import com.kino.desktop.ui.downloads.DownloadsScreen
import com.kino.desktop.ui.home.HomeScreen
import com.kino.desktop.ui.library.LibraryScreen
import com.kino.desktop.ui.library.LibraryTab
import com.kino.desktop.ui.onboarding.OnboardingScreen
import com.kino.desktop.ui.player.PlayerScreen
import com.kino.desktop.ui.series.SeriesDetailScreen
import com.kino.desktop.ui.settings.SettingsScreen
import com.kino.desktop.ui.theme.KinoMotion
import com.kino.desktop.ui.theme.KinoNavPillBg
import com.kino.desktop.ui.theme.KinoNavPillBorder
import com.kino.desktop.ui.theme.KinoRedGlow
import com.kino.desktop.ui.theme.KinoTheme
import com.kino.desktop.ui.theme.isWindowsSystemDark
import kotlinx.coroutines.*
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image as SkiaImage
import java.awt.Dimension
import java.awt.GraphicsEnvironment
import java.io.File
import javax.swing.SwingUtilities

private sealed interface DesktopRoute {
    data object Onboarding : DesktopRoute
    data object Home : DesktopRoute
    data class Library(val initialTab: LibraryTab = LibraryTab.SERIES) : DesktopRoute
    data object Downloads : DesktopRoute
    data object Settings : DesktopRoute
    data class Series(val seriesId: String) : DesktopRoute
    data class Player(val fingerprint: String? = null, val file: File? = null, val files: List<File> = emptyList(), val restart: Boolean = false) : DesktopRoute
}

private data class ParsedCliArgs(
    val resumeFingerprint: String? = null,
    val openFiles: List<File> = emptyList(),
    val torrentInput: String? = null
)

private fun parseCliArgs(args: Array<String>): ParsedCliArgs {
    var resumeFp: String? = null
    val openFiles = mutableListOf<File>()
    var torrentInput: String? = null
    var i = 0
    while (i < args.size) {
        when (args[i]) {
            "--resume" -> {
                resumeFp = args.getOrNull(i + 1)
                i += 2
            }
            "--qa-screenshots", "--qa-video" -> i += 2
            "--software-render", "--smoke-test" -> i++
            else -> {
                val arg = args[i]
                if (!arg.startsWith("--")) {
                    if (arg.startsWith("magnet:?", ignoreCase = true)) {
                        torrentInput = arg
                    } else {
                        val f = File(arg)
                        if (f.isFile) {
                            if (f.extension.equals("torrent", ignoreCase = true)) {
                                torrentInput = f.absolutePath
                            } else {
                                openFiles.add(f)
                            }
                        }
                    }
                }
                i++
            }
        }
    }
    return ParsedCliArgs(resumeFingerprint = resumeFp, openFiles = openFiles, torrentInput = torrentInput)
}

private object StartupRenderGuard {
    private const val CRASH_THRESHOLD = 2
    private val guardFile: File
        get() = File(AppPaths.dataDir, "startup_guard.txt")

    fun beginStartup(explicitSoftwareFlag: Boolean): Boolean {
        val prevFailures = runCatching {
            if (guardFile.isFile) guardFile.readText(Charsets.UTF_8).trim().toIntOrNull() ?: 0 else 0
        }.getOrDefault(0)
        val useSoftware = explicitSoftwareFlag ||
            System.getProperty("kino.softwareRender") == "true" ||
            prevFailures >= CRASH_THRESHOLD
        if (!useSoftware) {
            runCatching {
                guardFile.parentFile?.mkdirs()
                guardFile.writeText((prevFailures + 1).toString(), Charsets.UTF_8)
            }
        }
        return useSoftware
    }

    fun markStartupHealthy() {
        runCatching {
            if (guardFile.isFile) guardFile.delete()
        }
    }
}

private fun parseArgValue(args: Array<String>, flag: String): String? {
    val idx = args.indexOf(flag)
    return if (idx >= 0) args.getOrNull(idx + 1) else null
}

private fun loadAppIconBitmap(): androidx.compose.ui.graphics.ImageBitmap? = runCatching {
    val stream = Thread.currentThread().contextClassLoader.getResourceAsStream("icons/kino-256.png")
        ?: return@runCatching null
    stream.use { SkiaImage.makeFromEncoded(it.readBytes()).toComposeImageBitmap() }
}.getOrNull()

private fun clampBoundsToMonitors(b: WindowBounds): WindowState {
    val w = b.width.coerceIn(900, 3840)
    val h = b.height.coerceIn(600, 2160)
    val placement = if (b.maximized) WindowPlacement.Maximized else WindowPlacement.Floating
    if (b.x == -1 && b.y == -1) {
        return WindowState(placement = placement, position = WindowPosition.Aligned(Alignment.Center), size = DpSize(w.dp, h.dp))
    }
    val screens = runCatching {
        GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices.map { it.defaultConfiguration.bounds }
    }.getOrDefault(emptyList())
    val visible = screens.any { r -> b.x + 120 > r.x && b.x < r.x + r.width - 80 && b.y + 80 > r.y && b.y < r.y + r.height - 80 }
    val pos = if (visible) WindowPosition(b.x.dp, b.y.dp) else WindowPosition.Aligned(Alignment.Center)
    return WindowState(placement = placement, position = pos, size = DpSize(w.dp, h.dp))
}

fun main(args: Array<String>) {
    val startNanos = System.nanoTime()
    val explicitSoftware = args.contains("--software-render")
    val softwareRenderMode = StartupRenderGuard.beginStartup(explicitSoftware)
    if (softwareRenderMode) {
        System.setProperty("skiko.renderApi", "SOFTWARE_FAST")
    } else if (System.getProperty("skiko.renderApi").isNullOrBlank()) {
        System.setProperty("skiko.renderApi", "OPENGL")
    }
    System.setProperty("sun.java2d.uiScale.enabled", "true")

    val qaScreenshotsDir = parseArgValue(args, "--qa-screenshots")?.let { File(it) }
    val qaVideoPath = parseArgValue(args, "--qa-video")?.let { File(it) }
    val smokeTestMode = args.contains("--smoke-test")
    val parsedCli = parseCliArgs(args)
    val cliResumeFp = parsedCli.resumeFingerprint
    val cliOpenFiles = parsedCli.openFiles
    val cliTorrentInput = parsedCli.torrentInput

    // Single-instance handoff (skip during QA/smoke harness runs)
    val ipc = SingleInstanceBridge()
    if (qaScreenshotsDir == null && !smokeTestMode) {
        val handoffMsg = when {
            cliTorrentInput != null -> "TORRENT:$cliTorrentInput"
            cliOpenFiles.size > 1 -> "FILES:${cliOpenFiles.joinToString("\t") { it.absolutePath }}"
            cliOpenFiles.size == 1 -> "FILE:${cliOpenFiles.first().absolutePath}"
            cliResumeFp != null -> "RESUME:$cliResumeFp"
            else -> "FOCUS"
        }
        if (ipc.coordinateWithExistingInstance(BuildInfo.BUILD_ID, handoffMsg)) {
            return
        }
    }

    val database = KinoDatabase()
    val preferences = UserPreferencesRepository()
    val thumbnails = ThumbnailGenerator()
    val scanner = LibraryScanner(database, preferences, thumbnails)
    val repository = LibraryRepository(database, preferences, scanner, thumbnails)
    val backupManager = BackupManager(database)
    val tmdbFetcher = TmdbMetadataFetcher(database, preferences)
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val syncManager = DesktopSyncManager(database, preferences, appScope)
    repository.onLocalProgressMutated = { fp, explicitReset ->
        syncManager.onLocalProgressChanged(fp, explicitReset)
    }
    repository.onLocalSeriesOverrideMutated = { sid ->
        syncManager.onLocalSeriesOverrideChanged(sid)
    }
    syncManager.pullIfDueAsync(minIntervalMs = 0L)
    val torrentEngine = DesktopTorrentEngine(
        preferencesRepository = preferences,
        appScope = appScope,
        onLibraryNeedsScan = { appScope.launch { scanner.scanLibrary(generateThumbnails = true) } }
    )

    val initialSettings = preferences.current()
    val initialWindowState = clampBoundsToMonitors(initialSettings.windowBounds)
    // Open SQLite off the UI thread in parallel while the themed Compose window mounts and paints
    database.warmUpAsync()

    application {
        val iconBitmap by produceState<androidx.compose.ui.graphics.ImageBitmap?>(initialValue = null) {
            value = withContext(Dispatchers.IO) { loadAppIconBitmap() }
        }
        val windowState = remember { initialWindowState }
        val settings by preferences.settingsFlow.collectAsState()
        val homeData by repository.homeLibraryFlow.collectAsState(initial = HomeLibraryData())
        val folders by remember { repository.observeFolders() }.collectAsState(initial = emptyList())
        val scanStatus by scanner.scanStatus.collectAsState()
        val torrentStats by torrentEngine.stats.collectAsState()

        var isLoading by remember { mutableStateOf(true) }
        var pendingTorrentInput by remember { mutableStateOf(cliTorrentInput) }
        var isHiddenInTray by remember { mutableStateOf(false) }
        var showActiveDownloadsCloseDialog by remember { mutableStateOf(false) }
        var route by remember {
            mutableStateOf<DesktopRoute>(
                when {
                    cliTorrentInput != null -> DesktopRoute.Downloads
                    cliOpenFiles.size > 1 -> DesktopRoute.Player(files = cliOpenFiles)
                    cliOpenFiles.size == 1 -> DesktopRoute.Player(file = cliOpenFiles.first())
                    cliResumeFp != null -> DesktopRoute.Player(fingerprint = cliResumeFp)
                    !initialSettings.onboardingCompleted -> DesktopRoute.Onboarding
                    else -> DesktopRoute.Home
                }
            )
        }
        val backStack = remember { mutableStateListOf<DesktopRoute>() }

        var isFullscreen by remember { mutableStateOf(false) }
        var isMiniPlayer by remember { mutableStateOf(false) }
        var pendingFullscreenAfterMini by remember { mutableStateOf(false) }
        var savedBoundsBeforeMini by remember { mutableStateOf<Pair<WindowPosition, DpSize>?>(null) }
        var skikoHandles by remember { mutableStateOf<SkikoGlHandles?>(null) }
        var awtWindowRef by remember { mutableStateOf<androidx.compose.ui.awt.ComposeWindow?>(null) }

        // QA snapshot capture hook
        var pendingCaptureFile by remember { mutableStateOf<File?>(null) }
        var captureCompletedCounter by remember { mutableIntStateOf(0) }
        val shutdownInitiated = remember { java.util.concurrent.atomic.AtomicBoolean(false) }
        var isShuttingDown by remember { mutableStateOf(false) }
        var glDisposeTick by remember { mutableIntStateOf(0) }

        fun navigateTo(next: DesktopRoute, pushBack: Boolean = true) {
            if (pushBack && route !is DesktopRoute.Player && route !is DesktopRoute.Onboarding) {
                backStack.add(route)
            }
            route = next
        }

        fun popBack() {
            if (backStack.isNotEmpty()) {
                route = backStack.removeAt(backStack.lastIndex)
            } else {
                route = DesktopRoute.Home
            }
        }

        val playerController = remember {
            MpvPlayerController(
                repository = repository,
                scanner = scanner,
                preferencesRepository = preferences,
                thumbnailGenerator = thumbnails,
                forceSoftwareRender = softwareRenderMode,
                onSleepInhibitChanged = { inhibit -> WindowsIntegration.setSleepInhibited(inhibit) },
                onTaskbarProgressChanged = { pos, dur, playing ->
                    SwingUtilities.invokeLater {
                        WindowsIntegration.updateTaskbarProgress(awtWindowRef, pos, dur, playing)
                    }
                }
            )
        }

        val folderWatcher = remember {
            FolderWatcher(appScope) {
                scanner.scanLibrary(generateThumbnails = true)
            }
        }

        val mediaKeyListener = remember {
            WindowsMediaKeyListener(
                onPlayPause = { if (route is DesktopRoute.Player) playerController.togglePlayPause() },
                onNext = { if (route is DesktopRoute.Player) playerController.playNextEpisode() },
                onPrev = { if (route is DesktopRoute.Player) playerController.playPreviousEpisode() },
                onStop = {
                    if (route is DesktopRoute.Player) {
                        playerController.onLeavePlayer()
                        SwingUtilities.invokeLater { popBack() }
                    }
                }
            )
        }

        fun toggleMiniPlayer() {
            if (isFullscreen) {
                isFullscreen = false
                val w = awtWindowRef
                if (w == null || !WindowsIntegration.setBorderlessFullscreen(w, false, restoreMaximized = false)) {
                    windowState.placement = WindowPlacement.Floating
                }
            }
            if (!isMiniPlayer) {
                savedBoundsBeforeMini = windowState.position to windowState.size
                windowState.placement = WindowPlacement.Floating
                windowState.size = DpSize(480.dp, 270.dp)
                isMiniPlayer = true
            } else {
                isMiniPlayer = false
                savedBoundsBeforeMini?.let { (pos, sz) ->
                    windowState.size = sz
                    windowState.position = pos
                }
            }
        }

        fun toggleFullscreen() {
            if (isMiniPlayer) {
                // Exit mini-player first so Compose restores the decorated window + real bounds before fullscreening
                pendingFullscreenAfterMini = true
                toggleMiniPlayer()
                return
            }
            val next = !isFullscreen
            val w = awtWindowRef
            if (w != null && WindowsIntegration.setBorderlessFullscreen(w, next)) {
                isFullscreen = next
            } else {
                isFullscreen = next
                windowState.placement = if (isFullscreen) WindowPlacement.Fullscreen else WindowPlacement.Floating
            }
        }

        var systemTrayRef by remember { mutableStateOf<KinoSystemTray?>(null) }

        fun shutdownApp(pauseTorrentsFirst: Boolean = false) {
            if (!shutdownInitiated.compareAndSet(false, true)) return
            showActiveDownloadsCloseDialog = false
            isHiddenInTray = false
            systemTrayRef?.hide()
            val w = awtWindowRef
            val bounds = if (w != null && !isMiniPlayer && !isFullscreen) {
                WindowBounds(
                    x = w.x,
                    y = w.y,
                    width = w.width,
                    height = w.height,
                    maximized = windowState.placement == WindowPlacement.Maximized
                )
            } else null
            isShuttingDown = true

            CoroutineScope(Dispatchers.Default).launch {
                runCatching { bounds?.let { preferences.setWindowBounds(it) } }
                runCatching { if (pauseTorrentsFirst) torrentEngine.pauseAll() }
                runCatching { torrentEngine.shutdownBlocking() }
                runCatching { folderWatcher.stop() }
                runCatching { mediaKeyListener.stop() }
                runCatching { ipc.close() }
                runCatching {
                    playerController.shutdownAsync {
                        SwingUtilities.invokeLater {
                            glDisposeTick++
                            awtWindowRef?.repaint()
                        }
                    }
                }
                runCatching { WindowsIntegration.releaseSleepInhibitionBlocking() }
                runCatching { database.close() }
                appScope.cancel()
                SwingUtilities.invokeLater { exitApplication() }
            }
        }

        val systemTray = remember {
            KinoSystemTray(
                onRestore = {
                    SwingUtilities.invokeLater {
                        isHiddenInTray = false
                        systemTrayRef?.hide()
                        awtWindowRef?.let { w ->
                            w.isVisible = true
                            if (w.extendedState and java.awt.Frame.ICONIFIED != 0) w.extendedState = java.awt.Frame.NORMAL
                            w.toFront()
                            w.requestFocus()
                        }
                    }
                },
                onQuit = {
                    SwingUtilities.invokeLater { shutdownApp(pauseTorrentsFirst = true) }
                }
            )
        }
        LaunchedEffect(systemTray) { systemTrayRef = systemTray }

        // Keep Windows Jump List updated with latest Continue Watching items (including clearing when empty)
        LaunchedEffect(homeData.heroContinue, homeData.continueRow) {
            isLoading = false
            val cw = listOfNotNull(homeData.heroContinue) + homeData.continueRow
            if (qaScreenshotsDir == null && !smokeTestMode) {
                WindowsIntegration.updateJumpListAsync(cw)
            }
        }

        // Watch library folders for changes
        LaunchedEffect(settings.libraryFolders, settings.onboardingCompleted) {
            if (settings.onboardingCompleted && qaScreenshotsDir == null && !smokeTestMode) {
                folderWatcher.updateFolders(settings.libraryFolders)
            }
        }

        // Register global media keys ONLY while actively playing so idle Kino never steals keys from other apps
        val playerUiState by playerController.uiState.collectAsState()
        LaunchedEffect(route is DesktopRoute.Player, playerUiState.isPlaying, qaScreenshotsDir, smokeTestMode) {
            if (route is DesktopRoute.Player && playerUiState.isPlaying && qaScreenshotsDir == null && !smokeTestMode) {
                mediaKeyListener.start()
            } else {
                mediaKeyListener.stop()
            }
        }

        // Startup background scan + optional resume last video + single-instance IPC
        LaunchedEffect(Unit) {
            val coldMs = (System.nanoTime() - startNanos) / 1_000_000L
            println("[Kino] Window mounted in ${coldMs}ms (portable=${AppPaths.isPortable}, swRender=$softwareRenderMode, dataDir=${AppPaths.dataDir})")

            if (qaScreenshotsDir == null && !smokeTestMode) {
                torrentEngine.startAsync()
                ipc.startServer(BuildInfo.BUILD_ID) { msg ->
                    SwingUtilities.invokeLater {
                        if (msg == "QUIT_FOR_UPGRADE") {
                            shutdownApp(pauseTorrentsFirst = false)
                            return@invokeLater
                        }
                        if (isHiddenInTray) {
                            isHiddenInTray = false
                            systemTray.hide()
                        }
                        awtWindowRef?.let { w ->
                            w.isVisible = true
                            if (w.extendedState and java.awt.Frame.ICONIFIED != 0) w.extendedState = java.awt.Frame.NORMAL
                            w.toFront()
                            w.requestFocus()
                        }
                        when {
                            msg == "FOCUS" -> Unit
                            msg.startsWith("TORRENT:") -> {
                                val payload = msg.removePrefix("TORRENT:").trim()
                                if (payload.isNotBlank()) {
                                    pendingTorrentInput = payload
                                    backStack.clear()
                                    route = DesktopRoute.Downloads
                                }
                            }
                            msg.startsWith("FILES:") -> {
                                val files = msg.removePrefix("FILES:").split("\t").map { File(it) }.filter { it.isFile }
                                if (files.isNotEmpty()) navigateTo(DesktopRoute.Player(files = files))
                            }
                            msg.startsWith("FILE:") -> {
                                val f = File(msg.removePrefix("FILE:"))
                                if (f.isFile) navigateTo(DesktopRoute.Player(file = f))
                            }
                            msg.startsWith("RESUME:") -> {
                                val fp = msg.removePrefix("RESUME:")
                                navigateTo(DesktopRoute.Player(fingerprint = fp))
                            }
                        }
                    }
                }
            }

            if (settings.onboardingCompleted && qaScreenshotsDir == null && !smokeTestMode) {
                if (cliOpenFiles.isEmpty() && cliResumeFp == null && settings.autoOpenLastVideo) {
                    val last = repository.getMostRecentContinueTarget()
                    if (last != null) navigateTo(DesktopRoute.Player(fingerprint = last.fingerprint))
                }
                appScope.launch {
                    scanner.scanLibrary(generateThumbnails = true)
                    if (settings.autoBackupToDocuments) backupManager.writePeriodicBackupToDocuments()
                    if (settings.tmdbEnabled && settings.tmdbApiKey.isNotBlank()) tmdbFetcher.fetchMissingSeriesMetadata()
                }
            }
        }

        // Trigger playback whenever route switches to Player
        LaunchedEffect(route) {
            val p = route as? DesktopRoute.Player ?: return@LaunchedEffect
            when {
                p.files.isNotEmpty() -> playerController.openFiles(p.files, p.restart)
                p.file != null -> playerController.openFile(p.file, p.restart)
                p.fingerprint != null -> playerController.openByFingerprint(p.fingerprint, p.restart)
            }
        }

        val isDarkNow = when (settings.themeMode) {
            ThemeMode.OLED_DARK -> true
            ThemeMode.LIGHT -> false
            ThemeMode.SYSTEM -> isWindowsSystemDark()
        }

        Window(
            onCloseRequest = {
                if (torrentStats.activeCount > 0 && qaScreenshotsDir == null && !smokeTestMode) {
                    showActiveDownloadsCloseDialog = true
                } else {
                    shutdownApp()
                }
            },
            visible = !isHiddenInTray,
            title = if (route is DesktopRoute.Player) {
                val h = playerController.uiState.value.titleHeader
                if (h.isNotBlank()) "$h — Kino" else "Kino"
            } else "Kino",
            icon = iconBitmap?.let { BitmapPainter(it) },
            state = windowState,
            alwaysOnTop = isMiniPlayer,
            undecorated = isMiniPlayer
        ) {
            LaunchedEffect(window, isDarkNow) {
                awtWindowRef = window
                WindowsIntegration.clearFullscreenStateIfStale(window)
                window.minimumSize = if (isMiniPlayer) Dimension(320, 180) else Dimension(900, 600)
                WindowsIntegration.applyDarkTitleBar(window, isDarkNow)
            }

            LaunchedEffect(window, isMiniPlayer, pendingFullscreenAfterMini) {
                if (!isMiniPlayer && pendingFullscreenAfterMini) {
                    pendingFullscreenAfterMini = false
                    withFrameNanos { }
                    if (WindowsIntegration.setBorderlessFullscreen(window, true)) {
                        isFullscreen = true
                    } else {
                        isFullscreen = true
                        windowState.placement = WindowPlacement.Fullscreen
                    }
                }
            }

            // Extract Skiko OpenGL DirectContext + install drag-and-drop once
            LaunchedEffect(window) {
                withFrameNanos { }
                StartupRenderGuard.markStartupHealthy()
                val launchEpoch = System.getProperty("kino.launch.epochMs")?.toLongOrNull()
                val firstPaintMs = if (launchEpoch != null) {
                    (System.currentTimeMillis() - launchEpoch).coerceAtLeast(0L)
                } else {
                    (System.nanoTime() - startNanos) / 1_000_000L
                }
                println("[Kino] First visible paint in ${firstPaintMs}ms (swRender=$softwareRenderMode, api=${System.getProperty("skiko.renderApi")})")

                if (smokeTestMode) {
                    val mpvLoaded = withContext(Dispatchers.IO) {
                        com.kino.desktop.playback.LibMpvNative.loadOrNull() != null
                    }
                    val dbOk = runCatching { database.getAllSnapshot(); true }.getOrDefault(false)
                    runCatching {
                        File(AppPaths.dataDir, "smoke_ok.txt").writeText(
                            "ok=true\nfirstPaintMs=$firstPaintMs\nswRender=$softwareRenderMode\n" +
                                "renderApi=${System.getProperty("skiko.renderApi")}\nmpvLoaded=$mpvLoaded\n" +
                                "dbOk=$dbOk\nportable=${AppPaths.isPortable}\nappDir=${AppPaths.appInstallDir.absolutePath}\n",
                            Charsets.UTF_8
                        )
                    }
                    shutdownApp()
                    return@LaunchedEffect
                }
                for (attempt in 0 until 40) {
                    val h = SkikoGlBridge.extractHandles(window)
                    if (h != null) {
                        skikoHandles = h
                        break
                    }
                    delay(50)
                }
                WindowsIntegration.installDragAndDrop(window) { dropped ->
                    val droppedTorrents = dropped.filter { it.isFile && it.extension.equals("torrent", ignoreCase = true) }
                    val droppedVideos = dropped.filter { it.isFile && FilenameParser.isVideoFile(it.name) }
                    val droppedSubs = dropped.filter {
                        it.isFile && com.kino.desktop.data.scanner.SubtitleLocator.isSubtitleFile(it.name)
                    }
                    val droppedDirs = dropped.filter { it.isDirectory }
                    if (droppedTorrents.isNotEmpty()) {
                        SwingUtilities.invokeLater {
                            pendingTorrentInput = droppedTorrents.first().absolutePath
                            backStack.clear()
                            route = DesktopRoute.Downloads
                        }
                        return@installDragAndDrop
                    }
                    if (droppedDirs.isNotEmpty()) {
                        appScope.launch {
                            droppedDirs.forEach { preferences.addLibraryFolder(it.absolutePath) }
                            preferences.setOnboardingCompleted(true)
                            scanner.scanLibrary(generateThumbnails = true)
                        }
                    }
                    if (droppedVideos.isNotEmpty()) {
                        SwingUtilities.invokeLater {
                            if (droppedVideos.size > 1) {
                                navigateTo(DesktopRoute.Player(files = droppedVideos))
                            } else {
                                navigateTo(DesktopRoute.Player(file = droppedVideos.first()))
                            }
                        }
                    } else if (droppedSubs.isNotEmpty() && route is DesktopRoute.Player) {
                        SwingUtilities.invokeLater {
                            playerController.addExternalSubtitle(droppedSubs.first())
                        }
                    }
                }
            }

            // Automated QA screenshot harness (used in P4 to capture real app screens at 100/150/200% DPI)
            LaunchedEffect(qaScreenshotsDir, skikoHandles) {
                if (qaScreenshotsDir == null || skikoHandles == null) return@LaunchedEffect
                qaScreenshotsDir.mkdirs()

                suspend fun captureScreen(name: String, settleMs: Long = 700L) {
                    delay(settleMs)
                    val target = File(qaScreenshotsDir, "$name.png")
                    val before = captureCompletedCounter
                    pendingCaptureFile = target
                    repeat(40) {
                        if (captureCompletedCounter > before) return@repeat
                        delay(50)
                    }
                }

                // Wait for library scan + thumbnail generation so Home/Library/Series Detail show real art
                scanner.scanLibrary(generateThumbnails = true)
                delay(900)

                route = DesktopRoute.Home
                captureScreen("desktop-home", 900)

                route = DesktopRoute.Library(LibraryTab.SERIES)
                captureScreen("desktop-library-series", 900)

                val sid = repository.getHomeSnapshot().series.firstOrNull()?.seriesId
                    ?: homeData.series.firstOrNull()?.seriesId
                if (sid != null) {
                    route = DesktopRoute.Series(sid)
                    captureScreen("desktop-series-detail", 900)
                }

                route = DesktopRoute.Downloads
                captureScreen("desktop-downloads", 700)

                route = DesktopRoute.Settings
                captureScreen("desktop-settings", 900)

                val sampleVideo = qaVideoPath?.takeIf { it.isFile }
                    ?: homeData.heroContinue?.fingerprint?.let { repository.getMediaByFingerprint(it)?.filePath?.let { p -> File(p) } }
                if (sampleVideo != null && sampleVideo.isFile) {
                    route = DesktopRoute.Player(file = sampleVideo, restart = true)
                    delay(3200)
                    val st = playerController.uiState.value
                    println("[QA-Player] res=${st.techInfo.resolution} codec=${st.techInfo.videoCodec} audio=${st.techInfo.audioCodec} dec=${st.techInfo.decoderMode} subs=${st.subtitleTracks.size} pos=${st.positionMs}ms")
                    captureScreen("desktop-player-hud", 500)
                }

                shutdownApp()
            }

            KinoTheme(
                themeMode = settings.themeMode,
                dynamicColor = settings.dynamicColor,
                accentPreset = settings.accentPreset
            ) {
                val showRail = route is DesktopRoute.Home || route is DesktopRoute.Library || route is DesktopRoute.Downloads || route is DesktopRoute.Settings || route is DesktopRoute.Series

                Box(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                    Row(modifier = Modifier.fillMaxSize()) {
                        if (showRail) {
                            KinoNavigationRail(
                                currentRoute = route,
                                iconBitmap = iconBitmap,
                                isScanning = scanStatus.isScanning,
                                activeDownloadCount = torrentStats.activeCount,
                                onSelectHome = { backStack.clear(); route = DesktopRoute.Home },
                                onSelectLibrary = { backStack.clear(); route = DesktopRoute.Library() },
                                onSelectDownloads = { backStack.clear(); route = DesktopRoute.Downloads },
                                onSelectSettings = { backStack.clear(); route = DesktopRoute.Settings },
                                onOpenFile = {
                                    val picked = WindowsIntegration.pickFile(
                                        awtWindowRef,
                                        "Open video file",
                                        setOf("mkv", "mp4", "avi", "webm", "mov", "m4v", "ts", "m2ts", "mts", "wmv", "flv", "mpg", "mpeg", "vob", "ogv", "3gp", "rmvb", "divx")
                                    )
                                    if (picked != null) navigateTo(DesktopRoute.Player(file = picked))
                                }
                            )
                            VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        }

                        Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                            Crossfade(
                                targetState = route,
                                animationSpec = tween(if (qaScreenshotsDir != null) 0 else KinoMotion.DEFAULT_MS),
                                label = "desktop_route"
                            ) { active ->
                                when (active) {
                                    is DesktopRoute.Onboarding -> OnboardingScreen(
                                        preferencesRepository = preferences,
                                        onPickFolder = { WindowsIntegration.pickFolder(awtWindowRef) },
                                        onFinished = {
                                            route = DesktopRoute.Home
                                            appScope.launch { scanner.scanLibrary(generateThumbnails = true) }
                                        }
                                    )

                                    is DesktopRoute.Home -> {
                                        LaunchedEffect(Unit) { syncManager.pullIfDueAsync() }
                                        HomeScreen(
                                            data = homeData,
                                            isLoading = isLoading,
                                            scanStatus = scanStatus,
                                            repository = repository,
                                            onTriggerScan = { appScope.launch { scanner.scanLibrary(generateThumbnails = true) } },
                                            onPlayMedia = { fp -> navigateTo(DesktopRoute.Player(fingerprint = fp)) },
                                            onOpenSeries = { sid -> navigateTo(DesktopRoute.Series(sid)) },
                                            onPickImageFile = { WindowsIntegration.pickFile(awtWindowRef, "Choose custom cover", setOf("jpg", "jpeg", "png", "webp")) }
                                        )
                                    }

                                    is DesktopRoute.Library -> LibraryScreen(
                                        data = homeData,
                                        folders = folders,
                                        repository = repository,
                                        onPlayMedia = { fp -> navigateTo(DesktopRoute.Player(fingerprint = fp)) },
                                        onOpenSeries = { sid -> navigateTo(DesktopRoute.Series(sid)) },
                                        onPickImageFile = { WindowsIntegration.pickFile(awtWindowRef, "Choose custom cover", setOf("jpg", "jpeg", "png", "webp")) },
                                        initialTab = active.initialTab
                                    )

                                    is DesktopRoute.Series -> SeriesDetailScreen(
                                        seriesId = active.seriesId,
                                        repository = repository,
                                        onBack = { popBack() },
                                        onPlayEpisode = { fp, restart -> navigateTo(DesktopRoute.Player(fingerprint = fp, restart = restart)) },
                                        onPickImageFile = { WindowsIntegration.pickFile(awtWindowRef, "Choose custom cover", setOf("jpg", "jpeg", "png", "webp")) }
                                    )

                                    is DesktopRoute.Downloads -> DownloadsScreen(
                                        engine = torrentEngine,
                                        incomingTorrentInput = pendingTorrentInput,
                                        onIncomingConsumed = { pendingTorrentInput = null },
                                        onPickTorrentFile = {
                                            WindowsIntegration.pickFile(awtWindowRef, "Choose .torrent file", setOf("torrent"))
                                        },
                                        onPickDestinationFolder = {
                                            WindowsIntegration.pickFolder(awtWindowRef, "Choose download destination")
                                        },
                                        onWatchFile = { file ->
                                            navigateTo(DesktopRoute.Player(file = file))
                                        }
                                    )

                                    is DesktopRoute.Settings -> SettingsScreen(
                                        preferencesRepository = preferences,
                                        repository = repository,
                                        backupManager = backupManager,
                                        tmdbFetcher = tmdbFetcher,
                                        syncManager = syncManager,
                                        onRescanNow = { appScope.launch { scanner.scanLibrary(generateThumbnails = true) } },
                                        onPlayFromHistory = { fp -> navigateTo(DesktopRoute.Player(fingerprint = fp)) },
                                        onPickFolder = { WindowsIntegration.pickFolder(awtWindowRef) },
                                        onPickExportFile = { WindowsIntegration.pickSaveFile(awtWindowRef, "Export progress backup", "kino-progress-backup.json") },
                                        onPickImportFile = { WindowsIntegration.pickFile(awtWindowRef, "Import progress backup", setOf("json")) }
                                    )

                                    is DesktopRoute.Player -> PlayerScreen(
                                        controller = playerController,
                                        skikoHandles = skikoHandles,
                                        isFullscreen = isFullscreen,
                                        isMiniPlayer = isMiniPlayer,
                                        onToggleFullscreen = { toggleFullscreen() },
                                        onToggleMiniPlayer = { toggleMiniPlayer() },
                                        onPickSubtitleFile = { WindowsIntegration.pickFile(awtWindowRef, "Add subtitle file", setOf("srt", "vtt", "ass", "ssa")) },
                                        onBack = {
                                            if (isMiniPlayer) toggleMiniPlayer()
                                            if (isFullscreen) toggleFullscreen()
                                            popBack()
                                        }
                                    )
                                }
                            }
                        }
                    }

                    if (showActiveDownloadsCloseDialog) {
                        AlertDialog(
                            onDismissRequest = { showActiveDownloadsCloseDialog = false },
                            containerColor = MaterialTheme.colorScheme.surface,
                            title = { Text("Active downloads running") },
                            text = {
                                Text(
                                    "${torrentStats.activeCount} download(s) are currently active. Keep Kino running in the Windows system tray, or pause downloads and quit?",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            },
                            confirmButton = {
                                Button(
                                    onClick = {
                                        showActiveDownloadsCloseDialog = false
                                        if (systemTray.show("Kino — ${torrentStats.activeCount} active download(s)")) {
                                            isHiddenInTray = true
                                        } else {
                                            shutdownApp(pauseTorrentsFirst = true)
                                        }
                                    },
                                    shape = RoundedCornerShape(10.dp)
                                ) { Text("Keep in tray") }
                            },
                            dismissButton = {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    TextButton(onClick = { showActiveDownloadsCloseDialog = false }) { Text("Cancel") }
                                    OutlinedButton(
                                        onClick = { shutdownApp(pauseTorrentsFirst = true) },
                                        shape = RoundedCornerShape(10.dp)
                                    ) { Text("Pause & quit") }
                                }
                            }
                        )
                    }

                    // Dedicated GL-thread teardown pass when closing from any route
                    val closingRenderer = playerController.videoRenderer
                    if (isShuttingDown && closingRenderer != null && !closingRenderer.isDisposed) {
                        val disposeTick = glDisposeTick
                        Canvas(modifier = Modifier.size(1.dp)) {
                            @Suppress("UNUSED_EXPRESSION")
                            disposeTick
                            drawIntoCanvas {
                                closingRenderer.disposeOnRenderThread()
                            }
                        }
                    }

                    // Skia Surface snapshot capture overlay (only active during --qa-screenshots)
                    val captureTarget = pendingCaptureFile
                    val handles = skikoHandles
                    if (captureTarget != null && handles != null) {
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            drawIntoCanvas {
                                handles.directContext?.flush()
                                val surf = SkikoGlBridge.extractSurface(handles.contextHandler)
                                if (surf != null) {
                                    val bmp = Bitmap()
                                    bmp.allocN32Pixels(surf.width, surf.height)
                                    if (surf.readPixels(bmp, 0, 0)) {
                                        val cpuImg = SkiaImage.makeFromBitmap(bmp)
                                        val bytes = cpuImg.encodeToData(EncodedImageFormat.PNG)?.bytes
                                        cpuImg.close()
                                        if (bytes != null) {
                                            captureTarget.writeBytes(bytes)
                                            println("[QA] Captured ${captureTarget.name} (${surf.width}x${surf.height}, ${bytes.size} bytes)")
                                        }
                                    }
                                    bmp.close()
                                }
                                pendingCaptureFile = null
                                captureCompletedCounter++
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun KinoNavigationRail(
    currentRoute: DesktopRoute,
    iconBitmap: androidx.compose.ui.graphics.ImageBitmap?,
    isScanning: Boolean,
    activeDownloadCount: Int,
    onSelectHome: () -> Unit,
    onSelectLibrary: () -> Unit,
    onSelectDownloads: () -> Unit,
    onSelectSettings: () -> Unit,
    onOpenFile: () -> Unit
) {
    NavigationRail(
        containerColor = MaterialTheme.colorScheme.surface,
        header = {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.padding(top = 12.dp, bottom = 14.dp)
            ) {
                if (iconBitmap != null) {
                    Image(
                        bitmap = iconBitmap,
                        contentDescription = "Kino",
                        modifier = Modifier.size(42.dp).clip(RoundedCornerShape(10.dp))
                    )
                }
                Text("Kino", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurface)
            }
        },
        modifier = Modifier.width(86.dp).fillMaxHeight()
    ) {
        KinoNavItem(
            selected = currentRoute is DesktopRoute.Home,
            onClick = onSelectHome,
            icon = Icons.Rounded.Home,
            label = "Home"
        )
        KinoNavItem(
            selected = currentRoute is DesktopRoute.Library || currentRoute is DesktopRoute.Series,
            onClick = onSelectLibrary,
            icon = Icons.Rounded.VideoLibrary,
            label = "Library"
        )
        KinoNavItem(
            selected = currentRoute is DesktopRoute.Downloads,
            onClick = onSelectDownloads,
            icon = Icons.Rounded.Download,
            label = "Downloads",
            badgeCount = activeDownloadCount
        )
        KinoNavItem(
            selected = currentRoute is DesktopRoute.Settings,
            onClick = onSelectSettings,
            icon = Icons.Rounded.Settings,
            label = "Settings"
        )
        Spacer(Modifier.weight(1f))
        if (isScanning) {
            CircularProgressIndicator(modifier = Modifier.size(20.dp).padding(bottom = 8.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.primary)
        }
        IconButton(onClick = onOpenFile, modifier = Modifier.padding(bottom = 14.dp)) {
            Icon(Icons.Rounded.FolderOpen, contentDescription = "Open video file…", tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun KinoNavItem(
    selected: Boolean,
    onClick: () -> Unit,
    icon: ImageVector,
    label: String,
    badgeCount: Int = 0
) {
    val pillShape = RoundedCornerShape(14.dp)
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier
            .padding(horizontal = 8.dp, vertical = 4.dp)
            .fillMaxWidth()
            .clip(pillShape)
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .width(56.dp)
                .height(34.dp)
                .then(
                    if (selected) {
                        Modifier
                            .shadow(10.dp, pillShape, ambientColor = KinoRedGlow, spotColor = KinoRedGlow)
                            .clip(pillShape)
                            .background(KinoNavPillBg)
                            .border(1.dp, KinoNavPillBorder, pillShape)
                    } else {
                        Modifier.clip(pillShape)
                    }
                )
        ) {
            if (badgeCount > 0) {
                BadgedBox(badge = { Badge(containerColor = MaterialTheme.colorScheme.primary) { Text("$badgeCount", color = Color.White) } }) {
                    Icon(
                        imageVector = icon,
                        contentDescription = label,
                        tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                Icon(
                    imageVector = icon,
                    contentDescription = label,
                    tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1
        )
    }
}
