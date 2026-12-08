package com.kino.desktop.domain.logic

data class EpisodeSnapshot(
    val fingerprint: String,
    val season: Int,
    val episode: Int,
    val positionMs: Long,
    val durationMs: Long,
    val isWatched: Boolean,
    val lastWatchedAtMs: Long,
    val hiddenFromContinue: Boolean = false,
    val episodeEnd: Int = episode
)

sealed interface ContinueTarget {
    val episode: EpisodeSnapshot

    data class InProgress(override val episode: EpisodeSnapshot) : ContinueTarget
    data class UpNext(override val episode: EpisodeSnapshot) : ContinueTarget
}

object ResumePolicy {

    const val DEFAULT_REWIND_SECONDS = 3
    const val DEFAULT_WATCHED_THRESHOLD_PERCENT = 95
    const val DEFAULT_CREDITS_WINDOW_MS = 75_000L // 60-90s credits tail
    const val SHORT_CLIP_CUTOFF_MS = 5 * 60_000L  // Clips under 5 min use % threshold only
    const val ORPHAN_RETENTION_DAYS = 30L
    const val MILLIS_PER_DAY = 24L * 60L * 60L * 1000L

    /**
     * Computes exact seek target on resume, rewinding by [rewindSeconds] for context.
     * Returns 0 if already completed or near the very beginning.
     */
    fun computeResumePositionMs(
        savedPositionMs: Long,
        durationMs: Long,
        rewindSeconds: Int = DEFAULT_REWIND_SECONDS,
        isWatched: Boolean = false
    ): Long {
        if (isWatched || savedPositionMs <= 0L) return 0L
        val clamped = if (durationMs > 0L) savedPositionMs.coerceAtMost(durationMs) else savedPositionMs
        val rewound = clamped - (rewindSeconds.coerceAtLeast(0) * 1000L)
        return rewound.coerceAtLeast(0L)
    }

    /**
     * Returns true when playback reached >= [watchedThresholdPercent]% OR entered the final
     * [creditsWindowMs] of credits (for normal-length episodes/movies >= 5 min).
     */
    fun isConsideredWatched(
        positionMs: Long,
        durationMs: Long,
        watchedThresholdPercent: Int = DEFAULT_WATCHED_THRESHOLD_PERCENT,
        creditsWindowMs: Long = DEFAULT_CREDITS_WINDOW_MS
    ): Boolean {
        if (durationMs <= 0L || positionMs <= 0L) return false
        val percent = (positionMs.toDouble() / durationMs.toDouble()) * 100.0
        if (percent >= watchedThresholdPercent.coerceIn(50, 99)) return true
        if (durationMs >= SHORT_CLIP_CUTOFF_MS && (durationMs - positionMs) <= creditsWindowMs) {
            return true
        }
        return false
    }

    /**
     * Resolves what a series should show on the Continue Watching hero / row:
     * - If the most recently watched episode is in progress -> InProgress(episode).
     * - If it is finished -> UpNext(next ordered episode), or null if it was the finale.
     * - If hidden from Continue Watching -> null.
     */
    fun resolveSeriesContinueTarget(
        episodes: List<EpisodeSnapshot>,
        watchedThresholdPercent: Int = DEFAULT_WATCHED_THRESHOLD_PERCENT
    ): ContinueTarget? {
        if (episodes.isEmpty()) return null
        val ordered = episodes.sortedWith(compareBy<EpisodeSnapshot> { it.season }.thenBy { it.episode })

        val latest = ordered
            .filter { it.lastWatchedAtMs > 0L && !it.hiddenFromContinue && (it.isWatched || it.positionMs > 0) }
            .maxByOrNull { it.lastWatchedAtMs }
            ?: return null

        val finished = latest.isWatched || isConsideredWatched(
            positionMs = latest.positionMs,
            durationMs = latest.durationMs,
            watchedThresholdPercent = watchedThresholdPercent
        )

        if (!finished) {
            return if (latest.positionMs > 0L) ContinueTarget.InProgress(latest) else null
        }

        val next = ordered.firstOrNull {
            follows(latest.season, latest.episodeEnd, it.season, it.episode) &&
                !it.isWatched && !it.hiddenFromContinue &&
                !isConsideredWatched(it.positionMs, it.durationMs, watchedThresholdPercent)
        } ?: return null

        return ContinueTarget.UpNext(next)
    }

    fun follows(season: Int, episodeEnd: Int, candidateSeason: Int, candidateEpisode: Int): Boolean =
        candidateSeason > season || (candidateSeason == season && candidateEpisode > episodeEnd)

    /**
     * Returns whether an orphaned progress entry (for a disappeared file) has exceeded its 30-day grace period.
     */
    fun isOrphanExpired(
        missingSinceMs: Long?,
        nowMs: Long,
        retentionDays: Long = ORPHAN_RETENTION_DAYS
    ): Boolean {
        if (missingSinceMs == null || missingSinceMs <= 0L) return false
        return (nowMs - missingSinceMs) > (retentionDays * MILLIS_PER_DAY)
    }

    /**
     * Formats remaining time concisely for hero/cards, e.g., "23 min left", "1h 12m left", "< 1 min left".
     */
    fun formatRemainingTime(positionMs: Long, durationMs: Long): String {
        val remainingMs = (durationMs - positionMs).coerceAtLeast(0L)
        val totalMinutes = (remainingMs / 60_000L).toInt()
        return when {
            durationMs <= 0L -> ""
            totalMinutes < 1 -> "< 1 min left"
            totalMinutes < 60 -> "$totalMinutes min left"
            else -> {
                val hours = totalMinutes / 60
                val mins = totalMinutes % 60
                if (mins == 0) "${hours}h left" else "${hours}h ${mins}m left"
            }
        }
    }
}
