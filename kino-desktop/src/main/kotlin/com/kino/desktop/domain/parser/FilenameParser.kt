package com.kino.desktop.domain.parser

import java.util.Locale

data class ParsedMediaInfo(
    val seriesTitle: String,
    val displayTitle: String,
    val episodeTitle: String? = null,
    val season: Int? = null,
    val episode: Int? = null,
    val episodeEnd: Int? = null,
    val year: Int? = null,
    val isSpecial: Boolean = false,
    val isSeries: Boolean = false,
    val confidence: ParseConfidence = ParseConfidence.LOW,
    val inferredSequence: Boolean = false
)

enum class ParseConfidence {
    HIGH,    // Explicit S01E03, 1x05, multi-ep, folder Season + Ep
    MEDIUM,  // Anime "- 12", EP04, Part 2, 第03話, OVA
    LOW      // Unmatched / gibberish / standalone movie candidate
}

object FilenameParser {

    private val VIDEO_EXTENSIONS = setOf(
        "mkv", "mp4", "avi", "webm", "mov", "ts", "m2ts", "mts", "m4v", "flv", "wmv", "mpg", "mpeg", "vob", "3gp", "ogv", "rmvb", "divx"
    )

    private val GENERIC_ROOT_FOLDERS = setOf(
        "download", "downloads", "movies", "movie", "videos", "video", "series", "tv", "tv shows",
        "shows", "anime", "media", "dcim", "camera", "0", "emulated", "storage", "internal",
        "sdcard", "external", "vela", "telegram", "telegram video", "whatsapp video", "torrent",
        "torrents", "completed", "incoming", "temp", "tmp", "new folder", "mixed", "misc",
        "other", "files", "documents", "watch later", "collections", "collection"
    )

    // Strip [SubGroup], [A1B2C3D4], (1080p), {tmdb-12345}
    private val BRACKET_HASH_OR_TAG = Regex("""[\[\(\{]([^\]\)\}]{1,64})[\]\)\}]""")
    private val CRC32_REGEX = Regex("""(?i)\b[0-9a-f]{8}\b""")
    private val LONG_HEX_OR_GIBBERISH = Regex(
        """(?i)(?:^|[\s._\-])(?=[a-z0-9]{8,}(?:$|[\s._\-]))(?=[a-z0-9]*[0-9])(?=[a-z0-9]*[a-z])[0-9a-z]{8,}(?=$|[\s._\-])"""
    )
    private val URL_PREFIX = Regex(
        """(?i)^(?:www\.[a-z0-9\-]+\.[a-z]{2,6}|[a-z0-9\-]+\.(?:com|net|org|to|io|cc|tv|me|ru|xyz|info|site|online|club|vip))\s*[-–_]+\s*"""
    )

    // Release junk markers where everything from this token onward is usually metadata
    private val RELEASE_JUNK_START = Regex(
        """(?i)(?:^|[\s._\-])(2160p|1080p|1080i|720p|576p|480p|360p|4k|uhd|fhd|hd|sd|""" +
            """web[\s._\-]?dl|web[\s._\-]?rip|webrip|webdl|bluray|blu[\s._\-]?ray|bdrip|brrip|hdrip|hdtv|dvdrip|remux|cam|tsrip|""" +
            """x264|x265|h[\s.]?264|h[\s.]?265|hevc|avc|av1|vp9|xvid|divx|mpeg2|""" +
            """10[\s._\-]?bit|8[\s._\-]?bit|hi10p?|hdr10\+?|hdr|dv|dovi|dolby[\s._\-]?vision|sdr|""" +
            """aac[\d.]*|ac3|eac3|ddp?[\d.]*|dts(?:[\s._\-]?hd)?(?:[\s._\-]?ma)?|truehd|atmos|flac|opus|mp3|vorbis|lpcm|""" +
            """dual[\s._\-]?audio|multi[\s._\-]?audio|multi[\s._\-]?sub|msubs|esub|eng[\s._\-]?sub|subbed|dubbed|uncensored|repack|proper|extended|directors[\s._\-]?cut|unrated|internal|nf|amzn|dsnp|hmax|atvp|hulu|cr|baha)\b.*$"""
    )

    // Individual release tokens for cleaning anywhere in a string
    private val INLINE_JUNK_TOKEN = Regex(
        """(?i)\b(2160p|1080p|720p|480p|4k|uhd|web[\s._\-]?dl|web[\s._\-]?rip|bluray|bdrip|brrip|hdrip|hdtv|remux|""" +
            """x264|x265|h264|h265|hevc|av1|vp9|10bit|8bit|hdr10|hdr|aac|ac3|eac3|dts|truehd|flac|opus|mp3|""" +
            """dual[\s._\-]?audio|multi|repack|proper|final|v\d|hd|rip|raw|encoded)\b"""
    )

    // Season folder pattern: "Season 2", "Season 02", "S02", "S2", "Series 2", "Staffel 2", "Specials"
    private val SEASON_FOLDER_REGEX = Regex(
        """(?i)(?:^|[\s._\-])(?:season|series|staffel|saison|temporada|s)[\s._\-]*0*(\d{1,2})(?=$|[\s._\-])"""
    )
    private val SPECIALS_FOLDER_REGEX = Regex("""(?i)^(?:specials?|extras?|ova|ovas?|sp|s00|season[\s._\-]*0+)$""")

    // Multi-episode: S01E01-E02, S01E01E02, S01E01-02, S01.E01-E02
    private val MULTI_EP_SE = Regex(
        """(?i)(?:^|[\s._\-\(\[])S0*(\d{1,2})[\s._\-]*E0*(\d{1,3})(?:[\s._\-]*E?0*(\d{1,3}))?(?:v\d)?(?=$|[\s._\-\)\]])"""
    )
    private val MULTI_EP_SE_RANGE = Regex(
        """(?i)(?:^|[\s._\-\(\[])S0*(\d{1,2})[\s._\-]*E0*(\d{1,3})(?:[\s._\-]+E?|-E?|E)0*(\d{1,3})(?:v\d)?(?=$|[\s._\-\)\]])"""
    )
    // Standard S01E03 / S1.E3 / S01_E03 / Season 1 Episode 3
    private val STANDARD_SE = Regex(
        """(?i)(?:^|[\s._\-\(\[])S0*(\d{1,2})[\s._\-]*E0*(\d{1,3})(?:v\d)?(?=$|[\s._\-\)\]])"""
    )
    private val VERBOSE_SE = Regex(
        """(?i)(?:^|[\s._\-])Season[\s._\-]*0*(\d{1,2})[\s._\-]*(?:Episode|Ep\.?)[\s._\-]*0*(\d{1,3})(?:v\d)?(?=$|[\s._\-])"""
    )
    // 1x05 or 1x05-06
    private val X_PATTERN = Regex(
        """(?i)(?:^|[\s._\-\(\[])0*(\d{1,2})x0*(\d{1,3})(?:[\-_]0*(\d{1,3}))?(?:v\d)?(?=$|[\s._\-\)\]])"""
    )
    // Specials: OVA 02, Special 1, SP03, NCOP1, NCED2, S00E01
    private val SPECIAL_PATTERN = Regex(
        """(?i)(?:^|[\s._\-\(\[])(OVA|OAD|Special|SP|NCOP|NCED|Extra)[\s._\-]*0*(\d{1,3})?(?=$|[\s._\-\)\]])"""
    )
    // Episode-only markers: E07, Ep 07, Ep.07, Episode 7, Part 3, Pt. 3, #07, 第03話, 第03集
    private val EP_WORD_PATTERN = Regex(
        """(?i)(?:^|[\s._\-\(\[])(?:Episode|Episodio|Ep\.?|E)[\s._\-]*0*(\d{1,3})(?:[\-_]E?0*(\d{1,3}))?(?:v\d)?(?=$|[\s._\-\)\]])"""
    )
    private val PART_PATTERN = Regex(
        """(?i)(?:^|[\s._\-\(\[])(?:Part|Pt\.?)[\s._\-]*0*(\d{1,2})(?=$|[\s._\-\)\]])"""
    )
    private val CJK_EP_PATTERN = Regex("""第\s*0*(\d{1,3})\s*[話话集回]""")
    // Anime dash pattern: "Anime Title - 12" or "Anime Title - 12v2" (optionally followed by episode title or tag)
    private val ANIME_DASH_PATTERN = Regex(
        """^(.+?)\s+[-–—]\s+0*(\d{1,4})(?:v\d)?(?:\s*[-–—]\s*(.+?))?(?=$|\s*[\[\(\{]|\s+(?:1080p|720p|2160p|480p|x264|x265|hevc|web|bluray|aac|flac|10bit))""",
        RegexOption.IGNORE_CASE
    )
    // Year pattern: (2019) or .2019.
    private val YEAR_PATTERN = Regex("""(?<!\d)(19[2-9]\d|20[0-3]\d)(?!\d)""")
    // Trailing/leading standalone 1-3 digit episode number inside a known series/season folder
    private val BARE_NUMBER_FILE = Regex("""^0*(\d{1,3})(?:[\s._\-]+(.+))?$""")
    // Season indicator inside a series title (e.g. "Attack on Titan S2" or "Show Season 3")
    private val TRAILING_SEASON_IN_TITLE = Regex(
        """(?i)[\s._\-]+(?:season|s)[\s._\-]*0*(\d{1,2})$"""
    )

    fun isVideoFile(fileName: String): Boolean {
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return ext in VIDEO_EXTENSIONS
    }

    fun parse(
        fileName: String,
        parentFolderName: String? = null,
        grandParentFolderName: String? = null,
        embeddedTitle: String? = null
    ): ParsedMediaInfo {
        val rawStem = stripExtension(fileName).trim()
        val folderContext = extractFolderContext(parentFolderName, grandParentFolderName)

        // Try filename first; if filename looks like pure gibberish and embeddedTitle has structured info, try embeddedTitle too
        val primary = parseStem(rawStem, folderContext).takeIf { it.seriesTitle.isNotBlank() }
            ?: ParsedMediaInfo(cleanBasicTitle(rawStem), cleanBasicTitle(rawStem))
        if (primary.confidence == ParseConfidence.LOW && !embeddedTitle.isNullOrBlank()) {
            val fromMeta = parseStem(embeddedTitle.trim(), folderContext)
            if (fromMeta.isSeries && fromMeta.confidence != ParseConfidence.LOW) {
                return fromMeta
            }
        }
        return primary
    }

    internal data class FolderContext(
        val seriesTitle: String?,
        val season: Int?,
        val isSpecialFolder: Boolean,
        val hasDedicatedSeriesFolder: Boolean,
        val year: Int? = null
    )

    internal fun extractFolderContext(
        parentFolderName: String?,
        grandParentFolderName: String?
    ): FolderContext {
        val parent = parentFolderName?.trim()?.takeIf { it.isNotEmpty() }
        val grand = grandParentFolderName?.trim()?.takeIf { it.isNotEmpty() }

        if (parent == null || isGenericFolder(parent)) {
            return FolderContext(null, null, isSpecialFolder = false, hasDedicatedSeriesFolder = false)
        }

        // Check if parent is a Season/Specials folder (e.g., "Show/Season 2/E07.mkv")
        if (SPECIALS_FOLDER_REGEX.matches(parent)) {
            val fromGrand = grand?.takeUnless { isGenericFolder(it) }?.let(::cleanShowTitle)
            val seriesFromGrand = fromGrand?.first?.takeIf { it.isNotBlank() }
            return FolderContext(
                seriesTitle = seriesFromGrand,
                season = 0,
                isSpecialFolder = true,
                hasDedicatedSeriesFolder = seriesFromGrand != null,
                year = fromGrand?.second
            )
        }

        val parentSeasonMatch = SEASON_FOLDER_REGEX.find(parent)
        if (parentSeasonMatch != null) {
            val seasonNum = parentSeasonMatch.groupValues[1].toIntOrNull()
            val prefix = cleanShowTitle(parent.substring(0, parentSeasonMatch.range.first))
            val source = prefix.takeIf { it.first.isNotBlank() && !isGenericFolder(it.first) }
                ?: grand?.takeUnless { isGenericFolder(it) }?.let(::cleanShowTitle)
            val seriesTitle = source?.first?.takeIf { it.isNotBlank() }

            return FolderContext(
                seriesTitle = seriesTitle,
                season = seasonNum,
                isSpecialFolder = seasonNum == 0,
                hasDedicatedSeriesFolder = seriesTitle != null,
                year = source?.second
            )
        }

        // Parent is a named folder (could be "Game of Thrones" or "Breaking Bad (2008)")
        val (cleanedParent, year) = cleanShowTitle(parent)
        val validParent = cleanedParent.takeIf { it.isNotBlank() && !isGenericFolder(it) }
        return FolderContext(
            seriesTitle = validParent,
            season = null,
            isSpecialFolder = false,
            hasDedicatedSeriesFolder = validParent != null,
            year = year
        )
    }

    private fun parseStem(rawStem: String, folder: FolderContext): ParsedMediaInfo {
        val noUrl = URL_PREFIX.replace(rawStem, "")
        // Strip leading [SubGroup] tag while remembering the remaining clean text
        val stripped = stripBracketMetadata(noUrl)

        // 1. Multi-episode S01E01-E02 / S01E01E02 / S01E01-02
        MULTI_EP_SE_RANGE.find(stripped)?.let { m ->
            val season = m.groupValues[1].toInt()
            val epStart = m.groupValues[2].toInt()
            val epEnd = m.groupValues[3].toIntOrNull()?.takeIf { it > epStart && it - epStart <= 10 }
            if (epEnd != null) {
                return buildSeriesResult(
                    beforeToken = stripped.substring(0, m.range.first),
                    afterToken = stripped.substring(m.range.last + 1),
                    season = season,
                    episode = epStart,
                    episodeEnd = epEnd,
                    isSpecial = season == 0,
                    folder = folder,
                    confidence = ParseConfidence.HIGH
                )
            }
        }

        // 2. Standard S01E03
        STANDARD_SE.find(stripped)?.let { m ->
            val season = m.groupValues[1].toInt()
            val ep = m.groupValues[2].toInt()
            return buildSeriesResult(
                beforeToken = stripped.substring(0, m.range.first),
                afterToken = stripped.substring(m.range.last + 1),
                season = season,
                episode = ep,
                episodeEnd = null,
                isSpecial = season == 0,
                folder = folder,
                confidence = ParseConfidence.HIGH
            )
        }

        // 3. Verbose "Season 1 Episode 3"
        VERBOSE_SE.find(stripped)?.let { m ->
            val season = m.groupValues[1].toInt()
            val ep = m.groupValues[2].toInt()
            return buildSeriesResult(
                beforeToken = stripped.substring(0, m.range.first),
                afterToken = stripped.substring(m.range.last + 1),
                season = season,
                episode = ep,
                episodeEnd = null,
                isSpecial = season == 0,
                folder = folder,
                confidence = ParseConfidence.HIGH
            )
        }

        // 4. 1x05 / 1x05-06
        X_PATTERN.find(stripped)?.let { m ->
            val season = m.groupValues[1].toInt()
            val ep = m.groupValues[2].toInt()
            val epEnd = m.groupValues[3].toIntOrNull()?.takeIf { it > ep && it - ep <= 10 }
            return buildSeriesResult(
                beforeToken = stripped.substring(0, m.range.first),
                afterToken = stripped.substring(m.range.last + 1),
                season = season,
                episode = ep,
                episodeEnd = epEnd,
                isSpecial = season == 0,
                folder = folder,
                confidence = ParseConfidence.HIGH
            )
        }

        // 5. Specials (OVA, Special, SP01, NCOP, NCED)
        SPECIAL_PATTERN.find(stripped)?.let { m ->
            val label = m.groupValues[1]
            val num = m.groupValues[2].toIntOrNull() ?: 1
            val before = stripped.substring(0, m.range.first)
            val after = stripped.substring(m.range.last + 1)
            val (series, year) = resolveSeriesAndYear(before, folder)
            if (series.isNotBlank() && (m.groupValues[2].isNotEmpty() ||
                    (label.uppercase(Locale.ROOT) in setOf("OVA", "OAD", "NCOP", "NCED") && after.isBlank()))) {
                val epTitle = cleanEpisodeTitle(after) ?: "$label $num"
                return ParsedMediaInfo(
                    seriesTitle = series,
                    displayTitle = series,
                    episodeTitle = epTitle,
                    season = 0,
                    episode = num,
                    year = year,
                    isSpecial = true,
                    isSeries = true,
                    confidence = ParseConfidence.MEDIUM
                )
            }
        }

        // 6. CJK episode marker (第03話 / 第03集)
        CJK_EP_PATTERN.find(stripped)?.let { m ->
            val ep = m.groupValues[1].toInt()
            return buildSeriesResult(
                beforeToken = stripped.substring(0, m.range.first),
                afterToken = stripped.substring(m.range.last + 1),
                season = folder.season ?: 1,
                episode = ep,
                episodeEnd = null,
                isSpecial = folder.isSpecialFolder,
                folder = folder,
                confidence = ParseConfidence.MEDIUM
            )
        }

        // 7. Explicit E07 / Ep07 / Episode 7 (with or without folder context)
        EP_WORD_PATTERN.find(stripped)?.let { m ->
            val ep = m.groupValues[1].toInt()
            val epEnd = m.groupValues[2].toIntOrNull()?.takeIf { it > ep && it - ep <= 10 }
            val before = stripped.substring(0, m.range.first)
            val after = stripped.substring(m.range.last + 1)
            val (series, _) = resolveSeriesAndYear(before, folder)
            // Make sure it isn't a gibberish-only prefix unless folder provides a title or prefix is usable
            if (series.isNotBlank() || folder.hasDedicatedSeriesFolder) {
                return buildSeriesResult(
                    beforeToken = before,
                    afterToken = after,
                    season = folder.season ?: 1,
                    episode = ep,
                    episodeEnd = epEnd,
                    isSpecial = folder.isSpecialFolder,
                    folder = folder,
                    confidence = if (folder.season != null) ParseConfidence.HIGH else ParseConfidence.MEDIUM
                )
            }
        }

        // 8. Anime dash pattern: "[Group] Anime Title - 12 (1080p) [A1B2C3D4]"
        // Run on raw-without-leading-group so brackets after "- 12" help anchor the match
        val noLeadingGroup = stripLeadingBrackets(noUrl)
        ANIME_DASH_PATTERN.find(noLeadingGroup)?.let { m ->
            val rawShow = m.groupValues[1].trim()
            val ep = m.groupValues[2].toIntOrNull()
            val epTitleRaw = m.groupValues[3].trim()
            // Avoid mistaking movie sequels or years like "Movie - 2019"
            val after = noLeadingGroup.substring(m.range.last + 1)
            if (ep != null && !looksLikeYear(ep) && !YEAR_PATTERN.containsMatchIn(epTitleRaw) &&
                !YEAR_PATTERN.containsMatchIn(stripBracketMetadata(after))) {
                val (cleanedShow, yearFromTitle) = resolveSeriesAndYear(rawShow, folder)
                val (showWithoutSeason, embeddedSeason) = extractTrailingSeason(cleanedShow)
                val finalSeries = showWithoutSeason.ifBlank { folder.seriesTitle ?: "" }
                if (finalSeries.isNotBlank()) {
                    return ParsedMediaInfo(
                        seriesTitle = finalSeries,
                        displayTitle = finalSeries,
                        episodeTitle = cleanEpisodeTitle(epTitleRaw),
                        season = embeddedSeason ?: folder.season ?: 1,
                        episode = ep,
                        year = yearFromTitle,
                        isSpecial = folder.isSpecialFolder || ep == 0,
                        isSeries = true,
                        confidence = ParseConfidence.MEDIUM
                    )
                }
            }
        }

        // 9. Part / Pt. N (only treat as series when inside a series folder or clearly episodic)
        if (folder.hasDedicatedSeriesFolder) {
            PART_PATTERN.find(stripped)?.takeIf { m ->
                !YEAR_PATTERN.containsMatchIn(stripped.substring(m.range.last + 1)) &&
                    resolveSeriesAndYear(stripped.substring(0, m.range.first), folder).first.equals(folder.seriesTitle, true)
            }?.let { m ->
                val ep = m.groupValues[1].toInt()
                return buildSeriesResult(
                    beforeToken = stripped.substring(0, m.range.first),
                    afterToken = stripped.substring(m.range.last + 1),
                    season = folder.season ?: 1,
                    episode = ep,
                    episodeEnd = null,
                    isSpecial = folder.isSpecialFolder,
                    folder = folder,
                    confidence = ParseConfidence.MEDIUM
                )
            }
        }

        // 10. Bare numbered file inside a dedicated series/season folder: "Show/Season 2/07.mkv" or "07 - Title.mkv"
        if (folder.hasDedicatedSeriesFolder && folder.seriesTitle != null) {
            val cleanedForBare = RELEASE_JUNK_START.replace(stripped, "").trim()
            BARE_NUMBER_FILE.find(cleanedForBare)?.let { m ->
                val ep = m.groupValues[1].toIntOrNull()
                val rest = m.groupValues[2].trim()
                if (ep != null && (folder.season != null || rest.isBlank()) && !YEAR_PATTERN.containsMatchIn(rest)) {
                    return ParsedMediaInfo(
                        seriesTitle = folder.seriesTitle,
                        displayTitle = folder.seriesTitle,
                        episodeTitle = cleanEpisodeTitle(rest),
                        year = folder.year,
                        season = folder.season ?: if (folder.isSpecialFolder) 0 else 1,
                        episode = ep,
                        isSpecial = folder.isSpecialFolder || ep == 0,
                        isSeries = true,
                        confidence = if (folder.season != null) ParseConfidence.HIGH else ParseConfidence.MEDIUM
                    )
                }
            }
        }

        // 11. Unmatched -> movie candidate (or gibberish file that FolderSequenceResolver will re-evaluate with siblings)
        val (movieTitle, movieYear) = cleanSeriesTitle(stripped)
        val fallbackTitle = movieTitle.ifBlank { cleanBasicTitle(rawStem) }
        return ParsedMediaInfo(
            seriesTitle = fallbackTitle,
            displayTitle = fallbackTitle,
            year = movieYear,
            isSeries = false,
            confidence = ParseConfidence.LOW
        )
    }

    private fun buildSeriesResult(
        beforeToken: String,
        afterToken: String,
        season: Int,
        episode: Int,
        episodeEnd: Int?,
        isSpecial: Boolean,
        folder: FolderContext,
        confidence: ParseConfidence
    ): ParsedMediaInfo {
        val (resolvedSeries, year) = resolveSeriesAndYear(beforeToken, folder)
        val (seriesNoTrailSeason, _) = extractTrailingSeason(resolvedSeries)
        val finalSeries = seriesNoTrailSeason.ifBlank { folder.seriesTitle.orEmpty() }
        val epTitle = cleanEpisodeTitle(afterToken)

        return ParsedMediaInfo(
            seriesTitle = finalSeries,
            displayTitle = finalSeries,
            episodeTitle = epTitle,
            season = season,
            episode = episode,
            episodeEnd = episodeEnd,
            year = year,
            isSpecial = isSpecial,
            isSeries = finalSeries.isNotBlank(),
            confidence = confidence
        )
    }

    private fun resolveSeriesAndYear(beforeToken: String, folder: FolderContext): Pair<String, Int?> {
        val (title, year) = cleanShowTitle(beforeToken)
        val series = title.ifBlank { folder.seriesTitle.orEmpty() }
        return series to (year ?: folder.year?.takeIf { series.equals(folder.seriesTitle, true) })
    }

    // Words like "Final", "Raw" and numbers inside show names distinguish unrelated series.
    private fun cleanShowTitle(raw: String): Pair<String, Int?> {
        val title = normalizeSeparators(stripBracketMetadata(raw))
        val last = title.substringAfterLast(' ')
        return if (title.length > last.length && YEAR_PATTERN.matches(last)) {
            title.dropLast(last.length).trim() to last.toInt()
        } else title to null
    }

    internal fun cleanSeriesTitle(raw: String): Pair<String, Int?> {
        var text = URL_PREFIX.replace(raw, "")
        text = stripBracketMetadata(text)
        text = RELEASE_JUNK_START.replace(text, "")
        text = INLINE_JUNK_TOKEN.replace(text, " ")
        text = CRC32_REGEX.replace(text, " ")
        text = LONG_HEX_OR_GIBBERISH.replace(text, " ")

        // Extract trailing or standalone release year (but keep title if title IS a year like "1917" or "2012")
        var foundYear: Int? = null
        val normalizedForYear = text.replace(Regex("""[._]+"""), " ").trim()
        val yearMatches = YEAR_PATTERN.findAll(normalizedForYear).toList()
        if (yearMatches.isNotEmpty()) {
            val lastYear = yearMatches.last()
            val beforeYear = normalizedForYear.substring(0, lastYear.range.first).trim()
            if (beforeYear.length >= 2) {
                foundYear = lastYear.groupValues[1].toIntOrNull()
                text = beforeYear
            }
        }

        val cleaned = normalizeSeparators(text)
        return cleaned to foundYear
    }

    internal fun cleanEpisodeTitle(raw: String): String? {
        if (raw.isBlank()) return null
        var text = stripBracketMetadata(raw)
        text = RELEASE_JUNK_START.replace(text, "")
        text = INLINE_JUNK_TOKEN.replace(text, " ")
        text = CRC32_REGEX.replace(text, " ")
        text = LONG_HEX_OR_GIBBERISH.replace(text, " ")
        // Strip trailing release group like "-GROUP"
        text = text.replace(Regex("""\s*-[A-Za-z0-9]{2,15}$"""), "")
        val cleaned = normalizeSeparators(text)
        if (cleaned.length < 2 || looksLikeGibberishToken(cleaned)) return null
        return cleaned
    }

    private fun extractTrailingSeason(title: String): Pair<String, Int?> {
        val m = TRAILING_SEASON_IN_TITLE.find(title) ?: return title to null
        val sNum = m.groupValues[1].toIntOrNull() ?: return title to null
        val base = title.substring(0, m.range.first).trim()
        return if (base.length >= 2) base to sNum else title to null
    }

    private fun stripLeadingBrackets(input: String): String {
        var s = input.trim()
        while (s.startsWith("[") || s.startsWith("(") || s.startsWith("{")) {
            val closeChar = when (s.first()) {
                '[' -> ']'
                '(' -> ')'
                else -> '}'
            }
            val idx = s.indexOf(closeChar)
            if (idx in 1..48) {
                s = s.substring(idx + 1).trimStart(' ', '.', '_', '-')
            } else {
                break
            }
        }
        return s
    }

    private fun stripBracketMetadata(input: String): String {
        return BRACKET_HASH_OR_TAG.replace(input) { match ->
            val inner = match.groupValues[1].trim()
            // Preserve pure 4-digit year in parentheses like "(2019)" so year extractor sees it
            when {
                YEAR_PATTERN.matches(inner) || STANDARD_SE.matches(inner) || MULTI_EP_SE_RANGE.matches(inner) -> " $inner "
                match.value.startsWith('(') && !RELEASE_JUNK_START.containsMatchIn(inner) -> " ($inner) "
                else -> " "
            }
        }
    }

    private fun normalizeSeparators(input: String): String {
        return input
            .replace('_', ' ')
            .replace('.', ' ')
            .replace(Regex("""^[\s\-–—:]+|[\s\-–—:]+$"""), "")
            .replace(Regex("""\s{2,}"""), " ")
            .trim()
    }

    private fun cleanBasicTitle(raw: String): String {
        return normalizeSeparators(raw).ifBlank { raw }
    }

    internal fun stripExtension(fileName: String): String {
        val dot = fileName.lastIndexOf('.')
        return if (dot > 0) fileName.substring(0, dot) else fileName
    }

    internal fun isGenericFolder(folderName: String): Boolean {
        return folderName.trim().lowercase(Locale.ROOT) in GENERIC_ROOT_FOLDERS
    }

    private fun looksLikeYear(num: Int): Boolean = num in 1920..2039

    /**
     * Heuristic to detect gibberish / random hash tokens (e.g., "x8f2k9a1", "a9f3c21b", "vid_981273")
     * so folder context or sibling sequence analysis can take over cleanly.
     */
    internal fun looksLikeGibberishToken(text: String): Boolean {
        val compact = text.replace(" ", "")
        if (compact.isEmpty()) return true
        if (compact.all { it.isDigit() }) return true
        // Single token with mixed digits & letters and very few vowels -> likely hash/gibberish
        val words = text.split(' ').filter { it.isNotBlank() }
        if (words.size == 1) {
            val w = words.first()
            val digits = w.count { it.isDigit() }
            val letters = w.count { it.isLetter() }
            if (digits >= 2 && letters >= 2 && w.length >= 5) {
                val vowels = w.lowercase(Locale.ROOT).count { it in "aeiou" }
                if (vowels == 0 || digits.toFloat() / w.length >= 0.35f) return true
            }
            // Pure hex string of length >= 6
            if (w.length >= 6 && w.all { it.lowercaseChar() in "0123456789abcdef" } && digits > 0) return true
        }
        return false
    }
}
