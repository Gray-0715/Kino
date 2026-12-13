package com.kino.desktop.data.repository

import com.kino.desktop.data.local.AppPaths
import com.kino.desktop.data.local.KinoDatabase
import com.kino.desktop.data.local.MediaItemEntity
import com.kino.desktop.data.local.MediaOverrideEntity
import com.kino.desktop.data.local.SeriesEntity
import com.kino.desktop.data.local.SeriesPreferencesEntity
import com.kino.desktop.data.local.WatchHistoryEntity
import com.kino.desktop.data.local.WatchProgressEntity
import com.kino.desktop.data.preferences.UserPreferencesRepository
import com.kino.desktop.data.scanner.LibraryScanner
import com.kino.desktop.data.scanner.ThumbnailGenerator
import com.kino.desktop.domain.logic.ContinueTarget
import com.kino.desktop.domain.logic.EpisodeSnapshot
import com.kino.desktop.domain.logic.ResumePolicy
import com.kino.desktop.domain.model.ContinueWatchingCard
import com.kino.desktop.domain.model.EpisodeUiModel
import com.kino.desktop.domain.model.FolderGroupModel
import com.kino.desktop.domain.model.HomeLibraryData
import com.kino.desktop.domain.model.MovieCardModel
import com.kino.desktop.domain.model.RecentItemModel
import com.kino.desktop.domain.model.SeriesCardModel
import com.kino.desktop.domain.model.SeriesDetailModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap

class LibraryRepository(
    private val database: KinoDatabase,
    private val preferencesRepository: UserPreferencesRepository,
    private val libraryScanner: LibraryScanner,
    private val thumbnailGenerator: ThumbnailGenerator,
    private val posterDir: File = AppPaths.postersDir
) {
    private val repoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val resumeThumbJobs = ConcurrentHashMap<String, Job>()

    @Volatile var onLocalProgressMutated: ((fingerprint: String, explicitReset: Boolean) -> Unit)? = null
    @Volatile var onLocalSeriesOverrideMutated: ((seriesId: String) -> Unit)? = null

    private val homeSnapshot: Flow<HomeLibraryData> = combine(
        database.observeAllActiveMediaIncludingAdHoc(),
        database.observeAllSeries(),
        database.observeAllProgress(),
        preferencesRepository.settingsFlow.distinctUntilChanged { a, b -> a.watchedThresholdPercent == b.watchedThresholdPercent }
    ) { allMedia, allSeries, allProgress, settings ->
        buildHomeLibraryData(allMedia, allSeries, allProgress, settings.watchedThresholdPercent)
    }.flowOn(Dispatchers.Default)

    val homeLibraryFlow = homeSnapshot.shareIn(
        CoroutineScope(SupervisorJob() + Dispatchers.Default),
        SharingStarted.WhileSubscribed(5_000),
        replay = 1
    )

    fun observeSeriesDetail(seriesId: String): Flow<SeriesDetailModel?> = combine(
        database.observeSeries(seriesId),
        database.observeEpisodesForSeries(seriesId),
        database.observeAllProgress(),
        preferencesRepository.settingsFlow.distinctUntilChanged { a, b -> a.watchedThresholdPercent == b.watchedThresholdPercent }
    ) { seriesEntity, episodes, allProgress, settings ->
        if (episodes.isEmpty()) return@combine null
        val progressByFp = allProgress.associateBy { it.fingerprint }
        buildSeriesDetail(seriesEntity, episodes, progressByFp, settings.watchedThresholdPercent)
    }.flowOn(Dispatchers.Default)

    fun observeFolders(): Flow<List<FolderGroupModel>> = database.observeAllActiveLibraryMedia().map { items ->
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

    fun observeWatchHistory(): Flow<List<WatchHistoryEntity>> = database.observeWatchHistory()

    suspend fun getMediaByFingerprint(fingerprint: String): MediaItemEntity? = database.getByFingerprint(fingerprint)
    suspend fun getProgress(fingerprint: String): WatchProgressEntity? = database.getProgress(fingerprint)
    suspend fun getHomeSnapshot(): HomeLibraryData = homeSnapshot.first()
    suspend fun getMostRecentContinueTarget(): ContinueWatchingCard? = homeSnapshot.first().heroContinue
    suspend fun getContinueWatchingList(): List<ContinueWatchingCard> {
        val data = homeSnapshot.first()
        return listOfNotNull(data.heroContinue) + data.continueRow
    }
    suspend fun getSeriesEpisodes(seriesId: String): List<MediaItemEntity> = database.getEpisodesForSeries(seriesId)
    suspend fun getSeriesPreferences(seriesId: String): SeriesPreferencesEntity? = database.getSeriesPreferences(seriesId)

    suspend fun getNextEpisode(currentFingerprint: String): MediaItemEntity? = withContext(Dispatchers.IO) {
        val current = database.getByFingerprint(currentFingerprint) ?: return@withContext null
        val sid = current.seriesId ?: return@withContext null
        val ordered = database.getEpisodesForSeries(sid)
        val progress = database.getAllProgressSnapshot().associateBy { it.fingerprint }
        val threshold = preferencesRepository.current().watchedThresholdPercent
        ordered.firstOrNull { candidate ->
            val p = progress[candidate.fingerprint]
            ResumePolicy.follows(
                current.season ?: 1, current.episodeEnd ?: current.episode ?: 0,
                candidate.season ?: 1, candidate.episode ?: 0
            ) && (p == null || (!p.isWatched && !p.hiddenFromContinue &&
                !ResumePolicy.isConsideredWatched(p.positionMs, p.durationMs, threshold)))
        }
    }

    suspend fun getPreviousEpisode(currentFingerprint: String): MediaItemEntity? = withContext(Dispatchers.IO) {
        val current = database.getByFingerprint(currentFingerprint) ?: return@withContext null
        val sid = current.seriesId ?: return@withContext null
        val ordered = database.getEpisodesForSeries(sid)
        val idx = ordered.indexOfFirst { it.fingerprint == currentFingerprint }
        if (idx > 0) ordered[idx - 1] else null
    }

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
            val settings = preferencesRepository.current()
            val existing = database.getProgress(fingerprint)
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
            database.upsertProgress(updated)
            database.clearNewBadge(fingerprint)
            if (effectiveDuration > 0L) database.updateDuration(fingerprint, effectiveDuration)
            if (watchedNow) restoreBaseThumbnailIfNeeded(fingerprint)

            if (recordHistory) {
                val media = database.getByFingerprint(fingerprint)
                if (media != null) {
                    val sub = if (media.isSeries && media.season != null && media.episode != null) {
                        formatSeasonEp(media.season, media.episode, media.episodeEnd)
                    } else "Movie"
                    database.deleteRecentHistoryForSameMedia(fingerprint, nowMs - 10 * 60_000L)
                    database.insertWatchHistory(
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
            val existing = database.getProgress(fingerprint)
            val media = database.getByFingerprint(fingerprint)
            val dur = existing?.durationMs?.takeIf { it > 0L } ?: media?.durationMs ?: 0L
            database.upsertProgress(
                (existing ?: WatchProgressEntity(fingerprint = fingerprint)).copy(
                    positionMs = if (watched) dur else 0L,
                    durationMs = dur,
                    isWatched = watched,
                    lastWatchedAtMs = if (watched) nowMs else (existing?.lastWatchedAtMs ?: 0L),
                    hiddenFromContinue = false
                )
            )
            if (watched) {
                database.clearNewBadge(fingerprint)
                restoreBaseThumbnailIfNeeded(fingerprint)
            }
        }
        onLocalProgressMutated?.invoke(fingerprint, !watched)
    }

    suspend fun markEarlierEpisodesWatched(seriesId: String, targetSeason: Int, targetEpisode: Int) =
        database.withTransaction {
            val nowMs = System.currentTimeMillis()
            val episodes = database.getEpisodesForSeries(seriesId)
            val earlier = episodes.filter { ep ->
                val s = ep.season ?: 1
                val e = ep.episode ?: 0
                s > 0 && (s < targetSeason || (s == targetSeason && e < targetEpisode))
            }
            for (ep in earlier) {
                val existing = database.getProgress(ep.fingerprint)
                if (existing?.isWatched == true) continue
                val dur = existing?.durationMs?.takeIf { it > 0L } ?: ep.durationMs
                database.upsertProgress(
                    (existing ?: WatchProgressEntity(fingerprint = ep.fingerprint)).copy(
                        positionMs = dur,
                        durationMs = dur,
                        isWatched = true,
                        lastWatchedAtMs = existing?.lastWatchedAtMs?.takeIf { it > 0L } ?: (nowMs - 10_000L),
                        hiddenFromContinue = false
                    )
                )
                database.clearNewBadge(ep.fingerprint)
            }
        }

    suspend fun hasEarlierUnwatchedEpisodes(seriesId: String, targetSeason: Int, targetEpisode: Int): Boolean =
        withContext(Dispatchers.IO) {
            if (targetSeason <= 0) return@withContext false
            val episodes = database.getEpisodesForSeries(seriesId)
            val earlier = episodes.filter { ep ->
                val s = ep.season ?: 1
                val e = ep.episode ?: 0
                s > 0 && (s < targetSeason || (s == targetSeason && e < targetEpisode))
            }
            if (earlier.isEmpty()) return@withContext false
            earlier.any { ep -> database.getProgress(ep.fingerprint)?.isWatched != true }
        }

    suspend fun resetProgress(fingerprint: String) {
        database.withTransaction {
            val existing = database.getProgress(fingerprint) ?: return@withTransaction
            database.upsertProgress(
                existing.copy(positionMs = 0L, isWatched = false, lastWatchedAtMs = 0L, hiddenFromContinue = false)
            )
            restoreBaseThumbnailIfNeeded(fingerprint)
        }
        onLocalProgressMutated?.invoke(fingerprint, true)
    }

    fun captureResumeThumbnailAsync(fingerprint: String, positionMs: Long, durationMs: Long) {
        if (positionMs < ThumbnailGenerator.MIN_RESUME_THUMB_POSITION_MS) return
        resumeThumbJobs[fingerprint]?.cancel()
        resumeThumbJobs[fingerprint] = repoScope.launch {
            val media = database.getByFingerprint(fingerprint) ?: return@launch
            val progress = database.getProgress(fingerprint)
            val settings = preferencesRepository.current()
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
            ) return@launch

            val capturedPath = thumbnailGenerator.captureResumeThumbnail(
                fingerprint = fingerprint,
                filePath = media.filePath,
                positionMs = positionMs,
                durationMs = effectiveDur
            ) ?: return@launch
            if (capturedPath != media.thumbnailPath) {
                database.updateThumbnailPath(fingerprint, capturedPath)
            }
        }
    }

    private suspend fun restoreBaseThumbnailIfNeeded(fingerprint: String) {
        val media = database.getByFingerprint(fingerprint) ?: return
        if (!ThumbnailGenerator.isResumeThumbnailPath(media.thumbnailPath)) return
        val basePath = thumbnailGenerator.getBaseThumbnailPath(fingerprint)
        if (basePath != null) database.updateThumbnailPath(fingerprint, basePath)
        thumbnailGenerator.clearResumeThumbnails(fingerprint)
    }

    suspend fun removeFromContinueWatching(fingerprint: String, seriesId: String?) = withContext(Dispatchers.IO) {
        if (seriesId != null) database.hideSeriesFromContinue(seriesId)
        else database.setHiddenFromContinue(fingerprint, true)
    }

    suspend fun saveMediaOverride(
        fingerprint: String,
        seriesTitle: String?,
        season: Int?,
        episode: Int?,
        episodeTitle: String?,
        forceMovie: Boolean
    ) = withContext(Dispatchers.IO) {
        database.upsertMediaOverride(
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
        val episodes = database.getEpisodesForSeries(seriesId)
        for (ep in episodes) {
            val prev = database.getMediaOverride(ep.fingerprint)
            database.upsertMediaOverride(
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

    suspend fun setSeriesCustomPoster(seriesId: String, imageFile: File) = withContext(Dispatchers.IO) {
        if (!imageFile.isFile) return@withContext
        posterDir.mkdirs()
        val previous = database.getSeries(seriesId)?.customPosterUri
        val ext = imageFile.extension.ifBlank { "jpg" }
        val dest = File(posterDir, "${seriesId}_custom_${System.currentTimeMillis()}.$ext")
        runCatching {
            imageFile.copyTo(dest, overwrite = true)
            if (dest.exists() && dest.length() > 0L) {
                database.updateCustomPoster(seriesId, dest.absolutePath)
                if (!previous.isNullOrBlank() && previous != dest.absolutePath && previous.startsWith(posterDir.absolutePath)) {
                    runCatching { File(previous).delete() }
                }
                onLocalSeriesOverrideMutated?.invoke(seriesId)
            }
        }
    }

    suspend fun clearSeriesCustomPoster(seriesId: String) = withContext(Dispatchers.IO) {
        val previous = database.getSeries(seriesId)?.customPosterUri
        database.updateCustomPoster(seriesId, null)
        if (!previous.isNullOrBlank() && previous.startsWith(posterDir.absolutePath)) {
            runCatching { File(previous).delete() }
        }
        onLocalSeriesOverrideMutated?.invoke(seriesId)
    }

    suspend fun saveSeriesSubtitlePreference(seriesId: String, language: String?, disabled: Boolean) =
        database.withTransaction {
            val existing = database.getSeriesPreferences(seriesId) ?: SeriesPreferencesEntity(seriesId = seriesId)
            database.upsertSeriesPreferences(
                existing.copy(
                    preferredSubtitleLanguage = if (disabled) null else language,
                    subtitlesDisabled = disabled
                )
            )
        }

    suspend fun saveSeriesAudioPreference(seriesId: String, language: String?) =
        database.withTransaction {
            val existing = database.getSeriesPreferences(seriesId) ?: SeriesPreferencesEntity(seriesId = seriesId)
            database.upsertSeriesPreferences(existing.copy(preferredAudioLanguage = language))
        }

    suspend fun saveEpisodeSubtitleOffset(fingerprint: String, offsetMs: Long) =
        database.withTransaction {
            val existing = database.getProgress(fingerprint) ?: WatchProgressEntity(fingerprint = fingerprint)
            database.upsertProgress(existing.copy(subtitleOffsetMs = offsetMs))
        }

    suspend fun applySubtitleOffsetToSeries(seriesId: String, offsetMs: Long) =
        database.withTransaction {
            val existingPref = database.getSeriesPreferences(seriesId) ?: SeriesPreferencesEntity(seriesId = seriesId)
            database.upsertSeriesPreferences(existingPref.copy(defaultSubtitleOffsetMs = offsetMs))
            val episodes = database.getEpisodesForSeries(seriesId)
            for (ep in episodes) {
                val prog = database.getProgress(ep.fingerprint) ?: WatchProgressEntity(fingerprint = ep.fingerprint)
                database.upsertProgress(prog.copy(subtitleOffsetMs = offsetMs))
            }
        }

    suspend fun saveEpisodeAudioDelay(fingerprint: String, delayMs: Long) =
        database.withTransaction {
            val existing = database.getProgress(fingerprint) ?: WatchProgressEntity(fingerprint = fingerprint)
            database.upsertProgress(existing.copy(audioDelayMs = delayMs))
        }

    suspend fun saveEpisodeExternalSubtitle(fingerprint: String, path: String?) =
        database.withTransaction {
            val existing = database.getProgress(fingerprint) ?: WatchProgressEntity(fingerprint = fingerprint)
            database.upsertProgress(existing.copy(externalSubtitleUri = path))
        }

    suspend fun clearWatchHistory() = database.clearWatchHistory()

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

        val movieCards = libraryMedia.filter { !it.isSeries }.map { m ->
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
        }.sortedBy { it.title.lowercase() }

        val recentlyAdded = libraryMedia.sortedByDescending { it.addedAtMs }.take(20).map { m ->
            val p = progressByFp[m.fingerprint]
            val dur = p?.durationMs?.takeIf { it > 0L } ?: m.durationMs
            val pos = p?.positionMs ?: 0L
            val sub = if (m.isSeries) {
                val code = formatSeasonEp(m.season ?: 1, m.episode ?: 1, m.episodeEnd)
                m.episodeTitle?.let { "$code · $it" } ?: code
            } else m.year?.toString() ?: "Movie"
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
                media = ep, season = s, episode = e, episodeEnd = ep.episodeEnd,
                displayCode = code, displayTitle = title, durationMs = dur, positionMs = pos,
                progressFraction = if (watched) 1f else if (dur > 0L) (pos.toFloat() / dur).coerceIn(0f, 1f) else 0f,
                isWatched = watched, isNew = ep.isNew, isNextToWatch = ep.fingerprint == nextFp,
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
            if (path.startsWith("http://") || path.startsWith("https://")) return true
            return fileExists(path)
        }

        private fun isTmdbArtworkPath(path: String, tmdbId: Int?): Boolean {
            val normalized = path.replace('\\', '/')
            if (normalized.contains("/tmdb_cache/")) return true
            return tmdbId != null && !normalized.contains("/thumbnails/")
        }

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

        fun formatSeasonEp(season: Int, episode: Int, episodeEnd: Int? = null): String = when {
            season == 0 -> "Special $episode"
            episodeEnd != null && episodeEnd > episode -> "S$season · E$episode–E$episodeEnd"
            else -> "S$season · E$episode"
        }

        fun formatCompactCode(season: Int, episode: Int, episodeEnd: Int? = null): String = when {
            season == 0 -> "Special $episode"
            episodeEnd != null && episodeEnd > episode -> "S${season}E$episode-E$episodeEnd"
            else -> "S${season}E$episode"
        }

        fun formatDurationShort(ms: Long): String {
            val totalMin = (ms / 60_000L).toInt()
            if (totalMin <= 0) return ""
            val h = totalMin / 60
            val m = totalMin % 60
            return if (h > 0) "${h}h ${m}m" else "${m}m"
        }
    }
}
