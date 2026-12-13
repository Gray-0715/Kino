package com.kino.desktop.data.torrent

import com.kino.desktop.data.local.AppPaths
import com.kino.desktop.data.preferences.UserPreferencesRepository
import com.kino.desktop.domain.parser.FilenameParser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
import org.libtorrent4j.alerts.TorrentAlert
import org.libtorrent4j.alerts.TorrentErrorAlert
import org.libtorrent4j.alerts.TorrentFinishedAlert
import org.libtorrent4j.swig.settings_pack
import org.libtorrent4j.swig.torrent_flags_t
import java.io.File
import java.net.URLDecoder
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

data class TorrentSessionStats(
    val engineReady: Boolean = false,
    val totalDownloadRateBps: Long = 0L,
    val totalUploadRateBps: Long = 0L,
    val totalSeeds: Int = 0,
    val totalPeers: Int = 0,
    val dhtNodes: Long = 0L,
    val activeCount: Int = 0,
    val listenPort: Int = 0,
    val portReachable: Boolean? = null,
    val engineError: String? = null
)

/**
 * Neutral BitTorrent engine powered by libtorrent4j 2.1.0-39.
 * - Zero built-in search/indexers
 * - Never auto-executes downloaded files
 * - Persists fastresume + manifest across restarts
 * - Auto-sorts completed media torrents via TorrentAutoSorter + TorrentHandle.moveStorage()
 * - Supports UPnP/NAT-PMP, speed limits, ratio stop, and optional sequential Watch Now buffering
 */
class DesktopTorrentEngine(
    private val preferencesRepository: UserPreferencesRepository,
    private val appScope: CoroutineScope,
    private val onLibraryNeedsScan: () -> Unit,
    private val torrentsDir: File = AppPaths.torrentsDir
) {
    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
        encodeDefaults = true
    }
    private val manifestFile: File get() = File(torrentsDir, "torrents.json")
    private val tempMetaDir: File get() = File(torrentsDir, "meta_tmp").apply { mkdirs() }

    @Volatile private var sessionRef: SessionManager? = null
    private val started = AtomicBoolean(false)
    private val shuttingDown = AtomicBoolean(false)
    private var pollJob: Job? = null
    private var settingsJob: Job? = null

    private fun ensureNativeDllConfigured() {
        if (!System.getProperty("libtorrent4j.jni.path").isNullOrBlank()) return
        val adjacent = File(AppPaths.appInstallDir, "libtorrent4j.dll")
        if (adjacent.isFile) {
            System.setProperty("libtorrent4j.jni.path", adjacent.absolutePath)
            return
        }
        val stream = Thread.currentThread().contextClassLoader.getResourceAsStream("lib/x86_64/libtorrent4j.dll")
            ?: return
        val extracted = File(AppPaths.cacheDir, "libtorrent4j-2.1.0-39.dll")
        if (!extracted.isFile || extracted.length() == 0L) {
            extracted.parentFile?.mkdirs()
            stream.use { input ->
                extracted.outputStream().use { output -> input.copyTo(output) }
            }
        } else {
            stream.close()
        }
        if (extracted.isFile) {
            System.setProperty("libtorrent4j.jni.path", extracted.absolutePath)
        }
    }

    private fun requireSession(): SessionManager =
        sessionRef ?: error("Torrent engine is not running.")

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
    private val logTimeFmt = DateTimeFormatter.ofPattern("HH:mm:ss")

    private fun logDiag(message: String) {
        val ts = runCatching { LocalTime.now().format(logTimeFmt) }.getOrDefault("--:--:--")
        val line = "[$ts] $message"
        synchronized(logLock) {
            if (recentLogs.size >= 240) recentLogs.removeFirst()
            recentLogs.addLast(line)
        }
        println("[KinoTorrent] $line")
    }

    private fun snapshotLogs(): List<String> = synchronized(logLock) { recentLogs.toList() }

    private fun isDirectoryWritable(dir: File): Boolean = runCatching {
        if (!dir.exists() && !dir.mkdirs()) return false
        if (!dir.isDirectory) return false
        val probe = File(dir, ".kino_write_probe_${System.nanoTime()}")
        probe.writeBytes(byteArrayOf(0x4B))
        val ok = probe.isFile
        probe.delete()
        ok
    }.getOrDefault(false)

    private val _torrents = MutableStateFlow<List<TorrentItemUi>>(emptyList())
    val torrents: StateFlow<List<TorrentItemUi>> = _torrents.asStateFlow()

    private val _stats = MutableStateFlow(TorrentSessionStats())
    val stats: StateFlow<TorrentSessionStats> = _stats.asStateFlow()

    private val _statusBanner = MutableStateFlow<String?>(null)
    val statusBanner: StateFlow<String?> = _statusBanner.asStateFlow()

    fun clearStatusBanner() {
        _statusBanner.value = null
    }

    fun startAsync() {
        if (!started.compareAndSet(false, true)) return
        appScope.launch(Dispatchers.IO) {
            runCatching {
                torrentsDir.mkdirs()
                loadManifest()
                ensureNativeDllConfigured()
                val s = SessionManager()
                sessionRef = s
                val sp = buildSettingsPack(preferencesRepository.current().torrent)
                s.addListener(alertListener)
                s.start(SessionParams(sp))
                if (!s.isDhtRunning) runCatching { s.startDht() }
                logDiag("Session started (dht=${s.isDhtRunning}, paused=${s.isPaused}, port=${preferencesRepository.current().torrent.listenPort})")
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
        // Tuned to match/beat qBittorrent desktop defaults (DHT, PEX, LSD, UPnP/NAT-PMP,
        // prefer_tcp mixed-mode, 500 global connections, 20 upload slots, deep request queue & disk I/O).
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
        // Prefer TCP over uTP congestion scaling so slow uTP peers don't throttle fast TCP peers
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
        // Connection, upload slot & pipelining limits matching/beating qBittorrent desktop
        sp.setInteger(settings_pack.int_types.connections_limit.swigValue(), 500)
        sp.setInteger(settings_pack.int_types.unchoke_slots_limit.swigValue(), 20)
        sp.setInteger(settings_pack.int_types.num_optimistic_unchoke_slots.swigValue(), 4)
        sp.setInteger(settings_pack.int_types.connection_speed.swigValue(), 80)
        sp.setInteger(settings_pack.int_types.peer_connect_timeout.swigValue(), 10)
        sp.setInteger(settings_pack.int_types.max_peerlist_size.swigValue(), 4000)
        sp.setInteger(settings_pack.int_types.max_out_request_queue.swigValue(), 2000)
        sp.setInteger(settings_pack.int_types.max_allowed_in_request_queue.swigValue(), 2000)
        sp.setInteger(settings_pack.int_types.request_queue_time.swigValue(), 3)
        sp.setInteger(settings_pack.int_types.send_buffer_watermark.swigValue(), 4 * 1024 * 1024)
        sp.setInteger(settings_pack.int_types.send_buffer_low_watermark.swigValue(), 1024 * 1024)
        sp.setInteger(settings_pack.int_types.send_buffer_watermark_factor.swigValue(), 150)
        // Disk cache & I/O
        sp.setInteger(settings_pack.int_types.aio_threads.swigValue(), 8)
        sp.setInteger(settings_pack.int_types.max_queued_disk_bytes.swigValue(), 16 * 1024 * 1024)
        sp.setInteger(settings_pack.int_types.checking_mem_usage.swigValue(), 512)
        sp.setInteger(settings_pack.int_types.file_pool_size.swigValue(), 100)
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
        var lastApplied = preferencesRepository.current().torrent
        settingsJob = appScope.launch(Dispatchers.IO) {
            preferencesRepository.settingsFlow.collect { s ->
                val next = s.torrent
                val mgr = sessionRef
                if (next != lastApplied && mgr != null && mgr.isRunning) {
                    lastApplied = next
                    runCatching { mgr.applySettings(buildSettingsPack(next)) }
                }
            }
        }
    }

    fun defaultSaveDir(): File {
        val settings = preferencesRepository.current()
        val configured = settings.torrent.saveFolder.trim()
        if (configured.isNotBlank()) return File(configured)
        val firstLib = settings.libraryFolders.firstOrNull()?.takeIf { it.isNotBlank() }
        if (firstLib != null) return File(firstLib)
        return File(System.getProperty("user.home"), "Videos").apply { mkdirs() }
    }

    private fun libraryRootForSorting(fallbackSaveDir: File): File {
        val settings = preferencesRepository.current()
        val configured = settings.torrent.saveFolder.trim().takeIf { it.isNotBlank() }
        val libRoot = settings.libraryFolders.firstOrNull()?.takeIf { it.isNotBlank() }
        return File(libRoot ?: configured ?: fallbackSaveDir.absolutePath)
    }

    /**
     * Inspects a `.torrent` file locally and returns a complete preview with file list and safety warnings.
     */
    suspend fun inspectTorrentFile(file: File): Result<TorrentAddPreview> = withContext(Dispatchers.IO) {
        runCatching {
            require(file.isFile) { "Torrent file not found." }
            val bytes = file.readBytes()
            val ti = TorrentInfo(bytes)
            buildPreviewFromInfo(
                sourceUriOrPath = file.absolutePath,
                torrentBytes = bytes,
                ti = ti
            )
        }
    }

    /**
     * Fetches magnet metadata via libtorrent DHT/trackers (up to 18s) so the user gets full
     * file checkboxes & executable safety warnings before starting. If metadata times out,
     * returns a minimal magnet preview so the user can still start immediately.
     */
    suspend fun inspectMagnet(rawMagnet: String): Result<TorrentAddPreview> = withContext(Dispatchers.IO) {
        runCatching {
            val magnet = rawMagnet.trim()
            require(magnet.startsWith("magnet:?", ignoreCase = true)) {
                "Not a valid magnet link (must start with magnet:?)."
            }
            if (sessionRef?.isRunning != true) {
                startAsync()
                repeat(30) {
                    if (sessionRef?.isRunning == true) return@repeat
                    delay(100)
                }
            }
            val mgr = sessionRef
            require(mgr != null && mgr.isRunning) { "Torrent engine is still starting up. Try again in a moment." }

            val enrichedMagnet = TorrentSelectionMath.appendPublicTrackersToMagnet(magnet)
            val fetched = runCatching {
                mgr.fetchMagnet(enrichedMagnet, 18, tempMetaDir)
            }.getOrNull()

            if (fetched != null && fetched.isNotEmpty()) {
                val ti = TorrentInfo.bdecode(fetched)
                buildPreviewFromInfo(
                    sourceUriOrPath = enrichedMagnet,
                    torrentBytes = fetched,
                    ti = ti
                )
            } else {
                val parsedHash = extractMagnetHash(enrichedMagnet) ?: "pending_${System.currentTimeMillis()}"
                val displayName = extractMagnetDisplayName(enrichedMagnet) ?: "Magnet download"
                val cfg = preferencesRepository.current().torrent
                TorrentAddPreview(
                    sourceUriOrPath = enrichedMagnet,
                    torrentBytes = null,
                    infoHash = parsedHash,
                    name = displayName,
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

    private fun buildPreviewFromInfo(
        sourceUriOrPath: String,
        torrentBytes: ByteArray,
        ti: TorrentInfo
    ): TorrentAddPreview {
        val fs = ti.files()
        val files = (0 until fs.numFiles()).map { i ->
            val path = fs.filePath(i)
            val fileName = File(path).name
            TorrentFilePreview(
                index = i,
                path = path,
                sizeBytes = fs.fileSize(i),
                selected = true,
                isDangerous = TorrentSafety.isDangerousFile(path),
                isVideo = FilenameParser.isVideoFile(fileName)
            )
        }
        val dangerous = files.filter { it.isDangerous }.map { it.path }
        val cfg = preferencesRepository.current().torrent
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
            val mgr = requireSession()
            require(mgr.isRunning) { "Torrent engine is not running." }
            if (mgr.isPaused) {
                runCatching { mgr.resume() }
                logDiag("Resumed paused session before starting download")
            }
            require(isDirectoryWritable(destinationDir)) {
                "Save folder is not writable: ${destinationDir.absolutePath}"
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
                    val torrentCopy = torrentFileFor(finalHash)
                    torrentCopy.writeBytes(bytes)

                    // Remove any stale temporary handle left over by fetchMagnet (which carries UPLOAD_MODE | STOP_WHEN_READY)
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
                        savePath = destinationDir.absolutePath,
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
                    mgr.download(ti, destinationDir, resumeFile, priorities, null, pausedFlags)
                    logDiag("Added torrent paused ${preview.name} ($finalHash) to ${destinationDir.absolutePath} (${priorities.count { it != Priority.IGNORE }}/${priorities.size} files, private=$isPrivateTorrent)")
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
                        savePath = destinationDir.absolutePath,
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
                    mgr.download(magnetUri ?: preview.sourceUriOrPath, destinationDir, metaFlags)
                    logDiag("Added magnet (stop-when-ready for metadata) ${preview.name} ($finalHash) to ${destinationDir.absolutePath} (${magnetTrackers.size} trackers)")
                } catch (e: Throwable) {
                    initializingHashes.remove(finalHash)
                    throw e
                }
            }

            try {
                // Wait briefly for async_add_torrent to register handle, then enforce priorities + trackers + resume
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
        appScope.launch(Dispatchers.IO) {
            val h = findHandle(infoHash) ?: return@launch
            val rec = records[infoHash]
            val trackers = rec?.magnetUri?.let { extractMagnetTrackers(it) }.orEmpty()
            ensureActiveAndInjectTrackers(h, trackers, null, rec?.sequential == true)
            logDiag("Manual forceReannounce triggered for ${infoHash.take(8)}")
            refreshSnapshot()
        }
    }

    fun getDiagnostics(infoHash: String): TorrentDiagnostics {
        val mgr = sessionRef
        val cfg = preferencesRepository.current().torrent
        val rec = records[infoHash.lowercase(Locale.ROOT)]
        val h = findHandle(infoHash)
        val st = runCatching { h?.status() }.getOrNull()
        val savePath = runCatching { h?.savePath()?.takeIf { it.isNotBlank() } }.getOrNull() ?: rec?.savePath.orEmpty()
        val writable = savePath.isNotBlank() && isDirectoryWritable(File(savePath))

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
        }.ifEmpty { listOf("None") }.joinToString(" | ")

        return TorrentDiagnostics(
            infoHash = infoHash,
            name = st?.name()?.takeIf { it.isNotBlank() } ?: rec?.name ?: infoHash,
            state = st?.state()?.name ?: "UNKNOWN",
            flagsSummary = flagsSummary,
            sessionRunning = mgr?.isRunning == true,
            sessionPaused = mgr?.isPaused == true,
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
        appScope.launch(Dispatchers.IO) {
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
        appScope.launch(Dispatchers.IO) {
            val h = findHandle(infoHash) ?: return@launch
            h.setFlags(TorrentFlags.AUTO_MANAGED)
            h.resume()
            records[infoHash]?.let { records[infoHash] = it.copy(pausedByUser = false, ratioStopped = false) }
            saveManifest()
            refreshSnapshot()
        }
    }

    fun pauseAll() {
        val mgr = sessionRef ?: return
        if (!mgr.isRunning) return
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
    }

    fun remove(infoHash: String, deleteFiles: Boolean) {
        appScope.launch(Dispatchers.IO) {
            val mgr = sessionRef
            val h = findHandle(infoHash)
            if (mgr != null && h != null && h.isValid) {
                if (deleteFiles) {
                    mgr.remove(h, SessionHandle.DELETE_FILES)
                } else {
                    mgr.remove(h)
                }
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
        appScope.launch(Dispatchers.IO) {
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
            }
            runCatching { h.saveResumeData(TorrentHandle.SAVE_INFO_DICT) }
            saveManifest()
            logDiag("Updated file selection for ${infoHash.take(8)}: ${chosenSet.size}/$numFiles files selected")
            refreshSnapshot()
        }
    }

    /**
     * Prioritizes the first 6 pieces and last 3 pieces (with streaming deadlines) of the active
     * SELECTED video file so MP4 moov atoms and MKV Cues indexes arrive early for playback & seeking.
     */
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
                        appScope.launch(Dispatchers.IO) {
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
                        val buf = AddTorrentParams.writeResumeDataBuf(a.params())
                        resumeFileFor(hash).writeBytes(buf)
                    }
                }
                AlertType.METADATA_RECEIVED -> {
                    val a = alert as? MetadataReceivedAlert ?: return
                    val h = a.handle()
                    if (!h.isValid) return
                    val hash = h.infoHash().toHex().lowercase(Locale.ROOT)
                    logDiag("METADATA_RECEIVED: ${a.message()}")
                    if (hash in initializingHashes || !records.containsKey(hash)) return
                    appScope.launch(Dispatchers.IO) {
                        val fresh = findHandle(hash) ?: return@launch
                        val ti = runCatching { fresh.torrentFile() }.getOrNull()?.takeIf { it.isValid } ?: return@launch
                        val rec = records[hash]
                        if (rec != null) {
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
                    appScope.launch(Dispatchers.IO) {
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
                    appScope.launch(Dispatchers.IO) {
                        val fresh = findHandle(hash) ?: return@launch
                        val movedPath = fresh.savePath()
                        records[hash]?.let {
                            records[hash] = it.copy(savePath = movedPath)
                            saveManifest()
                        }
                        runCatching { fresh.saveResumeData(TorrentHandle.SAVE_INFO_DICT) }
                        onLibraryNeedsScan()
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
            onLibraryNeedsScan()
            return
        }

        val ti = handle.torrentFile() ?: run {
            onLibraryNeedsScan()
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
            plan.targetStorageDir.mkdirs()
            val alreadyInPlace = runCatching {
                plan.targetStorageDir.canonicalFile == currentSaveDir.canonicalFile
            }.getOrDefault(false)

            if (!alreadyInPlace) {
                handle.moveStorage(plan.targetStorageDir.absolutePath, MoveFlags.DONT_REPLACE)
            }
            records[hash] = rec.copy(
                savePath = plan.targetStorageDir.absolutePath,
                autoSortStatus = plan.status,
                sortedDestination = plan.summary
            )
            saveManifest()
            _statusBanner.value = "${rec.name}: ${plan.summary}"
            if (alreadyInPlace) {
                onLibraryNeedsScan()
            }
        }.onFailure { err ->
            records[hash] = rec.copy(
                autoSortStatus = AutoSortStatus.FAILED,
                sortedDestination = "Auto-sort failed: ${err.message}"
            )
            saveManifest()
            onLibraryNeedsScan()
        }
        refreshSnapshot()
    }

    private fun startPolling() {
        pollJob?.cancel()
        pollJob = appScope.launch(Dispatchers.IO) {
            var tick = 0
            while (isActive && !shuttingDown.get()) {
                refreshSnapshot()
                // Save fastresume periodically every 30s for active torrents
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

    private fun refreshSnapshot() {
        val mgr = sessionRef ?: return
        if (!mgr.isRunning) return
        val cfg = preferencesRepository.current().torrent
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

            // Enforce stop-seeding ratio rule (default 1.0)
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

            // Locate primary SELECTED video file & check whether Watch Now buffer is ready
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
            engineError = null
        )
    }

    private fun restorePersistedTorrents() {
        val mgr = sessionRef ?: return
        for (rec in records.values) {
            runCatching {
                val saveDir = File(rec.savePath).apply { mkdirs() }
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

    fun shutdownBlocking() {
        if (!shuttingDown.compareAndSet(false, true)) return
        pollJob?.cancel()
        settingsJob?.cancel()
        val mgr = sessionRef ?: return
        if (!mgr.isRunning) return
        runCatching {
            val handles = SessionHandle(mgr.swig()).torrents()
            for (h in handles) {
                if (h.isValid) {
                    runCatching { h.saveResumeData(TorrentHandle.SAVE_INFO_DICT) }
                }
            }
            Thread.sleep(350)
            saveManifest()
            mgr.removeListener(alertListener)
            mgr.stop()
        }
    }

    companion object {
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
