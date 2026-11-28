package com.scanwhirl.app.util.pdfengine

import com.scanwhirl.app.pdf.engine.PdfEngineError
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSObject
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.pdmodel.PDDocument
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.Collections
import java.util.IdentityHashMap
import kotlin.math.max
import kotlin.math.min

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
 * Hard caps for the hostile-input gate. They are enforced by a lexical pre-scan before
 * PDFBox parses, and again by a bounded COS traversal before text/render work; see
 * [DigitalPdfGate]. Values follow DIGITAL_PDF_INTEGRATION §4 and are revised with
 * W7b-8's peak-heap measurements.
 */
data class DigitalPdfCaps(
    val maxInputBytes: Long = defaultInputBytes(),
    val maxOutputBytes: Long = 128L * 1024 * 1024,
    val maxPages: Int = 500,
    val maxObjects: Int = 100_000,
    val maxNesting: Int = 64,
    val maxDecodedStreamBytes: Long = 32L * 1024 * 1024,
    val maxDecodedAggregateBytes: Long = defaultAggregateBytes(),
    val maxDecodeRatio: Int = 200,
    val ratioFloorBytes: Long = 1L * 1024 * 1024,
    val maxRenderPixels: Long = 6_000_000,
    val maxRenderSide: Int = 3000,
    val maxWorkBytes: Long = 512L * 1024 * 1024,
    val reserveBytes: Long = 16L * 1024 * 1024,
    val wallTimeMs: Long = 120_000
)

/** The cheap facts the gate establishes before any PDF parser runs. */
data class ScreenedPdf(val file: File, val bytes: Long, val version: String)

/** What the bounded lexical pre-scan proved about the bytes. */
data class PdfStructureFacts(
    val objects: Int,
    val maxDepth: Int,
    val pageCountHint: Long?,
    val decodedBytes: Long,
    val decodedStreams: Int
)

/**
 * The explicit hostile-input gate.
 *
 * [screen] is the cheap check (existence, regular file, size, `%PDF-` header). [scanStructure]
 * is the bounded lexical pre-scan (objects, dictionary depth, page-tree `/Count`, `/Prev`
 * loops and a streaming Flate budget) that runs before PDFBox parses. [validateDocument]
 * re-opens the verified plain bytes and walks the COS graph, decoding every stream through
 * a counting reader with per-stream, ratio and aggregate caps before text extraction or
 * rendering is allowed. Only then is a handle returned.
 *
 * No decoded stream is ever retained: the counters discard chunks, so a bomb is refused
 * after at most one read chunk beyond its cap. This is a barrier, not a full PDF parser;
 * files it cannot classify are left to PDFBox and the post-load walk, which fails closed.
 */
class DigitalPdfGate(val caps: DigitalPdfCaps = DigitalPdfCaps()) {

    private val scanner = PdfStructureScan(caps)

    internal var lastFacts: PdfStructureFacts? = null
        private set

    internal var postLoadPeakDecodedBytes: Long = 0L
        private set

    /** Test visibility: the largest amount of decoded bytes a single stream produced. */
    internal val peakDecodedBytes: Long
        get() = max(scanner.peakDecodedBytes, postLoadPeakDecodedBytes)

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
            throw PdfEngineError.Io(e)
        }
        val marker = indexOf(head, PDF_HEADER)
        if (marker < 0) {
            throw PdfEngineError.MalformedDocument("the file does not carry a PDF header")
        }
        val version = readVersion(head, marker + PDF_HEADER.length)
            ?: throw PdfEngineError.MalformedDocument("the PDF header has no version")
        return ScreenedPdf(file, length, version)
    }

    /** Bounded lexical scan; must run before the engine's parser. */
    fun scanStructure(file: File, started: Long): PdfStructureFacts {
        val facts = scanner.scan(file, started)
        lastFacts = PdfStructureFacts(
            facts.objects, facts.maxDepth, facts.pageCountHint, facts.decodedBytes, facts.decodedStreams
        )
        return lastFacts!!
    }

    /**
     * Opens verified plain bytes, checks the page count from the root Pages dictionary
     * before materialising the page tree, then walks the COS graph and decodes every
     * stream through the counting budget. The caller owns (and must close) the document.
     */
    fun validateDocument(file: File, started: Long): PDDocument {
        val doc = loadPlain(file)
        try {
            val pages = doc.pages?.cosObject
                ?: throw PdfEngineError.MalformedDocument("the PDF has no page tree")
            val declared = pages.getInt(COSName.COUNT, -1)
            if (declared > caps.maxPages) {
                throw PdfEngineError.LimitExceeded("page count")
            }
            if (declared < 0) {
                throw PdfEngineError.MalformedDocument("the page tree has no /Count")
            }
            val count = doc.numberOfPages
            if (count <= 0) throw PdfEngineError.MalformedDocument("the PDF has no pages")
            if (count > caps.maxPages) throw PdfEngineError.LimitExceeded("page count")

            val objects = doc.document.objects
            if (objects.size > caps.maxObjects) {
                throw PdfEngineError.LimitExceeded("object count")
            }
            val seen = Collections.newSetFromMap(IdentityHashMap<COSBase, Boolean>())
            val counter = Counter(started)
            walk(doc.document.trailer, 0, seen, counter)
            postLoadPeakDecodedBytes = max(postLoadPeakDecodedBytes, counter.peak)
            return doc
        } catch (t: Throwable) {
            doc.close()
            throw t
        }
    }

    private fun loadPlain(file: File): PDDocument {
        val doc = try {
            PDDocument.load(file)
        } catch (e: PdfEngineError) {
            throw e
        } catch (t: Throwable) {
            if (t is NoClassDefFoundError || t is ClassNotFoundException ||
                t.javaClass.name.contains("encryption") ||
                t.message?.contains("Bouncy", ignoreCase = true) == true
            ) {
                throw PdfEngineError.UnsupportedFeature("a password protection this build cannot read")
            }
            if (t is StackOverflowError) {
                throw PdfEngineError.MalformedDocument("a recursive PDF structure")
            }
            if (t is OutOfMemoryError) throw PdfEngineError.LimitExceeded("memory")
            if (t is IOException) {
                throw PdfEngineError.MalformedDocument(t.message ?: "unreadable PDF")
            }
            throw PdfEngineError.Io(t)
        }
        if (doc.isEncrypted || doc.document.trailer?.containsKey(COSName.ENCRYPT) == true) {
            doc.close()
            throw PdfEngineError.UnsupportedFeature("an encrypted PDF reached the plain gate")
        }
        return doc
    }

    private inner class Counter(val started: Long) {
        var containers = 0
        var decoded = 0L
        var peak = 0L
    }

    private fun walk(base: COSBase?, depth: Int, seen: MutableSet<COSBase>, counter: Counter) {
        if (base == null) return
        if (depth > caps.maxNesting) {
            throw PdfEngineError.LimitExceeded("dictionary nesting")
        }
        if (!seen.add(base)) return
        checkDeadline(counter.started)
        when (base) {
            is COSObject -> {
                val resolved = try {
                    base.getObject()
                } catch (e: IOException) {
                    throw PdfEngineError.MalformedDocument(e.message ?: "a dangling PDF reference")
                }
                walk(resolved, depth, seen, counter)
            }
            is COSStream -> {
                countContainer(counter)
                decodeStream(base, counter)
                for (name in base.keySet()) {
                    walk(base.getDictionaryObject(name), depth + 1, seen, counter)
                }
            }
            is COSDictionary -> {
                countContainer(counter)
                for (name in base.keySet()) {
                    walk(base.getDictionaryObject(name), depth + 1, seen, counter)
                }
            }
            is COSArray -> {
                countContainer(counter)
                for (index in 0 until base.size()) {
                    walk(base.get(index), depth + 1, seen, counter)
                }
            }
            else -> Unit
        }
    }

    private fun countContainer(counter: Counter) {
        counter.containers += 1
        if (counter.containers > caps.maxObjects) {
            throw PdfEngineError.LimitExceeded("object count")
        }
    }

    private fun decodeStream(stream: COSStream, counter: Counter) {
        val compressed = try {
            maxOf(1L, stream.length)
        } catch (e: IOException) {
            throw PdfEngineError.MalformedDocument(e.message ?: "an unreadable stream length")
        }
        val ratioLimit = max(compressed * caps.maxDecodeRatio, caps.ratioFloorBytes)
        val allowed = min(caps.maxDecodedStreamBytes, ratioLimit)
        var decoded = 0L
        try {
            stream.createInputStream().use { input ->
                val buffer = ByteArray(DECODE_CHUNK)
                while (true) {
                    checkDeadline(counter.started)
                    val read = input.read(buffer)
                    if (read < 0) break
                    decoded += read
                    counter.peak = max(counter.peak, decoded)
                    postLoadPeakDecodedBytes = max(postLoadPeakDecodedBytes, decoded)
                    if (decoded > allowed) {
                        throw PdfEngineError.LimitExceeded("decoded stream bytes")
                    }
                    counter.decoded += read
                    if (counter.decoded > caps.maxDecodedAggregateBytes) {
                        throw PdfEngineError.LimitExceeded("aggregate decoded bytes")
                    }
                }
            }
        } catch (e: PdfEngineError) {
            throw e
        } catch (e: IOException) {
            // A filter this build cannot bound (for example JPX without its decoder) is
            // refused instead of being allowed to allocate outside the budget.
            throw PdfEngineError.UnsupportedFeature("a stream filter ScanWhirl cannot bound")
        }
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
     * Conservative preflight for a save: 2x input + one candidate per planned output +
     * inserted images + the 16 MiB reserve, checked against the destination's actual
     * usable bytes. Checked arithmetic; an overflow is a refusal.
     */
    fun requireWorkSpace(
        inputBytes: Long,
        candidateCount: Int,
        candidateBytes: Long,
        insertedBytes: Long,
        freeBytes: Long
    ) {
        if (candidateCount <= 0) {
            throw PdfEngineError.MalformedDocument("no output candidate was planned")
        }
        var required = checkedMultiply(inputBytes, 2)
        required = checkedAdd(required, checkedMultiply(candidateBytes, candidateCount.toLong()))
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
        const val DECODE_CHUNK = 64 * 1024
    }
}
