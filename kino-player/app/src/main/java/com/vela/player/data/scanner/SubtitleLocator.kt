package com.vela.player.data.scanner

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import org.mozilla.universalchardet.UniversalDetector
import java.io.File
import java.io.ByteArrayOutputStream
import java.nio.charset.Charset
import java.security.MessageDigest
import java.util.Locale

data class SidecarSubtitleMatch(
    val file: File,
    val fileName: String,
    val label: String,
    val languageCode: String?,
    val mimeType: String,
    val isAssOrSsa: Boolean
)

data class ExternalSubtitleFile(
    val uri: Uri,
    val fileName: String,
    val label: String,
    val languageCode: String?,
    val mimeType: String,
    val isAssOrSsa: Boolean,
    val manual: Boolean = false
)

/**
 * Discovers external subtitles next to videos and in Subs/Subtitles subfolders,
 * parses readable language/style labels, and auto-detects character encodings
 * (UTF-8, UTF-16, Windows-125x, Big5, GBK, Shift_JIS, EUC-KR, etc.) into cached UTF-8 files.
 */
object SubtitleLocator {

    private val SUB_EXTENSIONS = setOf("srt", "vtt", "ass", "ssa")
    private val SUB_FOLDERS = setOf("subs", "subtitles", "sub", "subtitle")
    private val EPISODE_TAG_REGEX = Regex("""(?i)(?:S0*(\d{1,2})[\s._\-]*E0*(\d{1,3})|0*(\d{1,2})x0*(\d{1,3}))""")

    private val LANGUAGE_MAP = mapOf(
        "en" to ("English" to "en"),
        "eng" to ("English" to "en"),
        "english" to ("English" to "en"),
        "ms" to ("Malay" to "ms"),
        "may" to ("Malay" to "ms"),
        "msa" to ("Malay" to "ms"),
        "malay" to ("Malay" to "ms"),
        "melayu" to ("Malay" to "ms"),
        "id" to ("Indonesian" to "id"),
        "ind" to ("Indonesian" to "id"),
        "indonesian" to ("Indonesian" to "id"),
        "ja" to ("Japanese" to "ja"),
        "jp" to ("Japanese" to "ja"),
        "jpn" to ("Japanese" to "ja"),
        "japanese" to ("Japanese" to "ja"),
        "zh" to ("Chinese" to "zh"),
        "chi" to ("Chinese" to "zh"),
        "zho" to ("Chinese" to "zh"),
        "chs" to ("Chinese (Simplified)" to "zh"),
        "sc" to ("Chinese (Simplified)" to "zh"),
        "cht" to ("Chinese (Traditional)" to "zh"),
        "tc" to ("Chinese (Traditional)" to "zh"),
        "chinese" to ("Chinese" to "zh"),
        "ko" to ("Korean" to "ko"),
        "kor" to ("Korean" to "ko"),
        "korean" to ("Korean" to "ko"),
        "es" to ("Spanish" to "es"),
        "spa" to ("Spanish" to "es"),
        "spanish" to ("Spanish" to "es"),
        "fr" to ("French" to "fr"),
        "fre" to ("French" to "fr"),
        "fra" to ("French" to "fr"),
        "french" to ("French" to "fr"),
        "de" to ("German" to "de"),
        "ger" to ("German" to "de"),
        "deu" to ("German" to "de"),
        "german" to ("German" to "de"),
        "pt" to ("Portuguese" to "pt"),
        "por" to ("Portuguese" to "pt"),
        "pt-br" to ("Portuguese (Brazil)" to "pt"),
        "ar" to ("Arabic" to "ar"),
        "ara" to ("Arabic" to "ar"),
        "arabic" to ("Arabic" to "ar"),
        "th" to ("Thai" to "th"),
        "tha" to ("Thai" to "th"),
        "vi" to ("Vietnamese" to "vi"),
        "vie" to ("Vietnamese" to "vi"),
        "ru" to ("Russian" to "ru"),
        "rus" to ("Russian" to "ru"),
        "hi" to ("Hindi" to "hi"),
        "hin" to ("Hindi" to "hi"),
        "it" to ("Italian" to "it"),
        "ita" to ("Italian" to "it"),
        "nl" to ("Dutch" to "nl"),
        "tr" to ("Turkish" to "tr"),
        "pl" to ("Polish" to "pl")
    )

    fun findSidecarSubtitles(
        videoFilePath: String?,
        season: Int? = null,
        episode: Int? = null
    ): List<ExternalSubtitleFile> {
        return findSidecarFiles(videoFilePath, season, episode).map { m ->
            ExternalSubtitleFile(
                uri = Uri.fromFile(m.file),
                fileName = m.fileName,
                label = m.label,
                languageCode = m.languageCode,
                mimeType = m.mimeType,
                isAssOrSsa = m.isAssOrSsa
            )
        }
    }

    fun findSidecarFiles(
        videoFilePath: String?,
        season: Int? = null,
        episode: Int? = null
    ): List<SidecarSubtitleMatch> {
        if (videoFilePath.isNullOrBlank()) return emptyList()
        val videoFile = File(videoFilePath)
        val parentDir = videoFile.parentFile ?: return emptyList()
        if (!parentDir.exists() || !parentDir.isDirectory) return emptyList()

        val videoStem = videoFile.nameWithoutExtension
        val videoStemLower = videoStem.lowercase(Locale.ROOT)
        val videoEpTag = extractEpisodeTag(videoStem) ?: if (season != null && episode != null) (season to episode) else null

        val candidateFiles = mutableListOf<File>()

        // 1. Same directory as the video
        parentDir.listFiles()?.forEach { f ->
            if (f.isFile && isSubtitleFile(f.name) && matchesVideo(f.nameWithoutExtension, videoStemLower, videoEpTag)) {
                candidateFiles.add(f)
            }
        }

        // 2. Subs / Subtitles subfolders (direct and nested folder matching video base name)
        parentDir.listFiles()?.forEach { subDir ->
            if (subDir.isDirectory && subDir.name.lowercase(Locale.ROOT) in SUB_FOLDERS) {
                subDir.listFiles()?.forEach { entry ->
                    if (entry.isFile && isSubtitleFile(entry.name) &&
                        matchesVideo(entry.nameWithoutExtension, videoStemLower, videoEpTag)
                    ) {
                        candidateFiles.add(entry)
                    } else if (entry.isDirectory) {
                        val dirMatches = matchesVideo(entry.name, videoStemLower, videoEpTag)
                        if (dirMatches) {
                            entry.listFiles()?.forEach { nested ->
                                if (nested.isFile && isSubtitleFile(nested.name)) {
                                    candidateFiles.add(nested)
                                }
                            }
                        }
                    }
                }
            }
        }

        return candidateFiles
            .distinctBy { it.absolutePath }
            .sortedBy { it.name.lowercase(Locale.ROOT) }
            .map { file ->
                val (label, lang) = buildReadableLabel(file.name, videoStem)
                val ext = file.extension.lowercase(Locale.ROOT)
                SidecarSubtitleMatch(
                    file = file,
                    fileName = file.name,
                    label = label,
                    languageCode = lang,
                    mimeType = mimeTypeForExtension(ext),
                    isAssOrSsa = ext == "ass" || ext == "ssa"
                )
            }
    }

    // Android's local storage provider exposes relative document IDs. Other
    // providers can use opaque IDs, so keep the manual picker available.
    fun treeSidecars(context: Context, video: Uri, fileName: String): List<ExternalSubtitleFile> {
        if (video.authority != "com.android.externalstorage.documents" ||
            !DocumentsContract.isTreeUri(video)) return emptyList()
        val stem = fileName.substringBeforeLast('.')
        val found = mutableListOf<ExternalSubtitleFile>()
        fun visit(parent: String, depth: Int) {
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(video, parent)
            val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE)
            context.contentResolver.query(children, columns, null, null, null)?.use { rows ->
                while (rows.moveToNext()) {
                    val id = rows.getString(0)
                    val name = rows.getString(1)
                    val directory = rows.getString(2) == Document.MIME_TYPE_DIR
                    fun matches(candidate: String) =
                        matchesVideo(candidate, stem.lowercase(Locale.ROOT), extractEpisodeTag(stem))
                    if (directory) {
                        if (depth == 0 && name.lowercase(Locale.ROOT) in SUB_FOLDERS ||
                            depth == 1 && matches(name)) visit(id, depth + 1)
                    } else if (isSubtitleFile(name) && (depth == 2 || matches(name.substringBeforeLast('.')))) {
                        val uri = DocumentsContract.buildDocumentUriUsingTree(video, id)
                        found.add(describe(uri, name, stem))
                    }
                }
            }
        }
        runCatching {
            val id = DocumentsContract.getDocumentId(video)
            if ('/' in id) visit(id.substringBeforeLast('/'), 0)
        }
        return found.sortedBy { it.fileName }
    }

    fun describe(uri: Uri, name: String, videoStem: String? = null): ExternalSubtitleFile {
        val (label, lang) = buildReadableLabel(name, videoStem)
        val ext = name.substringAfterLast('.').lowercase(Locale.ROOT)
        return ExternalSubtitleFile(uri, name, label, lang, mimeTypeForExtension(ext), ext in setOf("ass", "ssa"))
    }

    /**
     * Converts any external subtitle (file:// or content://) to a clean UTF-8 cached file
     * by auto-detecting its character encoding (UTF-8, UTF-16, Windows-125x, Big5, GBK, Shift_JIS, etc.).
     * Returns null for files that cannot be read or would consume too much memory.
     */
    fun ensureUtf8CachedUri(context: Context, sourceUri: Uri, preferredFileName: String? = null): Uri? {
        return runCatching {
            val bytes = readBytesFromUri(context, sourceUri) ?: return null
            if (bytes.isEmpty()) return null

            val ext = (preferredFileName ?: resolveDisplayName(context, sourceUri))
                .substringAfterLast('.', "srt")
                .lowercase(Locale.ROOT)
                .takeIf { it in SUB_EXTENSIONS } ?: "srt"

            val detectedCharset = detectCharset(bytes)
            val text = decodeWithBomStrip(bytes, detectedCharset)

            val outDir = File(context.cacheDir, "subtitles_utf8").apply { mkdirs() }
            val hash = sha256Short(bytes)
            val outFile = File(outDir, "sub_${hash}.$ext")
            if (!outFile.exists()) {
                val temp = File.createTempFile("sub", null, outDir)
                try {
                    temp.writeText(text, Charsets.UTF_8)
                    check(temp.renameTo(outFile) || outFile.exists())
                } finally {
                    temp.delete()
                }
            }
            Uri.fromFile(outFile)
        }.getOrNull()
    }

    fun detectCharset(bytes: ByteArray): Charset {
        // Explicit BOM checks first
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
            return Charsets.UTF_8
        }
        if (bytes.size >= 2) {
            if (bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) return Charsets.UTF_16LE
            if (bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) return Charsets.UTF_16BE
        }

        if (bytes.none { it == 0.toByte() } && isValidUtf8(bytes)) return Charsets.UTF_8
        val detector = UniversalDetector(null)
        detector.handleData(bytes, 0, minOf(bytes.size, 256 * 1024))
        detector.dataEnd()
        val detected = detector.detectedCharset
        detector.reset()

        if (!detected.isNullOrBlank()) {
            runCatching { return Charset.forName(detected) }
        }

        // Strict UTF-8 validation fallback before assuming Windows-1252
        return if (isValidUtf8(bytes)) Charsets.UTF_8 else Charset.forName("windows-1252")
    }

    fun decodeWithBomStrip(bytes: ByteArray, charset: Charset): String {
        val raw = String(bytes, charset)
        return raw.removePrefix("\uFEFF")
    }

    fun buildReadableLabel(fileName: String, videoStem: String? = null): Pair<String, String?> {
        val stem = fileName.substringBeforeLast('.')
        var remainder = stem
        if (!videoStem.isNullOrBlank() && stem.startsWith(videoStem, ignoreCase = true)) {
            remainder = stem.substring(videoStem.length).trimStart('.', '_', '-', ' ')
        }

        val tokens = remainder
            .split('.', '_', '-', ' ', '(', ')', '[', ']')
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        var matchedLangName: String? = null
        var matchedLangCode: String? = null
        val extras = mutableListOf<String>()

        for (t in tokens) {
            val lower = t.lowercase(Locale.ROOT)
            val mapped = LANGUAGE_MAP[lower]
            if (mapped != null && matchedLangName == null) {
                matchedLangName = mapped.first
                matchedLangCode = mapped.second
            } else {
                when (lower) {
                    "forced" -> extras.add("Forced")
                    "sdh", "cc", "hi" -> extras.add("SDH")
                    "signs", "songs", "signsandsongs" -> extras.add("Signs & Songs")
                    "full" -> extras.add("Full")
                    "commentary" -> extras.add("Commentary")
                }
            }
        }

        val ext = fileName.substringAfterLast('.', "").uppercase(Locale.ROOT)
        val label = when {
            matchedLangName != null && extras.isNotEmpty() -> "$matchedLangName (${extras.distinct().joinToString(", ")})"
            matchedLangName != null -> matchedLangName
            remainder.isNotBlank() && remainder.length <= 36 -> remainder.replace('_', ' ').trim()
            else -> "External ($ext)"
        }
        return label to matchedLangCode
    }

    fun mimeTypeForExtension(ext: String): String = when (ext.lowercase(Locale.ROOT)) {
        "srt" -> "application/x-subrip"
        "vtt" -> "text/vtt"
        "ass", "ssa" -> "text/x-ssa"
        else -> "application/x-subrip"
    }

    fun resolveDisplayName(context: Context, uri: Uri): String {
        if (uri.scheme == "file") return File(uri.path ?: "").name
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull() ?: uri.lastPathSegment ?: "subtitle.srt"
    }

    fun isSubtitleFile(fileName: String): Boolean {
        return fileName.substringAfterLast('.', "").lowercase(Locale.ROOT) in SUB_EXTENSIONS
    }

    private val ROLE_OR_SUB_TAGS = setOf(
        "forced", "sdh", "cc", "hi", "signs", "songs", "signsandsongs",
        "full", "commentary", "default", "srt", "ass", "ssa", "vtt", "sub", "subs", "subrip"
    )
    private val REGION_OR_SCRIPT_TAGS = setOf(
        "us", "uk", "gb", "br", "au", "ca", "mx", "lat",
        "hans", "hant", "simp", "trad", "cn", "tw", "hk", "my", "sg", "jp", "kr"
    )

    private fun matchesVideo(subStem: String, videoStemLower: String, videoEpTag: Pair<Int, Int>?): Boolean {
        val subLower = subStem.lowercase(Locale.ROOT)
        if (subLower == videoStemLower) return true
        // A movie title can be a prefix of its sequel (e.g. Movie.2.en.srt).
        // Require the first suffix token to be a language or subtitle role,
        // then allow regional/script qualifiers (pt-BR, en-US, zh-Hans) or trailing track index.
        if (subLower.startsWith(videoStemLower)) {
            val suffix = subLower.substring(videoStemLower.length)
            if (suffix.firstOrNull() in listOf('.', '_', '-', ' ', '(', '[')) {
                val tags = suffix.split('.', '_', '-', ' ', '(', ')', '[', ']').filter(String::isNotEmpty)
                val first = tags.firstOrNull()
                if (first != null && (first in LANGUAGE_MAP || first in ROLE_OR_SUB_TAGS) &&
                    tags.drop(1).all { tag ->
                        tag in LANGUAGE_MAP || tag in ROLE_OR_SUB_TAGS ||
                            tag in REGION_OR_SCRIPT_TAGS || tag.all(Char::isDigit) && tag.length <= 2
                    }
                ) return true
            }
        }
        if (videoEpTag == null || extractEpisodeTag(subLower) != videoEpTag) return false
        fun title(stem: String) = EPISODE_TAG_REGEX.find(stem)?.let {
            stem.substring(0, it.range.first).replace(Regex("[ ._-]+"), " ").trim()
        }
        val name = title(videoStemLower)
        return !name.isNullOrEmpty() && name == title(subLower)
    }

    private fun extractEpisodeTag(name: String): Pair<Int, Int>? {
        val m = EPISODE_TAG_REGEX.find(name) ?: return null
        val s = (m.groupValues[1].ifEmpty { m.groupValues[3] }).toIntOrNull() ?: return null
        val e = (m.groupValues[2].ifEmpty { m.groupValues[4] }).toIntOrNull() ?: return null
        return s to e
    }

    private fun readBytesFromUri(context: Context, uri: Uri): ByteArray? {
        if (uri.scheme != "file" && uri.scheme != "content") return null
        return context.contentResolver.openInputStream(uri)?.use { input ->
            val bytes = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                if (bytes.size() + count > 16 * 1024 * 1024) return null
                bytes.write(buffer, 0, count)
            }
            bytes.toByteArray()
        }
    }

    private fun isValidUtf8(bytes: ByteArray): Boolean {
        var i = 0
        while (i < bytes.size) {
            val b = bytes[i].toInt() and 0xFF
            val len = when {
                b <= 0x7F -> 1
                b in 0xC2..0xDF -> 2
                b in 0xE0..0xEF -> 3
                b in 0xF0..0xF4 -> 4
                else -> return false
            }
            if (i + len > bytes.size) return false
            for (j in 1 until len) {
                val c = bytes[i + j].toInt() and 0xFF
                if ((c and 0xC0) != 0x80) return false
            }
            i += len
        }
        return true
    }

    private fun sha256Short(input: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input)
        return digest.take(16).joinToString("") { "%02x".format(it) }
    }
}
