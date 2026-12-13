package com.vela.player.data.sync

import android.os.Build
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.util.Locale

data class SyncSettings(
    val enabled: Boolean = false,
    val serverUrl: String = "",
    val deviceName: String = defaultAndroidDeviceName(),
    val authToken: String = "",
    val lastSyncAtMs: Long = 0L,
    val lastServerCursorMs: Long = 0L,
    val lastStatus: String = ""
) {
    val isConfigured: Boolean
        get() = serverUrl.trim().startsWith("https://", ignoreCase = true) && authToken.trim().length >= 16
}

fun defaultAndroidDeviceName(): String {
    val model = runCatching { Build.MODEL }.getOrNull().orEmpty().trim()
    return model.ifBlank { "Android Device" }
}

data class SyncUiState(
    val isSyncing: Boolean = false,
    val pendingCount: Int = 0,
    val lastSyncAtMs: Long = 0L,
    val statusMessage: String = "",
    val isError: Boolean = false
)

@Serializable
data class SyncProgressPayload(
    val fingerprint: String,
    @SerialName("fallback_key") val fallbackKey: String? = null,
    @SerialName("position_ms") val positionMs: Long = 0L,
    @SerialName("duration_ms") val durationMs: Long = 0L,
    @SerialName("is_watched") val isWatched: Boolean = false,
    @SerialName("hidden_from_continue") val hiddenFromContinue: Boolean = false,
    @SerialName("last_played_at_ms") val lastPlayedAtMs: Long = 0L,
    @SerialName("updated_by_device") val updatedByDevice: String = "",
    @SerialName("server_updated_at_ms") val serverUpdatedAtMs: Long = 0L,
    @SerialName("base_server_updated_at_ms") val baseServerUpdatedAtMs: Long = 0L,
    @SerialName("explicit_reset") val explicitReset: Boolean = false
)

@Serializable
data class SyncSeriesOverridePayload(
    @SerialName("series_key") val seriesKey: String,
    @SerialName("custom_title") val customTitle: String? = null,
    @SerialName("custom_cover_choice") val customCoverChoice: String? = null,
    @SerialName("tmdb_id") val tmdbId: Int? = null,
    @SerialName("updated_by_device") val updatedByDevice: String = "",
    @SerialName("server_updated_at_ms") val serverUpdatedAtMs: Long = 0L,
    @SerialName("base_server_updated_at_ms") val baseServerUpdatedAtMs: Long = 0L
)

@Serializable
data class SyncRequestBody(
    @SerialName("device_name") val deviceName: String,
    @SerialName("since_server_ms") val sinceServerMs: Long = 0L,
    @SerialName("progress_updates") val progressUpdates: List<SyncProgressPayload> = emptyList(),
    @SerialName("series_overrides") val seriesOverrides: List<SyncSeriesOverridePayload> = emptyList()
)

@Serializable
data class SyncResponseBody(
    val ok: Boolean = false,
    val error: String? = null,
    @SerialName("server_time_ms") val serverTimeMs: Long = 0L,
    @SerialName("applied_progress") val appliedProgress: Int = 0,
    @SerialName("skipped_stale_progress") val skippedStaleProgress: Int = 0,
    @SerialName("applied_overrides") val appliedOverrides: Int = 0,
    @SerialName("skipped_stale_overrides") val skippedStaleOverrides: Int = 0,
    @SerialName("progress_items") val progressItems: List<SyncProgressPayload> = emptyList(),
    @SerialName("series_overrides") val seriesOverrides: List<SyncSeriesOverridePayload> = emptyList()
)

@Serializable
data class SyncPendingQueue(
    val progress: Map<String, SyncProgressPayload> = emptyMap(),
    val seriesOverrides: Map<String, SyncSeriesOverridePayload> = emptyMap()
)

@Serializable
data class SyncMetaState(
    val progressServerMs: Map<String, Long> = emptyMap(),
    val seriesServerMs: Map<String, Long> = emptyMap()
)

/**
 * Pure, deterministic cross-device matching and conflict resolution helpers.
 * - Primary key: exact content fingerprint (fileSize + SHA-256 head/mid/tail).
 * - Secondary fallback: normalized `seriesTitle|s<season>e<episode>` ONLY for explicit series episodes,
 *   never for movies or unnumbered files so unrelated videos never merge.
 */
object SyncMatching {
    private val NON_ALNUM = Regex("[^a-z0-9]+")
    private val MULTI_SPACE = Regex("\\s+")

    fun normalizeSeriesKey(title: String): String {
        val cleaned = title.lowercase(Locale.ROOT)
            .replace(NON_ALNUM, " ")
            .replace(MULTI_SPACE, " ")
            .trim()
        return if (cleaned.length >= 2) cleaned else ""
    }

    fun buildFallbackKey(
        isSeries: Boolean,
        seriesTitle: String,
        season: Int?,
        episode: Int?
    ): String? {
        if (!isSeries) return null
        if (season == null || season < 0) return null
        if (episode == null || episode <= 0) return null
        val norm = normalizeSeriesKey(seriesTitle)
        if (norm.length < 2) return null
        return "${norm}|s${season}e${episode}"
    }

    /**
     * Decides whether a remote progress update should be applied locally without allowing
     * an older position to overwrite a newer one.
     */
    fun shouldApplyRemoteProgress(
        localPositionMs: Long,
        localIsWatched: Boolean,
        localHasPendingPush: Boolean,
        localKnownServerMs: Long,
        remotePositionMs: Long,
        remoteIsWatched: Boolean,
        remoteServerUpdatedAtMs: Long
    ): Boolean {
        if (remoteServerUpdatedAtMs <= 0L) return false
        if (remoteServerUpdatedAtMs <= localKnownServerMs) return false
        if (!localHasPendingPush) {
            // If this device has never synced this item yet and already has local progress,
            // don't regress to a smaller position unless the remote device marked it watched.
            if (localKnownServerMs == 0L && (localPositionMs > 0L || localIsWatched)) {
                if (remoteIsWatched && !localIsWatched) return true
                if (!remoteIsWatched && localIsWatched) return false
                return remotePositionMs > localPositionMs
            }
            return true
        }
        // Offline conflict: local device also has unsynced edits -> keep whichever is further ahead
        if (remoteIsWatched && !localIsWatched) return true
        if (!remoteIsWatched && localIsWatched) return false
        return remotePositionMs > localPositionMs
    }
}
