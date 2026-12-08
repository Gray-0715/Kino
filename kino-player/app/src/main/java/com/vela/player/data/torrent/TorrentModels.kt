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
    val maxActiveDownloads: Int = 3,
    val stopSeedRatio: Float = 1.0f,
    val wifiOnly: Boolean = true,
    val listenPort: Int = 6881
)

enum class TorrentState(val label: String) {
    QUEUED("Queued"),
    FETCHING_METADATA("Fetching metadata"),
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
    val dhtNodes: Long = 0L,
    val activeCount: Int = 0,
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
    val addedAtMs: Long = System.currentTimeMillis()
)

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
