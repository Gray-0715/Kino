package com.vela.player.data.scanner

import android.content.ContentResolver
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.security.MessageDigest

/**
 * Keep the legacy size + SHA-256(head, tail) prefix. For files larger than
 * 128 KiB also sample three interior blocks to distinguish common headers,
 * credits and padding. This is a bounded content ID, not an integrity check.
 */
object VideoFingerprinter {
    private const val CHUNK = 64 * 1024
    private const val SAMPLE = 8 * 1024

    internal fun legacyId(id: String): String = id.substringBefore("_v2_")

    /** Keep existing watch, override and history keys when a v1 file moves. */
    internal fun preferExistingIds(
        candidates: List<Pair<String, String>>,
        existingUris: Map<String, String>
    ): Map<String, String> {
        val ids = candidates.associate { it.first to it.first }.toMutableMap()
        for ((legacy, files) in candidates.groupBy { legacyId(it.first) }) {
            if (legacy in ids) continue
            val previousUri = existingUris[legacy] ?: continue
            val match = files.firstOrNull { it.second == previousUri }?.first
                ?: files.map { it.first }.distinct().singleOrNull() ?: continue
            if (match !in existingUris) ids[match] = legacy
        }
        return ids
    }

    fun fingerprintFile(file: File): String? = runCatching {
        if (!file.isFile) return@runCatching null
        FileInputStream(file).use { fingerprintChannel(it.channel)?.first }
    }.getOrNull()

    fun fingerprintUri(contentResolver: ContentResolver, uri: Uri): Pair<String, Long>? = runCatching {
        val fd = contentResolver.openFileDescriptor(uri, "r") ?: return@runCatching null
        ParcelFileDescriptor.AutoCloseInputStream(fd).use { fingerprintChannel(it.channel) }
    }.getOrNull()

    private fun fingerprintChannel(channel: FileChannel): Pair<String, Long>? {
        val size = channel.size()
        if (size <= 0) return null
        val id = fingerprint(size) { offset, buf ->
            channel.position(offset)
            while (buf.hasRemaining()) {
                check(channel.read(buf) > 0) { "Incomplete fingerprint block" }
            }
        }
        return if (channel.size() == size) id to size else null
    }

    fun fingerprintBytes(data: ByteArray): String = fingerprint(data.size.toLong()) { offset, buf ->
        buf.put(data, offset.toInt(), buf.remaining())
    }

    private inline fun fingerprint(size: Long, read: (Long, ByteBuffer) -> Unit): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(ByteBuffer.allocate(8).putLong(size).array())
        val buf = ByteBuffer.allocate(minOf(CHUNK.toLong(), size).toInt())
        read(0, buf)
        digest.update(buf.array())
        if (size > CHUNK) {
            buf.clear()
            read(size - CHUNK, buf)
            digest.update(buf.array())
        }
        val legacy = "${size}_${digest.digest().toHexString()}"
        if (size <= CHUNK * 2) return legacy
        val gap = size - CHUNK * 2
        if (gap <= SAMPLE * 3) {
            buf.clear()
            buf.limit(gap.toInt())
            read(CHUNK.toLong(), buf)
            digest.update(buf.array(), 0, gap.toInt())
        } else {
            for (part in 1..3) {
                buf.clear()
                buf.limit(SAMPLE)
                read(CHUNK + (gap / 4) * part - SAMPLE / 2, buf)
                digest.update(buf.array(), 0, SAMPLE)
            }
        }
        return "${legacy}_v2_${digest.digest().toHexString()}"
    }
}
