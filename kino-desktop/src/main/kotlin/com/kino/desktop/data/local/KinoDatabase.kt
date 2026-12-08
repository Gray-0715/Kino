package com.kino.desktop.data.local

import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import java.sql.ResultSet
import java.sql.Types
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext

/**
 * Thread-safe SQLite database mirroring Android Kino's exact Room v1 schema:
 * media_items, series, watch_progress, series_preferences, media_overrides, watch_history.
 *
 * All JDBC access is serialized onto a single-threaded dispatcher and guarded by a
 * transaction-scoped coroutine context element so independent callers can never
 * interleave with or inherit an in-flight transaction.
 */
class KinoDatabase(private val dbFile: File = AppPaths.dbFile) {
    private val lock = Mutex()
    private val dbExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "kino-db").apply { isDaemon = true }
    }
    private val dbDispatcher = dbExecutor.asCoroutineDispatcher()
    private var _conn: Connection? = null

    private class TransactionScope(
        val ownerDb: KinoDatabase,
        var dirtyMedia: Boolean = false,
        var dirtySeries: Boolean = false,
        var dirtyProgress: Boolean = false,
        var dirtyHistory: Boolean = false
    ) : AbstractCoroutineContextElement(Key) {
        companion object Key : CoroutineContext.Key<TransactionScope>
    }

    private val mediaRev = MutableStateFlow(0L)
    private val seriesRev = MutableStateFlow(0L)
    private val progressRev = MutableStateFlow(0L)
    private val historyRev = MutableStateFlow(0L)

    /** Begins opening SQLite & applying schema on the background DB thread without blocking startup UI paint. */
    fun warmUpAsync() {
        dbExecutor.submit { runCatching { ensureConnectionLocked() } }
    }

    private fun ensureConnectionLocked(): Connection {
        _conn?.let { return it }
        dbFile.parentFile?.mkdirs()
        val opened = DriverManager.getConnection("jdbc:sqlite:${dbFile.absolutePath}")
        opened.createStatement().use { st ->
            st.execute("PRAGMA journal_mode=WAL;")
            st.execute("PRAGMA synchronous=NORMAL;")
            st.execute("PRAGMA busy_timeout=5000;")
            st.execute(
                """
                CREATE TABLE IF NOT EXISTS media_items (
                    fingerprint TEXT PRIMARY KEY NOT NULL,
                    uri TEXT NOT NULL,
                    filePath TEXT,
                    fileName TEXT NOT NULL,
                    parentFolderPath TEXT NOT NULL,
                    fileSizeBytes INTEGER NOT NULL,
                    lastModifiedMs INTEGER NOT NULL,
                    durationMs INTEGER NOT NULL DEFAULT 0,
                    width INTEGER NOT NULL DEFAULT 0,
                    height INTEGER NOT NULL DEFAULT 0,
                    videoCodec TEXT,
                    audioCodec TEXT,
                    isHdr INTEGER NOT NULL DEFAULT 0,
                    isSeries INTEGER NOT NULL DEFAULT 0,
                    seriesId TEXT,
                    seriesTitle TEXT NOT NULL,
                    season INTEGER,
                    episode INTEGER,
                    episodeEnd INTEGER,
                    episodeTitle TEXT,
                    year INTEGER,
                    isSpecial INTEGER NOT NULL DEFAULT 0,
                    inferredSequence INTEGER NOT NULL DEFAULT 0,
                    thumbnailPath TEXT,
                    addedAtMs INTEGER NOT NULL,
                    isNew INTEGER NOT NULL DEFAULT 1,
                    missingSinceMs INTEGER,
                    isExternalAdHoc INTEGER NOT NULL DEFAULT 0
                );
                """.trimIndent()
            )
            st.execute("CREATE INDEX IF NOT EXISTS idx_media_seriesId ON media_items(seriesId);")
            st.execute("CREATE INDEX IF NOT EXISTS idx_media_uri ON media_items(uri);")
            st.execute("CREATE INDEX IF NOT EXISTS idx_media_parent ON media_items(parentFolderPath);")
            st.execute("CREATE INDEX IF NOT EXISTS idx_media_missing ON media_items(missingSinceMs);")

            st.execute(
                """
                CREATE TABLE IF NOT EXISTS series (
                    seriesId TEXT PRIMARY KEY NOT NULL,
                    title TEXT NOT NULL,
                    posterPath TEXT,
                    backdropPath TEXT,
                    customPosterUri TEXT,
                    overview TEXT,
                    year INTEGER,
                    tmdbId INTEGER,
                    updatedAtMs INTEGER NOT NULL
                );
                """.trimIndent()
            )

            st.execute(
                """
                CREATE TABLE IF NOT EXISTS watch_progress (
                    fingerprint TEXT PRIMARY KEY NOT NULL,
                    positionMs INTEGER NOT NULL DEFAULT 0,
                    durationMs INTEGER NOT NULL DEFAULT 0,
                    isWatched INTEGER NOT NULL DEFAULT 0,
                    lastWatchedAtMs INTEGER NOT NULL DEFAULT 0,
                    hiddenFromContinue INTEGER NOT NULL DEFAULT 0,
                    subtitleOffsetMs INTEGER NOT NULL DEFAULT 0,
                    externalSubtitleUri TEXT,
                    selectedSubtitleTrackId TEXT,
                    selectedAudioTrackId TEXT,
                    audioDelayMs INTEGER NOT NULL DEFAULT 0,
                    importedAtMs INTEGER NOT NULL DEFAULT 0
                );
                """.trimIndent()
            )
            // Seamless migration for existing kino.db files created prior to importedAtMs
            runCatching { st.execute("ALTER TABLE watch_progress ADD COLUMN importedAtMs INTEGER NOT NULL DEFAULT 0;") }

            st.execute(
                """
                CREATE TABLE IF NOT EXISTS series_preferences (
                    seriesId TEXT PRIMARY KEY NOT NULL,
                    preferredAudioLanguage TEXT,
                    preferredSubtitleLanguage TEXT,
                    subtitlesDisabled INTEGER NOT NULL DEFAULT 0,
                    skipIntroSeconds INTEGER NOT NULL DEFAULT 85,
                    defaultSubtitleOffsetMs INTEGER NOT NULL DEFAULT 0
                );
                """.trimIndent()
            )

            st.execute(
                """
                CREATE TABLE IF NOT EXISTS media_overrides (
                    fingerprint TEXT PRIMARY KEY NOT NULL,
                    customSeriesTitle TEXT,
                    customSeason INTEGER,
                    customEpisode INTEGER,
                    customEpisodeTitle TEXT,
                    forceMovie INTEGER NOT NULL DEFAULT 0,
                    updatedAtMs INTEGER NOT NULL
                );
                """.trimIndent()
            )

            st.execute(
                """
                CREATE TABLE IF NOT EXISTS watch_history (
                    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    fingerprint TEXT NOT NULL,
                    title TEXT NOT NULL,
                    subtitle TEXT NOT NULL,
                    watchedAtMs INTEGER NOT NULL,
                    positionMs INTEGER NOT NULL,
                    durationMs INTEGER NOT NULL,
                    thumbnailPath TEXT
                );
                """.trimIndent()
            )
            st.execute("CREATE INDEX IF NOT EXISTS idx_history_watchedAt ON watch_history(watchedAtMs);")
            st.execute("CREATE INDEX IF NOT EXISTS idx_history_fp ON watch_history(fingerprint);")
        }
        _conn = opened
        return opened
    }

    suspend fun <T> withTransaction(block: suspend () -> T): T {
        val currentTx = coroutineContext[TransactionScope]
        if (currentTx != null && currentTx.ownerDb === this) {
            return block()
        }
        return lock.withLock {
            val txScope = TransactionScope(ownerDb = this)
            withContext(dbDispatcher + txScope) {
                val c = ensureConnectionLocked()
                c.autoCommit = false
                var committed = false
                try {
                    val res = block()
                    c.commit()
                    committed = true
                    res
                } catch (t: Throwable) {
                    runCatching { c.rollback() }
                    throw t
                } finally {
                    runCatching { c.autoCommit = true }
                    if (committed) {
                        if (txScope.dirtyMedia) mediaRev.value++
                        if (txScope.dirtySeries) seriesRev.value++
                        if (txScope.dirtyProgress) progressRev.value++
                        if (txScope.dirtyHistory) historyRev.value++
                    }
                }
            }
        }
    }

    private suspend fun <T> exec(
        dirtyMedia: Boolean = false,
        dirtySeries: Boolean = false,
        dirtyProgress: Boolean = false,
        dirtyHistory: Boolean = false,
        block: (Connection) -> T
    ): T {
        val currentTx = coroutineContext[TransactionScope]
        if (currentTx != null && currentTx.ownerDb === this) {
            return withContext(dbDispatcher) {
                val res = block(ensureConnectionLocked())
                if (dirtyMedia) currentTx.dirtyMedia = true
                if (dirtySeries) currentTx.dirtySeries = true
                if (dirtyProgress) currentTx.dirtyProgress = true
                if (dirtyHistory) currentTx.dirtyHistory = true
                res
            }
        }
        return lock.withLock {
            withContext(dbDispatcher) {
                val res = block(ensureConnectionLocked())
                if (dirtyMedia) mediaRev.value++
                if (dirtySeries) seriesRev.value++
                if (dirtyProgress) progressRev.value++
                if (dirtyHistory) historyRev.value++
                res
            }
        }
    }

    // --- Media ---
    fun observeAllActiveMediaIncludingAdHoc(): Flow<List<MediaItemEntity>> =
        mediaRev.map { getAllActiveMediaIncludingAdHoc() }

    fun observeAllActiveLibraryMedia(): Flow<List<MediaItemEntity>> =
        mediaRev.map { getActiveLibrarySnapshot() }

    fun observeEpisodesForSeries(seriesId: String): Flow<List<MediaItemEntity>> =
        mediaRev.map { getEpisodesForSeries(seriesId) }

    suspend fun getAllSnapshot(): List<MediaItemEntity> = exec { c ->
        c.createStatement().use { st -> st.executeQuery("SELECT * FROM media_items").use { readMediaList(it) } }
    }

    suspend fun getAllActiveMediaIncludingAdHoc(): List<MediaItemEntity> = exec { c ->
        c.createStatement().use { st ->
            st.executeQuery("SELECT * FROM media_items WHERE missingSinceMs IS NULL").use { readMediaList(it) }
        }
    }

    suspend fun getActiveLibrarySnapshot(): List<MediaItemEntity> = exec { c ->
        c.createStatement().use { st ->
            st.executeQuery("SELECT * FROM media_items WHERE missingSinceMs IS NULL AND isExternalAdHoc = 0").use { readMediaList(it) }
        }
    }

    suspend fun getByFingerprint(fp: String): MediaItemEntity? = exec { c ->
        c.prepareStatement("SELECT * FROM media_items WHERE fingerprint = ?").use { ps ->
            ps.setString(1, fp)
            ps.executeQuery().use { if (it.next()) readMediaRow(it) else null }
        }
    }

    suspend fun getEpisodesForSeries(seriesId: String): List<MediaItemEntity> = exec { c ->
        c.prepareStatement(
            """
            SELECT * FROM media_items
            WHERE seriesId = ? AND missingSinceMs IS NULL AND isExternalAdHoc = 0
            ORDER BY CASE WHEN season = 0 THEN 9999 ELSE COALESCE(season, 1) END ASC,
                     COALESCE(episode, 0) ASC, LOWER(fileName) ASC
            """.trimIndent()
        ).use { ps ->
            ps.setString(1, seriesId)
            ps.executeQuery().use { readMediaList(it) }
        }
    }

    suspend fun upsertMedia(item: MediaItemEntity) = upsertMediaAll(listOf(item))

    suspend fun upsertMediaAll(items: List<MediaItemEntity>) {
        if (items.isEmpty()) return
        exec(dirtyMedia = true) { c ->
            c.prepareStatement(
                """
                INSERT INTO media_items (
                    fingerprint, uri, filePath, fileName, parentFolderPath, fileSizeBytes, lastModifiedMs,
                    durationMs, width, height, videoCodec, audioCodec, isHdr, isSeries, seriesId, seriesTitle,
                    season, episode, episodeEnd, episodeTitle, year, isSpecial, inferredSequence,
                    thumbnailPath, addedAtMs, isNew, missingSinceMs, isExternalAdHoc
                ) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                ON CONFLICT(fingerprint) DO UPDATE SET
                    uri=excluded.uri, filePath=excluded.filePath, fileName=excluded.fileName,
                    parentFolderPath=excluded.parentFolderPath, fileSizeBytes=excluded.fileSizeBytes,
                    lastModifiedMs=excluded.lastModifiedMs, durationMs=excluded.durationMs,
                    width=excluded.width, height=excluded.height, videoCodec=excluded.videoCodec,
                    audioCodec=excluded.audioCodec, isHdr=excluded.isHdr, isSeries=excluded.isSeries,
                    seriesId=excluded.seriesId, seriesTitle=excluded.seriesTitle, season=excluded.season,
                    episode=excluded.episode, episodeEnd=excluded.episodeEnd, episodeTitle=excluded.episodeTitle,
                    year=excluded.year, isSpecial=excluded.isSpecial, inferredSequence=excluded.inferredSequence,
                    thumbnailPath=excluded.thumbnailPath, addedAtMs=excluded.addedAtMs, isNew=excluded.isNew,
                    missingSinceMs=excluded.missingSinceMs, isExternalAdHoc=excluded.isExternalAdHoc
                """.trimIndent()
            ).use { ps ->
                for (m in items) {
                    ps.setString(1, m.fingerprint)
                    ps.setString(2, m.uri)
                    ps.setNullableString(3, m.filePath)
                    ps.setString(4, m.fileName)
                    ps.setString(5, m.parentFolderPath)
                    ps.setLong(6, m.fileSizeBytes)
                    ps.setLong(7, m.lastModifiedMs)
                    ps.setLong(8, m.durationMs)
                    ps.setInt(9, m.width)
                    ps.setInt(10, m.height)
                    ps.setNullableString(11, m.videoCodec)
                    ps.setNullableString(12, m.audioCodec)
                    ps.setInt(13, if (m.isHdr) 1 else 0)
                    ps.setInt(14, if (m.isSeries) 1 else 0)
                    ps.setNullableString(15, m.seriesId)
                    ps.setString(16, m.seriesTitle)
                    ps.setNullableInt(17, m.season)
                    ps.setNullableInt(18, m.episode)
                    ps.setNullableInt(19, m.episodeEnd)
                    ps.setNullableString(20, m.episodeTitle)
                    ps.setNullableInt(21, m.year)
                    ps.setInt(22, if (m.isSpecial) 1 else 0)
                    ps.setInt(23, if (m.inferredSequence) 1 else 0)
                    ps.setNullableString(24, m.thumbnailPath)
                    ps.setLong(25, m.addedAtMs)
                    ps.setInt(26, if (m.isNew) 1 else 0)
                    ps.setNullableLong(27, m.missingSinceMs)
                    ps.setInt(28, if (m.isExternalAdHoc) 1 else 0)
                    ps.addBatch()
                }
                ps.executeBatch()
            }
        }
    }

    suspend fun clearNewBadge(fp: String) = exec(dirtyMedia = true) { c ->
        c.prepareStatement("UPDATE media_items SET isNew = 0 WHERE fingerprint = ?").use { ps ->
            ps.setString(1, fp); ps.executeUpdate()
        }
    }

    suspend fun updateDuration(fp: String, durationMs: Long) = exec(dirtyMedia = true) { c ->
        c.prepareStatement("UPDATE media_items SET durationMs = ? WHERE fingerprint = ?").use { ps ->
            ps.setLong(1, durationMs); ps.setString(2, fp); ps.executeUpdate()
        }
    }

    suspend fun updateThumbnailPath(fp: String, path: String?) = exec(dirtyMedia = true) { c ->
        c.prepareStatement("UPDATE media_items SET thumbnailPath = ? WHERE fingerprint = ?").use { ps ->
            ps.setNullableString(1, path); ps.setString(2, fp); ps.executeUpdate()
        }
    }

    suspend fun markMissing(fps: List<String>, nowMs: Long) {
        if (fps.isEmpty()) return
        exec(dirtyMedia = true) { c ->
            c.prepareStatement("UPDATE media_items SET missingSinceMs = ? WHERE fingerprint = ?").use { ps ->
                for (fp in fps) {
                    ps.setLong(1, nowMs); ps.setString(2, fp); ps.addBatch()
                }
                ps.executeBatch()
            }
        }
    }

    suspend fun purgeExpiredMissing(cutoffMs: Long) = exec(dirtyMedia = true) { c ->
        c.prepareStatement("DELETE FROM media_items WHERE missingSinceMs IS NOT NULL AND missingSinceMs < ?").use { ps ->
            ps.setLong(1, cutoffMs); ps.executeUpdate()
        }
    }

    // --- Series ---
    fun observeAllSeries(): Flow<List<SeriesEntity>> = seriesRev.map { getAllSeriesSnapshot() }
    fun observeSeries(seriesId: String): Flow<SeriesEntity?> = seriesRev.map { getSeries(seriesId) }

    suspend fun getAllSeriesSnapshot(): List<SeriesEntity> = exec { c ->
        c.createStatement().use { st -> st.executeQuery("SELECT * FROM series").use { readSeriesList(it) } }
    }

    suspend fun getSeries(seriesId: String): SeriesEntity? = exec { c ->
        c.prepareStatement("SELECT * FROM series WHERE seriesId = ?").use { ps ->
            ps.setString(1, seriesId)
            ps.executeQuery().use { if (it.next()) readSeriesRow(it) else null }
        }
    }

    suspend fun upsertSeries(s: SeriesEntity) = upsertSeriesAll(listOf(s))

    suspend fun upsertSeriesAll(list: List<SeriesEntity>) {
        if (list.isEmpty()) return
        exec(dirtySeries = true) { c ->
            c.prepareStatement(
                """
                INSERT INTO series (seriesId, title, posterPath, backdropPath, customPosterUri, overview, year, tmdbId, updatedAtMs)
                VALUES (?,?,?,?,?,?,?,?,?)
                ON CONFLICT(seriesId) DO UPDATE SET
                    title=excluded.title, posterPath=excluded.posterPath, backdropPath=excluded.backdropPath,
                    customPosterUri=excluded.customPosterUri, overview=excluded.overview,
                    year=excluded.year, tmdbId=excluded.tmdbId, updatedAtMs=excluded.updatedAtMs
                """.trimIndent()
            ).use { ps ->
                for (s in list) {
                    ps.setString(1, s.seriesId)
                    ps.setString(2, s.title)
                    ps.setNullableString(3, s.posterPath)
                    ps.setNullableString(4, s.backdropPath)
                    ps.setNullableString(5, s.customPosterUri)
                    ps.setNullableString(6, s.overview)
                    ps.setNullableInt(7, s.year)
                    ps.setNullableInt(8, s.tmdbId)
                    ps.setLong(9, s.updatedAtMs)
                    ps.addBatch()
                }
                ps.executeBatch()
            }
        }
    }

    suspend fun updateCustomPoster(seriesId: String, uri: String?) = exec(dirtySeries = true) { c ->
        c.prepareStatement("UPDATE series SET customPosterUri = ?, updatedAtMs = ? WHERE seriesId = ?").use { ps ->
            ps.setNullableString(1, uri); ps.setLong(2, System.currentTimeMillis()); ps.setString(3, seriesId)
            ps.executeUpdate()
        }
    }

    suspend fun updateTmdbMetadata(
        seriesId: String,
        posterPath: String?,
        backdropPath: String?,
        overview: String?,
        tmdbId: Int?
    ) = exec(dirtySeries = true) { c ->
        c.prepareStatement(
            "UPDATE series SET posterPath = ?, backdropPath = ?, overview = ?, tmdbId = ?, updatedAtMs = ? WHERE seriesId = ?"
        ).use { ps ->
            ps.setNullableString(1, posterPath)
            ps.setNullableString(2, backdropPath)
            ps.setNullableString(3, overview)
            ps.setNullableInt(4, tmdbId)
            ps.setLong(5, System.currentTimeMillis())
            ps.setString(6, seriesId)
            ps.executeUpdate()
        }
    }

    suspend fun deleteEmptySeries() = exec(dirtySeries = true) { c ->
        c.createStatement().use { st ->
            st.executeUpdate(
                "DELETE FROM series WHERE seriesId NOT IN (SELECT DISTINCT seriesId FROM media_items WHERE seriesId IS NOT NULL AND missingSinceMs IS NULL AND isExternalAdHoc = 0)"
            )
        }
    }

    // --- Watch Progress ---
    fun observeAllProgress(): Flow<List<WatchProgressEntity>> = progressRev.map { getAllProgressSnapshot() }

    suspend fun getAllProgressSnapshot(): List<WatchProgressEntity> = exec { c ->
        c.createStatement().use { st -> st.executeQuery("SELECT * FROM watch_progress").use { readProgressList(it) } }
    }

    suspend fun getProgress(fp: String): WatchProgressEntity? = exec { c ->
        c.prepareStatement("SELECT * FROM watch_progress WHERE fingerprint = ?").use { ps ->
            ps.setString(1, fp)
            ps.executeQuery().use { if (it.next()) readProgressRow(it) else null }
        }
    }

    suspend fun upsertProgress(p: WatchProgressEntity) = upsertProgressAll(listOf(p))

    suspend fun upsertProgressAll(list: List<WatchProgressEntity>) {
        if (list.isEmpty()) return
        exec(dirtyProgress = true) { c ->
            c.prepareStatement(
                """
                INSERT INTO watch_progress (
                    fingerprint, positionMs, durationMs, isWatched, lastWatchedAtMs,
                    hiddenFromContinue, subtitleOffsetMs, externalSubtitleUri,
                    selectedSubtitleTrackId, selectedAudioTrackId, audioDelayMs
                ) VALUES (?,?,?,?,?,?,?,?,?,?,?)
                ON CONFLICT(fingerprint) DO UPDATE SET
                    positionMs=excluded.positionMs, durationMs=excluded.durationMs,
                    isWatched=excluded.isWatched, lastWatchedAtMs=excluded.lastWatchedAtMs,
                    hiddenFromContinue=excluded.hiddenFromContinue, subtitleOffsetMs=excluded.subtitleOffsetMs,
                    externalSubtitleUri=excluded.externalSubtitleUri,
                    selectedSubtitleTrackId=excluded.selectedSubtitleTrackId,
                    selectedAudioTrackId=excluded.selectedAudioTrackId,
                    audioDelayMs=excluded.audioDelayMs
                """.trimIndent()
            ).use { ps ->
                for (p in list) {
                    ps.setString(1, p.fingerprint)
                    ps.setLong(2, p.positionMs)
                    ps.setLong(3, p.durationMs)
                    ps.setInt(4, if (p.isWatched) 1 else 0)
                    ps.setLong(5, p.lastWatchedAtMs)
                    ps.setInt(6, if (p.hiddenFromContinue) 1 else 0)
                    ps.setLong(7, p.subtitleOffsetMs)
                    ps.setNullableString(8, p.externalSubtitleUri)
                    ps.setNullableString(9, p.selectedSubtitleTrackId)
                    ps.setNullableString(10, p.selectedAudioTrackId)
                    ps.setLong(11, p.audioDelayMs)
                    ps.addBatch()
                }
                ps.executeBatch()
            }
        }
    }

    /**
     * Merges imported backup rows without clobbering local-only desktop fields
     * (externalSubtitleUri, selectedSubtitleTrackId, selectedAudioTrackId) and records
     * [importedAtMs] so unmatched imports retain a full 30-day grace period from import time.
     */
    suspend fun mergeImportedProgressAll(list: List<WatchProgressEntity>, importedAtMs: Long) {
        if (list.isEmpty()) return
        exec(dirtyProgress = true) { c ->
            c.prepareStatement(
                """
                INSERT INTO watch_progress (
                    fingerprint, positionMs, durationMs, isWatched, lastWatchedAtMs,
                    hiddenFromContinue, subtitleOffsetMs, externalSubtitleUri,
                    selectedSubtitleTrackId, selectedAudioTrackId, audioDelayMs, importedAtMs
                ) VALUES (?,?,?,?,?,?,?,NULL,NULL,NULL,?,?)
                ON CONFLICT(fingerprint) DO UPDATE SET
                    positionMs=excluded.positionMs,
                    durationMs=excluded.durationMs,
                    isWatched=excluded.isWatched,
                    lastWatchedAtMs=excluded.lastWatchedAtMs,
                    hiddenFromContinue=excluded.hiddenFromContinue,
                    subtitleOffsetMs=excluded.subtitleOffsetMs,
                    audioDelayMs=excluded.audioDelayMs,
                    importedAtMs=MAX(watch_progress.importedAtMs, excluded.importedAtMs)
                """.trimIndent()
            ).use { ps ->
                for (p in list) {
                    ps.setString(1, p.fingerprint)
                    ps.setLong(2, p.positionMs)
                    ps.setLong(3, p.durationMs)
                    ps.setInt(4, if (p.isWatched) 1 else 0)
                    ps.setLong(5, p.lastWatchedAtMs)
                    ps.setInt(6, if (p.hiddenFromContinue) 1 else 0)
                    ps.setLong(7, p.subtitleOffsetMs)
                    ps.setLong(8, p.audioDelayMs)
                    ps.setLong(9, importedAtMs)
                    ps.addBatch()
                }
                ps.executeBatch()
            }
        }
    }

    suspend fun setHiddenFromContinue(fp: String, hidden: Boolean) = exec(dirtyProgress = true) { c ->
        c.prepareStatement("UPDATE watch_progress SET hiddenFromContinue = ? WHERE fingerprint = ?").use { ps ->
            ps.setInt(1, if (hidden) 1 else 0); ps.setString(2, fp); ps.executeUpdate()
        }
    }

    suspend fun hideSeriesFromContinue(seriesId: String) = exec(dirtyProgress = true) { c ->
        c.prepareStatement(
            "UPDATE watch_progress SET hiddenFromContinue = 1 WHERE fingerprint IN (SELECT fingerprint FROM media_items WHERE seriesId = ?)"
        ).use { ps ->
            ps.setString(1, seriesId); ps.executeUpdate()
        }
    }

    suspend fun purgeOrphanedProgress(cutoffMs: Long) = exec(dirtyProgress = true) { c ->
        c.prepareStatement(
            "DELETE FROM watch_progress WHERE fingerprint NOT IN (SELECT fingerprint FROM media_items) AND MAX(lastWatchedAtMs, importedAtMs) < ?"
        ).use { ps ->
            ps.setLong(1, cutoffMs); ps.executeUpdate()
        }
    }

    // --- Series Preferences ---
    suspend fun getSeriesPreferences(seriesId: String): SeriesPreferencesEntity? = exec { c ->
        c.prepareStatement("SELECT * FROM series_preferences WHERE seriesId = ?").use { ps ->
            ps.setString(1, seriesId)
            ps.executeQuery().use { if (it.next()) readSeriesPrefRow(it) else null }
        }
    }

    suspend fun getAllSeriesPreferencesSnapshot(): List<SeriesPreferencesEntity> = exec { c ->
        c.createStatement().use { st ->
            st.executeQuery("SELECT * FROM series_preferences").use { rs ->
                buildList { while (rs.next()) add(readSeriesPrefRow(rs)) }
            }
        }
    }

    suspend fun upsertSeriesPreferences(p: SeriesPreferencesEntity) = upsertSeriesPreferencesAll(listOf(p))

    suspend fun upsertSeriesPreferencesAll(list: List<SeriesPreferencesEntity>) {
        if (list.isEmpty()) return
        exec { c ->
            c.prepareStatement(
                """
                INSERT INTO series_preferences (seriesId, preferredAudioLanguage, preferredSubtitleLanguage, subtitlesDisabled, skipIntroSeconds, defaultSubtitleOffsetMs)
                VALUES (?,?,?,?,?,?)
                ON CONFLICT(seriesId) DO UPDATE SET
                    preferredAudioLanguage=excluded.preferredAudioLanguage,
                    preferredSubtitleLanguage=excluded.preferredSubtitleLanguage,
                    subtitlesDisabled=excluded.subtitlesDisabled,
                    skipIntroSeconds=excluded.skipIntroSeconds,
                    defaultSubtitleOffsetMs=excluded.defaultSubtitleOffsetMs
                """.trimIndent()
            ).use { ps ->
                for (p in list) {
                    ps.setString(1, p.seriesId)
                    ps.setNullableString(2, p.preferredAudioLanguage)
                    ps.setNullableString(3, p.preferredSubtitleLanguage)
                    ps.setInt(4, if (p.subtitlesDisabled) 1 else 0)
                    ps.setInt(5, p.skipIntroSeconds)
                    ps.setLong(6, p.defaultSubtitleOffsetMs)
                    ps.addBatch()
                }
                ps.executeBatch()
            }
        }
    }

    // --- Media Overrides ---
    suspend fun getMediaOverride(fp: String): MediaOverrideEntity? = exec { c ->
        c.prepareStatement("SELECT * FROM media_overrides WHERE fingerprint = ?").use { ps ->
            ps.setString(1, fp)
            ps.executeQuery().use { if (it.next()) readOverrideRow(it) else null }
        }
    }

    suspend fun getAllOverridesSnapshot(): List<MediaOverrideEntity> = exec { c ->
        c.createStatement().use { st ->
            st.executeQuery("SELECT * FROM media_overrides").use { rs ->
                buildList { while (rs.next()) add(readOverrideRow(rs)) }
            }
        }
    }

    suspend fun upsertMediaOverride(o: MediaOverrideEntity) = upsertMediaOverridesAll(listOf(o))

    suspend fun upsertMediaOverridesAll(list: List<MediaOverrideEntity>) {
        if (list.isEmpty()) return
        exec { c ->
            c.prepareStatement(
                """
                INSERT INTO media_overrides (fingerprint, customSeriesTitle, customSeason, customEpisode, customEpisodeTitle, forceMovie, updatedAtMs)
                VALUES (?,?,?,?,?,?,?)
                ON CONFLICT(fingerprint) DO UPDATE SET
                    customSeriesTitle=excluded.customSeriesTitle, customSeason=excluded.customSeason,
                    customEpisode=excluded.customEpisode, customEpisodeTitle=excluded.customEpisodeTitle,
                    forceMovie=excluded.forceMovie, updatedAtMs=excluded.updatedAtMs
                """.trimIndent()
            ).use { ps ->
                for (o in list) {
                    ps.setString(1, o.fingerprint)
                    ps.setNullableString(2, o.customSeriesTitle)
                    ps.setNullableInt(3, o.customSeason)
                    ps.setNullableInt(4, o.customEpisode)
                    ps.setNullableString(5, o.customEpisodeTitle)
                    ps.setInt(6, if (o.forceMovie) 1 else 0)
                    ps.setLong(7, o.updatedAtMs)
                    ps.addBatch()
                }
                ps.executeBatch()
            }
        }
    }

    // --- Watch History ---
    fun observeWatchHistory(): Flow<List<WatchHistoryEntity>> = historyRev.map { getWatchHistorySnapshot() }

    suspend fun getWatchHistorySnapshot(): List<WatchHistoryEntity> = exec { c ->
        c.createStatement().use { st ->
            st.executeQuery("SELECT * FROM watch_history ORDER BY watchedAtMs DESC LIMIT 200").use { rs ->
                buildList { while (rs.next()) add(readHistoryRow(rs)) }
            }
        }
    }

    suspend fun deleteRecentHistoryForSameMedia(fp: String, sinceMs: Long) = exec(dirtyHistory = true) { c ->
        c.prepareStatement("DELETE FROM watch_history WHERE fingerprint = ? AND watchedAtMs >= ?").use { ps ->
            ps.setString(1, fp); ps.setLong(2, sinceMs); ps.executeUpdate()
        }
    }

    suspend fun insertWatchHistory(entry: WatchHistoryEntity) = exec(dirtyHistory = true) { c ->
        c.prepareStatement(
            "INSERT INTO watch_history (fingerprint, title, subtitle, watchedAtMs, positionMs, durationMs, thumbnailPath) VALUES (?,?,?,?,?,?,?)"
        ).use { ps ->
            ps.setString(1, entry.fingerprint)
            ps.setString(2, entry.title)
            ps.setString(3, entry.subtitle)
            ps.setLong(4, entry.watchedAtMs)
            ps.setLong(5, entry.positionMs)
            ps.setLong(6, entry.durationMs)
            ps.setNullableString(7, entry.thumbnailPath)
            ps.executeUpdate()
        }
    }

    suspend fun clearWatchHistory() = exec(dirtyHistory = true) { c ->
        c.createStatement().use { it.executeUpdate("DELETE FROM watch_history") }
    }

    fun close() {
        runCatching {
            dbExecutor.submit {
                runCatching { _conn?.close() }
                _conn = null
            }.get(3, TimeUnit.SECONDS)
        }
        runCatching { dbDispatcher.close() }
        runCatching { dbExecutor.shutdownNow() }
    }

    // --- ResultSet readers ---
    private fun readMediaList(rs: ResultSet): List<MediaItemEntity> = buildList { while (rs.next()) add(readMediaRow(rs)) }
    private fun readMediaRow(rs: ResultSet) = MediaItemEntity(
        fingerprint = rs.getString("fingerprint"),
        uri = rs.getString("uri"),
        filePath = rs.getString("filePath"),
        fileName = rs.getString("fileName"),
        parentFolderPath = rs.getString("parentFolderPath"),
        fileSizeBytes = rs.getLong("fileSizeBytes"),
        lastModifiedMs = rs.getLong("lastModifiedMs"),
        durationMs = rs.getLong("durationMs"),
        width = rs.getInt("width"),
        height = rs.getInt("height"),
        videoCodec = rs.getString("videoCodec"),
        audioCodec = rs.getString("audioCodec"),
        isHdr = rs.getInt("isHdr") != 0,
        isSeries = rs.getInt("isSeries") != 0,
        seriesId = rs.getString("seriesId"),
        seriesTitle = rs.getString("seriesTitle"),
        season = rs.getNullableInt("season"),
        episode = rs.getNullableInt("episode"),
        episodeEnd = rs.getNullableInt("episodeEnd"),
        episodeTitle = rs.getString("episodeTitle"),
        year = rs.getNullableInt("year"),
        isSpecial = rs.getInt("isSpecial") != 0,
        inferredSequence = rs.getInt("inferredSequence") != 0,
        thumbnailPath = rs.getString("thumbnailPath"),
        addedAtMs = rs.getLong("addedAtMs"),
        isNew = rs.getInt("isNew") != 0,
        missingSinceMs = rs.getNullableLong("missingSinceMs"),
        isExternalAdHoc = rs.getInt("isExternalAdHoc") != 0
    )

    private fun readSeriesList(rs: ResultSet): List<SeriesEntity> = buildList { while (rs.next()) add(readSeriesRow(rs)) }
    private fun readSeriesRow(rs: ResultSet) = SeriesEntity(
        seriesId = rs.getString("seriesId"),
        title = rs.getString("title"),
        posterPath = rs.getString("posterPath"),
        backdropPath = rs.getString("backdropPath"),
        customPosterUri = rs.getString("customPosterUri"),
        overview = rs.getString("overview"),
        year = rs.getNullableInt("year"),
        tmdbId = rs.getNullableInt("tmdbId"),
        updatedAtMs = rs.getLong("updatedAtMs")
    )

    private fun readProgressList(rs: ResultSet): List<WatchProgressEntity> = buildList { while (rs.next()) add(readProgressRow(rs)) }
    private fun readProgressRow(rs: ResultSet) = WatchProgressEntity(
        fingerprint = rs.getString("fingerprint"),
        positionMs = rs.getLong("positionMs"),
        durationMs = rs.getLong("durationMs"),
        isWatched = rs.getInt("isWatched") != 0,
        lastWatchedAtMs = rs.getLong("lastWatchedAtMs"),
        hiddenFromContinue = rs.getInt("hiddenFromContinue") != 0,
        subtitleOffsetMs = rs.getLong("subtitleOffsetMs"),
        externalSubtitleUri = rs.getString("externalSubtitleUri"),
        selectedSubtitleTrackId = rs.getString("selectedSubtitleTrackId"),
        selectedAudioTrackId = rs.getString("selectedAudioTrackId"),
        audioDelayMs = rs.getLong("audioDelayMs")
    )

    private fun readSeriesPrefRow(rs: ResultSet) = SeriesPreferencesEntity(
        seriesId = rs.getString("seriesId"),
        preferredAudioLanguage = rs.getString("preferredAudioLanguage"),
        preferredSubtitleLanguage = rs.getString("preferredSubtitleLanguage"),
        subtitlesDisabled = rs.getInt("subtitlesDisabled") != 0,
        skipIntroSeconds = rs.getInt("skipIntroSeconds"),
        defaultSubtitleOffsetMs = rs.getLong("defaultSubtitleOffsetMs")
    )

    private fun readOverrideRow(rs: ResultSet) = MediaOverrideEntity(
        fingerprint = rs.getString("fingerprint"),
        customSeriesTitle = rs.getString("customSeriesTitle"),
        customSeason = rs.getNullableInt("customSeason"),
        customEpisode = rs.getNullableInt("customEpisode"),
        customEpisodeTitle = rs.getString("customEpisodeTitle"),
        forceMovie = rs.getInt("forceMovie") != 0,
        updatedAtMs = rs.getLong("updatedAtMs")
    )

    private fun readHistoryRow(rs: ResultSet) = WatchHistoryEntity(
        id = rs.getLong("id"),
        fingerprint = rs.getString("fingerprint"),
        title = rs.getString("title"),
        subtitle = rs.getString("subtitle"),
        watchedAtMs = rs.getLong("watchedAtMs"),
        positionMs = rs.getLong("positionMs"),
        durationMs = rs.getLong("durationMs"),
        thumbnailPath = rs.getString("thumbnailPath")
    )

    private fun java.sql.PreparedStatement.setNullableString(idx: Int, v: String?) {
        if (v == null) setNull(idx, Types.VARCHAR) else setString(idx, v)
    }
    private fun java.sql.PreparedStatement.setNullableInt(idx: Int, v: Int?) {
        if (v == null) setNull(idx, Types.INTEGER) else setInt(idx, v)
    }
    private fun java.sql.PreparedStatement.setNullableLong(idx: Int, v: Long?) {
        if (v == null) setNull(idx, Types.BIGINT) else setLong(idx, v)
    }
    private fun ResultSet.getNullableInt(col: String): Int? = getObject(col)?.let { (it as Number).toInt() }
    private fun ResultSet.getNullableLong(col: String): Long? = getObject(col)?.let { (it as Number).toLong() }
}
