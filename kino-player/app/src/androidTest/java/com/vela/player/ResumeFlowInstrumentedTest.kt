package com.vela.player

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.vela.player.data.local.VelaDatabase
import com.vela.player.data.local.entity.MediaItemEntity
import com.vela.player.data.local.entity.WatchProgressEntity
import com.vela.player.data.scanner.VideoFingerprinter
import com.vela.player.domain.logic.ContinueTarget
import com.vela.player.domain.logic.EpisodeSnapshot
import com.vela.player.domain.logic.ResumePolicy
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class ResumeFlowInstrumentedTest {

    private lateinit var context: Context
    private lateinit var db: VelaDatabase

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, VelaDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun teardown() {
        db.close()
    }

    @Test
    fun resumeFlowSurvivesRenameAndTransitionsToUpNext() = runBlocking {
        // 1. Create a real temporary video file and compute its content fingerprint
        val dirA = File(context.cacheDir, "test_show_a").apply { mkdirs() }
        val dirB = File(context.cacheDir, "test_show_b").apply { mkdirs() }
        val ep1File = File(dirA, "Show.S01E01.mkv").apply {
            writeBytes(ByteArray(160_000) { (it % 199).toByte() })
        }
        val ep2File = File(dirA, "Show.S01E02.mkv").apply {
            writeBytes(ByteArray(165_000) { ((it + 7) % 211).toByte() })
        }

        val fp1 = VideoFingerprinter.fingerprintFile(ep1File)
        val fp2 = VideoFingerprinter.fingerprintFile(ep2File)
        assertNotNull(fp1)
        assertNotNull(fp2)

        db.mediaDao().upsertAll(
            listOf(
                MediaItemEntity(
                    fingerprint = fp1!!,
                    uri = "file://${ep1File.absolutePath}",
                    filePath = ep1File.absolutePath,
                    fileName = ep1File.name,
                    parentFolderPath = dirA.absolutePath,
                    fileSizeBytes = ep1File.length(),
                    lastModifiedMs = ep1File.lastModified(),
                    durationMs = 3_600_000L,
                    isSeries = true,
                    seriesId = "series_show",
                    seriesTitle = "Show",
                    season = 1,
                    episode = 1
                ),
                MediaItemEntity(
                    fingerprint = fp2!!,
                    uri = "file://${ep2File.absolutePath}",
                    filePath = ep2File.absolutePath,
                    fileName = ep2File.name,
                    parentFolderPath = dirA.absolutePath,
                    fileSizeBytes = ep2File.length(),
                    lastModifiedMs = ep2File.lastModified(),
                    durationMs = 3_600_000L,
                    isSeries = true,
                    seriesId = "series_show",
                    seriesTitle = "Show",
                    season = 1,
                    episode = 2
                )
            )
        )

        // 2. Save position at 12:34 (754_000 ms)
        db.watchProgressDao().upsert(
            WatchProgressEntity(
                fingerprint = fp1,
                positionMs = 754_000L,
                durationMs = 3_600_000L,
                isWatched = false,
                lastWatchedAtMs = 1_000L
            )
        )

        // 3. Rename & move ep1 into a completely different folder — fingerprint remains identical!
        val movedEp1 = File(dirB, "gibberish_renamed_x99.mkv")
        assertTrue(ep1File.renameTo(movedEp1))
        val fpAfterMove = VideoFingerprinter.fingerprintFile(movedEp1)
        assertEquals(fp1, fpAfterMove)

        val restoredProgress = db.watchProgressDao().getProgress(fpAfterMove!!)
        assertNotNull(restoredProgress)
        assertEquals(754_000L, restoredProgress!!.positionMs)

        // Verify 3-second rewind lands at 12:31 (751_000 ms)
        val resumeAt = ResumePolicy.computeResumePositionMs(
            savedPositionMs = restoredProgress.positionMs,
            durationMs = restoredProgress.durationMs,
            rewindSeconds = 3
        )
        assertEquals(751_000L, resumeAt)

        // 4. Finish ep1 -> Continue Watching resolves to Up Next: S1E2!
        db.watchProgressDao().upsert(
            restoredProgress.copy(
                positionMs = 3_550_000L,
                isWatched = true,
                lastWatchedAtMs = 2_000L
            )
        )
        val allProgress = db.watchProgressDao().observeAllProgress().first().associateBy { it.fingerprint }
        val eps = db.mediaDao().getEpisodesForSeries("series_show").map { e ->
            val p = allProgress[e.fingerprint]
            EpisodeSnapshot(
                fingerprint = e.fingerprint,
                season = e.season ?: 1,
                episode = e.episode ?: 1,
                positionMs = p?.positionMs ?: 0L,
                durationMs = e.durationMs,
                isWatched = p?.isWatched ?: false,
                lastWatchedAtMs = p?.lastWatchedAtMs ?: 0L
            )
        }
        val target = ResumePolicy.resolveSeriesContinueTarget(eps)
        assertTrue(target is ContinueTarget.UpNext)
        assertEquals(fp2, target!!.episode.fingerprint)

        // Cleanup
        movedEp1.delete()
        ep2File.delete()
    }
}
