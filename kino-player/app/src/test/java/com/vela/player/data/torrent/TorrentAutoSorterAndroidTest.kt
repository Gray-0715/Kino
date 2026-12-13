package com.vela.player.data.torrent

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class TorrentAutoSorterAndroidTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun seasonPackSortsIntoSeriesShowSeason() {
        val libRoot = tempFolder.newFolder("Library")
        val files = listOf(
            TorrentFileEntry("The.Bear.S02/The.Bear.S02E01.1080p.mkv", 1_100_000_000L),
            TorrentFileEntry("The.Bear.S02/The.Bear.S02E02.1080p.mkv", 1_150_000_000L)
        )
        val plan = TorrentAutoSorter.planSort("The.Bear.S02", files, libRoot)
        assertEquals(AutoSortStatus.SORTED, plan.status)
        val expected = File(File(File(libRoot, "Series"), "The Bear"), "Season 02")
        assertEquals(expected.canonicalPath, plan.targetStorageDir.canonicalPath)
    }

    @Test
    fun lowConfidenceGoesToUnsorted() {
        val libRoot = tempFolder.newFolder("LibraryU")
        val files = listOf(TorrentFileEntry("VID_99212.mp4", 350_000_000L))
        val plan = TorrentAutoSorter.planSort("VID_99212", files, libRoot)
        assertEquals(AutoSortStatus.UNSORTED, plan.status)
        assertEquals(File(libRoot, "_Unsorted").canonicalPath, plan.targetStorageDir.canonicalPath)
    }

    @Test
    fun dangerousFilesAreFlagged() {
        val flagged = TorrentSafety.findDangerousFiles(
            listOf("Movie/Movie.2025.mkv", "Movie/install.apk", "Movie/crack.exe", "Movie/run.sh")
        )
        assertEquals(3, flagged.size)
    }

    @Test
    fun selectedStatsUseOnlySelectedFileSizeNotFullTorrentSize() {
        val eightHundredMb = 800L * 1024L * 1024L
        val downloaded = 200L * 1024L * 1024L
        val speed = 10L * 1024L * 1024L // 10 MB/s
        val stats = TorrentSelectionMath.computeSelectedStats(
            totalWanted = eightHundredMb,
            totalWantedDone = downloaded,
            selectedFileSizesSum = eightHundredMb,
            downloadRateBps = speed
        )
        assertEquals(eightHundredMb, stats.selectedTotalBytes)
        assertEquals(downloaded, stats.selectedDownloadedBytes)
        assertEquals(600L * 1024L * 1024L, stats.remainingBytes)
        assertEquals(0.25f, stats.progress, 0.001f)
        assertEquals(60L, stats.etaSeconds)
    }

    @Test
    fun sequentialPieceRangesStayStrictlyInsideSelectedFile() {
        val (head, tail) = TorrentSelectionMath.computeSequentialPieceRanges(
            firstPiece = 100,
            lastPiece = 140,
            numPieces = 500
        )
        assertEquals(100..105, head)
        assertEquals(138..140, tail)
        assertTrue(head.first >= 100 && head.last <= 140)
        assertTrue(tail.first >= 100 && tail.last <= 140)

        // Tiny file spanning 2 pieces never bleeds into neighbors
        val (smallHead, smallTail) = TorrentSelectionMath.computeSequentialPieceRanges(
            firstPiece = 50,
            lastPiece = 51,
            numPieces = 100
        )
        assertEquals(50..51, smallHead)
        assertEquals(50..51, smallTail)
    }

    @Test
    fun publicTrackersAppendedWithoutDuplicates() {
        val magnet = "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567&dn=Test&tr=udp%3A%2F%2Ftracker.opentrackr.org%3A1337%2Fannounce"
        val enriched = TorrentSelectionMath.appendPublicTrackersToMagnet(magnet)
        val extracted = AndroidTorrentEngine.extractMagnetTrackers(enriched)
        assertTrue(extracted.size >= TorrentSelectionMath.PUBLIC_TRACKERS.size)
        assertEquals(extracted.distinct().size, extracted.size)
    }
}
