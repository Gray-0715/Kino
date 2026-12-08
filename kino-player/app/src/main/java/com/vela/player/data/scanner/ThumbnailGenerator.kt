package com.vela.player.data.scanner

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.anilbeesetti.nextlib.mediainfo.MediaInfoBuilder
import io.github.anilbeesetti.nextlib.mediainfo.MediaThumbnailRetriever
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt
import kotlin.math.sqrt

data class ExtractedThumbnailAndMeta(
    val thumbnailPath: String?,
    val durationMs: Long,
    val width: Int,
    val height: Int,
    val videoCodec: String? = null,
    val audioCodec: String? = null
)

private data class FrameStats(
    val meanLuma: Double,
    val stdDevLuma: Double
) {
    val isRichScene: Boolean
        get() = meanLuma >= 18.0 && stdDevLuma >= 11.0

    val qualityScore: Double
        get() = stdDevLuma * 1.5 + meanLuma.coerceAtMost(140.0) * 0.4
}

/**
 * Extracts clean, non-black, varied mid-episode video thumbnails strictly within 28%–68%
 * of playback duration (seeded deterministically by episode/season/fingerprint so consecutive
 * episodes show distinct scenes instead of identical intro/logo frames), AND captures exact
 * last-stopped frames for in-progress Continue Watching covers.
 *
 * IMPORTANT: NextLib's native C++ frame extractors (`MediaInfo.getFrameAt` and
 * `MediaThumbnailRetriever.getFrameAtTime`) both rescale timestamps using FFmpeg's
 * `AV_TIME_BASE` (1 / 1,000,000 = MICROSECONDS), even though `MediaInfo.getFrameAt`'s
 * Kotlin parameter is named `durationMillis`. Always pass microseconds (`ms * 1000L`)!
 */
@Singleton
class ThumbnailGenerator @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val cacheDir: File by lazy {
        File(context.filesDir, "thumbnails").apply { mkdirs() }
    }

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
        uriString: String,
        filePath: String?,
        knownDurationMs: Long = 0L,
        season: Int? = null,
        episode: Int? = null,
        forceRefresh: Boolean = false
    ): ExtractedThumbnailAndMeta = withContext(Dispatchers.IO) {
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

        val candidateFractions = buildMidEpisodeCandidateFractions(season, episode, fingerprint)
        var durationMs = knownDurationMs
        var width = 0
        var height = 0
        var videoCodec: String? = null
        var audioCodec: String? = null
        var bestBitmap: Bitmap? = null
        var bestScore = -1.0

        // 1. Probe metadata with NextLib FFmpeg MediaInfoBuilder (fast, container-agnostic)
        runCatching {
            val builder = MediaInfoBuilder()
            if (!filePath.isNullOrBlank() && File(filePath).exists()) {
                builder.from(filePath)
            } else {
                builder.from(context, Uri.parse(uriString))
            }
            val info = builder.build()
            if (info != null) {
                try {
                    if (info.duration > 0L) durationMs = info.duration
                    info.videoStream?.let { vs ->
                        width = vs.frameWidth
                        height = vs.frameHeight
                        videoCodec = vs.codecName
                    }
                    audioCodec = info.audioStreams.firstOrNull()?.codecName
                } finally {
                    info.release()
                }
            }
        }

        // 2. Primary frame extraction via NextLib MediaThumbnailRetriever (supports MKV/HEVC/10-bit/AV1,
        // flushes FFmpeg decoder buffers cleanly on every seek, handles rotation, takes MICROSECONDS).
        if (!hasValidCached && durationMs > 0L) {
            runCatching {
                MediaThumbnailRetriever().use { retriever ->
                    if (!filePath.isNullOrBlank() && File(filePath).exists()) {
                        retriever.setDataSource(filePath)
                    } else {
                        retriever.setDataSource(context, Uri.parse(uriString))
                    }
                    for (frac in candidateFractions) {
                        val targetMs = if (durationMs > 4_000L) (durationMs * frac).toLong() else 500L
                        val targetUs = toSeekTimeUs(targetMs)
                        val frame = runCatching { retriever.getFrameAtTime(targetUs) }.getOrNull() ?: continue
                        val stats = analyzeFrame(frame)
                        if (stats.isRichScene) {
                            bestBitmap?.recycle()
                            bestBitmap = frame
                            bestScore = stats.qualityScore
                            break
                        } else if (stats.qualityScore > bestScore) {
                            bestBitmap?.recycle()
                            bestBitmap = frame
                            bestScore = stats.qualityScore
                        } else {
                            frame.recycle()
                        }
                    }
                }
            }
        }

        // 3. Fallback 1: NextLib MediaInfo.getFrameAt(targetUs) — MUST pass MICROSECONDS!
        if (bestBitmap == null && !hasValidCached) {
            runCatching {
                val builder = MediaInfoBuilder()
                if (!filePath.isNullOrBlank() && File(filePath).exists()) {
                    builder.from(filePath)
                } else {
                    builder.from(context, Uri.parse(uriString))
                }
                val info = builder.build()
                if (info != null) {
                    try {
                        if (info.duration > 0L && durationMs <= 0L) durationMs = info.duration
                        for (frac in candidateFractions) {
                            val targetMs = if (durationMs > 4_000L) (durationMs * frac).toLong() else 500L
                            val frame = runCatching { info.getFrameAt(toSeekTimeUs(targetMs)) }.getOrNull() ?: continue
                            val stats = analyzeFrame(frame)
                            if (stats.isRichScene) {
                                bestBitmap?.recycle()
                                bestBitmap = frame
                                bestScore = stats.qualityScore
                                break
                            } else if (stats.qualityScore > bestScore) {
                                bestBitmap?.recycle()
                                bestBitmap = frame
                                bestScore = stats.qualityScore
                            } else {
                                frame.recycle()
                            }
                        }
                    } finally {
                        info.release()
                    }
                }
            }
        }

        // 4. Fallback 2: Platform MediaMetadataRetriever
        if ((bestBitmap == null && !hasValidCached) || durationMs <= 0L) {
            val mmr = MediaMetadataRetriever()
            try {
                if (!filePath.isNullOrBlank() && File(filePath).exists()) {
                    mmr.setDataSource(filePath)
                } else {
                    mmr.setDataSource(context, Uri.parse(uriString))
                }
                if (durationMs <= 0L) {
                    durationMs = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                        ?.toLongOrNull() ?: 0L
                }
                if (width == 0) {
                    width = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                    height = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                }
                if (bestBitmap == null && !hasValidCached) {
                    for (frac in candidateFractions) {
                        val targetMs = if (durationMs > 4_000L) (durationMs * frac).toLong() else 500L
                        val frame = mmr.getFrameAtTime(toSeekTimeUs(targetMs), MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                            ?: continue
                        val stats = analyzeFrame(frame)
                        if (stats.isRichScene) {
                            bestBitmap?.recycle()
                            bestBitmap = frame
                            bestScore = stats.qualityScore
                            break
                        } else if (stats.qualityScore > bestScore) {
                            bestBitmap?.recycle()
                            bestBitmap = frame
                            bestScore = stats.qualityScore
                        } else {
                            frame.recycle()
                        }
                    }
                }
            } catch (_: Throwable) {
                // Corrupt or unsupported file — never crash
            } finally {
                runCatching { mmr.release() }
            }
        }

        var savedPath: String? = outFile.takeIf { it.exists() && it.length() > 1024L }?.absolutePath
        bestBitmap?.let { bmp ->
            try {
                val scaled = scaleDownBitmap(bmp, MAX_THUMB_WIDTH)
                FileOutputStream(outFile).use { fos ->
                    scaled.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, fos)
                }
                if (scaled !== bmp) scaled.recycle()
                savedPath = outFile.absolutePath
                cleanupOldBaseThumbnails(fingerprint, outFile.name)
            } catch (_: Throwable) {
                // Disk error — ignore safely
            } finally {
                bmp.recycle()
            }
        }

        ExtractedThumbnailAndMeta(
            thumbnailPath = savedPath,
            durationMs = durationMs,
            width = width,
            height = height,
            videoCodec = videoCodec,
            audioCodec = audioCodec
        )
    }

    /**
     * Captures the exact frame at the user's last-stopped playback position so the Continue Watching
     * card and active episode row preview the exact scene where playback paused.
     */
    suspend fun captureResumeThumbnail(
        fingerprint: String,
        uriString: String,
        filePath: String?,
        positionMs: Long,
        durationMs: Long = 0L
    ): String? = withContext(Dispatchers.IO) {
        if (positionMs < MIN_RESUME_THUMB_POSITION_MS) return@withContext null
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

        val targetUs = toSeekTimeUs(clampedMs)
        var frame: Bitmap? = null

        // Primary: NextLib MediaThumbnailRetriever (FFmpeg-backed, handles MKV/HEVC/10-bit/AV1)
        runCatching {
            MediaThumbnailRetriever().use { retriever ->
                if (!filePath.isNullOrBlank() && File(filePath).exists()) {
                    retriever.setDataSource(filePath)
                } else {
                    retriever.setDataSource(context, Uri.parse(uriString))
                }
                frame = retriever.getFrameAtTime(targetUs)
            }
        }

        // Fallback 1: NextLib MediaInfo.getFrameAt (microseconds)
        if (frame == null) {
            runCatching {
                val builder = MediaInfoBuilder()
                if (!filePath.isNullOrBlank() && File(filePath).exists()) {
                    builder.from(filePath)
                } else {
                    builder.from(context, Uri.parse(uriString))
                }
                val info = builder.build()
                if (info != null) {
                    try {
                        frame = info.getFrameAt(targetUs)
                    } finally {
                        info.release()
                    }
                }
            }
        }

        // Fallback 2: Platform MediaMetadataRetriever
        if (frame == null) {
            val mmr = MediaMetadataRetriever()
            try {
                if (!filePath.isNullOrBlank() && File(filePath).exists()) {
                    mmr.setDataSource(filePath)
                } else {
                    mmr.setDataSource(context, Uri.parse(uriString))
                }
                frame = mmr.getFrameAtTime(targetUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            } catch (_: Throwable) {
                // Ignore unsupported container
            } finally {
                runCatching { mmr.release() }
            }
        }

        val bmp = frame ?: return@withContext null
        return@withContext try {
            val scaled = scaleDownBitmap(bmp, MAX_RESUME_THUMB_WIDTH)
            val tempFile = File(cacheDir, "${outFile.name}.tmp")
            FileOutputStream(tempFile).use { fos ->
                scaled.compress(Bitmap.CompressFormat.JPEG, RESUME_JPEG_QUALITY, fos)
            }
            if (scaled !== bmp) scaled.recycle()
            if (outFile.exists()) outFile.delete()
            if (tempFile.renameTo(outFile) && outFile.length() > 1024L) {
                cleanupOldResumeThumbnails(fingerprint, keepName = outFile.name)
                outFile.absolutePath
            } else {
                runCatching { tempFile.delete() }
                null
            }
        } catch (_: Throwable) {
            null
        } finally {
            bmp.recycle()
        }
    }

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

    /**
     * Computes mean brightness and standard deviation (contrast) across a sparse 12x12 grid
     * (< 0.2 ms) so dark fades AND flat single-color cards are skipped for rich scenes.
     */
    private fun analyzeFrame(bitmap: Bitmap): FrameStats {
        val w = bitmap.width
        val h = bitmap.height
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
                val pixel = bitmap.getPixel(x, y)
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

    private fun scaleDownBitmap(src: Bitmap, maxWidth: Int): Bitmap {
        if (src.width <= maxWidth) return src
        val ratio = maxWidth.toFloat() / src.width.toFloat()
        val targetH = (src.height * ratio).roundToInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(src, maxWidth, targetH, true)
    }

    companion object {
        const val THUMBNAIL_CACHE_VERSION = 3
        const val MIN_RESUME_THUMB_POSITION_MS = 3_000L
        private const val RESUME_SUFFIX = "_pos_"
        private const val MAX_THUMB_WIDTH = 512
        private const val MAX_RESUME_THUMB_WIDTH = 640
        private const val JPEG_QUALITY = 82
        private const val RESUME_JPEG_QUALITY = 86
        private const val MIN_FRACTION = 0.28
        private const val MAX_FRACTION = 0.68
        private const val FRACTION_SPAN = MAX_FRACTION - MIN_FRACTION
        private const val GOLDEN_RATIO_CONJUGATE = 0.6180339887498949

        /** Converts milliseconds to FFmpeg/Android AV_TIME_BASE microseconds (ms * 1000). */
        internal fun toSeekTimeUs(positionMs: Long): Long = positionMs.coerceAtLeast(0L) * 1_000L

        fun isCurrentVersionPath(path: String?): Boolean {
            return path?.endsWith("_v${THUMBNAIL_CACHE_VERSION}.jpg") == true
        }

        fun isResumeThumbnailPath(path: String?): Boolean {
            return path != null && path.contains(RESUME_SUFFIX) && path.endsWith(".jpg")
        }

        fun resumeThumbnailPositionSec(path: String?): Long? {
            if (!isResumeThumbnailPath(path)) return null
            val fileName = path!!.substringAfterLast('/').substringAfterLast('\\')
            val secStr = fileName.substringAfter(RESUME_SUFFIX, "").removeSuffix(".jpg")
            return secStr.toLongOrNull()
        }

        /**
         * Returns deterministic mid-episode sampling fractions strictly inside [0.28, 0.68]
         * using a golden-ratio low-discrepancy sequence seeded by episode index (or fingerprint
         * for movies) so consecutive episodes show distinct mid-episode scenes instead of intro frames.
         */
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
