package com.kino.desktop.data.local

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class KinoDatabaseConcurrencyTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `rolling back a transaction cannot roll back an independent concurrent progress save`() = runBlocking {
        val db = KinoDatabase(File(tempFolder.newFolder("db-c2"), "kino.db"))
        try {
            val txEntered = CompletableDeferred<Unit>()
            val allowRollback = CompletableDeferred<Unit>()

            // Coroutine A: starts a transaction (simulating backup import) and fails mid-way
            val failingTx = async(Dispatchers.Default) {
                runCatching {
                    db.withTransaction {
                        db.upsertProgress(
                            WatchProgressEntity(
                                fingerprint = "imported_ep_1",
                                positionMs = 11_000L,
                                durationMs = 60_000L,
                                lastWatchedAtMs = 1_000L
                            )
                        )
                        txEntered.complete(Unit)
                        allowRollback.await()
                        throw IllegalStateException("Simulated import failure")
                    }
                }
            }

            // Wait until Coroutine A is actively inside its transaction
            txEntered.await()

            // Coroutine B: independent progress save while Coroutine A's transaction is open
            val independentSave = async(Dispatchers.IO) {
                db.upsertProgress(
                    WatchProgressEntity(
                        fingerprint = "live_playback_ep",
                        positionMs = 42_000L,
                        durationMs = 120_000L,
                        lastWatchedAtMs = 2_000L
                    )
                )
            }

            // Give Coroutine B time to reach the DB lock while A's transaction is open
            delay(80)
            allowRollback.complete(Unit)

            val txResult = failingTx.await()
            assertTrue("Expected failing transaction to throw", txResult.isFailure)
            independentSave.await()

            // Rolled-back write from A must NOT exist
            assertNull(
                "Rolled-back transaction write must not persist",
                db.getProgress("imported_ep_1")
            )
            // Independent progress save from B MUST persist intact
            val saved = db.getProgress("live_playback_ep")
            assertNotNull("Independent progress save must survive sibling transaction rollback", saved)
            assertEquals(42_000L, saved!!.positionMs)
        } finally {
            db.close()
        }
    }

    @Test
    fun `nested withTransaction reenters without deadlocking`() = runBlocking {
        val db = KinoDatabase(File(tempFolder.newFolder("db-c2-nested"), "kino.db"))
        try {
            db.withTransaction {
                db.upsertProgress(WatchProgressEntity(fingerprint = "outer_fp", positionMs = 1_000L, durationMs = 10_000L))
                db.withTransaction {
                    db.upsertProgress(WatchProgressEntity(fingerprint = "inner_fp", positionMs = 2_000L, durationMs = 10_000L))
                }
            }
            assertEquals(1_000L, db.getProgress("outer_fp")?.positionMs)
            assertEquals(2_000L, db.getProgress("inner_fp")?.positionMs)
        } finally {
            db.close()
        }
    }
}
