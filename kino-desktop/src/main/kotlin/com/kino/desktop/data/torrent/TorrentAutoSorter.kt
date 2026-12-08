package com.kino.desktop.data.torrent

import com.kino.desktop.domain.parser.FilenameParser
import com.kino.desktop.domain.parser.FolderSequenceResolver
import com.kino.desktop.domain.parser.RawVideoFile
import java.io.File
import java.util.Locale

data class TorrentFileEntry(
    val relativePath: String,
    val sizeBytes: Long
)

data class AutoSortPlan(
    val targetStorageDir: File,
    val status: AutoSortStatus,
    val summary: String
)

/**
 * Classifies completed torrents into `Series/<Show>/Season XX/`, `Movies/`, or `_Unsorted`
 * using Kino's existing FilenameParser + FolderSequenceResolver, with collision avoidance
 * so `TorrentHandle.moveStorage(...)` can relocate files cleanly while keeping seeding active.
 */
object TorrentAutoSorter {
    private val GENERIC_TITLES = setOf(
        "", "video", "videos", "movie", "movies", "download", "downloads",
        "torrent", "torrents", "sample", "untitled", "clip", "file", "media",
        "series", "show", "season", "episode", "misc", "unsorted", "new folder"
    )
    private val ILLEGAL_PATH_CHARS = Regex("""[<>:"/\\|?*\u0000-\u001F]""")
    private val GIBBERISH_ONLY = Regex("""^[0-9_\-\s.]+$|^(vid|img|mov|clip|rec|dsc)[_\-\s]?\d+$""", RegexOption.IGNORE_CASE)

    fun planSort(
        torrentName: String,
        files: List<TorrentFileEntry>,
        libraryRoot: File,
        currentSaveDir: File? = null
    ): AutoSortPlan {
        val videoFiles = files.filter { FilenameParser.isVideoFile(File(it.relativePath).name) }
        if (videoFiles.isEmpty()) {
            val dest = resolveCollisionFreeDir(File(libraryRoot, "_Unsorted"), torrentName, currentSaveDir)
            return AutoSortPlan(dest, AutoSortStatus.UNSORTED, "No video files detected — moved to _Unsorted")
        }

        // Ignore tiny sample clips when real video files are present
        val maxVideoSize = videoFiles.maxOf { it.sizeBytes }
        val primaryVideos = videoFiles.filter { entry ->
            val lower = entry.relativePath.lowercase(Locale.ROOT)
            val isTinySample = (lower.contains("sample") || lower.contains("trailer")) &&
                entry.sizeBytes < 80L * 1024L * 1024L &&
                maxVideoSize > entry.sizeBytes * 4L
            !isTinySample
        }.ifEmpty { videoFiles }

        val rawFiles = primaryVideos.mapIndexed { idx, entry ->
            val norm = entry.relativePath.replace('\\', '/')
            val parts = norm.split('/').filter { it.isNotBlank() }
            val fileName = parts.lastOrNull() ?: entry.relativePath
            val parentFolder = if (parts.size >= 2) parts[parts.size - 2] else torrentName
            val grandParentFolder = if (parts.size >= 3) parts[parts.size - 3] else if (parts.size == 2) torrentName else null
            val parentPath = if (parts.size >= 2) parts.dropLast(1).joinToString("/") else torrentName
            RawVideoFile(
                id = "t_$idx",
                fileName = fileName,
                parentPath = parentPath,
                parentFolderName = parentFolder,
                grandParentFolderName = grandParentFolder,
                lastModifiedMs = idx.toLong()
            )
        }

        val resolved = FolderSequenceResolver.resolveAll(rawFiles)
        val seriesItems = resolved.filter { it.parsed.isSeries }
        val movieItems = resolved.filter { !it.parsed.isSeries }

        // 1. Series / Season Pack classification
        if (seriesItems.isNotEmpty() && seriesItems.size >= movieItems.size) {
            val groupedByShow = seriesItems.groupBy {
                FolderSequenceResolver.seriesId(it.parsed.seriesTitle, it.parsed.year)
            }
            // If multiple unrelated shows are mixed in one pack -> _Unsorted
            if (groupedByShow.size > 1) {
                val dest = resolveCollisionFreeDir(File(libraryRoot, "_Unsorted"), torrentName, currentSaveDir)
                return AutoSortPlan(dest, AutoSortStatus.UNSORTED, "Multiple shows detected — moved to _Unsorted")
            }

            val showTitle = seriesItems.first().parsed.seriesTitle.trim()
            if (!isHighConfidenceTitle(showTitle)) {
                val dest = resolveCollisionFreeDir(File(libraryRoot, "_Unsorted"), torrentName, currentSaveDir)
                return AutoSortPlan(dest, AutoSortStatus.UNSORTED, "Low-confidence series title — moved to _Unsorted")
            }

            val safeShow = sanitizeFolderName(showTitle)
            val seasons = seriesItems.mapNotNull { it.parsed.season }.distinct().sorted()
            val baseDir = if (seasons.size == 1) {
                val seasonFolder = String.format(Locale.US, "Season %02d", seasons.first().coerceAtLeast(0))
                File(File(File(libraryRoot, "Series"), safeShow), seasonFolder)
            } else {
                // Multi-season pack: place cleanly under Series/<Show>
                File(File(libraryRoot, "Series"), safeShow)
            }

            val topLevel = topLevelEntryName(files, torrentName)
            val targetDir = resolveCollisionFreeDir(baseDir, topLevel, currentSaveDir)
            val label = if (seasons.size == 1) "Series/$safeShow/Season ${String.format(Locale.US, "%02d", seasons.first())}" else "Series/$safeShow"
            return AutoSortPlan(targetDir, AutoSortStatus.SORTED, "Sorted to $label")
        }

        // 2. Movie classification (single primary movie)
        if (primaryVideos.size == 1) {
            val parsed = resolved.first().parsed
            val title = parsed.displayTitle.trim()
            if (!isHighConfidenceTitle(title) || parsed.inferredSequence) {
                val dest = resolveCollisionFreeDir(File(libraryRoot, "_Unsorted"), torrentName, currentSaveDir)
                return AutoSortPlan(dest, AutoSortStatus.UNSORTED, "Low-confidence movie title — moved to _Unsorted")
            }
            val moviesRoot = File(libraryRoot, "Movies")
            val topLevel = topLevelEntryName(files, torrentName)
            val targetDir = resolveCollisionFreeDir(moviesRoot, topLevel, currentSaveDir)
            return AutoSortPlan(targetDir, AutoSortStatus.SORTED, "Sorted to Movies")
        }

        // 3. Ambiguous multi-file non-series pack -> _Unsorted
        val dest = resolveCollisionFreeDir(File(libraryRoot, "_Unsorted"), topLevelEntryName(files, torrentName), currentSaveDir)
        return AutoSortPlan(dest, AutoSortStatus.UNSORTED, "Ambiguous multi-video pack — moved to _Unsorted")
    }

    internal fun isHighConfidenceTitle(title: String): Boolean {
        val trimmed = title.trim()
        if (trimmed.length < 2) return false
        val lower = trimmed.lowercase(Locale.ROOT)
        if (lower in GENERIC_TITLES) return false
        if (GIBBERISH_ONLY.matches(trimmed)) return false
        val letters = trimmed.count { it.isLetter() }
        return letters >= 2
    }

    internal fun sanitizeFolderName(name: String): String {
        return name
            .replace(ILLEGAL_PATH_CHARS, " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .trimEnd('.', ' ')
            .ifBlank { "Unknown" }
            .take(96)
    }

    private fun topLevelEntryName(files: List<TorrentFileEntry>, torrentName: String): String {
        val firstSeg = files.firstOrNull()?.relativePath?.replace('\\', '/')?.substringBefore('/')?.takeIf { it.isNotBlank() }
        return firstSeg ?: sanitizeFolderName(torrentName)
    }

    /**
     * If `baseDir/<topLevelName>` already exists (and isn't already our own `currentSaveDir`),
     * returns a unique subdirectory `baseDir/Copy N` so `moveStorage` never collides or overwrites.
     */
    internal fun resolveCollisionFreeDir(baseDir: File, topLevelName: String, currentSaveDir: File?): File {
        if (currentSaveDir != null && runCatching { baseDir.canonicalFile == currentSaveDir.canonicalFile }.getOrDefault(false)) {
            return baseDir
        }
        val candidateEntry = File(baseDir, topLevelName)
        if (!candidateEntry.exists()) {
            return baseDir
        }
        var suffix = 2
        while (suffix < 100) {
            val altDir = File(baseDir, "${sanitizeFolderName(topLevelName)} ($suffix)")
            if (!altDir.exists()) return altDir
            suffix++
        }
        return File(baseDir, "${sanitizeFolderName(topLevelName)} (${System.currentTimeMillis()})")
    }
}
