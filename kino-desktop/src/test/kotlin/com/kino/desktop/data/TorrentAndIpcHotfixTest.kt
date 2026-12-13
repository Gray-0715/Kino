package com.kino.desktop.data

import com.kino.desktop.data.preferences.UserPreferencesRepository
import com.kino.desktop.data.torrent.DesktopTorrentEngine
import com.kino.desktop.data.torrent.TorrentSelectionMath
import com.kino.desktop.platform.SingleInstanceBridge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class TorrentAndIpcHotfixTest {

    @Test
    fun extractMagnetTrackersDecodesAndDeduplicates() {
        val magnet = "magnet:?xt=urn:btih:dd8255ecdc7ca55fb0bbf81323d87062db1f6d1c" +
            "&dn=Big+Buck+Bunny" +
            "&tr=udp%3A%2F%2Fexplodie.org%3A6969" +
            "&tr=udp%3A%2F%2Ftracker.opentrackr.org%3A1337" +
            "&tr=udp%3A%2F%2Fexplodie.org%3A6969"
        val trackers = DesktopTorrentEngine.extractMagnetTrackers(magnet)
        assertEquals(
            listOf("udp://explodie.org:6969", "udp://tracker.opentrackr.org:1337"),
            trackers
        )
    }

    @Test
    fun selectedStatsAndSequentialRangesStayStrictlyOnSelectedFiles() {
        val eightHundredMb = 800L * 1024L * 1024L
        val done = 400L * 1024L * 1024L
        val stats = TorrentSelectionMath.computeSelectedStats(
            totalWanted = eightHundredMb,
            totalWantedDone = done,
            selectedFileSizesSum = eightHundredMb,
            downloadRateBps = 20L * 1024L * 1024L
        )
        assertEquals(eightHundredMb, stats.selectedTotalBytes)
        assertEquals(done, stats.selectedDownloadedBytes)
        assertEquals(400L * 1024L * 1024L, stats.remainingBytes)
        assertEquals(0.5f, stats.progress, 0.001f)
        assertEquals(20L, stats.etaSeconds)

        val (head, tail) = TorrentSelectionMath.computeSequentialPieceRanges(
            firstPiece = 20,
            lastPiece = 45,
            numPieces = 200
        )
        assertEquals(20..25, head)
        assertEquals(43..45, tail)

        val enriched = TorrentSelectionMath.appendPublicTrackersToMagnet("magnet:?xt=urn:btih:dd8255ecdc7ca55fb0bbf81323d87062db1f6d1c&dn=Test")
        val extracted = DesktopTorrentEngine.extractMagnetTrackers(enriched)
        assertEquals(TorrentSelectionMath.PUBLIC_TRACKERS.size, extracted.size)
    }

    @Test
    fun singleInstanceBridgeForwardsSameBuildAndQuitsOlderBuild() {
        val tmp = Files.createTempDirectory("kino-ipc-test").toFile()
        val oldBridge = SingleInstanceBridge(tmp)
        val sameMsg = AtomicReference<String?>()
        val sameLatch = CountDownLatch(1)
        val quitLatch = CountDownLatch(1)
        try {
            oldBridge.startServer(buildId = "1.1.1-old") { msg ->
                if (msg == "QUIT_FOR_UPGRADE") {
                    oldBridge.close()
                    quitLatch.countDown()
                } else {
                    sameMsg.set(msg)
                    sameLatch.countDown()
                }
            }
            // Same build forwards payload and returns true
            val forwarded = SingleInstanceBridge(tmp).coordinateWithExistingInstance("1.1.1-old", "TORRENT:magnet:?xt=123")
            assertTrue("Same build should forward to running instance", forwarded)
            assertTrue(sameLatch.await(2, TimeUnit.SECONDS))
            assertEquals("TORRENT:magnet:?xt=123", sameMsg.get())

            // Different build sends QUIT_FOR_UPGRADE, waits for exit, and returns false to take over
            val shouldExit = SingleInstanceBridge(tmp).coordinateWithExistingInstance("1.1.2-new", "FOCUS")
            assertFalse("Newer build must take over instead of exiting", shouldExit)
            assertTrue("Old instance must receive QUIT_FOR_UPGRADE", quitLatch.await(2, TimeUnit.SECONDS))
        } finally {
            oldBridge.close()
            tmp.deleteRecursively()
        }
    }

    @Test
    fun liveBigBuckBunnyDownloadViaDesktopTorrentEngine() = runBlocking {
        if (System.getenv("KINO_LIVE_TORRENT_TEST") != "1") return@runBlocking
        val tmp = Files.createTempDirectory("kino-live-bt").toFile()
        val settingsFile = File(tmp, "settings.json")
        val torrentsDir = File(tmp, "torrents")
        val saveDir = File(tmp, "downloads").apply { mkdirs() }
        val prefs = UserPreferencesRepository(settingsFile)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val engine = DesktopTorrentEngine(prefs, scope, onLibraryNeedsScan = {}, torrentsDir = torrentsDir)
        try {
            engine.startAsync()
            repeat(150) {
                if (engine.stats.value.engineReady) return@repeat
                delay(100)
            }
            assertTrue("Engine must start cleanly (err=${engine.stats.value.engineError})", engine.stats.value.engineReady)

            val magnet = "magnet:?xt=urn:btih:dd8255ecdc7ca55fb0bbf81323d87062db1f6d1c&dn=Big+Buck+Bunny" +
                "&tr=udp%3A%2F%2Fexplodie.org%3A6969" +
                "&tr=udp%3A%2F%2Ftracker.opentrackr.org%3A1337" +
                "&tr=udp%3A%2F%2Ftracker.coppersurfer.tk%3A6969"
            val preview = engine.inspectMagnet(magnet).getOrThrow()
            // Select ONLY the video file(s) from the multi-file Big Buck Bunny torrent to verify partial selection
            val videoFiles = preview.files.filter { it.isVideo }
            val selected = if (videoFiles.isNotEmpty()) videoFiles.map { it.index }.toSet()
            else preview.files.filter { !it.isDangerous }.map { it.index }.toSet()
            val expectedSelectedBytes = preview.files.filter { it.index in selected }.sumOf { it.sizeBytes }

            val hash = engine.startDownload(preview, selected, saveDir, autoSort = false, sequential = true).getOrThrow()

            var peakRate = 0L
            var maxPeers = 0
            var maxDht = 0L
            var watchNowUnlocked = false
            var observedTotalBytes = 0L
            repeat(22) {
                delay(1000)
                val item = engine.torrents.value.firstOrNull { it.infoHash == hash }
                val st = engine.stats.value
                if (item != null) {
                    peakRate = maxOf(peakRate, item.downloadRateBps)
                    maxPeers = maxOf(maxPeers, item.peers)
                    observedTotalBytes = item.totalBytes
                    if (item.canWatchNow) watchNowUnlocked = true
                }
                maxDht = maxOf(maxDht, st.dhtNodes)
            }

            val diag = engine.getDiagnostics(hash)
            println(diag.formatReport())
            val sessionStats = engine.stats.value
            println("Session stats: port=${sessionStats.listenPort}, reachable=${sessionStats.portReachable}, seeds=${sessionStats.totalSeeds}, peers=${sessionStats.totalPeers}, peakRate=$peakRate B/s, watchNowUnlocked=$watchNowUnlocked")

            assertTrue("Trackers must be preserved on magnet torrent (got ${diag.trackers.size})", diag.trackers.size >= 2)
            assertTrue("Save path must be writable", diag.savePathWritable)
            assertTrue("DHT nodes should bootstrap > 0 (got $maxDht)", maxDht > 0L)
            assertTrue("Sequential flag must be active", diag.flagsSummary.contains("SEQUENTIAL"))
            assertTrue("Selected files must have priority > 0", diag.filePriorities.any { it.priorityValue > 0 })
            if (preview.files.size > selected.size) {
                assertTrue("Unselected files must have priority 0 (IGNORE)", diag.filePriorities.any { it.priorityValue == 0 })
                assertEquals("Displayed totalBytes must equal selected files size, not full torrent", expectedSelectedBytes, observedTotalBytes)
            }
            assertTrue("Peak download rate should exceed 250 KB/s (got $peakRate B/s, maxPeers=$maxPeers)", peakRate > 250_000L)

            // Verify toggling sequential OFF clears SEQUENTIAL flag cleanly
            engine.setSequential(hash, false)
            delay(800)
            assertFalse("Sequential OFF must clear SEQUENTIAL flag", engine.getDiagnostics(hash).flagsSummary.contains("SEQUENTIAL"))

            // Verify changing file selection on an active torrent works
            val filesBefore = engine.getTorrentFiles(hash)
            assertTrue("getTorrentFiles should return torrent files", filesBefore.isNotEmpty())
            val allSafe = filesBefore.filter { !it.isDangerous }.map { it.index }.toSet()
            engine.updateFileSelection(hash, allSafe).getOrThrow()
            delay(800)
            val filesAfter = engine.getTorrentFiles(hash)
            assertEquals("All safe files should now be selected", allSafe.size, filesAfter.count { it.selected })

            // Verify pause & resume transitions cleanly
            engine.pause(hash)
            delay(1500)
            assertEquals("PAUSED", engine.getDiagnostics(hash).let { if (it.flagsSummary.contains("PAUSED")) "PAUSED" else it.state })
            engine.resume(hash)
            delay(1500)
            assertFalse("Resume must clear PAUSED flag", engine.getDiagnostics(hash).flagsSummary.contains("PAUSED"))
        } finally {
            engine.shutdownBlocking()
            scope.cancel()
            tmp.deleteRecursively()
        }
    }
}
