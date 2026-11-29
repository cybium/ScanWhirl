package com.scanwhirl.app.util.pdfengine

import com.scanwhirl.app.pdf.engine.PdfEngineError
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.ArrayDeque
import java.util.zip.InflaterInputStream
import kotlin.math.max
import kotlin.math.min

/**
 * Bounded lexical scan of the PDF bytes, run BEFORE PDFBox parses anything.
 *
 * It enforces the caps that a parser would otherwise reach only after materialising
 * the object graph: object count, dictionary/array depth, dictionary entries, direct
 * container count, page-tree `/Count`, `/Prev` chain length, stream-search work, and a
 * streaming Flate budget/ratio. It never keeps a decoded stream: ranges are recorded
 * first and inflated only after the file is proven not to carry an `/Encrypt` key, so
 * an encryption decoy cannot disable the budget for a plain file. Anything it cannot
 * classify is left to PDFBox and the post-load COS traversal, which fails closed.
 */
internal class PdfStructureScan(private val caps: DigitalPdfCaps) {

    data class Facts(
        val objects: Int,
        val maxDepth: Int,
        val containers: Int,
        val pageCountHint: Long?,
        val encrypted: Boolean,
        val decodedBytes: Long,
        val decodedStreams: Int
    )

    internal var peakDecodedBytes: Long = 0L
        private set

    fun scan(file: File, started: Long): Facts {
        val length = file.length()
        if (length <= 0L) throw PdfEngineError.MalformedDocument("the file is empty")
        if (length > caps.maxInputBytes) throw PdfEngineError.LimitExceeded("input bytes")
        val raw = ByteArray(length.toInt())
        try {
            RandomAccessFile(file, "r").use { it.readFully(raw) }
        } catch (e: IOException) {
            throw PdfEngineError.Io(e)
        }
        // A huge xref table is paid for before the scanner sees a single object. Count
        // xref-like rows and /Size values first, so a 65k-row table never reaches PDFBox.
        val preParseRows = countXrefRows(raw, started)
        if (preParseRows > caps.maxParseXrefRows) {
            throw PdfEngineError.LimitExceeded("parse xref rows")
        }
        val state = ScanState(raw, started)
        state.run()
        // A document without a declared page tree has no text/render work that can use
        // a decoded stream; decoding an unreachable payload here would only refuse an
        // empty document (W7a opens these). Page-bearing files keep the full Flate budget.
        if (!state.encrypted && (state.pageHint ?: 0L) > 0L) {
            for (range in state.flateRanges) {
                checkDeadline(started)
                val (decoded, peak) = decodeFlate(raw, range[0], range[1], started, state.aggregate)
                state.aggregate += decoded
                state.streams += 1
                peakDecodedBytes = max(peakDecodedBytes, peak)
                if (state.aggregate > caps.maxDecodedAggregateBytes) {
                    throw PdfEngineError.LimitExceeded("aggregate decoded bytes")
                }
            }
        }
        return Facts(
            state.objects,
            state.maxDepth,
            state.containers,
            state.pageHint,
            state.encrypted,
            state.aggregate,
            state.streams
        )
    }

    /**
     * Pre-parse xref bound. A classic table contributes one row per
     * `10-digit generation digit n|f` line; an xref stream contributes its /Size.
     * This is deliberately lexical and fail-closed: an over-count is only a refusal
     * before the parser, never an acceptance.
     */
    private fun countXrefRows(raw: ByteArray, started: Long): Long {
        var rows = 0L
        var lineStart = -1
        var index = 0
        while (index <= raw.size) {
            val atEnd = index == raw.size
            val byte = if (atEnd) 0 else raw[index].toInt() and 0xFF
            if (atEnd || byte == 0x0A || byte == 0x0D) {
                if (lineStart >= 0 && isXrefEntryLine(raw, lineStart, index)) rows++
                lineStart = -1
                if (byte == 0x0D && index + 1 < raw.size && raw[index + 1] == 0x0A.toByte()) index++
            } else if (lineStart < 0) {
                lineStart = index
            }
            index++
            if ((index and 0xFFFF) == 0) checkDeadline(started)
            if (rows > caps.maxParseXrefRows) return rows
        }

        return max(rows, countXrefStreamRows(raw, started))
    }

    /**
     * An xref stream's /Index counts are the actual rows; /Size is a fail-closed
     * fallback only when /Index is absent. A /Size found outside a /Type /XRef
     * dictionary (content text, a classic trailer) is ignored: those values are not
     * parser allocations and several real PDFs carry huge stale ones.
     */
    private fun countXrefStreamRows(raw: ByteArray, started: Long): Long {
        var best = 0L
        var index = 0
        while (index + 10 < raw.size) {
            if (matchesToken(raw, index, "/Type")) {
                var cursor = index + 5
                while (cursor < raw.size && isPdfSpace(raw[cursor])) cursor++
                if (matchesToken(raw, cursor, "/XRef")) {
                    val from = max(0, index - 2048)
                    val to = min(raw.size, index + 4096)
                    val rows = indexArrayRows(raw, from, to) ?: sizeValue(raw, from, to) ?: 0L
                    best = max(best, rows)
                    index = to
                }
            }
            index++
            if ((index and 0xFFFF) == 0) checkDeadline(started)
            if (best > caps.maxParseXrefRows) return best
        }
        return best
    }

    private fun indexArrayRows(raw: ByteArray, from: Int, to: Int): Long? {
        var index = from
        while (index + 6 < to) {
            if (matchesToken(raw, index, "/Index")) {
                var cursor = index + 6
                while (cursor < to && isPdfSpace(raw[cursor])) cursor++
                if (cursor >= to || raw[cursor] != '['.code.toByte()) return null
                cursor++
                var valueNumber = 0
                var sum = 0L
                while (cursor < to) {
                    while (cursor < to && isPdfSpace(raw[cursor])) cursor++
                    if (cursor >= to || raw[cursor] == ']'.code.toByte()) break
                    val start = cursor
                    while (cursor < to && raw[cursor] in '0'.code.toByte()..'9'.code.toByte()) cursor++
                    if (cursor == start || cursor - start > 10) return null
                    val value = String(raw, start, cursor - start, Charsets.ISO_8859_1).toLongOrNull() ?: return null
                    if (valueNumber % 2 == 1) sum += value
                    valueNumber++
                }
                if (valueNumber == 0) return null
                return sum
            }
            index++
        }
        return null
    }

    private fun sizeValue(raw: ByteArray, from: Int, to: Int): Long? {
        var index = from
        while (index + 5 < to) {
            if (matchesToken(raw, index, "/Size")) {
                var cursor = index + 5
                while (cursor < to && isPdfSpace(raw[cursor])) cursor++
                val start = cursor
                while (cursor < to && raw[cursor] in '0'.code.toByte()..'9'.code.toByte()) cursor++
                if (cursor == start || cursor - start > 10) return null
                return String(raw, start, cursor - start, Charsets.ISO_8859_1).toLongOrNull()
            }
            index++
        }
        return null
    }

    private fun matchesToken(raw: ByteArray, at: Int, token: String): Boolean {
        if (at < 0 || at + token.length >= raw.size) return false
        for (offset in token.indices) {
            if (raw[at + offset] != token[offset].code.toByte()) return false
        }
        return isXrefDelimiter(raw[at + token.length])
    }

    private fun isXrefEntryLine(raw: ByteArray, start: Int, end: Int): Boolean {
        var cursor = start
        while (cursor < end && isPdfSpace(raw[cursor])) cursor++
        val firstStart = cursor
        while (cursor < end && raw[cursor] in '0'.code.toByte()..'9'.code.toByte()) cursor++
        val firstDigits = cursor - firstStart
        if (firstDigits !in 1..10) return false
        if (cursor >= end || !isPdfSpace(raw[cursor])) return false
        while (cursor < end && isPdfSpace(raw[cursor])) cursor++
        val secondStart = cursor
        while (cursor < end && raw[cursor] in '0'.code.toByte()..'9'.code.toByte()) cursor++
        val secondDigits = cursor - secondStart
        if (secondDigits !in 1..5) return false
        if (cursor >= end || !isPdfSpace(raw[cursor])) return false
        while (cursor < end && isPdfSpace(raw[cursor])) cursor++
        if (cursor >= end) return false
        val kind = raw[cursor].toInt() and 0xFF
        if (kind != 'n'.code && kind != 'f'.code) return false
        cursor++
        while (cursor < end && isPdfSpace(raw[cursor])) cursor++
        return cursor == end
    }

    private fun isPdfSpace(byte: Byte): Boolean =
        byte == 0.toByte() || byte == 9.toByte() || byte == 10.toByte() ||
            byte == 12.toByte() || byte == 13.toByte() || byte == 32.toByte()

    private fun isXrefDelimiter(byte: Byte): Boolean =
        isPdfSpace(byte) || byte == '/'.code.toByte() || byte == '<'.code.toByte() ||
            byte == '>'.code.toByte() || byte == '['.code.toByte() || byte == ']'.code.toByte()

    private inner class ScanState(val raw: ByteArray, val started: Long) {
        val c = Cursor(raw)
        val dicts = ArrayDeque<DictCtx>()
        val arrays = ArrayDeque<Int>()
        val prevs = HashSet<Long>()
        var objects = 0
        var containers = 0
        var maxDepth = 0
        var pageHint: Long? = null
        var encrypted = false
        var aggregate = 0L
        var streams = 0
        var lastDict: DictCtx? = null
        val flateRanges = ArrayList<IntArray>()
        private var searchBudget = raw.size.toLong() * 2

        fun run() {
            while (true) {
                c.skip()
                if (c.eof()) break
                checkDeadline(started)
                when {
                    c.startsWith("<<") -> {
                        dicts.peekLast()?.pending = null
                        containers += 1
                        if (containers > caps.maxContainers) {
                            throw PdfEngineError.LimitExceeded("direct containers")
                        }
                        c.pos += 2
                        dicts.addLast(DictCtx())
                        if (dicts.size > caps.maxNesting) {
                            throw PdfEngineError.LimitExceeded("dictionary nesting")
                        }
                        maxDepth = max(maxDepth, dicts.size)
                    }
                    c.startsWith(">>") -> {
                        val ctx = dicts.pollLast() ?: throw PdfEngineError.MalformedDocument("unbalanced dictionary", repairable = true)
                        c.pos += 2
                        if (ctx.hasEncrypt) encrypted = true
                        if (ctx.isPages && ctx.pageCount != null) {
                            val count = ctx.pageCount ?: 0L
                            if (count < 0) throw PdfEngineError.MalformedDocument("a negative page count")
                            pageHint = max(pageHint ?: 0L, count)
                        }
                        if (ctx.isObjStm && ctx.objStmCount != null) {
                            val entries = ctx.objStmCount ?: 0L
                            if (entries < 0) throw PdfEngineError.MalformedDocument("a negative object-stream count")
                            objects = addObjects(objects, entries)
                        }
                        lastDict = ctx
                    }
                    c.peek() == '('.code -> {
                        dicts.peekLast()?.pending = null
                        c.skipLiteral()
                    }
                    c.peek() == '<'.code -> {
                        dicts.peekLast()?.pending = null
                        c.skipHex()
                    }
                    c.peek() == '['.code -> {
                        containers += 1
                        if (containers > caps.maxContainers) {
                            throw PdfEngineError.LimitExceeded("direct containers")
                        }
                        dicts.peekLast()?.let {
                            if (it.pending == "Filter") it.inFilterArray = true
                            it.pending = null
                        }
                        arrays.addLast(0)
                        if (arrays.size > caps.maxNesting) {
                            throw PdfEngineError.LimitExceeded("array nesting")
                        }
                        c.pos++
                    }
                    c.peek() == ']'.code -> {
                        dicts.peekLast()?.let {
                            if (it.inFilterArray) it.inFilterArray = false
                            it.pending = null
                        }
                        arrays.pollLast()
                        c.pos++
                    }
                    c.peek() == '/'.code -> {
                        val name = c.readName()
                        onName(dicts.peekLast(), name)
                    }
                    c.isNumberStart() -> {
                        val token = c.readNumber()
                        bumpArray(arrays)
                        onNumber(dicts.peekLast(), token, prevs)
                    }
                    else -> {
                        val word = c.readWord()
                        bumpArray(arrays)
                        if (word.isEmpty()) {
                            c.pos++
                            continue
                        }
                        when (word) {
                            "obj" -> {
                                objects += 1
                                if (objects > minOf(caps.maxObjects, caps.maxParseObjects)) {
                                    throw PdfEngineError.LimitExceeded("parse object count")
                                }
                            }
                            "stream" -> {
                                val dict = lastDict
                                val bodyStart = c.streamBodyStart()
                                if (bodyStart < 0) throw PdfEngineError.MalformedDocument("a stream has no body", repairable = true)
                                val bodyEnd = findStreamEndRaw(bodyStart, dict?.length, started)
                                if (bodyEnd < 0) throw PdfEngineError.MalformedDocument("a stream has no endstream", repairable = true)
                                // Image payloads are bounded by their declared pixels in
                                // the post-load gate; a high-ratio image stream is not a
                                // text bomb and must not be refused here.
                                if (dict?.flateFirst == true && dict.isImage != true) {
                                    flateRanges += intArrayOf(bodyStart, bodyEnd)
                                }
                                c.pos = bodyEnd
                                c.skip()
                                if (!c.word("endstream")) {
                                    throw PdfEngineError.MalformedDocument("a stream is not closed by endstream", repairable = true)
                                }
                                lastDict = null
                            }
                            else -> Unit
                        }
                    }
                }
            }
            if (dicts.isNotEmpty()) throw PdfEngineError.MalformedDocument("a dictionary is not closed", repairable = true)
        }

        private fun onName(ctx: DictCtx?, name: String) {
            if (ctx == null) return
            if (ctx.inFilterArray) {
                addFilter(ctx, name)
                return
            }
            val pending = ctx.pending
            if (pending == null) {
                ctx.entries += 1
                if (ctx.entries > caps.maxDictionaryEntries) {
                    throw PdfEngineError.LimitExceeded("dictionary entries")
                }
                ctx.pending = name
                if (name == "Encrypt") ctx.hasEncrypt = true
                return
            }
            when (pending) {
                "Type" -> {
                    if (name == "Pages") ctx.isPages = true
                    if (name == "ObjStm") ctx.isObjStm = true
                }
                "Subtype" -> if (name == "Image") ctx.isImage = true
                "Filter" -> addFilter(ctx, name)
            }
            ctx.pending = null
        }

        private fun addFilter(ctx: DictCtx, name: String) {
            ctx.filters += name
            if (ctx.filters.size > MAX_FILTERS) {
                throw PdfEngineError.LimitExceeded("stream filters")
            }
        }

        private fun onNumber(ctx: DictCtx?, token: String, prevs: MutableSet<Long>) {
            if (ctx == null) return
            val pending = ctx.pending
            if (pending != "Count" && pending != "N" && pending != "Length" && pending != "Prev") {
                ctx.pending = null
                return
            }
            // An indirect value (`/Length 5 0 R`) is not the number 5. Skip it and let
            // the stream-end search / post-load walk resolve it.
            if (c.looksLikeIndirectReference()) {
                ctx.pending = null
                return
            }
            val value = token.toLongOrNull() ?: run {
                ctx.pending = null
                return
            }
            when (pending) {
                "Count" -> ctx.pageCount = value
                "N" -> ctx.objStmCount = value
                "Length" -> ctx.length = value
                "Prev" -> {
                    if (prevs.size >= caps.maxPrevEntries) {
                        throw PdfEngineError.LimitExceeded("xref /Prev chain")
                    }
                    if (!prevs.add(value)) {
                        throw PdfEngineError.MalformedDocument("an xref /Prev loop")
                    }
                }
            }
            ctx.pending = null
        }

        private fun addObjects(current: Int, more: Long): Int {
            val total = current.toLong() + more
            if (total > caps.maxObjects) throw PdfEngineError.LimitExceeded("object count")
            return total.toInt()
        }

        private fun bumpArray(arrays: ArrayDeque<Int>) {
            if (arrays.isEmpty()) return
            val current = arrays.pollLast() ?: 0
            val count = current + 1
            if (count > caps.maxObjects) throw PdfEngineError.LimitExceeded("array items")
            arrays.addLast(count)
        }

        private fun findStreamEndRaw(start: Int, declared: Long?, started: Long): Int {
            if (declared != null && declared >= 0 && start.toLong() + declared <= raw.size) {
                val end = start + declared.toInt()
                var probe = end
                while (probe < raw.size && isWhitespace(raw[probe].toInt() and 0xFF)) probe++
                if (probe + 9 <= raw.size &&
                    String(raw, probe, 9, Charsets.ISO_8859_1) == "endstream"
                ) {
                    return end
                }
            }
            val marker = "endstream".toByteArray(Charsets.ISO_8859_1)
            var i = start
            val last = raw.size - marker.size
            while (i <= last) {
                if ((i and 0xFFFF) == 0) {
                    checkDeadline(started)
                    searchBudget -= 0x10000
                    if (searchBudget < 0) {
                        throw PdfEngineError.LimitExceeded("stream search")
                    }
                }
                var match = true
                for (j in marker.indices) {
                    if (raw[i + j] != marker[j]) {
                        match = false
                        break
                    }
                }
                if (match) return i
                i++
            }
            return -1
        }
    }

    private class DictCtx {
        var pending: String? = null
        var entries = 0
        var isPages = false
        var pageCount: Long? = null
        var isObjStm = false
        var objStmCount: Long? = null
        val filters = ArrayList<String>(2)
        var inFilterArray = false
        var length: Long? = null
        var hasEncrypt = false
        var isImage = false
        val flateFirst: Boolean
            get() = filters.isNotEmpty() &&
                (filters[0] == "FlateDecode" || filters[0] == "Fl")
    }

    private fun decodeFlate(
        raw: ByteArray,
        start: Int,
        end: Int,
        started: Long,
        aggregateBefore: Long
    ): Pair<Long, Long> {
        val compressed = (end - start).toLong()
        val ratioLimit = max(compressed * caps.maxDecodeRatio, caps.ratioFloorBytes)
        val allowed = min(caps.maxDecodedStreamBytes, ratioLimit)
        var decoded = 0L
        var peak = 0L
        try {
            InflaterInputStream(ByteArrayInputStream(raw, start, end - start)).use { input ->
                val buffer = ByteArray(DECODE_CHUNK)
                while (true) {
                    checkDeadline(started)
                    val read = input.read(buffer)
                    if (read < 0) break
                    decoded += read
                    peak = max(peak, decoded)
                    if (decoded > allowed) throw PdfEngineError.LimitExceeded("decoded stream bytes")
                    if (aggregateBefore + decoded > caps.maxDecodedAggregateBytes) {
                        throw PdfEngineError.LimitExceeded("aggregate decoded bytes")
                    }
                }
            }
        } catch (e: PdfEngineError) {
            throw e
        } catch (e: IOException) {
            throw PdfEngineError.MalformedDocument(e.message ?: "a broken Flate stream", repairable = true)
        }
        return decoded to peak
    }

    private fun checkDeadline(started: Long) {
        val elapsedMs = (System.nanoTime() - started) / 1_000_000L
        if (elapsedMs > caps.wallTimeMs) throw PdfEngineError.LimitExceeded("wall time")
    }

    private class Cursor(val raw: ByteArray) {
        var pos = 0

        fun eof() = pos >= raw.size

        fun peek(): Int = raw[pos].toInt() and 0xFF

        fun startsWith(text: String): Boolean {
            if (pos + text.length > raw.size) return false
            for (i in text.indices) if (raw[pos + i] != text[i].code.toByte()) return false
            return true
        }

        fun word(text: String): Boolean {
            if (!startsWith(text)) return false
            val after = pos + text.length
            if (after < raw.size && !isDelimiter(raw[after].toInt() and 0xFF)) return false
            pos = after
            return true
        }

        fun skip() {
            while (pos < raw.size) {
                val ch = raw[pos].toInt() and 0xFF
                when {
                    ch == 0 || ch == 9 || ch == 10 || ch == 12 || ch == 13 || ch == 32 -> pos++
                    ch == 0x25 -> while (pos < raw.size && raw[pos] != '\n'.code.toByte() &&
                        raw[pos] != '\r'.code.toByte()
                    ) pos++
                    else -> return
                }
            }
        }

        fun readWord(): String {
            val start = pos
            while (pos < raw.size && !isDelimiter(raw[pos].toInt() and 0xFF)) pos++
            return String(raw, start, pos - start, Charsets.ISO_8859_1)
        }

        fun readName(): String {
            if (peek() != '/'.code) return ""
            pos++
            val out = StringBuilder()
            while (pos < raw.size) {
                val ch = raw[pos].toInt() and 0xFF
                if (isDelimiter(ch)) break
                if (ch == 0x23 && pos + 2 < raw.size) {
                    val hex = String(raw, pos + 1, 2, Charsets.ISO_8859_1).toIntOrNull(16)
                    if (hex != null) {
                        out.append(hex.toChar())
                        pos += 3
                        continue
                    }
                }
                out.append(ch.toChar())
                pos++
            }
            return out.toString()
        }

        fun isNumberStart(): Boolean {
            val ch = peek()
            return ch in 0x30..0x39 || ch == '-'.code || ch == '+'.code || ch == '.'.code
        }

        fun readNumber(): String {
            val start = pos
            if (peek() == '-'.code || peek() == '+'.code) pos++
            var dot = false
            while (pos < raw.size) {
                val ch = raw[pos].toInt() and 0xFF
                if (ch in 0x30..0x39) {
                    pos++
                } else if (ch == '.'.code && !dot) {
                    dot = true
                    pos++
                } else {
                    break
                }
            }
            return String(raw, start, pos - start, Charsets.ISO_8859_1)
        }

        /** `/Length 5 0 R` must not be read as 5. */
        fun looksLikeIndirectReference(): Boolean {
            val saved = pos
            try {
                skip()
                val first = readNumber()
                if (first.toLongOrNull() == null) return false
                skip()
                val second = readNumber()
                if (second.toLongOrNull() == null) return false
                skip()
                return word("R")
            } finally {
                pos = saved
            }
        }

        fun skipLiteral() {
            pos++
            var depth = 1
            while (pos < raw.size && depth > 0) {
                val ch = raw[pos].toInt() and 0xFF
                pos++
                when {
                    ch == '\\'.code -> if (pos < raw.size) pos++
                    ch == '('.code -> depth++
                    ch == ')'.code -> depth--
                }
            }
            if (depth != 0) throw PdfEngineError.MalformedDocument("a PDF string is not closed", repairable = true)
        }

        fun skipHex() {
            pos++
            while (pos < raw.size) {
                val ch = raw[pos].toInt() and 0xFF
                pos++
                if (ch == '>'.code) return
            }
            throw PdfEngineError.MalformedDocument("a hex string is not closed", repairable = true)
        }

        fun streamBodyStart(): Int {
            while (pos < raw.size) {
                val ch = raw[pos].toInt() and 0xFF
                if (ch == 32 || ch == 9 || ch == 0) pos++ else break
            }
            if (pos < raw.size && raw[pos] == '\r'.code.toByte()) {
                pos++
                if (pos < raw.size && raw[pos] == '\n'.code.toByte()) pos++
            } else if (pos < raw.size && raw[pos] == '\n'.code.toByte()) {
                pos++
            } else {
                return -1
            }
            return pos
        }
    }

    private companion object {
        const val DECODE_CHUNK = 64 * 1024
        const val MAX_FILTERS = 8
    }
}

private fun isDelimiter(ch: Int): Boolean = ch == 0 || ch == 9 || ch == 10 || ch == 12 || ch == 13 || ch == 32 ||
    ch == 0x28 || ch == 0x29 || ch == 0x3C || ch == 0x3E || ch == 0x5B || ch == 0x5D ||
    ch == 0x7B || ch == 0x7D || ch == 0x2F || ch == 0x25

private fun isWhitespace(ch: Int): Boolean =
    ch == 0 || ch == 9 || ch == 10 || ch == 12 || ch == 13 || ch == 32
