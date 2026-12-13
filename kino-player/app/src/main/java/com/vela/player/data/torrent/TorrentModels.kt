package com.vela.player.data.torrent

import kotlinx.serialization.Serializable
import java.io.File
import java.util.Locale

object TorrentSafety {
    val DANGEROUS_EXTENSIONS = setOf(
        "exe", "msi", "bat", "cmd", "ps1", "vbs", "vbe", "js", "jse",
        "wsf", "wsh", "scr", "com", "pif", "apk", "sh", "jar", "dll",
        "cpl", "hta", "reg"
    )

    fun isDangerousFile(path: String): Boolean {
        val ext = File(path).extension.lowercase(Locale.ROOT)
        return ext in DANGEROUS_EXTENSIONS
    }

    fun findDangerousFiles(paths: Collection<String>): List<String> =
        paths.filter { isDangerousFile(it) }
}

data class TorrentSettings(
    val saveFolder: String = "",
    val autoSortOnComplete: Boolean = true,
    val downloadLimitKbps: Int = 0,
    val uploadLimitKbps: Int = 0,
    val maxActiveDownloads: Int = 4,
    val stopSeedRatio: Float = 1.0f,
    val wifiOnly: Boolean = true,
    val listenPort: Int = 51413
)

enum class TorrentState(val label: String) {
    QUEUED("Queued"),
    FETCHING_METADATA("Metadata"),
    CHECKING("Checking"),
    DOWNLOADING("Downloading"),
    SEEDING("Seeding"),
    PAUSED("Paused"),
    COMPLETED("Completed"),
    ERROR("Error")
}

@Serializable
enum class AutoSortStatus {
    NONE,
    SORTED,
    UNSORTED,
    FAILED
}

data class TorrentFilePreview(
    val index: Int,
    val path: String,
    val sizeBytes: Long,
    val selected: Boolean = true,
    val isDangerous: Boolean = TorrentSafety.isDangerousFile(path),
    val isVideo: Boolean = false
)

data class TorrentFileItem(
    val index: Int,
    val path: String,
    val sizeBytes: Long,
    val downloadedBytes: Long,
    val selected: Boolean,
    val isDangerous: Boolean = TorrentSafety.isDangerousFile(path),
    val isVideo: Boolean = false
) {
    val progress: Float
        get() = if (sizeBytes > 0L) (downloadedBytes.toFloat() / sizeBytes.toFloat()).coerceIn(0f, 1f) else 0f
}

data class TorrentAddPreview(
    val sourceUriOrPath: String,
    val torrentBytes: ByteArray?,
    val infoHash: String,
    val name: String,
    val totalSizeBytes: Long,
    val files: List<TorrentFilePreview>,
    val dangerousFiles: List<String>,
    val suggestedDestination: String,
    val autoSort: Boolean = true,
    val sequential: Boolean = false
)

data class TorrentItemUi(
    val infoHash: String,
    val name: String,
    val state: TorrentState,
    val progress: Float,
    val downloadedBytes: Long,
    val totalBytes: Long,
    val remainingBytes: Long = (totalBytes - downloadedBytes).coerceAtLeast(0L),
    val torrentTotalBytes: Long = totalBytes,
    val selectedFileCount: Int = 0,
    val totalFileCount: Int = 0,
    val downloadRateBps: Long,
    val uploadRateBps: Long,
    val etaSeconds: Long,
    val seeds: Int,
    val peers: Int,
    val shareRatio: Float,
    val savePath: String,
    val autoSort: Boolean,
    val autoSortStatus: AutoSortStatus,
    val sortedDestination: String? = null,
    val hasDangerousFiles: Boolean = false,
    val dangerousFileNames: List<String> = emptyList(),
    val sequential: Boolean = false,
    val primaryVideoPath: String? = null,
    val canWatchNow: Boolean = false,
    val errorMessage: String? = null,
    val addedAtMs: Long = System.currentTimeMillis()
)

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
    val waitingForWifi: Boolean = false,
    val engineError: String? = null
)

@Serializable
data class PersistedTorrentRecord(
    val infoHash: String,
    val name: String,
    val magnetUri: String? = null,
    val savePath: String,
    val autoSort: Boolean = true,
    val autoSortStatus: AutoSortStatus = AutoSortStatus.NONE,
    val sortedDestination: String? = null,
    val sequential: Boolean = false,
    val pausedByUser: Boolean = false,
    val ratioStopped: Boolean = false,
    val selectedFileIndices: List<Int>? = null,
    val addedAtMs: Long = System.currentTimeMillis()
)

data class SelectedProgressStats(
    val selectedTotalBytes: Long,
    val selectedDownloadedBytes: Long,
    val remainingBytes: Long,
    val progress: Float,
    val etaSeconds: Long
)

object TorrentSelectionMath {
    val PUBLIC_TRACKERS: List<String> = listOf(
        "udp://tracker.opentrackr.org:1337/announce",
        "udp://open.stealth.si:80/announce",
        "udp://exodus.desync.com:6969/announce",
        "udp://open.demonii.com:1337/announce",
        "udp://tracker.dler.org:6969/announce",
        "udp://tracker.bittor.pw:1337/announce",
        "udp://p4p.arenabg.com:1337/announce",
        "udp://tracker.torrent.eu.org:451/announce"
    )

    fun computeSelectedStats(
        totalWanted: Long,
        totalWantedDone: Long,
        selectedFileSizesSum: Long,
        downloadRateBps: Long,
        selectedFileProgressSum: Long = -1L
    ): SelectedProgressStats {
        // Prefer exact sum of selected file sizes over libtorrent's piece-aligned totalWanted()
        // so boundary pieces overlapping unselected neighbors never inflate displayed size.
        val targetTotal = when {
            selectedFileSizesSum > 0L -> selectedFileSizesSum
            totalWanted > 0L -> totalWanted
            else -> 0L
        }
        val rawDone = if (selectedFileProgressSum >= 0L) selectedFileProgressSum else totalWantedDone
        val done = if (targetTotal > 0L) rawDone.coerceIn(0L, targetTotal) else 0L
        val remaining = (targetTotal - done).coerceAtLeast(0L)
        val progress = if (targetTotal > 0L) (done.toFloat() / targetTotal.toFloat()).coerceIn(0f, 1f) else 0f
        val eta = if (downloadRateBps > 0L && remaining > 0L) remaining / downloadRateBps else -1L
        return SelectedProgressStats(
            selectedTotalBytes = targetTotal,
            selectedDownloadedBytes = done,
            remainingBytes = remaining,
            progress = progress,
            etaSeconds = eta
        )
    }

    fun computeSequentialPieceRanges(
        firstPiece: Int,
        lastPiece: Int,
        numPieces: Int,
        headCount: Int = 6,
        tailCount: Int = 3
    ): Pair<IntRange, IntRange> {
        if (numPieces <= 0 || firstPiece < 0 || lastPiece < firstPiece) {
            return IntRange.EMPTY to IntRange.EMPTY
        }
        val clampedFirst = firstPiece.coerceIn(0, numPieces - 1)
        val clampedLast = lastPiece.coerceIn(clampedFirst, numPieces - 1)
        val headEnd = minOf(clampedFirst + (headCount - 1).coerceAtLeast(0), clampedLast)
        val tailStart = maxOf(clampedFirst, clampedLast - (tailCount - 1).coerceAtLeast(0))
        return (clampedFirst..headEnd) to (tailStart..clampedLast)
    }

    fun appendPublicTrackersToMagnet(magnet: String, trackers: List<String> = PUBLIC_TRACKERS): String {
        val trimmed = magnet.trim()
        if (!trimmed.startsWith("magnet:?", ignoreCase = true)) return trimmed
        val existingLower = Regex("""[?&]tr=([^&]+)""", RegexOption.IGNORE_CASE)
            .findAll(trimmed)
            .mapNotNull { m -> runCatching { java.net.URLDecoder.decode(m.groupValues[1], "UTF-8").trim().lowercase(Locale.ROOT) }.getOrNull() }
            .toSet()
        val sb = StringBuilder(trimmed)
        for (tr in trackers) {
            if (tr.lowercase(Locale.ROOT) !in existingLower) {
                val encoded = java.net.URLEncoder.encode(tr, "UTF-8")
                sb.append("&tr=").append(encoded)
            }
        }
        return sb.toString()
    }
}

data class TrackerDiagnostic(
    val url: String,
    val tier: Int,
    val verified: Boolean,
    val status: String
)

data class FilePriorityDiagnostic(
    val index: Int,
    val path: String,
    val sizeBytes: Long,
    val priorityValue: Int,
    val priorityName: String
)

data class TorrentDiagnostics(
    val infoHash: String,
    val name: String,
    val state: String,
    val flagsSummary: String,
    val sessionRunning: Boolean,
    val sessionPaused: Boolean,
    val wifiOnlySetting: Boolean,
    val onWifi: Boolean,
    val waitingForWifi: Boolean,
    val allFilesAccess: Boolean,
    val errorText: String,
    val savePath: String,
    val savePathWritable: Boolean,
    val listenPortSetting: Int,
    val listenEndpoints: List<String>,
    val dhtRunning: Boolean,
    val dhtNodes: Long,
    val seeds: Int,
    val peers: Int,
    val listSeeds: Int,
    val listPeers: Int,
    val downloadRateBps: Long,
    val uploadRateBps: Long,
    val downloadLimitKbps: Int,
    val uploadLimitKbps: Int,
    val maxActiveDownloads: Int,
    val trackers: List<TrackerDiagnostic>,
    val filePriorities: List<FilePriorityDiagnostic>,
    val recentLogs: List<String>
) {
    fun formatReport(): String = buildString {
        appendLine("=== Kino Torrent Diagnostics (Android) ===")
        appendLine("Name: $name")
        appendLine("InfoHash: $infoHash")
        appendLine("State: $state")
        appendLine("Flags: $flagsSummary")
        appendLine("Session: running=$sessionRunning, paused=$sessionPaused")
        appendLine("Network: wifiOnly=$wifiOnlySetting, onWifi=$onWifi, waitingForWifi=$waitingForWifi")
        appendLine("Storage: allFilesAccess=$allFilesAccess, savePath=$savePath, writable=$savePathWritable")
        appendLine("Error: $errorText")
        appendLine("Listen Port Setting: $listenPortSetting")
        appendLine("Listen Endpoints (${listenEndpoints.size}): ${if (listenEndpoints.isEmpty()) "none" else listenEndpoints.joinToString(", ")}")
        appendLine("DHT: running=$dhtRunning, nodes=$dhtNodes")
        appendLine("Peers/Seeds: seeds=$seeds (swarm $listSeeds), peers=$peers (swarm $listPeers)")
        appendLine("Rates: DL=${TorrentFormatters.formatSpeed(downloadRateBps)}, UL=${TorrentFormatters.formatSpeed(uploadRateBps)}")
        appendLine("Limits: DL=${if (downloadLimitKbps <= 0) "unlimited" else "${downloadLimitKbps} KB/s"}, UL=${if (uploadLimitKbps <= 0) "unlimited" else "${uploadLimitKbps} KB/s"}, maxActive=$maxActiveDownloads")
        appendLine()
        appendLine("--- Trackers (${trackers.size}) ---")
        if (trackers.isEmpty()) appendLine("(none)")
        else trackers.forEach { t -> appendLine("[T${t.tier}${if (t.verified) " OK" else ""}] ${t.url} -> ${t.status}") }
        appendLine()
        appendLine("--- File Priorities (${filePriorities.count { it.priorityValue > 0 }}/${filePriorities.size} active) ---")
        if (filePriorities.isEmpty()) appendLine("(metadata pending)")
        else filePriorities.take(30).forEach { f ->
            appendLine("#${f.index} [prio=${f.priorityValue} ${f.priorityName}] ${f.path} (${TorrentFormatters.formatBytes(f.sizeBytes)})")
        }
        if (filePriorities.size > 30) appendLine("... (${filePriorities.size - 30} more files)")
        appendLine()
        appendLine("--- Recent Logs (${recentLogs.size}) ---")
        recentLogs.forEach { appendLine(it) }
    }
}

object TorrentFormatters {
    fun formatBytes(bytes: Long): String {
        if (bytes <= 0L) return "0 B"
        val units = arrayOf("B", "KB", "MB", "GB", "TB")
        var value = bytes.toDouble()
        var unit = 0
        while (value >= 1024.0 && unit < units.lastIndex) {
            value /= 1024.0
            unit++
        }
        return if (unit <= 1) String.format(Locale.US, "%.0f %s", value, units[unit])
        else String.format(Locale.US, "%.2f %s", value, units[unit])
    }

    fun formatSpeed(bytesPerSec: Long): String {
        if (bytesPerSec <= 0L) return "0 KB/s"
        return "${formatBytes(bytesPerSec)}/s"
    }

    fun formatEta(seconds: Long): String {
        if (seconds < 0L || seconds > 30L * 86_400L) return "∞"
        val h = seconds / 3600L
        val m = (seconds % 3600L) / 60L
        val s = seconds % 60L
        return when {
            h > 0L -> "${h}h ${m}m"
            m > 0L -> "${m}m ${s}s"
            else -> "${s}s"
        }
    }
}
