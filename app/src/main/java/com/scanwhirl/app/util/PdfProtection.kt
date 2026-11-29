package com.scanwhirl.app.util

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/**
 * Shared facts about password protection (PM-3.1b, decision A3).
 *
 *  - I3: `locked.meta` exists exactly when `scan.pdf` carries `/Encrypt`. The one designed crash
 *    window leaves `locked.meta` beside the previous plain `scan.pdf`.
 *  - [PlainWriteRefused] is thrown by [PdfGenerator.imagesToPdf]: no code path can write a plain
 *    `scan.pdf` beside `locked.meta`.
 */
object PdfProtection {

    const val LOCK_FILE = "locked.meta"
    const val PDF_FILE = "scan.pdf"

    private const val TAIL_BYTES = 64 * 1024
    private val trailerStart = Regex("(?:\\A|[\\r\\n])trailer[\\r\\n\\t ]*<<")

    /** A page edit or tool was asked to change a locked document. */
    class DocumentLocked(message: String) : IOException(message)

    /** The password entered does not match the document's lock. */
    class WrongPassword(message: String) : IOException(message)

    /** The generator was asked to write a plain `scan.pdf` beside `locked.meta`. */
    class PlainWriteRefused(file: File) :
        IOException("Refusing to write a plain ${file.name} beside ${LOCK_FILE}")

    /**
     * Whether the effective trailer of a generator-written PDF carries `/Encrypt`. The generator writes
     * the trailer last and the encryptor only replaces it, so it sits in the file's last few KiB. Null when
     * the file is missing or no trailer is found. Same algorithm as the test helper `PdfInvariants.trailerEncrypted`.
     */
    fun isEncrypted(pdf: File): Boolean? {
        if (!pdf.isFile) return null
        val text = try {
            RandomAccessFile(pdf, "r").use { raf ->
                val n = minOf(TAIL_BYTES.toLong(), raf.length()).toInt()
                raf.seek(raf.length() - n)
                val buf = ByteArray(n)
                raf.readFully(buf)
                String(buf, Charsets.ISO_8859_1)
            }
        } catch (_: IOException) {
            return null
        }
        val from = trailerStart.findAll(text).lastOrNull() ?: return xrefStreamEncrypted(pdf, text)
        val dictStart = from.range.first + (from.value.length - 2)
        // The effective trailer is the last thing in the file; anything after it is xref/EOF bytes.
        return text.substring(dictStart).contains("/Encrypt")
    }

    /**
     * A PDF 1.5+ xref-stream document has no `trailer` keyword: its trailer keys live in the
     * xref stream dictionary that `startxref` points at. Read that dictionary (bounded) and
     * report its `/Encrypt`, or null when it cannot be identified (fail closed).
     */
    private fun xrefStreamEncrypted(pdf: File, text: String): Boolean? {
        val eof = text.lastIndexOf("%%EOF")
        val sx = text.lastIndexOf("startxref", if (eof >= 0) eof else text.length)
        if (sx < 0) return null
        val digits = text.substring(sx + "startxref".length)
            .dropWhile { it == ' ' || it == '\t' || it == '\r' || it == '\n' }
            .takeWhile { it.isDigit() }
        val offset = digits.toLongOrNull() ?: return null
        val tailStart = pdf.length() - text.length
        if (offset < tailStart || offset >= pdf.length()) return null
        val at = (offset - tailStart).toInt()
        val objectHead = text.substring(at, minOf(text.length, at + 8192))
        if (!objectHead.contains("/Type") || !objectHead.contains("/XRef")) return null
        val dict = objectHead.substringBefore("stream")
        return dict.contains("/Encrypt")
    }

    /** What a document's lock record and PDF say about each other (PM-3.1c, invariant I3). */
    enum class State { NONE, LOCKED, NEEDS_REPAIR, UNKNOWN_PASSWORD, UNREADABLE }

    /**
     * Classifies [dir] by its lock record and its PDF's trailer (reads at most 4 KiB, never greps the file, G18).
     * A missing or trailer-less PDF is [State.UNREADABLE].
     */
    fun state(dir: File): State {
        val locked = File(dir, LOCK_FILE).exists()
        val encrypted = isEncrypted(File(dir, PDF_FILE)) ?: return State.UNREADABLE
        return when {
            locked && encrypted -> State.LOCKED
            locked -> State.NEEDS_REPAIR
            encrypted -> State.UNKNOWN_PASSWORD
            else -> State.NONE
        }
    }

    /**
     * True when the PDF password can be encoded: any non-empty Unicode text with well-formed
     * surrogate pairs (v2, R6 UTF-8 passwords). The old lock was limited to printable Latin-1 (F15);
     * AES-256 raises that limit, so emoji and Devanagari are now valid passwords.
     */
    fun isEncodable(pw: String): Boolean {
        if (pw.isEmpty()) return false
        var i = 0
        while (i < pw.length) {
            val c = pw[i]
            if (Character.isHighSurrogate(c)) {
                if (i + 1 >= pw.length || !Character.isLowSurrogate(pw[i + 1])) return false
                i += 2
            } else if (Character.isLowSurrogate(c)) {
                return false
            } else {
                i++
            }
        }
        return true
    }
}
