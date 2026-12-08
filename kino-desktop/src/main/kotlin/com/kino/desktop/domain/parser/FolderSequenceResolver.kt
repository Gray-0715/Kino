package com.kino.desktop.domain.parser

import java.util.Locale

data class RawVideoFile(
    val id: String,
    val fileName: String,
    val parentPath: String,
    val parentFolderName: String?,
    val grandParentFolderName: String?,
    val lastModifiedMs: Long = 0L,
    val embeddedTitle: String? = null
)

data class ResolvedMediaItem(
    val raw: RawVideoFile,
    val parsed: ParsedMediaInfo
)

/** Infer only from a consistent, numbered gibberish release in a dedicated folder. */
object FolderSequenceResolver {
    private val TOKEN_SPLIT = Regex("""[._\-\s]+""")
    private val EPISODE_DIGITS = Regex("""^\d{1,3}$""")
    private val RELEASE_TAGS = setOf(
        "hd", "sd", "fhd", "uhd", "rip", "vid", "clip", "raw", "enc",
        "web", "dl", "webdl", "webrip", "bluray", "bdrip", "brrip", "hdtv",
        "480p", "576p", "720p", "1080p", "2160p", "4k",
        "x264", "x265", "h264", "h265", "hevc", "avc", "av1", "vp9",
        "10bit", "8bit", "hdr", "hdr10", "aac", "ac3", "eac3", "dts", "flac", "opus",
        "sub", "subs", "dub", "dual", "multi"
    )
    private val RESOLUTION_NUMBERS = setOf(240, 360, 480, 576, 720, 1080, 2160)

    private data class GibberishShape(
        val tokenCount: Int,
        val numIndex: Int,
        val episodeNumber: Int,
        val fixedTags: Map<Int, String>,
        val hashTokens: Map<Int, String>
    )

    private fun parseGibberishShape(fileName: String): GibberishShape? {
        val stem = FilenameParser.stripExtension(fileName).trim()
        val tokens = stem.split(TOKEN_SPLIT).filter { it.isNotEmpty() }.map { it.lowercase(Locale.ROOT) }
        if (tokens.size < 2) return null

        var numIndex = -1
        var episodeNumber = -1
        val tags = mutableMapOf<Int, String>()
        val hashes = mutableMapOf<Int, String>()

        tokens.forEachIndexed { idx, token ->
            when {
                token in RELEASE_TAGS -> tags[idx] = token
                EPISODE_DIGITS.matches(token) -> {
                    val value = token.toIntOrNull() ?: return null
                    if (value <= 0 || value in RESOLUTION_NUMBERS || numIndex >= 0) return null
                    numIndex = idx
                    episodeNumber = value
                }
                isGibberishHash(token) -> hashes[idx] = token
                else -> return null
            }
        }
        if (numIndex < 0 || hashes.isEmpty()) return null
        return GibberishShape(tokens.size, numIndex, episodeNumber, tags, hashes)
    }

    private fun isGibberishHash(token: String): Boolean {
        if (token.length < 4 || token.length > 24) return false
        if (!token.all { it in 'a'..'z' || it in '0'..'9' }) return false
        return token.any(Char::isDigit)
    }

    private fun isYearToken(token: String): Boolean =
        token.length == 4 && token.all(Char::isDigit) && (token.toIntOrNull() ?: 0) in 1920..2039

    fun resolveAll(files: List<RawVideoFile>): List<ResolvedMediaItem> {
        val parsed = files.associate { raw ->
            raw.id to FilenameParser.parse(raw.fileName, raw.parentFolderName, raw.grandParentFolderName, raw.embeddedTitle)
        }.toMutableMap()

        for (siblings in files.groupBy { it.parentPath }.values) {
            if (siblings.size < 2) continue
            val first = siblings.first()
            val folder = FilenameParser.extractFolderContext(first.parentFolderName, first.grandParentFolderName)
            val title = folder.seriesTitle ?: continue

            // Never fill gaps in another show's episode numbers with unresolved siblings.
            if (siblings.any { parsed.getValue(it.id).isSeries }) {
                val mixed = siblings.any {
                    val item = parsed.getValue(it.id)
                    !item.isSeries || !item.seriesTitle.equals(title, ignoreCase = true)
                }
                if (mixed) {
                    // Folder-only evidence (01.mkv, E02.mkv) is ambiguous in a mixed directory.
                    for (raw in siblings) {
                        if (parsed.getValue(raw.id).seriesTitle.equals(title, ignoreCase = true)) {
                            val alone = FilenameParser.parse(raw.fileName, embeddedTitle = raw.embeddedTitle)
                            if (!alone.isSeries) parsed[raw.id] = alone
                        }
                    }
                }
                continue
            }

            if (siblings.size < 3) continue
            val shapes = siblings.mapNotNull { parseGibberishShape(it.fileName) }
            if (shapes.size != siblings.size) continue
            val ref = shapes.first()
            if (shapes.any { s ->
                    s.tokenCount != ref.tokenCount ||
                        s.numIndex != ref.numIndex ||
                        s.fixedTags != ref.fixedTags ||
                        s.hashTokens.keys != ref.hashTokens.keys
                }) continue
            // Reject year columns (e.g. 2021, 2022, 2023) and require genuine alphanumeric hash evidence.
            val hasYearColumn = ref.hashTokens.keys.any { col ->
                shapes.all { isYearToken(it.hashTokens.getValue(col)) }
            }
            val hasAlphanumericHash = shapes.any { s ->
                s.hashTokens.values.any { t -> t.any(Char::isLetter) && t.any(Char::isDigit) }
            }
            if (hasYearColumn || !hasAlphanumericHash) continue
            val numbers = shapes.map { it.episodeNumber }
            if (numbers.distinct().size != numbers.size) continue

            // A run of 101,102,103 alone can be absolute anime numbering. Require
            // multiple complete runs starting at x01 before splitting into seasons.
            val bySeason = numbers.groupBy { it / 100 }
            val compact = folder.season == null && bySeason.size > 1 &&
                bySeason.keys.min() == 1 && bySeason.keys.max() == bySeason.size &&
                bySeason.values.all { run ->
                    run.size >= 2 && run.min() % 100 == 1 && run.max() - run.min() == run.size - 1
                }
            if (!compact && numbers.max() - numbers.min() != numbers.size - 1) continue

            siblings.forEachIndexed { index, raw ->
                val num = numbers[index]
                parsed[raw.id] = ParsedMediaInfo(
                    seriesTitle = title, displayTitle = title, year = folder.year,
                    season = if (compact) num / 100 else folder.season ?: 1,
                    episode = if (compact) num % 100 else num,
                    isSpecial = folder.isSpecialFolder, isSeries = true,
                    confidence = ParseConfidence.MEDIUM, inferredSequence = true
                )
            }
        }
        return files.map { ResolvedMediaItem(it, parsed.getValue(it.id)) }
    }

    /** Safe as a filename or route. Preserve word boundaries, punctuation and remake years. */
    fun seriesId(title: String, year: Int?): String {
        val key = title.trim().lowercase(Locale.ROOT) + "\u0000" + year
        return "series_" + java.util.UUID.nameUUIDFromBytes(key.toByteArray())
    }
}
