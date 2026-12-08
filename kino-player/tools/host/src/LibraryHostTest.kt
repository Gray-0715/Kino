package qa

import android.app.Application
import android.os.Environment
import androidx.room.Room
import com.vela.player.data.local.VelaDatabase
import com.vela.player.data.preferences.UserPreferencesRepository
import com.vela.player.data.repository.LibraryRepository
import com.vela.player.data.scanner.*
import com.vela.player.domain.logic.ResumePolicy
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.*
import org.robolectric.annotation.*
import java.io.File
import kotlin.system.measureTimeMillis

@Implements(Environment::class)
class GrantedStorage : org.robolectric.shadows.ShadowEnvironment() {
    companion object {
        @JvmStatic @Implementation fun isExternalStorageManager() = true
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(application=Application::class, sdk=[36], shadows=[GrantedStorage::class])
class LibraryHostTest {
    @Test fun scanMoveRestoreAndFinish() = runBlocking {
        val c = RuntimeEnvironment.getApplication()
        val prefs = UserPreferencesRepository(c)
        val root = File(c.cacheDir, "Download").apply { mkdirs() }
        for (n in 1..1000) {
            val title = if (n <= 10) "Game.of.Thrones.S01E%02d".format(n) else "Movie$n"
            File(root, "$title.mkv").writeBytes(ByteArray(17000 + n))
        }
        prefs.setLibraryFolders(setOf(root.absolutePath))
        fun database() = Room.databaseBuilder(c, VelaDatabase::class.java, "host.db").build()
        fun scanner(db: VelaDatabase) = LibraryScanner(c,db,db.mediaDao(),db.seriesDao(),db.watchProgressDao(),db.mediaOverrideDao(),prefs,ThumbnailGenerator(c))
        fun repo(db: VelaDatabase) = LibraryRepository(c,db.mediaDao(),db.seriesDao(),db.watchProgressDao(),db.seriesPreferencesDao(),db.mediaOverrideDao(),db.watchHistoryDao(),prefs,db,scanner(db),ThumbnailGenerator(c))
        val db = database()
        val library = repo(db)
        val elapsed = measureTimeMillis { assertEquals(1000, scanner(db).scanLibrary(false)) }
        println("Indexed 1,000 synthetic files without thumbnails in $elapsed ms")
        val sid = db.seriesDao().getAllSnapshot().single().seriesId
        val eps = library.getSeriesEpisodes(sid)
        assertEquals((1..10).toList(), eps.map { it.episode })
        val fourth = eps[3]
        val fp = fourth.fingerprint
        coroutineScope {
            launch { library.savePlaybackProgress(fp,754000,3600000,true) }
            launch { library.saveEpisodeSubtitleOffset(fp,300) }
        }
        library.saveMediaOverride(fp, fourth.seriesTitle,1,4,"Custom title",false)
        db.close()
        val reopened = database()
        val restored = repo(reopened)
        val dest = File(File(root, "Moved").apply { mkdir() }, "renamed.mkv")
        check(File(fourth.filePath!!).renameTo(dest))
        assertEquals(1000,scanner(reopened).scanLibrary(false))
        val item = restored.getMediaByFingerprint(fp)!!
        assertEquals(dest.absolutePath, item.filePath)
        assertEquals("Custom title",item.episodeTitle)
        val hero = restored.getMostRecentContinueTarget()!!
        assertEquals(fp,hero.fingerprint)
        val progress = restored.getProgress(fp)!!
        assertEquals(300L, progress.subtitleOffsetMs)
        assertEquals(751000L,ResumePolicy.computeResumePositionMs(progress.positionMs,progress.durationMs))
        restored.savePlaybackProgress(fp,3600000,3600000,true,true)
        val next = restored.getMostRecentContinueTarget()!!
        assertTrue(next.isUpNext)
        assertEquals(eps[4].fingerprint,next.fingerprint)
        // A second move, without an override, including one scan while the file is gone.
        val fifth = eps[4]
        restored.savePlaybackProgress(fifth.fingerprint, 754000, 3600000)
        val parked = File(c.cacheDir, "parked.mkv")
        check(File(fifth.filePath!!).renameTo(parked))
        val reindex = scanner(reopened)
        assertEquals(999, reindex.scanLibrary(false))
        assertNotNull(restored.getMediaByFingerprint(fifth.fingerprint)!!.missingSinceMs)
        assertEquals(754000L, restored.getProgress(fifth.fingerprint)!!.positionMs)
        val returned = File(dest.parentFile, "Game.of.Thrones.S01E05.Remux.mkv")
        check(parked.renameTo(returned))
        assertEquals(1000, reindex.scanLibrary(false))
        assertEquals(fifth.fingerprint, restored.getMostRecentContinueTarget()!!.fingerprint)
        assertEquals(fifth.fingerprint, reindex.resolveOrCreateAdHocMedia(android.net.Uri.fromFile(returned))!!.fingerprint)
        assertNull(restored.getMediaByFingerprint(fifth.fingerprint)!!.missingSinceMs)
        assertEquals(754000L, restored.getProgress(fifth.fingerprint)!!.positionMs)
        reopened.close()
    }

    @Test fun playerLifecycleSupportsAssSoftwareFallbackAndReopenWithoutCrash() = runBlocking {
        val c = RuntimeEnvironment.getApplication()
        val prefs = UserPreferencesRepository(c)
        val db = Room.inMemoryDatabaseBuilder(c, VelaDatabase::class.java).allowMainThreadQueries().build()
        val thumbs = ThumbnailGenerator(c)
        val sc = LibraryScanner(c, db, db.mediaDao(), db.seriesDao(), db.watchProgressDao(), db.mediaOverrideDao(), prefs, thumbs)
        val repo = LibraryRepository(c, db.mediaDao(), db.seriesDao(), db.watchProgressDao(), db.seriesPreferencesDao(), db.mediaOverrideDao(), db.watchHistoryDao(), prefs, db, sc, thumbs)
        val manager = com.vela.player.playback.VelaPlayerManager(
            c,
            repo,
            com.vela.player.playback.DynamicShortcutUpdater(c),
            com.vela.player.widget.ContinueWatchingWidgetUpdater(c, kotlinx.serialization.json.Json)
        )
        // 1. Default startup with libass ASS overlay + NextRenderersFactory (previously crashed in DecoderManager.attach!)
        val p1 = manager.ensurePlayer(useAssStyling = true, resetSoftwareFallback = true)
        assertTrue(manager.isUsingAssOverlay)
        assertFalse(manager.isSoftwareVideoForced)
        assertNotNull(manager.assHandler)
        manager.setSubtitleDelayMs(300L)

        // 2. Switch to software FFmpeg fallback (previously crashed on second renderer creation!)
        val p2 = manager.switchToSoftwareDecoding()
        assertNotSame(p1, p2)
        assertTrue(manager.isSoftwareVideoForced)
        assertTrue(manager.isUsingAssOverlay)

        // 3. Toggle ASS overlay off live
        val p3 = manager.ensurePlayer(useAssStyling = false)
        assertNotSame(p2, p3)
        assertFalse(manager.isUsingAssOverlay)
        assertTrue(manager.isSoftwareVideoForced)

        // 4. Open next video: resets back to hardware-preferred + ASS overlay
        val p4 = manager.ensurePlayer(useAssStyling = true, resetSoftwareFallback = true)
        assertNotSame(p3, p4)
        assertTrue(manager.isUsingAssOverlay)
        assertFalse(manager.isSoftwareVideoForced)

        // 5. Full stopAndRelease then reopen a brand-new player session
        manager.stopAndRelease()
        val p5 = manager.ensurePlayer(useAssStyling = true, resetSoftwareFallback = true)
        assertNotNull(p5)
        assertTrue(manager.isUsingAssOverlay)
        manager.stopAndRelease()
        db.close()
    }
}
