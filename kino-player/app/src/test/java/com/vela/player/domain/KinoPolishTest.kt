package com.vela.player.domain

import com.vela.player.data.repository.LibraryRepository
import com.vela.player.data.scanner.ThumbnailGenerator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class KinoPolishTest {

    @Test
    fun midEpisodeThumbnailsStayWithin28To68PercentAndVaryAcrossEpisodes() {
        val primaryFractions = (1..10).map { ep ->
            val candidates = ThumbnailGenerator.buildMidEpisodeCandidateFractions(
                season = 1,
                episode = ep,
                fingerprint = "fp_$ep"
            )
            assertTrue("Expected multiple fallback candidates", candidates.size >= 4)
            assertTrue(
                "All candidates for S1E$ep must stay inside [0.28, 0.68]: $candidates",
                candidates.all { it in 0.28..0.68 }
            )
            // Deterministic across calls
            assertEquals(
                candidates,
                ThumbnailGenerator.buildMidEpisodeCandidateFractions(1, ep, "fp_$ep")
            )
            candidates.first()
        }

        // Every episode 1..10 picks a distinct scene and adjacent episodes jump noticeably
        assertEquals(10, primaryFractions.map { (it * 1000).toInt() }.distinct().size)
        for (i in 0 until primaryFractions.lastIndex) {
            val gap = abs(primaryFractions[i + 1] - primaryFractions[i])
            assertTrue("Adjacent episodes ${i + 1} and ${i + 2} should not grab the same spot (gap=$gap)", gap >= 0.08)
        }

        // Movies (no episode index) still stay strictly in [0.28, 0.68]
        val movieFractions = ThumbnailGenerator.buildMidEpisodeCandidateFractions(null, null, "movie_fp_interstellar")
        assertTrue(movieFractions.all { it in 0.28..0.68 })
        assertTrue(ThumbnailGenerator.isCurrentVersionPath("/data/files/thumbnails/abc_v${ThumbnailGenerator.THUMBNAIL_CACHE_VERSION}.jpg"))
        assertFalse(ThumbnailGenerator.isCurrentVersionPath("/data/files/thumbnails/abc_v2.jpg"))
        assertFalse(ThumbnailGenerator.isCurrentVersionPath("/data/files/thumbnails/abc.jpg"))
    }

    @Test
    fun thumbnailSeekTimeUsesMicrosecondsAndResumeThumbPathsParseCleanly() {
        // 14 minutes in ms -> 840,000,000 us (guards against the 1000x ms-vs-us bug)
        assertEquals(840_000_000L, ThumbnailGenerator.toSeekTimeUs(14 * 60_000L))
        // 30 minutes in ms -> 1,800,000,000 us
        assertEquals(1_800_000_000L, ThumbnailGenerator.toSeekTimeUs(30 * 60_000L))
        assertEquals(0L, ThumbnailGenerator.toSeekTimeUs(-500L))

        val resumePath = "/data/user/0/com.vela.player/files/thumbnails/fp123_pos_842.jpg"
        assertTrue(ThumbnailGenerator.isResumeThumbnailPath(resumePath))
        assertEquals(842L, ThumbnailGenerator.resumeThumbnailPositionSec(resumePath))

        val basePath = "/data/user/0/com.vela.player/files/thumbnails/fp123_v${ThumbnailGenerator.THUMBNAIL_CACHE_VERSION}.jpg"
        assertFalse(ThumbnailGenerator.isResumeThumbnailPath(basePath))
        assertNull(ThumbnailGenerator.resumeThumbnailPositionSec(basePath))
    }

    @Test
    fun seriesDetailBackdropFollowsStrictCustomThenTmdbThenLocalFramePriority() {
        val custom = "/data/files/posters/got_custom_123.jpg"
        val tmdbBackdrop = "/data/files/tmdb_cache/got_backdrop.jpg"
        val tmdbPoster = "/data/files/tmdb_cache/got_poster.jpg"
        val localThumb = "/data/files/thumbnails/ep1_v2.jpg"
        val allExist: (String) -> Boolean = { true }

        // 1. User custom cover always wins over TMDB backdrop, TMDB poster, and local frame
        assertEquals(
            custom,
            LibraryRepository.resolveSeriesDetailBackdrop(
                customPosterUri = custom,
                tmdbId = 1399,
                seriesBackdropPath = tmdbBackdrop,
                seriesPosterPath = tmdbPoster,
                fallbackFramePath = localThumb,
                fileExists = allExist
            )
        )

        // 2. Without custom cover, TMDB backdrop wins over TMDB poster & local frame
        assertEquals(
            tmdbBackdrop,
            LibraryRepository.resolveSeriesDetailBackdrop(
                customPosterUri = null,
                tmdbId = 1399,
                seriesBackdropPath = tmdbBackdrop,
                seriesPosterPath = tmdbPoster,
                fallbackFramePath = localThumb,
                fileExists = allExist
            )
        )

        // 3. Without TMDB backdrop (e.g. only TMDB poster fetched while backdropPath still holds old local frame), TMDB poster wins over local frame
        assertEquals(
            tmdbPoster,
            LibraryRepository.resolveSeriesDetailBackdrop(
                customPosterUri = null,
                tmdbId = 1399,
                seriesBackdropPath = localThumb,
                seriesPosterPath = tmdbPoster,
                fallbackFramePath = localThumb,
                fileExists = allExist
            )
        )

        // 4. Without custom cover or TMDB artwork, falls back cleanly to local video frame
        assertEquals(
            localThumb,
            LibraryRepository.resolveSeriesDetailBackdrop(
                customPosterUri = null,
                tmdbId = null,
                seriesBackdropPath = null,
                seriesPosterPath = null,
                fallbackFramePath = localThumb,
                fileExists = allExist
            )
        )

        // 5. If custom cover file was deleted, degrades gracefully to TMDB backdrop
        assertEquals(
            tmdbBackdrop,
            LibraryRepository.resolveSeriesDetailBackdrop(
                customPosterUri = custom,
                tmdbId = 1399,
                seriesBackdropPath = tmdbBackdrop,
                seriesPosterPath = tmdbPoster,
                fallbackFramePath = localThumb,
                fileExists = { it != custom }
            )
        )
    }
}
