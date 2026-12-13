package com.vela.player.data.repository

import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import android.content.Context
import android.net.Uri
import androidx.room.withTransaction
import com.vela.player.data.local.VelaDatabase
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import com.vela.player.data.local.dao.MediaDao
import com.vela.player.data.local.dao.MediaOverrideDao
import com.vela.player.data.local.dao.SeriesDao
import com.vela.player.data.local.dao.SeriesPreferencesDao
import com.vela.player.data.local.dao.WatchHistoryDao
import com.vela.player.data.local.dao.WatchProgressDao
import com.vela.player.data.local.entity.MediaItemEntity
import com.vela.player.data.local.entity.MediaOverrideEntity
import com.vela.player.data.local.entity.SeriesEntity
import com.vela.player.data.local.entity.SeriesPreferencesEntity
import com.vela.player.data.local.entity.WatchHistoryEntity
import com.vela.player.data.local.entity.WatchProgressEntity
import com.vela.player.data.preferences.UserPreferencesRepository
import com.vela.player.data.scanner.LibraryScanner
import com.vela.player.data.scanner.ThumbnailGenerator
import com.vela.player.domain.logic.ContinueTarget
import com.vela.player.domain.logic.EpisodeSnapshot
import com.vela.player.domain.logic.ResumePolicy
import com.vela.player.domain.model.ContinueWatchingCard
import com.vela.player.domain.model.EpisodeUiModel
import com.vela.player.domain.model.FolderGroupModel
import com.vela.player.domain.model.HomeLibraryData
import com.vela.player.domain.model.MovieCardModel
import com.vela.player.domain.model.RecentItemModel
import com.vela.player.domain.model.SeriesCardModel
import com.vela.player.domain.model.SeriesDetailModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class LibraryRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val mediaDao: MediaDao,
    private val seriesDao: SeriesDao,
    private val watchProgressDao: WatchProgressDao,
    private val seriesPreferencesDao: SeriesPreferencesDao,
    private val mediaOverrideDao: MediaOverrideDao,
    private val watchHistoryDao: WatchHistoryDao,
    private val preferencesRepository: UserPreferencesRepository,
    private val database: VelaDatabase,
    private val libraryScanner: LibraryScanner,
    private val thumbnailGenerator: ThumbnailGenerator
) {
    private val repoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val resumeThumbJobs = ConcurrentHashMap<String, Job>()

    @Volatile var onLocalProgressMutated: ((fingerprint: String, explicitReset: Boolean) -> Unit)? = null
    @Volatile var onLocalSeriesOverrideMutated: ((seriesId: String) -> Unit)? = null
    private val homeSnapshot: Flow<HomeLibraryData> = combine(
        mediaDao.observeAllActiveMediaIncludingAdHoc(),
        seriesDao.observeAllSeries(),
        watchProgressDao.observeAllProgress(),
        preferencesRepository.settingsFlow.distinctUntilChanged { a, b -> a.watchedThresholdPercent == b.watchedThresholdPercent }
    ) { allMedia, allSeries, allProgress, settings ->
        buildHomeLibraryData(allMedia, allSeries, allProgress, settings.watchedThresholdPercent)
    }.flowOn(Dispatchers.Default)

    val homeLibraryFlow = homeSnapshot.shareIn(
        CoroutineScope(SupervisorJob() + Dispatchers.Default),
        SharingStarted.WhileSubscribed(5_000), replay = 1
    )

    fun observeSeriesDetail(seriesId: String): Flow<SeriesDetailModel?> = combine(
        seriesDao.observeSeries(seriesId),
        mediaDao.observeEpisodesForSeries(seriesId),
        watchProgressDao.observeAllProgress(),
        preferencesRepository.settingsFlow.distinctUntilChanged { a, b -> a.watchedThresholdPercent == b.watchedThresholdPercent }
    ) { seriesEntity, episodes, allProgress, settings ->
        if (episodes.isEmpty()) return@combine null
        val progressByFp = allProgress.associateBy { it.fingerprint }
        buildSeriesDetail(seriesEntity, episodes, progressByFp, settings.watchedThresholdPercent)
    }.flowOn(Dispatchers.Default)

    fun observeFolders(): Flow<List<FolderGroupModel>> = mediaDao.observeAllActiveLibraryMedia().map { items ->
        items.groupBy { it.parentFolderPath }
            .map { (path, groupItems) ->
                val name = File(path).name.ifBlank { path }
                FolderGroupModel(
                    folderPath = path,
                    folderName = name,
                    items = groupItems.sortedWith(
                        compareBy<MediaItemEntity> { it.season ?: Int.MAX_VALUE }
                            .thenBy { it.episode ?: Int.MAX_VALUE }
                            .thenBy { it.fileName.lowercase() }
                    )
                )
            }
            .sortedBy { it.folderName.lowercase() }
    }.flowOn(Dispatchers.Default)

    fun observeWatchHistory(): Flow<List<WatchHistoryEntity>> = watchHistoryDao.observeHistory()

    suspend fun getMediaByFingerprint(fingerprint: String): MediaItemEntity? =
        mediaDao.getByFingerprint(fingerprint)

    suspend fun getProgress(fingerprint: String): WatchProgressEntity? =
        watchProgressDao.getProgress(fingerprint)

    suspend fun getMostRecentContinueTarget(): ContinueWatchingCard? {
        val data = homeSnapshot.first()
        return data.heroContinue
    }

    suspend fun getSeriesEpisodes(seriesId: String): List<MediaItemEntity> =
        mediaDao.getEpisodesForSeries(seriesId)

    suspend fun getSeriesPreferences(seriesId: String): SeriesPreferencesEntity? =
        seriesPreferencesDao.get(seriesId)

    suspend fun getNextEpisode(currentFingerprint: String): MediaItemEntity? = withContext(Dispatchers.IO) {
        val current = mediaDao.getByFingerprint(currentFingerprint) ?: return@withContext null
        val sid = current.seriesId ?: return@withContext null
        val ordered = mediaDao.getEpisodesForSeries(sid)
        val progress = watchProgressDao.observeAllProgress().first().associateBy { it.fingerprint }
        val threshold = preferencesRepository.settingsFlow.first().watchedThresholdPercent
        ordered.firstOrNull { candidate ->
            val p = progress[candidate.fingerprint]
            ResumePolicy.follows(current.season ?: 1, current.episodeEnd ?: current.episode ?: 0,
                candidate.season ?: 1, candidate.episode ?: 0) &&
                (p == null || (!p.isWatched && !p.hiddenFromContinue &&
                    !ResumePolicy.isConsideredWatched(p.positionMs, p.durationMs, threshold)))
        }
    }

    suspend fun getPreviousEpisode(currentFingerprint: String): MediaItemEntity? = withContext(Dispatchers.IO) {
        val current = mediaDao.getByFingerprint(currentFingerprint) ?: return@withContext null
        val sid = current.seriesId ?: return@withContext null
        val ordered = mediaDao.getEpisodesForSeries(sid)
        val idx = ordered.indexOfFirst { it.fingerprint == currentFingerprint }
        if (idx > 0) ordered[idx - 1] else null
    }

    /**
     * Persists playback progress on IO dispatcher (never blocks UI).
     * Automatically marks watched when >= threshold% or inside final credits window,
     * clears "New" badge, and logs Watch History.
     */
    suspend fun savePlaybackProgress(
        fingerprint: String,
        positionMs: Long,
        durationMs: Long,
        recordHistory: Boolean = false,
        ended: Boolean = false,
        triggerSync: Boolean = false
    ) {
        database.withTransaction {
            val nowMs = System.currentTimeMillis()
            val settings = preferencesRepository.settingsFlow.first()
            val existing = watchProgressDao.getProgress(fingerprint)
            val effectiveDuration = if (durationMs > 0L) durationMs else (existing?.durationMs ?: 0L)
            val clampedPos = if (effectiveDuration > 0L) positionMs.coerceIn(0L, effectiveDuration) else positionMs.coerceAtLeast(0L)

            val watchedNow = ended || ResumePolicy.isConsideredWatched(
                positionMs = clampedPos,
                durationMs = effectiveDuration,
                watchedThresholdPercent = settings.watchedThresholdPercent
            )

            val updated = (existing ?: WatchProgressEntity(fingerprint = fingerprint)).copy(
                positionMs = clampedPos,
                durationMs = effectiveDuration,
                isWatched = watchedNow,
                lastWatchedAtMs = nowMs,
                hiddenFromContinue = false
            )
            watchProgressDao.upsert(updated)
            mediaDao.clearNewBadge(fingerprint)
            if (effectiveDuration > 0L) {
                mediaDao.updateDuration(fingerprint, effectiveDuration)
            }
            if (watchedNow) {
                restoreBaseThumbnailIfNeeded(fingerprint)
            }

            if (recordHistory) {
                val media = mediaDao.getByFingerprint(fingerprint)
                if (media != null) {
                    val sub = if (media.isSeries && media.season != null && media.episode != null) {
                        formatSeasonEp(media.season, media.episode, media.episodeEnd)
                    } else {
                        "Movie"
                    }
                    // Deduplicate history entries within 10 minutes for the same video
                    watchHistoryDao.deleteRecentForSameMedia(fingerprint, nowMs - 10 * 60_000L)
                    watchHistoryDao.insert(
                        WatchHistoryEntity(
                            fingerprint = fingerprint,
                            title = media.seriesTitle,
                            subtitle = media.episodeTitle?.let { "$sub · $it" } ?: sub,
                            watchedAtMs = nowMs,
                            positionMs = clampedPos,
                            durationMs = effectiveDuration,
                            thumbnailPath = media.thumbnailPath
                        )
                    )
                }
            }
        }
        if (triggerSync || ended) {
            onLocalProgressMutated?.invoke(fingerprint, false)
        }
    }

    suspend fun markWatched(fingerprint: String, watched: Boolean) {
        database.withTransaction {
            val nowMs = System.currentTimeMillis()
            val existing = watchProgressDao.getProgress(fingerprint)
            val media = mediaDao.getByFingerprint(fingerprint)
            val dur = existing?.durationMs?.takeIf { it > 0L } ?: media?.durationMs ?: 0L
            watchProgressDao.upsert(
                (existing ?: WatchProgressEntity(fingerprint = fingerprint)).copy(
                    positionMs = if (watched) dur else 0L,
                    durationMs = dur,
                    isWatched = watched,
                    lastWatchedAtMs = if (watched) nowMs else (existing?.lastWatchedAtMs ?: 0L),
                    hiddenFromContinue = false
                )
            )
            if (watched) {
                mediaDao.clearNewBadge(fingerprint)
                restoreBaseThumbnailIfNeeded(fingerprint)
            }
        }
        onLocalProgressMutated?.invoke(fingerprint, !watched)
    }

    suspend fun markEarlierEpisodesWatched(seriesId: String, targetSeason: Int, targetEpisode: Int) =
        database.withTransaction {
            val nowMs = System.currentTimeMillis()
            val episodes = mediaDao.getEpisodesForSeries(seriesId)
            val earlier = episodes.filter { ep ->
                val s = ep.season ?: 1
                val e = ep.episode ?: 0
                s > 0 && (s < targetSeason || (s == targetSeason && e < targetEpisode))
            }
            for (ep in earlier) {
                val existing = watchProgressDao.getProgress(ep.fingerprint)
                if (existing?.isWatched == true) continue
                val dur = existing?.durationMs?.takeIf { it > 0L } ?: ep.durationMs
                watchProgressDao.upsert(
                    (existing ?: WatchProgressEntity(fingerprint = ep.fingerprint)).copy(
                        positionMs = dur,
                        durationMs = dur,
                        isWatched = true,
                        lastWatchedAtMs = existing?.lastWatchedAtMs?.takeIf { it > 0L } ?: (nowMs - 10_000L),
                        hiddenFromContinue = false
                    )
                )
                mediaDao.clearNewBadge(ep.fingerprint)
            }
        }

    suspend fun hasEarlierUnwatchedEpisodes(seriesId: String, targetSeason: Int, targetEpisode: Int): Boolean =
        withContext(Dispatchers.IO) {
            if (targetSeason <= 0) return@withContext false
            val episodes = mediaDao.getEpisodesForSeries(seriesId)
            val earlier = episodes.filter { ep ->
                val s = ep.season ?: 1
                val e = ep.episode ?: 0
                s > 0 && (s < targetSeason || (s == targetSeason && e < targetEpisode))
            }
            if (earlier.isEmpty()) return@withContext false
            earlier.any { ep -> watchProgressDao.getProgress(ep.fingerprint)?.isWatched != true }
        }

    suspend fun resetProgress(fingerprint: String) {
        database.withTransaction {
            val existing = watchProgressDao.getProgress(fingerprint) ?: return@withTransaction
            watchProgressDao.upsert(
                existing.copy(
                    positionMs = 0L,
                    isWatched = false,
                    lastWatchedAtMs = 0L,
                    hiddenFromContinue = false
                )
            )
            restoreBaseThumbnailIfNeeded(fingerprint)
        }
        onLocalProgressMutated?.invoke(fingerprint, true)
    }

    /**
     * Captures the exact paused/last-stopped video frame on a background IO scope so Home's
     * Continue Watching hero card and active episode row display the exact scene where playback stopped.
     * Survives PlayerViewModel clearance when navigating Back.
     */
    fun captureResumeThumbnailAsync(fingerprint: String, positionMs: Long, durationMs: Long) {
        if (positionMs < ThumbnailGenerator.MIN_RESUME_THUMB_POSITION_MS) return
        resumeThumbJobs[fingerprint]?.cancel()
        resumeThumbJobs[fingerprint] = repoScope.launch {
            val media = mediaDao.getByFingerprint(fingerprint) ?: return@launch
            val progress = watchProgressDao.getProgress(fingerprint)
            val settings = preferencesRepository.settingsFlow.first()
            val effectiveDur = durationMs.takeIf { it > 0L } ?: progress?.durationMs?.takeIf { it > 0L } ?: media.durationMs
            val finished = progress?.isWatched == true ||
                ResumePolicy.isConsideredWatched(positionMs, effectiveDur, settings.watchedThresholdPercent)
            if (finished) {
                restoreBaseThumbnailIfNeeded(fingerprint)
                return@launch
            }
            val currentSec = ThumbnailGenerator.resumeThumbnailPositionSec(media.thumbnailPath)
            val targetSec = positionMs / 1000L
            if (currentSec != null && kotlin.math.abs(currentSec - targetSec) <= 2L &&
                media.thumbnailPath != null && File(media.thumbnailPath).exists()
            ) {
                return@launch
            }
            val capturedPath = thumbnailGenerator.captureResumeThumbnail(
                fingerprint = fingerprint,
                uriString = media.uri,
                filePath = media.filePath,
                positionMs = positionMs,
                durationMs = effectiveDur
            ) ?: return@launch
            if (capturedPath != media.thumbnailPath) {
                mediaDao.updateThumbnailPath(fingerprint, capturedPath)
            }
        }
    }

    private suspend fun restoreBaseThumbnailIfNeeded(fingerprint: String) {
        val media = mediaDao.getByFingerprint(fingerprint) ?: return
        if (!ThumbnailGenerator.isResumeThumbnailPath(media.thumbnailPath)) return
        val basePath = thumbnailGenerator.getBaseThumbnailPath(fingerprint)
        if (basePath != null) {
            mediaDao.updateThumbnailPath(fingerprint, basePath)
        }
        thumbnailGenerator.clearResumeThumbnails(fingerprint)
    }

    suspend fun removeFromContinueWatching(fingerprint: String, seriesId: String?) = withContext(Dispatchers.IO) {
        if (seriesId != null) {
            watchProgressDao.hideSeriesFromContinue(seriesId)
        } else {
            watchProgressDao.setHiddenFromContinue(fingerprint, true)
        }
    }

    suspend fun saveMediaOverride(
        fingerprint: String,
        seriesTitle: String?,
        season: Int?,
        episode: Int?,
        episodeTitle: String?,
        forceMovie: Boolean
    ) = withContext(Dispatchers.IO) {
        mediaOverrideDao.upsert(
            MediaOverrideEntity(
                fingerprint = fingerprint,
                customSeriesTitle = seriesTitle?.trim()?.takeIf { it.isNotEmpty() },
                customSeason = if (forceMovie) null else season,
                customEpisode = if (forceMovie) null else episode,
                customEpisodeTitle = episodeTitle?.trim()?.takeIf { it.isNotEmpty() },
                forceMovie = forceMovie,
                updatedAtMs = System.currentTimeMillis()
            )
        )
        libraryScanner.reapplyOverrideFor(fingerprint)
    }

    suspend fun renameEntireSeries(seriesId: String, newTitle: String) = withContext(Dispatchers.IO) {
        val trimmed = newTitle.trim()
        if (trimmed.isEmpty()) return@withContext
        val episodes = mediaDao.getEpisodesForSeries(seriesId)
        for (ep in episodes) {
            val prev = mediaOverrideDao.get(ep.fingerprint)
            mediaOverrideDao.upsert(
                (prev ?: MediaOverrideEntity(fingerprint = ep.fingerprint)).copy(
                    customSeriesTitle = trimmed,
                    customSeason = ep.season,
                    customEpisode = ep.episode,
                    forceMovie = false,
                    updatedAtMs = System.currentTimeMillis()
                )
            )
        }
        libraryScanner.reapplyOverridesFor(episodes.map { it.fingerprint })
    }

    suspend fun setSeriesCustomPoster(seriesId: String, pickedUri: Uri) = withContext(Dispatchers.IO) {
        val posterDir = File(context.filesDir, "posters").apply { mkdirs() }
        val previous = seriesDao.getSeries(seriesId)?.customPosterUri
        val dest = File(posterDir, "${seriesId}_custom_${System.currentTimeMillis()}.jpg")
        runCatching {
            context.contentResolver.openInputStream(pickedUri)?.use { input ->
                dest.outputStream().use { output -> input.copyTo(output) }
            }
            if (dest.exists() && dest.length() > 0L) {
                seriesDao.updateCustomPoster(seriesId, dest.absolutePath)
                if (!previous.isNullOrBlank() && previous != dest.absolutePath && previous.startsWith(posterDir.absolutePath)) {
                    runCatching { File(previous).delete() }
                }
                onLocalSeriesOverrideMutated?.invoke(seriesId)
            }
        }
    }

    suspend fun clearSeriesCustomPoster(seriesId: String) = withContext(Dispatchers.IO) {
        val posterDir = File(context.filesDir, "posters")
        val previous = seriesDao.getSeries(seriesId)?.customPosterUri
        seriesDao.updateCustomPoster(seriesId, null)
        if (!previous.isNullOrBlank() && previous.startsWith(posterDir.absolutePath)) {
            runCatching { File(previous).delete() }
        }
        onLocalSeriesOverrideMutated?.invoke(seriesId)
    }

    suspend fun saveSeriesSubtitlePreference(seriesId: String, language: String?, disabled: Boolean) =
        database.withTransaction {
            val existing = seriesPreferencesDao.get(seriesId) ?: SeriesPreferencesEntity(seriesId = seriesId)
            seriesPreferencesDao.upsert(
                existing.copy(
                    preferredSubtitleLanguage = if (disabled) null else language,
                    subtitlesDisabled = disabled
                )
            )
        }

    suspend fun saveSeriesAudioPreference(seriesId: String, language: String?) =
        database.withTransaction {
            val existing = seriesPreferencesDao.get(seriesId) ?: SeriesPreferencesEntity(seriesId = seriesId)
            seriesPreferencesDao.upsert(existing.copy(preferredAudioLanguage = language))
        }

    suspend fun saveSeriesSkipIntroSeconds(seriesId: String, seconds: Int) =
        database.withTransaction {
            val existing = seriesPreferencesDao.get(seriesId) ?: SeriesPreferencesEntity(seriesId = seriesId)
            seriesPreferencesDao.upsert(existing.copy(skipIntroSeconds = seconds.coerceIn(5, 300)))
        }

    suspend fun saveEpisodeSubtitleOffset(fingerprint: String, offsetMs: Long) =
        database.withTransaction {
            val existing = watchProgressDao.getProgress(fingerprint) ?: WatchProgressEntity(fingerprint = fingerprint)
            watchProgressDao.upsert(existing.copy(subtitleOffsetMs = offsetMs))
        }

    suspend fun applySubtitleOffsetToSeries(seriesId: String, offsetMs: Long) =
        database.withTransaction {
            val existingPref = seriesPreferencesDao.get(seriesId) ?: SeriesPreferencesEntity(seriesId = seriesId)
            seriesPreferencesDao.upsert(existingPref.copy(defaultSubtitleOffsetMs = offsetMs))
            val episodes = mediaDao.getEpisodesForSeries(seriesId)
            for (ep in episodes) {
                val prog = watchProgressDao.getProgress(ep.fingerprint) ?: WatchProgressEntity(fingerprint = ep.fingerprint)
                watchProgressDao.upsert(prog.copy(subtitleOffsetMs = offsetMs))
            }
        }

    suspend fun saveEpisodeAudioDelay(fingerprint: String, delayMs: Long) =
        database.withTransaction {
            val existing = watchProgressDao.getProgress(fingerprint) ?: WatchProgressEntity(fingerprint = fingerprint)
            watchProgressDao.upsert(existing.copy(audioDelayMs = delayMs))
        }

    suspend fun saveEpisodeExternalSubtitle(fingerprint: String, uriString: String?) =
        database.withTransaction {
            val existing = watchProgressDao.getProgress(fingerprint) ?: WatchProgressEntity(fingerprint = fingerprint)
            watchProgressDao.upsert(existing.copy(externalSubtitleUri = uriString))
        }

    suspend fun clearWatchHistory() = withContext(Dispatchers.IO) {
        watchHistoryDao.clearAll()
    }

    private fun buildHomeLibraryData(
        allMedia: List<MediaItemEntity>,
        allSeries: List<SeriesEntity>,
        allProgress: List<WatchProgressEntity>,
        watchedThresholdPercent: Int
    ): HomeLibraryData {
        val progressByFp = allProgress.associateBy { it.fingerprint }
        val seriesById = allSeries.associateBy { it.seriesId }

        val libraryMedia = allMedia.filter { !it.isExternalAdHoc }
        val episodesBySeries = libraryMedia.filter { it.isSeries && it.seriesId != null }.groupBy { it.seriesId!! }
        val moviesAndAdHoc = allMedia.filter { !it.isSeries || it.isExternalAdHoc }

        // 1. Build Continue Watching candidates across all Series AND standalone Movies / Ad-Hoc videos
        val continueCards = mutableListOf<ContinueWatchingCard>()

        for ((seriesId, episodes) in episodesBySeries) {
            val snapshots = episodes.map { ep ->
                val p = progressByFp[ep.fingerprint]
                EpisodeSnapshot(
                    fingerprint = ep.fingerprint,
                    season = ep.season ?: 1,
                    episode = ep.episode ?: 0,
                    episodeEnd = ep.episodeEnd ?: ep.episode ?: 0,
                    positionMs = p?.positionMs ?: 0L,
                    durationMs = p?.durationMs?.takeIf { it > 0L } ?: ep.durationMs,
                    isWatched = p?.isWatched ?: false,
                    lastWatchedAtMs = p?.lastWatchedAtMs ?: 0L,
                    hiddenFromContinue = p?.hiddenFromContinue ?: false
                )
            }
            val target = ResumePolicy.resolveSeriesContinueTarget(snapshots, watchedThresholdPercent) ?: continue
            val epEntity = episodes.firstOrNull { it.fingerprint == target.episode.fingerprint } ?: continue
            val seriesEntity = seriesById[seriesId]
            val latestWatchTimestamp = snapshots.filter { !it.hiddenFromContinue && (it.positionMs > 0 || it.isWatched) }.maxOf { it.lastWatchedAtMs }
            val s = epEntity.season ?: 1
            val e = epEntity.episode ?: 1
            val dur = target.episode.durationMs
            val pos = target.episode.positionMs
            val isUpNext = target is ContinueTarget.UpNext

            val subtitle = if (isUpNext) {
                "Up next · ${formatSeasonEp(s, e, epEntity.episodeEnd)}"
            } else {
                val rem = ResumePolicy.formatRemainingTime(pos, dur)
                val code = formatSeasonEp(s, e, epEntity.episodeEnd)
                if (rem.isNotEmpty()) "$code · $rem" else code
            }

            continueCards.add(
                ContinueWatchingCard(
                    fingerprint = epEntity.fingerprint,
                    title = seriesEntity?.title ?: epEntity.seriesTitle,
                    subtitleLine = subtitle,
                    episodeTitle = epEntity.episodeTitle,
                    isUpNext = isUpNext,
                    isSeries = true,
                    seriesId = seriesId,
                    season = s,
                    episode = e,
                    positionMs = if (isUpNext) 0L else pos,
                    durationMs = dur,
                    progressFraction = if (!isUpNext && dur > 0L) (pos.toFloat() / dur).coerceIn(0f, 1f) else 0f,
                    backdropPath = epEntity.thumbnailPath ?: seriesEntity?.backdropPath ?: seriesEntity?.customPosterUri ?: seriesEntity?.posterPath,
                    lastWatchedAtMs = latestWatchTimestamp
                )
            )
        }

        for (movie in moviesAndAdHoc) {
            val p = progressByFp[movie.fingerprint] ?: continue
            if (p.hiddenFromContinue || p.lastWatchedAtMs <= 0L || p.positionMs <= 0L) continue
            val dur = p.durationMs.takeIf { it > 0L } ?: movie.durationMs
            val finished = p.isWatched || ResumePolicy.isConsideredWatched(p.positionMs, dur, watchedThresholdPercent)
            if (finished) continue

            val rem = ResumePolicy.formatRemainingTime(p.positionMs, dur)
            continueCards.add(
                ContinueWatchingCard(
                    fingerprint = movie.fingerprint,
                    title = movie.seriesTitle,
                    subtitleLine = rem.ifEmpty { "In progress" },
                    episodeTitle = null,
                    isUpNext = false,
                    isSeries = false,
                    seriesId = null,
                    season = null,
                    episode = null,
                    positionMs = p.positionMs,
                    durationMs = dur,
                    progressFraction = if (dur > 0L) (p.positionMs.toFloat() / dur).coerceIn(0f, 1f) else 0f,
                    backdropPath = movie.thumbnailPath,
                    lastWatchedAtMs = p.lastWatchedAtMs
                )
            )
        }

        continueCards.sortByDescending { it.lastWatchedAtMs }
        val hero = continueCards.firstOrNull()
        val row = if (continueCards.size > 1) continueCards.drop(1) else emptyList()

        // 2. Build Series cards
        val seriesCards = episodesBySeries.map { (seriesId, episodes) ->
            val entity = seriesById[seriesId]
            val ordered = episodes.sortedWith(compareBy<MediaItemEntity> { it.season ?: 1 }.thenBy { it.episode ?: 0 })
            val watchedCount = ordered.count { ep ->
                val p = progressByFp[ep.fingerprint]
                p?.isWatched == true || (p != null && ResumePolicy.isConsideredWatched(p.positionMs, p.durationMs.takeIf { it > 0 } ?: ep.durationMs, watchedThresholdPercent))
            }
            val nextUnwatched = ordered.firstOrNull { ep -> progressByFp[ep.fingerprint]?.isWatched != true }
            val nextLabel = nextUnwatched?.let { formatSeasonEp(it.season ?: 1, it.episode ?: 1, it.episodeEnd) }
            val poster = entity?.customPosterUri ?: entity?.posterPath ?: ordered.firstNotNullOfOrNull { it.thumbnailPath }
            val backdrop = entity?.backdropPath ?: ordered.firstNotNullOfOrNull { it.thumbnailPath } ?: poster
            SeriesCardModel(
                seriesId = seriesId,
                title = entity?.title ?: ordered.first().seriesTitle,
                posterPath = poster,
                backdropPath = backdrop,
                year = entity?.year ?: ordered.firstNotNullOfOrNull { it.year },
                seasonCount = ordered.mapNotNull { it.season }.filter { it > 0 }.distinct().size.coerceAtLeast(1),
                totalEpisodes = ordered.size,
                watchedEpisodes = watchedCount,
                hasNewEpisodes = ordered.any { it.isNew },
                latestAddedAtMs = ordered.maxOf { it.addedAtMs },
                nextEpisodeLabel = nextLabel
            )
        }.sortedBy { it.title.lowercase() }

        // 3. Build Movie cards
        val movieCards = libraryMedia
            .filter { !it.isSeries }
            .map { m ->
                val p = progressByFp[m.fingerprint]
                val dur = p?.durationMs?.takeIf { it > 0L } ?: m.durationMs
                val pos = p?.positionMs ?: 0L
                MovieCardModel(
                    fingerprint = m.fingerprint,
                    title = m.seriesTitle,
                    year = m.year,
                    thumbnailPath = m.thumbnailPath,
                    durationMs = dur,
                    positionMs = pos,
                    progressFraction = if (dur > 0L) (pos.toFloat() / dur).coerceIn(0f, 1f) else 0f,
                    isWatched = p?.isWatched ?: false,
                    isNew = m.isNew,
                    addedAtMs = m.addedAtMs,
                    fileName = m.fileName,
                    parentFolderPath = m.parentFolderPath
                )
            }
            .sortedBy { it.title.lowercase() }

        // 4. Recently added shelf (top 20 most recently added library items)
        val recentlyAdded = libraryMedia
            .sortedByDescending { it.addedAtMs }
            .take(20)
            .map { m ->
                val p = progressByFp[m.fingerprint]
                val dur = p?.durationMs?.takeIf { it > 0L } ?: m.durationMs
                val pos = p?.positionMs ?: 0L
                val sub = if (m.isSeries) {
                    val code = formatSeasonEp(m.season ?: 1, m.episode ?: 1, m.episodeEnd)
                    m.episodeTitle?.let { "$code · $it" } ?: code
                } else {
                    m.year?.toString() ?: "Movie"
                }
                RecentItemModel(
                    fingerprint = m.fingerprint,
                    title = m.seriesTitle,
                    subtitle = sub,
                    thumbnailPath = m.thumbnailPath,
                    isSeries = m.isSeries,
                    seriesId = m.seriesId,
                    isNew = m.isNew,
                    progressFraction = if (dur > 0L) (pos.toFloat() / dur).coerceIn(0f, 1f) else 0f,
                    durationMs = dur,
                    addedAtMs = m.addedAtMs
                )
            }

        return HomeLibraryData(
            heroContinue = hero,
            continueRow = row,
            recentlyAdded = recentlyAdded,
            series = seriesCards,
            movies = movieCards,
            totalMediaCount = libraryMedia.size
        )
    }

    private fun buildSeriesDetail(
        seriesEntity: SeriesEntity?,
        episodes: List<MediaItemEntity>,
        progressByFp: Map<String, WatchProgressEntity>,
        watchedThresholdPercent: Int
    ): SeriesDetailModel {
        val ordered = episodes.sortedWith(
            compareBy<MediaItemEntity> { if ((it.season ?: 1) == 0) Int.MAX_VALUE else (it.season ?: 1) }
                .thenBy { it.episode ?: 0 }
                .thenBy { it.fileName.lowercase() }
        )

        val snapshots = ordered.map { ep ->
            val p = progressByFp[ep.fingerprint]
            EpisodeSnapshot(
                fingerprint = ep.fingerprint,
                season = ep.season ?: 1,
                episode = ep.episode ?: 0,
                episodeEnd = ep.episodeEnd ?: ep.episode ?: 0,
                positionMs = p?.positionMs ?: 0L,
                durationMs = p?.durationMs?.takeIf { it > 0L } ?: ep.durationMs,
                isWatched = p?.isWatched ?: false,
                lastWatchedAtMs = p?.lastWatchedAtMs ?: 0L
            )
        }
        val continueTarget = ResumePolicy.resolveSeriesContinueTarget(snapshots, watchedThresholdPercent)
        val nextFp = continueTarget?.episode?.fingerprint
            ?: ordered.firstOrNull { ep -> progressByFp[ep.fingerprint]?.isWatched != true }?.fingerprint
            ?: ordered.first().fingerprint

        val uiEpisodes = ordered.map { ep ->
            val p = progressByFp[ep.fingerprint]
            val dur = p?.durationMs?.takeIf { it > 0L } ?: ep.durationMs
            val pos = p?.positionMs ?: 0L
            val watched = p?.isWatched == true || (p != null && ResumePolicy.isConsideredWatched(pos, dur, watchedThresholdPercent))
            val s = ep.season ?: 1
            val e = ep.episode ?: 1
            val code = formatCompactCode(s, e, ep.episodeEnd)
            val title = ep.episodeTitle?.takeIf { it.isNotBlank() } ?: if (s == 0) "Special $e" else "Episode $e"
            val remaining = when {
                watched -> "Watched"
                pos > 0L && dur > 0L -> ResumePolicy.formatRemainingTime(pos, dur)
                dur > 0L -> formatDurationShort(dur)
                else -> ""
            }
            EpisodeUiModel(
                media = ep,
                season = s,
                episode = e,
                episodeEnd = ep.episodeEnd,
                displayCode = code,
                displayTitle = title,
                durationMs = dur,
                positionMs = pos,
                progressFraction = if (watched) 1f else if (dur > 0L) (pos.toFloat() / dur).coerceIn(0f, 1f) else 0f,
                isWatched = watched,
                isNew = ep.isNew,
                isNextToWatch = ep.fingerprint == nextFp,
                remainingText = remaining
            )
        }

        val seasons = uiEpisodes.map { it.season }.distinct()
        val bySeason = uiEpisodes.groupBy { it.season }
        val primaryEp = uiEpisodes.firstOrNull { it.media.fingerprint == nextFp } ?: uiEpisodes.firstOrNull()
        val isResume = continueTarget is ContinueTarget.InProgress

        val customCover = seriesEntity?.customPosterUri?.takeIf { isUsableArtworkPath(it) }
        val poster = customCover ?: seriesEntity?.posterPath ?: ordered.firstNotNullOfOrNull { it.thumbnailPath }
        val fallbackFrame = primaryEp?.media?.thumbnailPath ?: ordered.firstNotNullOfOrNull { it.thumbnailPath }
        val backdrop = resolveSeriesDetailBackdrop(
            customPosterUri = seriesEntity?.customPosterUri,
            tmdbId = seriesEntity?.tmdbId,
            seriesBackdropPath = seriesEntity?.backdropPath,
            seriesPosterPath = seriesEntity?.posterPath,
            fallbackFramePath = fallbackFrame
        )

        return SeriesDetailModel(
            seriesId = seriesEntity?.seriesId ?: ordered.first().seriesId.orEmpty(),
            title = seriesEntity?.title ?: ordered.first().seriesTitle,
            posterPath = poster,
            backdropPath = backdrop,
            hasCustomPoster = customCover != null,
            overview = seriesEntity?.overview,
            year = seriesEntity?.year ?: ordered.firstNotNullOfOrNull { it.year },
            seasons = seasons,
            episodesBySeason = bySeason,
            allEpisodes = uiEpisodes,
            watchedCount = uiEpisodes.count { it.isWatched },
            totalCount = uiEpisodes.size,
            primaryActionEpisode = primaryEp,
            primaryActionIsResume = isResume
        )
    }

    companion object {
        private fun isUsableArtworkPath(path: String?, fileExists: (String) -> Boolean = { File(it).exists() }): Boolean {
            if (path.isNullOrBlank()) return false
            if (path.startsWith("content://") || path.startsWith("http://") || path.startsWith("https://")) return true
            return fileExists(path)
        }

        private fun isTmdbArtworkPath(path: String, tmdbId: Int?): Boolean {
            val normalized = path.replace('\\', '/')
            if (normalized.contains("/tmdb_cache/")) return true
            return tmdbId != null && !normalized.contains("/thumbnails/")
        }

        /**
         * Strict Series Detail hero backdrop priority:
         * 1) User custom cover image
         * 2) TMDB backdrop or TMDB poster (if fetched)
         * 3) Local video frame fallback
         */
        internal fun resolveSeriesDetailBackdrop(
            customPosterUri: String?,
            tmdbId: Int?,
            seriesBackdropPath: String?,
            seriesPosterPath: String?,
            fallbackFramePath: String?,
            fileExists: (String) -> Boolean = { File(it).exists() }
        ): String? {
            customPosterUri?.takeIf { isUsableArtworkPath(it, fileExists) }?.let { return it }
            seriesBackdropPath?.takeIf { isTmdbArtworkPath(it, tmdbId) && isUsableArtworkPath(it, fileExists) }?.let { return it }
            seriesPosterPath?.takeIf { isTmdbArtworkPath(it, tmdbId) && isUsableArtworkPath(it, fileExists) }?.let { return it }
            return seriesBackdropPath?.takeIf { isUsableArtworkPath(it, fileExists) }
                ?: fallbackFramePath?.takeIf { isUsableArtworkPath(it, fileExists) }
                ?: seriesPosterPath?.takeIf { isUsableArtworkPath(it, fileExists) }
        }

        fun formatSeasonEp(season: Int, episode: Int, episodeEnd: Int? = null): String {
            return when {
                season == 0 -> "Special $episode"
                episodeEnd != null && episodeEnd > episode -> "S$season · E$episode–E$episodeEnd"
                else -> "S$season · E$episode"
            }
        }

        fun formatCompactCode(season: Int, episode: Int, episodeEnd: Int? = null): String {
            return when {
                season == 0 -> "S0E$episode"
                episodeEnd != null && episodeEnd > episode -> "S${season}E$episode–E$episodeEnd"
                else -> "S${season}E$episode"
            }
        }

        fun formatDurationShort(durationMs: Long): String {
            if (durationMs <= 0L) return ""
            val totalMinutes = (durationMs / 60_000L).toInt()
            return if (totalMinutes < 60) {
                "${totalMinutes.coerceAtLeast(1)} min"
            } else {
                val h = totalMinutes / 60
                val m = totalMinutes % 60
                if (m == 0) "${h}h" else "${h}h ${m}m"
            }
        }
    }
}
