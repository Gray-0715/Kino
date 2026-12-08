package com.vela.player.ui.library

import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.Dispatchers
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vela.player.data.repository.LibraryRepository
import com.vela.player.domain.model.FolderGroupModel
import com.vela.player.domain.model.MovieCardModel
import com.vela.player.domain.model.SeriesCardModel
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

enum class LibraryTab { SERIES, MOVIES, FOLDERS }

data class LibraryUiState(
    val selectedTab: LibraryTab = LibraryTab.SERIES,
    val searchQuery: String = "",
    val series: List<SeriesCardModel> = emptyList(),
    val movies: List<MovieCardModel> = emptyList(),
    val folders: List<FolderGroupModel> = emptyList()
)

@HiltViewModel
class LibraryViewModel @Inject constructor(
    private val repository: LibraryRepository
) : ViewModel() {

    private val selectedTab = MutableStateFlow(LibraryTab.SERIES)
    private val searchQuery = MutableStateFlow("")

    val uiState: StateFlow<LibraryUiState> = combine(
        selectedTab,
        searchQuery,
        repository.homeLibraryFlow,
        repository.observeFolders()
    ) { tab, query, home, folders ->
        val q = query.trim().lowercase()
        val filteredSeries = if (q.isEmpty()) home.series else {
            home.series.filter { it.title.lowercase().contains(q) }
        }
        val filteredMovies = if (q.isEmpty()) home.movies else {
            home.movies.filter { it.title.lowercase().contains(q) || it.fileName.lowercase().contains(q) }
        }
        val filteredFolders = if (q.isEmpty()) folders else {
            folders.mapNotNull { folder ->
                val matching = folder.items.filter {
                    it.seriesTitle.lowercase().contains(q) ||
                        it.fileName.lowercase().contains(q) ||
                        folder.folderName.lowercase().contains(q)
                }
                if (matching.isEmpty()) null else folder.copy(items = matching)
            }
        }
        LibraryUiState(
            selectedTab = tab,
            searchQuery = query,
            series = filteredSeries,
            movies = filteredMovies,
            folders = filteredFolders
        )
    }.flowOn(Dispatchers.Default).stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = LibraryUiState()
    )

    fun selectTab(tab: LibraryTab) {
        selectedTab.value = tab
    }

    fun updateSearch(query: String) {
        searchQuery.value = query
    }

    fun renameSeries(seriesId: String, newTitle: String) {
        viewModelScope.launch { repository.renameEntireSeries(seriesId, newTitle) }
    }

    fun setSeriesPoster(seriesId: String, uri: Uri) {
        viewModelScope.launch { repository.setSeriesCustomPoster(seriesId, uri) }
    }

    fun saveMediaOverride(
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

    fun markWatched(fingerprint: String, watched: Boolean) {
        viewModelScope.launch { repository.markWatched(fingerprint, watched) }
    }

    fun resetProgress(fingerprint: String) {
        viewModelScope.launch { repository.resetProgress(fingerprint) }
    }
}
