package com.vela.player

import android.app.PictureInPictureParams
import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.lifecycleScope
import com.vela.player.data.preferences.UserPreferencesRepository
import com.vela.player.data.repository.LibraryRepository
import com.vela.player.data.scanner.LibraryScanWorker
import com.vela.player.data.scanner.MediaStoreScanObserver
import com.vela.player.data.scanner.PeriodicBackupWorker
import com.vela.player.data.sync.KinoSyncManager
import com.vela.player.data.torrent.TorrentForegroundService
import com.vela.player.playback.DynamicShortcutUpdater
import com.vela.player.playback.VelaPlayerManager
import com.vela.player.ui.navigation.DeepLinkRequest
import com.vela.player.ui.navigation.VelaApp
import com.vela.player.widget.ACTION_RESUME_WIDGET
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject
    lateinit var preferencesRepository: UserPreferencesRepository

    @Inject
    lateinit var libraryRepository: LibraryRepository

    @Inject
    lateinit var playerManager: VelaPlayerManager

    @Inject
    lateinit var syncManager: KinoSyncManager

    private var pendingDeepLink by mutableStateOf<DeepLinkRequest?>(null)
    private var isInPipMode by mutableStateOf(false)
    private var isPlayerScreenVisible: Boolean = false
    private var mediaStoreObserver: MediaStoreScanObserver? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )

        if (savedInstanceState == null) handleIncomingIntent(intent)
        lifecycleScope.launch {
            playerManager.playing.collect { updateAutoPipParams(isPlayerScreenVisible) }
        }

        // Start observer for automatic new download detection + schedule background jobs off main thread
        mediaStoreObserver = MediaStoreScanObserver(applicationContext).also { it.register() }
        lifecycleScope.launch {
            val settings = preferencesRepository.settingsFlow.first()
            if (settings.onboardingCompleted) {
                // Optional setting (off by default): open straight into last video on launch
                if (savedInstanceState == null && intent.action == Intent.ACTION_MAIN && settings.autoOpenLastVideo) {
                    val last = libraryRepository.getMostRecentContinueTarget()
                    if (last != null) {
                        pendingDeepLink = DeepLinkRequest.ResumeFingerprint(last.fingerprint)
                    }
                }
                withContext(Dispatchers.IO) {
                    LibraryScanWorker.enqueueImmediateScan(applicationContext)
                    LibraryScanWorker.schedulePeriodicScan(applicationContext)
                    PeriodicBackupWorker.schedule(applicationContext)
                }
                syncManager.pullIfDueAsync(minIntervalMs = 0L)
            }
        }

        setContent {
            VelaApp(
                preferencesRepository = preferencesRepository,
                pendingDeepLink = pendingDeepLink,
                onDeepLinkConsumed = { pendingDeepLink = null },
                isInPipMode = isInPipMode,
                onPlayerVisibilityChanged = { visible ->
                    isPlayerScreenVisible = visible
                    updateAutoPipParams(visible)
                },
                onRequestPip = { tryEnterPipMode() }
            )
        }
    }

    override fun onResume() {
        super.onResume()
        syncManager.pullIfDueAsync()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        when (intent.action) {
            TorrentForegroundService.ACTION_OPEN_DOWNLOADS -> {
                pendingDeepLink = DeepLinkRequest.OpenDownloadsTab
            }
            Intent.ACTION_VIEW -> {
                val dataUri = intent.data ?: return
                val scheme = dataUri.scheme?.lowercase()
                val mime = intent.type?.lowercase()
                val pathLower = dataUri.toString().lowercase()
                when {
                    scheme == "magnet" -> {
                        pendingDeepLink = DeepLinkRequest.OpenTorrent(dataUri.toString())
                    }
                    mime == "application/x-bittorrent" || pathLower.endsWith(".torrent") -> {
                        if (intent.flags and Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION != 0) {
                            runCatching { contentResolver.takePersistableUriPermission(dataUri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                        }
                        pendingDeepLink = DeepLinkRequest.OpenTorrent(dataUri.toString())
                    }
                    scheme in setOf("content", "file") -> {
                        if (intent.flags and Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION != 0) {
                            runCatching { contentResolver.takePersistableUriPermission(dataUri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                        }
                        pendingDeepLink = DeepLinkRequest.OpenExternalUri(dataUri)
                    }
                }
            }
            DynamicShortcutUpdater.ACTION_RESUME_SHORTCUT,
            ACTION_RESUME_WIDGET -> {
                // A pinned shortcut or widget can outlive its cached episode.
                lifecycleScope.launch {
                    playerManager.awaitProgress()
                    val hero = libraryRepository.getMostRecentContinueTarget()
                    if (hero != null) pendingDeepLink = DeepLinkRequest.ResumeFingerprint(hero.fingerprint)
                }
            }
        }
    }

    private fun currentPipAspectRatio(): Rational {
        val videoSize = playerManager.exoPlayer.videoSize
        return if (videoSize.width > 0 && videoSize.height > 0) {
            val r = (videoSize.width.toFloat() * videoSize.pixelWidthHeightRatio) / videoSize.height.toFloat()
            if (r in 0.42f..2.38f) Rational(videoSize.width, videoSize.height) else Rational(16, 9)
        } else {
            Rational(16, 9)
        }
    }

    private fun updateAutoPipParams(enabled: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            lifecycleScope.launch {
                val settings = preferencesRepository.settingsFlow.first()
                val shouldAuto = enabled && settings.autoEnterPipOnHome && playerManager.playing.value
                runCatching {
                    val builder = PictureInPictureParams.Builder()
                        .setAspectRatio(currentPipAspectRatio())
                        .setAutoEnterEnabled(shouldAuto)
                    val w = window.decorView.width
                    val h = window.decorView.height
                    if (w > 0 && h > 0) {
                        builder.setSourceRectHint(android.graphics.Rect(0, 0, w, h))
                    }
                    setPictureInPictureParams(builder.build())
                }
            }
        }
    }

    private fun tryEnterPipMode() {
        runCatching {
            val params = PictureInPictureParams.Builder()
                .setAspectRatio(currentPipAspectRatio())
                .build()
            enterPictureInPictureMode(params)
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S && isPlayerScreenVisible && playerManager.playing.value) {
            lifecycleScope.launch {
                val settings = preferencesRepository.settingsFlow.first()
                if (settings.autoEnterPipOnHome) {
                    tryEnterPipMode()
                }
            }
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        isInPipMode = isInPictureInPictureMode
    }

    override fun onPause() {
        playerManager.persistProgressAsync()
        super.onPause()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        playerManager.persistProgressAsync()
    }

    override fun onStop() {
        super.onStop()
        if (isPlayerScreenVisible) {
            playerManager.persistProgressAsync(recordHistory = false)
        }
    }

    override fun onDestroy() {
        mediaStoreObserver?.unregister()
        mediaStoreObserver = null
        super.onDestroy()
    }
}
