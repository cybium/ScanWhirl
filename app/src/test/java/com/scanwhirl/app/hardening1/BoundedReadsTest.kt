package com.scanwhirl.app.hardening1

import com.scanwhirl.app.util.BoundedReads
import com.scanwhirl.app.util.ContentTooLargeException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files

/**
 * Audit item 14 / BUILD item 2: a whole-file read of user content is capped, and the cap is a
 * typed refusal rather than an untyped crash or a silent short read.
 *
 * The harm: a restored or hand-placed page larger than the device can allocate used to be read
 * with `readBytes()` before any check, so the process died on OOM instead of refusing the file.
 */
class BoundedReadsTest {

    private fun temp(content: ByteArray): File =
        Files.createTempFile("bounded-read", ".bin").toFile().also { it.writeBytes(content) }

    @Test
    fun `a file at the cap is read whole`() {
        val file = temp(ByteArray(8) { it.toByte() })
        assertArrayEquals(ByteArray(8) { it.toByte() }, BoundedReads.readBytes(file, 8, "page"))
    }

    @Test
    fun `a file over the cap is refused with the typed error`() {
        val file = temp(ByteArray(9))
        try {
            BoundedReads.readBytes(file, 8, "page")
            fail("the read must refuse a file over the cap")
        } catch (e: ContentTooLargeException) {
            assertEquals("the refusal names the real cap", 8L, e.capBytes)
            assertEquals("the refusal names the content", "page", e.label)
            assertTrue("it is an IOException so callers can treat it as IO", e is java.io.IOException)
        } finally {
            file.delete()
        }
    }

    @Test
    fun `a stream that exceeds the cap is refused even without a length`() {
        val stream = ByteArrayInputStream(ByteArray(1024))
        try {
            BoundedReads.readBytes(stream, 16, "zip part")
            fail("the stream copy must count real bytes, not trust a declared length")
        } catch (e: ContentTooLargeException) {
            assertEquals(16L, e.capBytes)
        }
    }

    @Test
    fun `text helpers fail closed instead of reading an oversized file`() {
        val file = temp(ByteArray(64))
        assertNull("an oversized receipt is not a receipt", BoundedReads.readTextOrNull(file, 32, "receipt"))
        assertFalse(BoundedReads.fits(file, 32))
        assertNull("a missing file is null, not an exception", BoundedReads.readTextOrNull(File(file, "missing"), 32))
        file.delete()
    }

    @Test
    fun `the off-main probe fires inside the read, on the reading thread`() {
        val file = temp(ByteArray(4))
        val seen = mutableListOf<String>()
        val previous = BoundedReads.probe
        BoundedReads.probe = { label, cap -> seen += "$label:$cap:${Thread.currentThread().name}" }
        try {
            BoundedReads.readBytes(file, 4, "probe")
        } finally {
            BoundedReads.probe = previous
            file.delete()
        }
        assertTrue("the probe actually ran: $seen", seen.any { it.startsWith("probe:4:") })
    }
}
