package com.vela.player.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Upsert
import com.vela.player.data.local.entity.MediaItemEntity
import com.vela.player.data.local.entity.MediaOverrideEntity
import com.vela.player.data.local.entity.SeriesEntity
import com.vela.player.data.local.entity.SeriesPreferencesEntity
import com.vela.player.data.local.entity.WatchHistoryEntity
import com.vela.player.data.local.entity.WatchProgressEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface MediaDao {

    @Query("SELECT * FROM media_items WHERE missingSinceMs IS NULL AND isExternalAdHoc = 0 ORDER BY addedAtMs DESC")
    fun observeAllActiveLibraryMedia(): Flow<List<MediaItemEntity>>

    @Query("SELECT * FROM media_items WHERE missingSinceMs IS NULL ORDER BY addedAtMs DESC")
    fun observeAllActiveMediaIncludingAdHoc(): Flow<List<MediaItemEntity>>

    @Query("SELECT * FROM media_items WHERE missingSinceMs IS NULL AND isSeries = 0 AND isExternalAdHoc = 0 ORDER BY seriesTitle COLLATE NOCASE ASC")
    fun observeActiveMovies(): Flow<List<MediaItemEntity>>

    @Query("SELECT * FROM media_items WHERE missingSinceMs IS NULL AND seriesId = :seriesId ORDER BY COALESCE(season, 1) ASC, COALESCE(episode, 0) ASC, fileName ASC")
    fun observeEpisodesForSeries(seriesId: String): Flow<List<MediaItemEntity>>

    @Query("SELECT * FROM media_items WHERE missingSinceMs IS NULL AND seriesId = :seriesId ORDER BY COALESCE(season, 1) ASC, COALESCE(episode, 0) ASC, fileName ASC")
    suspend fun getEpisodesForSeries(seriesId: String): List<MediaItemEntity>

    @Query("SELECT * FROM media_items WHERE fingerprint = :fingerprint LIMIT 1")
    suspend fun getByFingerprint(fingerprint: String): MediaItemEntity?

    @Query("SELECT * FROM media_items WHERE fingerprint = :fingerprint LIMIT 1")
    fun observeByFingerprint(fingerprint: String): Flow<MediaItemEntity?>

    @Query("SELECT * FROM media_items WHERE uri = :uri LIMIT 1")
    suspend fun getByUri(uri: String): MediaItemEntity?

    @Query("SELECT * FROM media_items")
    suspend fun getAllSnapshot(): List<MediaItemEntity>

    @Query("SELECT * FROM media_items WHERE missingSinceMs IS NULL AND isExternalAdHoc = 0")
    suspend fun getActiveLibrarySnapshot(): List<MediaItemEntity>

    @Upsert
    suspend fun upsertAll(items: List<MediaItemEntity>)

    @Upsert
    suspend fun upsert(item: MediaItemEntity)

    @Query("UPDATE media_items SET missingSinceMs = :missingSinceMs WHERE fingerprint IN (:fingerprints) AND missingSinceMs IS NULL")
    suspend fun markMissing(fingerprints: List<String>, missingSinceMs: Long)

    @Query("UPDATE media_items SET missingSinceMs = NULL WHERE fingerprint = :fingerprint")
    suspend fun clearMissing(fingerprint: String)

    @Query("UPDATE media_items SET isNew = 0 WHERE fingerprint = :fingerprint AND isNew != 0")
    suspend fun clearNewBadge(fingerprint: String)

    @Query("UPDATE media_items SET thumbnailPath = :thumbnailPath, durationMs = CASE WHEN :durationMs > 0 THEN :durationMs ELSE durationMs END, width = CASE WHEN :width > 0 THEN :width ELSE width END, height = CASE WHEN :height > 0 THEN :height ELSE height END WHERE fingerprint = :fingerprint")
    suspend fun updateThumbnailAndMeta(
        fingerprint: String,
        thumbnailPath: String?,
        durationMs: Long,
        width: Int,
        height: Int
    )

    @Query("UPDATE media_items SET thumbnailPath = :thumbnailPath WHERE fingerprint = :fingerprint")
    suspend fun updateThumbnailPath(fingerprint: String, thumbnailPath: String?)

    @Query("UPDATE media_items SET durationMs = :durationMs WHERE fingerprint = :fingerprint AND :durationMs > 0 AND durationMs != :durationMs")
    suspend fun updateDuration(fingerprint: String, durationMs: Long)

    @Query("DELETE FROM media_items WHERE missingSinceMs IS NOT NULL AND missingSinceMs < :cutoffMs")
    suspend fun purgeExpiredMissing(cutoffMs: Long)
}

@Dao
interface SeriesDao {

    @Query("SELECT * FROM series WHERE seriesId IN (SELECT seriesId FROM media_items WHERE missingSinceMs IS NULL) ORDER BY title COLLATE NOCASE ASC")
    fun observeAllSeries(): Flow<List<SeriesEntity>>

    @Query("SELECT * FROM series WHERE seriesId = :seriesId LIMIT 1")
    fun observeSeries(seriesId: String): Flow<SeriesEntity?>

    @Query("SELECT * FROM series WHERE seriesId = :seriesId LIMIT 1")
    suspend fun getSeries(seriesId: String): SeriesEntity?

    @Query("SELECT * FROM series")
    suspend fun getAllSnapshot(): List<SeriesEntity>

    @Upsert
    suspend fun upsertAll(series: List<SeriesEntity>)

    @Upsert
    suspend fun upsert(series: SeriesEntity)

    @Query("UPDATE series SET customPosterUri = :posterUri, updatedAtMs = :nowMs WHERE seriesId = :seriesId")
    suspend fun updateCustomPoster(seriesId: String, posterUri: String?, nowMs: Long = System.currentTimeMillis())

    @Query("UPDATE series SET posterPath = :posterPath, backdropPath = :backdropPath, overview = :overview, tmdbId = :tmdbId, updatedAtMs = :nowMs WHERE seriesId = :seriesId")
    suspend fun updateTmdbMetadata(
        seriesId: String,
        posterPath: String?,
        backdropPath: String?,
        overview: String?,
        tmdbId: Int?,
        nowMs: Long = System.currentTimeMillis()
    )

    @Query("DELETE FROM series WHERE seriesId NOT IN (SELECT DISTINCT seriesId FROM media_items WHERE seriesId IS NOT NULL)")
    suspend fun deleteEmptySeries()
}

@Dao
interface WatchProgressDao {

    @Query("SELECT * FROM watch_progress")
    fun observeAllProgress(): Flow<List<WatchProgressEntity>>

    @Query("SELECT * FROM watch_progress WHERE fingerprint = :fingerprint LIMIT 1")
    fun observeProgress(fingerprint: String): Flow<WatchProgressEntity?>

    @Query("SELECT * FROM watch_progress WHERE fingerprint = :fingerprint LIMIT 1")
    suspend fun getProgress(fingerprint: String): WatchProgressEntity?

    @Query("SELECT * FROM watch_progress")
    suspend fun getAllSnapshot(): List<WatchProgressEntity>

    @Query("SELECT * FROM watch_progress WHERE lastWatchedAtMs > 0 ORDER BY lastWatchedAtMs DESC LIMIT 1")
    suspend fun getMostRecentProgress(): WatchProgressEntity?

    @Upsert
    suspend fun upsert(progress: WatchProgressEntity)

    @Upsert
    suspend fun upsertAll(items: List<WatchProgressEntity>)

    @Query("UPDATE watch_progress SET hiddenFromContinue = :hidden WHERE fingerprint = :fingerprint")
    suspend fun setHiddenFromContinue(fingerprint: String, hidden: Boolean)

    @Query("UPDATE watch_progress SET hiddenFromContinue = 1 WHERE fingerprint IN (SELECT fingerprint FROM media_items WHERE seriesId = :seriesId)")
    suspend fun hideSeriesFromContinue(seriesId: String)

    @Query("UPDATE watch_progress SET isWatched = :watched, positionMs = CASE WHEN :watched = 1 THEN durationMs ELSE 0 END, lastWatchedAtMs = :nowMs, hiddenFromContinue = 0 WHERE fingerprint = :fingerprint")
    suspend fun setWatched(fingerprint: String, watched: Boolean, nowMs: Long)

    @Query("UPDATE watch_progress SET subtitleOffsetMs = :offsetMs WHERE fingerprint = :fingerprint")
    suspend fun updateSubtitleOffset(fingerprint: String, offsetMs: Long)

    @Query("UPDATE watch_progress SET audioDelayMs = :delayMs WHERE fingerprint = :fingerprint")
    suspend fun updateAudioDelay(fingerprint: String, delayMs: Long)

    @Query("UPDATE watch_progress SET externalSubtitleUri = :uri WHERE fingerprint = :fingerprint")
    suspend fun updateExternalSubtitle(fingerprint: String, uri: String?)

    @Query("DELETE FROM watch_progress WHERE fingerprint = :fingerprint")
    suspend fun deleteProgress(fingerprint: String)

    @Query("DELETE FROM watch_progress WHERE fingerprint NOT IN (SELECT fingerprint FROM media_items) AND lastWatchedAtMs < :cutoffMs")
    suspend fun purgeOrphanedProgress(cutoffMs: Long)
}

@Dao
interface SeriesPreferencesDao {

    @Query("SELECT * FROM series_preferences WHERE seriesId = :seriesId LIMIT 1")
    suspend fun get(seriesId: String): SeriesPreferencesEntity?

    @Query("SELECT * FROM series_preferences WHERE seriesId = :seriesId LIMIT 1")
    fun observe(seriesId: String): Flow<SeriesPreferencesEntity?>

    @Query("SELECT * FROM series_preferences")
    suspend fun getAllSnapshot(): List<SeriesPreferencesEntity>

    @Upsert
    suspend fun upsert(pref: SeriesPreferencesEntity)

    @Upsert
    suspend fun upsertAll(prefs: List<SeriesPreferencesEntity>)
}

@Dao
interface MediaOverrideDao {

    @Query("SELECT * FROM media_overrides")
    suspend fun getAllSnapshot(): List<MediaOverrideEntity>

    @Query("SELECT * FROM media_overrides WHERE fingerprint = :fingerprint LIMIT 1")
    suspend fun get(fingerprint: String): MediaOverrideEntity?

    @Upsert
    suspend fun upsert(override: MediaOverrideEntity)

    @Upsert
    suspend fun upsertAll(overrides: List<MediaOverrideEntity>)

    @Query("DELETE FROM media_overrides WHERE fingerprint = :fingerprint")
    suspend fun delete(fingerprint: String)
}

@Dao
interface WatchHistoryDao {

    @Query("SELECT * FROM watch_history ORDER BY watchedAtMs DESC LIMIT 200")
    fun observeHistory(): Flow<List<WatchHistoryEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entry: WatchHistoryEntity)

    @Query("DELETE FROM watch_history WHERE fingerprint = :fingerprint AND watchedAtMs > :dedupeThresholdMs")
    suspend fun deleteRecentForSameMedia(fingerprint: String, dedupeThresholdMs: Long)

    @Query("DELETE FROM watch_history")
    suspend fun clearAll()
}
