package com.vela.player.data.torrent

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Environment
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
import org.libtorrent4j.alerts.Alert
import org.libtorrent4j.alerts.AlertType
import org.libtorrent4j.alerts.MetadataReceivedAlert
import org.libtorrent4j.alerts.SaveResumeDataAlert
import org.libtorrent4j.alerts.StorageMovedAlert
import org.libtorrent4j.alerts.TorrentErrorAlert
import org.libtorrent4j.alerts.TorrentFinishedAlert
import org.libtorrent4j.swig.settings_pack
import org.libtorrent4j.swig.torrent_flags_t
import java.io.File
import java.net.URLDecoder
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
                restorePersistedTorrents()
                _stats.value = _stats.value.copy(engineReady = true, engineError = null)
                startPolling()
                observeSettingsChanges()
            }.onFailure { err ->
                _stats.value = _stats.value.copy(
                    engineReady = false,
                    engineError = "Torrent engine unavailable: ${err.message ?: err.javaClass.simpleName}"
                )
            }
        }
    }

    private fun buildSettingsPack(cfg: TorrentSettings): SettingsPack {
        val sp = SettingsPack.defaultSettings()
        sp.setEnableDht(true)
        sp.setEnableLsd(true)
        sp.setBoolean(settings_pack.bool_types.enable_upnp.swigValue(), true)
        sp.setBoolean(settings_pack.bool_types.enable_natpmp.swigValue(), true)
        sp.downloadRateLimit(if (cfg.downloadLimitKbps > 0) cfg.downloadLimitKbps * 1024 else 0)
        sp.uploadRateLimit(if (cfg.uploadLimitKbps > 0) cfg.uploadLimitKbps * 1024 else 0)
        sp.activeDownloads(cfg.maxActiveDownloads.coerceIn(1, 20))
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
        if (configured.isNotBlank()) return File(configured)
        val firstLib = settings.libraryFolders.firstOrNull()?.takeIf { it.isNotBlank() }
        if (firstLib != null) return File(firstLib)
        return File(Environment.getExternalStorageDirectory(), Environment.DIRECTORY_DOWNLOADS)
    }

    private suspend fun libraryRootForSorting(fallback: File): File {
        val settings = preferencesRepository.settingsFlow.first()
        val firstLib = settings.libraryFolders.firstOrNull()?.takeIf { it.isNotBlank() }
        val configured = settings.torrent.saveFolder.trim().takeIf { it.isNotBlank() }
        return File(firstLib ?: configured ?: fallback.absolutePath)
    }

    private fun isOnWifi(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return true
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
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

            val fetched = runCatching {
                mgr.fetchMagnet(magnet, 18, tempMetaDir)
            }.getOrNull()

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
            destinationDir.mkdirs()

            val flags: torrent_flags_t = if (sequential) TorrentFlags.SEQUENTIAL_DOWNLOAD else torrent_flags_t()
            val bytes = preview.torrentBytes
            val finalHash: String
            if (bytes != null && bytes.isNotEmpty()) {
                val ti = TorrentInfo.bdecode(bytes)
                finalHash = ti.infoHash().toHex().lowercase(Locale.ROOT)
                torrentFileFor(finalHash).writeBytes(bytes)
                val priorities = Array(ti.numFiles()) { idx ->
                    if (selectedFileIndices.isEmpty() || idx in selectedFileIndices) Priority.DEFAULT else Priority.IGNORE
                }
                val resumeFile = resumeFileFor(finalHash).takeIf { it.isFile }
                mgr.download(ti, destinationDir, resumeFile, priorities, null, flags)
                if (sequential) {
                    delay(150)
                    findHandle(finalHash)?.let { prioritizeVideoEndpoints(it, ti) }
                }
            } else {
                finalHash = preview.infoHash.lowercase(Locale.ROOT)
                mgr.download(preview.sourceUriOrPath, destinationDir, flags)
            }

            records[finalHash] = PersistedTorrentRecord(
                infoHash = finalHash,
                name = preview.name,
                magnetUri = preview.sourceUriOrPath.takeIf { it.startsWith("magnet:?", ignoreCase = true) },
                savePath = destinationDir.absolutePath,
                autoSort = autoSort,
                autoSortStatus = AutoSortStatus.NONE,
                sequential = sequential,
                pausedByUser = false,
                ratioStopped = false,
                addedAtMs = System.currentTimeMillis()
            )
            saveManifest()
            TorrentForegroundService.startOrUpdate(context)
            refreshSnapshot()
            finalHash
        }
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
            AlertType.TORRENT_FINISHED.swig(),
            AlertType.SAVE_RESUME_DATA.swig(),
            AlertType.STORAGE_MOVED.swig(),
            AlertType.METADATA_RECEIVED.swig(),
            AlertType.TORRENT_ERROR.swig()
        )

        override fun alert(alert: Alert<*>) {
            when (alert.type()) {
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
                    scope.launch {
                        val ti = h.torrentFile() ?: return@launch
                        records[hash]?.let { rec ->
                            records[hash] = rec.copy(name = ti.name().ifBlank { rec.name })
                            if (rec.sequential) prioritizeVideoEndpoints(h, ti)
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
                    scope.launch { handleTorrentFinished(hash, h) }
                }
                AlertType.STORAGE_MOVED -> {
                    val a = alert as? StorageMovedAlert ?: return
                    val h = a.handle()
                    if (!h.isValid) return
                    val hash = h.infoHash().toHex().lowercase(Locale.ROOT)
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
                    if (!msg.isNullOrBlank()) {
                        _statusBanner.value = if (name.isNotBlank()) "Torrent error ($name): $msg" else "Torrent error: $msg"
                    }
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
            runCatching { mgr.pause() }
        } else if (!waitForWifi && mgr.isPaused) {
            runCatching { mgr.resume() }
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
                val saveDir = File(rec.savePath).apply { mkdirs() }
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
        fun extractMagnetHash(magnet: String): String? {
            val m = Regex("""xt=urn:btih:([A-Za-z0-9]+)""", RegexOption.IGNORE_CASE).find(magnet)
            return m?.groupValues?.getOrNull(1)?.lowercase(Locale.ROOT)
        }

        fun extractMagnetDisplayName(magnet: String): String? {
            val m = Regex("""[?&]dn=([^&]+)""", RegexOption.IGNORE_CASE).find(magnet) ?: return null
            return runCatching { URLDecoder.decode(m.groupValues[1], "UTF-8") }.getOrNull()?.takeIf { it.isNotBlank() }
        }
    }
}
