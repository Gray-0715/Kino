package com.kino.desktop.playback

import java.util.Locale
import kotlin.math.abs
import kotlin.math.tanh
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

// Stored in the existing per-series preference strings. Legacy language
// codes still work. Numeric media IDs can change from one episode to the next.
@Serializable
internal data class TrackKey(
    val language: String,
    val label: String,
    val external: Boolean,
    val codec: String,
    val role: Int,
    val channels: Int,
    val occurrence: Int = 0
) {
    fun encode(): String = Json.encodeToString(serializer(), this)

    companion object {
        fun match(keys: List<TrackKey>, preference: String?): Int? {
            if (preference.isNullOrBlank()) return null
            if (!preference.startsWith("{")) {
                return keys.indices.firstOrNull { i ->
                    val key = keys[i]
                    localeCode(key.language) == localeCode(preference) ||
                        key.label.equals(preference, ignoreCase = true)
                }
            }
            val wanted = runCatching { Json.decodeFromString(serializer(), preference) }.getOrNull()
                ?: return null
            val ranked = keys.indices.filter { i ->
                val key = keys[i]
                when {
                    wanted.language.isNotEmpty() -> localeCode(key.language) == localeCode(wanted.language)
                    wanted.external -> key.external
                    else -> key.language.isEmpty() && !key.external
                }
            }.groupBy { i ->
                val key = keys[i]
                (if (key.external == wanted.external) 32 else 0) +
                    (if (key.label == wanted.label) 16 else 0) +
                    (if (key.role == wanted.role) 8 else 0) +
                    (if (key.language == wanted.language) 4 else 0) +
                    (if (key.codec == wanted.codec) 2 else 0) +
                    (if (key.channels == wanted.channels) 1 else 0)
            }
            val best = ranked[ranked.keys.maxOrNull() ?: return null].orEmpty()
            return best.getOrNull(wanted.occurrence) ?: best.firstOrNull()
        }

        private fun localeCode(value: String): String {
            val code = value.lowercase(Locale.ROOT).substringBefore('-')
            return runCatching { Locale.forLanguageTag(code).getISO3Language() }.getOrNull()
                ?.takeIf { it.isNotEmpty() } ?: code
        }
    }
}

private const val ASS_RENDERER_BASE_US = 1_000_000_000_000L

internal fun subtitleClockUs(positionUs: Long, delayMs: Long): Long {
    val shifted = positionUs - delayMs * 1_000L
    // AssRenderer subtracts 1e12 us and treats videoTime = -1 as reset; keep >= base when in stream.
    return if (positionUs >= ASS_RENDERER_BASE_US) shifted.coerceAtLeast(ASS_RENDERER_BASE_US)
    else shifted.coerceAtLeast(0L)
}

// Count the actual frames inserted/dropped so reversing a partially
// consumed advance never inserts or drops samples twice.
internal class PcmDelay {
    private var applied = 0

    fun adjust(delayMs: Long, sampleRate: Int, available: Int): Int {
        val target = (sampleRate * delayMs / 1000L).toInt()
        val change = (target - applied).coerceAtLeast(-available)
        applied += change
        return change
    }

    fun reset() {
        applied = 0
    }
}

internal fun softLimit(x: Float): Float {
    val threshold = 0.75f
    if (abs(x) <= threshold) return x
    val excess = (abs(x) - threshold) / (1f - threshold)
    val peak = threshold + (1f - threshold) * tanh(excess.toDouble()).toFloat()
    return if (x >= 0f) peak else -peak
}
