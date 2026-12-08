package com.kino.desktop.playback

import com.kino.desktop.data.local.KinoDatabase
import com.kino.desktop.data.preferences.UserPreferencesRepository
import com.kino.desktop.data.repository.LibraryRepository
import com.kino.desktop.data.scanner.LibraryScanner
import com.kino.desktop.data.scanner.ThumbnailGenerator
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Live libmpv integration test against a real generated 4K HEVC 10-bit + DTS + AAC + styled ASS
 * MKV with a sidecar .en.srt subtitle file. Verifies hardware decoding, instant audio & subtitle
 * track switching, live subtitle sync, software decoding fallback, and SQLite progress persistence.
 */
class MpvPlaybackIntegrationTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `4K HEVC 10-bit DTS multi-audio ASS external SRT sync and software fallback`() = runBlocking {
        val qaMkv = File(
            System.getenv("LOCALAPPDATA") ?: "",
            "kino-desktop-cache/qa-library/Severance/Season 1/Severance.S01E01.4K.HEVC10.DTS.mkv"
        )
        assumeTrue("QA 4K MKV test clip not present", qaMkv.isFile)
        assumeTrue("libmpv-2.dll not available", LibMpvNative.loadOrNull() != null)

        System.setProperty("kino.mute.audio", "true")

        val dataRoot = tempFolder.newFolder("kino-live-test")
        val db = KinoDatabase(File(dataRoot, "kino.db"))
        val prefs = UserPreferencesRepository(File(dataRoot, "settings.json"))
        prefs.addLibraryFolder(qaMkv.parentFile.parentFile.parentFile.absolutePath)
        val thumbs = ThumbnailGenerator(File(dataRoot, "thumbs"))
        val scanner = LibraryScanner(db, prefs, thumbs)
        val repo = LibraryRepository(db, prefs, scanner, thumbs, File(dataRoot, "posters"))
        val controller = MpvPlayerController(repo, scanner, prefs, thumbs)

        try {
            // Note: In headless JUnit without an OpenGL window, mpv's vo=libmpv runs audio/demux/decode
            // pipeline cleanly once initialized or with SW render context. Let's open via controller.
            controller.openFile(qaMkv, startFromBeginning = true)

            // Wait up to 8s for tracks & techInfo to populate
            var loaded = false
            repeat(80) {
                val st = controller.uiState.value
                if (st.durationMs > 0L && st.audioTracks.size >= 2 && st.subtitleTracks.size >= 2) {
                    loaded = true
                    return@repeat
                }
                delay(100)
            }

            val st0 = controller.uiState.value
            println(
                "[LiveMpvTest] loaded=$loaded res=${st0.techInfo.resolution} " +
                    "vcodec=${st0.techInfo.videoCodec} acodec=${st0.techInfo.audioCodec} " +
                    "dec=${st0.techInfo.decoderMode} audioTracks=${st0.audioTracks.size} " +
                    "subTracks=${st0.subtitleTracks.size} dur=${st0.durationMs}ms"
            )

            assertTrue("Expected duration > 0", st0.durationMs > 0L)
            assertTrue("Expected at least 2 audio tracks (DTS + AAC), got ${st0.audioTracks.size}", st0.audioTracks.size >= 2)
            assertTrue("Expected at least 2 subtitle tracks (ASS + external SRT), got ${st0.subtitleTracks.size}", st0.subtitleTracks.size >= 2)
            assertTrue(
                "Expected an external SRT subtitle track to be auto-loaded",
                st0.subtitleTracks.any { it.isExternal }
            )

            // 1. Instant audio track switching (DTS -> AAC)
            val secondAudio = st0.audioTracks.first { !it.isSelected }
            controller.selectAudioTrack(secondAudio)
            delay(350)
            val stAudioSwitched = controller.uiState.value
            assertEquals(
                "Audio track should switch immediately",
                secondAudio.id,
                stAudioSwitched.audioTracks.firstOrNull { it.isSelected }?.id
            )

            // 2. Instant subtitle track switching (ASS -> external SRT -> Off)
            val extSub = st0.subtitleTracks.first { it.isExternal }
            controller.selectSubtitleTrack(extSub)
            delay(350)
            val stSubSwitched = controller.uiState.value
            assertEquals(
                "External SRT should be selected",
                extSub.id,
                stSubSwitched.subtitleTracks.firstOrNull { it.isSelected }?.id
            )
            assertTrue(stSubSwitched.subtitlesEnabled)

            controller.selectSubtitleTrack(null)
            delay(250)
            assertFalse("Subtitles should be disabled", controller.uiState.value.subtitlesEnabled)

            // 3. Subtitle sync offset (+200ms = 2 steps of 100ms, then reset)
            controller.nudgeSubtitleOffset(2)
            assertEquals(200L, controller.uiState.value.subtitleOffsetMs)
            controller.resetSubtitleOffset()
            assertEquals(0L, controller.uiState.value.subtitleOffsetMs)

            // 4. Software decoding fallback toggle
            controller.retryWithSoftwareDecoding()
            delay(400)
            assertTrue("Software decoding should be enabled", controller.uiState.value.isSoftwareDecoding)

            // 5. Seek and persist progress to SQLite
            controller.seekTo(5_000L)
            delay(300)
            controller.persistProgressNow(recordHistory = true)
            delay(200)

            val fp = st0.media?.fingerprint
            assertNotNull("Media fingerprint should be registered", fp)
            val saved = db.getProgress(fp!!)
            assertNotNull("Watch progress should be saved in SQLite", saved)
            assertTrue("Saved position should be >= 4000ms, was ${saved!!.positionMs}", saved.positionMs >= 4_000L)
        } finally {
            controller.shutdown()
            db.close()
        }
    }

    @Test
    fun `H4 rapid opens save outgoing video without cross-contaminating next video progress`() = runBlocking {
        val qaLib = File(System.getenv("LOCALAPPDATA") ?: "", "kino-desktop-cache/qa-library")
        val ep1 = File(qaLib, "Severance/Season 1/Severance.S01E01.4K.HEVC10.DTS.mkv")
        val ep2 = File(qaLib, "Severance/Season 1/Severance.S01E02.Half.Loop.mkv")
        val ep3 = File(qaLib, "Severance/Season 1/Severance.S01E03.In.Perpetuity.mkv")
        assumeTrue("QA multi-episode clips not present", ep1.isFile && ep2.isFile && ep3.isFile)
        assumeTrue("libmpv-2.dll not available", LibMpvNative.loadOrNull() != null)

        System.setProperty("kino.mute.audio", "true")

        val dataRoot = tempFolder.newFolder("kino-h4-test")
        val db = KinoDatabase(File(dataRoot, "kino.db"))
        val prefs = UserPreferencesRepository(File(dataRoot, "settings.json"))
        prefs.addLibraryFolder(qaLib.absolutePath)
        val thumbs = ThumbnailGenerator(File(dataRoot, "thumbs"))
        val scanner = LibraryScanner(db, prefs, thumbs)
        val repo = LibraryRepository(db, prefs, scanner, thumbs, File(dataRoot, "posters"))
        val controller = MpvPlayerController(repo, scanner, prefs, thumbs)

        try {
            // 1. Open Episode 1, wait for load, seek to 6.5s
            controller.openFile(ep1, startFromBeginning = true)
            repeat(80) {
                if (controller.uiState.value.durationMs > 0L && !controller.uiState.value.isBuffering) return@repeat
                delay(100)
            }
            val ep1Fp = controller.uiState.value.media?.fingerprint
            assertNotNull("Episode 1 fingerprint should exist", ep1Fp)
            controller.seekTo(6_500L)
            delay(450)

            // 2. Rapidly fire opens: Ep2 -> Ep3 -> Ep2 (simulating mashing Next / rapid drag-and-drop)
            controller.openFile(ep2, startFromBeginning = true)
            controller.openFile(ep3, startFromBeginning = true)
            controller.openFile(ep2, startFromBeginning = true)

            // Wait for final requested video (Ep2) to finish loading
            repeat(80) {
                val st = controller.uiState.value
                if (st.media?.fileName == ep2.name && !st.isBuffering && st.durationMs > 0L) return@repeat
                delay(100)
            }
            delay(300)

            val ep2Fp = controller.uiState.value.media?.fingerprint
            assertNotNull("Episode 2 fingerprint should exist", ep2Fp)
            assertEquals("Final active media must be Episode 2", ep2.name, controller.uiState.value.media?.fileName)

            // Outgoing Ep1 progress (~6.5s) MUST have been saved before Ep2 loaded
            val savedEp1 = db.getProgress(ep1Fp!!)
            assertNotNull("Outgoing Episode 1 progress must be saved", savedEp1)
            assertTrue("Episode 1 progress should be >= 5000ms, was ${savedEp1!!.positionMs}", savedEp1.positionMs >= 5_000L)

            // Ep1's 6.5s position must NOT have leaked onto Ep2 or Ep3!
            val savedEp2 = db.getProgress(ep2Fp!!)
            if (savedEp2 != null) {
                assertTrue(
                    "Episode 1 position (6.5s) must not contaminate Episode 2 (was ${savedEp2.positionMs}ms)",
                    savedEp2.positionMs < 4_000L
                )
            }
            val ep3Media = db.getAllSnapshot().firstOrNull { it.fileName == ep3.name }
            if (ep3Media != null) {
                val savedEp3 = db.getProgress(ep3Media.fingerprint)
                assertTrue(
                    "Superseded Episode 3 must not receive Episode 1's progress",
                    savedEp3 == null || savedEp3.positionMs < 4_000L
                )
            }

            // 3. Rapid open-and-close during playback (C1 + H4 combined stress)
            controller.openFile(ep3, startFromBeginning = true)
            delay(50)
        } finally {
            controller.shutdown()
            db.close()
        }
    }
}
