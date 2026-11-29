package com.scanwhirl.app.util

import androidx.annotation.VisibleForTesting
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.charset.Charset

/**
 * Audit item 14: `File.readBytes()` on user content allocates whatever the file happens to be.
 * A restored, imported or hand-placed page can therefore exhaust a low-memory device before any
 * later decode/size check runs. Every whole-file read of user content goes through here instead:
 *
 *  - the cheap `length()` check refuses an obviously oversized file before allocating;
 *  - the stream copy still counts every byte, so a lying length (or a growing file) cannot pass;
 *  - the cap is reported as a typed [ContentTooLargeException], never as a generic failure.
 *
 * Callers that cannot show a specific message keep their existing fail-closed handling; the type
 * is there so the boundary is distinguishable instead of looking like a torn or corrupt file.
 */
class ContentTooLargeException(
    val capBytes: Long,
    val label: String
) : IOException("$label exceeds the $capBytes-byte cap")

object BoundedReads {

    private const val CHUNK = 64 * 1024

    /**
     * Test seam: invoked on the thread that is about to touch the file, with a short label and
     * the cap. The app leaves it null; tests install a probe that records the thread so a
     * StrictMode-style check can prove user-file reads never run on the main thread.
     */
    @Volatile
    @VisibleForTesting
    internal var probe: ((label: String, cap: Long) -> Unit)? = null

    /** Whole-file read with a hard cap. Throws [ContentTooLargeException] at the cap. */
    fun readBytes(file: File, capBytes: Long, label: String = "file"): ByteArray {
        probe?.invoke(label, capBytes)
        require(capBytes > 0) { "cap must be positive" }
        val declared = file.length()
        if (declared > capBytes) throw ContentTooLargeException(capBytes, label)
        return file.inputStream().use { readBytes(it, capBytes, label) }
    }

    /** Stream read with a hard cap. Used for provider/zip entries whose length may be unknown. */
    fun readBytes(input: InputStream, capBytes: Long, label: String = "stream"): ByteArray {
        probe?.invoke(label, capBytes)
        require(capBytes > 0) { "cap must be positive" }
        val out = ByteArrayOutputStream(minOf(capBytes, CHUNK.toLong()).toInt())
        val buffer = ByteArray(CHUNK)
        var total = 0L
        while (true) {
            // At the cap, ask for at most one extra byte so EOF is distinguishable from overflow.
            val want = minOf(CHUNK.toLong(), capBytes - total + 1).toInt()
            val n = input.read(buffer, 0, want)
            if (n < 0) return out.toByteArray()
            if (n == 0) continue
            if (n.toLong() > capBytes - total) throw ContentTooLargeException(capBytes, label)
            out.write(buffer, 0, n)
            total += n
        }
    }

    /** Whole-file text read with a hard cap, for app-authored manifests and receipts. */
    fun readText(
        file: File,
        capBytes: Long,
        label: String = "file",
        charset: Charset = Charsets.UTF_8
    ): String = String(readBytes(file, capBytes, label), charset)

    /**
     * True when a file is small enough to be read whole. A caller that only needs a yes/no can
     * avoid allocating at all; a file whose length cannot be trusted still passes through
     * [readBytes], which counts the real bytes.
     */
    fun fits(file: File, capBytes: Long): Boolean = file.length() in 0..capBytes

    /** A small text file's contents, or null when it is missing or over [capBytes]. */
    fun readTextOrNull(file: File, capBytes: Long, label: String = "file"): String? = try {
        if (!file.isFile || !fits(file, capBytes)) null else readText(file, capBytes, label)
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    }
}
