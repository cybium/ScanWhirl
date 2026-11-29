package com.scanwhirl.app.pdf.engine

/**
 * The authenticated role's PDF permission bits. Owner authentication grants all
 * capabilities; a user-password-only open keeps the document's /P bits.
 *
 * PDF 32000-1 Table 22: bit 3 print (0x04), bit 4 modify (0x08), bit 5 copy/extract
 * (0x10). Bits are tested on the little-endian /P integer as exposed by the handler.
 */
data class PdfPermissions(
    val owner: Boolean,
    val canExtract: Boolean,
    val canPrint: Boolean,
    val canModify: Boolean
) {
    fun requireExtract() {
        if (!canExtract) throw PdfEngineError.UnsupportedFeature("extraction is not permitted by this PDF")
    }

    fun requirePrint() {
        if (!canPrint) throw PdfEngineError.UnsupportedFeature("printing is not permitted by this PDF")
    }

    fun requireModify() {
        if (!canModify) throw PdfEngineError.UnsupportedFeature("editing is not permitted by this PDF")
    }

    /** A plain PDF would discard every restriction, not only the bits the adapter exposes. */
    fun requirePlainExport() {
        if (!owner) throw PdfEngineError.UnsupportedFeature("the owner password is required to save a plain PDF")
    }

    companion object {
        val ALL = PdfPermissions(owner = true, canExtract = true, canPrint = true, canModify = true)

        fun fromBits(permissions: Int, owner: Boolean): PdfPermissions {
            if (owner) return ALL
            return PdfPermissions(
                owner = false,
                canExtract = permissions and 0x10 != 0,
                canPrint = permissions and 0x04 != 0,
                canModify = permissions and 0x08 != 0
            )
        }
    }
}
