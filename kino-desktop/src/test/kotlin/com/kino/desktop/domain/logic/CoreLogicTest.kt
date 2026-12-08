package com.kino.desktop.domain.logic

import com.kino.desktop.data.scanner.SubtitleLocator
import com.kino.desktop.data.scanner.VideoFingerprinter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.Charset

class CoreLogicTest {

    @Test
    fun resumeRewindComputesExpectedStartSecond() {
        // 12:34 = 754_000 ms; 3s rewind -> 12:31 = 751_000 ms
        assertEquals(751_000L, ResumePolicy.computeResumePositionMs(754_000L, 3_600_000L, rewindSeconds = 3))
        // Near start clamps cleanly to 0
        assertEquals(0L, ResumePolicy.computeResumePositionMs(2_000L, 3_600_000L, rewindSeconds = 5))
        // Completed episode restarts at 0
        assertEquals(0L, ResumePolicy.computeResumePositionMs(3_550_000L, 3_600_000L, rewindSeconds = 3, isWatched = true))
        // 0s rewind returns exact saved position
        assertEquals(754_000L, ResumePolicy.computeResumePositionMs(754_000L, 3_600_000L, rewindSeconds = 0))
    }

    @Test
    fun watchedDetectionRespectsThresholdAndCreditsWindow() {
        val hourMs = 3_600_000L
        assertFalse(ResumePolicy.isConsideredWatched(3_000_000L, hourMs, 95))
        // 95% of 60 min = 57 min
        assertTrue(ResumePolicy.isConsideredWatched(3_420_000L, hourMs, 95))
        // Inside final 75s credits window of a 45-min episode
        val ep45 = 45 * 60_000L
        assertTrue(ResumePolicy.isConsideredWatched(ep45 - 60_000L, ep45, 95))
        // Short 60s test clip should NOT trigger credits window at 10s
        assertFalse(ResumePolicy.isConsideredWatched(10_000L, 60_000L, 95))
        assertTrue(ResumePolicy.isConsideredWatched(58_000L, 60_000L, 95))
    }

    @Test
    fun seriesContinueTargetTransitionsFromInProgressToUpNextToDone() {
        val ep1 = EpisodeSnapshot("fp1", 1, 1, 1_200_000L, 3_000_000L, isWatched = false, lastWatchedAtMs = 100L)
        val ep2 = EpisodeSnapshot("fp2", 1, 2, 0L, 3_000_000L, isWatched = false, lastWatchedAtMs = 0L)
        val ep3 = EpisodeSnapshot("fp3", 1, 3, 0L, 3_000_000L, isWatched = false, lastWatchedAtMs = 0L)

        // In progress on S1E1
        val t1 = ResumePolicy.resolveSeriesContinueTarget(listOf(ep3, ep1, ep2))
        assertTrue(t1 is ContinueTarget.InProgress)
        assertEquals("fp1", t1!!.episode.fingerprint)

        // Finished S1E1 -> Up Next S1E2
        val ep1Done = ep1.copy(positionMs = 2_950_000L, isWatched = true, lastWatchedAtMs = 200L)
        val t2 = ResumePolicy.resolveSeriesContinueTarget(listOf(ep3, ep1Done, ep2))
        assertTrue(t2 is ContinueTarget.UpNext)
        assertEquals("fp2", t2!!.episode.fingerprint)

        // Finished last episode S1E3 -> leaves Continue Watching row (null)
        val ep3Done = ep3.copy(positionMs = 3_000_000L, isWatched = true, lastWatchedAtMs = 500L)
        val t3 = ResumePolicy.resolveSeriesContinueTarget(listOf(ep1Done, ep2.copy(isWatched = true), ep3Done))
        assertNull(t3)
    }

    @Test
    fun orphanRetentionKeepsProgressFor30Days() {
        val now = 1_700_000_000_000L
        assertFalse(ResumePolicy.isOrphanExpired(now - 29 * ResumePolicy.MILLIS_PER_DAY, now))
        assertTrue(ResumePolicy.isOrphanExpired(now - 31 * ResumePolicy.MILLIS_PER_DAY, now))
    }

    @Test
    fun fingerprinterIsStableAcrossIdenticalContentAndSensitiveToEdits() {
        val payloadA = ByteArray(200_000) { (it % 251).toByte() }
        val payloadACopy = payloadA.copyOf()
        val payloadTailChanged = payloadA.copyOf().apply { this[lastIndex - 5] = 99 }
        val payloadDifferentSize = ByteArray(200_001) { (it % 251).toByte() }

        val fp1 = VideoFingerprinter.fingerprintBytes(payloadA)
        val fp2 = VideoFingerprinter.fingerprintBytes(payloadACopy)
        val fp3 = VideoFingerprinter.fingerprintBytes(payloadTailChanged)
        val fp4 = VideoFingerprinter.fingerprintBytes(payloadDifferentSize)

        assertEquals(fp1, fp2)
        assertNotEquals(fp1, fp3)
        assertNotEquals(fp1, fp4)
    }

    @Test
    fun subtitleLocatorParsesLanguageLabelsAndDetectsEncodings() {
        assertEquals("English" to "en", SubtitleLocator.buildReadableLabel("Show.S01E01.en.srt", "Show.S01E01"))
        assertEquals("Malay" to "ms", SubtitleLocator.buildReadableLabel("Show.S01E01.ms.srt", "Show.S01E01"))
        assertEquals("English (SDH)" to "en", SubtitleLocator.buildReadableLabel("Movie.eng.sdh.srt", "Movie"))
        assertEquals("Japanese (Forced)" to "ja", SubtitleLocator.buildReadableLabel("Anime.jpn.forced.ass", "Anime"))

        // UTF-8 with BOM
        val utf8Bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "Hello world".toByteArray(Charsets.UTF_8)
        assertEquals("Hello world", SubtitleLocator.decodeWithBomStrip(utf8Bom, SubtitleLocator.detectCharset(utf8Bom)))

        // UTF-16LE with BOM
        val utf16Le = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + "Subtitle line".toByteArray(Charsets.UTF_16LE)
        assertEquals(Charsets.UTF_16LE, SubtitleLocator.detectCharset(utf16Le))
        assertEquals("Subtitle line", SubtitleLocator.decodeWithBomStrip(utf16Le, Charsets.UTF_16LE))

        // GBK Chinese text
        val gbkBytes = "这是一段中文字幕，测试自动编码检测功能。".toByteArray(Charset.forName("GB18030"))
        val detected = SubtitleLocator.detectCharset(gbkBytes)
        val decoded = SubtitleLocator.decodeWithBomStrip(gbkBytes, detected)
        assertTrue("Expected Chinese characters decoded cleanly, got: $decoded", decoded.contains("字幕"))
    }

    @Test
    fun subtitleOffsetNudgeFormattingAndAssShiftingWork() {
        assertEquals(100L, com.kino.desktop.playback.SubtitleOffsetHelper.nudge(0L, 1))
        assertEquals(-200L, com.kino.desktop.playback.SubtitleOffsetHelper.nudge(0L, -2))
        assertEquals("0.0 s", com.kino.desktop.playback.SubtitleOffsetHelper.formatOffset(0L))
        assertEquals("+200 ms", com.kino.desktop.playback.SubtitleOffsetHelper.formatOffset(200L))
        assertEquals("−1.5 s", com.kino.desktop.playback.SubtitleOffsetHelper.formatOffset(-1500L))

        val sampleAss = "Dialogue: 0,0:00:02.00,0:00:05.50,Default,,0,0,0,,Hello"
        val shifted = com.kino.desktop.playback.SubtitleOffsetHelper.shiftAssContent(sampleAss, 500L)
        assertEquals("Dialogue: 0,0:00:02.50,0:00:06.00,Default,,0,0,0,,Hello", shifted)
    }
}
