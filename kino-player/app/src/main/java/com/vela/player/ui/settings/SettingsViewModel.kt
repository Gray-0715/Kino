package com.vela.player.ui.settings

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vela.player.data.local.entity.WatchHistoryEntity
import com.vela.player.data.preferences.GestureSettings
import com.vela.player.data.preferences.SubtitleStyleSettings
import com.vela.player.data.preferences.ThemeMode
import com.vela.player.data.preferences.UserPreferencesRepository
import com.vela.player.data.preferences.UserSettings
import com.vela.player.data.repository.LibraryRepository
import com.vela.player.data.scanner.BackupManager
import com.vela.player.data.scanner.LibraryScanner
import com.vela.player.data.sync.KinoSyncManager
import com.vela.player.data.sync.SyncSettings
import com.vela.player.data.sync.SyncUiState
import com.vela.player.data.tmdb.TmdbMetadataFetcher
import com.vela.player.data.torrent.TorrentSettings
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class SettingsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val preferencesRepository: UserPreferencesRepository,
    private val libraryScanner: LibraryScanner,
    private val libraryRepository: LibraryRepository,
    private val backupManager: BackupManager,
    private val tmdbMetadataFetcher: TmdbMetadataFetcher,
    private val syncManager: KinoSyncManager
) : ViewModel() {

    val syncState: StateFlow<SyncUiState> = syncManager.uiState

    val settings: StateFlow<UserSettings> = preferencesRepository.settingsFlow
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = UserSettings()
        )

    val watchHistory: StateFlow<List<WatchHistoryEntity>> = libraryRepository.observeWatchHistory()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = emptyList()
        )

    private val _statusMessage = MutableStateFlow<String?>(null)
    val statusMessage: StateFlow<String?> = _statusMessage.asStateFlow()

    fun addLibraryFolder(path: String) {
        viewModelScope.launch {
            preferencesRepository.addLibraryFolder(path)
            libraryScanner.scanLibrary()
        }
    }

    fun removeLibraryFolder(path: String) {
        viewModelScope.launch {
            preferencesRepository.removeLibraryFolder(path)
            libraryScanner.scanLibrary()
        }
    }

    fun addSafFolder(uri: Uri) {
        viewModelScope.launch {
            runCatching {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }.onFailure {
                _statusMessage.value = "Folder access didn't persist. Choose another folder."
                return@launch
            }
            preferencesRepository.addSafFolderUri(uri.toString())
            libraryScanner.scanLibrary()
        }
    }

    fun removeSafFolder(uriStr: String) {
        viewModelScope.launch {
            preferencesRepository.removeSafFolderUri(uriStr)
            libraryScanner.scanLibrary()
        }
    }

    fun rescanNow() {
        viewModelScope.launch {
            _statusMessage.value = "Scanning library…"
            val count = libraryScanner.scanLibrary(generateThumbnails = true)
            _statusMessage.value = "Scan complete · $count videos indexed"
        }
    }

    fun setResumeRewindSeconds(sec: Int) {
        viewModelScope.launch { preferencesRepository.setResumeRewindSeconds(sec) }
    }

    fun setWatchedThreshold(pct: Int) {
        viewModelScope.launch { preferencesRepository.setWatchedThresholdPercent(pct) }
    }

    fun setAutoPlayNext(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.setAutoPlayNext(enabled) }
    }

    fun setAutoOpenLastVideo(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.setAutoOpenLastVideo(enabled) }
    }

    fun setAutoEnterPipOnHome(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.setAutoEnterPipOnHome(enabled) }
    }

    fun setPreferredAudioLanguage(lang: String) {
        viewModelScope.launch { preferencesRepository.setPreferredAudioLanguage(lang) }
    }

    fun setPreferredSubtitleLanguage(lang: String) {
        viewModelScope.launch { preferencesRepository.setPreferredSubtitleLanguage(lang) }
    }

    fun updateSubtitleStyle(transform: (SubtitleStyleSettings) -> SubtitleStyleSettings) {
        viewModelScope.launch { preferencesRepository.updateSubtitleStyle(transform) }
    }

    fun updateGestures(transform: (GestureSettings) -> GestureSettings) {
        viewModelScope.launch { preferencesRepository.updateGestures(transform) }
    }

    fun updateTorrentSettings(transform: (TorrentSettings) -> TorrentSettings) {
        viewModelScope.launch { preferencesRepository.updateTorrentSettings(transform) }
    }

    fun updateSyncSettings(transform: (SyncSettings) -> SyncSettings) {
        viewModelScope.launch { preferencesRepository.updateSyncSettings(transform) }
    }

    fun syncNow() {
        viewModelScope.launch {
            syncManager.syncNow()
                .onSuccess { msg -> _statusMessage.value = msg }
                .onFailure { err -> _statusMessage.value = err.message ?: "Sync failed" }
        }
    }

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch { preferencesRepository.setThemeMode(mode) }
    }

    fun setDynamicColor(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.setDynamicColor(enabled) }
    }

    fun exportBackup(uri: Uri) {
        viewModelScope.launch {
            backupManager.exportToUri(uri)
                .onSuccess { count -> _statusMessage.value = "Exported progress for $count videos" }
                .onFailure { _statusMessage.value = "Export failed: ${it.localizedMessage}" }
        }
    }

    fun importBackup(uri: Uri) {
        viewModelScope.launch {
            backupManager.importFromUri(uri)
                .onSuccess { count -> _statusMessage.value = "Restored progress for $count videos" }
                .onFailure { _statusMessage.value = "Import failed: ${it.localizedMessage}" }
        }
    }

    fun setAutoBackupToDocuments(enabled: Boolean) {
        viewModelScope.launch {
            preferencesRepository.setAutoBackupToDocuments(enabled)
            if (enabled) {
                backupManager.writePeriodicBackupToDocuments()
                    .onSuccess { _statusMessage.value = "Backed up to Documents/Vela/" }
                    .onFailure { _statusMessage.value = "Grant All files access to save in Documents" }
            }
        }
    }

    fun setTmdbConfig(enabled: Boolean, apiKey: String) {
        viewModelScope.launch { preferencesRepository.setTmdbConfig(enabled, apiKey) }
    }

    fun fetchTmdbMetadataNow() {
        viewModelScope.launch {
            _statusMessage.value = "Fetching series posters from TMDB…"
            tmdbMetadataFetcher.fetchMissingSeriesMetadata()
                .onSuccess { count -> _statusMessage.value = "Updated $count series from TMDB" }
                .onFailure { _statusMessage.value = "TMDB fetch failed: ${it.localizedMessage}" }
        }
    }

    fun clearWatchHistory() {
        viewModelScope.launch {
            libraryRepository.clearWatchHistory()
            _statusMessage.value = "Watch history cleared"
        }
    }

    fun clearStatusMessage() {
        _statusMessage.value = null
    }
}
