package com.kino.desktop.data.preferences

import com.kino.desktop.data.local.AppPaths
import com.kino.desktop.data.sync.SyncSettings
import com.kino.desktop.data.torrent.TorrentSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
enum class ThemeMode { OLED_DARK, LIGHT, SYSTEM }

@Serializable
enum class AccentPreset(val label: String, val darkHex: Long, val lightHex: Long, val containerDarkHex: Long, val highlightHex: Long) {
    CRIMSON("Cinema Red", 0xFFE50914, 0xFFB20710, 0xFF3A080C, 0xFFFFFFFF),
    GOLD("Warm Gold", 0xFFF4B844, 0xFFC88A12, 0xFF2B200B, 0xFFFFDA85),
    OCEAN("Ocean Blue", 0xFF3B82F6, 0xFF1D4ED8, 0xFF0E1D38, 0xFF8AB4FF),
    EMERALD("Emerald", 0xFF10B981, 0xFF059669, 0xFF0B291F, 0xFF6EE7B7),
    VIOLET("Violet", 0xFF8B5CF6, 0xFF6D28D9, 0xFF1F1336, 0xFFC4B5FD)
}

@Serializable
data class SubtitleStyleSettings(
    val fontSizeSp: Float = 20f,
    val textColorArgb: Int = 0xFFFFFFFF.toInt(),
    val outlineColorArgb: Int = 0xFF000000.toInt(),
    val outlineWidthDp: Float = 2.0f,
    val shadowEnabled: Boolean = true,
    val backgroundColorArgb: Int = 0x00000000,
    val bold: Boolean = false,
    val bottomPaddingFraction: Float = 0.08f,
    val useOriginalAssStyling: Boolean = true
)

@Serializable
data class GestureSettings(
    val doubleTapSeek: Boolean = true,
    val brightnessSwipe: Boolean = true,
    val volumeSwipe: Boolean = true,
    val horizontalScrub: Boolean = true,
    val holdFor2xSpeed: Boolean = true,
    val pinchToZoom: Boolean = true
)

@Serializable
data class WindowBounds(
    val x: Int = -1,
    val y: Int = -1,
    val width: Int = 1360,
    val height: Int = 840,
    val maximized: Boolean = false
)

@Serializable
data class UserSettings(
    val onboardingCompleted: Boolean = false,
    val libraryFolders: Set<String> = AppPaths.defaultLibraryFolders(),
    val resumeRewindSeconds: Int = 3,
    val watchedThresholdPercent: Int = 95,
    val autoPlayNext: Boolean = true,
    val autoOpenLastVideo: Boolean = false,
    val autoEnterMiniOnMinimize: Boolean = false,
    val preferredAudioLanguage: String = "",
    val preferredSubtitleLanguage: String = "en",
    val subtitleStyle: SubtitleStyleSettings = SubtitleStyleSettings(),
    val gestures: GestureSettings = GestureSettings(),
    val themeMode: ThemeMode = ThemeMode.OLED_DARK,
    val dynamicColor: Boolean = false,
    val accentPreset: AccentPreset = AccentPreset.CRIMSON,
    val tmdbEnabled: Boolean = false,
    val tmdbApiKey: String = "",
    val autoBackupToDocuments: Boolean = false,
    val thumbnailCacheVersion: Int = 1,
    val windowBounds: WindowBounds = WindowBounds(),
    val torrent: TorrentSettings = TorrentSettings(),
    val sync: SyncSettings = SyncSettings()
)

class UserPreferencesRepository(
    private val file: File = AppPaths.settingsFile,
    private val json: Json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
        encodeDefaults = true
    }
) {
    private val mutex = Mutex()
    private val _settings = MutableStateFlow(loadInitial())
    val settingsFlow: StateFlow<UserSettings> = _settings.asStateFlow()

    private fun loadInitial(): UserSettings {
        if (!file.isFile) return UserSettings()
        return runCatching {
            val raw = file.readText(Charsets.UTF_8).removePrefix("\uFEFF")
            json.decodeFromString<UserSettings>(raw)
        }.getOrDefault(UserSettings())
    }

    private suspend fun update(transform: (UserSettings) -> UserSettings) {
        mutex.withLock {
            val updated = transform(_settings.value)
            _settings.value = updated
            withContext(Dispatchers.IO) {
                runCatching {
                    file.parentFile?.mkdirs()
                    val tmp = File(file.parentFile, "${file.name}.tmp")
                    tmp.writeText(json.encodeToString(updated), Charsets.UTF_8)
                    if (!tmp.renameTo(file)) {
                        tmp.copyTo(file, overwrite = true)
                        tmp.delete()
                    }
                }
            }
        }
    }

    fun current(): UserSettings = _settings.value

    suspend fun setOnboardingCompleted(completed: Boolean) = update { it.copy(onboardingCompleted = completed) }
    suspend fun setLibraryFolders(folders: Set<String>) = update { it.copy(libraryFolders = folders) }
    suspend fun addLibraryFolder(path: String) = update { it.copy(libraryFolders = it.libraryFolders + path) }
    suspend fun removeLibraryFolder(path: String) = update { it.copy(libraryFolders = it.libraryFolders - path) }
    suspend fun setResumeRewindSeconds(seconds: Int) = update { it.copy(resumeRewindSeconds = seconds.coerceIn(0, 30)) }
    suspend fun setWatchedThresholdPercent(percent: Int) = update { it.copy(watchedThresholdPercent = percent.coerceIn(75, 99)) }
    suspend fun setAutoPlayNext(enabled: Boolean) = update { it.copy(autoPlayNext = enabled) }
    suspend fun setAutoOpenLastVideo(enabled: Boolean) = update { it.copy(autoOpenLastVideo = enabled) }
    suspend fun setAutoEnterMiniOnMinimize(enabled: Boolean) = update { it.copy(autoEnterMiniOnMinimize = enabled) }
    suspend fun setPreferredAudioLanguage(lang: String) = update { it.copy(preferredAudioLanguage = lang.trim()) }
    suspend fun setPreferredSubtitleLanguage(lang: String) = update { it.copy(preferredSubtitleLanguage = lang.trim()) }

    suspend fun updateSubtitleStyle(transform: (SubtitleStyleSettings) -> SubtitleStyleSettings) = update { s ->
        val u = transform(s.subtitleStyle)
        s.copy(
            subtitleStyle = u.copy(
                fontSizeSp = u.fontSizeSp.coerceIn(12f, 42f),
                outlineWidthDp = u.outlineWidthDp.coerceIn(0f, 6f),
                bottomPaddingFraction = u.bottomPaddingFraction.coerceIn(0.02f, 0.35f)
            )
        )
    }

    suspend fun updateGestures(transform: (GestureSettings) -> GestureSettings) = update { s ->
        s.copy(gestures = transform(s.gestures))
    }

    suspend fun setThemeMode(mode: ThemeMode) = update { it.copy(themeMode = mode) }
    suspend fun setDynamicColor(enabled: Boolean) = update { it.copy(dynamicColor = enabled) }
    suspend fun setAccentPreset(preset: AccentPreset) = update { it.copy(accentPreset = preset) }
    suspend fun setTmdbConfig(enabled: Boolean, apiKey: String) = update {
        it.copy(tmdbEnabled = enabled, tmdbApiKey = apiKey.trim())
    }
    suspend fun setAutoBackupToDocuments(enabled: Boolean) = update { it.copy(autoBackupToDocuments = enabled) }
    suspend fun getThumbnailCacheVersion(): Int = _settings.value.thumbnailCacheVersion
    suspend fun setThumbnailCacheVersion(version: Int) = update { it.copy(thumbnailCacheVersion = version) }
    suspend fun setWindowBounds(bounds: WindowBounds) = update { it.copy(windowBounds = bounds) }

    suspend fun updateTorrentSettings(transform: (TorrentSettings) -> TorrentSettings) = update { s ->
        val t = transform(s.torrent)
        s.copy(
            torrent = t.copy(
                downloadLimitKbps = t.downloadLimitKbps.coerceAtLeast(0),
                uploadLimitKbps = t.uploadLimitKbps.coerceAtLeast(0),
                maxActiveDownloads = t.maxActiveDownloads.coerceIn(1, 20),
                stopSeedRatio = t.stopSeedRatio.coerceIn(0f, 50f),
                listenPort = t.listenPort.coerceIn(1024, 65535)
            )
        )
    }

    suspend fun updateSyncSettings(transform: (SyncSettings) -> SyncSettings) = update { s ->
        val next = transform(s.sync)
        s.copy(
            sync = next.copy(
                serverUrl = next.serverUrl.trim(),
                deviceName = next.deviceName.trim(),
                authToken = next.authToken.trim(),
                lastSyncAtMs = next.lastSyncAtMs.coerceAtLeast(0L),
                lastServerCursorMs = next.lastServerCursorMs.coerceAtLeast(0L)
            )
        )
    }
}
