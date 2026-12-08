package com.kino.desktop.data.torrent

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class TorrentAutoSorterAndSafetyTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `season pack sorts into Series Show Season XX`() {
        val libRoot = tempFolder.newFolder("Library")
        val files = listOf(
            TorrentFileEntry("Breaking.Bad.S01.1080p.BluRay/Breaking.Bad.S01E01.1080p.mkv", 1_500_000_000L),
            TorrentFileEntry("Breaking.Bad.S01.1080p.BluRay/Breaking.Bad.S01E02.1080p.mkv", 1_450_000_000L),
            TorrentFileEntry("Breaking.Bad.S01.1080p.BluRay/Breaking.Bad.S01E03.1080p.mkv", 1_480_000_000L),
            TorrentFileEntry("Breaking.Bad.S01.1080p.BluRay/sample.mkv", 15_000_000L)
        )
        val plan = TorrentAutoSorter.planSort("Breaking.Bad.S01.1080p.BluRay", files, libRoot)
        assertEquals(AutoSortStatus.SORTED, plan.status)
        val expected = File(File(File(libRoot, "Series"), "Breaking Bad"), "Season 01")
        assertEquals(expected.canonicalPath, plan.targetStorageDir.canonicalPath)
    }

    @Test
    fun `multi-season pack sorts under Series Show`() {
        val libRoot = tempFolder.newFolder("LibraryMulti")
        val files = listOf(
            TorrentFileEntry("Severance.Complete/S01/Severance.S01E01.mkv", 1_200_000_000L),
            TorrentFileEntry("Severance.Complete/S02/Severance.S02E01.mkv", 1_300_000_000L)
        )
        val plan = TorrentAutoSorter.planSort("Severance.Complete", files, libRoot)
        assertEquals(AutoSortStatus.SORTED, plan.status)
        val expected = File(File(libRoot, "Series"), "Severance")
        assertEquals(expected.canonicalPath, plan.targetStorageDir.canonicalPath)
    }

    @Test
    fun `single movie sorts into Movies`() {
        val libRoot = tempFolder.newFolder("LibraryMovies")
        val files = listOf(
            TorrentFileEntry("Dune.Part.Two.2024.2160p.WEB-DL.mkv", 8_500_000_000L),
            TorrentFileEntry("Dune.Part.Two.2024.en.srt", 120_000L)
        )
        val plan = TorrentAutoSorter.planSort("Dune.Part.Two.2024.2160p.WEB-DL", files, libRoot)
        assertEquals(AutoSortStatus.SORTED, plan.status)
        assertEquals(File(libRoot, "Movies").canonicalPath, plan.targetStorageDir.canonicalPath)
    }

    @Test
    fun `low confidence or non-video pack routes to _Unsorted`() {
        val libRoot = tempFolder.newFolder("LibraryUnsorted")
        val gibberish = listOf(
            TorrentFileEntry("VID_20250101.mp4", 400_000_000L)
        )
        val plan1 = TorrentAutoSorter.planSort("VID_20250101", gibberish, libRoot)
        assertEquals(AutoSortStatus.UNSORTED, plan1.status)
        assertEquals(File(libRoot, "_Unsorted").canonicalPath, plan1.targetStorageDir.canonicalPath)

        val noVideo = listOf(TorrentFileEntry("readme.txt", 1024L))
        val plan2 = TorrentAutoSorter.planSort("DocsPack", noVideo, libRoot)
        assertEquals(AutoSortStatus.UNSORTED, plan2.status)
        assertEquals(File(libRoot, "_Unsorted").canonicalPath, plan2.targetStorageDir.canonicalPath)
    }

    @Test
    fun `collision with existing entry creates unique folder instead of overwriting`() {
        val libRoot = tempFolder.newFolder("LibraryCollision")
        val movies = File(libRoot, "Movies").apply { mkdirs() }
        File(movies, "Inception.2010.1080p.mkv").writeText("existing")

        val files = listOf(TorrentFileEntry("Inception.2010.1080p.mkv", 2_000_000_000L))
        val plan = TorrentAutoSorter.planSort("Inception.2010.1080p.mkv", files, libRoot)
        assertEquals(AutoSortStatus.SORTED, plan.status)
        assertNotEquals(movies.canonicalPath, plan.targetStorageDir.canonicalPath)
        assertTrue(plan.targetStorageDir.parentFile.canonicalPath == movies.canonicalPath)
        assertTrue(plan.targetStorageDir.name.contains("(2)"))
    }

    @Test
    fun `dangerous executable extensions are flagged`() {
        val paths = listOf(
            "Show/Show.S01E01.mkv",
            "Show/CodecInstaller.exe",
            "Show/run_me.bat",
            "Show/payload.ps1",
            "Show/player.apk",
            "Show/subs.srt"
        )
        val flagged = TorrentSafety.findDangerousFiles(paths)
        assertEquals(4, flagged.size)
        assertTrue(flagged.any { it.endsWith(".exe") })
        assertTrue(flagged.any { it.endsWith(".bat") })
        assertTrue(flagged.any { it.endsWith(".ps1") })
        assertTrue(flagged.any { it.endsWith(".apk") })
    }

    @Test
    fun `magnet uri hash and display name parsing`() {
        val magnet = "magnet:?xt=urn:btih:0123456789ABCDEF0123456789ABCDEF01234567&dn=Big+Buck+Bunny+1080p"
        assertEquals("0123456789abcdef0123456789abcdef01234567", DesktopTorrentEngine.extractMagnetHash(magnet))
        assertEquals("Big Buck Bunny 1080p", DesktopTorrentEngine.extractMagnetDisplayName(magnet))
    }
}
