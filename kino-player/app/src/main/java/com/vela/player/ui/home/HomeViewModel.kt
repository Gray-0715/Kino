package com.vela.player.ui.home

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vela.player.data.repository.LibraryRepository
import com.vela.player.data.scanner.LibraryScanWorker
import com.vela.player.data.scanner.LibraryScanner
import com.vela.player.data.scanner.ScanStatus
import com.vela.player.data.sync.KinoSyncManager
import com.vela.player.domain.model.HomeLibraryData
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class HomeUiState(
    val isLoading: Boolean = true,
    val data: HomeLibraryData = HomeLibraryData(),
    val scanStatus: ScanStatus = ScanStatus()
)

@HiltViewModel
class HomeViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val repository: LibraryRepository,
    private val scanner: LibraryScanner,
    private val syncManager: KinoSyncManager
) : ViewModel() {

    init {
        syncManager.pullIfDueAsync()
    }

    fun pullSyncIfDue() {
        syncManager.pullIfDueAsync()
    }

    val uiState: StateFlow<HomeUiState> = combine(
        repository.homeLibraryFlow,
        scanner.scanStatus
    ) { data, scanStatus ->
        HomeUiState(
            isLoading = false,
            data = data,
            scanStatus = scanStatus
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = HomeUiState(isLoading = true)
    )

    fun triggerScan() {
        viewModelScope.launch {
            scanner.scanLibrary(generateThumbnails = true)
        }
    }

    fun enqueueBackgroundScan() {
        LibraryScanWorker.enqueueImmediateScan(context)
    }

    fun removeFromContinueWatching(fingerprint: String, seriesId: String?) {
        viewModelScope.launch {
            repository.removeFromContinueWatching(fingerprint, seriesId)
        }
    }

    fun markWatched(fingerprint: String, watched: Boolean) {
        viewModelScope.launch {
            repository.markWatched(fingerprint, watched)
        }
    }

    fun resetProgress(fingerprint: String) {
        viewModelScope.launch {
            repository.resetProgress(fingerprint)
        }
    }

    fun renameSeries(seriesId: String, newTitle: String) {
        viewModelScope.launch {
            repository.renameEntireSeries(seriesId, newTitle)
        }
    }

    fun setSeriesPoster(seriesId: String, uri: Uri) {
        viewModelScope.launch {
            repository.setSeriesCustomPoster(seriesId, uri)
        }
    }

    fun saveMovieOverride(
        fingerprint: String,
        title: String,
        season: Int?,
        episode: Int?,
        episodeTitle: String?,
        isMovie: Boolean
    ) {
        viewModelScope.launch {
            repository.saveMediaOverride(fingerprint, title, season, episode, episodeTitle, isMovie)
        }
    }
}
