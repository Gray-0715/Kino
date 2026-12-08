package com.kino.desktop.data.scanner

import com.kino.desktop.data.local.AppPaths
import com.kino.desktop.playback.LibMpvNative
import com.kino.desktop.playback.MpvEvent
import com.kino.desktop.playback.MpvRenderParam
import com.sun.jna.Memory
import com.sun.jna.Pointer
import com.sun.jna.ptr.PointerByReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam
import kotlin.math.roundToInt
import kotlin.math.sqrt

data class ExtractedThumbnailAndMeta(
    val thumbnailPath: String?,
    val durationMs: Long,
    val width: Int,
    val height: Int,
    val videoCodec: String? = null,
    val audioCodec: String? = null,
    val isHdr: Boolean = false
)

private data class FrameStats(
    val meanLuma: Double,
    val stdDevLuma: Double
) {
    val isRichScene: Boolean get() = meanLuma >= 18.0 && stdDevLuma >= 11.0
    val qualityScore: Double get() = stdDevLuma * 1.5 + meanLuma.coerceAtMost(140.0) * 0.4
}

/**
 * Desktop port of Android Kino's ThumbnailGenerator:
 * - Deterministic golden-ratio mid-episode sampling strictly within 28%–68% (v3)
 * - Luminance + contrast scoring to skip dark/blank frames
 * - Exact last-stopped resume covers (_pos_<sec>.jpg) + clean revert to base _v3.jpg
 * - Uses bundled libmpv-2.dll SW render API (zero external ffmpeg dependency for friends!)
 */
class ThumbnailGenerator(
    private val cacheDir: File = AppPaths.thumbnailsDir
) {
    private val extractMutex = Mutex()

    fun getBaseThumbnailPath(fingerprint: String): String? {
        val f = File(cacheDir, "${fingerprint}_v${THUMBNAIL_CACHE_VERSION}.jpg")
        return f.takeIf { it.exists() && it.length() > 1024L }?.absolutePath
    }

    fun clearResumeThumbnails(fingerprint: String) {
        val prefix = "${fingerprint}${RESUME_SUFFIX}"
        cacheDir.listFiles { _, name -> name.startsWith(prefix) && name.endsWith(".jpg") }
            ?.forEach { runCatching { it.delete() } }
    }

    suspend fun getOrCreateThumbnail(
        fingerprint: String,
        filePath: String?,
        knownDurationMs: Long = 0L,
        season: Int? = null,
        episode: Int? = null,
        forceRefresh: Boolean = false
    ): ExtractedThumbnailAndMeta = withContext(Dispatchers.IO) {
        cacheDir.mkdirs()
        val outFile = File(cacheDir, "${fingerprint}_v${THUMBNAIL_CACHE_VERSION}.jpg")
        val hasValidCached = !forceRefresh && outFile.exists() && outFile.length() > 1024L
        if (hasValidCached && knownDurationMs > 0L) {
            return@withContext ExtractedThumbnailAndMeta(
                thumbnailPath = outFile.absolutePath,
                durationMs = knownDurationMs,
                width = 0,
                height = 0
            )
        }
        if (filePath.isNullOrBlank() || !File(filePath).isFile) {
            return@withContext ExtractedThumbnailAndMeta(null, knownDurationMs, 0, 0)
        }

        val candidateFractions = buildMidEpisodeCandidateFractions(season, episode, fingerprint)
        extractMutex.withLock {
            val probed = probeAndExtractBestFrame(filePath, candidateFractions, MAX_THUMB_WIDTH, needFrame = !hasValidCached)
            var savedPath = outFile.takeIf { it.exists() && it.length() > 1024L }?.absolutePath
            probed.bestImage?.let { img ->
                if (writeJpeg(img, outFile, JPEG_QUALITY)) {
                    savedPath = outFile.absolutePath
                    cleanupOldBaseThumbnails(fingerprint, outFile.name)
                }
            }
            ExtractedThumbnailAndMeta(
                thumbnailPath = savedPath,
                durationMs = probed.durationMs.takeIf { it > 0L } ?: knownDurationMs,
                width = probed.width,
                height = probed.height,
                videoCodec = probed.videoCodec,
                audioCodec = probed.audioCodec,
                isHdr = probed.isHdr
            )
        }
    }

    suspend fun captureResumeThumbnail(
        fingerprint: String,
        filePath: String?,
        positionMs: Long,
        durationMs: Long = 0L
    ): String? = withContext(Dispatchers.IO) {
        if (positionMs < MIN_RESUME_THUMB_POSITION_MS || filePath.isNullOrBlank() || !File(filePath).isFile) {
            return@withContext null
        }
        cacheDir.mkdirs()
        val clampedMs = if (durationMs > 5_000L) {
            positionMs.coerceIn(MIN_RESUME_THUMB_POSITION_MS, (durationMs - 1_500L).coerceAtLeast(MIN_RESUME_THUMB_POSITION_MS))
        } else {
            positionMs.coerceAtLeast(MIN_RESUME_THUMB_POSITION_MS)
        }
        val positionSec = clampedMs / 1000L
        val outFile = File(cacheDir, "${fingerprint}${RESUME_SUFFIX}${positionSec}.jpg")
        if (outFile.exists() && outFile.length() > 1024L) {
            return@withContext outFile.absolutePath
        }

        extractMutex.withLock {
            val img = extractFrameAtMs(filePath, clampedMs, MAX_RESUME_THUMB_WIDTH) ?: return@withLock null
            val tempFile = File(cacheDir, "${outFile.name}.tmp")
            if (writeJpeg(img, tempFile, RESUME_JPEG_QUALITY)) {
                if (outFile.exists()) outFile.delete()
                if (tempFile.renameTo(outFile) || (tempFile.copyTo(outFile, overwrite = true).exists() && tempFile.delete())) {
                    if (outFile.length() > 1024L) {
                        cleanupOldResumeThumbnails(fingerprint, outFile.name)
                        return@withLock outFile.absolutePath
                    }
                }
            }
            runCatching { tempFile.delete() }
            null
        }
    }

    suspend fun extractScrubFrame(filePath: String, positionMs: Long, maxWidth: Int = 320): BufferedImage? =
        withContext(Dispatchers.IO) {
            extractMutex.withLock { extractFrameAtMs(filePath, positionMs, maxWidth) }
        }

    private data class ProbeResult(
        val durationMs: Long = 0L,
        val width: Int = 0,
        val height: Int = 0,
        val videoCodec: String? = null,
        val audioCodec: String? = null,
        val isHdr: Boolean = false,
        val bestImage: BufferedImage? = null
    )

    private fun probeAndExtractBestFrame(
        filePath: String,
        fractions: List<Double>,
        maxWidth: Int,
        needFrame: Boolean
    ): ProbeResult {
        val lib = LibMpvNative.loadOrNull() ?: return ProbeResult()
        val handle = lib.mpv_create() ?: return ProbeResult()
        var renderCtx: Pointer? = null
        try {
            lib.mpv_set_option_string(handle, "vo", "libmpv")
            lib.mpv_set_option_string(handle, "ao", "null")
            lib.mpv_set_option_string(handle, "aid", "no")
            lib.mpv_set_option_string(handle, "sid", "no")
            lib.mpv_set_option_string(handle, "pause", "yes")
            lib.mpv_set_option_string(handle, "hwdec", "no")
            lib.mpv_set_option_string(handle, "hr-seek", "no")
            lib.mpv_set_option_string(handle, "ytdl", "no")
            lib.mpv_set_option_string(handle, "config", "no")
            lib.mpv_set_option_string(handle, "sws-scaler", "fast-bilinear")
            if (lib.mpv_initialize(handle) < 0) return ProbeResult()

            renderCtx = createSwRenderContext(lib, handle) ?: return ProbeResult()
            if (lib.mpv_command(handle, arrayOf("loadfile", filePath, null)) < 0) return ProbeResult()
            if (!waitForEvent(lib, handle, LibMpvNative.MPV_EVENT_FILE_LOADED, 6_000L)) return ProbeResult()

            val durSec = LibMpvNative.getPropDouble(lib, handle, "duration") ?: 0.0
            val durMs = (durSec * 1000.0).toLong().coerceAtLeast(0L)
            val vw = LibMpvNative.getPropLong(lib, handle, "video-params/w")?.toInt() ?: 0
            val vh = LibMpvNative.getPropLong(lib, handle, "video-params/h")?.toInt() ?: 0
            val vcodec = LibMpvNative.getPropString(lib, handle, "video-codec")
            val acodec = LibMpvNative.getPropString(lib, handle, "audio-codec-name")
            val primaries = LibMpvNative.getPropString(lib, handle, "video-params/primaries").orEmpty()
            val gamma = LibMpvNative.getPropString(lib, handle, "video-params/gamma").orEmpty()
            val isHdr = primaries.contains("bt.2020", true) || gamma.contains("pq", true) || gamma.contains("hlg", true)

            if (!needFrame || vw <= 0 || vh <= 0) {
                return ProbeResult(durMs, vw, vh, vcodec, acodec, isHdr, null)
            }

            val dims = computeBoundedDimensions(vw, vh, maxWidth)
                ?: return ProbeResult(durMs, vw, vh, vcodec, acodec, isHdr, null)
            val (targetW, targetH) = dims
            var bestImg: BufferedImage? = null
            var bestScore = -1.0

            for (frac in fractions) {
                val targetSec = if (durSec > 4.0) durSec * frac else 0.5
                lib.mpv_command(handle, arrayOf("seek", String.format(java.util.Locale.US, "%.3f", targetSec), "absolute+keyframes", null))
                waitForEvent(lib, handle, LibMpvNative.MPV_EVENT_PLAYBACK_RESTART, 2_500L)
                val frame = renderSwFrame(lib, renderCtx, targetW, targetH) ?: continue
                val stats = analyzeFrame(frame)
                if (stats.isRichScene) {
                    bestImg = frame
                    break
                } else if (stats.qualityScore > bestScore) {
                    bestImg = frame
                    bestScore = stats.qualityScore
                }
            }
            return ProbeResult(durMs, vw, vh, vcodec, acodec, isHdr, bestImg)
        } catch (_: Throwable) {
            return ProbeResult()
        } finally {
            renderCtx?.let { runCatching { lib.mpv_render_context_free(it) } }
            runCatching { lib.mpv_terminate_destroy(handle) }
        }
    }

    private fun extractFrameAtMs(filePath: String, positionMs: Long, maxWidth: Int): BufferedImage? {
        val lib = LibMpvNative.loadOrNull() ?: return null
        val handle = lib.mpv_create() ?: return null
        var renderCtx: Pointer? = null
        try {
            lib.mpv_set_option_string(handle, "vo", "libmpv")
            lib.mpv_set_option_string(handle, "ao", "null")
            lib.mpv_set_option_string(handle, "aid", "no")
            lib.mpv_set_option_string(handle, "sid", "no")
            lib.mpv_set_option_string(handle, "pause", "yes")
            lib.mpv_set_option_string(handle, "hwdec", "no")
            lib.mpv_set_option_string(handle, "hr-seek", "yes")
            lib.mpv_set_option_string(handle, "config", "no")
            lib.mpv_set_option_string(handle, "start", String.format(java.util.Locale.US, "%.3f", positionMs / 1000.0))
            if (lib.mpv_initialize(handle) < 0) return null

            renderCtx = createSwRenderContext(lib, handle) ?: return null
            if (lib.mpv_command(handle, arrayOf("loadfile", filePath, null)) < 0) return null
            if (!waitForEvent(lib, handle, LibMpvNative.MPV_EVENT_PLAYBACK_RESTART, 5_000L)) return null

            val vw = LibMpvNative.getPropLong(lib, handle, "video-params/w")?.toInt() ?: 0
            val vh = LibMpvNative.getPropLong(lib, handle, "video-params/h")?.toInt() ?: 0
            val (targetW, targetH) = computeBoundedDimensions(vw, vh, maxWidth) ?: return null
            return renderSwFrame(lib, renderCtx, targetW, targetH)
        } catch (_: Throwable) {
            return null
        } finally {
            renderCtx?.let { runCatching { lib.mpv_render_context_free(it) } }
            runCatching { lib.mpv_terminate_destroy(handle) }
        }
    }

    private fun createSwRenderContext(lib: LibMpvNative, handle: Pointer): Pointer? {
        val apiType = Memory(3).apply { setString(0, "sw") }
        @Suppress("UNCHECKED_CAST")
        val params = MpvRenderParam().toArray(2) as Array<MpvRenderParam>
        params[0].type = LibMpvNative.MPV_RENDER_PARAM_API_TYPE
        params[0].data = apiType
        params[1].type = LibMpvNative.MPV_RENDER_PARAM_INVALID
        params[1].data = null
        params.forEach { it.write() }
        val out = PointerByReference()
        val rc = lib.mpv_render_context_create(out, handle, params[0].pointer)
        return if (rc >= 0) out.value else null
    }

    private fun renderSwFrame(lib: LibMpvNative, renderCtx: Pointer, w: Int, h: Int): BufferedImage? {
        if (w <= 0 || h <= 0 || w > MAX_HARD_DIM || h > MAX_HARD_DIM) return null
        val pixelCountLong = runCatching { Math.multiplyExact(w.toLong(), h.toLong()) }.getOrNull() ?: return null
        val strideLong = runCatching { Math.multiplyExact(w.toLong(), 4L) }.getOrNull() ?: return null
        val totalBytes = runCatching { Math.multiplyExact(strideLong, h.toLong()) }.getOrNull() ?: return null
        if (pixelCountLong <= 0L || pixelCountLong > Int.MAX_VALUE.toLong() || totalBytes <= 0L || totalBytes > MAX_FRAME_BYTES) {
            return null
        }
        val buf = Memory(totalBytes)
        val sizeMem = Memory(8).apply {
            setInt(0, w)
            setInt(4, h)
        }
        val fmtMem = Memory(5).apply { setString(0, "bgr0") }
        val strideMem = Memory(8).apply { setLong(0, strideLong) }

        @Suppress("UNCHECKED_CAST")
        val params = MpvRenderParam().toArray(5) as Array<MpvRenderParam>
        params[0].type = LibMpvNative.MPV_RENDER_PARAM_SW_SIZE
        params[0].data = sizeMem
        params[1].type = LibMpvNative.MPV_RENDER_PARAM_SW_FORMAT
        params[1].data = fmtMem
        params[2].type = LibMpvNative.MPV_RENDER_PARAM_SW_STRIDE
        params[2].data = strideMem
        params[3].type = LibMpvNative.MPV_RENDER_PARAM_SW_POINTER
        params[3].data = buf
        params[4].type = LibMpvNative.MPV_RENDER_PARAM_INVALID
        params[4].data = null
        params.forEach { it.write() }

        lib.mpv_render_context_update(renderCtx)
        val rc = lib.mpv_render_context_render(renderCtx, params[0].pointer)
        if (rc < 0) return null

        val pixels = buf.getIntArray(0, w * h)
        val img = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
        img.setRGB(0, 0, w, h, pixels, 0, w)
        return img
    }

    private fun waitForEvent(lib: LibMpvNative, handle: Pointer, targetId: Int, timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val evPtr = lib.mpv_wait_event(handle, 0.05) ?: return false
            val ev = MpvEvent(evPtr)
            if (ev.event_id == targetId) return true
            if (ev.event_id == LibMpvNative.MPV_EVENT_SHUTDOWN || ev.event_id == LibMpvNative.MPV_EVENT_END_FILE) {
                return false
            }
        }
        return false
    }

    private fun analyzeFrame(img: BufferedImage): FrameStats {
        val w = img.width
        val h = img.height
        if (w <= 0 || h <= 0) return FrameStats(0.0, 0.0)
        val stepX = (w / 12).coerceAtLeast(1)
        val stepY = (h / 12).coerceAtLeast(1)
        var sum = 0.0
        var sumSq = 0.0
        var count = 0
        var y = stepY / 2
        while (y < h) {
            var x = stepX / 2
            while (x < w) {
                val pixel = img.getRGB(x, y)
                val r = (pixel shr 16) and 0xFF
                val g = (pixel shr 8) and 0xFF
                val b = pixel and 0xFF
                val luma = 0.299 * r + 0.587 * g + 0.114 * b
                sum += luma
                sumSq += luma * luma
                count++
                x += stepX
            }
            y += stepY
        }
        if (count == 0) return FrameStats(0.0, 0.0)
        val mean = sum / count
        val variance = ((sumSq / count) - (mean * mean)).coerceAtLeast(0.0)
        return FrameStats(meanLuma = mean, stdDevLuma = sqrt(variance))
    }

    private fun writeJpeg(img: BufferedImage, outFile: File, quality: Int): Boolean = runCatching {
        val writer = ImageIO.getImageWritersByFormatName("jpg").next()
        val param = writer.defaultWriteParam.apply {
            compressionMode = ImageWriteParam.MODE_EXPLICIT
            compressionQuality = quality / 100f
        }
        ImageIO.createImageOutputStream(outFile).use { ios ->
            writer.output = ios
            writer.write(null, IIOImage(img, null, null), param)
            writer.dispose()
        }
        outFile.exists() && outFile.length() > 512L
    }.getOrDefault(false)

    private fun cleanupOldBaseThumbnails(fingerprint: String, keepName: String) {
        val legacy = File(cacheDir, "$fingerprint.jpg")
        if (legacy.exists()) runCatching { legacy.delete() }
        cacheDir.listFiles { _, name ->
            name.startsWith("${fingerprint}_v") && name.endsWith(".jpg") && name != keepName
        }?.forEach { runCatching { it.delete() } }
    }

    private fun cleanupOldResumeThumbnails(fingerprint: String, keepName: String) {
        val prefix = "${fingerprint}${RESUME_SUFFIX}"
        cacheDir.listFiles { _, name ->
            name.startsWith(prefix) && name.endsWith(".jpg") && name != keepName
        }?.forEach { runCatching { it.delete() } }
    }

    companion object {
        const val THUMBNAIL_CACHE_VERSION = 3
        const val MIN_RESUME_THUMB_POSITION_MS = 3_000L
        private const val RESUME_SUFFIX = "_pos_"
        private const val MAX_THUMB_WIDTH = 512
        private const val MAX_RESUME_THUMB_WIDTH = 640
        internal const val MAX_HARD_DIM = 1280
        internal const val MAX_FRAME_BYTES = 8L * 1024L * 1024L
        private const val JPEG_QUALITY = 82

        /**
         * Bounds both thumbnail dimensions and total RGBA byte budget using checked arithmetic
         * so malformed video headers (e.g. 1x10,000,000) can never trigger OOM during scanning.
         */
        internal fun computeBoundedDimensions(
            srcW: Int,
            srcH: Int,
            maxWidth: Int,
            maxHeight: Int = MAX_HARD_DIM,
            maxBytes: Long = MAX_FRAME_BYTES
        ): Pair<Int, Int>? {
            if (srcW <= 0 || srcH <= 0 || maxWidth <= 0 || maxHeight <= 0 || maxBytes <= 0L) return null
            // Reject absurd aspect ratios (> 32:1 or < 1:32) from corrupt headers before allocating
            val ratio = maxOf(srcW.toDouble() / srcH.toDouble(), srcH.toDouble() / srcW.toDouble())
            if (!ratio.isFinite() || ratio > 32.0) return null

            val capW = minOf(maxWidth, MAX_HARD_DIM)
            val capH = minOf(maxHeight, MAX_HARD_DIM)
            val scale = minOf(1.0, capW.toDouble() / srcW.toDouble(), capH.toDouble() / srcH.toDouble())
            val outW = (srcW * scale).roundToInt().coerceIn(1, capW)
            val outH = (srcH * scale).roundToInt().coerceIn(1, capH)

            val pixels = runCatching { Math.multiplyExact(outW.toLong(), outH.toLong()) }.getOrNull() ?: return null
            val bytes = runCatching { Math.multiplyExact(pixels, 4L) }.getOrNull() ?: return null
            if (pixels <= 0L || pixels > Int.MAX_VALUE.toLong() || bytes > maxBytes) return null
            return outW to outH
        }
        private const val RESUME_JPEG_QUALITY = 86
        private const val MIN_FRACTION = 0.28
        private const val MAX_FRACTION = 0.68
        private const val FRACTION_SPAN = MAX_FRACTION - MIN_FRACTION
        private const val GOLDEN_RATIO_CONJUGATE = 0.6180339887498949

        internal fun toSeekTimeUs(positionMs: Long): Long = positionMs.coerceAtLeast(0L) * 1_000L

        fun isCurrentVersionPath(path: String?): Boolean =
            path?.endsWith("_v${THUMBNAIL_CACHE_VERSION}.jpg") == true

        fun isResumeThumbnailPath(path: String?): Boolean =
            path != null && path.contains(RESUME_SUFFIX) && path.endsWith(".jpg")

        fun resumeThumbnailPositionSec(path: String?): Long? {
            if (!isResumeThumbnailPath(path)) return null
            val fileName = path!!.substringAfterLast('/').substringAfterLast('\\')
            val secStr = fileName.substringAfter(RESUME_SUFFIX, "").removeSuffix(".jpg")
            return secStr.toLongOrNull()
        }

        internal fun buildMidEpisodeCandidateFractions(
            season: Int?,
            episode: Int?,
            fingerprint: String
        ): List<Double> {
            val seed = if (episode != null && episode > 0) {
                (season ?: 1).coerceAtLeast(0) * 97 + episode
            } else {
                (fingerprint.hashCode() and 0x7FFFFFFF) % 10_000 + 1
            }
            val baseOffset = ((seed * GOLDEN_RATIO_CONJUGATE) % 1.0 + 1.0) % 1.0
            val steps = doubleArrayOf(0.0, 0.27, 0.57, 0.79, 0.14)
            return steps.map { step ->
                val wrapped = (baseOffset + step) % 1.0
                (MIN_FRACTION + wrapped * FRACTION_SPAN).coerceIn(MIN_FRACTION, MAX_FRACTION)
            }
        }
    }
}
