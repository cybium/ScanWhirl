package com.scanwhirl.app.util.pdfengine

import com.scanwhirl.app.pdf.engine.PdfEngineError
import java.io.BufferedInputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.BufferedOutputStream

/**
 * A lazy, page-at-a-time reader over the bounded text file produced by the contained
 * engine. Only the page returned by [next] is retained; the previous page is not held by
 * the cursor. This is the main-process text budget: at most [DigitalPdfCaps.maxTextCharsPage]
 * characters per page and never more than [DigitalPdfCaps.maxTextChars] in the result.
 */
class PdfTextCursor internal constructor(
    internal val file: File,
    private val owned: Boolean,
    private val caps: DigitalPdfCaps
) : Closeable {

    private val input: DataInputStream
    private var remaining: Int
    private var closed = false
    private var charsReadInternal = 0L
    private var retainedCharsInternal = 0

    init {
        if (file.length() <= 0L || file.length() > caps.maxTextBytes + 16L * 1024 * 1024) {
            throw PdfEngineError.LimitExceeded("text result file")
        }
        input = DataInputStream(BufferedInputStream(file.inputStream()))
        remaining = try {
            input.readInt()
        } catch (e: IOException) {
            runCatching { input.close() }
            if (owned) file.delete()
            throw PdfEngineError.MalformedDocument("the text result could not be read")
        }
        if (remaining < 0 || remaining > caps.maxPages) {
            close()
            throw PdfEngineError.LimitExceeded("text page count")
        }
    }

    /** Returns the next page, or null at the end. The caller must not retain prior pages. */
    fun next(): PdfTextPage? {
        if (closed) return null
        if (remaining == 0) {
            close()
            return null
        }
        try {
            val index = input.readInt()
            val length = input.readInt()
            if (length < 0 || length.toLong() > caps.maxTextPageBytes) {
                throw PdfEngineError.LimitExceeded("text page bytes")
            }
            val bytes = ByteArray(length)
            input.readFully(bytes)
            val text = bytes.toString(Charsets.UTF_8)
            if (text.length > caps.maxTextCharsPage) {
                throw PdfEngineError.LimitExceeded("text page characters")
            }
            if (charsReadInternal + text.length > caps.maxTextChars) {
                throw PdfEngineError.LimitExceeded("text result characters")
            }
            charsReadInternal += text.length
            retainedCharsInternal = text.length
            remaining--
            return PdfTextPage(index, text)
        } catch (e: PdfEngineError) {
            close()
            throw e
        } catch (e: IOException) {
            close()
            throw PdfEngineError.MalformedDocument("the text result could not be read")
        }
    }

    /** Total characters consumed so far; test/accounting visibility. */
    fun charsRead(): Long = charsReadInternal

    /** Characters in the page most recently returned; never the whole result. */
    fun retainedChars(): Int = retainedCharsInternal

    /** Copies the bounded result file to a caller-provided staging path. */
    internal fun copyTo(destination: File) {
        try {
            BufferedInputStream(file.inputStream()).use { source ->
                BufferedOutputStream(FileOutputStream(destination)).use { sink ->
                    source.copyTo(sink)
                }
            }
        } catch (e: IOException) {
            throw PdfEngineError.Io(e)
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        runCatching { input.close() }
        if (owned) file.delete()
    }
}
