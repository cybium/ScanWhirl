package com.scanwhirl.app.util.pdfengine

import com.scanwhirl.app.pdf.engine.PdfEngineError
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.util.ArrayDeque
import java.util.zip.InflaterInputStream
import kotlin.math.max
import kotlin.math.min

/**
 * Bounded lexical scan of the PDF bytes, run BEFORE PDFBox parses anything.
 *
 * It enforces the caps that a parser would otherwise reach only after materialising
 * the object graph: object count, dictionary depth, page-tree `/Count`, `/Prev`
 * loops, and a streaming Flate decode budget/ratio. It never keeps a decoded stream:
 * bytes are discarded as they are counted, so a Flate bomb is refused after at most
 * one chunk beyond the cap. This is a hostile-input barrier, not a full PDF parser;
 * anything it cannot classify is left to PDFBox and the post-load COS traversal.
 */
internal class PdfStructureScan(private val caps: DigitalPdfCaps) {

    data class Facts(
        val objects: Int,
        val maxDepth: Int,
        val pageCountHint: Long?,
        val decodedBytes: Long,
        val decodedStreams: Int
    )

    internal var peakDecodedBytes: Long = 0L
        private set

    fun scan(file: File, started: Long): Facts {
        val raw = try {
            file.readBytes()
        } catch (e: IOException) {
            throw PdfEngineError.Io(e)
        }
        if (raw.size.toLong() > caps.maxInputBytes) {
            throw PdfEngineError.LimitExceeded("input bytes")
        }
        val c = Cursor(raw)
        val dicts = ArrayDeque<DictCtx>()
        val arrays = ArrayDeque<Int>()
        val prevs = HashSet<Long>()
        // Encrypted streams cannot be inflated here; the W7a engine decrypts first and
        // validateDocument applies the same budget to the plain bytes. A false positive
        // (the literal token in a string) only skips this early decode, never the budget.
        val possiblyEncrypted = containsToken(raw, "/Encrypt")
        var objects = 0
        var maxDepth = 0
        var pageHint: Long? = null
        var aggregate = 0L
        var streams = 0
        var lastDict: DictCtx? = null

        while (true) {
            c.skip()
            if (c.eof()) break
            checkDeadline(started)
            when {
                c.startsWith("<<") -> {
                    dicts.peekLast()?.pending = null
                    c.pos += 2
                    dicts.addLast(DictCtx())
                    if (dicts.size > caps.maxNesting) {
                        throw PdfEngineError.LimitExceeded("dictionary nesting")
                    }
                    maxDepth = max(maxDepth, dicts.size)
                }
                c.startsWith(">>") -> {
                    val ctx = dicts.pollLast() ?: throw PdfEngineError.MalformedDocument("unbalanced dictionary")
                    c.pos += 2
                    if (ctx.isPages && ctx.pageCount != null) {
                        val count = ctx.pageCount ?: 0L
                        if (count < 0) {
                            throw PdfEngineError.MalformedDocument("a negative page count")
                        }
                        if (count > caps.maxPages) {
                            throw PdfEngineError.LimitExceeded("page count")
                        }
                        pageHint = max(pageHint ?: 0L, count)
                    }
                    if (ctx.isObjStm && ctx.objStmCount != null) {
                        val entries = ctx.objStmCount ?: 0L
                        if (entries < 0) {
                            throw PdfEngineError.MalformedDocument("a negative object-stream count")
                        }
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
                    val ctx = dicts.peekLast()
                    if (ctx != null) {
                        if (ctx.pending == "Filter") {
                            ctx.inFilterArray = true
                        }
                        ctx.pending = null
                    }
                    arrays.addLast(0)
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
                            if (objects > caps.maxObjects) {
                                throw PdfEngineError.LimitExceeded("object count")
                            }
                        }
                        "stream" -> {
                            val dict = lastDict
                            val bodyStart = c.streamBodyStart()
                            if (bodyStart < 0) {
                                throw PdfEngineError.MalformedDocument("a stream has no body")
                            }
                            val bodyEnd = c.findStreamEnd(bodyStart, dict?.length)
                            if (bodyEnd < 0) {
                                throw PdfEngineError.MalformedDocument("a stream has no endstream")
                            }
                            if (!possiblyEncrypted && dict?.flate == true) {
                                val (decoded, peak) = decodeFlate(raw, bodyStart, bodyEnd, started, aggregate)
                                aggregate += decoded
                                streams += 1
                                peakDecodedBytes = max(peakDecodedBytes, peak)
                            }
                            c.pos = bodyEnd
                            c.skip()
                            if (!c.word("endstream")) {
                                throw PdfEngineError.MalformedDocument("a stream is not closed by endstream")
                            }
                            lastDict = null
                        }
                        else -> Unit
                    }
                }
            }
        }
        if (dicts.isNotEmpty()) {
            throw PdfEngineError.MalformedDocument("a dictionary is not closed")
        }
        return Facts(objects, maxDepth, pageHint, aggregate, streams)
    }

    private fun onName(ctx: DictCtx?, name: String) {
        if (ctx == null) return
        if (ctx.inFilterArray) {
            addFilter(ctx, name)
            return
        }
        val pending = ctx.pending
        if (pending == null) {
            ctx.pending = name
            return
        }
        when (pending) {
            "Type" -> {
                if (name == "Pages") ctx.isPages = true
                if (name == "ObjStm") ctx.isObjStm = true
            }
            "Filter" -> addFilter(ctx, name)
        }
        ctx.pending = null
    }

    private fun addFilter(ctx: DictCtx, name: String) {
        if (name == "FlateDecode" || name == "Fl") ctx.flate = true
    }

    private fun onNumber(ctx: DictCtx?, token: String, prevs: MutableSet<Long>) {
        if (ctx == null) return
        val value = token.toLongOrNull() ?: run {
            ctx.pending = null
            return
        }
        when (ctx.pending) {
            "Count" -> ctx.pageCount = value
            "N" -> ctx.objStmCount = value
            "Length" -> ctx.length = value
            "Prev" -> {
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
                    if (decoded > allowed) {
                        throw PdfEngineError.LimitExceeded("decoded stream bytes")
                    }
                    if (aggregateBefore + decoded > caps.maxDecodedAggregateBytes) {
                        throw PdfEngineError.LimitExceeded("aggregate decoded bytes")
                    }
                }
            }
        } catch (e: PdfEngineError) {
            throw e
        } catch (e: IOException) {
            throw PdfEngineError.MalformedDocument(e.message ?: "a broken Flate stream")
        }
        return decoded to peak
    }

    private fun checkDeadline(started: Long) {
        val elapsedMs = (System.nanoTime() - started) / 1_000_000L
        if (elapsedMs > caps.wallTimeMs) throw PdfEngineError.LimitExceeded("wall time")
    }

    private fun containsToken(raw: ByteArray, text: String): Boolean {
        if (raw.size < text.length) return false
        val needle = text.toByteArray(Charsets.ISO_8859_1)
        var i = 0
        val last = raw.size - needle.size
        while (i <= last) {
            var match = true
            for (j in needle.indices) {
                if (raw[i + j] != needle[j]) {
                    match = false
                    break
                }
            }
            if (match) return true
            i++
        }
        return false
    }

    private class DictCtx {
        var pending: String? = null
        var isPages = false
        var pageCount: Long? = null
        var isObjStm = false
        var objStmCount: Long? = null
        var flate = false
        var inFilterArray = false
        var length: Long? = null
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
            if (depth != 0) throw PdfEngineError.MalformedDocument("a PDF string is not closed")
        }

        fun skipHex() {
            pos++
            while (pos < raw.size) {
                val ch = raw[pos].toInt() and 0xFF
                pos++
                if (ch == '>'.code) return
            }
            throw PdfEngineError.MalformedDocument("a hex string is not closed")
        }

        fun streamBodyStart(): Int {
            // The keyword may be followed by spaces before the EOL; binary data starts only
            // after that EOL, so consuming spaces here cannot eat stream content.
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

        fun findStreamEnd(start: Int, declared: Long?): Int {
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

        private fun isWhitespace(ch: Int) =
            ch == 0 || ch == 9 || ch == 10 || ch == 12 || ch == 13 || ch == 32
    }

    private companion object {
        const val DECODE_CHUNK = 64 * 1024
    }
}

private fun isDelimiter(ch: Int): Boolean = ch == 0 || ch == 9 || ch == 10 || ch == 12 || ch == 13 || ch == 32 ||
    ch == 0x28 || ch == 0x29 || ch == 0x3C || ch == 0x3E || ch == 0x5B || ch == 0x5D ||
    ch == 0x7B || ch == 0x7D || ch == 0x2F || ch == 0x25

