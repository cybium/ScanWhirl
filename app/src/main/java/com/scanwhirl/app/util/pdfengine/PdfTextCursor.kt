package com.scanwhirl.app.util.pdfengine

import android.os.Looper
import com.scanwhirl.app.pdf.engine.PdfEngineError
import java.io.ByteArrayInputStream
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.io.RandomAccessFile

internal fun DigitalPdfCaps.textFileLimit(): Long = maxTextBytes + 4L + 12L * maxPages

/**
 * Process-wide admission: a single text file and a single render lease; all decodes
 * check current heap headroom before allocating. The PDF's aggregate size does not
 * increase resident text memory. Tests can inject a small heap without forcing an OOM.
 */
internal class MainPdfMemory(
    private val maxHeap: () -> Long = { Runtime.getRuntime().maxMemory() },
    private val headroom: () -> Long = {
        Runtime.getRuntime().let { it.maxMemory() - (it.totalMemory() - it.freeMemory()) }
    }
) {
    private var cursorOpen = false
    private var renderBytes = 0L
    internal var peakTextDecodeBytes = 0L
        private set

    @Synchronized
    fun openCursor(): Closeable {
        if (cursorOpen) throw PdfEngineError.LimitExceeded("an active text cursor")
        cursorOpen = true
        return Closeable { synchronized(this) { cursorOpen = false } }
    }

    @Synchronized
    fun <T> decodeText(bytes: Long, decode: () -> T): T {
        admit(bytes)
        peakTextDecodeBytes = maxOf(peakTextDecodeBytes, bytes)
        return decode()
    }

    @Synchronized
    fun render(bytes: Long, decode: () -> android.graphics.Bitmap): PdfRenderedPage {
        if (renderBytes != 0L) throw PdfEngineError.LimitExceeded("an active rendered page")
        admit(bytes * 2L + 1024 * 1024)
        val bitmap = decode()
        renderBytes = bytes
        return PdfRenderedPage(bitmap) { synchronized(this) { renderBytes = 0 } }
    }

    private fun admit(bytes: Long) {
        // Render memory can be native on newer Android; still count it in this budget.
        val budget = minOf(maxHeap() / 8L, headroom() - 8L * 1024 * 1024)
        if (bytes + renderBytes > budget) throw PdfEngineError.LimitExceeded("PDF result memory")
    }
}

/**
 * Single-consumer, off-UI, lazy text delivery. Use each page before requesting the
 * next; do not accumulate the strings. Close even on early exit. The cursor owns
 * the staged result, retains no page text, and refuses malformed framing before
 * allocating a page buffer.
 */
class PdfTextCursor internal constructor(
    private val file: File,
    private val caps: DigitalPdfCaps,
    private val memory: MainPdfMemory? = null,
    private val lease: Closeable? = null,
    private val enforceWorkerThread: Boolean = false,
    expectedPages: IntArray? = null
) : Closeable {
    private val input: RandomAccessFile
    val pageCount: Int
    private var remaining: Int
    private var closed = false

    init {
        val length = file.length()
        if (length > caps.textFileLimit()) throw PdfEngineError.LimitExceeded("text result file")
        val opened = try {
            RandomAccessFile(file, "r")
        } catch (e: IOException) {
            throw PdfEngineError.Io(e)
        }
        try {
            pageCount = opened.readInt()
            if (pageCount !in 0..caps.maxPages) throw PdfEngineError.LimitExceeded("text page count")
            if (expectedPages != null && expectedPages.size != pageCount) invalid()
            var totalBytes = 0L
            var totalChars = 0L
            repeat(pageCount) { i ->
                val index = opened.readInt()
                if (index !in 0 until caps.maxPages || (expectedPages != null && expectedPages[i] != index)) {
                    invalid()
                }
                val bytes = opened.readInt()
                val chars = opened.readInt()
                requirePageSize(bytes, chars)
                totalBytes += bytes
                totalChars += chars
                if (totalBytes > caps.maxTextBytes || totalChars > caps.maxTextChars) {
                    throw PdfEngineError.LimitExceeded("text result size")
                }
                val next = opened.filePointer + bytes
                if (next > length) invalid()
                opened.seek(next)
            }
            if (opened.filePointer != length) invalid()
            opened.seek(4)
            remaining = pageCount
            input = opened
        } catch (t: Throwable) {
            runCatching { opened.close() }
            if (t is IOException) invalid()
            throw t
        }
    }

    /** Returns one page or null at end. The cursor does not retain the returned page. */
    @Synchronized
    @Throws(PdfEngineError::class)
    fun next(): PdfTextPage? {
        if (closed) return null
        if (enforceWorkerThread && Looper.myLooper() == Looper.getMainLooper()) {
            throw IllegalStateException("PdfTextCursor must not be advanced on the main thread")
        }
        if (remaining == 0) {
            close()
            return null
        }
        try {
            val index = input.readInt()
            val bytes = input.readInt()
            val chars = input.readInt()
            requirePageSize(bytes, chars)
            val decode = {
                val encoded = ByteArray(bytes)
                input.readFully(encoded)
                val out = CharArray(chars)
                val reader = InputStreamReader(ByteArrayInputStream(encoded), Charsets.UTF_8.newDecoder())
                var read = 0
                while (read < chars) {
                    val n = reader.read(out, read, chars - read)
                    if (n < 0) invalid()
                    read += n
                }
                if (reader.read() != -1) invalid()
                PdfTextPage(index, String(out))
            }
            val page = memory?.decodeText(bytes + 4L * chars + 64 * 1024, decode) ?: decode()
            remaining--
            return page
        } catch (t: Throwable) {
            close()
            if (t is IOException) invalid()
            throw t
        }
    }

    private fun requirePageSize(bytes: Int, chars: Int) {
        if (bytes < 0 || bytes > caps.maxTextPageBytes) throw PdfEngineError.LimitExceeded("text page bytes")
        if (chars < 0 || chars > caps.maxTextCharsPage) throw PdfEngineError.LimitExceeded("text page characters")
        if (chars > bytes) invalid()
    }

    private fun invalid(): Nothing = throw PdfEngineError.VerificationFailed("invalid text result")

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        try {
            runCatching { input.close() }
            file.delete()
        } finally {
            lease?.close()
        }
    }
}
