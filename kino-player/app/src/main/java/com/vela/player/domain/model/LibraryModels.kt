package com.vela.player.domain.model

import com.vela.player.data.local.entity.MediaItemEntity

data class ContinueWatchingCard(
    val fingerprint: String,
    val title: String,               // Series title or Movie title
    val subtitleLine: String,        // e.g. "S1 · E4 · 23 min left" or "Up next · S1 · E5" or "42 min left"
    val episodeTitle: String?,
    val isUpNext: Boolean,
    val isSeries: Boolean,
    val seriesId: String?,
    val season: Int?,
    val episode: Int?,
    val positionMs: Long,
    val durationMs: Long,
    val progressFraction: Float,
    val backdropPath: String?,       // Episode thumbnail or series backdrop/custom poster
    val lastWatchedAtMs: Long
)

data class SeriesCardModel(
    val seriesId: String,
    val title: String,
    val posterPath: String?,
    val backdropPath: String?,
    val year: Int?,
    val seasonCount: Int,
    val totalEpisodes: Int,
    val watchedEpisodes: Int,
    val hasNewEpisodes: Boolean,
    val latestAddedAtMs: Long,
    val nextEpisodeLabel: String?    // e.g. "S1 · E4"
)

data class MovieCardModel(
    val fingerprint: String,
    val title: String,
    val year: Int?,
    val thumbnailPath: String?,
    val durationMs: Long,
    val positionMs: Long,
    val progressFraction: Float,
    val isWatched: Boolean,
    val isNew: Boolean,
    val addedAtMs: Long,
    val fileName: String,
    val parentFolderPath: String
)

data class RecentItemModel(
    val fingerprint: String,
    val title: String,
    val subtitle: String,
    val thumbnailPath: String?,
    val isSeries: Boolean,
    val seriesId: String?,
    val isNew: Boolean,
    val progressFraction: Float,
    val durationMs: Long,
    val addedAtMs: Long
)

data class EpisodeUiModel(
    val media: MediaItemEntity,
    val season: Int,
    val episode: Int,
    val episodeEnd: Int?,
    val displayCode: String,         // "S1E4" or "S1E1-E2" or "Special 1"
    val displayTitle: String,        // Clean episode title or "Episode 4"
    val durationMs: Long,
    val positionMs: Long,
    val progressFraction: Float,
    val isWatched: Boolean,
    val isNew: Boolean,
    val isNextToWatch: Boolean,
    val remainingText: String
)

data class SeriesDetailModel(
    val seriesId: String,
    val title: String,
    val posterPath: String?,
    val backdropPath: String?,
    val hasCustomPoster: Boolean = false,
    val overview: String?,
    val year: Int?,
    val seasons: List<Int>,
    val episodesBySeason: Map<Int, List<EpisodeUiModel>>,
    val allEpisodes: List<EpisodeUiModel>,
    val watchedCount: Int,
    val totalCount: Int,
    val primaryActionEpisode: EpisodeUiModel?,
    val primaryActionIsResume: Boolean
)

data class FolderGroupModel(
    val folderPath: String,
    val folderName: String,
    val items: List<MediaItemEntity>
)

data class HomeLibraryData(
    val heroContinue: ContinueWatchingCard? = null,
    val continueRow: List<ContinueWatchingCard> = emptyList(),
    val recentlyAdded: List<RecentItemModel> = emptyList(),
    val series: List<SeriesCardModel> = emptyList(),
    val movies: List<MovieCardModel> = emptyList(),
    val totalMediaCount: Int = 0
)

data class ChapterMarker(
    val title: String,
    val startMs: Long,
    val endMs: Long,
    val isSkippableIntroOrOutro: Boolean
)
