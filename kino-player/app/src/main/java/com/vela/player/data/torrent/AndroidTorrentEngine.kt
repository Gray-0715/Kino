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
    private val initializingHashes = ConcurrentHashMap.newKeySet<String>()
    private val portMapOk = AtomicBoolean(false)
    private val portMapFailed = AtomicBoolean(false)
    private val incomingPeerSeen = AtomicBoolean(false)
    private val listenOk = AtomicBoolean(false)
    private val listenFailed = AtomicBoolean(false)
    @Volatile private var boundListenPort: Int = 0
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
        // Tuned to match/beat qBittorrent defaults on Android (DHT, PEX, LSD, UPnP/NAT-PMP,
        // prefer_tcp mixed-mode, generous connection/upload slots, request queue & disk cache).
        val sp = SettingsPack()
        sp.setEnableDht(true)
        sp.setDhtBootstrapNodes(DHT_BOOTSTRAP_NODES)
        sp.setBoolean(settings_pack.bool_types.use_dht_as_fallback.swigValue(), false)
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
        sp.setBoolean(settings_pack.bool_types.rate_limit_ip_overhead.swigValue(), false)
        sp.setBoolean(settings_pack.bool_types.allow_multiple_connections_per_ip.swigValue(), true)
        sp.setBoolean(settings_pack.bool_types.strict_end_game_mode.swigValue(), true)
        sp.setBoolean(settings_pack.bool_types.validate_https_trackers.swigValue(), false)
        sp.setBoolean(settings_pack.bool_types.dont_count_slow_torrents.swigValue(), true)
        sp.setBoolean(settings_pack.bool_types.piece_extent_affinity.swigValue(), true)
        sp.setBoolean(settings_pack.bool_types.enable_ip_notifier.swigValue(), true)
        sp.setInteger(settings_pack.int_types.in_enc_policy.swigValue(), settings_pack.enc_policy.pe_enabled.swigValue())
        sp.setInteger(settings_pack.int_types.out_enc_policy.swigValue(), settings_pack.enc_policy.pe_enabled.swigValue())
        // Prefer TCP over uTP congestion scaling so slow uTP peers don't throttle fast TCP links
        sp.setInteger(
            settings_pack.int_types.mixed_mode_algorithm.swigValue(),
            settings_pack.bandwidth_mixed_algo_t.prefer_tcp.swigValue()
        )
        sp.setInteger(
            settings_pack.int_types.choking_algorithm.swigValue(),
            settings_pack.choking_algorithm_t.rate_based_choker.swigValue()
        )
        sp.setInteger(
            settings_pack.int_types.seed_choking_algorithm.swigValue(),
            settings_pack.seed_choking_algorithm_t.fastest_upload.swigValue()
        )
        // Connection, upload slot & pipelining limits (qBittorrent-grade on mobile)
        sp.setInteger(settings_pack.int_types.connections_limit.swigValue(), 250)
        sp.setInteger(settings_pack.int_types.unchoke_slots_limit.swigValue(), 12)
        sp.setInteger(settings_pack.int_types.num_optimistic_unchoke_slots.swigValue(), 2)
        sp.setInteger(settings_pack.int_types.connection_speed.swigValue(), 50)
        sp.setInteger(settings_pack.int_types.peer_connect_timeout.swigValue(), 10)
        sp.setInteger(settings_pack.int_types.max_peerlist_size.swigValue(), 4000)
        sp.setInteger(settings_pack.int_types.max_out_request_queue.swigValue(), 1500)
        sp.setInteger(settings_pack.int_types.max_allowed_in_request_queue.swigValue(), 1500)
        sp.setInteger(settings_pack.int_types.request_queue_time.swigValue(), 3)
        sp.setInteger(settings_pack.int_types.send_buffer_watermark.swigValue(), 2 * 1024 * 1024)
        sp.setInteger(settings_pack.int_types.send_buffer_low_watermark.swigValue(), 512 * 1024)
        sp.setInteger(settings_pack.int_types.send_buffer_watermark_factor.swigValue(), 150)
        // Disk cache & I/O
        sp.setInteger(settings_pack.int_types.aio_threads.swigValue(), 4)
        sp.setInteger(settings_pack.int_types.max_queued_disk_bytes.swigValue(), 6 * 1024 * 1024)
        sp.setInteger(settings_pack.int_types.checking_mem_usage.swigValue(), 256)
        sp.setInteger(settings_pack.int_types.file_pool_size.swigValue(), 40)
        // Rate limits (0 = unlimited)
        sp.downloadRateLimit(if (cfg.downloadLimitKbps > 0) cfg.downloadLimitKbps * 1024 else 0)
        sp.uploadRateLimit(if (cfg.uploadLimitKbps > 0) cfg.uploadLimitKbps * 1024 else 0)
        // Queue limits
        val maxActive = cfg.maxActiveDownloads.coerceIn(1, 20)
        sp.activeDownloads(maxActive)
        sp.setInteger(settings_pack.int_types.active_seeds.swigValue(), maxOf(10, maxActive * 2))
        sp.setInteger(settings_pack.int_types.active_limit.swigValue(), maxOf(50, maxActive * 6))
        sp.setInteger(settings_pack.int_types.active_checking.swigValue(), 3)
        sp.setInteger(settings_pack.int_types.active_dht_limit.swigValue(), 88)
        sp.setInteger(settings_pack.int_types.active_tracker_limit.swigValue(), 1600)
        sp.setInteger(settings_pack.int_types.active_lsd_limit.swigValue(), 60)
        sp.setInteger(settings_pack.int_types.inactive_down_rate.swigValue(), 2048)
        sp.setInteger(settings_pack.int_types.inactive_up_rate.swigValue(), 2048)
        val port = cfg.listenPort.coerceIn(1024, 65535)
        boundListenPort = port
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

            val enrichedMagnet = TorrentSelectionMath.appendPublicTrackersToMagnet(magnet)
            val fetched = if (mgr.isPaused) {
                logDiag("Skipping fetchMagnet wait because session is paused (waitingForWifi=${currentSettings.wifiOnly && !isOnWifi()})")
                null
            } else {
                runCatching { mgr.fetchMagnet(enrichedMagnet, 18, tempMetaDir) }.getOrNull()
            }

            if (fetched != null && fetched.isNotEmpty()) {
                val ti = TorrentInfo.bdecode(fetched)
                buildPreviewFromInfo(enrichedMagnet, fetched, ti)
            } else {
                val cfg = preferencesRepository.settingsFlow.first().torrent
                TorrentAddPreview(
                    sourceUriOrPath = enrichedMagnet,
                    torrentBytes = null,
                    infoHash = extractMagnetHash(enrichedMagnet) ?: "pending_${System.currentTimeMillis()}",
                    name = extractMagnetDisplayName(enrichedMagnet) ?: "Magnet download",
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

            val rawMagnetUri = preview.sourceUriOrPath.takeIf { it.startsWith("magnet:?", ignoreCase = true) }
            val magnetUri = rawMagnetUri?.let { TorrentSelectionMath.appendPublicTrackersToMagnet(it) }
            val magnetTrackers = magnetUri?.let { extractMagnetTrackers(it) }.orEmpty()

            val bytes = preview.torrentBytes
            val finalHash: String
            var appliedPriorities: Array<Priority>? = null
            var isPrivateTorrent = false
            var waitForMetadataStop = false
            if (bytes != null && bytes.isNotEmpty()) {
                val ti = TorrentInfo.bdecode(bytes)
                isPrivateTorrent = ti.isPrivate
                finalHash = ti.infoHash().toHex().lowercase(Locale.ROOT)
                initializingHashes.add(finalHash)
                try {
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

                    val chosenSet = if (selectedFileIndices.isNotEmpty()) {
                        selectedFileIndices.filter { it in 0 until ti.numFiles() }.toSet()
                    } else {
                        (0 until ti.numFiles()).toSet()
                    }
                    val priorities = Array(ti.numFiles()) { idx ->
                        if (idx in chosenSet) Priority.DEFAULT else Priority.IGNORE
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
                        selectedFileIndices = chosenSet.sorted(),
                        addedAtMs = System.currentTimeMillis()
                    )
                    // Add PAUSED first with exact file priorities so zero unwanted bytes are ever requested
                    var pausedFlags = TorrentFlags.PAUSED
                    if (sequential) pausedFlags = pausedFlags.or_(TorrentFlags.SEQUENTIAL_DOWNLOAD)
                    mgr.download(ti, writableDir, resumeFile, priorities, null, pausedFlags)
                    logDiag("Added torrent paused ${preview.name} ($finalHash) to ${writableDir.absolutePath} (${priorities.count { it != Priority.IGNORE }}/${priorities.size} files, private=$isPrivateTorrent)")
                } catch (e: Throwable) {
                    initializingHashes.remove(finalHash)
                    throw e
                }
            } else {
                finalHash = preview.infoHash.lowercase(Locale.ROOT)
                waitForMetadataStop = true
                initializingHashes.add(finalHash)
                try {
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
                        selectedFileIndices = null,
                        addedAtMs = System.currentTimeMillis()
                    )
                    // Fetch metadata first and stop before downloading data so METADATA_RECEIVED applies priorities cleanly
                    var metaFlags = TorrentFlags.STOP_WHEN_READY
                    if (sequential) metaFlags = metaFlags.or_(TorrentFlags.SEQUENTIAL_DOWNLOAD)
                    mgr.download(magnetUri ?: preview.sourceUriOrPath, writableDir, metaFlags)
                    logDiag("Added magnet (stop-when-ready for metadata) ${preview.name} ($finalHash) to ${writableDir.absolutePath} (${magnetTrackers.size} trackers)")
                } catch (e: Throwable) {
                    initializingHashes.remove(finalHash)
                    throw e
                }
            }

            try {
                var handle: TorrentHandle? = null
                repeat(20) {
                    handle = findHandle(finalHash)
                    if (handle != null) return@repeat
                    delay(75)
                }
                val extraTrackers = if (isPrivateTorrent) {
                    emptyList()
                } else {
                    (magnetTrackers + TorrentSelectionMath.PUBLIC_TRACKERS).distinct()
                }
                handle?.let { h ->
                    if (waitForMetadataStop) {
                        injectTrackers(h, extraTrackers)
                        h.unsetFlags(TorrentFlags.UPLOAD_MODE)
                        h.unsetFlags(TorrentFlags.DISABLE_PEX)
                        h.unsetFlags(TorrentFlags.DISABLE_DHT)
                        h.unsetFlags(TorrentFlags.DISABLE_LSD)
                        h.unsetFlags(TorrentFlags.PAUSED)
                        h.setFlags(TorrentFlags.AUTO_MANAGED)
                        h.resume()
                        h.forceReannounce(0, -1, TorrentHandle.IGNORE_MIN_INTERVAL)
                        h.forceDHTAnnounce()
                    } else {
                        ensureActiveAndInjectTrackers(h, extraTrackers, appliedPriorities, sequential)
                    }
                }
            } finally {
                initializingHashes.remove(finalHash)
            }

            saveManifest()
            enforceWifiPolicy()
            TorrentForegroundService.startOrUpdate(context)
            refreshSnapshot()
            finalHash
        }
    }

    private fun injectTrackers(handle: TorrentHandle, extraTrackers: List<String>) {
        if (!handle.isValid || extraTrackers.isEmpty()) return
        val ti = runCatching { handle.torrentFile() }.getOrNull()
        if (ti != null && ti.isValid && ti.isPrivate) return
        val existing = handle.trackers().map { it.url().trim().lowercase(Locale.ROOT) }.toSet()
        var injected = 0
        for (url in extraTrackers) {
            if (url.trim().lowercase(Locale.ROOT) !in existing) {
                handle.addTracker(AnnounceEntry(url))
                injected++
            }
        }
        if (injected > 0) logDiag("Injected $injected tracker(s) into ${handle.infoHash().toHex().take(8)}")
    }

    private fun ensureActiveAndInjectTrackers(
        handle: TorrentHandle,
        extraTrackers: List<String>,
        priorities: Array<Priority>?,
        sequential: Boolean
    ) {
        if (!handle.isValid) return
        runCatching {
            injectTrackers(handle, extraTrackers)
            if (priorities != null) {
                handle.prioritizeFiles(priorities)
            }
            val ti = runCatching { handle.torrentFile() }.getOrNull()
            val effectivePrios = priorities ?: runCatching { handle.filePriorities() }.getOrNull()
            handle.unsetFlags(TorrentFlags.UPLOAD_MODE)
            handle.unsetFlags(TorrentFlags.STOP_WHEN_READY)
            if (ti == null || !ti.isValid || !ti.isPrivate) {
                handle.unsetFlags(TorrentFlags.DISABLE_PEX)
                handle.unsetFlags(TorrentFlags.DISABLE_DHT)
                handle.unsetFlags(TorrentFlags.DISABLE_LSD)
            }
            if (sequential) {
                handle.setFlags(TorrentFlags.SEQUENTIAL_DOWNLOAD)
                if (ti != null && ti.isValid) {
                    prioritizeVideoEndpoints(handle, ti, effectivePrios)
                }
            } else {
                handle.unsetFlags(TorrentFlags.SEQUENTIAL_DOWNLOAD)
            }
            handle.unsetFlags(TorrentFlags.PAUSED)
            handle.setFlags(TorrentFlags.AUTO_MANAGED)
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

    fun enableSequentialForWatch(infoHash: String) = setSequential(infoHash, true)

    fun setSequential(infoHash: String, enabled: Boolean) {
        scope.launch {
            val h = findHandle(infoHash) ?: return@launch
            val ti = runCatching { h.torrentFile() }.getOrNull()
            val prios = runCatching { h.filePriorities() }.getOrNull()
            if (enabled) {
                h.setFlags(TorrentFlags.SEQUENTIAL_DOWNLOAD)
                if (ti != null && ti.isValid) {
                    prioritizeVideoEndpoints(h, ti, prios)
                }
            } else {
                h.unsetFlags(TorrentFlags.SEQUENTIAL_DOWNLOAD)
                runCatching { h.clearPieceDeadlines() }
                if (prios != null) {
                    runCatching { h.prioritizeFiles(prios) }
                }
            }
            records[infoHash]?.let { records[infoHash] = it.copy(sequential = enabled) }
            runCatching { h.saveResumeData(TorrentHandle.SAVE_INFO_DICT) }
            saveManifest()
            logDiag("Sequential mode set to $enabled for ${infoHash.take(8)}")
            refreshSnapshot()
        }
    }

    suspend fun getTorrentFiles(infoHash: String): List<TorrentFileItem> = withContext(Dispatchers.IO) {
        val h = findHandle(infoHash) ?: return@withContext emptyList()
        val ti = runCatching { h.torrentFile() }.getOrNull()?.takeIf { it.isValid } ?: return@withContext emptyList()
        val fs = ti.files()
        val prios = runCatching { h.filePriorities() }.getOrNull()
        val prog = runCatching { h.fileProgress(TorrentHandle.PIECE_GRANULARITY) }.getOrNull()
        val numFiles = fs.numFiles()
        (0 until numFiles).map { idx ->
            val path = fs.filePath(idx)
            val size = fs.fileSize(idx)
            val isSelected = prios == null || idx >= prios.size || prios[idx] != Priority.IGNORE
            val downloaded = if (isSelected && prog != null && idx < prog.size) {
                prog[idx].coerceIn(0L, size)
            } else 0L
            TorrentFileItem(
                index = idx,
                path = path,
                sizeBytes = size,
                downloadedBytes = downloaded,
                selected = isSelected,
                isDangerous = TorrentSafety.isDangerousFile(path),
                isVideo = FilenameParser.isVideoFile(File(path).name)
            )
        }
    }

    suspend fun updateFileSelection(infoHash: String, selectedIndices: Set<Int>): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val h = findHandle(infoHash) ?: error("Torrent not found.")
            val ti = h.torrentFile()?.takeIf { it.isValid } ?: error("Torrent metadata is not ready yet.")
            val numFiles = ti.numFiles()
            require(selectedIndices.any { it in 0 until numFiles }) { "Select at least one file." }
            val chosenSet = selectedIndices.filter { it in 0 until numFiles }.toSet()
            val priorities = Array(numFiles) { idx ->
                if (idx in chosenSet) Priority.DEFAULT else Priority.IGNORE
            }
            val prevPrios = runCatching { h.filePriorities() }.getOrNull()
            val addedMoreFiles = prevPrios != null && chosenSet.any { idx ->
                idx < prevPrios.size && prevPrios[idx] == Priority.IGNORE
            }
            runCatching { h.clearPieceDeadlines() }
            h.prioritizeFiles(priorities)
            val rec = records[infoHash]
            if (rec != null) {
                records[infoHash] = rec.copy(
                    selectedFileIndices = chosenSet.sorted(),
                    pausedByUser = if (addedMoreFiles) false else rec.pausedByUser,
                    ratioStopped = if (addedMoreFiles) false else rec.ratioStopped
                )
                if (rec.sequential) {
                    prioritizeVideoEndpoints(h, ti, priorities)
                }
            }
            if (addedMoreFiles) {
                sortedHashes.remove(infoHash)
                h.unsetFlags(TorrentFlags.PAUSED)
                h.setFlags(TorrentFlags.AUTO_MANAGED)
                h.resume()
                TorrentForegroundService.startOrUpdate(context)
            }
            runCatching { h.saveResumeData(TorrentHandle.SAVE_INFO_DICT) }
            saveManifest()
            logDiag("Updated file selection for ${infoHash.take(8)}: ${chosenSet.size}/$numFiles files selected")
            refreshSnapshot()
        }
    }

    private fun prioritizeVideoEndpoints(
        handle: TorrentHandle,
        ti: TorrentInfo,
        priorities: Array<Priority>? = null
    ) {
        runCatching {
            val fs = ti.files()
            val prios = priorities ?: runCatching { handle.filePriorities() }.getOrNull()
            val prog = runCatching { handle.fileProgress(TorrentHandle.PIECE_GRANULARITY) }.getOrNull()
            var targetIdx = -1
            var fallbackIdx = -1
            for (i in 0 until fs.numFiles()) {
                if (prios != null && i < prios.size && prios[i] == Priority.IGNORE) continue
                val name = File(fs.filePath(i)).name
                if (!FilenameParser.isVideoFile(name)) continue
                if (fallbackIdx < 0) fallbackIdx = i
                val size = fs.fileSize(i)
                val done = if (prog != null && i < prog.size) prog[i] else 0L
                if (size > 0L && done < size) {
                    targetIdx = i
                    break
                }
            }
            val bestIdx = if (targetIdx >= 0) targetIdx else fallbackIdx
            if (bestIdx < 0) return
            val firstPiece = fs.pieceIndexAtFile(bestIdx)
            val lastPiece = fs.lastPieceIndexAtFile(bestIdx)
            val (headRange, tailRange) = TorrentSelectionMath.computeSequentialPieceRanges(
                firstPiece = firstPiece,
                lastPiece = lastPiece,
                numPieces = ti.numPieces()
            )
            var deadlineMs = 0
            for (p in headRange) {
                handle.piecePriority(p, Priority.TOP_PRIORITY)
                runCatching { handle.setPieceDeadline(p, deadlineMs) }
                deadlineMs += 150
            }
            for (p in tailRange) {
                handle.piecePriority(p, Priority.TOP_PRIORITY)
                runCatching { handle.setPieceDeadline(p, deadlineMs) }
                deadlineMs += 150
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
            AlertType.INCOMING_CONNECTION.swig(),
            AlertType.EXTERNAL_IP.swig(),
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
                    // Never race startDownload while it is still applying file priorities on a paused handle
                    if (hash in initializingHashes) return
                    val rec = records[hash]
                    if (rec != null && !rec.pausedByUser && !rec.ratioStopped) {
                        scope.launch {
                            val fresh = findHandle(hash) ?: return@launch
                            val ti = runCatching { fresh.torrentFile() }.getOrNull()
                            val prios = if (ti != null && ti.isValid && rec.selectedFileIndices != null) {
                                val chosen = rec.selectedFileIndices.toSet()
                                Array(ti.numFiles()) { idx -> if (idx in chosen) Priority.DEFAULT else Priority.IGNORE }
                            } else null
                            val magnetTrackers = rec.magnetUri?.let { extractMagnetTrackers(it) }.orEmpty()
                            val extra = if (ti != null && ti.isValid && ti.isPrivate) emptyList() else (magnetTrackers + TorrentSelectionMath.PUBLIC_TRACKERS).distinct()
                            ensureActiveAndInjectTrackers(fresh, extra, prios, rec.sequential)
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
                    if (hash in initializingHashes || !records.containsKey(hash)) return
                    scope.launch {
                        val fresh = findHandle(hash) ?: return@launch
                        val ti = runCatching { fresh.torrentFile() }.getOrNull()?.takeIf { it.isValid } ?: return@launch
                        records[hash]?.let { rec ->
                            val fs = ti.files()
                            val chosenSet = rec.selectedFileIndices?.filter { it in 0 until fs.numFiles() }?.toSet()
                                ?: (0 until fs.numFiles()).filter { !TorrentSafety.isDangerousFile(fs.filePath(it)) }.toSet()
                                    .ifEmpty { (0 until fs.numFiles()).toSet() }
                            val prios = Array(fs.numFiles()) { idx ->
                                if (idx in chosenSet) Priority.DEFAULT else Priority.IGNORE
                            }
                            records[hash] = rec.copy(
                                name = ti.name().ifBlank { rec.name },
                                selectedFileIndices = chosenSet.sorted()
                            )
                            fresh.prioritizeFiles(prios)
                            if (rec.sequential) prioritizeVideoEndpoints(fresh, ti, prios)
                            if (!rec.pausedByUser && !rec.ratioStopped) {
                                val magnetTrackers = rec.magnetUri?.let { extractMagnetTrackers(it) }.orEmpty()
                                val extra = if (ti.isPrivate) emptyList() else (magnetTrackers + TorrentSelectionMath.PUBLIC_TRACKERS).distinct()
                                ensureActiveAndInjectTrackers(fresh, extra, prios, rec.sequential)
                            }
                            saveManifest()
                        }
                        runCatching { fresh.saveResumeData(TorrentHandle.SAVE_INFO_DICT) }
                    }
                }
                AlertType.TORRENT_FINISHED -> {
                    val a = alert as? TorrentFinishedAlert ?: return
                    val h = a.handle()
                    if (!h.isValid) return
                    val hash = h.infoHash().toHex().lowercase(Locale.ROOT)
                    logDiag("TORRENT_FINISHED: ${a.message()}")
                    scope.launch {
                        val fresh = findHandle(hash) ?: return@launch
                        handleTorrentFinished(hash, fresh)
                    }
                }
                AlertType.STORAGE_MOVED -> {
                    val a = alert as? StorageMovedAlert ?: return
                    val h = a.handle()
                    if (!h.isValid) return
                    val hash = h.infoHash().toHex().lowercase(Locale.ROOT)
                    logDiag("STORAGE_MOVED: ${a.message()}")
                    scope.launch {
                        val fresh = findHandle(hash) ?: return@launch
                        val moved = fresh.savePath()
                        records[hash]?.let {
                            records[hash] = it.copy(savePath = moved)
                            saveManifest()
                        }
                        runCatching { fresh.saveResumeData(TorrentHandle.SAVE_INFO_DICT) }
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
                AlertType.PORTMAP -> {
                    portMapOk.set(true)
                    portMapFailed.set(false)
                    logDiag("PORTMAP: ${alert.message()}")
                }
                AlertType.PORTMAP_ERROR -> {
                    if (!portMapOk.get()) portMapFailed.set(true)
                    logDiag("PORTMAP_ERROR: ${alert.message()}")
                }
                AlertType.INCOMING_CONNECTION -> {
                    incomingPeerSeen.set(true)
                }
                AlertType.LISTEN_SUCCEEDED -> {
                    listenOk.set(true)
                    listenFailed.set(false)
                    logDiag("LISTEN_SUCCEEDED: ${alert.message()}")
                }
                AlertType.LISTEN_FAILED -> {
                    if (!listenOk.get()) listenFailed.set(true)
                    logDiag("LISTEN_FAILED: ${alert.message()}")
                }
                AlertType.EXTERNAL_IP,
                AlertType.DHT_BOOTSTRAP,
                AlertType.DHT_ERROR,
                AlertType.TRACKER_REPLY,
                AlertType.TRACKER_ERROR,
                AlertType.TRACKER_WARNING,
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
        val prios = runCatching { handle.filePriorities() }.getOrNull()
        val entries = (0 until fs.numFiles())
            .filter { idx -> prios == null || idx >= prios.size || prios[idx] != Priority.IGNORE }
            .map { idx ->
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
        var totalSeeds = 0
        var totalPeers = 0

        for (h in handles) {
            if (!h.isValid) continue
            val st = runCatching { h.status() }.getOrNull() ?: continue
            val hash = h.infoHash().toHex().lowercase(Locale.ROOT)
            val rec = records[hash] ?: PersistedTorrentRecord(
                infoHash = hash,
                name = st.name().ifBlank { hash.take(12) },
                savePath = h.savePath()
            ).also { records[hash] = it }

            val ti = runCatching { h.torrentFile() }.getOrNull()?.takeIf { it.isValid }
            val prios = if (ti != null) runCatching { h.filePriorities() }.getOrNull() else null
            val fileProg = if (ti != null) runCatching { h.fileProgress(TorrentHandle.PIECE_GRANULARITY) }.getOrNull() else null

            var selectedFileSizesSum = 0L
            var selectedFileProgressSum = -1L
            var selectedFileCount = 0
            var totalFileCount = 0
            var torrentTotalBytes = ti?.totalSize() ?: st.total()
            val selectedPaths = mutableListOf<String>()

            if (ti != null) {
                val fs = ti.files()
                totalFileCount = fs.numFiles()
                if (fileProg != null) selectedFileProgressSum = 0L
                for (i in 0 until totalFileCount) {
                    val isSelected = prios == null || i >= prios.size || prios[i] != Priority.IGNORE
                    if (isSelected) {
                        val fSize = fs.fileSize(i)
                        selectedFileCount++
                        selectedFileSizesSum += fSize
                        if (fileProg != null && i < fileProg.size) {
                            selectedFileProgressSum += fileProg[i].coerceIn(0L, fSize)
                        }
                        selectedPaths.add(fs.filePath(i))
                    }
                }
            }

            val isPausedFlag = (st.flags().and_(TorrentFlags.PAUSED)).non_zero()
            val dlRate = st.downloadPayloadRate().toLong().coerceAtLeast(0L)
            val ulRate = st.uploadPayloadRate().toLong().coerceAtLeast(0L)
            val selStats = TorrentSelectionMath.computeSelectedStats(
                totalWanted = st.totalWanted(),
                totalWantedDone = st.totalWantedDone(),
                selectedFileSizesSum = selectedFileSizesSum,
                downloadRateBps = dlRate,
                selectedFileProgressSum = selectedFileProgressSum
            )
            val totalWanted = selStats.selectedTotalBytes
            val totalDone = selStats.selectedDownloadedBytes
            val remaining = selStats.remainingBytes
            val progress = selStats.progress
            val eta = selStats.etaSeconds
            if (torrentTotalBytes <= 0L) torrentTotalBytes = totalWanted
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
                isPausedFlag && (st.isFinished || (totalWanted > 0L && progress >= 0.999f)) -> TorrentState.COMPLETED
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
            totalSeeds += st.numSeeds().coerceAtLeast(0)
            totalPeers += st.numPeers().coerceAtLeast(0)

            val dangerous = TorrentSafety.findDangerousFiles(selectedPaths)

            var primaryVideoPath: String? = null
            var canWatchNow = false
            if (ti != null) {
                val fs = ti.files()
                val prog = runCatching { h.fileProgress(TorrentHandle.PIECE_GRANULARITY) }.getOrNull()
                var firstActiveVideo = -1
                var firstSelectedVideo = -1
                for (i in 0 until fs.numFiles()) {
                    if (prios != null && i < prios.size && prios[i] == Priority.IGNORE) continue
                    val rel = fs.filePath(i)
                    if (!FilenameParser.isVideoFile(File(rel).name)) continue
                    if (firstSelectedVideo < 0) firstSelectedVideo = i
                    val size = fs.fileSize(i)
                    val done = if (prog != null && i < prog.size) prog[i] else 0L
                    if (size > 0L && done < size && firstActiveVideo < 0) {
                        firstActiveVideo = i
                    }
                }
                val bestIdx = if (firstActiveVideo >= 0) firstActiveVideo else firstSelectedVideo
                if (bestIdx >= 0) {
                    val f = File(h.savePath(), fs.filePath(bestIdx))
                    primaryVideoPath = f.absolutePath
                    if (f.isFile && f.length() > 0L) {
                        val fileSize = fs.fileSize(bestIdx)
                        val fileDone = if (prog != null && bestIdx < prog.size) prog[bestIdx] else 0L
                        if (st.isFinished || st.isSeeding || progress >= 0.999f || (fileSize > 0L && fileDone >= fileSize)) {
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
                    remainingBytes = remaining,
                    torrentTotalBytes = torrentTotalBytes,
                    selectedFileCount = selectedFileCount,
                    totalFileCount = totalFileCount,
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

        val portReachable: Boolean? = when {
            incomingPeerSeen.get() || portMapOk.get() -> true
            listenFailed.get() || (portMapFailed.get() && !incomingPeerSeen.get()) -> false
            else -> null
        }

        _torrents.value = items.sortedByDescending { it.addedAtMs }
        _stats.value = TorrentSessionStats(
            engineReady = true,
            totalDownloadRateBps = mgr.downloadRate().coerceAtLeast(0L),
            totalUploadRateBps = mgr.uploadRate().coerceAtLeast(0L),
            totalSeeds = totalSeeds,
            totalPeers = totalPeers,
            dhtNodes = mgr.dhtNodes().coerceAtLeast(0L),
            activeCount = activeDownloads,
            listenPort = boundListenPort.takeIf { it > 0 } ?: cfg.listenPort,
            portReachable = portReachable,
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
                    val ti = TorrentInfo(tFile)
                    val prios = rec.selectedFileIndices?.let { saved ->
                        val chosen = saved.toSet()
                        Array(ti.numFiles()) { idx -> if (idx in chosen) Priority.DEFAULT else Priority.IGNORE }
                    }
                    mgr.download(ti, saveDir, rFile, prios, null, flags)
                } else if (!rec.magnetUri.isNullOrBlank()) {
                    val mFlags = if (rec.selectedFileIndices != null) flags.or_(TorrentFlags.STOP_WHEN_READY) else flags
                    mgr.download(TorrentSelectionMath.appendPublicTrackersToMagnet(rec.magnetUri), saveDir, mFlags)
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
