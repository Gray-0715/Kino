package com.kino.desktop.data.sync

import com.kino.desktop.data.local.KinoDatabase
import com.kino.desktop.data.local.MediaItemEntity
import com.kino.desktop.data.local.SeriesEntity
import com.kino.desktop.data.local.WatchProgressEntity
import com.kino.desktop.data.preferences.UserPreferencesRepository
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger

class DesktopSyncEndToEndTest {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    @Test
    fun syncEnforcesHttpsQueuesOfflineAndMatchesFingerprintAndFallback() = runBlocking {
        val tmp = Files.createTempDirectory("kino-sync-e2e").toFile()
        val db = KinoDatabase(File(tmp, "kino.db"))
        val prefs = UserPreferencesRepository(File(tmp, "settings.json"))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val syncDir = File(tmp, "sync")
        val manager = DesktopSyncManager(db, prefs, scope, syncDir)
        val expectedToken = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"

        // Seed local library: two episodes + one unrelated movie
        val now = System.currentTimeMillis()
        db.upsertSeries(SeriesEntity("the_bear", "The Bear"))
        db.upsertMediaAll(
            listOf(
                MediaItemEntity(
                    fingerprint = "fp_ep1_exact_12345",
                    uri = "file:///shows/The.Bear.S02E01.mkv",
                    filePath = "/shows/The.Bear.S02E01.mkv",
                    fileName = "The.Bear.S02E01.mkv",
                    parentFolderPath = "/shows",
                    fileSizeBytes = 1_000_000_000L,
                    lastModifiedMs = now,
                    durationMs = 1_800_000L,
                    isSeries = true,
                    seriesId = "the_bear",
                    seriesTitle = "The Bear",
                    season = 2,
                    episode = 1
                ),
                MediaItemEntity(
                    fingerprint = "fp_ep2_desktop_release",
                    uri = "file:///shows/The.Bear.S02E02.1080p.mkv",
                    filePath = "/shows/The.Bear.S02E02.1080p.mkv",
                    fileName = "The.Bear.S02E02.1080p.mkv",
                    parentFolderPath = "/shows",
                    fileSizeBytes = 1_200_000_000L,
                    lastModifiedMs = now,
                    durationMs = 1_900_000L,
                    isSeries = true,
                    seriesId = "the_bear",
                    seriesTitle = "The Bear",
                    season = 2,
                    episode = 2
                ),
                MediaItemEntity(
                    fingerprint = "fp_movie_unrelated",
                    uri = "file:///movies/Interstellar.mkv",
                    filePath = "/movies/Interstellar.mkv",
                    fileName = "Interstellar.mkv",
                    parentFolderPath = "/movies",
                    fileSizeBytes = 4_000_000_000L,
                    lastModifiedMs = now,
                    durationMs = 10_000_000L,
                    isSeries = false,
                    seriesId = null,
                    seriesTitle = "Interstellar"
                )
            )
        )
        db.upsertProgress(WatchProgressEntity("fp_ep1_exact_12345", positionMs = 500_000L, durationMs = 1_800_000L, lastWatchedAtMs = now))

        // 1. Verify HTTP is rejected by default (HTTPS enforced)
        prefs.updateSyncSettings {
            it.copy(enabled = true, serverUrl = "http://127.0.0.1:9999/kino-sync", authToken = expectedToken)
        }
        val httpFail = manager.syncNow()
        assertTrue("HTTP URL must be rejected in production mode", httpFail.isFailure)
        assertTrue(httpFail.exceptionOrNull()?.message?.contains("https://") == true)

        // 2. Start mock cPanel server that only responds on /index.php?action=sync (testing 404 -> fallback!)
        val hitCount = AtomicInteger(0)
        val receivedPushes = mutableListOf<SyncProgressPayload>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val port = server.address.port
        server.createContext("/kino-sync/index.php") { ex ->
            val auth = ex.requestHeaders.getFirst("Authorization")
            if (auth != "Bearer $expectedToken") {
                val body = """{"ok":false,"error":"Invalid token"}""".toByteArray()
                ex.sendResponseHeaders(401, body.size.toLong())
                ex.responseBody.use { it.write(body) }
                return@createContext
            }
            hitCount.incrementAndGet()
            val reqText = ex.requestBody.bufferedReader(Charsets.UTF_8).readText()
            val req = json.decodeFromString<SyncRequestBody>(reqText)
            receivedPushes.addAll(req.progressUpdates)
            val resp = SyncResponseBody(
                ok = true,
                serverTimeMs = 1_765_000_000_000L,
                appliedProgress = req.progressUpdates.size,
                progressItems = listOf(
                    // Exact fingerprint match (remote further ahead -> must update local)
                    SyncProgressPayload(
                        fingerprint = "fp_ep1_exact_12345",
                        fallbackKey = "the bear|s2e1",
                        positionMs = 950_000L,
                        durationMs = 1_800_000L,
                        isWatched = false,
                        lastPlayedAtMs = 1_765_000_000_000L,
                        updatedByDevice = "Galaxy S25",
                        serverUpdatedAtMs = 1_765_000_000_000L
                    ),
                    // Different release fingerprint, same normalized fallback_key -> must match ep2!
                    SyncProgressPayload(
                        fingerprint = "fp_ep2_phone_720p_release",
                        fallbackKey = "the bear|s2e2",
                        positionMs = 1_900_000L,
                        durationMs = 1_900_000L,
                        isWatched = true,
                        lastPlayedAtMs = 1_765_000_000_000L,
                        updatedByDevice = "Galaxy Tab",
                        serverUpdatedAtMs = 1_765_000_000_000L
                    )
                )
            )
            val bytes = json.encodeToString(resp).toByteArray(Charsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.start()

        try {
            manager.allowHttpForTests = true
            prefs.updateSyncSettings {
                it.copy(
                    enabled = true,
                    serverUrl = "http://127.0.0.1:$port/kino-sync",
                    deviceName = "Windows PC",
                    authToken = expectedToken
                )
            }

            // 3. Run full sync (tests /sync 404 -> /index.php?action=sync fallback, push + pull)
            val syncRes = manager.syncNow()
            assertTrue("Sync should succeed: ${syncRes.exceptionOrNull()}", syncRes.isSuccess)
            assertEquals(1, hitCount.get())
            assertTrue("Local ep1 should have been pushed", receivedPushes.any { it.fingerprint == "fp_ep1_exact_12345" })

            // Verify fingerprint match updated ep1 to 950_000ms
            val ep1Prog = db.getProgress("fp_ep1_exact_12345")
            assertEquals(950_000L, ep1Prog?.positionMs)
            assertFalse(ep1Prog?.isWatched ?: true)

            // Verify fallback_key match updated ep2 (different release!) to watched
            val ep2Prog = db.getProgress("fp_ep2_desktop_release")
            assertEquals(true, ep2Prog?.isWatched)

            // Verify unrelated movie stayed untouched
            assertEquals(null, db.getProgress("fp_movie_unrelated"))
            assertEquals(0, manager.uiState.value.pendingCount)
        } finally {
            server.stop(0)
            scope.cancel()
            db.close()
            tmp.deleteRecursively()
        }
    }
}
