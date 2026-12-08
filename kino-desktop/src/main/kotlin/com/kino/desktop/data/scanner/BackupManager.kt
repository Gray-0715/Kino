package com.kino.desktop.data.scanner

import com.kino.desktop.data.local.AppPaths
import com.kino.desktop.data.local.KinoDatabase
import com.kino.desktop.data.local.MediaOverrideEntity
import com.kino.desktop.data.local.SeriesPreferencesEntity
import com.kino.desktop.data.local.WatchProgressEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

@Serializable
data class ProgressBackupItem(
    val fingerprint: String,
    val positionMs: Long,
    val durationMs: Long,
    val isWatched: Boolean,
    val lastWatchedAtMs: Long,
    val hiddenFromContinue: Boolean = false,
    val subtitleOffsetMs: Long = 0L,
    val audioDelayMs: Long = 0L
)

@Serializable
data class SeriesPrefBackupItem(
    val seriesId: String,
    val preferredAudioLanguage: String? = null,
    val preferredSubtitleLanguage: String? = null,
    val subtitlesDisabled: Boolean = false,
    val skipIntroSeconds: Int = 85,
    val defaultSubtitleOffsetMs: Long = 0L
)

@Serializable
data class MediaOverrideBackupItem(
    val fingerprint: String,
    val customSeriesTitle: String? = null,
    val customSeason: Int? = null,
    val customEpisode: Int? = null,
    val customEpisodeTitle: String? = null,
    val forceMovie: Boolean = false
)

/**
 * 100% JSON schema-compatible with Android Kino's VelaBackupPayload (schemaVersion = 1).
 * Users can export progress from their phone and import directly on Windows PC (and vice versa).
 */
@Serializable
data class VelaBackupPayload(
    val schemaVersion: Int = 1,
    val exportedAtMs: Long = System.currentTimeMillis(),
    val progress: List<ProgressBackupItem> = emptyList(),
    val seriesPreferences: List<SeriesPrefBackupItem> = emptyList(),
    val overrides: List<MediaOverrideBackupItem> = emptyList()
)

class BackupManager(
    private val database: KinoDatabase,
    private val json: Json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
        encodeDefaults = true
    }
) {
    suspend fun buildBackupJson(): String = withContext(Dispatchers.IO) {
        val payload = VelaBackupPayload(
            exportedAtMs = System.currentTimeMillis(),
            progress = database.getAllProgressSnapshot().map {
                ProgressBackupItem(
                    fingerprint = it.fingerprint,
                    positionMs = it.positionMs,
                    durationMs = it.durationMs,
                    isWatched = it.isWatched,
                    lastWatchedAtMs = it.lastWatchedAtMs,
                    hiddenFromContinue = it.hiddenFromContinue,
                    subtitleOffsetMs = it.subtitleOffsetMs,
                    audioDelayMs = it.audioDelayMs
                )
            },
            seriesPreferences = database.getAllSeriesPreferencesSnapshot().map {
                SeriesPrefBackupItem(
                    seriesId = it.seriesId,
                    preferredAudioLanguage = it.preferredAudioLanguage,
                    preferredSubtitleLanguage = it.preferredSubtitleLanguage,
                    subtitlesDisabled = it.subtitlesDisabled,
                    skipIntroSeconds = it.skipIntroSeconds,
                    defaultSubtitleOffsetMs = it.defaultSubtitleOffsetMs
                )
            },
            overrides = database.getAllOverridesSnapshot().map {
                MediaOverrideBackupItem(
                    fingerprint = it.fingerprint,
                    customSeriesTitle = it.customSeriesTitle,
                    customSeason = it.customSeason,
                    customEpisode = it.customEpisode,
                    customEpisodeTitle = it.customEpisodeTitle,
                    forceMovie = it.forceMovie
                )
            }
        )
        json.encodeToString(payload)
    }

    internal fun writeTextAtomically(
        dest: File,
        content: String,
        beforeMove: (File) -> Unit = {}
    ) {
        val parent = dest.absoluteFile.parentFile ?: File(".")
        parent.mkdirs()
        val tmp = File.createTempFile(".${dest.name}.", ".tmp", parent)
        try {
            FileOutputStream(tmp).use { fos ->
                fos.write(content.toByteArray(Charsets.UTF_8))
                fos.flush()
                fos.fd.sync()
            }
            beforeMove(tmp)
            try {
                Files.move(
                    tmp.toPath(),
                    dest.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(tmp.toPath(), dest.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } catch (t: Throwable) {
            runCatching { tmp.delete() }
            throw t
        }
    }

    suspend fun exportToFile(dest: File): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val content = buildBackupJson()
            val payload = json.decodeFromString<VelaBackupPayload>(content)
            writeTextAtomically(dest, content)
            payload.progress.size
        }
    }

    suspend fun importFromFile(src: File): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            require(src.isFile) { "Backup file does not exist." }
            require(src.length() <= MAX_BACKUP_BYTES) {
                "Backup file is too large (${src.length()} bytes; max ${MAX_BACKUP_BYTES / (1024 * 1024)} MB)."
            }
            val raw = src.readText(Charsets.UTF_8)
            importFromJson(raw)
        }
    }

    internal fun validatePayload(payload: VelaBackupPayload) {
        require(payload.schemaVersion == SUPPORTED_SCHEMA_VERSION) {
            "Unsupported backup schemaVersion=${payload.schemaVersion} (expected $SUPPORTED_SCHEMA_VERSION)."
        }
        require(payload.progress.size <= MAX_RECORDS_PER_SECTION) {
            "Backup contains too many progress entries (${payload.progress.size})."
        }
        require(payload.seriesPreferences.size <= MAX_RECORDS_PER_SECTION) {
            "Backup contains too many series preference entries (${payload.seriesPreferences.size})."
        }
        require(payload.overrides.size <= MAX_RECORDS_PER_SECTION) {
            "Backup contains too many override entries (${payload.overrides.size})."
        }

        for (p in payload.progress) {
            requireValidId(p.fingerprint, "progress.fingerprint")
            require(p.positionMs in 0L..MAX_MEDIA_DURATION_MS) { "Invalid positionMs=${p.positionMs} for ${p.fingerprint}" }
            require(p.durationMs in 0L..MAX_MEDIA_DURATION_MS) { "Invalid durationMs=${p.durationMs} for ${p.fingerprint}" }
            require(p.lastWatchedAtMs >= 0L) { "Invalid lastWatchedAtMs=${p.lastWatchedAtMs} for ${p.fingerprint}" }
            require(p.subtitleOffsetMs in -MAX_SUB_OFFSET_MS..MAX_SUB_OFFSET_MS) {
                "Invalid subtitleOffsetMs=${p.subtitleOffsetMs} for ${p.fingerprint}"
            }
            require(p.audioDelayMs in -MAX_AUDIO_DELAY_MS..MAX_AUDIO_DELAY_MS) {
                "Invalid audioDelayMs=${p.audioDelayMs} for ${p.fingerprint}"
            }
        }
        for (sp in payload.seriesPreferences) {
            requireValidId(sp.seriesId, "seriesPreferences.seriesId")
            require(sp.skipIntroSeconds in 0..3600) { "Invalid skipIntroSeconds=${sp.skipIntroSeconds} for ${sp.seriesId}" }
            require(sp.defaultSubtitleOffsetMs in -MAX_SUB_OFFSET_MS..MAX_SUB_OFFSET_MS) {
                "Invalid defaultSubtitleOffsetMs=${sp.defaultSubtitleOffsetMs} for ${sp.seriesId}"
            }
            sp.preferredAudioLanguage?.let { require(it.length <= MAX_IDENTIFIER_LEN) { "preferredAudioLanguage too long" } }
            sp.preferredSubtitleLanguage?.let { require(it.length <= MAX_IDENTIFIER_LEN) { "preferredSubtitleLanguage too long" } }
        }
        for (ov in payload.overrides) {
            requireValidId(ov.fingerprint, "overrides.fingerprint")
            ov.customSeason?.let { require(it in 0..999) { "Invalid customSeason=$it" } }
            ov.customEpisode?.let { require(it in 0..9999) { "Invalid customEpisode=$it" } }
            ov.customSeriesTitle?.let { require(it.length <= MAX_TEXT_LEN) { "customSeriesTitle too long" } }
            ov.customEpisodeTitle?.let { require(it.length <= MAX_TEXT_LEN) { "customEpisodeTitle too long" } }
        }
    }

    private fun requireValidId(id: String, field: String) {
        require(id.isNotBlank() && id.length <= MAX_IDENTIFIER_LEN && id.none { it.isISOControl() }) {
            "Invalid $field value."
        }
    }

    suspend fun importFromJson(rawJson: String, nowMs: Long = System.currentTimeMillis()): Int = withContext(Dispatchers.IO) {
        val cleaned = rawJson.removePrefix("\uFEFF")
        require(cleaned.length <= MAX_BACKUP_BYTES) {
            "Backup JSON exceeds maximum size (${MAX_BACKUP_BYTES / (1024 * 1024)} MB)."
        }
        val payload = json.decodeFromString<VelaBackupPayload>(cleaned)
        validatePayload(payload)
        database.withTransaction {
            val existingMedia = database.getAllSnapshot()
            val exactMediaFps = existingMedia.map { it.fingerprint }.toSet()
            val v2ByLegacy = existingMedia
                .filter { it.fingerprint.contains("_v2_") }
                .groupBy { VideoFingerprinter.legacyId(it.fingerprint) }

            fun reconcileFingerprint(rawFp: String): String {
                if (rawFp in exactMediaFps || rawFp.contains("_v2_")) return rawFp
                val candidates = v2ByLegacy[rawFp].orEmpty().map { it.fingerprint }.distinct()
                return candidates.singleOrNull() ?: rawFp
            }

            if (payload.progress.isNotEmpty()) {
                val reconciledProgress = payload.progress
                    .map { item ->
                        WatchProgressEntity(
                            fingerprint = reconcileFingerprint(item.fingerprint),
                            positionMs = item.positionMs,
                            durationMs = item.durationMs,
                            isWatched = item.isWatched,
                            lastWatchedAtMs = item.lastWatchedAtMs,
                            hiddenFromContinue = item.hiddenFromContinue,
                            subtitleOffsetMs = item.subtitleOffsetMs,
                            audioDelayMs = item.audioDelayMs
                        )
                    }
                    .groupBy { it.fingerprint }
                    .values
                    .map { group -> group.maxBy { it.lastWatchedAtMs } }

                database.mergeImportedProgressAll(reconciledProgress, importedAtMs = nowMs)
            }
            if (payload.seriesPreferences.isNotEmpty()) {
                database.upsertSeriesPreferencesAll(
                    payload.seriesPreferences.map {
                        SeriesPreferencesEntity(
                            seriesId = it.seriesId,
                            preferredAudioLanguage = it.preferredAudioLanguage,
                            preferredSubtitleLanguage = it.preferredSubtitleLanguage,
                            subtitlesDisabled = it.subtitlesDisabled,
                            skipIntroSeconds = it.skipIntroSeconds,
                            defaultSubtitleOffsetMs = it.defaultSubtitleOffsetMs
                        )
                    }
                )
            }
            if (payload.overrides.isNotEmpty()) {
                val reconciledOverrides = payload.overrides
                    .associate { item ->
                        val fp = reconcileFingerprint(item.fingerprint)
                        fp to MediaOverrideEntity(
                            fingerprint = fp,
                            customSeriesTitle = item.customSeriesTitle,
                            customSeason = item.customSeason,
                            customEpisode = item.customEpisode,
                            customEpisodeTitle = item.customEpisodeTitle,
                            forceMovie = item.forceMovie,
                            updatedAtMs = nowMs
                        )
                    }
                    .values
                    .toList()
                database.upsertMediaOverridesAll(reconciledOverrides)
            }
        }
        payload.progress.size
    }

    suspend fun writePeriodicBackupToDocuments(): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val outFile = File(AppPaths.documentsBackupDir, "kino-progress-backup.json")
            writeTextAtomically(outFile, buildBackupJson())
            outFile.absolutePath
        }
    }

    companion object {
        const val SUPPORTED_SCHEMA_VERSION = 1
        const val MAX_BACKUP_BYTES = 16L * 1024L * 1024L
        const val MAX_RECORDS_PER_SECTION = 50_000
        const val MAX_IDENTIFIER_LEN = 256
        const val MAX_TEXT_LEN = 512
        const val MAX_MEDIA_DURATION_MS = 7L * 24L * 60L * 60L * 1000L
        const val MAX_SUB_OFFSET_MS = 60_000L
        const val MAX_AUDIO_DELAY_MS = 10_000L
    }
}
