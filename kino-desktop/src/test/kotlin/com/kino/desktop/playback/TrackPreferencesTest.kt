package com.kino.desktop.playback

import com.kino.desktop.data.scanner.SubtitleLocator
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TrackPreferencesTest {
    @get:Rule val files = TemporaryFolder()
    private val main = TrackKey("eng", "Full", false, "text/x-ssa", 0, -1)

    @Test fun trackChoiceSurvivesReorderedTracksAndLanguageAliases() {
        val signs = main.copy(label = "Signs")
        val ext = main.copy(external = true, codec = "application/x-subrip")
        val next = listOf(ext, signs, main.copy(language = "en"))
        assertEquals(2, TrackKey.match(next, main.encode()))
        assertEquals(0, TrackKey.match(next, ext.encode()))
        assertEquals(1, TrackKey.match(next, signs.encode()))
        assertEquals(0, TrackKey.match(next, "en-US"))
        assertNull(TrackKey.match(next, "ja"))
        assertNull(TrackKey.match(next, "off"))
    }

    @Test fun anonymousAudioAndChangingSidecarFileNames() {
        val anonymous = TrackKey("", "", false, "audio/aac", 0, 2)
        val second = anonymous.copy(occurrence = 1)
        assertEquals(1, TrackKey.match(listOf(anonymous, second), second.encode()))
        val sidecar = main.copy(language = "", label = "Season 1 E1", external = true)
        assertEquals(1, TrackKey.match(listOf(main, sidecar.copy(label = "Season 1 E2")), sidecar.encode()))
    }

    @Test fun mixedDownloadsDoNotBorrowAnotherShowsSubtitles() {
        val video = files.newFile("Show.S01E02.720p.mkv")
        files.newFile("Show.S01E02.720p.en.srt")
        files.newFile("Another.S01E02.fr.srt")
        val subs = files.newFolder("Subs")
        subs.resolve("Show 1x02.ms.srt").createNewFile()
        subs.resolve("Another.S01E02").mkdir()
        subs.resolve("Another.S01E02/English.ass").createNewFile()
        val nested = files.newFolder("Subtitles", "Show.S01E02")
        nested.resolve("ja.ass").createNewFile()
        val matches = SubtitleLocator.findSidecarFiles(video.path)
        assertEquals(setOf("ms", "ja", "en"), matches.map { it.languageCode }.toSet())
        assertEquals(3, matches.size)

        val movie = files.newFile("Movie.mp4")
        files.newFile("Movie.2.en.srt")
        files.newFile("Movie.en.forced.srt")
        files.newFile("Movie.pt-BR.srt")
        files.newFile("Movie.zh-Hans.srt")
        files.newFile("Movie.en.default.srt")
        files.newFile("Movie.en.1.srt")
        val movieSubs = SubtitleLocator.findSidecarFiles(movie.path).map { it.fileName }.toSet()
        assertEquals(
            setOf("Movie.en.forced.srt", "Movie.pt-BR.srt", "Movie.zh-Hans.srt", "Movie.en.default.srt", "Movie.en.1.srt"),
            movieSubs
        )
    }

    @Test fun overlayOffsetsUseMicrosecondsAndRetainTheTimestampBase() {
        val base = 1_000_000_000_000L
        val now = base + 754_000_000L
        assertEquals(now - 100_000L, subtitleClockUs(now, 100L))
        assertEquals(now + 300_000L, subtitleClockUs(now, -300L))
        // Positive delay near start of stream must not underflow below base into AssHandler's -1 sentinel.
        assertEquals(base, subtitleClockUs(base + 50_000L, 500L))
    }

    @Test fun pcmAdvanceCanBeReversedMidBufferAndReappliedAfterSeek() {
        val timing = PcmDelay()
        assertEquals(-128, timing.adjust(-50, 48000, 128))
        assertEquals(128, timing.adjust(0, 48000, 128))
        assertEquals(2400, timing.adjust(50, 48000, 128))
        assertEquals(0, timing.adjust(50, 48000, 128))
        timing.reset()
        assertEquals(2205, timing.adjust(50, 44100, 128))
    }

    @Test fun doubleGainLimiterIsSymmetricAndBounded() {
        assertEquals(0.4f, softLimit(0.4f), 0f)
        assertTrue(softLimit(2f) in 0.99f..1f)
        assertEquals(-softLimit(2f), softLimit(-2f), 0f)
    }
}
