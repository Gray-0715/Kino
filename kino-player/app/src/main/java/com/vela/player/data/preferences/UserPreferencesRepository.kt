package com.vela.player.data.preferences

import android.content.Context
import android.os.Environment
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.vela.player.data.sync.SyncSettings
import com.vela.player.data.sync.defaultAndroidDeviceName
import com.vela.player.data.torrent.TorrentSettings
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

private val Context.velaDataStore: DataStore<Preferences> by preferencesDataStore(name = "vela_settings")

enum class ThemeMode { OLED_DARK, LIGHT, SYSTEM }

data class SubtitleStyleSettings(
    val fontSizeSp: Float = 20f,
    val textColorArgb: Int = 0xFFFFFFFF.toInt(),
    val outlineColorArgb: Int = 0xFF000000.toInt(),
    val outlineWidthDp: Float = 2.0f,
    val shadowEnabled: Boolean = true,
    val backgroundColorArgb: Int = 0x00000000, // Transparent by default (white text + soft outline looks great on any scene)
    val bold: Boolean = false,
    val bottomPaddingFraction: Float = 0.08f, // 0.03 .. 0.30
    val useOriginalAssStyling: Boolean = true
)

data class GestureSettings(
    val doubleTapSeek: Boolean = true,
    val brightnessSwipe: Boolean = true,
    val volumeSwipe: Boolean = true,
    val horizontalScrub: Boolean = true,
    val holdFor2xSpeed: Boolean = true,
    val pinchToZoom: Boolean = true
)

data class UserSettings(
    val onboardingCompleted: Boolean = false,
    val libraryFolders: Set<String> = defaultLibraryFolders(),
    val safFolderUris: Set<String> = emptySet(),
    val resumeRewindSeconds: Int = 3,
    val watchedThresholdPercent: Int = 95,
    val autoPlayNext: Boolean = true,
    val autoOpenLastVideo: Boolean = false,
    val autoEnterPipOnHome: Boolean = true,
    val preferredAudioLanguage: String = "",      // e.g. "ja", "en", "" (default)
    val preferredSubtitleLanguage: String = "en", // e.g. "en", "ms", "off"
    val subtitleStyle: SubtitleStyleSettings = SubtitleStyleSettings(),
    val gestures: GestureSettings = GestureSettings(),
    val themeMode: ThemeMode = ThemeMode.OLED_DARK,
    val dynamicColor: Boolean = false,
    val tmdbEnabled: Boolean = false,
    val tmdbApiKey: String = "",
    val autoBackupToDocuments: Boolean = false,
    val torrent: TorrentSettings = TorrentSettings(),
    val sync: SyncSettings = SyncSettings()
)

fun defaultLibraryFolders(): Set<String> {
    val root = Environment.getExternalStorageDirectory()
    val download = File(root, Environment.DIRECTORY_DOWNLOADS).absolutePath
    val movies = File(root, Environment.DIRECTORY_MOVIES).absolutePath
    return setOf(download, movies)
}

@Singleton
class UserPreferencesRepository @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private object Keys {
        val ONBOARDING_COMPLETED = booleanPreferencesKey("onboarding_completed")
        val LIBRARY_FOLDERS = stringSetPreferencesKey("library_folders")
        val SAF_FOLDER_URIS = stringSetPreferencesKey("saf_folder_uris")
        val RESUME_REWIND_SECONDS = intPreferencesKey("resume_rewind_seconds")
        val WATCHED_THRESHOLD_PERCENT = intPreferencesKey("watched_threshold_percent")
        val AUTO_PLAY_NEXT = booleanPreferencesKey("auto_play_next")
        val AUTO_OPEN_LAST_VIDEO = booleanPreferencesKey("auto_open_last_video")
        val AUTO_ENTER_PIP_ON_HOME = booleanPreferencesKey("auto_enter_pip_on_home")
        val PREFERRED_AUDIO_LANG = stringPreferencesKey("preferred_audio_lang")
        val PREFERRED_SUB_LANG = stringPreferencesKey("preferred_sub_lang")

        // Subtitle styling
        val SUB_FONT_SIZE_SP = intPreferencesKey("sub_font_size_sp")
        val SUB_TEXT_COLOR = intPreferencesKey("sub_text_color")
        val SUB_OUTLINE_COLOR = intPreferencesKey("sub_outline_color")
        val SUB_OUTLINE_WIDTH_TENTHS = intPreferencesKey("sub_outline_width_tenths")
        val SUB_SHADOW = booleanPreferencesKey("sub_shadow")
        val SUB_BG_COLOR = intPreferencesKey("sub_bg_color")
        val SUB_BOLD = booleanPreferencesKey("sub_bold")
        val SUB_BOTTOM_PADDING_PCT = intPreferencesKey("sub_bottom_padding_pct")
        val SUB_USE_ASS_STYLING = booleanPreferencesKey("sub_use_ass_styling")

        // Gestures
        val GESTURE_DOUBLE_TAP = booleanPreferencesKey("gesture_double_tap")
        val GESTURE_BRIGHTNESS = booleanPreferencesKey("gesture_brightness")
        val GESTURE_VOLUME = booleanPreferencesKey("gesture_volume")
        val GESTURE_SCRUB = booleanPreferencesKey("gesture_scrub")
        val GESTURE_HOLD_2X = booleanPreferencesKey("gesture_hold_2x")
        val GESTURE_PINCH = booleanPreferencesKey("gesture_pinch")

        // Theme & Extras
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val DYNAMIC_COLOR = booleanPreferencesKey("dynamic_color")
        val TMDB_ENABLED = booleanPreferencesKey("tmdb_enabled")
        val TMDB_API_KEY = stringPreferencesKey("tmdb_api_key")
        val AUTO_BACKUP_DOCS = booleanPreferencesKey("auto_backup_docs")
        val THUMBNAIL_CACHE_VERSION = intPreferencesKey("thumbnail_cache_version")

        // Torrent settings
        val TORRENT_SAVE_FOLDER = stringPreferencesKey("torrent_save_folder")
        val TORRENT_AUTO_SORT = booleanPreferencesKey("torrent_auto_sort")
        val TORRENT_DL_LIMIT_KBPS = intPreferencesKey("torrent_dl_limit_kbps")
        val TORRENT_UL_LIMIT_KBPS = intPreferencesKey("torrent_ul_limit_kbps")
        val TORRENT_MAX_ACTIVE = intPreferencesKey("torrent_max_active")
        val TORRENT_STOP_RATIO_HUNDREDTHS = intPreferencesKey("torrent_stop_ratio_hundredths")
        val TORRENT_WIFI_ONLY = booleanPreferencesKey("torrent_wifi_only")
        val TORRENT_LISTEN_PORT = intPreferencesKey("torrent_listen_port")

        // Cross-device sync settings (OFF by default)
        val SYNC_ENABLED = booleanPreferencesKey("sync_enabled")
        val SYNC_SERVER_URL = stringPreferencesKey("sync_server_url")
        val SYNC_DEVICE_NAME = stringPreferencesKey("sync_device_name")
        val SYNC_AUTH_TOKEN = stringPreferencesKey("sync_auth_token")
        val SYNC_LAST_AT_MS = longPreferencesKey("sync_last_at_ms")
        val SYNC_LAST_CURSOR_MS = longPreferencesKey("sync_last_cursor_ms")
        val SYNC_LAST_STATUS = stringPreferencesKey("sync_last_status")
    }

    val settingsFlow: Flow<UserSettings> = context.velaDataStore.data.map { prefs ->
        UserSettings(
            onboardingCompleted = prefs[Keys.ONBOARDING_COMPLETED] ?: false,
            libraryFolders = prefs[Keys.LIBRARY_FOLDERS] ?: defaultLibraryFolders(),
            safFolderUris = prefs[Keys.SAF_FOLDER_URIS] ?: emptySet(),
            resumeRewindSeconds = prefs[Keys.RESUME_REWIND_SECONDS] ?: 3,
            watchedThresholdPercent = prefs[Keys.WATCHED_THRESHOLD_PERCENT] ?: 95,
            autoPlayNext = prefs[Keys.AUTO_PLAY_NEXT] ?: true,
            autoOpenLastVideo = prefs[Keys.AUTO_OPEN_LAST_VIDEO] ?: false,
            autoEnterPipOnHome = prefs[Keys.AUTO_ENTER_PIP_ON_HOME] ?: true,
            preferredAudioLanguage = prefs[Keys.PREFERRED_AUDIO_LANG] ?: "",
            preferredSubtitleLanguage = prefs[Keys.PREFERRED_SUB_LANG] ?: "en",
            subtitleStyle = SubtitleStyleSettings(
                fontSizeSp = (prefs[Keys.SUB_FONT_SIZE_SP] ?: 20).toFloat(),
                textColorArgb = prefs[Keys.SUB_TEXT_COLOR] ?: 0xFFFFFFFF.toInt(),
                outlineColorArgb = prefs[Keys.SUB_OUTLINE_COLOR] ?: 0xFF000000.toInt(),
                outlineWidthDp = (prefs[Keys.SUB_OUTLINE_WIDTH_TENTHS] ?: 20) / 10f,
                shadowEnabled = prefs[Keys.SUB_SHADOW] ?: true,
                backgroundColorArgb = prefs[Keys.SUB_BG_COLOR] ?: 0x00000000,
                bold = prefs[Keys.SUB_BOLD] ?: false,
                bottomPaddingFraction = (prefs[Keys.SUB_BOTTOM_PADDING_PCT] ?: 8) / 100f,
                useOriginalAssStyling = prefs[Keys.SUB_USE_ASS_STYLING] ?: true
            ),
            gestures = GestureSettings(
                doubleTapSeek = prefs[Keys.GESTURE_DOUBLE_TAP] ?: true,
                brightnessSwipe = prefs[Keys.GESTURE_BRIGHTNESS] ?: true,
                volumeSwipe = prefs[Keys.GESTURE_VOLUME] ?: true,
                horizontalScrub = prefs[Keys.GESTURE_SCRUB] ?: true,
                holdFor2xSpeed = prefs[Keys.GESTURE_HOLD_2X] ?: true,
                pinchToZoom = prefs[Keys.GESTURE_PINCH] ?: true
            ),
            themeMode = prefs[Keys.THEME_MODE]?.let { runCatching { ThemeMode.valueOf(it) }.getOrNull() }
                ?: ThemeMode.OLED_DARK,
            dynamicColor = prefs[Keys.DYNAMIC_COLOR] ?: false,
            tmdbEnabled = prefs[Keys.TMDB_ENABLED] ?: false,
            tmdbApiKey = prefs[Keys.TMDB_API_KEY] ?: "",
            autoBackupToDocuments = prefs[Keys.AUTO_BACKUP_DOCS] ?: false,
            torrent = TorrentSettings(
                saveFolder = prefs[Keys.TORRENT_SAVE_FOLDER] ?: "",
                autoSortOnComplete = prefs[Keys.TORRENT_AUTO_SORT] ?: true,
                downloadLimitKbps = prefs[Keys.TORRENT_DL_LIMIT_KBPS] ?: 0,
                uploadLimitKbps = prefs[Keys.TORRENT_UL_LIMIT_KBPS] ?: 0,
                maxActiveDownloads = prefs[Keys.TORRENT_MAX_ACTIVE] ?: 4,
                stopSeedRatio = (prefs[Keys.TORRENT_STOP_RATIO_HUNDREDTHS] ?: 100) / 100f,
                wifiOnly = prefs[Keys.TORRENT_WIFI_ONLY] ?: true,
                listenPort = prefs[Keys.TORRENT_LISTEN_PORT] ?: 51413
            ),
            sync = SyncSettings(
                enabled = prefs[Keys.SYNC_ENABLED] ?: false,
                serverUrl = prefs[Keys.SYNC_SERVER_URL] ?: "",
                deviceName = prefs[Keys.SYNC_DEVICE_NAME] ?: defaultAndroidDeviceName(),
                authToken = prefs[Keys.SYNC_AUTH_TOKEN] ?: "",
                lastSyncAtMs = prefs[Keys.SYNC_LAST_AT_MS] ?: 0L,
                lastServerCursorMs = prefs[Keys.SYNC_LAST_CURSOR_MS] ?: 0L,
                lastStatus = prefs[Keys.SYNC_LAST_STATUS] ?: ""
            )
        )
    }

    suspend fun setOnboardingCompleted(completed: Boolean) {
        context.velaDataStore.edit { it[Keys.ONBOARDING_COMPLETED] = completed }
    }

    suspend fun setLibraryFolders(folders: Set<String>) {
        context.velaDataStore.edit { it[Keys.LIBRARY_FOLDERS] = folders }
    }

    suspend fun addLibraryFolder(path: String) {
        context.velaDataStore.edit { prefs ->
            val current = prefs[Keys.LIBRARY_FOLDERS] ?: defaultLibraryFolders()
            prefs[Keys.LIBRARY_FOLDERS] = current + path
        }
    }

    suspend fun removeLibraryFolder(path: String) {
        context.velaDataStore.edit { prefs ->
            val current = prefs[Keys.LIBRARY_FOLDERS] ?: defaultLibraryFolders()
            prefs[Keys.LIBRARY_FOLDERS] = current - path
        }
    }

    suspend fun addSafFolderUri(uri: String) {
        context.velaDataStore.edit { prefs ->
            val current = prefs[Keys.SAF_FOLDER_URIS] ?: emptySet()
            prefs[Keys.SAF_FOLDER_URIS] = current + uri
        }
    }

    suspend fun removeSafFolderUri(uri: String) {
        context.velaDataStore.edit { prefs ->
            val current = prefs[Keys.SAF_FOLDER_URIS] ?: emptySet()
            prefs[Keys.SAF_FOLDER_URIS] = current - uri
        }
    }

    suspend fun setResumeRewindSeconds(seconds: Int) {
        context.velaDataStore.edit { it[Keys.RESUME_REWIND_SECONDS] = seconds.coerceIn(0, 30) }
    }

    suspend fun setWatchedThresholdPercent(percent: Int) {
        context.velaDataStore.edit { it[Keys.WATCHED_THRESHOLD_PERCENT] = percent.coerceIn(75, 99) }
    }

    suspend fun setAutoPlayNext(enabled: Boolean) {
        context.velaDataStore.edit { it[Keys.AUTO_PLAY_NEXT] = enabled }
    }

    suspend fun setAutoOpenLastVideo(enabled: Boolean) {
        context.velaDataStore.edit { it[Keys.AUTO_OPEN_LAST_VIDEO] = enabled }
    }

    suspend fun setAutoEnterPipOnHome(enabled: Boolean) {
        context.velaDataStore.edit { it[Keys.AUTO_ENTER_PIP_ON_HOME] = enabled }
    }

    suspend fun setPreferredAudioLanguage(lang: String) {
        context.velaDataStore.edit { it[Keys.PREFERRED_AUDIO_LANG] = lang.trim() }
    }

    suspend fun setPreferredSubtitleLanguage(lang: String) {
        context.velaDataStore.edit { it[Keys.PREFERRED_SUB_LANG] = lang.trim() }
    }

    suspend fun updateSubtitleStyle(transform: (SubtitleStyleSettings) -> SubtitleStyleSettings) {
        context.velaDataStore.edit { prefs ->
            val current = SubtitleStyleSettings(
                fontSizeSp = (prefs[Keys.SUB_FONT_SIZE_SP] ?: 20).toFloat(),
                textColorArgb = prefs[Keys.SUB_TEXT_COLOR] ?: 0xFFFFFFFF.toInt(),
                outlineColorArgb = prefs[Keys.SUB_OUTLINE_COLOR] ?: 0xFF000000.toInt(),
                outlineWidthDp = (prefs[Keys.SUB_OUTLINE_WIDTH_TENTHS] ?: 20) / 10f,
                shadowEnabled = prefs[Keys.SUB_SHADOW] ?: true,
                backgroundColorArgb = prefs[Keys.SUB_BG_COLOR] ?: 0x00000000,
                bold = prefs[Keys.SUB_BOLD] ?: false,
                bottomPaddingFraction = (prefs[Keys.SUB_BOTTOM_PADDING_PCT] ?: 8) / 100f,
                useOriginalAssStyling = prefs[Keys.SUB_USE_ASS_STYLING] ?: true
            )
            val updated = transform(current)
            prefs[Keys.SUB_FONT_SIZE_SP] = updated.fontSizeSp.toInt().coerceIn(12, 42)
            prefs[Keys.SUB_TEXT_COLOR] = updated.textColorArgb
            prefs[Keys.SUB_OUTLINE_COLOR] = updated.outlineColorArgb
            prefs[Keys.SUB_OUTLINE_WIDTH_TENTHS] = (updated.outlineWidthDp * 10f).toInt().coerceIn(0, 60)
            prefs[Keys.SUB_SHADOW] = updated.shadowEnabled
            prefs[Keys.SUB_BG_COLOR] = updated.backgroundColorArgb
            prefs[Keys.SUB_BOLD] = updated.bold
            prefs[Keys.SUB_BOTTOM_PADDING_PCT] = (updated.bottomPaddingFraction * 100f).toInt().coerceIn(2, 35)
            prefs[Keys.SUB_USE_ASS_STYLING] = updated.useOriginalAssStyling
        }
    }

    suspend fun updateGestures(transform: (GestureSettings) -> GestureSettings) {
        context.velaDataStore.edit { prefs ->
            val current = GestureSettings(
                doubleTapSeek = prefs[Keys.GESTURE_DOUBLE_TAP] ?: true,
                brightnessSwipe = prefs[Keys.GESTURE_BRIGHTNESS] ?: true,
                volumeSwipe = prefs[Keys.GESTURE_VOLUME] ?: true,
                horizontalScrub = prefs[Keys.GESTURE_SCRUB] ?: true,
                holdFor2xSpeed = prefs[Keys.GESTURE_HOLD_2X] ?: true,
                pinchToZoom = prefs[Keys.GESTURE_PINCH] ?: true
            )
            val updated = transform(current)
            prefs[Keys.GESTURE_DOUBLE_TAP] = updated.doubleTapSeek
            prefs[Keys.GESTURE_BRIGHTNESS] = updated.brightnessSwipe
            prefs[Keys.GESTURE_VOLUME] = updated.volumeSwipe
            prefs[Keys.GESTURE_SCRUB] = updated.horizontalScrub
            prefs[Keys.GESTURE_HOLD_2X] = updated.holdFor2xSpeed
            prefs[Keys.GESTURE_PINCH] = updated.pinchToZoom
        }
    }

    suspend fun setThemeMode(mode: ThemeMode) {
        context.velaDataStore.edit { it[Keys.THEME_MODE] = mode.name }
    }

    suspend fun setDynamicColor(enabled: Boolean) {
        context.velaDataStore.edit { it[Keys.DYNAMIC_COLOR] = enabled }
    }

    suspend fun setTmdbConfig(enabled: Boolean, apiKey: String) {
        context.velaDataStore.edit {
            it[Keys.TMDB_ENABLED] = enabled
            it[Keys.TMDB_API_KEY] = apiKey.trim()
        }
    }

    suspend fun setAutoBackupToDocuments(enabled: Boolean) {
        context.velaDataStore.edit { it[Keys.AUTO_BACKUP_DOCS] = enabled }
    }

    suspend fun getThumbnailCacheVersion(): Int {
        return context.velaDataStore.data.first()[Keys.THUMBNAIL_CACHE_VERSION] ?: 1
    }

    suspend fun setThumbnailCacheVersion(version: Int) {
        context.velaDataStore.edit { it[Keys.THUMBNAIL_CACHE_VERSION] = version }
    }

    suspend fun updateTorrentSettings(transform: (TorrentSettings) -> TorrentSettings) {
        context.velaDataStore.edit { prefs ->
            val current = TorrentSettings(
                saveFolder = prefs[Keys.TORRENT_SAVE_FOLDER] ?: "",
                autoSortOnComplete = prefs[Keys.TORRENT_AUTO_SORT] ?: true,
                downloadLimitKbps = prefs[Keys.TORRENT_DL_LIMIT_KBPS] ?: 0,
                uploadLimitKbps = prefs[Keys.TORRENT_UL_LIMIT_KBPS] ?: 0,
                maxActiveDownloads = prefs[Keys.TORRENT_MAX_ACTIVE] ?: 4,
                stopSeedRatio = (prefs[Keys.TORRENT_STOP_RATIO_HUNDREDTHS] ?: 100) / 100f,
                wifiOnly = prefs[Keys.TORRENT_WIFI_ONLY] ?: true,
                listenPort = prefs[Keys.TORRENT_LISTEN_PORT] ?: 51413
            )
            val updated = transform(current)
            prefs[Keys.TORRENT_SAVE_FOLDER] = updated.saveFolder.trim()
            prefs[Keys.TORRENT_AUTO_SORT] = updated.autoSortOnComplete
            prefs[Keys.TORRENT_DL_LIMIT_KBPS] = updated.downloadLimitKbps.coerceAtLeast(0)
            prefs[Keys.TORRENT_UL_LIMIT_KBPS] = updated.uploadLimitKbps.coerceAtLeast(0)
            prefs[Keys.TORRENT_MAX_ACTIVE] = updated.maxActiveDownloads.coerceIn(1, 20)
            prefs[Keys.TORRENT_STOP_RATIO_HUNDREDTHS] = (updated.stopSeedRatio.coerceIn(0f, 50f) * 100f).toInt()
            prefs[Keys.TORRENT_WIFI_ONLY] = updated.wifiOnly
            prefs[Keys.TORRENT_LISTEN_PORT] = updated.listenPort.coerceIn(1024, 65535)
        }
    }

    suspend fun updateSyncSettings(transform: (SyncSettings) -> SyncSettings) {
        context.velaDataStore.edit { prefs ->
            val current = SyncSettings(
                enabled = prefs[Keys.SYNC_ENABLED] ?: false,
                serverUrl = prefs[Keys.SYNC_SERVER_URL] ?: "",
                deviceName = prefs[Keys.SYNC_DEVICE_NAME] ?: defaultAndroidDeviceName(),
                authToken = prefs[Keys.SYNC_AUTH_TOKEN] ?: "",
                lastSyncAtMs = prefs[Keys.SYNC_LAST_AT_MS] ?: 0L,
                lastServerCursorMs = prefs[Keys.SYNC_LAST_CURSOR_MS] ?: 0L,
                lastStatus = prefs[Keys.SYNC_LAST_STATUS] ?: ""
            )
            val updated = transform(current)
            prefs[Keys.SYNC_ENABLED] = updated.enabled
            prefs[Keys.SYNC_SERVER_URL] = updated.serverUrl.trim()
            prefs[Keys.SYNC_DEVICE_NAME] = updated.deviceName.trim()
            prefs[Keys.SYNC_AUTH_TOKEN] = updated.authToken.trim()
            prefs[Keys.SYNC_LAST_AT_MS] = updated.lastSyncAtMs.coerceAtLeast(0L)
            prefs[Keys.SYNC_LAST_CURSOR_MS] = updated.lastServerCursorMs.coerceAtLeast(0L)
            prefs[Keys.SYNC_LAST_STATUS] = updated.lastStatus
        }
    }
}
