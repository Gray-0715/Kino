package com.vela.player.ui.series

import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vela.player.data.repository.LibraryRepository
import com.vela.player.domain.model.SeriesDetailModel
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class SeriesDetailViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val repository: LibraryRepository
) : ViewModel() {

    val seriesId: String = Uri.decode(savedStateHandle.get<String>("seriesId").orEmpty())

    val detail: StateFlow<SeriesDetailModel?> = repository.observeSeriesDetail(seriesId)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = null
        )

    private val _selectedSeason = MutableStateFlow<Int?>(null)
    val selectedSeason: StateFlow<Int?> = _selectedSeason.asStateFlow()

    fun selectSeason(season: Int) {
        _selectedSeason.value = season
    }

    suspend fun shouldPromptMarkEarlierWatched(season: Int, episode: Int): Boolean {
        return repository.hasEarlierUnwatchedEpisodes(seriesId, season, episode)
    }

    fun markEarlierEpisodesWatched(season: Int, episode: Int) {
        viewModelScope.launch {
            repository.markEarlierEpisodesWatched(seriesId, season, episode)
        }
    }

    fun markWatched(fingerprint: String, watched: Boolean) {
        viewModelScope.launch { repository.markWatched(fingerprint, watched) }
    }

    fun resetProgress(fingerprint: String) {
        viewModelScope.launch { repository.resetProgress(fingerprint) }
    }

    fun saveEpisodeOverride(
        fingerprint: String,
        seriesTitle: String,
        season: Int?,
        episode: Int?,
        episodeTitle: String?,
        isMovie: Boolean
    ) {
        viewModelScope.launch {
            repository.saveMediaOverride(fingerprint, seriesTitle, season, episode, episodeTitle, isMovie)
        }
    }

    fun renameSeries(newTitle: String) {
        viewModelScope.launch { repository.renameEntireSeries(seriesId, newTitle) }
    }

    fun setCustomPoster(uri: Uri) {
        viewModelScope.launch { repository.setSeriesCustomPoster(seriesId, uri) }
    }

    fun clearCustomPoster() {
        viewModelScope.launch { repository.clearSeriesCustomPoster(seriesId) }
    }
}
