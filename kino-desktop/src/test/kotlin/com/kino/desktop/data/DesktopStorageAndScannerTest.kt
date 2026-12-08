package com.kino.desktop.data

import com.kino.desktop.data.local.KinoDatabase
import com.kino.desktop.data.preferences.UserPreferencesRepository
import com.kino.desktop.data.repository.LibraryRepository
import com.kino.desktop.data.scanner.BackupManager
import com.kino.desktop.data.scanner.LibraryScanner
import com.kino.desktop.data.scanner.ThumbnailGenerator
import com.kino.desktop.domain.logic.ResumePolicy
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import kotlin.system.measureTimeMillis

class DesktopStorageAndScannerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun makeSyntheticVideo(file: File, seed: Int, sizeBytes: Int = 200 * 1024) {
        file.parentFile?.mkdirs()
        val data = ByteArray(sizeBytes)
        val bb = ByteBuffer.wrap(data)
        bb.putInt(0, seed)
        bb.putInt(sizeBytes / 2, seed * 31 + 7)
        bb.putInt(sizeBytes - 8, seed * 17 + 3)
        file.writeBytes(data)
    }

    @Test
    fun renameAndMovePreserveWatchProgressAndAdvanceUpNext() = runTest {
        val dataDir = tempFolder.newFolder("app_data")
        val libDir = tempFolder.newFolder("library")
        val showDir = File(libDir, "Severance").apply { mkdirs() }
        val ep1 = File(showDir, "Severance.S01E01.mkv")
        val ep2 = File(showDir, "Severance.S01E02.mkv")
        makeSyntheticVideo(ep1, seed = 101)
        makeSyntheticVideo(ep2, seed = 202)

        val db = KinoDatabase(File(dataDir, "kino.db"))
        val prefs = UserPreferencesRepository(File(dataDir, "settings.json"))
        prefs.setLibraryFolders(setOf(libDir.absolutePath))
        val thumbs = ThumbnailGenerator(File(dataDir, "thumbs"))
        val scanner = LibraryScanner(db, prefs, thumbs)
        val repo = LibraryRepository(db, prefs, scanner, thumbs, File(dataDir, "posters"))

        assertEquals(2, scanner.scanLibrary(generateThumbnails = false))
        val media1 = db.getAllSnapshot().first { it.episode == 1 }
        val media2 = db.getAllSnapshot().first { it.episode == 2 }

        // Save in-progress bookmark at 12:34 (754_000 ms) of a 45-min episode
        repo.savePlaybackProgress(media1.fingerprint, positionMs = 754_000L, durationMs = 2_700_000L, recordHistory = true)

        // Move and rename episode 1 to a different subfolder!
        val movedDir = File(libDir, "Severance/Season 1").apply { mkdirs() }
        val movedEp1 = File(movedDir, "Severance - S01E01 - Good News About Hell.mkv")
        assertTrue(ep1.renameTo(movedEp1))

        assertEquals(2, scanner.scanLibrary(generateThumbnails = false))
        val progressAfterMove = repo.getProgress(media1.fingerprint)
        assertNotNull(progressAfterMove)
        assertEquals(754_000L, progressAfterMove!!.positionMs)
        assertEquals(
            751_000L, // 3s rewind
            ResumePolicy.computeResumePositionMs(progressAfterMove.positionMs, progressAfterMove.durationMs, 3, false)
        )

        // Finish episode 1 -> Continue Watching hero advances to Up next S1 E2
        repo.savePlaybackProgress(media1.fingerprint, positionMs = 2_690_000L, durationMs = 2_700_000L, ended = true)
        val home = repo.homeLibraryFlow.first()
        assertNotNull(home.heroContinue)
        assertEquals(media2.fingerprint, home.heroContinue!!.fingerprint)
        assertTrue(home.heroContinue!!.isUpNext)

        // Backup & restore JSON round-trip (Android Kino schema v1)
        val backup = BackupManager(db)
        val json = backup.buildBackupJson()
        assertTrue(json.contains("\"schemaVersion\": 1"))

        val db2 = KinoDatabase(File(dataDir, "kino_restored.db"))
        val importedCount = BackupManager(db2).importFromJson(json)
        assertEquals(1, importedCount)
        assertTrue(db2.getProgress(media1.fingerprint)!!.isWatched)

        db.close()
        db2.close()
    }

    @Test
    fun scans1000FilesSmoothly() = runTest {
        val dataDir = tempFolder.newFolder("scale_data")
        val libDir = tempFolder.newFolder("scale_lib")
        for (showIdx in 1..20) {
            val sDir = File(libDir, "Show $showIdx/Season 1").apply { mkdirs() }
            for (ep in 1..50) {
                val f = File(sDir, "Show.$showIdx.S01E${"%02d".format(ep)}.mkv")
                makeSyntheticVideo(f, seed = showIdx * 1000 + ep, sizeBytes = 20 * 1024)
            }
        }
        val db = KinoDatabase(File(dataDir, "kino.db"))
        val prefs = UserPreferencesRepository(File(dataDir, "settings.json"))
        prefs.setLibraryFolders(setOf(libDir.absolutePath))
        val thumbs = ThumbnailGenerator(File(dataDir, "thumbs"))
        val scanner = LibraryScanner(db, prefs, thumbs)

        var count = 0
        val elapsedMs = measureTimeMillis {
            count = scanner.scanLibrary(generateThumbnails = false)
        }
        println("[ScaleTest] Indexed $count files in ${elapsedMs}ms")
        assertEquals(1000, count)
        assertTrue("Expected 1000-file scan under 15s, took ${elapsedMs}ms", elapsedMs < 15_000L)
        db.close()
    }

    @Test
    fun extractsRealMidEpisodeAndResumeThumbnailsViaLibMpv() = runTest {
        val localAppData = System.getenv("LOCALAPPDATA") ?: return@runTest
        val sample = File(localAppData, "kino-desktop-cache/test-media/Kino.Test.S01E01.4K.HEVC10.DTS.mkv")
        if (!sample.isFile) return@runTest
        val thumbDir = tempFolder.newFolder("thumbs")
        val gen = ThumbnailGenerator(thumbDir)
        val res = gen.getOrCreateThumbnail("test_fp_4k", sample.absolutePath, season = 1, episode = 1)
        assertNotNull("Base v3 thumbnail should be created", res.thumbnailPath)
        assertTrue(File(res.thumbnailPath!!).length() > 1024L)
        assertEquals(3840, res.width)
        assertEquals(2160, res.height)
        assertTrue(res.durationMs >= 8_000L)

        val resumeThumb = gen.captureResumeThumbnail("test_fp_4k", sample.absolutePath, positionMs = 4_500L, durationMs = res.durationMs)
        assertNotNull("Resume _pos_ thumbnail should be created", resumeThumb)
        assertTrue(ThumbnailGenerator.isResumeThumbnailPath(resumeThumb))
        assertEquals(4L, ThumbnailGenerator.resumeThumbnailPositionSec(resumeThumb))
    }
}
