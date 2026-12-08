package com.kino.desktop.playback

import kotlin.math.abs

/**
 * Pure utility for subtitle sync offset clamping, formatting, and timestamp shifting
 * (supports SRT, VTT, and ASS timecodes).
 */
object SubtitleOffsetHelper {

    const val STEP_MS = 100L
    const val MIN_OFFSET_MS = -30_000L
    const val MAX_OFFSET_MS = 30_000L

    fun nudge(currentOffsetMs: Long, deltaSteps: Int): Long {
        return (currentOffsetMs + deltaSteps * STEP_MS).coerceIn(MIN_OFFSET_MS, MAX_OFFSET_MS)
    }

    fun formatOffset(offsetMs: Long): String {
        if (offsetMs == 0L) return "0.0 s"
        val sign = if (offsetMs > 0L) "+" else "−"
        val seconds = abs(offsetMs) / 1000.0
        return if (abs(offsetMs) < 1000L) {
            "$sign${abs(offsetMs)} ms"
        } else {
            String.format(java.util.Locale.US, "%s%.1f s", sign, seconds)
        }
    }

    /**
     * Shifts ASS dialogue start/end timestamps (H:MM:SS.cc) by [offsetMs].
     * Clamps shifted timestamps at 0:00:00.00 so no negative timecodes are produced.
     */
    fun shiftAssContent(assText: String, offsetMs: Long): String {
        if (offsetMs == 0L) return assText
        return assText.lineSequence().joinToString("\n") { line ->
            if (!line.startsWith("Dialogue:", ignoreCase = true)) {
                line
            } else {
                val parts = line.split(',', limit = 4)
                if (parts.size < 4) line else {
                    val startMs = parseAssTimeMs(parts[1].trim())
                    val endMs = parseAssTimeMs(parts[2].trim())
                    if (startMs == null || endMs == null) {
                        line
                    } else {
                        val newStart = formatAssTimeMs((startMs + offsetMs).coerceAtLeast(0L))
                        val newEnd = formatAssTimeMs((endMs + offsetMs).coerceAtLeast(0L))
                        "${parts[0]},$newStart,$newEnd,${parts[3]}"
                    }
                }
            }
        }
    }

    fun parseAssTimeMs(time: String): Long? {
        val m = Regex("""^(\d+):(\d{2}):(\d{2})\.(\d{2})$""").matchEntire(time) ?: return null
        val h = m.groupValues[1].toLong()
        val min = m.groupValues[2].toLong()
        val sec = m.groupValues[3].toLong()
        val cs = m.groupValues[4].toLong()
        return ((h * 3600 + min * 60 + sec) * 1000L) + (cs * 10L)
    }

    fun formatAssTimeMs(ms: Long): String {
        val clamped = ms.coerceAtLeast(0L)
        val totalCs = clamped / 10L
        val cs = totalCs % 100
        val totalSec = totalCs / 100
        val sec = totalSec % 60
        val totalMin = totalSec / 60
        val min = totalMin % 60
        val h = totalMin / 60
        return String.format(java.util.Locale.US, "%d:%02d:%02d.%02d", h, min, sec, cs)
    }
}
