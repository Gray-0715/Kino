package com.vela.player.data.torrent

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.util.Log
import com.vela.player.data.preferences.UserPreferencesRepository
import com.vela.player.data.scanner.LibraryScanWorker
import com.vela.player.domain.parser.FilenameParser
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.libtorrent4j.AddTorrentParams
import org.libtorrent4j.AlertListener
import org.libtorrent4j.AnnounceEntry
import org.libtorrent4j.MoveFlags
import org.libtorrent4j.Priority
import org.libtorrent4j.SessionHandle
import org.libtorrent4j.SessionManager
import org.libtorrent4j.SessionParams
import org.libtorrent4j.SettingsPack
import org.libtorrent4j.Sha1Hash
import org.libtorrent4j.TorrentFlags
import org.libtorrent4j.TorrentHandle
import org.libtorrent4j.TorrentInfo
import org.libtorrent4j.TorrentStatus
import org.libtorrent4j.alerts.AddTorrentAlert
import org.libtorrent4j.alerts.Alert
import org.libtorrent4j.alerts.AlertType
import org.libtorrent4j.alerts.FileErrorAlert
import org.libtorrent4j.alerts.MetadataReceivedAlert
import org.libtorrent4j.alerts.SaveResumeDataAlert
import org.libtorrent4j.alerts.StorageMovedAlert
import org.libtorrent4j.alerts.TorrentErrorAlert
import org.libtorrent4j.alerts.TorrentFinishedAlert
import org.libtorrent4j.swig.settings_pack
import org.libtorrent4j.swig.torrent_flags_t
import java.io.File
import java.net.URLDecoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AndroidTorrentEngine @Inject constructor(
    @ApplicationContext private val context: Context,
    private val preferencesRepository: UserPreferencesRepository,
    private val json: Json
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val torrentsDir: File get() = File(context.filesDir, "torrents").apply { mkdirs() }
    private val manifestFile: File get() = File(torrentsDir, "torrents.json")
    private val tempMetaDir: File get() = File(torrentsDir, "meta_tmp").apply { mkdirs() }

    @Volatile private var sessionRef: SessionManager? = null
    private val started = AtomicBoolean(false)
    private var pollJob: Job? = null
    private var settingsJob: Job? = null
    @Volatile private var currentSettings = TorrentSettings()

    private val records = ConcurrentHashMap<String, PersistedTorrentRecord>()
    private val sortedHashes = ConcurrentHashMap.newKeySet<String>()
    private val logLock = Any()
    private val recentLogs = ArrayDeque<String>(256)
    private var networkCallbackRegistered = false

    private fun logDiag(message: String) {
        val ts = runCatching { SimpleDateFormat("HH:mm:ss", Locale.US).format(Date()) }.getOrDefault("--:--:--")
        val line = "[$ts] $message"
        synchronized(logLock) {
            if (recentLogs.size >= 240) recentLogs.removeFirst()
            recentLogs.addLast(line)
        }
        // Use Log.w so release builds (which strip Log.v/d/i) still preserve KinoTorrent diagnostics in logcat
        runCatching { Log.w(LOG_TAG, line) }
    }

    private fun snapshotLogs(): List<String> = synchronized(logLock) { recentLogs.toList() }

    private fun hasAllFilesAccess(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.R || runCatching { Environment.isExternalStorageManager() }.getOrDefault(false)

    private fun appStagingDownloadDir(): File {
        val base = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir
        return File(base, "kino_torrents").apply { mkdirs() }
    }

    private fun isDirectoryWritable(dir: File): Boolean = runCatching {
        val path = dir.path
        if (path.startsWith("content:", ignoreCase = true) || path.startsWith("file:", ignoreCase = true)) return false
        if (!dir.exists() && !dir.mkdirs()) return false
        if (!dir.isDirectory) return false
        val probe = File(dir, ".kino_write_probe_${System.nanoTime()}")
        probe.writeBytes(byteArrayOf(0x4B))
        val ok = probe.isFile
        probe.delete()
        ok
    }.getOrDefault(false)

    private fun resolveWritableSaveDir(requested: File): Pair<File, Boolean> {
        if (isDirectoryWritable(requested)) return requested to false
        val fallback = appStagingDownloadDir()
        logDiag("Save path not writable (${requested.path}, allFilesAccess=${hasAllFilesAccess()}) -> using app storage ${fallback.absolutePath}")
        return fallback to true
    }

    private fun registerNetworkCallback() {
        if (networkCallbackRegistered) return
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        runCatching {
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    scope.launch {
                        logDiag("Network available (onWifi=${isOnWifi()})")
                        enforceWifiPolicy()
                        val mgr = sessionRef
                        if (mgr != null && mgr.isRunning && !mgr.isPaused) {
                            runCatching { mgr.reopenNetworkSockets() }
                            reannounceAllActive()
                        }
                        refreshSnapshot()
                    }
                }

                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    scope.launch {
                        enforceWifiPolicy()
                        refreshSnapshot()
                    }
                }

                override fun onLost(network: Network) {
                    scope.launch {
                        logDiag("Network lost (onWifi=${isOnWifi()})")
                        enforceWifiPolicy()
                        refreshSnapshot()
                    }
                }
            })
            networkCallbackRegistered = true
        }
    }

    private fun reannounceAllActive() {
        val mgr = sessionRef ?: return
        if (!mgr.isRunning) return
        val handles = runCatching { SessionHandle(mgr.swig()).torrents() }.getOrDefault(emptyList())
        for (h in handles) {
            if (!h.isValid) continue
            runCatching {
                h.forceReannounce(0, -1, TorrentHandle.IGNORE_MIN_INTERVAL)
                h.forceDHTAnnounce()
            }
        }
    }

    private val _torrents = MutableStateFlow<List<TorrentItemUi>>(emptyList())
    val torrents: StateFlow<List<TorrentItemUi>> = _torrents.asStateFlow()

    private val _stats = MutableStateFlow(TorrentSessionStats())
    val stats: StateFlow<TorrentSessionStats> = _stats.asStateFlow()

    private val _statusBanner = MutableStateFlow<String?>(null)
    val statusBanner: StateFlow<String?> = _statusBanner.asStateFlow()

    fun clearStatusBanner() {
        _statusBanner.value = null
    }

    fun ensureStartedAsync() {
        if (!started.compareAndSet(false, true)) return
        scope.launch {
            runCatching {
                torrentsDir.mkdirs()
                loadManifest()
                currentSettings = preferencesRepository.settingsFlow.first().torrent
                val s = SessionManager()
                sessionRef = s
                val sp = buildSettingsPack(currentSettings)
                s.addListener(alertListener)
                s.start(SessionParams(sp))
                if (!s.isDhtRunning) runCatching { s.startDht() }
                logDiag("Session started (dht=${s.isDhtRunning}, paused=${s.isPaused}, port=${currentSettings.listenPort}, wifiOnly=${currentSettings.wifiOnly}, onWifi=${isOnWifi()}, allFilesAccess=${hasAllFilesAccess()})")
                registerNetworkCallback()
                enforceWifiPolicy()
                restorePersistedTorrents()
                _stats.value = _stats.value.copy(engineReady = true, engineError = null)
                startPolling()
                observeSettingsChanges()
            }.onFailure { err ->
                logDiag("Session start failed: ${err.message ?: err.javaClass.simpleName}")
                _stats.value = _stats.value.copy(
                    engineReady = false,
                    engineError = "Torrent engine unavailable: ${err.message ?: err.javaClass.simpleName}"
                )
            }
        }
    }

    private fun buildSettingsPack(cfg: TorrentSettings): SettingsPack {
        // Use a delta SettingsPack() (NEVER SettingsPack.defaultSettings()) so applySettings()
        // preserves SessionManager's alert_mask and explicit DHT bootstrap nodes.
        val sp = SettingsPack()
        sp.setEnableDht(true)
        sp.setDhtBootstrapNodes(DHT_BOOTSTRAP_NODES)
        sp.setEnableLsd(true)
        sp.setBoolean(settings_pack.bool_types.enable_upnp.swigValue(), true)
        sp.setBoolean(settings_pack.bool_types.enable_natpmp.swigValue(), true)
        sp.setBoolean(settings_pack.bool_types.enable_incoming_tcp.swigValue(), true)
        sp.setBoolean(settings_pack.bool_types.enable_outgoing_tcp.swigValue(), true)
        sp.setBoolean(settings_pack.bool_types.enable_incoming_utp.swigValue(), true)
        sp.setBoolean(settings_pack.bool_types.enable_outgoing_utp.swigValue(), true)
        sp.setBoolean(settings_pack.bool_types.listen_system_port_fallback.swigValue(), true)
        sp.setBoolean(settings_pack.bool_types.announce_to_all_trackers.swigValue(), true)
        sp.setBoolean(settings_pack.bool_types.announce_to_all_tiers.swigValue(), true)
        sp.setInteger(settings_pack.int_types.in_enc_policy.swigValue(), settings_pack.enc_policy.pe_enabled.swigValue())
        sp.setInteger(settings_pack.int_types.out_enc_policy.swigValue(), settings_pack.enc_policy.pe_enabled.swigValue())
        sp.downloadRateLimit(if (cfg.downloadLimitKbps > 0) cfg.downloadLimitKbps * 1024 else 0)
        sp.uploadRateLimit(if (cfg.uploadLimitKbps > 0) cfg.uploadLimitKbps * 1024 else 0)
        val maxActive = cfg.maxActiveDownloads.coerceIn(1, 20)
        sp.activeDownloads(maxActive)
        sp.setInteger(settings_pack.int_types.active_seeds.swigValue(), maxOf(5, maxActive))
        sp.setInteger(settings_pack.int_types.active_limit.swigValue(), maxOf(20, maxActive * 4))
        val port = cfg.listenPort.coerceIn(1024, 65535)
        sp.listenInterfaces("0.0.0.0:$port,[::]:$port")
        return sp
    }

    private fun observeSettingsChanges() {
        settingsJob?.cancel()
        settingsJob = scope.launch {
            preferencesRepository.settingsFlow.collect { s ->
                val next = s.torrent
                if (next != currentSettings) {
                    currentSettings = next
                    val mgr = sessionRef
                    if (mgr != null && mgr.isRunning) {
                        runCatching { mgr.applySettings(buildSettingsPack(next)) }
                    }
                }
            }
        }
    }

    suspend fun defaultSaveDir(): File {
        val settings = preferencesRepository.settingsFlow.first()
        val configured = settings.torrent.saveFolder.trim()
        if (configured.isNotBlank()) {
            val f = File(configured)
            if (isDirectoryWritable(f)) return f
        }
        for (lib in settings.libraryFolders) {
            if (lib.isBlank() || lib.startsWith("content:", ignoreCase = true)) continue
            val f = File(lib)
            if (isDirectoryWritable(f)) return f
        }
        val pubDownloads = File(Environment.getExternalStorageDirectory(), Environment.DIRECTORY_DOWNLOADS)
        if (isDirectoryWritable(pubDownloads)) return pubDownloads
        return appStagingDownloadDir()
    }

    private suspend fun libraryRootForSorting(fallback: File): File {
        val settings = preferencesRepository.settingsFlow.first()
        val firstLib = settings.libraryFolders.firstOrNull { it.isNotBlank() && !it.startsWith("content:", ignoreCase = true) }
        val configured = settings.torrent.saveFolder.trim().takeIf { it.isNotBlank() && !it.startsWith("content:", ignoreCase = true) }
        return File(firstLib ?: configured ?: fallback.absolutePath)
    }

    private fun isOnWifi(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return true
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ||
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        ) {
            return true
        }
        // When VPN is active on top of Wi-Fi, inspect underlying networks too
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
            @Suppress("DEPRECATION")
            val all = runCatching { cm.allNetworks }.getOrDefault(emptyArray())
            for (n in all) {
                val nc = cm.getNetworkCapabilities(n) ?: continue
                if (nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || nc.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) {
                    return true
                }
            }
        }
        return false
    }

    suspend fun setWifiOnly(enabled: Boolean) {
        preferencesRepository.updateTorrentSettings { it.copy(wifiOnly = enabled) }
        currentSettings = currentSettings.copy(wifiOnly = enabled)
        enforceWifiPolicy()
        refreshSnapshot()
    }

    suspend fun inspectTorrentUri(uri: Uri): Result<TorrentAddPreview> = withContext(Dispatchers.IO) {
        runCatching {
            val bytes = if (uri.scheme == "file" && uri.path != null) {
                File(uri.path!!).readBytes()
            } else {
                context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    ?: error("Unable to read .torrent file.")
            }
            require(bytes.isNotEmpty()) { "Torrent file is empty." }
            val ti = TorrentInfo(bytes)
            buildPreviewFromInfo(uri.toString(), bytes, ti)
        }
    }

    suspend fun inspectMagnet(rawMagnet: String): Result<TorrentAddPreview> = withContext(Dispatchers.IO) {
        runCatching {
            val magnet = rawMagnet.trim()
            require(magnet.startsWith("magnet:?", ignoreCase = true)) {
                "Not a valid magnet link (must start with magnet:?)."
            }
            if (sessionRef?.isRunning != true) {
                ensureStartedAsync()
                repeat(35) {
                    if (sessionRef?.isRunning == true) return@repeat
                    delay(100)
                }
            }
            val mgr = sessionRef
            require(mgr != null && mgr.isRunning) { "Torrent engine is starting up. Try again in a moment." }

            val fetched = if (mgr.isPaused) {
                logDiag("Skipping fetchMagnet wait because session is paused (waitingForWifi=${currentSettings.wifiOnly && !isOnWifi()})")
                null
            } else {
                runCatching { mgr.fetchMagnet(magnet, 18, tempMetaDir) }.getOrNull()
            }

            if (fetched != null && fetched.isNotEmpty()) {
                val ti = TorrentInfo.bdecode(fetched)
                buildPreviewFromInfo(magnet, fetched, ti)
            } else {
                val cfg = preferencesRepository.settingsFlow.first().torrent
                TorrentAddPreview(
                    sourceUriOrPath = magnet,
                    torrentBytes = null,
                    infoHash = extractMagnetHash(magnet) ?: "pending_${System.currentTimeMillis()}",
                    name = extractMagnetDisplayName(magnet) ?: "Magnet download",
                    totalSizeBytes = 0L,
                    files = emptyList(),
                    dangerousFiles = emptyList(),
                    suggestedDestination = defaultSaveDir().absolutePath,
                    autoSort = cfg.autoSortOnComplete,
                    sequential = false
                )
            }
        }
    }

    private suspend fun buildPreviewFromInfo(
        sourceUriOrPath: String,
        torrentBytes: ByteArray,
        ti: TorrentInfo
    ): TorrentAddPreview {
        val fs = ti.files()
        val files = (0 until fs.numFiles()).map { i ->
            val path = fs.filePath(i)
            TorrentFilePreview(
                index = i,
                path = path,
                sizeBytes = fs.fileSize(i),
                selected = true,
                isDangerous = TorrentSafety.isDangerousFile(path),
                isVideo = FilenameParser.isVideoFile(File(path).name)
            )
        }
        val dangerous = files.filter { it.isDangerous }.map { it.path }
        val cfg = preferencesRepository.settingsFlow.first().torrent
        return TorrentAddPreview(
            sourceUriOrPath = sourceUriOrPath,
            torrentBytes = torrentBytes,
            infoHash = ti.infoHash().toHex().lowercase(Locale.ROOT),
            name = ti.name().ifBlank { "Untitled torrent" },
            totalSizeBytes = ti.totalSize(),
            files = files,
            dangerousFiles = dangerous,
            suggestedDestination = defaultSaveDir().absolutePath,
            autoSort = cfg.autoSortOnComplete,
            sequential = false
        )
    }

    suspend fun startDownload(
        preview: TorrentAddPreview,
        selectedFileIndices: Set<Int>,
        destinationDir: File,
        autoSort: Boolean,
        sequential: Boolean
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            if (sessionRef?.isRunning != true) {
                ensureStartedAsync()
                repeat(35) {
                    if (sessionRef?.isRunning == true) return@repeat
                    delay(100)
                }
            }
            val mgr = sessionRef
            require(mgr != null && mgr.isRunning) { "Torrent engine is not running." }
            val (writableDir, usedFallback) = resolveWritableSaveDir(destinationDir)
            if (usedFallback) {
                _statusBanner.value = "Selected folder isn't writable on Android — saving to app storage (${writableDir.name})."
            }

            val flags: torrent_flags_t = if (sequential) TorrentFlags.SEQUENTIAL_DOWNLOAD else torrent_flags_t()
            val magnetUri = preview.sourceUriOrPath.takeIf { it.startsWith("magnet:?", ignoreCase = true) }
            val magnetTrackers = magnetUri?.let { extractMagnetTrackers(it) }.orEmpty()

            val bytes = preview.torrentBytes
            val finalHash: String
            var appliedPriorities: Array<Priority>? = null
            if (bytes != null && bytes.isNotEmpty()) {
                val ti = TorrentInfo.bdecode(bytes)
                finalHash = ti.infoHash().toHex().lowercase(Locale.ROOT)
                torrentFileFor(finalHash).writeBytes(bytes)

                val stale = findHandle(finalHash)
                if (stale != null && (!records.containsKey(finalHash) ||
                        stale.getFlags().and_(TorrentFlags.UPLOAD_MODE).non_zero() ||
                        stale.getFlags().and_(TorrentFlags.STOP_WHEN_READY).non_zero())
                ) {
                    logDiag("Removing stale pre-fetch handle for $finalHash before starting download")
                    runCatching { mgr.remove(stale) }
                    delay(150)
                }

                val priorities = Array(ti.numFiles()) { idx ->
                    if (selectedFileIndices.isEmpty() || idx in selectedFileIndices) Priority.DEFAULT else Priority.IGNORE
                }
                appliedPriorities = priorities
                val resumeFile = resumeFileFor(finalHash).takeIf { it.isFile }
                records[finalHash] = PersistedTorrentRecord(
                    infoHash = finalHash,
                    name = preview.name,
                    magnetUri = magnetUri,
                    savePath = writableDir.absolutePath,
                    autoSort = autoSort,
                    autoSortStatus = AutoSortStatus.NONE,
                    sequential = sequential,
                    pausedByUser = false,
                    ratioStopped = false,
                    addedAtMs = System.currentTimeMillis()
                )
                mgr.download(ti, writableDir, resumeFile, priorities, null, flags)
                logDiag("Added torrent ${preview.name} ($finalHash) to ${writableDir.absolutePath} (${priorities.count { it != Priority.IGNORE }}/${priorities.size} files, +${magnetTrackers.size} magnet trackers)")
            } else {
                finalHash = preview.infoHash.lowercase(Locale.ROOT)
                records[finalHash] = PersistedTorrentRecord(
                    infoHash = finalHash,
                    name = preview.name,
                    magnetUri = magnetUri,
                    savePath = writableDir.absolutePath,
                    autoSort = autoSort,
                    autoSortStatus = AutoSortStatus.NONE,
                    sequential = sequential,
                    pausedByUser = false,
                    ratioStopped = false,
                    addedAtMs = System.currentTimeMillis()
                )
                mgr.download(preview.sourceUriOrPath, writableDir, flags)
                logDiag("Added magnet ${preview.name} ($finalHash) to ${writableDir.absolutePath} (${magnetTrackers.size} magnet trackers)")
            }

            var handle: TorrentHandle? = null
            repeat(12) {
                handle = findHandle(finalHash)
                if (handle != null) return@repeat
                delay(75)
            }
            handle?.let { h ->
                ensureActiveAndInjectTrackers(h, magnetTrackers, appliedPriorities, sequential)
            }

            saveManifest()
            enforceWifiPolicy()
            TorrentForegroundService.startOrUpdate(context)
            refreshSnapshot()
            finalHash
        }
    }

    private fun ensureActiveAndInjectTrackers(
        handle: TorrentHandle,
        extraTrackers: List<String>,
        priorities: Array<Priority>?,
        sequential: Boolean
    ) {
        if (!handle.isValid) return
        runCatching {
            if (extraTrackers.isNotEmpty()) {
                val existing = handle.trackers().map { it.url().trim() }.toSet()
                var injected = 0
                for (url in extraTrackers) {
                    if (url !in existing) {
                        handle.addTracker(AnnounceEntry(url))
                        injected++
                    }
                }
                if (injected > 0) logDiag("Injected $injected magnet tracker(s) into ${handle.infoHash().toHex().take(8)}")
            }
            if (priorities != null) {
                handle.prioritizeFiles(priorities)
            }
            handle.unsetFlags(TorrentFlags.UPLOAD_MODE)
            handle.unsetFlags(TorrentFlags.STOP_WHEN_READY)
            handle.unsetFlags(TorrentFlags.PAUSED)
            handle.setFlags(TorrentFlags.AUTO_MANAGED)
            if (sequential) {
                handle.setFlags(TorrentFlags.SEQUENTIAL_DOWNLOAD)
                handle.torrentFile()?.let { prioritizeVideoEndpoints(handle, it) }
            }
            handle.resume()
            handle.forceReannounce(0, -1, TorrentHandle.IGNORE_MIN_INTERVAL)
            handle.forceDHTAnnounce()
        }.onFailure { err ->
            logDiag("ensureActiveAndInjectTrackers failed: ${err.message}")
        }
    }

    fun forceReannounce(infoHash: String) {
        scope.launch {
            val h = findHandle(infoHash) ?: return@launch
            val rec = records[infoHash]
            val trackers = rec?.magnetUri?.let { extractMagnetTrackers(it) }.orEmpty()
            ensureActiveAndInjectTrackers(h, trackers, null, rec?.sequential == true)
            logDiag("Manual forceReannounce triggered for ${infoHash.take(8)}")
            refreshSnapshot()
        }
    }

    suspend fun getDiagnostics(infoHash: String): TorrentDiagnostics = withContext(Dispatchers.IO) {
        val mgr = sessionRef
        val cfg = currentSettings
        val rec = records[infoHash.lowercase(Locale.ROOT)]
        val h = findHandle(infoHash)
        val st = runCatching { h?.status() }.getOrNull()
        val savePath = runCatching { h?.savePath()?.takeIf { it.isNotBlank() } }.getOrNull() ?: rec?.savePath.orEmpty()
        val writable = savePath.isNotBlank() && isDirectoryWritable(File(savePath))
        val onWifi = isOnWifi()

        val flagsSummary = if (st != null) {
            val f = st.flags()
            buildList {
                if (f.and_(TorrentFlags.PAUSED).non_zero()) add("PAUSED")
                if (f.and_(TorrentFlags.AUTO_MANAGED).non_zero()) add("AUTO_MANAGED")
                if (f.and_(TorrentFlags.SEQUENTIAL_DOWNLOAD).non_zero()) add("SEQUENTIAL")
                if (f.and_(TorrentFlags.UPLOAD_MODE).non_zero()) add("UPLOAD_MODE")
                if (f.and_(TorrentFlags.STOP_WHEN_READY).non_zero()) add("STOP_WHEN_READY")
                if (f.and_(TorrentFlags.SEED_MODE).non_zero()) add("SEED_MODE")
            }.ifEmpty { listOf("NONE") }.joinToString(", ")
        } else "HANDLE_NOT_FOUND"

        val trackerDiags = runCatching {
            h?.trackers().orEmpty().map { tr ->
                val epSummaries = tr.endpoints().mapNotNull { ep ->
                    val ih = ep.infohashV1()
                    val msg = ih.message().orEmpty().trim()
                    when {
                        ih.isWorking -> "working"
                        ih.updating() -> "updating..."
                        msg.isNotBlank() -> "error (fails=${ih.fails()}): $msg"
                        ih.fails() > 0 -> "failed (${ih.fails()}x)"
                        else -> null
                    }
                }.distinct()
                TrackerDiagnostic(
                    url = tr.url(),
                    tier = tr.tier(),
                    verified = tr.isVerified,
                    status = epSummaries.ifEmpty { listOf("pending") }.joinToString(" | ")
                )
            }
        }.getOrDefault(emptyList())

        val filePrios = runCatching {
            val ti = h?.torrentFile()
            val prios = h?.filePriorities()
            if (ti != null && ti.isValid && prios != null) {
                val fs = ti.files()
                (0 until minOf(fs.numFiles(), prios.size)).map { idx ->
                    val p = prios[idx]
                    FilePriorityDiagnostic(
                        index = idx,
                        path = fs.filePath(idx),
                        sizeBytes = fs.fileSize(idx),
                        priorityValue = p.swig().toInt(),
                        priorityName = p.name
                    )
                }
            } else emptyList()
        }.getOrDefault(emptyList())

        val errText = buildList {
            st?.errorCode()?.takeIf { it.isError }?.message?.let { add(it) }
            _stats.value.engineError?.let { add("Engine: $it") }
            if (cfg.wifiOnly && !onWifi) add("Paused by Wi-Fi-only policy")
            if (!writable && savePath.isNotBlank()) add("Save path not writable")
        }.ifEmpty { listOf("None") }.joinToString(" | ")

        TorrentDiagnostics(
            infoHash = infoHash,
            name = st?.name()?.takeIf { it.isNotBlank() } ?: rec?.name ?: infoHash,
            state = st?.state()?.name ?: "UNKNOWN",
            flagsSummary = flagsSummary,
            sessionRunning = mgr?.isRunning == true,
            sessionPaused = mgr?.isPaused == true,
            wifiOnlySetting = cfg.wifiOnly,
            onWifi = onWifi,
            waitingForWifi = cfg.wifiOnly && !onWifi,
            allFilesAccess = hasAllFilesAccess(),
            errorText = errText,
            savePath = savePath.ifBlank { "(unset)" },
            savePathWritable = writable,
            listenPortSetting = cfg.listenPort,
            listenEndpoints = runCatching { mgr?.listenEndpoints().orEmpty() }.getOrDefault(emptyList()),
            dhtRunning = runCatching { mgr?.isDhtRunning == true }.getOrDefault(false),
            dhtNodes = runCatching { mgr?.dhtNodes()?.coerceAtLeast(0L) ?: 0L }.getOrDefault(0L),
            seeds = st?.numSeeds() ?: 0,
            peers = st?.numPeers() ?: 0,
            listSeeds = st?.listSeeds() ?: 0,
            listPeers = st?.listPeers() ?: 0,
            downloadRateBps = st?.downloadPayloadRate()?.toLong()?.coerceAtLeast(0L) ?: 0L,
            uploadRateBps = st?.uploadPayloadRate()?.toLong()?.coerceAtLeast(0L) ?: 0L,
            downloadLimitKbps = cfg.downloadLimitKbps,
            uploadLimitKbps = cfg.uploadLimitKbps,
            maxActiveDownloads = cfg.maxActiveDownloads,
            trackers = trackerDiags,
            filePriorities = filePrios,
            recentLogs = snapshotLogs().takeLast(60)
        )
    }

    fun pause(infoHash: String) {
        scope.launch {
            val h = findHandle(infoHash) ?: return@launch
            h.unsetFlags(TorrentFlags.AUTO_MANAGED)
            h.pause()
            records[infoHash]?.let { records[infoHash] = it.copy(pausedByUser = true) }
            runCatching { h.saveResumeData(TorrentHandle.SAVE_INFO_DICT) }
            saveManifest()
            refreshSnapshot()
        }
    }

    fun resume(infoHash: String) {
        scope.launch {
            val h = findHandle(infoHash) ?: return@launch
            h.setFlags(TorrentFlags.AUTO_MANAGED)
            h.resume()
            records[infoHash]?.let { records[infoHash] = it.copy(pausedByUser = false, ratioStopped = false) }
            saveManifest()
            TorrentForegroundService.startOrUpdate(context)
            refreshSnapshot()
        }
    }

    fun pauseAll() {
        scope.launch {
            val mgr = sessionRef ?: return@launch
            if (!mgr.isRunning) return@launch
            val handles = runCatching { SessionHandle(mgr.swig()).torrents() }.getOrDefault(emptyList())
            for (h in handles) {
                if (!h.isValid) continue
                val hash = h.infoHash().toHex().lowercase(Locale.ROOT)
                runCatching {
                    h.unsetFlags(TorrentFlags.AUTO_MANAGED)
                    h.pause()
                    h.saveResumeData(TorrentHandle.SAVE_INFO_DICT)
                }
                records[hash]?.let { records[hash] = it.copy(pausedByUser = true) }
            }
            saveManifest()
            refreshSnapshot()
        }
    }

    fun resumeAll() {
        scope.launch {
            val mgr = sessionRef ?: return@launch
            if (!mgr.isRunning) return@launch
            val handles = runCatching { SessionHandle(mgr.swig()).torrents() }.getOrDefault(emptyList())
            for (h in handles) {
                if (!h.isValid) continue
                val hash = h.infoHash().toHex().lowercase(Locale.ROOT)
                val rec = records[hash]
                if (rec?.ratioStopped == true) continue
                runCatching {
                    h.setFlags(TorrentFlags.AUTO_MANAGED)
                    h.resume()
                }
                rec?.let { records[hash] = it.copy(pausedByUser = false) }
            }
            saveManifest()
            TorrentForegroundService.startOrUpdate(context)
            refreshSnapshot()
        }
    }

    fun remove(infoHash: String, deleteFiles: Boolean) {
        scope.launch {
            val mgr = sessionRef
            val h = findHandle(infoHash)
            if (mgr != null && h != null && h.isValid) {
                if (deleteFiles) mgr.remove(h, SessionHandle.DELETE_FILES)
                else mgr.remove(h)
            }
            records.remove(infoHash)
            sortedHashes.remove(infoHash)
            runCatching { torrentFileFor(infoHash).delete() }
            runCatching { resumeFileFor(infoHash).delete() }
            saveManifest()
            refreshSnapshot()
        }
    }

    fun enableSequentialForWatch(infoHash: String) {
        scope.launch {
            val h = findHandle(infoHash) ?: return@launch
            h.setFlags(TorrentFlags.SEQUENTIAL_DOWNLOAD)
            h.torrentFile()?.let { prioritizeVideoEndpoints(h, it) }
            records[infoHash]?.let { records[infoHash] = it.copy(sequential = true) }
            saveManifest()
            refreshSnapshot()
        }
    }

    private fun prioritizeVideoEndpoints(handle: TorrentHandle, ti: TorrentInfo) {
        runCatching {
            val fs = ti.files()
            var bestIdx = -1
            var bestSize = -1L
            for (i in 0 until fs.numFiles()) {
                val name = File(fs.filePath(i)).name
                if (FilenameParser.isVideoFile(name) && fs.fileSize(i) > bestSize) {
                    bestSize = fs.fileSize(i)
                    bestIdx = i
                }
            }
            if (bestIdx < 0) return
            val firstPiece = fs.pieceIndexAtFile(bestIdx)
            val lastPiece = fs.lastPieceIndexAtFile(bestIdx)
            val numPieces = ti.numPieces()
            for (p in firstPiece..minOf(firstPiece + 3, lastPiece, numPieces - 1)) {
                handle.piecePriority(p, Priority.TOP_PRIORITY)
            }
            for (p in maxOf(firstPiece, lastPiece - 1)..minOf(lastPiece, numPieces - 1)) {
                handle.piecePriority(p, Priority.TOP_PRIORITY)
            }
        }
    }

    private val alertListener = object : AlertListener {
        override fun types(): IntArray = intArrayOf(
            AlertType.ADD_TORRENT.swig(),
            AlertType.TORRENT_FINISHED.swig(),
            AlertType.SAVE_RESUME_DATA.swig(),
            AlertType.STORAGE_MOVED.swig(),
            AlertType.STORAGE_MOVED_FAILED.swig(),
            AlertType.METADATA_RECEIVED.swig(),
            AlertType.METADATA_FAILED.swig(),
            AlertType.TORRENT_ERROR.swig(),
            AlertType.FILE_ERROR.swig(),
            AlertType.LISTEN_SUCCEEDED.swig(),
            AlertType.LISTEN_FAILED.swig(),
            AlertType.DHT_BOOTSTRAP.swig(),
            AlertType.DHT_ERROR.swig(),
            AlertType.TRACKER_REPLY.swig(),
            AlertType.TRACKER_ERROR.swig(),
            AlertType.TRACKER_WARNING.swig(),
            AlertType.PORTMAP.swig(),
            AlertType.PORTMAP_ERROR.swig(),
            AlertType.STATE_CHANGED.swig()
        )

        override fun alert(alert: Alert<*>) {
            when (alert.type()) {
                AlertType.ADD_TORRENT -> {
                    val a = alert as? AddTorrentAlert ?: return
                    if (a.error().isError) {
                        logDiag("ADD_TORRENT error: ${a.error().message}")
                        return
                    }
                    val h = a.handle()
                    if (!h.isValid) return
                    val hash = h.infoHash().toHex().lowercase(Locale.ROOT)
                    logDiag("ADD_TORRENT: ${a.message()}")
                    val rec = records[hash]
                    if (rec != null && !rec.pausedByUser && !rec.ratioStopped) {
                        scope.launch {
                            val trackers = rec.magnetUri?.let { extractMagnetTrackers(it) }.orEmpty()
                            ensureActiveAndInjectTrackers(h, trackers, null, rec.sequential)
                        }
                    }
                }
                AlertType.SAVE_RESUME_DATA -> {
                    val a = alert as? SaveResumeDataAlert ?: return
                    val h = a.handle()
                    if (!h.isValid) return
                    val hash = h.infoHash().toHex().lowercase(Locale.ROOT)
                    runCatching {
                        resumeFileFor(hash).writeBytes(AddTorrentParams.writeResumeDataBuf(a.params()))
                    }
                }
                AlertType.METADATA_RECEIVED -> {
                    val a = alert as? MetadataReceivedAlert ?: return
                    val h = a.handle()
                    if (!h.isValid) return
                    val hash = h.infoHash().toHex().lowercase(Locale.ROOT)
                    logDiag("METADATA_RECEIVED: ${a.message()}")
                    scope.launch {
                        val ti = h.torrentFile() ?: return@launch
                        records[hash]?.let { rec ->
                            records[hash] = rec.copy(name = ti.name().ifBlank { rec.name })
                            if (rec.sequential) prioritizeVideoEndpoints(h, ti)
                            if (!rec.pausedByUser && !rec.ratioStopped) {
                                val trackers = rec.magnetUri?.let { extractMagnetTrackers(it) }.orEmpty()
                                ensureActiveAndInjectTrackers(h, trackers, null, rec.sequential)
                            }
                            saveManifest()
                        }
                        runCatching { h.saveResumeData(TorrentHandle.SAVE_INFO_DICT) }
                    }
                }
                AlertType.TORRENT_FINISHED -> {
                    val a = alert as? TorrentFinishedAlert ?: return
                    val h = a.handle()
                    if (!h.isValid) return
                    val hash = h.infoHash().toHex().lowercase(Locale.ROOT)
                    logDiag("TORRENT_FINISHED: ${a.message()}")
                    scope.launch { handleTorrentFinished(hash, h) }
                }
                AlertType.STORAGE_MOVED -> {
                    val a = alert as? StorageMovedAlert ?: return
                    val h = a.handle()
                    if (!h.isValid) return
                    val hash = h.infoHash().toHex().lowercase(Locale.ROOT)
                    logDiag("STORAGE_MOVED: ${a.message()}")
                    scope.launch {
                        val moved = h.savePath()
                        records[hash]?.let {
                            records[hash] = it.copy(savePath = moved)
                            saveManifest()
                        }
                        runCatching { h.saveResumeData(TorrentHandle.SAVE_INFO_DICT) }
                        LibraryScanWorker.enqueueImmediateScan(context)
                        refreshSnapshot()
                    }
                }
                AlertType.TORRENT_ERROR -> {
                    val a = alert as? TorrentErrorAlert ?: return
                    val msg = a.error().message
                    val name = runCatching { a.handle().takeIf { it.isValid }?.getName() }.getOrNull().orEmpty()
                    logDiag("TORRENT_ERROR ($name): $msg")
                    if (!msg.isNullOrBlank()) {
                        _statusBanner.value = if (name.isNotBlank()) "Torrent error ($name): $msg" else "Torrent error: $msg"
                    }
                }
                AlertType.FILE_ERROR -> {
                    val a = alert as? FileErrorAlert ?: return
                    val msg = "${a.operation()} on ${a.filename()}: ${a.error().message}"
                    logDiag("FILE_ERROR: $msg")
                    _statusBanner.value = "Storage error: $msg"
                }
                AlertType.LISTEN_SUCCEEDED,
                AlertType.LISTEN_FAILED,
                AlertType.DHT_BOOTSTRAP,
                AlertType.DHT_ERROR,
                AlertType.TRACKER_REPLY,
                AlertType.TRACKER_ERROR,
                AlertType.TRACKER_WARNING,
                AlertType.PORTMAP,
                AlertType.PORTMAP_ERROR,
                AlertType.METADATA_FAILED,
                AlertType.STORAGE_MOVED_FAILED,
                AlertType.STATE_CHANGED -> {
                    logDiag("${alert.type()}: ${alert.message()}")
                }
                else -> Unit
            }
        }
    }

    private suspend fun handleTorrentFinished(hash: String, handle: TorrentHandle) {
        if (!sortedHashes.add(hash)) return
        val rec = records[hash] ?: return
        runCatching { handle.saveResumeData(TorrentHandle.SAVE_INFO_DICT) }

        if (!rec.autoSort) {
            LibraryScanWorker.enqueueImmediateScan(context)
            return
        }
        val ti = handle.torrentFile() ?: run {
            LibraryScanWorker.enqueueImmediateScan(context)
            return
        }
        val fs = ti.files()
        val entries = (0 until fs.numFiles()).map { idx ->
            TorrentFileEntry(relativePath = fs.filePath(idx), sizeBytes = fs.fileSize(idx))
        }
        val currentSaveDir = File(handle.savePath())
        val libRoot = libraryRootForSorting(currentSaveDir)
        val plan = TorrentAutoSorter.planSort(
            torrentName = ti.name().ifBlank { rec.name },
            files = entries,
            libraryRoot = libRoot,
            currentSaveDir = currentSaveDir
        )

        runCatching {
            val targetDir = if (isDirectoryWritable(plan.targetStorageDir)) {
                plan.targetStorageDir
            } else {
                logDiag("Auto-sort target not writable (${plan.targetStorageDir.absolutePath}); keeping completed files in ${currentSaveDir.absolutePath}")
                currentSaveDir
            }
            val alreadyInPlace = runCatching {
                targetDir.canonicalFile == currentSaveDir.canonicalFile
            }.getOrDefault(false)
            if (!alreadyInPlace) {
                handle.moveStorage(targetDir.absolutePath, MoveFlags.DONT_REPLACE)
            }
            records[hash] = rec.copy(
                savePath = targetDir.absolutePath,
                autoSortStatus = if (targetDir == plan.targetStorageDir) plan.status else AutoSortStatus.UNSORTED,
                sortedDestination = if (targetDir == plan.targetStorageDir) plan.summary else "Saved in app storage (grant All files access to move into Library)"
            )
            saveManifest()
            _statusBanner.value = "${rec.name}: ${records[hash]?.sortedDestination ?: plan.summary}"
            if (alreadyInPlace) {
                LibraryScanWorker.enqueueImmediateScan(context)
            }
        }.onFailure { err ->
            records[hash] = rec.copy(
                autoSortStatus = AutoSortStatus.FAILED,
                sortedDestination = "Auto-sort failed: ${err.message}"
            )
            saveManifest()
            LibraryScanWorker.enqueueImmediateScan(context)
        }
        refreshSnapshot()
    }

    private fun startPolling() {
        pollJob?.cancel()
        pollJob = scope.launch {
            var tick = 0
            while (isActive) {
                enforceWifiPolicy()
                refreshSnapshot()
                val mgr = sessionRef
                if (++tick % 30 == 0 && mgr != null && mgr.isRunning) {
                    val handles = runCatching { SessionHandle(mgr.swig()).torrents() }.getOrDefault(emptyList())
                    for (h in handles) {
                        if (h.isValid && h.needSaveResumeData()) {
                            runCatching { h.saveResumeData(TorrentHandle.SAVE_INFO_DICT) }
                        }
                    }
                }
                delay(1000L)
            }
        }
    }

    private fun enforceWifiPolicy() {
        val mgr = sessionRef ?: return
        if (!mgr.isRunning) return
        val waitForWifi = currentSettings.wifiOnly && !isOnWifi()
        if (waitForWifi && !mgr.isPaused) {
            logDiag("Pausing session: Wi-Fi-only enabled and Wi-Fi not connected")
            runCatching { mgr.pause() }
        } else if (!waitForWifi && mgr.isPaused) {
            logDiag("Resuming session: network allowed (wifiOnly=${currentSettings.wifiOnly}, onWifi=${isOnWifi()})")
            runCatching { mgr.resume() }
            reannounceAllActive()
        }
    }

    private fun refreshSnapshot() {
        val mgr = sessionRef ?: return
        if (!mgr.isRunning) return
        val cfg = currentSettings
        val waitingForWifi = cfg.wifiOnly && !isOnWifi()
        val handles = runCatching { SessionHandle(mgr.swig()).torrents() }.getOrDefault(emptyList())
        val items = mutableListOf<TorrentItemUi>()
        var activeDownloads = 0

        for (h in handles) {
            if (!h.isValid) continue
            val st = runCatching { h.status() }.getOrNull() ?: continue
            val hash = h.infoHash().toHex().lowercase(Locale.ROOT)
            val rec = records[hash] ?: PersistedTorrentRecord(
                infoHash = hash,
                name = st.name().ifBlank { hash.take(12) },
                savePath = h.savePath()
            ).also { records[hash] = it }

            val isPausedFlag = (st.flags().and_(TorrentFlags.PAUSED)).non_zero()
            val totalWanted = st.totalWanted().coerceAtLeast(st.total())
            val totalDone = st.totalWantedDone().coerceAtLeast(st.totalDone())
            val progress = if (totalWanted > 0L) (totalDone.toFloat() / totalWanted.toFloat()).coerceIn(0f, 1f) else st.progress().coerceIn(0f, 1f)
            val dlRate = st.downloadPayloadRate().toLong().coerceAtLeast(0L)
            val ulRate = st.uploadPayloadRate().toLong().coerceAtLeast(0L)
            val remaining = (totalWanted - totalDone).coerceAtLeast(0L)
            val eta = if (dlRate > 0L && remaining > 0L) remaining / dlRate else -1L
            val allDown = st.allTimeDownload().coerceAtLeast(totalDone)
            val ratio = if (allDown > 0L) st.allTimeUpload().toFloat() / allDown.toFloat() else 0f

            if (cfg.stopSeedRatio > 0f && !isPausedFlag && (st.isSeeding || st.isFinished) && ratio >= cfg.stopSeedRatio) {
                runCatching {
                    h.unsetFlags(TorrentFlags.AUTO_MANAGED)
                    h.pause()
                    h.saveResumeData(TorrentHandle.SAVE_INFO_DICT)
                }
                records[hash] = rec.copy(ratioStopped = true)
                saveManifest()
            }

            val uiState = when {
                st.errorCode().isError -> TorrentState.ERROR
                isPausedFlag && (st.isFinished || progress >= 0.999f) -> TorrentState.COMPLETED
                isPausedFlag -> TorrentState.PAUSED
                st.state() == TorrentStatus.State.DOWNLOADING_METADATA -> TorrentState.FETCHING_METADATA
                st.state() == TorrentStatus.State.CHECKING_FILES || st.state() == TorrentStatus.State.CHECKING_RESUME_DATA -> TorrentState.CHECKING
                st.state() == TorrentStatus.State.SEEDING -> TorrentState.SEEDING
                st.state() == TorrentStatus.State.FINISHED -> TorrentState.COMPLETED
                st.state() == TorrentStatus.State.DOWNLOADING -> TorrentState.DOWNLOADING
                else -> TorrentState.QUEUED
            }

            if (uiState == TorrentState.DOWNLOADING || uiState == TorrentState.FETCHING_METADATA || uiState == TorrentState.CHECKING) {
                activeDownloads++
            }

            val ti = runCatching { h.torrentFile() }.getOrNull()
            val filePaths = if (ti != null && ti.isValid) {
                val fs = ti.files()
                (0 until fs.numFiles()).map { fs.filePath(it) }
            } else emptyList()
            val dangerous = TorrentSafety.findDangerousFiles(filePaths)

            var primaryVideoPath: String? = null
            var canWatchNow = false
            if (ti != null && ti.isValid) {
                val fs = ti.files()
                var bestIdx = -1
                var bestSize = -1L
                for (i in 0 until fs.numFiles()) {
                    val rel = fs.filePath(i)
                    if (FilenameParser.isVideoFile(File(rel).name) && fs.fileSize(i) > bestSize) {
                        bestSize = fs.fileSize(i)
                        bestIdx = i
                    }
                }
                if (bestIdx >= 0) {
                    val f = File(h.savePath(), fs.filePath(bestIdx))
                    primaryVideoPath = f.absolutePath
                    if (f.isFile) {
                        if (st.isFinished || st.isSeeding || progress >= 0.999f) {
                            canWatchNow = true
                        } else if (rec.sequential) {
                            val firstP = fs.pieceIndexAtFile(bestIdx)
                            val lastP = fs.lastPieceIndexAtFile(bestIdx)
                            val nextP = minOf(firstP + 1, lastP)
                            canWatchNow = h.havePiece(firstP) && h.havePiece(nextP) && h.havePiece(lastP)
                        }
                    }
                }
            }

            items.add(
                TorrentItemUi(
                    infoHash = hash,
                    name = st.name().ifBlank { rec.name },
                    state = uiState,
                    progress = progress,
                    downloadedBytes = totalDone,
                    totalBytes = totalWanted,
                    downloadRateBps = dlRate,
                    uploadRateBps = ulRate,
                    etaSeconds = eta,
                    seeds = st.numSeeds(),
                    peers = st.numPeers(),
                    shareRatio = ratio,
                    savePath = h.savePath().ifBlank { rec.savePath },
                    autoSort = rec.autoSort,
                    autoSortStatus = rec.autoSortStatus,
                    sortedDestination = rec.sortedDestination,
                    hasDangerousFiles = dangerous.isNotEmpty(),
                    dangerousFileNames = dangerous.map { File(it).name }.take(5),
                    sequential = rec.sequential,
                    primaryVideoPath = primaryVideoPath,
                    canWatchNow = canWatchNow,
                    errorMessage = st.errorCode().takeIf { it.isError }?.message,
                    addedAtMs = rec.addedAtMs
                )
            )
        }

        _torrents.value = items.sortedByDescending { it.addedAtMs }
        _stats.value = TorrentSessionStats(
            engineReady = true,
            totalDownloadRateBps = mgr.downloadRate().coerceAtLeast(0L),
            totalUploadRateBps = mgr.uploadRate().coerceAtLeast(0L),
            dhtNodes = mgr.dhtNodes().coerceAtLeast(0L),
            activeCount = activeDownloads,
            waitingForWifi = waitingForWifi,
            engineError = null
        )
    }

    private fun restorePersistedTorrents() {
        val mgr = sessionRef ?: return
        for (rec in records.values) {
            runCatching {
                val (saveDir, _) = resolveWritableSaveDir(File(rec.savePath))
                val tFile = torrentFileFor(rec.infoHash)
                val rFile = resumeFileFor(rec.infoHash).takeIf { it.isFile }
                var flags = torrent_flags_t()
                if (rec.sequential) flags = flags.or_(TorrentFlags.SEQUENTIAL_DOWNLOAD)
                if (rec.pausedByUser || rec.ratioStopped) flags = flags.or_(TorrentFlags.PAUSED)

                if (tFile.isFile) {
                    mgr.download(TorrentInfo(tFile), saveDir, rFile, null, null, flags)
                } else if (!rec.magnetUri.isNullOrBlank()) {
                    mgr.download(rec.magnetUri, saveDir, flags)
                }
                if (rec.autoSortStatus == AutoSortStatus.SORTED || rec.autoSortStatus == AutoSortStatus.UNSORTED) {
                    sortedHashes.add(rec.infoHash)
                }
                logDiag("Restored persisted torrent ${rec.name} (${rec.infoHash.take(8)}, paused=${rec.pausedByUser || rec.ratioStopped})")
            }.onFailure { err ->
                logDiag("Failed restoring ${rec.name}: ${err.message}")
            }
        }
        if (records.values.any { !it.pausedByUser && !it.ratioStopped }) {
            TorrentForegroundService.startOrUpdate(context)
        }
    }

    private fun findHandle(infoHash: String): TorrentHandle? {
        val mgr = sessionRef ?: return null
        if (!mgr.isRunning) return null
        return runCatching {
            val h = mgr.find(Sha1Hash.parseHex(infoHash))
            if (h != null && h.isValid) h else null
        }.getOrNull()
    }

    private fun torrentFileFor(infoHash: String): File = File(torrentsDir, "${infoHash.lowercase(Locale.ROOT)}.torrent")
    private fun resumeFileFor(infoHash: String): File = File(torrentsDir, "${infoHash.lowercase(Locale.ROOT)}.resume")

    private fun loadManifest() {
        if (!manifestFile.isFile) return
        runCatching {
            val list = json.decodeFromString<List<PersistedTorrentRecord>>(manifestFile.readText(Charsets.UTF_8))
            list.forEach { records[it.infoHash.lowercase(Locale.ROOT)] = it }
        }
    }

    private fun saveManifest() {
        runCatching {
            torrentsDir.mkdirs()
            val tmp = File(torrentsDir, "torrents.json.tmp")
            tmp.writeText(json.encodeToString(records.values.toList()), Charsets.UTF_8)
            if (!tmp.renameTo(manifestFile)) {
                tmp.copyTo(manifestFile, overwrite = true)
                tmp.delete()
            }
        }
    }

    companion object {
        const val LOG_TAG = "KinoTorrent"
        const val DHT_BOOTSTRAP_NODES =
            "dht.libtorrent.org:25401,router.bittorrent.com:6881,router.utorrent.com:6881,dht.transmissionbt.com:6881,dht.aelitis.com:6881"

        fun extractMagnetHash(magnet: String): String? {
            val m = Regex("""xt=urn:btih:([A-Za-z0-9]+)""", RegexOption.IGNORE_CASE).find(magnet)
            return m?.groupValues?.getOrNull(1)?.lowercase(Locale.ROOT)
        }

        fun extractMagnetDisplayName(magnet: String): String? {
            val m = Regex("""[?&]dn=([^&]+)""", RegexOption.IGNORE_CASE).find(magnet) ?: return null
            return runCatching { URLDecoder.decode(m.groupValues[1], "UTF-8") }.getOrNull()?.takeIf { it.isNotBlank() }
        }

        fun extractMagnetTrackers(magnet: String): List<String> {
            return Regex("""[?&]tr=([^&]+)""", RegexOption.IGNORE_CASE)
                .findAll(magnet)
                .mapNotNull { m -> runCatching { URLDecoder.decode(m.groupValues[1], "UTF-8").trim() }.getOrNull() }
                .filter { it.isNotBlank() }
                .distinct()
                .toList()
        }
    }
}
