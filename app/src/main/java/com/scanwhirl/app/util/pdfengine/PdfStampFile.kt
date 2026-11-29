package com.scanwhirl.app.util.pdfengine

import com.scanwhirl.app.pdf.engine.PdfEngineError
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * Caller-created payload for the service-side stamp operations. Nothing but a file path
 * crosses the binder: PNG bytes, mark text and secret candidates stay in a bounded private
 * file that the main process writes and the `:pdfengine` service consumes.
 */
internal object PdfStampFile {
    private const val OVERLAY_MAGIC = 0x5753424F // WSBO
    private const val REDACT_MAGIC = 0x57534252 // WSBR
    private const val MAX_MARKS_PER_PAGE = 512
    private const val MAX_BOXES_PER_PAGE = 512
    private const val MAX_SECRETS = 128
    private const val MAX_SECRET_CHARS = 512
    private const val MAX_REDACT_BYTES = 2L * 1024 * 1024

    data class RedactPayload(val boxes: Map<Int, List<StampBox>>, val secrets: List<String>)

    fun writeOverlay(file: File, pages: List<PageStampMarks>, caps: DigitalPdfCaps) {
        val totalPng = pages.sumOf { page -> page.marks.sumOf { (it as? StampMark.Signature)?.png?.size ?: 0 } }
        if (totalPng > caps.maxOverlayPngBytes) throw PdfEngineError.LimitExceeded("overlay image bytes")
        DataOutputStream(BufferedOutputStream(FileOutputStream(file))).use { out ->
            out.writeInt(OVERLAY_MAGIC)
            out.writeInt(pages.size)
            pages.forEach { page ->
                if (page.pageIndex !in 0 until caps.maxPages) {
                    throw PdfEngineError.MalformedDocument("page index outside the document")
                }
                if (page.marks.size > MAX_MARKS_PER_PAGE) {
                    throw PdfEngineError.LimitExceeded("marks per page")
                }
                out.writeInt(page.pageIndex)
                out.writeInt(page.marks.size)
                page.marks.forEach { mark ->
                    out.writeByte(
                        when (mark) {
                            is StampMark.Signature -> 1
                            is StampMark.Text -> 2
                            is StampMark.Date -> 3
                        }
                    )
                    out.writeFloat(mark.box.left)
                    out.writeFloat(mark.box.top)
                    out.writeFloat(mark.box.right)
                    out.writeFloat(mark.box.bottom)
                    val fraction = when (mark) {
                        is StampMark.Text -> mark.sizeFraction
                        is StampMark.Date -> mark.sizeFraction
                        else -> 0f
                    }
                    out.writeFloat(fraction)
                    val text = when (mark) {
                        is StampMark.Text -> mark.text
                        is StampMark.Date -> mark.text
                        else -> ""
                    }
                    val textBytes = text.toByteArray(Charsets.UTF_8)
                    if (textBytes.size > caps.maxOverlayTextBytes) {
                        throw PdfEngineError.LimitExceeded("overlay text bytes")
                    }
                    out.writeInt(textBytes.size)
                    out.write(textBytes)
                    val png = (mark as? StampMark.Signature)?.png ?: ByteArray(0)
                    if (png.size > caps.maxOverlayPngBytes) {
                        throw PdfEngineError.LimitExceeded("overlay image bytes")
                    }
                    out.writeInt(png.size)
                    out.write(png)
                }
            }
        }
    }

    fun readOverlay(file: File, caps: DigitalPdfCaps): List<PageStampMarks> {
        val limit = caps.maxOverlayPngBytes.toLong() + caps.maxOverlayTextBytes.toLong() * 2 + 1024
        if (file.length() > limit) throw PdfEngineError.LimitExceeded("overlay payload bytes")
        try {
            DataInputStream(BufferedInputStream(file.inputStream())).use { input ->
                if (input.readInt() != OVERLAY_MAGIC) throw PdfEngineError.MalformedDocument("overlay payload")
                val pageCount = input.readInt()
                if (pageCount !in 0..caps.maxPages) throw PdfEngineError.LimitExceeded("overlay pages")
                val pages = ArrayList<PageStampMarks>(pageCount)
                val seen = HashSet<Int>()
                repeat(pageCount) {
                    val pageIndex = input.readInt()
                    if (pageIndex !in 0 until caps.maxPages || !seen.add(pageIndex)) {
                        throw PdfEngineError.MalformedDocument("overlay page")
                    }
                    val markCount = input.readInt()
                    if (markCount !in 1..MAX_MARKS_PER_PAGE) {
                        throw PdfEngineError.LimitExceeded("marks per page")
                    }
                    val marks = ArrayList<StampMark>(markCount)
                    repeat(markCount) {
                        val kind = input.readByte().toInt()
                        val box = StampBox(
                            input.readFloat(), input.readFloat(), input.readFloat(), input.readFloat()
                        )
                        val fraction = input.readFloat()
                        val textLength = input.readInt()
                        if (textLength !in 0..caps.maxOverlayTextBytes) {
                            throw PdfEngineError.LimitExceeded("overlay text bytes")
                        }
                        val textBytes = ByteArray(textLength)
                        input.readFully(textBytes)
                        val text = textBytes.toString(Charsets.UTF_8)
                        val pngLength = input.readInt()
                        if (pngLength !in 0..caps.maxOverlayPngBytes) {
                            throw PdfEngineError.LimitExceeded("overlay image bytes")
                        }
                        val png = ByteArray(pngLength)
                        input.readFully(png)
                        marks += when (kind) {
                            1 -> {
                                if (png.isEmpty()) throw PdfEngineError.MalformedDocument("empty signature")
                                StampMark.Signature(png, box)
                            }
                            2 -> {
                                if (text.isBlank()) throw PdfEngineError.MalformedDocument("blank mark")
                                StampMark.Text(text, box, fraction)
                            }
                            3 -> {
                                if (text.isBlank()) throw PdfEngineError.MalformedDocument("blank date")
                                StampMark.Date(text, box, fraction)
                            }
                            else -> throw PdfEngineError.MalformedDocument("overlay mark type")
                        }
                    }
                    pages += PageStampMarks(pageIndex, marks)
                }
                return pages
            }
        } catch (e: PdfEngineError) {
            throw e
        } catch (e: IOException) {
            throw PdfEngineError.MalformedDocument(e.message ?: "overlay payload")
        } catch (e: RuntimeException) {
            throw PdfEngineError.MalformedDocument(e.message ?: "overlay payload")
        }
    }

    fun writeRedact(file: File, boxes: Map<Int, List<StampBox>>, secrets: List<String>) {
        DataOutputStream(BufferedOutputStream(FileOutputStream(file))).use { out ->
            out.writeInt(REDACT_MAGIC)
            out.writeInt(boxes.size)
            boxes.forEach { (page, list) ->
                out.writeInt(page)
                out.writeInt(list.size)
                list.forEach { box ->
                    out.writeFloat(box.left)
                    out.writeFloat(box.top)
                    out.writeFloat(box.right)
                    out.writeFloat(box.bottom)
                }
            }
            out.writeInt(secrets.size)
            secrets.forEach { secret ->
                val bytes = secret.toByteArray(Charsets.UTF_8)
                if (bytes.size > MAX_SECRET_CHARS) throw PdfEngineError.LimitExceeded("secret text")
                out.writeInt(bytes.size)
                out.write(bytes)
            }
        }
    }

    fun readRedact(file: File, caps: DigitalPdfCaps): RedactPayload {
        if (file.length() > MAX_REDACT_BYTES) throw PdfEngineError.LimitExceeded("redact payload bytes")
        try {
            DataInputStream(BufferedInputStream(file.inputStream())).use { input ->
                if (input.readInt() != REDACT_MAGIC) throw PdfEngineError.MalformedDocument("redact payload")
                val pageCount = input.readInt()
                if (pageCount !in 1..caps.maxPages) throw PdfEngineError.LimitExceeded("redact pages")
                val boxes = LinkedHashMap<Int, List<StampBox>>()
                repeat(pageCount) {
                    val page = input.readInt()
                    if (page !in 0 until caps.maxPages || boxes.containsKey(page)) {
                        throw PdfEngineError.MalformedDocument("redact page")
                    }
                    val count = input.readInt()
                    if (count !in 1..MAX_BOXES_PER_PAGE) throw PdfEngineError.LimitExceeded("redact boxes")
                    boxes[page] = (0 until count).map {
                        StampBox(
                            input.readFloat(), input.readFloat(), input.readFloat(), input.readFloat()
                        )
                    }
                }
                val secretCount = input.readInt()
                if (secretCount !in 0..MAX_SECRETS) throw PdfEngineError.LimitExceeded("secrets")
                val secrets = ArrayList<String>(secretCount)
                repeat(secretCount) {
                    val length = input.readInt()
                    if (length !in 0..MAX_SECRET_CHARS) throw PdfEngineError.LimitExceeded("secret text")
                    val bytes = ByteArray(length)
                    input.readFully(bytes)
                    secrets += bytes.toString(Charsets.UTF_8)
                }
                return RedactPayload(boxes, secrets)
            }
        } catch (e: PdfEngineError) {
            throw e
        } catch (e: IOException) {
            throw PdfEngineError.MalformedDocument(e.message ?: "redact payload")
        } catch (e: RuntimeException) {
            throw PdfEngineError.MalformedDocument(e.message ?: "redact payload")
        }
    }
}
