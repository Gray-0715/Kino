package com.kino.desktop.domain.parser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 55+ real-world filename, folder, special, anime, multi-episode, movie,
 * and gibberish-sequence test cases.
 */
class FilenameParserTest {

    @Test
    fun parsesStandardSeriesFilenames() {
        data class Case(
            val file: String,
            val parent: String? = null,
            val grand: String? = null,
            val expectedSeries: String,
            val expectedSeason: Int,
            val expectedEpisode: Int,
            val expectedEnd: Int? = null,
            val expectedYear: Int? = null,
            val expectedEpTitle: String? = null
        )

        val cases = listOf(
            Case("Show.Name.S01E03.1080p.WEB-DL.x265-GROUP.mkv", expectedSeries = "Show Name", expectedSeason = 1, expectedEpisode = 3),
            Case("Game.of.Thrones.S01E01.Winter.Is.Coming.1080p.BluRay.x265-RARBG.mkv", expectedSeries = "Game of Thrones", expectedSeason = 1, expectedEpisode = 1, expectedEpTitle = "Winter Is Coming"),
            Case("Game.of.Thrones.S01E10.Fire.and.Blood.2160p.UHD.BluRay.HEVC.10bit-GROUP.mkv", expectedSeries = "Game of Thrones", expectedSeason = 1, expectedEpisode = 10, expectedEpTitle = "Fire and Blood"),
            Case("Show Name - 1x05.mkv", expectedSeries = "Show Name", expectedSeason = 1, expectedEpisode = 5),
            Case("Breaking.Bad.3x12.Half.Measures.720p.BluRay.x264.mkv", expectedSeries = "Breaking Bad", expectedSeason = 3, expectedEpisode = 12, expectedEpTitle = "Half Measures"),
            Case("The.Mandalorian.S02E08.HDR10.2160p.DSNP.WEB-DL.DDP5.1.Atmos.H.265-NTb.mkv", expectedSeries = "The Mandalorian", expectedSeason = 2, expectedEpisode = 8),
            Case("Show.Name.2019.S01E01.1080p.WEB-DL.mkv", expectedSeries = "Show Name", expectedSeason = 1, expectedEpisode = 1, expectedYear = 2019),
            Case("The.Flash.2014.S03E05.Monster.1080p.HDTV.x264.mkv", expectedSeries = "The Flash", expectedSeason = 3, expectedEpisode = 5, expectedYear = 2014, expectedEpTitle = "Monster"),
            Case("Battlestar.Galactica.(2004).S01E01.33.BluRay.mkv", expectedSeries = "Battlestar Galactica", expectedSeason = 1, expectedEpisode = 1, expectedYear = 2004),
            Case("Severance.S01E01-E02.1080p.ATVP.WEB-DL.mkv", expectedSeries = "Severance", expectedSeason = 1, expectedEpisode = 1, expectedEnd = 2),
            Case("Lost.S01E01E02.Pilot.720p.BluRay.mkv", expectedSeries = "Lost", expectedSeason = 1, expectedEpisode = 1, expectedEnd = 2),
            Case("Friends.S04E23-24.The.One.With.Ross.Wedding.mkv", expectedSeries = "Friends", expectedSeason = 4, expectedEpisode = 23, expectedEnd = 24),
            Case("Office.2x01-02.Double.mkv", expectedSeries = "Office", expectedSeason = 2, expectedEpisode = 1, expectedEnd = 2),
            Case("[SubsPlease] Frieren - 12 (1080p) [A1B2C3D4].mkv", expectedSeries = "Frieren", expectedSeason = 1, expectedEpisode = 12),
            Case("[Erai-raws] Jujutsu Kaisen - 04 [1080p][Multiple Subtitle].mkv", expectedSeries = "Jujutsu Kaisen", expectedSeason = 1, expectedEpisode = 4),
            Case("[Judas] Attack on Titan S2 - 07 (1080p) [DEADBEEF].mkv", expectedSeries = "Attack on Titan", expectedSeason = 2, expectedEpisode = 7),
            Case("[HorribleSubs] One Piece - 982 [720p].mkv", expectedSeries = "One Piece", expectedSeason = 1, expectedEpisode = 982),
            Case("[Group] Anime Title - 12v2 (1080p) [A1B2C3D4].mkv", expectedSeries = "Anime Title", expectedSeason = 1, expectedEpisode = 12),
            Case("E07.mkv", parent = "Season 2", grand = "Dark", expectedSeries = "Dark", expectedSeason = 2, expectedEpisode = 7),
            Case("07.mkv", parent = "Season 2", grand = "Show", expectedSeries = "Show", expectedSeason = 2, expectedEpisode = 7),
            Case("03 - The Rains of Castamere.mkv", parent = "Game of Thrones Season 3", grand = "Download", expectedSeries = "Game of Thrones", expectedSeason = 3, expectedEpisode = 3, expectedEpTitle = "The Rains of Castamere"),
            Case("Ep 09.mp4", parent = "Chernobyl", grand = "Movies", expectedSeries = "Chernobyl", expectedSeason = 1, expectedEpisode = 9),
            Case("Arcane Season 1 Episode 04 Happy Progress Day.mkv", expectedSeries = "Arcane", expectedSeason = 1, expectedEpisode = 4, expectedEpTitle = "Happy Progress Day"),
            Case("www.TorrentSite.com - Fallout.S01E02.1080p.AMZN.WEB-DL.mkv", expectedSeries = "Fallout", expectedSeason = 1, expectedEpisode = 2),
            Case("Shogun.2024.S01.E06.1080p.HULU.WEB-DL.x265.mkv", expectedSeries = "Shogun", expectedSeason = 1, expectedEpisode = 6, expectedYear = 2024),
            Case("House_of_the_Dragon_S02_E04_1080p_HEVC.mkv", expectedSeries = "House of the Dragon", expectedSeason = 2, expectedEpisode = 4),
            Case("Demon Slayer 第05話 1080p.mkv", expectedSeries = "Demon Slayer", expectedSeason = 1, expectedEpisode = 5),
            Case("Three Body 第12集 4K.mp4", expectedSeries = "Three Body", expectedSeason = 1, expectedEpisode = 12),
            Case("Band of Brothers Part 03.mkv", parent = "Band of Brothers", grand = "Download", expectedSeries = "Band of Brothers", expectedSeason = 1, expectedEpisode = 3),
            Case("Andor.S01E07.Announcement.2160p.DV.HDR.mkv", expectedSeries = "Andor", expectedSeason = 1, expectedEpisode = 7, expectedEpTitle = "Announcement"),
            Case("The.Bear.S02E06.Fishes.1080p.WEB.H264-GROUP.mkv", expectedSeries = "The Bear", expectedSeason = 2, expectedEpisode = 6, expectedEpTitle = "Fishes"),
            Case("Silo.S01E01.Freedom.Day.2160p.ATVP.WEB-DL.DDP5.1.Atmos.H.265.mkv", expectedSeries = "Silo", expectedSeason = 1, expectedEpisode = 1, expectedEpTitle = "Freedom Day"),
            Case("Succession.S04E03.Connors.Wedding.1080p.HMAX.WEB-DL.mkv", expectedSeries = "Succession", expectedSeason = 4, expectedEpisode = 3, expectedEpTitle = "Connors Wedding"),
            Case("Steins;Gate - 24 - Achievement Point [1080p].mkv", expectedSeries = "Steins;Gate", expectedSeason = 1, expectedEpisode = 24, expectedEpTitle = "Achievement Point"),
            Case("Stranger.Things.S04E09.The.Piggyback.1080p.NF.WEB-DL.mkv", expectedSeries = "Stranger Things", expectedSeason = 4, expectedEpisode = 9, expectedEpTitle = "The Piggyback")
        )

        for (c in cases) {
            val res = FilenameParser.parse(c.file, c.parent, c.grand)
            assertTrue("Expected series for: ${c.file}", res.isSeries)
            assertEquals("Series title mismatch for ${c.file}", c.expectedSeries, res.seriesTitle)
            assertEquals("Season mismatch for ${c.file}", c.expectedSeason, res.season)
            assertEquals("Episode mismatch for ${c.file}", c.expectedEpisode, res.episode)
            if (c.expectedEnd != null) {
                assertEquals("EpisodeEnd mismatch for ${c.file}", c.expectedEnd, res.episodeEnd)
            }
            if (c.expectedYear != null) {
                assertEquals("Year mismatch for ${c.file}", c.expectedYear, res.year)
            }
            if (c.expectedEpTitle != null) {
                assertEquals("Episode title mismatch for ${c.file}", c.expectedEpTitle, res.episodeTitle)
            }
        }
    }

    @Test
    fun parsesSpecialsCorrectly() {
        val specialSamples = listOf(
            Triple("Doctor.Who.S00E01.Christmas.Special.1080p.mkv", "Doctor Who", 1),
            Triple("[SubsPlease] Spy x Family - OVA 02 (1080p).mkv", "Spy x Family", 2),
            Triple("Sherlock.Special.01.The.Abominable.Bride.1080p.mkv", "Sherlock", 1),
            Triple("[Group] Violet Evergarden - SP01 [1080p].mkv", "Violet Evergarden", 1),
            Triple("Attack on Titan - OAD 03.mkv", "Attack on Titan", 3)
        )
        for ((file, expectedSeries, expectedEp) in specialSamples) {
            val res = FilenameParser.parse(file)
            assertTrue("Expected series for $file", res.isSeries)
            assertTrue("Expected special for $file", res.isSpecial)
            assertEquals("Expected season 0 for $file", 0, res.season)
            assertEquals("Expected series $expectedSeries for $file", expectedSeries, res.seriesTitle)
            assertEquals("Expected ep $expectedEp for $file", expectedEp, res.episode)
        }
    }

    @Test
    fun parsesMoviesWithoutEpisodePatterns() {
        val movies = listOf(
            Triple("Inception.2010.2160p.UHD.BluRay.x265-GROUP.mkv", "Inception", 2010),
            Triple("Dune.Part.Two.2024.2160p.WEB-DL.DDP5.1.Atmos.DV.HDR10.H.265.mkv", "Dune Part Two", 2024),
            Triple("Spirited Away (2001) [1080p BluRay FLAC Dual Audio].mkv", "Spirited Away", 2001),
            Triple("Blade.Runner.2049.2017.1080p.BluRay.x264-SPARKS.mkv", "Blade Runner 2049", 2017),
            Triple("Interstellar.2014.IMAX.1080p.BluRay.DTS-HD.MA.5.1.mkv", "Interstellar", 2014),
            Triple("1917.2019.2160p.UHD.BluRay.mkv", "1917", 2019),
            Triple("Oppenheimer.2023.1080p.WEB-DL.AAC5.1.mkv", "Oppenheimer", 2023),
            Triple("The.Dark.Knight.2008.1080p.BluRay.x265.mkv", "The Dark Knight", 2008),
            Triple("Parasite.2019.KOREAN.1080p.BluRay.mkv", "Parasite", 2019),
            Triple("Everything.Everywhere.All.at.Once.2022.1080p.mkv", "Everything Everywhere All at Once", 2022)
        )

        for ((file, expectedTitle, expectedYear) in movies) {
            val res = FilenameParser.parse(file, parentFolderName = "Movies")
            assertFalse("Expected movie (not series) for $file", res.isSeries)
            assertEquals("Movie title mismatch for $file", expectedTitle, res.displayTitle)
            assertEquals("Movie year mismatch for $file", expectedYear, res.year)
        }
    }

    @Test
    fun resolvesGibberishFilenamesIntoOrderedSeasonSequence() {
        // Case 1: Gibberish hashes with buried sequence digits inside a Show folder
        val messyFolderFiles = listOf(
            RawVideoFile("1", "x8f2k_03_hd_cc10.mkv", "/dl/Game of Thrones", "Game of Thrones", "Download"),
            RawVideoFile("2", "x8f2k_01_hd_991a.mkv", "/dl/Game of Thrones", "Game of Thrones", "Download"),
            RawVideoFile("3", "x8f2k_02_hd_44b2.mkv", "/dl/Game of Thrones", "Game of Thrones", "Download"),
            RawVideoFile("4", "x8f2k_04_hd_12ef.mkv", "/dl/Game of Thrones", "Game of Thrones", "Download")
        )
        val resolved1 = FolderSequenceResolver.resolveAll(messyFolderFiles).associateBy { it.raw.id }
        assertEquals(3, resolved1["1"]!!.parsed.episode)
        assertEquals(1, resolved1["2"]!!.parsed.episode)
        assertEquals(2, resolved1["3"]!!.parsed.episode)
        assertEquals(4, resolved1["4"]!!.parsed.episode)
        assertTrue(resolved1.values.all { it.parsed.seriesTitle == "Game of Thrones" && it.parsed.season == 1 })

        // Case 2: 3-digit compact season+episode numbers (101, 102, 103, 201, 202)
        val compactFiles = listOf(
            RawVideoFile("a", "rip_101_a9f3c21b.mkv", "/dl/Lost", "Lost", "Download"),
            RawVideoFile("b", "rip_102_d1e4b820.mkv", "/dl/Lost", "Lost", "Download"),
            RawVideoFile("c", "rip_103_7c82a10f.mkv", "/dl/Lost", "Lost", "Download"),
            RawVideoFile("d", "rip_201_bb9012fe.mkv", "/dl/Lost", "Lost", "Download"),
            RawVideoFile("e", "rip_202_00af19de.mkv", "/dl/Lost", "Lost", "Download")
        )
        val resolved2 = FolderSequenceResolver.resolveAll(compactFiles).associateBy { it.raw.id }
        assertEquals(1 to 1, resolved2["a"]!!.parsed.season to resolved2["a"]!!.parsed.episode)
        assertEquals(1 to 2, resolved2["b"]!!.parsed.season to resolved2["b"]!!.parsed.episode)
        assertEquals(1 to 3, resolved2["c"]!!.parsed.season to resolved2["c"]!!.parsed.episode)
        assertEquals(2 to 1, resolved2["d"]!!.parsed.season to resolved2["d"]!!.parsed.episode)
        assertEquals(2 to 2, resolved2["e"]!!.parsed.season to resolved2["e"]!!.parsed.episode)

        // Case 3: Timestamps are not reliable evidence for show membership or episode order.
        val pureHashFiles = listOf(
            RawVideoFile("h1", "f9a8c12e.mkv", "/dl/Arcane/Season 1", "Season 1", "Arcane", lastModifiedMs = 1000L),
            RawVideoFile("h2", "10b4d70a.mkv", "/dl/Arcane/Season 1", "Season 1", "Arcane", lastModifiedMs = 2000L),
            RawVideoFile("h3", "cc39e01b.mkv", "/dl/Arcane/Season 1", "Season 1", "Arcane", lastModifiedMs = 3000L)
        )
        val resolved3 = FolderSequenceResolver.resolveAll(pureHashFiles).associateBy { it.raw.id }
        assertTrue(resolved3.values.none { it.parsed.isSeries })

        // Case 4: Gibberish files sitting directly inside root Download/ sharing a stem
        val flatDownloadFiles = listOf(
            RawVideoFile("f1", "kj8x_dorama_01_1080p_x265.mkv", "/storage/Download", "Download", "0"),
            RawVideoFile("f2", "kj8x_dorama_02_1080p_x265.mkv", "/storage/Download", "Download", "0"),
            RawVideoFile("f3", "kj8x_dorama_03_1080p_x265.mkv", "/storage/Download", "Download", "0")
        )
        val resolved4 = FolderSequenceResolver.resolveAll(flatDownloadFiles).associateBy { it.raw.id }
        assertTrue(resolved4.values.none { it.parsed.isSeries })

        // Case 5: Embedded container title rescues a gibberish filename
        val rescued = FilenameParser.parse(
            fileName = "8fa9b12c.mkv",
            parentFolderName = "Download",
            embeddedTitle = "Game of Thrones S01E05 The Wolf and the Lion"
        )
        assertTrue(rescued.isSeries)
        assertEquals("Game of Thrones", rescued.seriesTitle)
        assertEquals(1, rescued.season)
        assertEquals(5, rescued.episode)
        assertNotNull(rescued.episodeTitle)
    }

    @Test
    fun noUnrelatedSiblingsBecomeEpisodes() {
        val extras = listOf("S01E08.mkv", "02.mkv", "Dune.Part.2.2024.mkv", "Special.Forces.2011.mkv",
            "Movie.2021.mkv", "Alien.1.mkv", "Alien.2.mkv", "hash1234.mkv", "Movie - 2 (2021).mkv")
        for (parent in listOf("Download", "My stuff")) {
            val files = (extras + listOf("The.Show.S01E01.mkv", "Another.Show.S01E02.mkv"))
                .map { RawVideoFile(it, it, parent, parent, null) }
            val resolved = FolderSequenceResolver.resolveAll(files)
            assertEquals(listOf("The Show", "Another Show"), resolved.filter { it.parsed.isSeries }.map { it.parsed.seriesTitle })
            assertTrue(FolderSequenceResolver.resolveAll(files.takeLast(8).dropLast(2)).none { it.parsed.isSeries })
        }
    }

    @Test
    fun identitiesKeepWordBoundariesRegionalEditionsAndRemakes() {
        val names = listOf("A.B", "AB", "AB.2011", "AB.2020", "Final.AB", "AB.(UK)", "AB.(US)",
            "AB.2001.Revisited", "1899", "1923")
        val keys = names.map {
            val p = FilenameParser.parse("$it.S01E03.mkv", "Download")
            assertTrue(p.isSeries)
            FolderSequenceResolver.seriesId(p.seriesTitle, p.year)
        }
        assertEquals(keys.size, keys.distinct().size)
        assertEquals(2004, FilenameParser.parse("01.mkv", "Season 2", "Show (2004)").year)
        assertEquals(1051, FilenameParser.parse("[Group] One Piece - 1051 [720p].mkv").episode)
    }

    @Test
    fun shuffledThronesSeasonSortsAsOneShow() {
        val files = listOf(6, 9, 3, 10, 8, 5, 2, 7, 1, 4).map { n ->
            val number = n.toString().padStart(2, '0')
            val name = if (n % 2 == 0) "Game.of.Thrones.S01E$number.mkv" else "E$number.mkv"
            RawVideoFile(name, name, "/GoT/Season 1", "Season 1", "Game of Thrones")
        }
        val items = FolderSequenceResolver.resolveAll(files).map { it.parsed }.sortedBy { it.episode }
        assertTrue(items.all { it.isSeries && it.season == 1 })
        assertEquals(1, items.map { FolderSequenceResolver.seriesId(it.seriesTitle, it.year) }.distinct().size)
        assertEquals((1..10).toList(), items.map { it.episode })
    }

    @Test
    fun resolvesDiverseGibberishShapesWithoutMergingMovies() {
        val shapes = listOf(
            listOf("x8f2k_01_9z4k.mkv", "x8f2k_02_7q1m.mkv", "x8f2k_03_3p8n.mkv"),
            listOf("01_x8f2k9a1.mkv", "02_c4d8e2b3.mkv", "03_9f1e4c2a.mkv"),
            listOf("a8f91c_01.mkv", "b3e12d_02.mkv", "c7d44e_03.mkv"),
            listOf("vid_01_1080p_x8f2k.mkv", "vid_02_1080p_a9c3e.mkv", "vid_03_1080p_7b4d1.mkv")
        )
        for ((idx, names) in shapes.withIndex()) {
            val raw = names.map { name ->
                RawVideoFile(name, name, "/dl/Mystery $idx", "Mystery $idx", "Download")
            }
            val resolved = FolderSequenceResolver.resolveAll(raw)
            assertTrue("Expected series for shape $idx: $names", resolved.all { it.parsed.isSeries && it.parsed.season == 1 })
            assertEquals(listOf(1, 2, 3), resolved.map { it.parsed.episode })
        }

        // Plain movie trilogies or year-stamped files must never become a series.
        val trilogy = listOf("Alien.1.mkv", "Alien.2.mkv", "Alien.3.mkv").map {
            RawVideoFile(it, it, "/dl/Alien", "Alien", "Movies")
        }
        assertTrue(FolderSequenceResolver.resolveAll(trilogy).none { it.parsed.isSeries })
        val yearFiles = listOf("x8f2k_01_2021.mkv", "x8f2k_02_2022.mkv", "x8f2k_03_2023.mkv").map {
            RawVideoFile(it, it, "/dl/Clips", "Clips", "Download")
        }
        assertTrue(FolderSequenceResolver.resolveAll(yearFiles).none { it.parsed.isSeries })
    }
}
