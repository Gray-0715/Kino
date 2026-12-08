package com.kino.desktop.data.scanner

import com.kino.desktop.data.local.KinoDatabase
import com.kino.desktop.data.local.MediaItemEntity
import com.kino.desktop.data.local.MediaOverrideEntity
import com.kino.desktop.data.local.SeriesEntity
import com.kino.desktop.data.preferences.UserPreferencesRepository
import com.kino.desktop.domain.logic.ResumePolicy
import com.kino.desktop.domain.parser.FilenameParser
import com.kino.desktop.domain.parser.FolderSequenceResolver
import com.kino.desktop.domain.parser.ParsedMediaInfo
import com.kino.desktop.domain.parser.RawVideoFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.file.FileVisitOption
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.util.EnumSet
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

data class ScanStatus(
    val isScanning: Boolean = false,
    val scannedCount: Int = 0,
    val totalCount: Int = 0,
    val lastScanAtMs: Long = 0L
)

private data class DiscoveredFile(
    val uri: String,
    val filePath: String,
    val fileName: String,
    val parentPath: String,
    val parentFolderName: String?,
    val grandParentFolderName: String?,
    val sizeBytes: Long,
    val lastModifiedMs: Long
)

class LibraryScanner(
    private val database: KinoDatabase,
    private val preferencesRepository: UserPreferencesRepository,
    private val thumbnailGenerator: ThumbnailGenerator
) {
    private val scanMutex = Mutex()
    private val thumbnailMutex = Mutex()
    private val _scanStatus = MutableStateFlow(ScanStatus())
    val scanStatus: StateFlow<ScanStatus> = _scanStatus.asStateFlow()

    suspend fun scanLibrary(generateThumbnails: Boolean = true): Int = withContext(Dispatchers.IO) {
        val entities = scanMutex.withLock {
            try {
                val nowMs = System.currentTimeMillis()
                _scanStatus.value = ScanStatus(isScanning = true, scannedCount = 0, totalCount = 0)

                val settings = preferencesRepository.current()
                val discovered = mutableListOf<DiscoveredFile>()
                var complete = true

                for (folderPath in settings.libraryFolders) {
                    val dir = File(folderPath)
                    if (dir.exists() && dir.isDirectory) {
                        if (!walkDirectory(dir, discovered)) complete = false
                    } else if (dir.parentFile?.canRead() != true) {
                        complete = false
                    }
                }

                val uniqueDiscovered = discovered.distinctBy { it.filePath.lowercase(Locale.ROOT) }
                _scanStatus.value = ScanStatus(isScanning = true, scannedCount = 0, totalCount = uniqueDiscovered.size)

                val existingAll = database.getAllSnapshot()
                val existingByPath = existingAll.filter { !it.filePath.isNullOrBlank() }
                    .associateBy { it.filePath!!.lowercase(Locale.ROOT) }

                val fpSemaphore = Semaphore(4)
                val scannedCounter = AtomicInteger(0)
                val hadFingerprintFailure = AtomicBoolean(false)
                val candidates: List<Pair<String, DiscoveredFile>> = coroutineScope {
                    uniqueDiscovered.map { file ->
                        async(Dispatchers.IO) {
                            ensureActive()
                            val cached = existingByPath[file.filePath.lowercase(Locale.ROOT)]
                            val fp = if (cached != null && cached.missingSinceMs == null && file.lastModifiedMs > 0 &&
                                cached.fileSizeBytes == file.sizeBytes &&
                                cached.lastModifiedMs == file.lastModifiedMs
                            ) {
                                cached.fingerprint
                            } else {
                                fpSemaphore.withPermit {
                                    VideoFingerprinter.fingerprintFile(File(file.filePath))
                                }
                            }
                            val done = scannedCounter.incrementAndGet()
                            if (done % 50 == 0 || done == uniqueDiscovered.size) {
                                _scanStatus.value = _scanStatus.value.copy(scannedCount = done)
                            }
                            if (fp != null) {
                                fp to file
                            } else {
                                hadFingerprintFailure.set(true)
                                null
                            }
                        }
                    }.awaitAll().filterNotNull()
                }
                if (hadFingerprintFailure.get()) complete = false

                val legacyUris = database.getAllProgressSnapshot().associate { it.fingerprint to "" } +
                    existingAll.associate { it.fingerprint to it.uri }
                val ids = VideoFingerprinter.preferExistingIds(candidates.map { it.first to it.second.uri }, legacyUris)
                val fingerprinted = candidates.map { (fp, file) -> ids.getValue(fp) to file }.distinctBy { it.first }

                val rawFiles = fingerprinted.map { (fp, d) ->
                    RawVideoFile(
                        id = fp,
                        fileName = d.fileName,
                        parentPath = d.parentPath,
                        parentFolderName = d.parentFolderName,
                        grandParentFolderName = d.grandParentFolderName,
                        lastModifiedMs = d.lastModifiedMs
                    )
                }
                val resolvedMap = FolderSequenceResolver.resolveAll(rawFiles).associate { it.raw.id to it.parsed }

                val indexed = database.withTransaction {
                    val existingByFingerprint = database.getAllSnapshot().associateBy { it.fingerprint }
                    val overrides = database.getAllOverridesSnapshot().associateBy { it.fingerprint }
                    val entities = mutableListOf<MediaItemEntity>()
                    val seenFingerprints = mutableSetOf<String>()
                    val isFirstScanEver = existingByFingerprint.isEmpty()

                    for ((fp, file) in fingerprinted) {
                        if (!seenFingerprints.add(fp)) continue
                        val existing = existingByFingerprint[fp]
                        val parsed = resolvedMap.getValue(fp)
                        val override = overrides[fp]
                        val effective = applyOverride(parsed, override)
                        val seriesId = if (effective.isSeries) {
                            FolderSequenceResolver.seriesId(effective.seriesTitle, effective.year)
                        } else null

                        entities.add(
                            MediaItemEntity(
                                fingerprint = fp,
                                uri = file.uri,
                                filePath = file.filePath,
                                fileName = file.fileName,
                                parentFolderPath = file.parentPath,
                                fileSizeBytes = file.sizeBytes,
                                lastModifiedMs = file.lastModifiedMs,
                                durationMs = existing?.durationMs ?: 0L,
                                width = existing?.width ?: 0,
                                height = existing?.height ?: 0,
                                videoCodec = existing?.videoCodec,
                                audioCodec = existing?.audioCodec,
                                isHdr = existing?.isHdr ?: false,
                                isSeries = effective.isSeries,
                                seriesId = seriesId,
                                seriesTitle = effective.seriesTitle,
                                season = effective.season,
                                episode = effective.episode,
                                episodeEnd = effective.episodeEnd,
                                episodeTitle = effective.episodeTitle,
                                year = effective.year,
                                isSpecial = effective.isSpecial,
                                inferredSequence = effective.inferredSequence,
                                thumbnailPath = existing?.thumbnailPath,
                                addedAtMs = existing?.addedAtMs ?: nowMs,
                                isNew = existing?.isNew ?: (!isFirstScanEver),
                                missingSinceMs = null,
                                isExternalAdHoc = false
                            )
                        )
                    }

                    entities.filter { existingByFingerprint[it.fingerprint] != it }.chunked(250).forEach { chunk ->
                        database.upsertMediaAll(chunk)
                    }

                    if (complete) {
                        val missing = existingByFingerprint.values
                            .filter { !it.isExternalAdHoc && it.missingSinceMs == null && it.fingerprint !in seenFingerprints }
                            .map { it.fingerprint }
                        missing.chunked(250).forEach { database.markMissing(it, nowMs) }
                        val cutoff = nowMs - ResumePolicy.ORPHAN_RETENTION_DAYS * ResumePolicy.MILLIS_PER_DAY
                        database.purgeExpiredMissing(cutoff)
                        database.purgeOrphanedProgress(cutoff)
                    }

                    syncSeriesTable(database.getActiveLibrarySnapshot(), nowMs, existingByFingerprint)
                    entities
                }

                _scanStatus.value = ScanStatus(
                    isScanning = false,
                    scannedCount = indexed.size,
                    totalCount = indexed.size,
                    lastScanAtMs = System.currentTimeMillis()
                )
                indexed
            } finally {
                _scanStatus.value = _scanStatus.value.copy(isScanning = false)
            }
        }

        if (generateThumbnails) thumbnailMutex.withLock {
            val needsThumbRefresh = preferencesRepository.getThumbnailCacheVersion() < ThumbnailGenerator.THUMBNAIL_CACHE_VERSION
            val watchedThreshold = preferencesRepository.current().watchedThresholdPercent
            val progressByFp = database.getAllProgressSnapshot().associateBy { it.fingerprint }
            val activeItems = database.getActiveLibrarySnapshot()

            fun inProgressPositionMs(item: MediaItemEntity): Long? {
                val p = progressByFp[item.fingerprint] ?: return null
                if (p.isWatched || p.positionMs < ThumbnailGenerator.MIN_RESUME_THUMB_POSITION_MS) return null
                val dur = p.durationMs.takeIf { it > 0L } ?: item.durationMs
                if (ResumePolicy.isConsideredWatched(p.positionMs, dur, watchedThreshold)) return null
                return p.positionMs
            }

            fun needsResumeCapture(item: MediaItemEntity, stoppedPosMs: Long): Boolean {
                val currentPath = item.thumbnailPath
                if (currentPath == null || !File(currentPath).exists()) return true
                val capturedSec = ThumbnailGenerator.resumeThumbnailPositionSec(currentPath) ?: return true
                return kotlin.math.abs(capturedSec - (stoppedPosMs / 1000L)) > 3L
            }

            val needingThumbs = activeItems.filter { item ->
                val stoppedPosMs = inProgressPositionMs(item)
                val baseMissing = thumbnailGenerator.getBaseThumbnailPath(item.fingerprint) == null
                val currentMissing = item.thumbnailPath == null || !File(item.thumbnailPath).exists()
                val resumeNeeded = stoppedPosMs != null && needsResumeCapture(item, stoppedPosMs)
                val baseNeeded = baseMissing || (needsThumbRefresh && !ThumbnailGenerator.isCurrentVersionPath(item.thumbnailPath) && stoppedPosMs == null)
                currentMissing || item.durationMs <= 0L || baseNeeded || resumeNeeded
            }

            val thumbSemaphore = Semaphore(3)
            for (batch in needingThumbs.chunked(9)) {
                val results = coroutineScope {
                    batch.map { item ->
                        async(Dispatchers.IO) {
                            thumbSemaphore.withPermit {
                                ensureActive()
                                val baseMissing = thumbnailGenerator.getBaseThumbnailPath(item.fingerprint) == null
                                val refreshBase = baseMissing || (needsThumbRefresh && !ThumbnailGenerator.isCurrentVersionPath(item.thumbnailPath))
                                val baseResult = thumbnailGenerator.getOrCreateThumbnail(
                                    fingerprint = item.fingerprint,
                                    filePath = item.filePath,
                                    knownDurationMs = item.durationMs,
                                    season = item.season,
                                    episode = item.episode,
                                    forceRefresh = refreshBase
                                )
                                val effectiveDuration = item.durationMs.takeIf { it > 0L } ?: baseResult.durationMs
                                val stoppedPosMs = inProgressPositionMs(item)
                                val resumePath = if (stoppedPosMs != null && needsResumeCapture(item, stoppedPosMs)) {
                                    thumbnailGenerator.captureResumeThumbnail(
                                        fingerprint = item.fingerprint,
                                        filePath = item.filePath,
                                        positionMs = stoppedPosMs,
                                        durationMs = effectiveDuration
                                    )
                                } else if (stoppedPosMs != null && ThumbnailGenerator.isResumeThumbnailPath(item.thumbnailPath) &&
                                    item.thumbnailPath != null && File(item.thumbnailPath).exists()
                                ) {
                                    item.thumbnailPath
                                } else null
                                Triple(item, baseResult, resumePath)
                            }
                        }
                    }.awaitAll()
                }
                database.withTransaction {
                    for ((item, result, resumePath) in results) {
                        val current = database.getByFingerprint(item.fingerprint) ?: continue
                        if (current.uri != item.uri || current.missingSinceMs != null) continue
                        val preferredThumb = resumePath ?: result.thumbnailPath ?: current.thumbnailPath
                        val updated = current.copy(
                            thumbnailPath = preferredThumb,
                            durationMs = current.durationMs.takeIf { it > 0L } ?: result.durationMs,
                            width = result.width.takeIf { it > 0 } ?: current.width,
                            height = result.height.takeIf { it > 0 } ?: current.height,
                            videoCodec = result.videoCodec ?: current.videoCodec,
                            audioCodec = result.audioCodec ?: current.audioCodec,
                            isHdr = result.isHdr || current.isHdr
                        )
                        if (updated != current) database.upsertMedia(updated)
                        if (current.seriesId != null && result.thumbnailPath != null) {
                            val series = database.getSeries(current.seriesId)
                            if (series != null) {
                                val isAutoPoster = series.posterPath == null ||
                                    (series.tmdbId == null && series.posterPath.replace('\\', '/').contains("/thumbnails/") &&
                                        !ThumbnailGenerator.isCurrentVersionPath(series.posterPath))
                                val isAutoBackdrop = series.backdropPath == null ||
                                    (series.tmdbId == null && series.backdropPath.replace('\\', '/').contains("/thumbnails/") &&
                                        !ThumbnailGenerator.isCurrentVersionPath(series.backdropPath))
                                if (isAutoPoster || isAutoBackdrop) {
                                    database.upsertSeries(
                                        series.copy(
                                            posterPath = if (isAutoPoster) result.thumbnailPath else series.posterPath,
                                            backdropPath = if (isAutoBackdrop) result.thumbnailPath else series.backdropPath
                                        )
                                    )
                                }
                            }
                        }
                    }
                }
            }
            if (needsThumbRefresh) {
                preferencesRepository.setThumbnailCacheVersion(ThumbnailGenerator.THUMBNAIL_CACHE_VERSION)
            }
        }
        entities.size
    }

    suspend fun reapplyOverrideFor(fingerprint: String) = reapplyOverridesFor(listOf(fingerprint))

    suspend fun reapplyOverridesFor(fingerprints: List<String>) = database.withTransaction {
        val previous = database.getAllSnapshot().associateBy { it.fingerprint }
        for (fingerprint in fingerprints) {
            val item = previous[fingerprint] ?: continue
            val override = database.getMediaOverride(fingerprint)
            val parentFile = item.filePath?.let { File(it).parentFile }
            val parsed = if (parentFile == null || item.inferredSequence) {
                ParsedMediaInfo(
                    item.seriesTitle, item.seriesTitle, item.episodeTitle, item.season,
                    item.episode, item.episodeEnd, item.year, item.isSpecial, item.isSeries,
                    inferredSequence = item.inferredSequence
                )
            } else {
                FilenameParser.parse(item.fileName, parentFile.name, parentFile.parentFile?.name)
            }
            val effective = applyOverride(parsed, override)
            database.upsertMedia(
                item.copy(
                    isSeries = effective.isSeries,
                    seriesId = if (effective.isSeries) FolderSequenceResolver.seriesId(effective.seriesTitle, effective.year) else null,
                    seriesTitle = effective.seriesTitle,
                    season = effective.season,
                    episode = effective.episode,
                    episodeEnd = effective.episodeEnd,
                    episodeTitle = effective.episodeTitle,
                    isSpecial = effective.isSpecial,
                    inferredSequence = effective.inferredSequence
                )
            )
        }
        syncSeriesTable(database.getActiveLibrarySnapshot(), System.currentTimeMillis(), previous)
    }

    suspend fun resolveOrCreateAdHocMedia(file: File): MediaItemEntity? = withContext(Dispatchers.IO) {
        if (!file.isFile || !file.canRead()) return@withContext null
        val sampledId = VideoFingerprinter.fingerprintFile(file) ?: return@withContext null
        val sizeBytes = file.length()
        val displayName = file.name
        val parsed = FilenameParser.parse(
            fileName = displayName,
            parentFolderName = file.parentFile?.name,
            grandParentFolderName = file.parentFile?.parentFile?.name
        )
        val playbackUri = file.toURI().toString()
        val legacy = VideoFingerprinter.legacyId(sampledId)
        val prior = database.getByFingerprint(legacy)
        val compatible = prior != null && (prior.uri == playbackUri || prior.missingSinceMs != null ||
            prior.filePath?.let { !File(it).exists() || VideoFingerprinter.fingerprintFile(File(it)) == sampledId } == true)

        database.withTransaction {
            val existing = database.getByFingerprint(sampledId)
                ?: if (compatible) database.getByFingerprint(legacy) else null
            if (existing != null) {
                if (!existing.isExternalAdHoc && existing.missingSinceMs == null &&
                    (existing.uri == playbackUri || existing.filePath?.let { File(it).canRead() } == true)
                ) {
                    return@withTransaction existing
                }
                val updated = existing.copy(
                    uri = playbackUri,
                    filePath = file.absolutePath,
                    fileName = displayName,
                    parentFolderPath = file.parentFile?.absolutePath ?: existing.parentFolderPath,
                    missingSinceMs = null,
                    isExternalAdHoc = existing.isExternalAdHoc || existing.missingSinceMs != null
                )
                database.upsertMedia(updated)
                return@withTransaction updated
            }
            val entity = MediaItemEntity(
                fingerprint = sampledId,
                uri = playbackUri,
                filePath = file.absolutePath,
                fileName = displayName,
                parentFolderPath = file.parentFile?.absolutePath ?: "external",
                fileSizeBytes = sizeBytes,
                lastModifiedMs = file.lastModified(),
                isSeries = false,
                seriesId = null,
                seriesTitle = parsed.displayTitle.ifBlank { FilenameParser.stripExtension(displayName) },
                season = parsed.season,
                episode = parsed.episode,
                episodeTitle = parsed.episodeTitle,
                year = parsed.year,
                addedAtMs = System.currentTimeMillis(),
                isNew = false,
                missingSinceMs = null,
                isExternalAdHoc = true
            )
            database.upsertMedia(entity)
            entity
        }
    }

    private suspend fun syncSeriesTable(
        items: List<MediaItemEntity>,
        nowMs: Long,
        previous: Map<String, MediaItemEntity>
    ) {
        val existingSeries = database.getAllSeriesSnapshot().associateBy { it.seriesId }
        val grouped = items.filter { it.isSeries && it.seriesId != null }.groupBy { it.seriesId!! }
        val destinations = items.groupBy { previous[it.fingerprint]?.seriesId }
            .mapValues { (_, eps) -> eps.mapNotNull { it.seriesId }.distinct() }

        val toUpsert = grouped.mapNotNull { (sid, eps) ->
            val oldId = eps.mapNotNull { previous[it.fingerprint]?.seriesId }.distinct().singleOrNull()
                ?.takeIf { it != sid && destinations[it]?.singleOrNull() == sid }
            if (oldId != null && database.getSeriesPreferences(sid) == null) {
                database.getSeriesPreferences(oldId)?.let { database.upsertSeriesPreferences(it.copy(seriesId = sid)) }
            }
            val prev = existingSeries[sid] ?: oldId?.let { existingSeries[it] }
            val title = eps.first().seriesTitle
            val year = eps.firstNotNullOfOrNull { it.year } ?: prev?.year
            val defaultThumb = eps
                .sortedWith(compareBy<MediaItemEntity> { it.season ?: 1 }.thenBy { it.episode ?: 0 })
                .firstNotNullOfOrNull { it.thumbnailPath }
            SeriesEntity(
                seriesId = sid,
                title = title,
                posterPath = prev?.posterPath ?: defaultThumb,
                backdropPath = prev?.backdropPath ?: defaultThumb,
                customPosterUri = prev?.customPosterUri,
                overview = prev?.overview,
                year = year,
                tmdbId = prev?.tmdbId,
                updatedAtMs = prev?.updatedAtMs ?: nowMs
            ).takeIf { it != existingSeries[sid] }?.copy(updatedAtMs = nowMs)
        }
        if (toUpsert.isNotEmpty()) database.upsertSeriesAll(toUpsert)
        database.deleteEmptySeries()
    }

    private fun applyOverride(parsed: ParsedMediaInfo, override: MediaOverrideEntity?): ParsedMediaInfo {
        if (override == null) return parsed
        if (override.forceMovie) {
            val title = override.customSeriesTitle?.takeIf { it.isNotBlank() } ?: parsed.displayTitle
            return parsed.copy(
                seriesTitle = title, displayTitle = title, isSeries = false,
                season = null, episode = null, episodeEnd = null, episodeTitle = null,
                inferredSequence = false, isSpecial = false
            )
        }
        val title = override.customSeriesTitle?.takeIf { it.isNotBlank() } ?: parsed.seriesTitle
        val season = override.customSeason ?: parsed.season
        val ep = override.customEpisode ?: parsed.episode
        val isSeries = parsed.isSeries || season != null || ep != null
        return parsed.copy(
            seriesTitle = title,
            displayTitle = title,
            season = if (isSeries) (season ?: 1) else null,
            episode = if (isSeries) (ep ?: 1) else null,
            episodeEnd = parsed.episodeEnd?.takeIf { ep == parsed.episode },
            inferredSequence = parsed.inferredSequence && override.customEpisode == null,
            episodeTitle = override.customEpisodeTitle?.takeIf { it.isNotBlank() } ?: parsed.episodeTitle,
            isSeries = isSeries,
            isSpecial = (season == 0)
        )
    }

    /**
     * Walks directory trees using NIO BasicFileAttributes so Windows NTFS reads file type,
     * size, and lastModifiedTime in a single FindNextFile syscall instead of 4 per file.
     */
    private fun walkDirectory(dir: File, out: MutableList<DiscoveredFile>, maxDepth: Int = 8): Boolean {
        val rootPath = runCatching { dir.toPath() }.getOrNull() ?: return false
        var complete = true
        runCatching {
            Files.walkFileTree(
                rootPath,
                EnumSet.noneOf(FileVisitOption::class.java),
                maxDepth + 1,
                object : SimpleFileVisitor<Path>() {
                    override fun preVisitDirectory(current: Path, attrs: BasicFileAttributes): FileVisitResult {
                        if (current == rootPath) return FileVisitResult.CONTINUE
                        val name = current.fileName?.toString() ?: return FileVisitResult.SKIP_SUBTREE
                        if (name.startsWith(".")) return FileVisitResult.SKIP_SUBTREE
                        val lower = name.lowercase(Locale.ROOT)
                        if (lower == "thumbnails" || lower == "subs" || lower == "subtitles" ||
                            lower == "\$recycle.bin" || lower == "system volume information"
                        ) {
                            return FileVisitResult.SKIP_SUBTREE
                        }
                        return FileVisitResult.CONTINUE
                    }

                    override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                        if (!attrs.isRegularFile) return FileVisitResult.CONTINUE
                        val name = file.fileName?.toString() ?: return FileVisitResult.CONTINUE
                        if (name.startsWith(".") || !FilenameParser.isVideoFile(name)) return FileVisitResult.CONTINUE
                        val size = attrs.size()
                        if (size < 16 * 1024L) return FileVisitResult.CONTINUE
                        val parent = file.parent
                        val grandParent = parent?.parent
                        out.add(
                            DiscoveredFile(
                                uri = file.toUri().toString(),
                                filePath = file.toAbsolutePath().toString(),
                                fileName = name,
                                parentPath = parent?.toAbsolutePath()?.toString() ?: "",
                                parentFolderName = parent?.fileName?.toString(),
                                grandParentFolderName = grandParent?.fileName?.toString(),
                                sizeBytes = size,
                                lastModifiedMs = attrs.lastModifiedTime().toMillis()
                            )
                        )
                        return FileVisitResult.CONTINUE
                    }

                    override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult {
                        complete = false
                        return FileVisitResult.CONTINUE
                    }
                }
            )
        }.onFailure {
            complete = false
        }
        return complete
    }
}
