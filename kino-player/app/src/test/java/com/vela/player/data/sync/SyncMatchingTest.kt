package com.vela.player.data.sync

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncMatchingTest {

    @Test
    fun fallbackKeyMatchesDifferentReleasesOfSameEpisodeOnly() {
        val k1 = SyncMatching.buildFallbackKey(true, "Breaking Bad", 1, 3)
        val k2 = SyncMatching.buildFallbackKey(true, "Breaking.Bad!", 1, 3)
        assertEquals("breaking bad|s1e3", k1)
        assertEquals(k1, k2)

        // Movies and unnumbered files must NEVER produce a fallback key
        assertNull(SyncMatching.buildFallbackKey(false, "Interstellar", null, null))
        assertNull(SyncMatching.buildFallbackKey(false, "Dune", 1, 1))
        assertNull(SyncMatching.buildFallbackKey(true, "Breaking Bad", 1, null))
        assertNull(SyncMatching.buildFallbackKey(true, "A", 1, 1))
    }

    @Test
    fun olderPositionNeverOverwritesNewerState() {
        // Stale server timestamp rejected
        assertFalse(
            SyncMatching.shouldApplyRemoteProgress(
                localPositionMs = 900_000L,
                localIsWatched = false,
                localHasPendingPush = false,
                localKnownServerMs = 5_000L,
                remotePositionMs = 300_000L,
                remoteIsWatched = false,
                remoteServerUpdatedAtMs = 4_999L
            )
        )

        // First sync with local progress already further ahead must not regress
        assertFalse(
            SyncMatching.shouldApplyRemoteProgress(
                localPositionMs = 900_000L,
                localIsWatched = false,
                localHasPendingPush = false,
                localKnownServerMs = 0L,
                remotePositionMs = 450_000L,
                remoteIsWatched = false,
                remoteServerUpdatedAtMs = 10_000L
            )
        )

        // First sync where remote marked episode watched wins
        assertTrue(
            SyncMatching.shouldApplyRemoteProgress(
                localPositionMs = 900_000L,
                localIsWatched = false,
                localHasPendingPush = false,
                localKnownServerMs = 0L,
                remotePositionMs = 2_400_000L,
                remoteIsWatched = true,
                remoteServerUpdatedAtMs = 10_000L
            )
        )

        // Offline conflict: remote further ahead wins, older remote loses
        assertTrue(
            SyncMatching.shouldApplyRemoteProgress(
                localPositionMs = 600_000L,
                localIsWatched = false,
                localHasPendingPush = true,
                localKnownServerMs = 5_000L,
                remotePositionMs = 1_200_000L,
                remoteIsWatched = false,
                remoteServerUpdatedAtMs = 9_000L
            )
        )
        assertFalse(
            SyncMatching.shouldApplyRemoteProgress(
                localPositionMs = 1_200_000L,
                localIsWatched = false,
                localHasPendingPush = true,
                localKnownServerMs = 5_000L,
                remotePositionMs = 600_000L,
                remoteIsWatched = false,
                remoteServerUpdatedAtMs = 9_000L
            )
        )
    }

    @Test
    fun syncWireJsonRoundTrip() {
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val req = SyncRequestBody(
            deviceName = "Galaxy S25",
            sinceServerMs = 123456789L,
            progressUpdates = listOf(
                SyncProgressPayload(
                    fingerprint = "fp_abc1234567",
                    fallbackKey = "the bear|s2e4",
                    positionMs = 420_000L,
                    durationMs = 1_800_000L,
                    isWatched = false,
                    lastPlayedAtMs = 1700000000000L,
                    baseServerUpdatedAtMs = 123456700L
                )
            ),
            seriesOverrides = listOf(
                SyncSeriesOverridePayload(
                    seriesKey = "the bear",
                    customTitle = "The Bear",
                    customCoverChoice = "tmdb",
                    tmdbId = 136315
                )
            )
        )
        val encoded = json.encodeToString(req)
        assertTrue(encoded.contains("\"fallback_key\":\"the bear|s2e4\""))
        assertTrue(encoded.contains("\"since_server_ms\":123456789"))
        val decoded = json.decodeFromString<SyncRequestBody>(encoded)
        assertEquals(req, decoded)
    }
}
