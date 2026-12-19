package com.scanwhirl.app.util

import java.io.InputStream
import java.util.zip.CRC32

/** SOF markers the JPEG reader understands, shared with the PDF writer so both agree. */
internal object JpegSof {
    /** Baseline, sequential Huffman and progressive Huffman — the dimensions parse identically. */
    val SUPPORTED = setOf(0xC0, 0xC1, 0xC2, 0xC3)

    /** Every SOF marker (excluding the Huffman/DHT and JPEG extensions C4, C8, CC). */
    val ALL: Set<Int> = (0xC0..0xCF).toSet() - setOf(0xC4, 0xC8, 0xCC)

    fun isSupported(marker: Int): Boolean = marker in SUPPORTED

    fun description(marker: Int): String = when (marker) {
        0xC9, 0xCA, 0xCB, 0xCD, 0xCE, 0xCF -> "arithmetic-coded"
        0xC5, 0xC6, 0xC7 -> "differential"
        else -> "unsupported"
    }
}

private fun invalid(): Nothing = throw IllegalArgumentException(
    "This image is damaged or incomplete. Download it again or choose another PNG, JPEG or WebP image."
)

/** Container checks supplement Android decoders, which can accept truncated images. */
internal object PageImageFormat {
    enum class Format { JPEG, PNG, WEBP, HEIF }

    fun check(bytes: ByteArray): Format = when {
        bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() -> {
            checkJpeg(bytes)
            Format.JPEG
        }
        ImageTools.isPng(bytes) -> {
            checkPng(bytes)
            Format.PNG
        }
        bytes.size >= 12 && text(bytes, 0) == "RIFF" && text(bytes, 8) == "WEBP" -> {
            checkWebp(bytes)
            Format.WEBP
        }
        isHeif(bytes) -> Format.HEIF
        else -> throw IllegalArgumentException("Cannot read this image. Choose a complete PNG, JPEG or WebP image.")
    }

    /**
     * HEIC/HEIF is the default camera format on recent iPhones and some Androids. The bytes are
     * an ISO-BMFF `ftyp` box; the platform decoder decides whether this phone can render them.
     * The box length is validated so a truncated file is not offered as a supported image.
     */
    fun isHeif(bytes: ByteArray): Boolean {
        if (bytes.size < 16 || text(bytes, 4) != "ftyp") return false
        val size = u32(bytes, 0, false)
        if (size < 16 || size > bytes.size) return false
        val major = text(bytes, 8)
        val brands = HEIF_BRANDS.toMutableSet().apply { add(major) }
        var pos = 16
        while (pos + 4 <= minOf(size.toInt(), bytes.size)) {
            brands += text(bytes, pos)
            pos += 4
        }
        return HEIF_BRANDS.any { it in brands }
    }

    private val HEIF_BRANDS = setOf(
        "heic", "heix", "hevc", "hevx", "heim", "heis", "hevm", "hevs", "mif1", "msf1"
    )

    /**
     * Walk segments AND scan data; a SOF header alone does not prove a complete JPEG.
     * This byte-array form and the streaming overload share one walk.
     */
    fun checkJpeg(bytes: ByteArray) {
        checkJpeg(bytes.inputStream(), bytes.size.toLong())
    }

    /**
     * The same JPEG walk over [input], which must hold exactly [length] bytes (a file's
     * length, or an already bounded read). The walk stops at the primary image's EOI,
     * so appended camera metadata or video is never scanned, and
     * segment payloads are skipped by their declared length instead of being searched.
     */
    fun checkJpeg(input: InputStream, length: Long) {
        JpegCheck(input, length).validate()
    }

    /**
     * One marker walk shared by both [checkJpeg] entry points. [remaining] is the exact
     * number of bytes [input] still holds, so every segment length is validated against
     * the real EOF boundary without buffering the image.
     */
    private class JpegCheck(private val input: InputStream, private var remaining: Long) {
        private val discard = ByteArray(8 * 1024)

        fun validate() {
            if (remaining < 4 || u8() != 255 || u8() != 216) invalid()
            var inScan = false
            var sawScan = false
            var sawFrame = false
            while (true) {
                if (inScan) {
                    val b = u8()
                    if (b < 0) invalid()
                    if (b != 255) continue
                } else if (u8() != 255) {
                    invalid()
                }
                var next = u8()
                while (next == 255) next = u8()
                if (next < 0) invalid()
                val marker = next
                if (inScan && (marker == 0 || marker in 0xD0..0xD7)) continue
                inScan = false
                if (marker == 0xD9) {
                    if (!sawFrame || !sawScan) invalid()
                    return // Camera metadata/trailers after EOI are permitted.
                }
                if (marker == 0x01) continue
                if (marker == 0 || marker == 0xD8 || marker in 0xD0..0xD7) invalid()
                val length = u16()
                if (length < 2 || length - 2 > remaining) invalid()
                if (marker in JpegSof.ALL) {
                    if (length < 8) invalid()
                    skip(5) // precision, height and width
                    val components = u8()
                    if (components < 0 || components == 0 || length != 8 + 3 * components) invalid()
                    if (!JpegSof.isSupported(marker)) {
                        throw IllegalArgumentException(
                            "This JPEG uses ${JpegSof.description(marker)} coding, which this device cannot save as a page. " +
                                "Choose a baseline or progressive JPEG and try again."
                        )
                    }
                    skip(length - 8)
                    sawFrame = true
                } else if (marker == 0xDA) {
                    if (!sawFrame || length < 6) invalid()
                    val components = u8()
                    if (components < 0 || length != 6 + 2 * components) invalid()
                    skip(length - 3)
                    sawScan = true
                    inScan = true
                } else {
                    skip(length - 2)
                }
            }
        }

        private fun u8(): Int {
            if (remaining <= 0) return -1
            val b = input.read()
            if (b < 0) return -1
            remaining--
            return b
        }

        private fun u16(): Int {
            val hi = u8()
            val lo = u8()
            return if (hi < 0 || lo < 0) -1 else (hi shl 8) or lo
        }

        /** Consumes [count] bytes of the current segment; its length already bounded it. */
        private fun skip(count: Int) {
            var left = count
            while (left > 0) {
                val read = input.read(discard, 0, minOf(left, discard.size))
                if (read <= 0) invalid()
                left -= read
                remaining -= read
            }
        }
    }

    private fun checkPng(bytes: ByteArray) {
        var pos = 8
        var sawData = false
        while (pos <= bytes.size - 12) {
            val length = u32(bytes, pos, false)
            if (length > bytes.size.toLong() - pos - 12) invalid()
            val size = length.toInt()
            val type = text(bytes, pos + 4)
            if (pos == 8 && (type != "IHDR" || size != 13)) invalid()
            val crc = CRC32().apply { update(bytes, pos + 4, size + 4) }.value
            if (crc != u32(bytes, pos + 8 + size, false)) invalid()
            if (type == "IDAT") sawData = true
            pos += size + 12
            if (type == "IEND") {
                if (size != 0 || !sawData || pos != bytes.size) invalid()
                return
            }
        }
        invalid()
    }

    private fun checkWebp(bytes: ByteArray) {
        if (u32(bytes, 4, true) + 8 != bytes.size.toLong()) invalid()
        var pos = 12
        var sawImage = false
        while (pos <= bytes.size - 8) {
            val type = text(bytes, pos)
            val size = u32(bytes, pos + 4, true)
            val padded = size + (size and 1)
            if (padded > bytes.size.toLong() - pos - 8) invalid()
            if (type == "VP8 " || type == "VP8L") sawImage = true
            if (type == "ANIM" || type == "ANMF") {
                throw IllegalArgumentException("Animated WebP is not a page. Export a still image as PNG or JPEG and try again.")
            }
            pos += 8 + padded.toInt()
        }
        if (pos != bytes.size || !sawImage) invalid()
    }

    private fun u8(bytes: ByteArray, at: Int) = bytes[at].toInt() and 255
    private fun text(bytes: ByteArray, at: Int) = String(bytes, at, 4, Charsets.US_ASCII)
    private fun u32(bytes: ByteArray, at: Int, little: Boolean): Long {
        var result = 0L
        for (i in 0..3) result = (result shl 8) or u8(bytes, at + if (little) 3 - i else i).toLong()
        return result
    }
}
