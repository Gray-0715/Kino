package com.kino.desktop.data.scanner

import com.kino.desktop.data.local.KinoDatabase
import com.kino.desktop.data.local.MediaItemEntity
import com.kino.desktop.data.local.WatchProgressEntity
import com.kino.desktop.domain.logic.ResumePolicy
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class BackupHardeningTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val json = Json { prettyPrint = true; encodeDefaults = true }

    private fun sampleMedia(fp: String, name: String) = MediaItemEntity(
        fingerprint = fp,
        uri = "file:///C:/Videos/$name",
        filePath = "C:\\Videos\\$name",
        fileName = name,
        parentFolderPath = "C:\\Videos",
        fileSizeBytes = 500_000L,
        lastModifiedMs = 1_000L,
        isSeries = true,
        seriesId = "severance",
        seriesTitle = "Severance",
        season = 1,
        episode = 1,
        addedAtMs = 1_000L
    )

    @Test
    fun `H5 unmatched imported progress retains 30 days from import time even when lastWatchedAtMs is old`() = runBlocking {
        val db = KinoDatabase(File(tempFolder.newFolder("h5-retention"), "kino.db"))
        try {
            val backupManager = BackupManager(db)
            val importTime = 1_800_000_000_000L
            val ninetyDaysAgo = importTime - 90L * ResumePolicy.MILLIS_PER_DAY
            val payload = VelaBackupPayload(
                schemaVersion = 1,
                exportedAtMs = importTime,
                progress = listOf(
                    ProgressBackupItem(
                        fingerprint = "unmatched_phone_ep",
                        positionMs = 123_000L,
                        durationMs = 2_400_000L,
                        isWatched = false,
                        lastWatchedAtMs = ninetyDaysAgo
                    )
                )
            )

            backupManager.importFromJson(json.encodeToString(payload), nowMs = importTime)

            // Immediately after import, a complete scan purges orphans older than 30 days -> must KEEP this import!
            val immediateCutoff = importTime - ResumePolicy.ORPHAN_RETENTION_DAYS * ResumePolicy.MILLIS_PER_DAY
            db.purgeOrphanedProgress(immediateCutoff)
            val retained = db.getProgress("unmatched_phone_ep")
            assertNotNull("Unmatched import must survive purge during 30-day window from import", retained)
            assertEquals(123_000L, retained!!.positionMs)
            assertEquals(ninetyDaysAgo, retained.lastWatchedAtMs)

            // 31 days after import, if still unmatched, it is eligible for purge
            val expiredCutoff = importTime + 1L * ResumePolicy.MILLIS_PER_DAY
            db.purgeOrphanedProgress(expiredCutoff)
            assertNull("Expired unmatched import should be purged after 30 days", db.getProgress("unmatched_phone_ep"))
        } finally {
            db.close()
        }
    }

    @Test
    fun `H5 importing backup merges backup fields without clobbering desktop local subtitle and track fields`() = runBlocking {
        val db = KinoDatabase(File(tempFolder.newFolder("h5-merge"), "kino.db"))
        try {
            val fp = "1000_abcdef_v2_123456"
            db.upsertMediaAll(listOf(sampleMedia(fp, "Severance.S01E01.mkv")))
            db.upsertProgress(
                WatchProgressEntity(
                    fingerprint = fp,
                    positionMs = 10_000L,
                    durationMs = 3_000_000L,
                    isWatched = false,
                    lastWatchedAtMs = 5_000L,
                    subtitleOffsetMs = 0L,
                    externalSubtitleUri = "C:\\Subs\\custom.ass",
                    selectedSubtitleTrackId = "s_2",
                    selectedAudioTrackId = "a_1",
                    audioDelayMs = 0L
                )
            )

            val backupManager = BackupManager(db)
            val payload = VelaBackupPayload(
                schemaVersion = 1,
                progress = listOf(
                    ProgressBackupItem(
                        fingerprint = fp,
                        positionMs = 450_000L,
                        durationMs = 3_000_000L,
                        isWatched = true,
                        lastWatchedAtMs = 99_000L,
                        subtitleOffsetMs = -200L,
                        audioDelayMs = 50L
                    )
                )
            )

            backupManager.importFromJson(json.encodeToString(payload))

            val merged = db.getProgress(fp)
            assertNotNull(merged)
            assertEquals(450_000L, merged!!.positionMs)
            assertTrue(merged.isWatched)
            assertEquals(-200L, merged.subtitleOffsetMs)
            assertEquals(50L, merged.audioDelayMs)
            // Desktop-local fields absent from backup JSON MUST stay intact
            assertEquals("C:\\Subs\\custom.ass", merged.externalSubtitleUri)
            assertEquals("s_2", merged.selectedSubtitleTrackId)
            assertEquals("a_1", merged.selectedAudioTrackId)
        } finally {
            db.close()
        }
    }

    @Test
    fun `M5 legacy phone fingerprint reconciles to unambiguous PC v2 media id and preserves ambiguous ones`() = runBlocking {
        val db = KinoDatabase(File(tempFolder.newFolder("m5-reconcile"), "kino.db"))
        try {
            val legacyUnique = "500000_aaaa1111"
            val v2Unique = "${legacyUnique}_v2_bbbb2222"

            val legacyAmbig = "500000_cccc3333"
            val v2AmbigA = "${legacyAmbig}_v2_dddd4444"
            val v2AmbigB = "${legacyAmbig}_v2_eeee5555"

            db.upsertMediaAll(
                listOf(
                    sampleMedia(v2Unique, "Show.S01E01.mkv"),
                    sampleMedia(v2AmbigA, "DupA.mkv"),
                    sampleMedia(v2AmbigB, "DupB.mkv")
                )
            )

            val backupManager = BackupManager(db)
            val payload = VelaBackupPayload(
                schemaVersion = 1,
                progress = listOf(
                    ProgressBackupItem(
                        fingerprint = legacyUnique,
                        positionMs = 88_000L,
                        durationMs = 200_000L,
                        isWatched = false,
                        lastWatchedAtMs = 50_000L
                    ),
                    ProgressBackupItem(
                        fingerprint = legacyAmbig,
                        positionMs = 44_000L,
                        durationMs = 200_000L,
                        isWatched = false,
                        lastWatchedAtMs = 50_000L
                    )
                ),
                overrides = listOf(
                    MediaOverrideBackupItem(
                        fingerprint = legacyUnique,
                        customSeriesTitle = "Severance Custom"
                    )
                )
            )

            backupManager.importFromJson(json.encodeToString(payload))

            // Unambiguous legacy ID reconciled straight onto PC's v2 media ID
            val uniqueProg = db.getProgress(v2Unique)
            assertNotNull("Legacy progress should reconcile to unambiguous PC v2 media ID", uniqueProg)
            assertEquals(88_000L, uniqueProg!!.positionMs)
            assertNull("Legacy duplicate row should not be created when reconciled", db.getProgress(legacyUnique))

            val uniqueOverride = db.getAllOverridesSnapshot().firstOrNull { it.fingerprint == v2Unique }
            assertNotNull("Legacy override should also reconcile to PC v2 media ID", uniqueOverride)
            assertEquals("Severance Custom", uniqueOverride!!.customSeriesTitle)

            // Ambiguous legacy ID stays preserved under original legacy ID (never guesses)
            assertNotNull("Ambiguous legacy row must stay preserved under legacy ID", db.getProgress(legacyAmbig))
            assertNull(db.getProgress(v2AmbigA))
            assertNull(db.getProgress(v2AmbigB))
        } finally {
            db.close()
        }
    }

    @Test
    fun `H8 atomic backup replacement preserves prior good backup on failure and leaves no temp files`() = runBlocking {
        val dir = tempFolder.newFolder("h8-atomic")
        val db = KinoDatabase(File(dir, "kino.db"))
        try {
            val backupManager = BackupManager(db)
            val dest = File(dir, "kino-progress-backup.json")

            // 1. Seed a good prior backup
            db.upsertProgress(WatchProgressEntity(fingerprint = "ep_1", positionMs = 15_000L, durationMs = 60_000L))
            val firstExport = backupManager.exportToFile(dest)
            assertTrue(firstExport.isSuccess)
            assertEquals(1, firstExport.getOrThrow())
            val originalContent = dest.readText(Charsets.UTF_8)

            // 2. Simulate an interrupted write before atomic replace -> prior backup MUST stay intact and temp cleaned up
            val failed = runCatching {
                backupManager.writeTextAtomically(dest, "{\"corrupted\":true") {
                    throw java.io.IOException("Simulated disk full / crash mid-export")
                }
            }
            assertTrue(failed.isFailure)
            assertEquals("Existing good backup must not be truncated on failed write", originalContent, dest.readText(Charsets.UTF_8))
            val leftoversAfterFail = dir.listFiles()?.filter { it.name.endsWith(".tmp") }.orEmpty()
            assertTrue("No temp files should remain after failed atomic write", leftoversAfterFail.isEmpty())

            // 3. Subsequent good export atomically replaces destination and leaves zero temp files
            db.upsertProgress(WatchProgressEntity(fingerprint = "ep_2", positionMs = 30_000L, durationMs = 60_000L))
            val secondExport = backupManager.exportToFile(dest)
            assertTrue(secondExport.isSuccess)
            assertEquals(2, secondExport.getOrThrow())
            val leftoversAfterSuccess = dir.listFiles()?.filter { it.name.endsWith(".tmp") }.orEmpty()
            assertTrue("No temp files should remain after atomic replace", leftoversAfterSuccess.isEmpty())
            assertTrue(dest.readText(Charsets.UTF_8).contains("ep_2"))
        } finally {
            db.close()
        }
    }

    @Test
    fun `M4 backup import rejects unsupported schema versions, invalid identifiers, and out-of-range values before touching DB`() = runBlocking {
        val dir = tempFolder.newFolder("m4-validate")
        val db = KinoDatabase(File(dir, "kino.db"))
        try {
            val backupManager = BackupManager(db)
            db.upsertProgress(WatchProgressEntity(fingerprint = "existing_ep", positionMs = 5_000L, durationMs = 60_000L))

            // 1. Unsupported schemaVersion = 99
            val badSchema = json.encodeToString(VelaBackupPayload(schemaVersion = 99))
            assertTrue(runCatching { backupManager.importFromJson(badSchema) }.isFailure)

            // 2. Negative positionMs
            val negPos = json.encodeToString(
                VelaBackupPayload(
                    schemaVersion = 1,
                    progress = listOf(ProgressBackupItem("bad_ep", positionMs = -50L, durationMs = 10_000L, isWatched = false, lastWatchedAtMs = 100L))
                )
            )
            assertTrue(runCatching { backupManager.importFromJson(negPos) }.isFailure)

            // 3. Blank / control-character fingerprint
            val blankId = json.encodeToString(
                VelaBackupPayload(
                    schemaVersion = 1,
                    progress = listOf(ProgressBackupItem("   ", positionMs = 100L, durationMs = 10_000L, isWatched = false, lastWatchedAtMs = 100L))
                )
            )
            assertTrue(runCatching { backupManager.importFromJson(blankId) }.isFailure)

            // 4. Out-of-range subtitle offset
            val hugeOffset = json.encodeToString(
                VelaBackupPayload(
                    schemaVersion = 1,
                    progress = listOf(ProgressBackupItem("bad_offset", positionMs = 100L, durationMs = 10_000L, isWatched = false, lastWatchedAtMs = 100L, subtitleOffsetMs = 9_999_999L))
                )
            )
            assertTrue(runCatching { backupManager.importFromJson(hugeOffset) }.isFailure)

            // DB must remain completely untouched
            assertEquals(1, db.getAllProgressSnapshot().size)
            assertEquals(5_000L, db.getProgress("existing_ep")?.positionMs)
        } finally {
            db.close()
        }
    }
}
