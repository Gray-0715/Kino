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
}
