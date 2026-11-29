package com.scanwhirl.app.util

import android.app.Application
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream

/** A3: destination writes never truncate/delete and must read back exactly. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SafeDestinationTest {

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val uri: Uri = Uri.parse("content://scanwhirl-test/safe-destination.bin")

    private fun source(bytes: ByteArray): File =
        File(app.cacheDir, "safe-destination-${System.nanoTime()}.bin").apply { writeBytes(bytes) }

    @Test
    fun existingContentIsNeverOverwrittenOrDeleted() {
        val sink = ByteArrayOutputStream()
        shadowOf(app.contentResolver).registerInputStream(uri, ByteArrayInputStream(byteArrayOf(7, 7, 7)))
        shadowOf(app.contentResolver).registerOutputStream(uri, sink)

        assertThrows(SafeDestination.DestinationNotEmptyException::class.java) {
            SafeDestination.publish(app.contentResolver, uri, source(byteArrayOf(1, 2, 3)))
        }
        assertEquals("not one byte is written over an occupied target", 0, sink.size())
    }

    @Test
    fun aProviderThatServesDifferentBytesFailsWithoutDeleting() {
        val sink = ByteArrayOutputStream()
        val served = WrongAfterEmptyStream()
        shadowOf(app.contentResolver).registerInputStream(uri, served)
        shadowOf(app.contentResolver).registerOutputStream(uri, sink)

        assertThrows(IOException::class.java) {
            SafeDestination.publish(app.contentResolver, uri, source(byteArrayOf(1, 2, 3, 4)))
        }
        assertTrue("the attempted bytes are still in the provider", sink.size() > 0)
    }

    @Test
    fun aReadableDestinationIsVerifiedByteForByte() {
        val sink = ByteArrayOutputStream()
        shadowOf(app.contentResolver).registerInputStream(uri, SinkBackedStream(sink))
        shadowOf(app.contentResolver).registerOutputStream(uri, sink)
        val bytes = "fictional archive".toByteArray()

        SafeDestination.publish(app.contentResolver, uri, source(bytes))

        assertArrayEquals(bytes, sink.toByteArray())
    }

    /** Empty for the preflight read, then different bytes for the readback. */
    private class WrongAfterEmptyStream : InputStream() {
        private var preflight = true
        private var sent = 0
        private val wrong = byteArrayOf(0x41, 0x42, 0x43)

        override fun read(): Int {
            if (preflight) {
                preflight = false
                return -1
            }
            return if (sent < wrong.size) wrong[sent++].toInt() and 0xFF else -1
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (preflight) {
                preflight = false
                return -1
            }
            if (sent >= wrong.size || len <= 0) return -1
            val count = minOf(len, wrong.size - sent)
            System.arraycopy(wrong, sent, b, off, count)
            sent += count
            return count
        }
    }

    /** Fresh stream over the bytes currently in [sink]. */
    private class SinkBackedStream(private val sink: ByteArrayOutputStream) : InputStream() {
        private var index = 0
        override fun read(): Int {
            val bytes = sink.toByteArray()
            return if (index < bytes.size) bytes[index++].toInt() and 0xFF else -1
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val bytes = sink.toByteArray()
            if (index >= bytes.size) return -1
            val count = minOf(len, bytes.size - index)
            System.arraycopy(bytes, index, b, off, count)
            index += count
            return count
        }
    }
}
