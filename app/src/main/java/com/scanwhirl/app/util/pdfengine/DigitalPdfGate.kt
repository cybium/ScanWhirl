package com.scanwhirl.app.util.pdfengine

import com.scanwhirl.app.pdf.engine.PdfEngineError
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/** The 64 MiB proposal from DIGITAL_PDF_INTEGRATION §4, further capped at an eighth of the heap. */
private fun defaultInputBytes(): Long =
    minOf(64L * 1024 * 1024, Runtime.getRuntime().maxMemory() / 8)

/** The aggregate decoded budget from DIGITAL_PDF_INTEGRATION §4 (128 MiB or a third of the heap). */
private fun defaultAggregateBytes(): Long =
    minOf(128L * 1024 * 1024, Runtime.getRuntime().maxMemory() / 3)

private fun checkedAdd(left: Long, right: Long): Long {
    if (right > 0 && left > Long.MAX_VALUE - right) {
        throw PdfEngineError.LimitExceeded("disk-space estimate overflow")
    }
    return left + right
}

private fun checkedMultiply(left: Long, right: Long): Long {
    if (left != 0L && right > Long.MAX_VALUE / left) {
        throw PdfEngineError.LimitExceeded("disk-space estimate overflow")
    }
    return left * right
}

/**
 * Hard caps for the hostile-input gate. They are checked before a parser, a bitmap or an
 * output file is allocated, so an oversized file cannot turn into an OutOfMemoryError or a
 * partially written document. Values follow DIGITAL_PDF_INTEGRATION §4; they are proposals
 * until W7b-8 measures peak heap/PSS on API 24/34 and a low-end arm64 device.
 */
data class DigitalPdfCaps(
    val maxInputBytes: Long = defaultInputBytes(),
    val maxOutputBytes: Long = 128L * 1024 * 1024,
    val maxPages: Int = 500,
    val maxObjects: Int = 100_000,
    val maxNesting: Int = 64,
    val maxDecodedStreamBytes: Long = 32L * 1024 * 1024,
    val maxDecodedAggregateBytes: Long = defaultAggregateBytes(),
    val maxRenderPixels: Long = 6_000_000,
    val maxRenderSide: Int = 3000,
    val maxWorkBytes: Long = 256L * 1024 * 1024,
    val reserveBytes: Long = 16L * 1024 * 1024,
    val wallTimeMs: Long = 120_000
)

/** The cheap facts the gate establishes before any PDF parser runs. */
data class ScreenedPdf(val file: File, val bytes: Long, val version: String)

/**
 * The explicit hostile-input gate. Every entry into the digital engine goes through
 * [screen] first; no parser, bitmap or output staging file exists before the cheap
 * bounds pass. Refusals are typed [PdfEngineError]s: [PdfEngineError.MalformedDocument]
 * for a file that is not a trustworthy PDF, [PdfEngineError.LimitExceeded] for a
 * resource cap. A source that is not a regular file is refused rather than followed.
 */
class DigitalPdfGate(val caps: DigitalPdfCaps = DigitalPdfCaps()) {

    fun screen(file: File): ScreenedPdf {
        if (!file.exists()) {
            throw PdfEngineError.MalformedDocument("the source file is missing")
        }
        if (!file.isFile) {
            throw PdfEngineError.MalformedDocument("the source is not a regular file")
        }
        val length = file.length()
        if (length <= 0L) {
            throw PdfEngineError.MalformedDocument("the file is empty")
        }
        if (length > caps.maxInputBytes) {
            throw PdfEngineError.LimitExceeded("input bytes")
        }
        val window = minOf(length, HEADER_WINDOW.toLong()).toInt()
        val head = ByteArray(window)
        try {
            RandomAccessFile(file, "r").use { it.readFully(head) }
        } catch (e: IOException) {
            throw PdfEngineError.MalformedDocument(e.message ?: "the file could not be read")
        }
        val marker = indexOf(head, PDF_HEADER)
        if (marker < 0) {
            throw PdfEngineError.MalformedDocument("the file does not carry a PDF header")
        }
        val version = readVersion(head, marker + PDF_HEADER.length)
            ?: throw PdfEngineError.MalformedDocument("the PDF header has no version")
        return ScreenedPdf(file, length, version)
    }

    fun requirePageCount(pages: Int) {
        if (pages <= 0) throw PdfEngineError.MalformedDocument("the PDF has no pages")
        if (pages > caps.maxPages) throw PdfEngineError.LimitExceeded("page count")
    }

    /** Called before a bitmap is allocated, never after. */
    fun requireRenderPixels(widthPx: Int, heightPx: Int) {
        if (widthPx <= 0 || heightPx <= 0) {
            throw PdfEngineError.MalformedDocument("the page has no drawable area")
        }
        if (widthPx > caps.maxRenderSide || heightPx > caps.maxRenderSide) {
            throw PdfEngineError.LimitExceeded("render side")
        }
        val pixels = widthPx.toLong() * heightPx.toLong()
        if (pixels > caps.maxRenderPixels) {
            throw PdfEngineError.LimitExceeded("render pixels")
        }
    }

    fun requireObjectCount(objects: Int) {
        if (objects > caps.maxObjects) throw PdfEngineError.LimitExceeded("object count")
    }

    fun requireNesting(depth: Int) {
        if (depth > caps.maxNesting) throw PdfEngineError.LimitExceeded("dictionary nesting")
    }

    fun requireStreamBytes(bytes: Long) {
        if (bytes > caps.maxDecodedStreamBytes) {
            throw PdfEngineError.LimitExceeded("decoded stream bytes")
        }
    }

    fun requireAggregateDecodedBytes(bytes: Long) {
        if (bytes > caps.maxDecodedAggregateBytes) {
            throw PdfEngineError.LimitExceeded("aggregate decoded bytes")
        }
    }

    fun requireFreeSpace(required: Long, freeBytes: Long, what: String) {
        if (required > freeBytes) throw PdfEngineError.LimitExceeded("free space for $what")
    }

    /**
     * Conservative preflight for a save: input + output candidates + inserted images +
     * scratch + the 16 MiB reserve. Checked arithmetic; an overflow is a refusal.
     */
    fun requireWorkSpace(
        inputBytes: Long,
        candidateCount: Int,
        insertedBytes: Long,
        freeBytes: Long
    ) {
        if (candidateCount <= 0) {
            throw PdfEngineError.MalformedDocument("no output candidate was planned")
        }
        var required = checkedMultiply(inputBytes, 2)
        required = checkedAdd(required, checkedMultiply(caps.maxOutputBytes, candidateCount.toLong()))
        required = checkedAdd(required, insertedBytes)
        required = checkedAdd(required, caps.reserveBytes)
        if (required > caps.maxWorkBytes) {
            throw PdfEngineError.LimitExceeded("work bytes")
        }
        requireFreeSpace(required, freeBytes, "the save")
    }

    fun checkDeadline(startedNanos: Long) {
        val elapsedMs = (System.nanoTime() - startedNanos) / 1_000_000L
        if (elapsedMs > caps.wallTimeMs) throw PdfEngineError.LimitExceeded("wall time")
    }

    private fun indexOf(haystack: ByteArray, needle: String): Int {
        if (needle.isEmpty() || haystack.size < needle.length) return -1
        val last = haystack.size - needle.length
        outer@ for (i in 0..last) {
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j].code.toByte()) continue@outer
            }
            return i
        }
        return -1
    }

    private fun readVersion(head: ByteArray, from: Int): String? {
        if (from + 2 >= head.size) return null
        val major = head[from].toInt().toChar()
        val dot = head[from + 1].toInt().toChar()
        val minor = head[from + 2].toInt().toChar()
        if (major !in '1'..'2' || dot != '.' || minor !in '0'..'9') return null
        return "$major.$minor"
    }

    private companion object {
        const val PDF_HEADER = "%PDF-"
        const val HEADER_WINDOW = 1024
    }
}
