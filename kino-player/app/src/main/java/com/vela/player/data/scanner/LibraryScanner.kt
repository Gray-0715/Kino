package com.vela.player.data.scanner

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.room.withTransaction
import com.vela.player.data.local.VelaDatabase
import com.vela.player.domain.parser.ParsedMediaInfo
import kotlinx.coroutines.ensureActive
import com.vela.player.data.local.dao.MediaDao
import com.vela.player.data.local.dao.MediaOverrideDao
import com.vela.player.data.local.dao.SeriesDao
import com.vela.player.data.local.dao.WatchProgressDao
import com.vela.player.data.local.entity.MediaItemEntity
import com.vela.player.data.local.entity.MediaOverrideEntity
import com.vela.player.data.local.entity.SeriesEntity
import com.vela.player.data.preferences.UserPreferencesRepository
import com.vela.player.domain.logic.ResumePolicy
import com.vela.player.domain.parser.FilenameParser
import com.vela.player.domain.parser.FolderSequenceResolver
import com.vela.player.domain.parser.RawVideoFile
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

data class ScanStatus(
    val isScanning: Boolean = false,
    val scannedCount: Int = 0,
    val totalCount: Int = 0,
    val lastScanAtMs: Long = 0L
)

private data class DiscoveredFile(
    val uri: String,
    val filePath: String?,
    val fileName: String,
    val parentPath: String,
    val parentFolderName: String?,
    val grandParentFolderName: String?,
    val sizeBytes: Long,
    val lastModifiedMs: Long
)

@Singleton
class LibraryScanner @Inject constructor(
    @ApplicationContext private val context: Context,
    private val database: VelaDatabase,
    private val mediaDao: MediaDao,
    private val seriesDao: SeriesDao,
    private val watchProgressDao: WatchProgressDao,
    private val mediaOverrideDao: MediaOverrideDao,
    private val preferencesRepository: UserPreferencesRepository,
    private val thumbnailGenerator: ThumbnailGenerator
) {
    private val scanMutex = Mutex()
    private val thumbnailMutex = Mutex()
    private val _scanStatus = MutableStateFlow(ScanStatus())
    val scanStatus: StateFlow<ScanStatus> = _scanStatus.asStateFlow()

    fun hasAllFilesAccess(): Boolean {
        return Environment.isExternalStorageManager()
    }

    /**
     * Runs a fast, incremental background scan across selected folders (All Files Access)
     * or SAF DocumentFile trees. Handles 2,000+ files cleanly without blocking the UI.
     */
    suspend fun scanLibrary(generateThumbnails: Boolean = true): Int = withContext(Dispatchers.IO) {
        val entities = scanMutex.withLock {
            try {
                val nowMs = System.currentTimeMillis()
                _scanStatus.value = ScanStatus(isScanning = true, scannedCount = 0, totalCount = 0)

                val settings = preferencesRepository.settingsFlow.first()
                val discovered = mutableListOf<DiscoveredFile>()

                // 1. Direct filesystem scan when All Files Access is granted
                val directAccess = hasAllFilesAccess()
                var complete = true
                if (directAccess) {
                    for (folderPath in settings.libraryFolders) {
                        val dir = File(folderPath)
                        if (dir.exists() && dir.isDirectory) {
                            if (!walkDirectory(dir, discovered)) complete = false
                        } else if (dir.parentFile?.canRead() != true) {
                            complete = false
                        }
                    }
                }

                // 2. SAF tree scan (fallback or additional folders)
                for (treeUriStr in settings.safFolderUris) {
                    runCatching {
                        val tree = Uri.parse(treeUriStr)
                        val root = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
                        walkDocumentTree(root, queryDisplayName(root), null, discovered)
                    }.onFailure { complete = false }
                }

                // 3. Fallback MediaStore scan if no All Files Access and no SAF folders yet
                if (discovered.isEmpty() && !directAccess && settings.safFolderUris.isEmpty()) {
                    complete = false // Android may expose only a partial selection.
                    scanViaMediaStore(settings.libraryFolders, discovered)
                }

                // Deduplicate by canonical path or URI
                val uniqueDiscovered = discovered.distinctBy { it.filePath ?: it.uri }
                _scanStatus.value = ScanStatus(isScanning = true, scannedCount = 0, totalCount = uniqueDiscovered.size)

                // Snapshot existing DB records for incremental fingerprinting
                val existingAll = mediaDao.getAllSnapshot()
                val existingByPath = existingAll.filter { !it.filePath.isNullOrBlank() }.associateBy { it.filePath!! }
                val existingByUri = existingAll.associateBy { it.uri }

                // Compute fingerprints incrementally (unchanged path+size+mtime reuses cached fingerprint!)
                val candidates = mutableListOf<Pair<String, DiscoveredFile>>()
                uniqueDiscovered.forEachIndexed { idx, file ->
                    ensureActive()
                    val cached = file.filePath?.let { existingByPath[it] } ?: existingByUri[file.uri]
                    val fp = if (cached != null && cached.missingSinceMs == null && file.lastModifiedMs > 0 &&
                        cached.fileSizeBytes == file.sizeBytes &&
                        cached.lastModifiedMs == file.lastModifiedMs
                    ) {
                        cached.fingerprint
                    } else {
                        computeFingerprint(file)
                    }

                    if (fp != null) {
                        candidates.add(fp to if (file.sizeBytes < 0L) file.copy(sizeBytes = fp.substringBefore('_').toLong()) else file)
                    } else {
                        complete = false
                    }
                    if (idx % 50 == 0) {
                        _scanStatus.value = _scanStatus.value.copy(scannedCount = idx + 1)
                    }
                }

                // Preserve the original primary key for upgraded libraries and restored v1 backups.
                // If a legacy ID could refer to multiple variants, only the old path can claim it.
                val legacyUris = watchProgressDao.getAllSnapshot().associate { it.fingerprint to "" } +
                    existingAll.associate { it.fingerprint to it.uri }
                val ids = VideoFingerprinter.preferExistingIds(candidates.map { it.first to it.second.uri }, legacyUris)
                val fingerprinted = candidates.map { (fp, file) -> ids.getValue(fp) to file }.distinctBy { it.first }

                // Parse each unique file exactly once, using the same path we'll store.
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
                    // Snapshot after slow file I/O so player updates and edits cannot be overwritten.
                    val existingByFingerprint = mediaDao.getAllSnapshot().associateBy { it.fingerprint }
                    val overrides = mediaOverrideDao.getAllSnapshot().associateBy { it.fingerprint }
                    // Build entities, applying user overrides so edits ALWAYS survive rescans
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
                        } else {
                            null
                        }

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
                                // Show "New" badge on newly discovered episodes after initial scan
                                isNew = existing?.isNew ?: (!isFirstScanEver),
                                missingSinceMs = null,
                                isExternalAdHoc = false
                            )
                        )
                    }

                    // Upsert in chunks of 250 so Room transactions stay snappy even for 2,000+ files
                    entities.filter { existingByFingerprint[it.fingerprint] != it }.chunked(250).forEach { chunk ->
                        mediaDao.upsertAll(chunk)
                    }

                    // An unavailable provider or revoked access is not evidence of deletion.
                    val authoritative = complete && (directAccess == hasAllFilesAccess()) &&
                        (directAccess || existingByFingerprint.values.none { !it.isExternalAdHoc && it.filePath != null })
                    if (authoritative) {
                        val missing = existingByFingerprint.values
                            .filter { !it.isExternalAdHoc && it.missingSinceMs == null && it.fingerprint !in seenFingerprints }
                            .map { it.fingerprint }
                        missing.chunked(250).forEach { mediaDao.markMissing(it, nowMs) }
                        val cutoff = nowMs - ResumePolicy.ORPHAN_RETENTION_DAYS * ResumePolicy.MILLIS_PER_DAY
                        mediaDao.purgeExpiredMissing(cutoff)
                        watchProgressDao.purgeOrphanedProgress(cutoff)
                    }

                    syncSeriesTable(mediaDao.getActiveLibrarySnapshot(), nowMs, existingByFingerprint)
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

        // The long thumbnail pass must not lock out a rescan or edits. Batch Room
        // invalidations so Home and Library don't rebuild the entire list per frame.
        if (generateThumbnails) thumbnailMutex.withLock {
            val needsThumbRefresh = preferencesRepository.getThumbnailCacheVersion() < ThumbnailGenerator.THUMBNAIL_CACHE_VERSION
            val watchedThreshold = preferencesRepository.settingsFlow.first().watchedThresholdPercent
            val progressByFp = watchProgressDao.getAllSnapshot().associateBy { it.fingerprint }
            val activeItems = mediaDao.getActiveLibrarySnapshot()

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
            for (batch in needingThumbs.chunked(16)) {
                val results = batch.map { item ->
                    ensureActive()
                    val baseMissing = thumbnailGenerator.getBaseThumbnailPath(item.fingerprint) == null
                    val refreshBase = baseMissing || (needsThumbRefresh && !ThumbnailGenerator.isCurrentVersionPath(item.thumbnailPath))
                    val baseResult = thumbnailGenerator.getOrCreateThumbnail(
                        fingerprint = item.fingerprint,
                        uriString = item.uri,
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
                            uriString = item.uri,
                            filePath = item.filePath,
                            positionMs = stoppedPosMs,
                            durationMs = effectiveDuration
                        )
                    } else if (stoppedPosMs != null && ThumbnailGenerator.isResumeThumbnailPath(item.thumbnailPath) &&
                        item.thumbnailPath != null && File(item.thumbnailPath).exists()
                    ) {
                        item.thumbnailPath
                    } else {
                        null
                    }
                    Triple(item, baseResult, resumePath)
                }
                database.withTransaction {
                    for ((item, result, resumePath) in results) {
                        val current = mediaDao.getByFingerprint(item.fingerprint) ?: continue
                        if (current.uri != item.uri || current.missingSinceMs != null) continue
                        val preferredThumb = resumePath ?: result.thumbnailPath ?: current.thumbnailPath
                        val updated = current.copy(
                            thumbnailPath = preferredThumb,
                            durationMs = current.durationMs.takeIf { it > 0L } ?: result.durationMs,
                            width = result.width.takeIf { it > 0 } ?: current.width,
                            height = result.height.takeIf { it > 0 } ?: current.height,
                            videoCodec = result.videoCodec ?: current.videoCodec,
                            audioCodec = result.audioCodec ?: current.audioCodec
                        )
                        if (updated != current) mediaDao.upsert(updated)
                        if (current.seriesId != null && result.thumbnailPath != null) {
                            val series = seriesDao.getSeries(current.seriesId)
                            if (series != null) {
                                // Only update auto-extracted local frame fallbacks; never overwrite custom covers or TMDB artwork.
                                val isAutoPoster = series.posterPath == null ||
                                    (series.tmdbId == null && series.posterPath.replace('\\', '/').contains("/thumbnails/") &&
                                        !ThumbnailGenerator.isCurrentVersionPath(series.posterPath))
                                val isAutoBackdrop = series.backdropPath == null ||
                                    (series.tmdbId == null && series.backdropPath.replace('\\', '/').contains("/thumbnails/") &&
                                        !ThumbnailGenerator.isCurrentVersionPath(series.backdropPath))
                                if (isAutoPoster || isAutoBackdrop) {
                                    seriesDao.upsert(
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

    /**
     * Re-applies user overrides immediately after an edit in the Edit sheet, without waiting for a full disk scan.
     */
    suspend fun reapplyOverrideFor(fingerprint: String) = reapplyOverridesFor(listOf(fingerprint))

    suspend fun reapplyOverridesFor(fingerprints: List<String>) = database.withTransaction {
        val previous = mediaDao.getAllSnapshot().associateBy { it.fingerprint }
        for (fingerprint in fingerprints) {
            val item = previous[fingerprint] ?: continue
            val override = mediaOverrideDao.get(fingerprint)
            val parentFile = item.filePath?.let { File(it).parentFile }
            val parsed = if (parentFile == null || item.inferredSequence) {
                ParsedMediaInfo(item.seriesTitle, item.seriesTitle, item.episodeTitle, item.season,
                    item.episode, item.episodeEnd, item.year, item.isSpecial, item.isSeries,
                    inferredSequence = item.inferredSequence)
            } else {
                FilenameParser.parse(item.fileName, parentFile.name, parentFile.parentFile?.name)
            }
            val effective = applyOverride(parsed, override)
            mediaDao.upsert(item.copy(
                isSeries = effective.isSeries,
                seriesId = if (effective.isSeries) FolderSequenceResolver.seriesId(effective.seriesTitle, effective.year) else null,
                seriesTitle = effective.seriesTitle,
                season = effective.season,
                episode = effective.episode,
                episodeEnd = effective.episodeEnd,
                episodeTitle = effective.episodeTitle,
                isSpecial = effective.isSpecial,
                inferredSequence = effective.inferredSequence
            ))
        }
        syncSeriesTable(mediaDao.getActiveLibrarySnapshot(), System.currentTimeMillis(), previous)
    }

    /**
     * Registers or matches an external video opened via "Open with" (ACTION_VIEW with content:// or file://).
     * If its fingerprint matches an existing library item, returns that library item so progress syncs seamlessly!
     */
    suspend fun resolveOrCreateAdHocMedia(uri: Uri): MediaItemEntity? = withContext(Dispatchers.IO) {
        val filePath = if (uri.scheme == "file") uri.path else resolveRealPathIfPossible(uri)
        val file = filePath?.let { File(it) }?.takeIf { it.isFile && it.canRead() }

        val (sampledId, sizeBytes) = if (file != null) {
            val f = VideoFingerprinter.fingerprintFile(file) ?: return@withContext null
            f to file.length()
        } else {
            VideoFingerprinter.fingerprintUri(context.contentResolver, uri) ?: run {
                // Fallback deterministic ID if provider doesn't expose seekable FD size
                val fallback = "uri_${java.util.UUID.nameUUIDFromBytes(uri.toString().toByteArray())}"
                fallback to 0L
            }
        }

        val displayName = file?.name ?: queryDisplayName(uri) ?: "Video"
        val parsed = FilenameParser.parse(
            fileName = displayName,
            parentFolderName = file?.parentFile?.name,
            grandParentFolderName = file?.parentFile?.parentFile?.name
        )

        val playbackUri = file?.let { Uri.fromFile(it).toString() } ?: uri.toString()
        val legacy = VideoFingerprinter.legacyId(sampledId)
        val prior = mediaDao.getByFingerprint(legacy)
        // A v1 row may refer to different content with the same header and tail.
        val compatible = prior != null && (prior.uri == uri.toString() || prior.missingSinceMs != null ||
            prior.filePath?.let { !File(it).exists() || VideoFingerprinter.fingerprintFile(File(it)) == sampledId } == true ||
            (prior.filePath == null && VideoFingerprinter.fingerprintUri(context.contentResolver, Uri.parse(prior.uri))?.first == sampledId))

        database.withTransaction {
            val existing = mediaDao.getByFingerprint(sampledId)
                ?: if (compatible) mediaDao.getByFingerprint(legacy) else null
            if (existing != null) {
                if (!existing.isExternalAdHoc && existing.missingSinceMs == null &&
                    (existing.uri == uri.toString() || existing.filePath?.let { File(it).canRead() } == true)) {
                    return@withTransaction existing
                }
                val updated = existing.copy(uri = playbackUri, filePath = file?.path, fileName = displayName,
                    parentFolderPath = file?.parentFile?.absolutePath ?: existing.parentFolderPath,
                    missingSinceMs = null, isExternalAdHoc = existing.isExternalAdHoc || existing.missingSinceMs != null)
                mediaDao.upsert(updated)
                return@withTransaction updated
            }
            val entity = MediaItemEntity(
                fingerprint = sampledId,
                uri = playbackUri,
                filePath = file?.path,
                fileName = displayName,
                parentFolderPath = file?.parentFile?.absolutePath ?: "external",
                fileSizeBytes = sizeBytes,
                lastModifiedMs = file?.lastModified() ?: System.currentTimeMillis(),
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
            mediaDao.upsert(entity)
            entity
        }
    }

    private suspend fun syncSeriesTable(
        items: List<MediaItemEntity>, nowMs: Long, previous: Map<String, MediaItemEntity>
    ) {
        val existingSeries = seriesDao.getAllSnapshot().associateBy { it.seriesId }
        val grouped = items.filter { it.isSeries && it.seriesId != null }.groupBy { it.seriesId!! }

        // Migrate posters and preferences on unambiguous renames or ID upgrades.
        // Never share settings when an old group splits into unrelated shows.
        val destinations = items.groupBy { previous[it.fingerprint]?.seriesId }
            .mapValues { (_, eps) -> eps.mapNotNull { it.seriesId }.distinct() }
        val prefs = database.seriesPreferencesDao()
        val toUpsert = grouped.mapNotNull { (sid, eps) ->
            val oldId = eps.mapNotNull { previous[it.fingerprint]?.seriesId }.distinct().singleOrNull()
                ?.takeIf { it != sid && destinations[it]?.singleOrNull() == sid }
            if (oldId != null && prefs.get(sid) == null) {
                prefs.get(oldId)?.let { prefs.upsert(it.copy(seriesId = sid)) }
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
        if (toUpsert.isNotEmpty()) {
            seriesDao.upsertAll(toUpsert)
        }
        seriesDao.deleteEmptySeries()
    }

    private fun applyOverride(
        parsed: ParsedMediaInfo,
        override: MediaOverrideEntity?
    ): ParsedMediaInfo {
        if (override == null) return parsed
        if (override.forceMovie) {
            val title = override.customSeriesTitle?.takeIf { it.isNotBlank() } ?: parsed.displayTitle
            return parsed.copy(
                seriesTitle = title,
                displayTitle = title,
                isSeries = false,
                season = null,
                episode = null,
                episodeEnd = null,
                episodeTitle = null,
                inferredSequence = false,
                isSpecial = false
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

    private fun walkDirectory(dir: File, out: MutableList<DiscoveredFile>, depth: Int = 0): Boolean {
        if (depth > 8) return true
        val children = dir.listFiles() ?: return false
        var complete = true
        for (child in children) {
            val name = child.name
            // Skip hidden directories, Android data/obb caches, and partial downloads
            if (name.startsWith(".")) continue
            if (child.isDirectory) {
                val lower = name.lowercase(Locale.ROOT)
                if (lower == "android" || lower == "thumbnails" || lower == "subs" || lower == "subtitles") continue
                if (!walkDirectory(child, out, depth + 1)) complete = false
            } else if (child.isFile) {
                if (!FilenameParser.isVideoFile(name)) continue
                val size = child.length()
                // Ignore 0-byte or actively initializing tiny stub files (< 16 KB)
                if (size < 16 * 1024L) continue
                val parent = child.parentFile
                out.add(
                    DiscoveredFile(
                        uri = Uri.fromFile(child).toString(),
                        filePath = child.absolutePath,
                        fileName = name,
                        parentPath = parent?.absolutePath ?: "",
                        parentFolderName = parent?.name,
                        grandParentFolderName = parent?.parentFile?.name,
                        sizeBytes = size,
                        lastModifiedMs = child.lastModified()
                    )
                )
            }
        }
        return complete
    }

    // One provider query per directory. DocumentFile.listFiles() followed by name,
    // type, size and timestamp lookups costs several IPCs per file and masks errors.
    private fun walkDocumentTree(
        doc: Uri, parentName: String?, grandParentName: String?,
        out: MutableList<DiscoveredFile>, depth: Int = 0
    ) {
        if (depth > 8) return
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(doc, DocumentsContract.getDocumentId(doc))
        val projection = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED)
        val directories = mutableListOf<Pair<Uri, String>>()
        checkNotNull(context.contentResolver.query(children, projection, null, null, null)).use { cursor ->
            check(!cursor.extras.getBoolean(DocumentsContract.EXTRA_LOADING))
            val idColumn = cursor.getColumnIndexOrThrow(Document.COLUMN_DOCUMENT_ID)
            val nameColumn = cursor.getColumnIndexOrThrow(Document.COLUMN_DISPLAY_NAME)
            val mimeColumn = cursor.getColumnIndexOrThrow(Document.COLUMN_MIME_TYPE)
            val sizeColumn = cursor.getColumnIndexOrThrow(Document.COLUMN_SIZE)
            val dateColumn = cursor.getColumnIndexOrThrow(Document.COLUMN_LAST_MODIFIED)
            while (cursor.moveToNext()) {
                val name = cursor.getString(nameColumn) ?: continue
                if (name.startsWith(".")) continue
                val uri = DocumentsContract.buildDocumentUriUsingTree(doc, cursor.getString(idColumn))
                if (cursor.getString(mimeColumn) == Document.MIME_TYPE_DIR) {
                    if (!name.equals("subs", true) && !name.equals("subtitles", true)) directories.add(uri to name)
                } else if (FilenameParser.isVideoFile(name)) {
                    val size = if (cursor.isNull(sizeColumn)) -1L else cursor.getLong(sizeColumn)
                    if (size in 0L until 16 * 1024L) continue
                    out.add(DiscoveredFile(uri.toString(), null, name, doc.toString(), parentName,
                        grandParentName, size, cursor.getLong(dateColumn)))
                }
            }
        }
        directories.forEach { (uri, name) -> walkDocumentTree(uri, name, parentName, out, depth + 1) }
    }

    private fun scanViaMediaStore(allowedFolders: Set<String>, out: MutableList<DiscoveredFile>) {
        val collection = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        val projection = arrayOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.SIZE,
            MediaStore.Video.Media.DATE_MODIFIED,
            MediaStore.Video.Media.DATA
        )
        runCatching {
            context.contentResolver.query(collection, projection, null, null, null)?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
                val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.SIZE)
                val modCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_MODIFIED)
                val dataCol = cursor.getColumnIndex(MediaStore.Video.Media.DATA)

                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    val name = cursor.getString(nameCol) ?: continue
                    val size = cursor.getLong(sizeCol)
                    if (size < 16 * 1024L || !FilenameParser.isVideoFile(name)) continue
                    val path = if (dataCol >= 0) cursor.getString(dataCol) else null
                    if (path == null || allowedFolders.none { path.startsWith(it.trimEnd('/') + "/", ignoreCase = true) }) {
                        continue
                    }
                    val contentUri = Uri.withAppendedPath(collection, id.toString())
                    val f = File(path)
                    out.add(
                        DiscoveredFile(
                            uri = contentUri.toString(),
                            filePath = path,
                            fileName = name,
                            parentPath = f.parentFile?.absolutePath ?: "mediastore",
                            parentFolderName = f.parentFile?.name,
                            grandParentFolderName = f.parentFile?.parentFile?.name,
                            sizeBytes = size,
                            lastModifiedMs = cursor.getLong(modCol) * 1000L
                        )
                    )
                }
            }
        }
    }

    private fun computeFingerprint(file: DiscoveredFile): String? {
        if (!file.filePath.isNullOrBlank()) {
            val f = File(file.filePath)
            val fp = VideoFingerprinter.fingerprintFile(f)
            if (fp != null) return fp
        }
        return VideoFingerprinter.fingerprintUri(context.contentResolver, Uri.parse(file.uri))?.first
    }

    private fun queryDisplayName(uri: Uri): String? {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()
    }

    private fun resolveRealPathIfPossible(uri: Uri): String? {
        if (uri.scheme == "file") return uri.path
        return runCatching {
            context.contentResolver.query(uri, arrayOf(MediaStore.Video.Media.DATA), null, null, null)?.use { c ->
                val col = c.getColumnIndex(MediaStore.Video.Media.DATA)
                if (col >= 0 && c.moveToFirst()) c.getString(col) else null
            }
        }.getOrNull()?.takeIf { File(it).exists() }
    }
}
