package com.scanwhirl.app.ui.tools.form

import com.scanwhirl.app.model.ContentKind
import com.scanwhirl.app.model.ScanDocument
import com.scanwhirl.app.tools.CompressTarget
import java.io.IOException
import java.io.RandomAccessFile

/** Saved PDF only: a staging estimate, page total or cached size cannot pass a portal limit. */
internal object FormPdfSizeCheck {
    internal data class Measured(val bytes: Long, val canCompress: Boolean) {
        fun fits(limit: Long): Boolean = bytes <= limit
    }

    /** The existing CompressFlow's document route works on a raster scan with source pages. */
    fun canOfferCompression(doc: ScanDocument): Boolean =
        !doc.isLocked && !doc.isVaulted && doc.contentKind == ContentKind.RASTER &&
            doc.pageFiles.isNotEmpty()

    /** Localized digits, shared Compress units and grammar, with exact decimal arithmetic. */
    fun parseLimit(raw: String): CompressTarget.Result = CompressTarget.parseExact(buildString {
        raw.forEach { ch ->
            val digit = Character.digit(ch, 10)
            append(
                when {
                    digit in 0..9 -> '0' + digit
                    ch.isWhitespace() || ch == '\u00a0' || ch == '\u202f' -> ' '
                    else -> ch
                }
            )
        }
    })

    /** Call on I/O; reads descriptor metadata, not all PDF/page bytes. No fallback or write. */
    fun measure(doc: ScanDocument?): Measured? {
        if (doc == null || doc.isLocked || doc.isVaulted) return null
        val pdf = doc.authoritativePdf
        return try {
            if (!pdf.isFile) return null
            val bytes = RandomAccessFile(pdf, "r").use { it.length() }
            if (bytes <= 0L) null else Measured(bytes, canOfferCompression(doc))
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        }
    }
}
