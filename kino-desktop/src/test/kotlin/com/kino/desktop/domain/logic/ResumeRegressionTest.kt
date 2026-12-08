package com.kino.desktop.domain.logic

import org.junit.Assert.*
import org.junit.Test

class ResumeRegressionTest {
    private fun episode(number: Int) =
        EpisodeSnapshot("ep-$number", 1, number, 0, 3_600_000, false, 0)

    @Test fun seasonResumesAtTwelveThirtyOneEvenIfAnotherEpisodeWasOnlyPrepared() {
        val season = (10 downTo 1).map {
            when (it) {
                4 -> episode(it).copy(positionMs = 754_000, lastWatchedAtMs = 5)
                5 -> episode(it).copy(lastWatchedAtMs = 6)
                else -> episode(it)
            }
        }
        val resumed = (ResumePolicy.resolveSeriesContinueTarget(season) as ContinueTarget.InProgress).episode
        assertEquals(4, resumed.episode)
        assertEquals(751_000L, ResumePolicy.computeResumePositionMs(resumed.positionMs, resumed.durationMs))
    }

    @Test fun upNextSkipsAlternateEncodesOverlapsAndWatchedFiles() {
        val episodes = listOf(
            episode(1).copy(episodeEnd = 2, isWatched = true, lastWatchedAtMs = 9),
            episode(1).copy(fingerprint = "alternate"),
            episode(2), episode(3).copy(isWatched = true),
            episode(4).copy(hiddenFromContinue = true), episode(5)
        )
        assertEquals(5, (ResumePolicy.resolveSeriesContinueTarget(episodes) as ContinueTarget.UpNext).episode.episode)
        assertNull(ResumePolicy.resolveSeriesContinueTarget(episodes.dropLast(1)))
    }

    @Test fun creditsBoundaryAndUnknownDuration() {
        assertFalse(ResumePolicy.isConsideredWatched(524_999, 600_000))
        assertTrue(ResumePolicy.isConsideredWatched(525_000, 600_000))
        assertFalse(ResumePolicy.isConsideredWatched(754_000, 0))
        assertEquals(751_000L, ResumePolicy.computeResumePositionMs(754_000, 0))
    }
}
