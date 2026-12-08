package com.kino.desktop.domain

import com.kino.desktop.data.scanner.VideoFingerprinter as Fingerprint
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class FingerprintRegressionTest {
    @Test fun sharedHeadersAndCreditsCanDifferInTheMiddle() {
        val data = ByteArray(1_048_576)
        val first = Fingerprint.fingerprintBytes(data)
        data[data.size / 2] = 42
        val second = Fingerprint.fingerprintBytes(data)
        val legacy = Fingerprint.legacyId(first)
        assertEquals(legacy, Fingerprint.legacyId(second))
        assertNotEquals(first, second)
        val old = mapOf(legacy to "old")
        assertEquals(legacy, Fingerprint.preferExistingIds(listOf(first to "moved"), old)[first])
        val ambiguous = Fingerprint.preferExistingIds(listOf(first to "a", second to "b"), old)
        assertFalse(legacy in ambiguous.values)
    }

    @Test fun newKeySurvivesPhysicalRenameAndMove() {
        val dir = java.nio.file.Files.createTempDirectory("vela").toFile()
        try {
            val source = File(dir, "one.mkv")
            source.writeBytes(ByteArray(200_001) { it.toByte() })
            val id = Fingerprint.fingerprintFile(source)
            assertNotNull(id)
            val target = File(File(dir, "nested").apply { mkdir() }, "two.mkv")
            assertTrue(source.renameTo(target))
            assertEquals(id, Fingerprint.fingerprintFile(target))
        } finally {
            dir.deleteRecursively()
        }
    }
}
