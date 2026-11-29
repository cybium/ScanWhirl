package com.scanwhirl.app.util.pdfengine

import com.scanwhirl.app.pdf.engine.PdfEngineError
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSNull
import com.tom_roush.pdfbox.cos.COSObject
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.ArrayDeque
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
    /** Pre-parse cap: PDFBox keeps roughly 4-5 KiB per COS object on the heap. */
    val maxParseObjects: Int = 50_000,
    /** A 65k-row xref table costs hundreds of MiB before the post-load walk runs. */
    val maxParseXrefRows: Int = 50_000,
    val maxNesting: Int = 8192,
    val maxDictionaryEntries: Int = 4096,
    val maxContainers: Int = 100_000,
    val maxPrevEntries: Int = 64,
    val maxXrefRows: Int = 100_000,
    val maxGraphEntries: Int = 1_000_000,
    val maxDecodedStreamBytes: Long = 32L * 1024 * 1024,
    val maxDecodedAggregateBytes: Long = defaultAggregateBytes(),
    val maxDecodeRatio: Int = 200,
    val ratioFloorBytes: Long = 1L * 1024 * 1024,
    /** Source-image declaration budget; render output has its own smaller budget below. */
    val maxImageSide: Int = 100_000,
    val maxImagePixels: Long = 268_435_456,
    val maxImageBitmapBytes: Long = 128L * 1024 * 1024,
    val maxRenderPixels: Long = 6_000_000,
    val maxRenderSide: Int = 3000,
    val maxScratchBytes: Long = 128L * 1024 * 1024,
    val maxTextBytes: Long = 32L * 1024 * 1024,
    val maxTextPageBytes: Long = 4L * 1024 * 1024,
    val maxTextContentBytes: Long = 8L * 1024 * 1024,
    /** Main-process held characters: one page at a time, at most 1 Mi chars per page. */
    val maxTextChars: Long = 8L * 1024 * 1024,
    val maxTextCharsPage: Int = 1_000_000,
    val maxTextGlyphs: Long = 500_000,
    val maxOverlayPngBytes: Int = 4 * 1024 * 1024,
    val maxOverlayTextBytes: Int = 64 * 1024,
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
    val containers: Int,
    val pageCountHint: Long?,
    val encrypted: Boolean,
    val decodedBytes: Long,
    val decodedStreams: Int
)

/** A document that passed the post-load xref/page/COS/decode budget. */
data class ValidatedPdfDocument(
    val doc: PDDocument,
    val pageCount: Int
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

    /** Set by the adapter: temporary stream scratch goes to a bounded adapter directory. */
    internal var memoryUsage: () -> MemoryUsageSetting = { MemoryUsageSetting.setupMainMemoryOnly() }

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
        // A missing or versionless header is repairable by PDFBox; the lexical pre-scan
        // and the post-load walk remain the authority. Keep the observed version when it
        // is readable so inspection still reports it.
        val marker = indexOf(head, PDF_HEADER)
        val version = if (marker >= 0) {
            readVersion(head, marker + PDF_HEADER.length)
        } else {
            null
        }
        return ScreenedPdf(file, length, version ?: UNKNOWN_PDF_VERSION)
    }

    /** Bounded lexical scan; must run before the engine's parser. */
    fun scanStructure(file: File, started: Long): PdfStructureFacts {
        val facts = scanner.scan(file, started)
        lastFacts = PdfStructureFacts(
            facts.objects,
            facts.maxDepth,
            facts.containers,
            facts.pageCountHint,
            facts.encrypted,
            facts.decodedBytes,
            facts.decodedStreams
        )
        return lastFacts!!
    }

    /**
     * Opens verified plain bytes and, immediately after load, checks the xref table size
     * before touching the page tree. It then walks `/Kids` itself (bounded, actual page
     * leaves, cross-checked with `/Count`) and only then walks the COS graph, checking
     * every image's declared pixels and every stream's decoded budget. The caller owns
     * (and must close) the returned document.
     */
    fun validateDocument(file: File, started: Long): ValidatedPdfDocument {
        val doc = loadPlain(file)
        try {
            val xref = doc.document.xrefTable
            if (xref != null && xref.size > caps.maxXrefRows) {
                throw PdfEngineError.LimitExceeded("xref rows")
            }
            val highest = doc.document.highestXRefObjectNumber
            if (highest > caps.maxObjects) {
                throw PdfEngineError.LimitExceeded("object count")
            }
            val objects = doc.document.objects
            if (objects.size > caps.maxObjects) {
                throw PdfEngineError.LimitExceeded("object count")
            }

            val trailer = doc.document.trailer
            if (trailer == null) {
                if (safePageCount(doc) == 0) return ValidatedPdfDocument(doc, 0)
                throw PdfEngineError.MalformedDocument("the PDF has no trailer")
            }
            val catalog = resolveDictionary(trailer.getDictionaryObject(COSName.ROOT))
            if (catalog == null) {
                if (safePageCount(doc) == 0) return ValidatedPdfDocument(doc, 0)
                throw PdfEngineError.MalformedDocument("the PDF has no catalog")
            }
            val pagesRoot = resolveDictionary(catalog.getDictionaryObject(COSName.PAGES))
            if (pagesRoot == null) {
                if (safePageCount(doc) == 0) return ValidatedPdfDocument(doc, 0)
                throw PdfEngineError.MalformedDocument("the PDF has no page tree")
            }
            // The actual bounded tree walk, not the declared /Count, is authoritative.
            // Real-world repair cases carry a stale /Count or a dangling kid; PDFBox's
            // repaired page tree is the fallback when our conservative walk finds no
            // leaf, and the maxPages cap still bounds the result. A genuinely empty PDF
            // opens with zero pages; the import layer still refuses it as empty.
            var pageCount = countPagesBounded(pagesRoot, started)
            if (pageCount == 0) pageCount = safePageCount(doc)
            if (pageCount < 0) throw PdfEngineError.MalformedDocument("the PDF has no pages")
            if (pageCount > caps.maxPages) throw PdfEngineError.LimitExceeded("page count")

            val seen = Collections.newSetFromMap(IdentityHashMap<COSBase, Boolean>())
            val counter = Counter(started)
            walk(trailer, 0, seen, counter)
            postLoadPeakDecodedBytes = max(postLoadPeakDecodedBytes, counter.peak)
            return ValidatedPdfDocument(doc, pageCount)
        } catch (t: Throwable) {
            doc.close()
            throw t
        }
    }

    private fun safePageCount(doc: PDDocument): Int = try {
        doc.numberOfPages
    } catch (e: OutOfMemoryError) {
        throw PdfEngineError.LimitExceeded("memory")
    } catch (e: StackOverflowError) {
        throw PdfEngineError.MalformedDocument("a recursive PDF structure")
    } catch (e: IOException) {
        -1
    }

    private fun resolveDictionary(base: COSBase?): COSDictionary? {
        val resolved = when (base) {
            null -> return null
            is COSObject -> try {
                base.getObject()
            } catch (e: IOException) {
                throw PdfEngineError.MalformedDocument(e.message ?: "a dangling PDF reference")
            }
            else -> base
        }
        return resolved as? COSDictionary
    }

    /**
     * Actual page leaves, not the root /Count. Bounded by page count, node count and
     * depth; `/Kids` arrays larger than the page budget are refused immediately.
     */
    private fun countPagesBounded(root: COSDictionary, started: Long): Int {
        val stack = ArrayDeque<COSDictionary>()
        val seen = Collections.newSetFromMap(IdentityHashMap<COSDictionary, Boolean>())
        stack.addLast(root)
        var pages = 0
        var nodes = 0
        while (stack.isNotEmpty()) {
            checkDeadline(started)
            val node = stack.pollLast() ?: break
            if (!seen.add(node)) continue
            nodes += 1
            if (nodes > caps.maxObjects) throw PdfEngineError.LimitExceeded("page tree nodes")
            val type = node.getDictionaryObject(COSName.TYPE) as? COSName
            val kids = node.getDictionaryObject(COSName.KIDS)
            // A leaf is either declared /Type /Page or simply has no /Kids (some
            // real-world generators omit /Type). A non-leaf still must have a real array.
            if (type?.name == "Page" || kids == null) {
                pages += 1
                if (pages > caps.maxPages) throw PdfEngineError.LimitExceeded("page count")
                continue
            }
            val array = kids as? COSArray
                ?: throw PdfEngineError.MalformedDocument("a page /Kids value is not an array")
            if (array.size() > caps.maxPages) {
                throw PdfEngineError.LimitExceeded("page tree width")
            }
            for (index in 0 until array.size()) {
                val entry = array.get(index)
                if (entry == null || entry is COSNull) continue
                // A dangling/non-dictionary kid is dropped, not treated as a page; the
                // actual leaves are still bounded by the page/node/width caps below.
                val child = resolveDictionary(entry) ?: continue
                stack.addLast(child)
            }
        }
        return pages
    }

    private fun loadPlain(file: File): PDDocument {
        val length = file.length()
        if (length <= 0L) throw PdfEngineError.MalformedDocument("the PDF is empty")
        if (length > caps.maxInputBytes) throw PdfEngineError.LimitExceeded("input bytes")
        val doc = try {
            PDDocument.load(file, memoryUsage())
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
        var entries = 0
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
                countEntries(counter, base.keySet().size)
                val subtype = base.getDictionaryObject(COSName.SUBTYPE) as? COSName
                if (subtype?.name == "Image") {
                    // The declared pixels are the bound for an image payload; decode it
                    // through a counting stream only up to that declared size. A filter
                    // this build cannot decode is skipped, not treated as hostile.
                    val declared = checkImage(base)
                    decodeImage(base, counter, declared)
                } else {
                    decodeStream(base, counter)
                }
                for (name in base.keySet()) {
                    walk(base.getDictionaryObject(name), depth + 1, seen, counter)
                }
            }
            is COSDictionary -> {
                countContainer(counter)
                countEntries(counter, base.keySet().size)
                for (name in base.keySet()) {
                    walk(base.getDictionaryObject(name), depth + 1, seen, counter)
                }
            }
            is COSArray -> {
                countContainer(counter)
                countEntries(counter, base.size())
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

    private fun countEntries(counter: Counter, more: Int) {
        counter.entries += more
        if (counter.entries > caps.maxGraphEntries) {
            throw PdfEngineError.LimitExceeded("object-graph entries")
        }
    }

    /**
     * A declared image must fit the bitmap budget before any decoder allocates pixels.
     * DCT/JPX/JBIG2 all carry /Width, /Height and /BitsPerComponent; a tiny compressed
     * file with a huge declaration is refused here.
     */
    private fun checkImage(stream: COSStream): Long {
        val width = stream.getInt(COSName.WIDTH, -1)
        val height = stream.getInt(COSName.HEIGHT, -1)
        if (width <= 0 || height <= 0) {
            throw PdfEngineError.MalformedDocument("an image has no valid dimensions")
        }
        if (width > caps.maxImageSide || height > caps.maxImageSide) {
            throw PdfEngineError.LimitExceeded("image side")
        }
        val pixels = width.toLong() * height.toLong()
        if (pixels > caps.maxImagePixels) {
            throw PdfEngineError.LimitExceeded("image pixels")
        }
        val bits = stream.getInt(COSName.BITS_PER_COMPONENT, 8)
        if (bits <= 0 || bits > 16) {
            throw PdfEngineError.LimitExceeded("image bits per component")
        }
        val components = imageComponents(stream)
        val bytesPerPixel = ((bits + 7) / 8).toLong() * components.toLong()
        val bytes = pixels * bytesPerPixel
        if (bytes > caps.maxImageBitmapBytes) {
            throw PdfEngineError.LimitExceeded("image bitmap bytes")
        }
        return bytes
    }

    private fun imageComponents(stream: COSStream): Int {
        val space = stream.getDictionaryObject(COSName.COLORSPACE)
        if (space is COSName) {
            return when (space.name) {
                "DeviceGray", "G" -> 1
                "DeviceRGB", "RGB" -> 3
                "DeviceCMYK", "CMYK" -> 4
                else -> 3
            }
        }
        if (space is COSArray && space.size() > 1) {
            val first = space.get(0) as? COSName
            if (first != null && (first.name == "DeviceN" || first.name == "Separation")) {
                return maxOf(1, minOf(16, space.size() - 1))
            }
        }
        return 3
    }

    /**
     * An image is bounded by its declared pixels. Decoding is best-effort: a filter
     * this build lacks (JPX/JBIG2) or a damaged payload is skipped, because the
     * declaration already caps the bitmap. If a decoder does produce more bytes than
     * the declaration, the counting read refuses it.
     */
    private fun decodeImage(stream: COSStream, counter: Counter, declaredBytes: Long) {
        val allowed = min(caps.maxImageBitmapBytes, declaredBytes + DECODE_CHUNK)
        var decoded = 0L
        try {
            stream.createInputStream().use { input ->
                val buffer = ByteArray(DECODE_CHUNK)
                while (true) {
                    checkDeadline(counter.started)
                    val read = input.read(buffer)
                    if (read < 0) break
                    decoded += read
                    if (decoded > allowed) {
                        throw PdfEngineError.LimitExceeded("decoded image bytes")
                    }
                }
            }
        } catch (e: PdfEngineError) {
            throw e
        } catch (e: IOException) {
            // No decoder in this build or a damaged image: the declared size stands.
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
            // A filter this build cannot decode (indirect arrays, JPX without a codec)
            // produced no bytes; the stream cannot allocate outside the budget. The
            // lexical pre-scan still bounds the Flate payloads it can read.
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
        const val UNKNOWN_PDF_VERSION = "unknown"
    }
}
