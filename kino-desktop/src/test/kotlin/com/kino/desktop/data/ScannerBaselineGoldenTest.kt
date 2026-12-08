package com.kino.desktop.data

import com.kino.desktop.data.local.KinoDatabase
import com.kino.desktop.data.preferences.UserPreferencesRepository
import com.kino.desktop.data.repository.LibraryRepository
import com.kino.desktop.data.scanner.LibraryScanner
import com.kino.desktop.data.scanner.ThumbnailGenerator
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

@Serializable
data class GoldenEpisodeRow(
    val fileName: String,
    val isSeries: Boolean,
    val seriesId: String?,
    val seriesTitle: String,
    val season: Int?,
    val episode: Int?,
    val episodeEnd: Int?,
    val episodeTitle: String?,
    val year: Int?,
    val isSpecial: Boolean,
    val inferredSequence: Boolean
)

@Serializable
data class GoldenSeriesGroup(
    val seriesId: String,
    val title: String,
    val seasons: List<Int>,
    val episodes: List<String>
)

@Serializable
data class GoldenScanSnapshot(
    val items: List<GoldenEpisodeRow>,
    val seriesGroups: List<GoldenSeriesGroup>,
    val movieTitles: List<String>
)

/**
 * Golden-file regression test locking Kino's scanner + FilenameParser + FolderSequenceResolver
 * output to commit 809bd0e (byte-identical JSON across messy releases, season packs, specials,
 * multi-season, and Unicode folder/file names).
 */
class ScannerBaselineGoldenTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val prettyJson = Json { prettyPrint = true; encodeDefaults = true }

    @Test
    fun messyLibraryScanMatchesBaseline809bd0eGoldenByteForByte() = runTest {
        val mediaRoot = tempFolder.newFolder("messy_media")
        val fixtures = listOf(
            // Messy release names + season pack
            "Breaking.Bad.S01.1080p.BluRay.x264-GROUP/Breaking.Bad.S01E01.Pilot.1080p.BluRay.x264.mkv",
            "Breaking.Bad.S01.1080p.BluRay.x264-GROUP/Breaking.Bad.S01E02.Cats.in.the.Bag.1080p.mkv",
            "Breaking.Bad.S01.1080p.BluRay.x264-GROUP/Breaking.Bad.S01E03-E04.Double.Feature.mkv",
            // Multi-season + specials
            "Severance (2022)/Season 01/Severance.S01E01.Good.News.About.Hell.2160p.WEB-DL.mkv",
            "Severance (2022)/Season 02/Severance.S02E01.Hello.Ms.Cobel.2160p.WEB-DL.mkv",
            "Severance (2022)/Specials/Severance.S00E01.Behind.the.Scenes.mkv",
            // Anime group + absolute numbering
            "Frieren/[SubsPlease] Sousou no Frieren - 01 (1080p) [A1B2C3D4].mkv",
            "Frieren/[SubsPlease] Sousou no Frieren - 02 (1080p) [E5F6A7B8].mkv",
            // Unicode names (French + Japanese + CJK)
            "Cinéma 猫/Amélie.2001.1080p.BluRay.mkv",
            "進撃の巨人/進撃の巨人 S01E01.mkv",
            "進撃の巨人/進撃の巨人 S01E02.mkv",
            // Standalone movie
            "Movies/Dune.Part.Two.2024.2160p.HDR10.DDP5.1.Atmos.mkv"
        )

        fixtures.forEachIndexed { idx, rel ->
            val f = File(mediaRoot, rel)
            f.parentFile.mkdirs()
            // Distinct 32 KB payloads so every fixture has a unique content fingerprint
            val bytes = ByteArray(32 * 1024) { b -> ((idx * 37 + b) and 0xFF).toByte() }
            f.writeBytes(bytes)
            f.setLastModified(1_700_000_000_000L + idx * 1000L)
        }

        val db = KinoDatabase(File(tempFolder.root, "golden.db"))
        val prefs = UserPreferencesRepository(File(tempFolder.root, "settings.json"))
        prefs.setLibraryFolders(setOf(mediaRoot.absolutePath))
        val thumbs = ThumbnailGenerator(tempFolder.newFolder("thumbs"))
        val scanner = LibraryScanner(db, prefs, thumbs)
        val repo = LibraryRepository(db, prefs, scanner, thumbs)

        scanner.scanLibrary(generateThumbnails = false)

        val allItems = db.getActiveLibrarySnapshot()
            .sortedBy { it.fileName.lowercase() }
            .map {
                GoldenEpisodeRow(
                    fileName = it.fileName,
                    isSeries = it.isSeries,
                    seriesId = it.seriesId,
                    seriesTitle = it.seriesTitle,
                    season = it.season,
                    episode = it.episode,
                    episodeEnd = it.episodeEnd,
                    episodeTitle = it.episodeTitle,
                    year = it.year,
                    isSpecial = it.isSpecial,
                    inferredSequence = it.inferredSequence
                )
            }

        val home = repo.getHomeSnapshot()
        val groups = home.series.sortedBy { it.seriesId }.map { s ->
            val detail = repo.observeSeriesDetail(s.seriesId).first()!!
            GoldenSeriesGroup(
                seriesId = s.seriesId,
                title = detail.title,
                seasons = detail.seasons,
                episodes = detail.allEpisodes.map { "${it.displayCode}|${it.displayTitle}" }
            )
        }
        val movies = home.movies.map { it.title }.sorted()

        val actualJson = prettyJson.encodeToString(
            GoldenScanSnapshot(items = allItems, seriesGroups = groups, movieTitles = movies)
        ).replace("\r\n", "\n").trim() + "\n"

        val exportTarget = System.getenv("KINO_GOLDEN_EXPORT")?.takeIf { it.isNotBlank() }
        if (exportTarget != null) {
            File(exportTarget).apply { parentFile?.mkdirs(); writeText(actualJson, Charsets.UTF_8) }
        } else {
            val expectedStream = requireNotNull(
                javaClass.classLoader.getResourceAsStream("golden/scanner_baseline_809bd0e.json")
            ) { "Missing golden/scanner_baseline_809bd0e.json test resource" }
            val expectedJson = expectedStream.bufferedReader(Charsets.UTF_8).readText().replace("\r\n", "\n").trim() + "\n"
            assertEquals("Scanner/parser/resolver output diverged from baseline 809bd0e!", expectedJson, actualJson)
        }

        db.close()
    }
}
