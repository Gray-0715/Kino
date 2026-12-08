package com.vela.player.data.scanner

import android.content.Context
import android.net.Uri
import android.os.Environment
import com.vela.player.data.local.dao.MediaOverrideDao
import com.vela.player.data.local.dao.SeriesPreferencesDao
import com.vela.player.data.local.dao.WatchProgressDao
import com.vela.player.data.local.entity.MediaOverrideEntity
import com.vela.player.data.local.entity.SeriesPreferencesEntity
import com.vela.player.data.local.entity.WatchProgressEntity
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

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

@Serializable
data class VelaBackupPayload(
    val schemaVersion: Int = 1,
    val exportedAtMs: Long = System.currentTimeMillis(),
    val progress: List<ProgressBackupItem> = emptyList(),
    val seriesPreferences: List<SeriesPrefBackupItem> = emptyList(),
    val overrides: List<MediaOverrideBackupItem> = emptyList()
)

@Singleton
class BackupManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val watchProgressDao: WatchProgressDao,
    private val seriesPreferencesDao: SeriesPreferencesDao,
    private val mediaOverrideDao: MediaOverrideDao,
    private val json: Json
) {
    suspend fun buildBackupJson(): String = withContext(Dispatchers.IO) {
        val payload = VelaBackupPayload(
            exportedAtMs = System.currentTimeMillis(),
            progress = watchProgressDao.getAllSnapshot().map {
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
            seriesPreferences = seriesPreferencesDao.getAllSnapshot().map {
                SeriesPrefBackupItem(
                    seriesId = it.seriesId,
                    preferredAudioLanguage = it.preferredAudioLanguage,
                    preferredSubtitleLanguage = it.preferredSubtitleLanguage,
                    subtitlesDisabled = it.subtitlesDisabled,
                    skipIntroSeconds = it.skipIntroSeconds,
                    defaultSubtitleOffsetMs = it.defaultSubtitleOffsetMs
                )
            },
            overrides = mediaOverrideDao.getAllSnapshot().map {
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

    suspend fun exportToUri(uri: Uri): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val content = buildBackupJson()
            val payload = json.decodeFromString<VelaBackupPayload>(content)
            context.contentResolver.openOutputStream(uri)?.use { out ->
                out.write(content.toByteArray(Charsets.UTF_8))
            } ?: error("Could not open destination file")
            payload.progress.size
        }
    }

    suspend fun importFromUri(uri: Uri): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val raw = context.contentResolver.openInputStream(uri)?.use { input ->
                input.readBytes().toString(Charsets.UTF_8)
            } ?: error("Could not read backup file")
            importFromJson(raw)
        }
    }

    suspend fun importFromJson(rawJson: String): Int = withContext(Dispatchers.IO) {
        val payload = json.decodeFromString<VelaBackupPayload>(rawJson)
        if (payload.progress.isNotEmpty()) {
            watchProgressDao.upsertAll(
                payload.progress.map {
                    WatchProgressEntity(
                        fingerprint = it.fingerprint,
                        positionMs = it.positionMs,
                        durationMs = it.durationMs,
                        isWatched = it.isWatched,
                        lastWatchedAtMs = it.lastWatchedAtMs,
                        hiddenFromContinue = it.hiddenFromContinue,
                        subtitleOffsetMs = it.subtitleOffsetMs,
                        audioDelayMs = it.audioDelayMs
                    )
                }
            )
        }
        if (payload.seriesPreferences.isNotEmpty()) {
            seriesPreferencesDao.upsertAll(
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
            mediaOverrideDao.upsertAll(
                payload.overrides.map {
                    MediaOverrideEntity(
                        fingerprint = it.fingerprint,
                        customSeriesTitle = it.customSeriesTitle,
                        customSeason = it.customSeason,
                        customEpisode = it.customEpisode,
                        customEpisodeTitle = it.customEpisodeTitle,
                        forceMovie = it.forceMovie
                    )
                }
            )
        }
        payload.progress.size
    }

    /**
     * Writes an automatic periodic backup JSON into Documents/Vela/vela-progress-backup.json
     * when All Files Access is granted and the user opts in.
     */
    suspend fun writePeriodicBackupToDocuments(): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val docs = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS)
            val velaDir = File(docs, "Vela").apply { mkdirs() }
            val outFile = File(velaDir, "vela-progress-backup.json")
            outFile.writeText(buildBackupJson(), Charsets.UTF_8)
            outFile.absolutePath
        }
    }
}
