package com.kino.desktop.domain

import com.kino.desktop.data.scanner.SubtitleLocator
import com.kino.desktop.data.scanner.VideoFingerprinter
import com.kino.desktop.domain.parser.FilenameParser
import com.kino.desktop.domain.parser.FolderSequenceResolver
import com.kino.desktop.domain.parser.RawVideoFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Verifies real FFmpeg-generated test clips (4K HEVC 10-bit DTS, multi-track MKV,
 * sidecar SRT/Subs, gibberish filenames, 0-byte/corrupt files) and 1,000-file library scale.
 */
class RealMediaAndScaleTest {

    @Test
    fun parsesAndBenchmarks2000FileLibraryUnder2500ms() {
        val files = buildList {
            for (s in 1..20) {
                for (e in 1..50) {
                    add(
                        RawVideoFile(
                            id = "std_${s}_$e",
                            fileName = "Series.Title.$s.S%02dE%02d.1080p.WEB-DL.x265-GRP.mkv".format(s, e),
                            parentPath = "/storage/emulated/0/Download/Series $s",
                            parentFolderName = "Series $s",
                            grandParentFolderName = "Download"
                        )
                    )
                }
            }
            for (g in 1..20) {
                for (e in 1..25) {
                    add(
                        RawVideoFile(
                            id = "gib_${g}_$e",
                            fileName = "x9a2_%02d_rip_%04x.mkv".format(e, (g * 31 + e) * 17),
                            parentPath = "/storage/emulated/0/Download/Anime_$g",
                            parentFolderName = "Anime_$g",
                            grandParentFolderName = "Download"
                        )
                    )
                }
            }
            for (m in 1..500) {
                add(
                    RawVideoFile(
                        id = "mov_$m",
                        fileName = "Cinema.Film.$m.${1980 + (m % 45)}.2160p.BluRay.x265.mkv",
                        parentPath = "/storage/emulated/0/Movies",
                        parentFolderName = "Movies",
                        grandParentFolderName = "0"
                    )
                )
            }
        }
        assertEquals(2000, files.size)

        val startNs = System.nanoTime()
        val resolved = FolderSequenceResolver.resolveAll(files)
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L

        println("Resolved 2,000 names in $elapsedMs ms")
        assertEquals(2000, resolved.size)
        assertTrue("2,000-file parse/sequence resolution should be fast (< 2500ms), took ${elapsedMs}ms", elapsedMs < 2500L)
        assertEquals(1500, resolved.count { it.parsed.isSeries })
        assertEquals(500, resolved.count { !it.parsed.isSeries })
    }

    @Test
    fun verifiesGeneratedFfmpegTestClipsIfPresent() {
        // Project root relative to module dir
        val testMediaDir = listOf(File("test-media"), File("../test-media"))
            .firstOrNull { it.exists() && it.isDirectory }
            ?: run { org.junit.Assume.assumeTrue("No local clips", false); return }

        // 1. Corrupt 0-byte file safely returns null fingerprint (never crashes)
        val zeroByte = File(testMediaDir, "Movies/Corrupt.ZeroByte.mkv")
        org.junit.Assume.assumeTrue("Missing local fixture", zeroByte.exists())
        if (zeroByte.exists()) {
            assertNull(VideoFingerprinter.fingerprintFile(zeroByte))
        }

        // 2. Real 4K HEVC 10-bit DTS MKV fingerprints cleanly & parses as Movie "Interstellar" (2014)
        val hevcDts = File(testMediaDir, "Movies/Interstellar.2014.2160p.HEVC.10bit.DTS.mkv")
        org.junit.Assume.assumeTrue("Missing local fixture", hevcDts.exists())
        if (hevcDts.exists()) {
            val fp = VideoFingerprinter.fingerprintFile(hevcDts)
            assertNotNull(fp)
            val parsed = FilenameParser.parse(hevcDts.name, parentFolderName = "Movies")
            assertFalse(parsed.isSeries)
            assertEquals("Interstellar", parsed.displayTitle)
            assertEquals(2014, parsed.year)
        }

        // 3. Game of Thrones S01E02 auto-discovers BOTH same-folder .en.srt AND Subs/ .ms.srt
        val gotEp2 = File(testMediaDir, "Game of Thrones/Game.of.Thrones.S01E02.The.Kingsroad.1080p.mkv")
        org.junit.Assume.assumeTrue("Missing local fixture", gotEp2.exists())
        if (gotEp2.exists()) {
            val subs = SubtitleLocator.findSidecarFiles(gotEp2.absolutePath, season = 1, episode = 2)
            val langs = subs.mapNotNull { it.languageCode }.toSet()
            assertTrue("Expected auto-detected English sidecar, found $subs", "en" in langs)
            assertTrue("Expected auto-detected Malay Subs/ sidecar, found $subs", "ms" in langs)
        }

        // 4. Mystery Anime gibberish clips resolve into Season 1 Ep 1, 2, 3 in strict sequence
        val animeDir = File(testMediaDir, "Mystery Anime")
        org.junit.Assume.assumeTrue("Missing local fixture", animeDir.exists())
        if (animeDir.exists()) {
            val raw = animeDir.listFiles()?.filter { it.extension == "mkv" }?.map { f ->
                RawVideoFile(f.name, f.name, animeDir.absolutePath, animeDir.name, "Download", f.lastModified())
            }.orEmpty()
            assertEquals(3, raw.size)
            if (raw.size == 3) {
                val resolved = FolderSequenceResolver.resolveAll(raw).associateBy { it.raw.fileName }
                assertEquals(1, resolved["x8f2k_01_hd_991a.mkv"]!!.parsed.episode)
                assertEquals(2, resolved["x8f2k_02_hd_44b2.mkv"]!!.parsed.episode)
                assertEquals(3, resolved["x8f2k_03_hd_cc10.mkv"]!!.parsed.episode)
            }
        }
    }
}
