package com.kino.desktop.data.local

data class MediaItemEntity(
    val fingerprint: String,
    val uri: String,
    val filePath: String?,
    val fileName: String,
    val parentFolderPath: String,
    val fileSizeBytes: Long,
    val lastModifiedMs: Long,
    val durationMs: Long = 0L,
    val width: Int = 0,
    val height: Int = 0,
    val videoCodec: String? = null,
    val audioCodec: String? = null,
    val isHdr: Boolean = false,
    val isSeries: Boolean = false,
    val seriesId: String? = null,
    val seriesTitle: String,
    val season: Int? = null,
    val episode: Int? = null,
    val episodeEnd: Int? = null,
    val episodeTitle: String? = null,
    val year: Int? = null,
    val isSpecial: Boolean = false,
    val inferredSequence: Boolean = false,
    val thumbnailPath: String? = null,
    val addedAtMs: Long = System.currentTimeMillis(),
    val isNew: Boolean = true,
    val missingSinceMs: Long? = null,
    val isExternalAdHoc: Boolean = false
)

data class SeriesEntity(
    val seriesId: String,
    val title: String,
    val posterPath: String? = null,
    val backdropPath: String? = null,
    val customPosterUri: String? = null,
    val overview: String? = null,
    val year: Int? = null,
    val tmdbId: Int? = null,
    val updatedAtMs: Long = System.currentTimeMillis()
)

data class WatchProgressEntity(
    val fingerprint: String,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val isWatched: Boolean = false,
    val lastWatchedAtMs: Long = 0L,
    val hiddenFromContinue: Boolean = false,
    val subtitleOffsetMs: Long = 0L,
    val externalSubtitleUri: String? = null,
    val selectedSubtitleTrackId: String? = null,
    val selectedAudioTrackId: String? = null,
    val audioDelayMs: Long = 0L
)

data class SeriesPreferencesEntity(
    val seriesId: String,
    val preferredAudioLanguage: String? = null,
    val preferredSubtitleLanguage: String? = null,
    val subtitlesDisabled: Boolean = false,
    val skipIntroSeconds: Int = 85,
    val defaultSubtitleOffsetMs: Long = 0L
)

data class MediaOverrideEntity(
    val fingerprint: String,
    val customSeriesTitle: String? = null,
    val customSeason: Int? = null,
    val customEpisode: Int? = null,
    val customEpisodeTitle: String? = null,
    val forceMovie: Boolean = false,
    val updatedAtMs: Long = System.currentTimeMillis()
)

data class WatchHistoryEntity(
    val id: Long = 0L,
    val fingerprint: String,
    val title: String,
    val subtitle: String,
    val watchedAtMs: Long,
    val positionMs: Long,
    val durationMs: Long,
    val thumbnailPath: String? = null
)
