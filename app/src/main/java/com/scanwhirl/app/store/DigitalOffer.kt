package com.scanwhirl.app.store

/**
 * W7b-3: what the import preflight can promise about a picked PDF. Public because the
 * pre-check sheets are UI; the engine/prepared staging types stay internal.
 */
sealed interface DigitalOffer {
    /** The source bytes can be kept; the original text stays selectable. */
    data class KeepText(val bytes: Long, val pageCount: Int, val hasText: Boolean) : DigitalOffer

    /** The source cannot be kept now; only a consented image copy is offered. */
    data class ImageOnly(val refusal: DigitalRefusal) : DigitalOffer

    /** Digital import is off (flags/build) or the route is not a digital one. */
    data object Off : DigitalOffer
}

/** Why a PDF keeps the D1 raster path. Copy never names an engine class or a path. */
enum class DigitalRefusal {
    ENCRYPTED, INTERACTIVE_FORM, XFA, SCRIPT, ATTACHMENTS, BUDGET, MALFORMED,
    UNSUPPORTED, UNAVAILABLE
}
