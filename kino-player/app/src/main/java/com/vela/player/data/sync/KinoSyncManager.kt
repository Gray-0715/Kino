package com.vela.player.data.sync

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.util.Log
import androidx.room.withTransaction
import com.vela.player.data.local.VelaDatabase
import com.vela.player.data.local.entity.WatchProgressEntity
import com.vela.player.data.preferences.UserPreferencesRepository
import com.vela.player.data.scanner.ThumbnailGenerator
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class KinoSyncManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val database: VelaDatabase,
    private val preferencesRepository: UserPreferencesRepository,
    private val json: Json
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val syncMutex = Mutex()
    private val queueLock = Any()

    internal var allowHttpForTests: Boolean = false

    private val syncDir: File get() = File(context.filesDir, "sync").apply { mkdirs() }
    private val queueFile: File get() = File(syncDir, "pending_queue.json")
    private val metaFile: File get() = File(syncDir, "sync_meta.json")

    private val _uiState = MutableStateFlow(SyncUiState())
    val uiState: StateFlow<SyncUiState> = _uiState.asStateFlow()

    @Volatile private var lastPullTriggerMs: Long = 0L
    @Volatile private var networkCallbackRegistered: Boolean = false

    init {
        scope.launch {
            val s = preferencesRepository.settingsFlow.first().sync
            val q = loadQueue()
            _uiState.value = SyncUiState(
                isSyncing = false,
                pendingCount = q.progress.size + q.seriesOverrides.size,
                lastSyncAtMs = s.lastSyncAtMs,
                statusMessage = s.lastStatus,
                isError = false
            )
            registerConnectivityCallback()
        }
    }

    private fun registerConnectivityCallback() {
        if (networkCallbackRegistered) return
        val cm = runCatching {
            context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        }.getOrNull() ?: return
        runCatching {
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    scope.launch {
                        val q = loadQueue()
                        if (q.progress.isNotEmpty() || q.seriesOverrides.isNotEmpty()) {
                            syncNowInternal(forceFullPull = false)
                        }
                    }
                }
            })
            networkCallbackRegistered = true
        }
    }

    /**
     * Enqueues a local watch progress change (offline-safe) and attempts an immediate push if sync is enabled.
     * Called on pause, stop, exit, mark watched, reset progress, or hide from continue watching.
     */
    fun onLocalProgressChanged(fingerprint: String, explicitReset: Boolean = false) {
        scope.launch {
            val settings = preferencesRepository.settingsFlow.first().sync
            if (!settings.enabled) return@launch
            enqueueProgressSnapshot(fingerprint, explicitReset)
            syncNowInternal(forceFullPull = false)
        }
    }

    /**
     * Enqueues a series override change (e.g. custom cover choice or series title) and pushes if enabled.
     */
    fun onLocalSeriesOverrideChanged(seriesId: String) {
        scope.launch {
            val settings = preferencesRepository.settingsFlow.first().sync
            if (!settings.enabled) return@launch
            enqueueSeriesOverrideSnapshot(seriesId)
            syncNowInternal(forceFullPull = false)
        }
    }

    /**
     * Pulls remote updates (and flushes any queued offline writes). Throttled so rapid app resumes
     * or Home reloads don't hammer cPanel shared hosting.
     */
    fun pullIfDueAsync(minIntervalMs: Long = 15_000L) {
        val now = System.currentTimeMillis()
        if (now - lastPullTriggerMs < minIntervalMs) return
        lastPullTriggerMs = now
        scope.launch {
            val settings = preferencesRepository.settingsFlow.first().sync
            if (!settings.enabled) return@launch
            syncNowInternal(forceFullPull = false)
        }
    }

    /**
     * Explicit "Sync now" action triggered from Settings.
     * Pushes queued items (plus any unsynced local watch progress on first sync) and pulls remote state.
     */
    suspend fun syncNow(): Result<String> = withContext(Dispatchers.IO) {
        val settings = preferencesRepository.settingsFlow.first().sync
        if (!settings.enabled) {
            val msg = "Sync is turned off."
            _uiState.value = _uiState.value.copy(isSyncing = false, statusMessage = msg, isError = false)
            return@withContext Result.failure(IllegalStateException(msg))
        }
        // On first sync (cursor == 0), seed queue with existing local progress so the new device shares its history
        if (settings.lastServerCursorMs == 0L) {
            seedInitialLocalStateToQueue()
        }
        syncNowInternal(forceFullPull = settings.lastServerCursorMs == 0L)
    }

    private suspend fun seedInitialLocalStateToQueue() {
        val allProgress = database.watchProgressDao().getAllSnapshot()
        val mediaByFp = database.mediaDao().getAllSnapshot().associateBy { it.fingerprint }
        val allSeries = database.seriesDao().getAllSnapshot()
        val meta = loadMeta()
        synchronized(queueLock) {
            val q = loadQueue()
            val updatedProg = q.progress.toMutableMap()
            for (p in allProgress) {
                if (p.positionMs <= 0L && !p.isWatched && !p.hiddenFromContinue) continue
                if (updatedProg.containsKey(p.fingerprint)) continue
                val media = mediaByFp[p.fingerprint]
                val fk = media?.let { SyncMatching.buildFallbackKey(it.isSeries, it.seriesTitle, it.season, it.episode) }
                updatedProg[p.fingerprint] = SyncProgressPayload(
                    fingerprint = p.fingerprint,
                    fallbackKey = fk,
                    positionMs = p.positionMs,
                    durationMs = p.durationMs,
                    isWatched = p.isWatched,
                    hiddenFromContinue = p.hiddenFromContinue,
                    lastPlayedAtMs = p.lastWatchedAtMs,
                    baseServerUpdatedAtMs = meta.progressServerMs[p.fingerprint] ?: 0L,
                    explicitReset = false
                )
            }
            val updatedOv = q.seriesOverrides.toMutableMap()
            for (s in allSeries) {
                val sk = SyncMatching.normalizeSeriesKey(s.title)
                if (sk.isEmpty()) continue
                val coverChoice = encodeCoverChoice(s.customPosterUri, s.posterPath, s.backdropPath)
                if (coverChoice != null || s.tmdbId != null) {
                    if (!updatedOv.containsKey(sk)) {
                        updatedOv[sk] = SyncSeriesOverridePayload(
                            seriesKey = sk,
                            customTitle = s.title,
                            customCoverChoice = coverChoice,
                            tmdbId = s.tmdbId,
                            baseServerUpdatedAtMs = meta.seriesServerMs[sk] ?: 0L
                        )
                    }
                }
            }
            saveQueue(SyncPendingQueue(progress = updatedProg, seriesOverrides = updatedOv))
        }
    }

    private suspend fun enqueueProgressSnapshot(fingerprint: String, explicitReset: Boolean) {
        val prog = database.watchProgressDao().getProgress(fingerprint) ?: return
        val media = database.mediaDao().getByFingerprint(fingerprint)
        val fk = media?.let { SyncMatching.buildFallbackKey(it.isSeries, it.seriesTitle, it.season, it.episode) }
        val meta = loadMeta()
        val payload = SyncProgressPayload(
            fingerprint = fingerprint,
            fallbackKey = fk,
            positionMs = prog.positionMs,
            durationMs = prog.durationMs,
            isWatched = prog.isWatched,
            hiddenFromContinue = prog.hiddenFromContinue,
            lastPlayedAtMs = prog.lastWatchedAtMs,
            baseServerUpdatedAtMs = meta.progressServerMs[fingerprint] ?: 0L,
            explicitReset = explicitReset
        )
        synchronized(queueLock) {
            val q = loadQueue()
            val next = q.copy(progress = q.progress + (fingerprint to payload))
            saveQueue(next)
            _uiState.value = _uiState.value.copy(
                pendingCount = next.progress.size + next.seriesOverrides.size
            )
        }
    }

    private suspend fun enqueueSeriesOverrideSnapshot(seriesId: String) {
        val series = database.seriesDao().getSeries(seriesId) ?: return
        val sk = SyncMatching.normalizeSeriesKey(series.title)
        if (sk.isEmpty()) return
        val meta = loadMeta()
        val coverChoice = encodeCoverChoice(series.customPosterUri, series.posterPath, series.backdropPath) ?: "local"
        val payload = SyncSeriesOverridePayload(
            seriesKey = sk,
            customTitle = series.title,
            customCoverChoice = coverChoice,
            tmdbId = series.tmdbId,
            baseServerUpdatedAtMs = meta.seriesServerMs[sk] ?: 0L
        )
        synchronized(queueLock) {
            val q = loadQueue()
            val next = q.copy(seriesOverrides = q.seriesOverrides + (sk to payload))
            saveQueue(next)
            _uiState.value = _uiState.value.copy(
                pendingCount = next.progress.size + next.seriesOverrides.size
            )
        }
    }

    internal suspend fun syncNowInternal(forceFullPull: Boolean): Result<String> = syncMutex.withLock {
        val settings = preferencesRepository.settingsFlow.first().sync
        if (!settings.enabled) return@withLock Result.failure(IllegalStateException("Sync is disabled."))

        val baseUrl = settings.serverUrl.trim().trimEnd('/')
        val token = settings.authToken.trim()
        val validScheme = baseUrl.startsWith("https://", ignoreCase = true) ||
            (allowHttpForTests && baseUrl.startsWith("http://", ignoreCase = true))
        if (!validScheme) {
            val err = "Sync requires an https:// server URL."
            recordFailure(err)
            return@withLock Result.failure(IllegalArgumentException(err))
        }
        if (token.length < 16) {
            val err = "Enter a valid secret device token (16+ characters)."
            recordFailure(err)
            return@withLock Result.failure(IllegalArgumentException(err))
        }

        val queueSnapshot = synchronized(queueLock) { loadQueue() }
        val pendingTotal = queueSnapshot.progress.size + queueSnapshot.seriesOverrides.size
        _uiState.value = _uiState.value.copy(
            isSyncing = true,
            pendingCount = pendingTotal,
            statusMessage = "Syncing…",
            isError = false
        )

        val request = SyncRequestBody(
            deviceName = settings.deviceName.ifBlank { defaultAndroidDeviceName() },
            sinceServerMs = if (forceFullPull) 0L else settings.lastServerCursorMs,
            progressUpdates = queueSnapshot.progress.values.toList(),
            seriesOverrides = queueSnapshot.seriesOverrides.values.toList()
        )

        val result = runCatching {
            val response = postSyncWithFallback(baseUrl, token, request)
            if (!response.ok) {
                error(response.error ?: "Server rejected sync request.")
            }

            // Remove only the exact items we successfully transmitted (keep any newer edits queued concurrently)
            synchronized(queueLock) {
                val current = loadQueue()
                val remainingProg = current.progress.filterNot { (k, v) -> queueSnapshot.progress[k] == v }
                val remainingOv = current.seriesOverrides.filterNot { (k, v) -> queueSnapshot.seriesOverrides[k] == v }
                saveQueue(SyncPendingQueue(progress = remainingProg, seriesOverrides = remainingOv))
            }

            val merged = applyRemoteResponse(response)
            val nowMs = System.currentTimeMillis()
            val newCursor = maxOf(
                settings.lastServerCursorMs,
                response.serverTimeMs,
                response.progressItems.maxOfOrNull { it.serverUpdatedAtMs } ?: 0L,
                response.seriesOverrides.maxOfOrNull { it.serverUpdatedAtMs } ?: 0L
            )
            val summary = buildString {
                append("Synced")
                val details = mutableListOf<String>()
                if (response.appliedProgress > 0) details.add("pushed ${response.appliedProgress}")
                if (merged.first > 0) details.add("updated ${merged.first}")
                if (merged.second > 0) details.add("${merged.second} series")
                if (details.isNotEmpty()) append(" · ${details.joinToString(", ")}")
                else append(" · up to date")
            }
            preferencesRepository.updateSyncSettings {
                it.copy(
                    lastSyncAtMs = nowMs,
                    lastServerCursorMs = newCursor,
                    lastStatus = summary
                )
            }
            val afterQueue = synchronized(queueLock) { loadQueue() }
            _uiState.value = SyncUiState(
                isSyncing = false,
                pendingCount = afterQueue.progress.size + afterQueue.seriesOverrides.size,
                lastSyncAtMs = nowMs,
                statusMessage = summary,
                isError = false
            )
            summary
        }.onFailure { err ->
            val currentPending = synchronized(queueLock) {
                val q = loadQueue()
                q.progress.size + q.seriesOverrides.size
            }
            val friendly = when {
                err is IOException -> if (currentPending > 0) "Offline · $currentPending change(s) queued" else "Offline · couldn't reach sync server"
                else -> err.message ?: "Sync failed"
            }
            Log.w(LOG_TAG, "Sync failed: ${err.message}")
            recordFailure(friendly)
        }
        result
    }

    private suspend fun recordFailure(message: String) {
        val pending = synchronized(queueLock) {
            val q = loadQueue()
            q.progress.size + q.seriesOverrides.size
        }
        val settings = preferencesRepository.settingsFlow.first().sync
        preferencesRepository.updateSyncSettings { it.copy(lastStatus = message) }
        _uiState.value = SyncUiState(
            isSyncing = false,
            pendingCount = pending,
            lastSyncAtMs = settings.lastSyncAtMs,
            statusMessage = message,
            isError = true
        )
    }

    private fun postSyncWithFallback(
        baseUrl: String,
        token: String,
        body: SyncRequestBody
    ): SyncResponseBody {
        val payloadStr = json.encodeToString(body)
        val primaryUrl = "$baseUrl/sync"
        val (code1, text1) = executePost(primaryUrl, token, payloadStr)
        if (code1 == 404) {
            val fallbackUrl = "$baseUrl/index.php?action=sync"
            val (code2, text2) = executePost(fallbackUrl, token, payloadStr)
            return parseSyncResponse(code2, text2)
        }
        return parseSyncResponse(code1, text1)
    }

    private fun executePost(urlStr: String, token: String, payloadJson: String): Pair<Int, String> {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 10_000
            readTimeout = 15_000
            doOutput = true
            useCaches = false
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Accept", "application/json")
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("X-Kino-Token", token)
        }
        return try {
            conn.outputStream.use { out ->
                out.write(payloadJson.toByteArray(Charsets.UTF_8))
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            code to text
        } finally {
            conn.disconnect()
        }
    }

    private fun parseSyncResponse(httpCode: Int, responseText: String): SyncResponseBody {
        val parsed = runCatching { json.decodeFromString<SyncResponseBody>(responseText) }.getOrNull()
        if (httpCode in 200..299 && parsed != null) return parsed
        val serverMsg = parsed?.error?.takeIf { it.isNotBlank() }
        val message = when (httpCode) {
            401 -> serverMsg ?: "Authentication failed (401) — check your device token."
            403 -> serverMsg ?: "Forbidden (403) — verify HTTPS is enabled on your server."
            429 -> serverMsg ?: "Rate limited (429) — retry shortly."
            404 -> "Sync endpoint not found (404) — check Server URL."
            else -> serverMsg ?: "Server error (HTTP $httpCode)."
        }
        throw IllegalStateException(message)
    }

    private suspend fun applyRemoteResponse(response: SyncResponseBody): Pair<Int, Int> {
        var appliedProgress = 0
        var appliedOverrides = 0
        val meta = loadMeta()
        val nextProgMeta = meta.progressServerMs.toMutableMap()
        val nextSeriesMeta = meta.seriesServerMs.toMutableMap()
        val currentQueue = synchronized(queueLock) { loadQueue() }

        val allMedia = database.mediaDao().getAllSnapshot()
        val mediaByFp = allMedia.associateBy { it.fingerprint }
        // Build fallback index ONLY for explicit series episodes so unrelated files never match
        val mediaByFallback = mutableMapOf<String, MutableList<String>>()
        for (m in allMedia) {
            val fk = SyncMatching.buildFallbackKey(m.isSeries, m.seriesTitle, m.season, m.episode) ?: continue
            mediaByFallback.getOrPut(fk) { mutableListOf() }.add(m.fingerprint)
        }

        database.withTransaction {
            val progressDao = database.watchProgressDao()
            val mediaDao = database.mediaDao()

            for (remote in response.progressItems) {
                val targetFingerprints = mutableListOf<String>()
                if (mediaByFp.containsKey(remote.fingerprint)) {
                    targetFingerprints.add(remote.fingerprint)
                } else if (!remote.fallbackKey.isNullOrBlank()) {
                    mediaByFallback[remote.fallbackKey.lowercase(Locale.ROOT)]?.let { matches ->
                        targetFingerprints.addAll(matches)
                    }
                }
                // Even if the file isn't scanned yet on this device, track primary fingerprint server timestamp
                if (targetFingerprints.isEmpty()) {
                    nextProgMeta[remote.fingerprint] = maxOf(
                        nextProgMeta[remote.fingerprint] ?: 0L,
                        remote.serverUpdatedAtMs
                    )
                    continue
                }

                for (fp in targetFingerprints.distinct()) {
                    val local = progressDao.getProgress(fp)
                    val knownServerMs = nextProgMeta[fp] ?: 0L
                    val hasPending = currentQueue.progress.containsKey(fp)
                    val shouldApply = SyncMatching.shouldApplyRemoteProgress(
                        localPositionMs = local?.positionMs ?: 0L,
                        localIsWatched = local?.isWatched ?: false,
                        localHasPendingPush = hasPending,
                        localKnownServerMs = knownServerMs,
                        remotePositionMs = remote.positionMs,
                        remoteIsWatched = remote.isWatched,
                        remoteServerUpdatedAtMs = remote.serverUpdatedAtMs
                    )
                    nextProgMeta[fp] = maxOf(knownServerMs, remote.serverUpdatedAtMs)
                    if (!shouldApply) continue

                    val localMedia = mediaByFp[fp]
                    val effectiveDur = local?.durationMs?.takeIf { it > 0L }
                        ?: localMedia?.durationMs?.takeIf { it > 0L }
                        ?: remote.durationMs
                    val clampedPos = if (effectiveDur > 0L) remote.positionMs.coerceIn(0L, effectiveDur) else remote.positionMs.coerceAtLeast(0L)
                    val merged = (local ?: WatchProgressEntity(fingerprint = fp)).copy(
                        positionMs = clampedPos,
                        durationMs = effectiveDur,
                        isWatched = remote.isWatched,
                        hiddenFromContinue = remote.hiddenFromContinue,
                        lastWatchedAtMs = maxOf(local?.lastWatchedAtMs ?: 0L, remote.lastPlayedAtMs, remote.serverUpdatedAtMs)
                    )
                    progressDao.upsert(merged)
                    if (remote.isWatched || clampedPos > 0L) {
                        mediaDao.clearNewBadge(fp)
                    }
                    if (remote.isWatched && localMedia != null && ThumbnailGenerator.isResumeThumbnailPath(localMedia.thumbnailPath)) {
                        val base = File(File(context.filesDir, "thumbnails"), "${fp}_v3.jpg")
                        if (base.isFile) mediaDao.updateThumbnailPath(fp, base.absolutePath)
                    }
                    appliedProgress++
                }
            }

            // Apply series overrides (custom cover preference / TMDB ID) without touching video files
            if (response.seriesOverrides.isNotEmpty()) {
                val seriesDao = database.seriesDao()
                val allSeries = seriesDao.getAllSnapshot()
                val seriesByKey = allSeries.groupBy { SyncMatching.normalizeSeriesKey(it.title) }
                for (ov in response.seriesOverrides) {
                    val sk = SyncMatching.normalizeSeriesKey(ov.seriesKey)
                    if (sk.isEmpty()) continue
                    val knownMs = nextSeriesMeta[sk] ?: 0L
                    if (ov.serverUpdatedAtMs <= knownMs) continue
                    nextSeriesMeta[sk] = ov.serverUpdatedAtMs
                    val matchingSeries = seriesByKey[sk].orEmpty()
                    for (s in matchingSeries) {
                        var changed = false
                        var updated = s
                        when (val choice = ov.customCoverChoice?.trim().orEmpty()) {
                            "local" -> {
                                if (!s.customPosterUri.isNullOrBlank()) {
                                    updated = updated.copy(customPosterUri = null)
                                    changed = true
                                }
                            }
                            else -> {
                                if (choice.startsWith("https://", ignoreCase = true) && s.customPosterUri != choice) {
                                    updated = updated.copy(customPosterUri = choice)
                                    changed = true
                                }
                            }
                        }
                        if (ov.tmdbId != null && ov.tmdbId > 0 && updated.tmdbId == null) {
                            updated = updated.copy(tmdbId = ov.tmdbId)
                            changed = true
                        }
                        if (changed) {
                            seriesDao.upsert(updated.copy(updatedAtMs = System.currentTimeMillis()))
                            appliedOverrides++
                        }
                    }
                }
            }
        }

        saveMeta(SyncMetaState(progressServerMs = nextProgMeta, seriesServerMs = nextSeriesMeta))
        return appliedProgress to appliedOverrides
    }

    private fun encodeCoverChoice(customPosterUri: String?, posterPath: String?, backdropPath: String?): String? {
        if (!customPosterUri.isNullOrBlank()) {
            return if (customPosterUri.startsWith("https://", ignoreCase = true)) {
                customPosterUri
            } else {
                "custom:${File(customPosterUri).name}"
            }
        }
        if (!posterPath.isNullOrBlank() || !backdropPath.isNullOrBlank()) {
            return "tmdb"
        }
        return null
    }

    private fun loadQueue(): SyncPendingQueue {
        if (!queueFile.isFile) return SyncPendingQueue()
        return runCatching {
            json.decodeFromString<SyncPendingQueue>(queueFile.readText(Charsets.UTF_8))
        }.getOrDefault(SyncPendingQueue())
    }

    private fun saveQueue(queue: SyncPendingQueue) {
        runCatching {
            syncDir.mkdirs()
            val tmp = File(syncDir, "pending_queue.json.tmp")
            tmp.writeText(json.encodeToString(queue), Charsets.UTF_8)
            if (!tmp.renameTo(queueFile)) {
                tmp.copyTo(queueFile, overwrite = true)
                tmp.delete()
            }
        }
    }

    private fun loadMeta(): SyncMetaState {
        if (!metaFile.isFile) return SyncMetaState()
        return runCatching {
            json.decodeFromString<SyncMetaState>(metaFile.readText(Charsets.UTF_8))
        }.getOrDefault(SyncMetaState())
    }

    private fun saveMeta(meta: SyncMetaState) {
        runCatching {
            syncDir.mkdirs()
            val tmp = File(syncDir, "sync_meta.json.tmp")
            tmp.writeText(json.encodeToString(meta), Charsets.UTF_8)
            if (!tmp.renameTo(metaFile)) {
                tmp.copyTo(metaFile, overwrite = true)
                tmp.delete()
            }
        }
    }

    companion object {
        private const val LOG_TAG = "KinoSync"
    }
}
