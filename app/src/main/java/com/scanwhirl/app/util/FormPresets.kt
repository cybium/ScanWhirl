package com.scanwhirl.app.util

import android.content.Context
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.Locale
import kotlin.math.roundToInt

/** The four editable size units shown on the form-ready screen. */
enum class FormUnit {
    PX, CM, MM, INCH
}

/**
 * FORM1: editable starting points for Indian exam/government form uploads.
 *
 * These are EXAMPLES, not a promise of portal acceptance. The screen always tells the person to
 * check the current notification. The numbers come from the researched IBPS-style ranges; every
 * field is editable, including the pixel dimensions, DPI and the KB band.
 *
 * FX2: form KB is BINARY (1024 bytes), the unit the phone portal verifier and exam notifications
 * use. [SizeUnits] stays decimal for the rest of the app; only this tool's band and readout use
 * [BYTES_PER_KB], so "20 KB" is never accepted at 20,000 bytes (19.5 KiB) again.
 */
object FormPresets {

    const val BYTES_PER_KB = 1_024L

    /**
     * DISPLAY sizes use decimal KB (1000 bytes), matching Android's own Files app. TARGETS must
     * satisfy both readings: a maximum of N KB means at most N*1000 bytes, a minimum of N KB
     * means at least N*1024 bytes. So a 20-50 KB band is 20,480..50,000 bytes.
     */
    const val DISPLAY_BYTES_PER_KB = 1_000L

    /** The KB shown to the person, from the SAVED file's byte length, in decimal KB. */
    fun formatKb(bytes: Long): String {
        val kb = bytes / DISPLAY_BYTES_PER_KB.toDouble()
        val nearest = kotlin.math.round(kb)
        // One decimal only where it changes the truth (18.6 KB, not 19 KB).
        return if (kotlin.math.abs(kb - nearest) < 0.05) {
            String.format(Locale.ROOT, "%.0f KB", kb)
        } else {
            String.format(Locale.ROOT, "%.1f KB", kb)
        }
    }

    const val DPI_100 = 100
    const val DPI_200 = 200
    const val DPI_300 = 300
    val SUPPORTED_DPI = intArrayOf(DPI_100, DPI_200, DPI_300)

    /**
     * A form photo is small by definition. A 12000 x 12000 custom entry would allocate ~576 MB
     * before encoding and can kill the process, so the screen refuses anything above this cap
     * with an honest message instead of trying to rasterize it.
     */
    const val MAX_FORM_LONG_SIDE = 4000
    const val MAX_FORM_PIXELS = 12_000_000L

    /**
     * Lane F1: a picked source is always read on a worker with a hard cap. A single huge gallery
     * image must be refused before its bytes are held in memory, never partly decoded.
     */
    const val MAX_SOURCE_BYTES = 32L * 1024 * 1024

    fun readBounded(input: InputStream, limit: Long = MAX_SOURCE_BYTES): ByteArray? {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            if (total + read > limit) return null
            out.write(buffer, 0, read)
            total += read
        }
        return out.toByteArray()
    }

    /** Lane F2: a local saved preset. This file lives in app-private storage; nothing is uploaded. */
    const val PREFS_SAVED_PRESET = "form1_saved_preset"
    private const val K_W = "width"
    private const val K_H = "height"
    private const val K_UNIT = "unit"
    private const val K_DPI = "dpi"
    private const val K_MIN = "min_kb"
    private const val K_MAX = "max_kb"
    private const val K_CLEANUP = "cleanup"

    data class Editable(
        val width: Float,
        val height: Float,
        val unit: FormUnit,
        val dpi: Int,
        val minKb: Int,
        val maxKb: Int,
        val cleanup: Boolean
    )

    fun saveEditable(context: Context, value: Editable) {
        context.getSharedPreferences(PREFS_SAVED_PRESET, Context.MODE_PRIVATE).edit()
            .putFloat(K_W, value.width)
            .putFloat(K_H, value.height)
            .putString(K_UNIT, value.unit.name)
            .putInt(K_DPI, value.dpi)
            .putInt(K_MIN, value.minKb)
            .putInt(K_MAX, value.maxKb)
            .putBoolean(K_CLEANUP, value.cleanup)
            .commit()
    }

    fun loadEditable(context: Context): Editable? {
        val p = context.getSharedPreferences(PREFS_SAVED_PRESET, Context.MODE_PRIVATE)
        if (!p.contains(K_W) || !p.contains(K_H)) return null
        return runCatching {
            val unit = FormUnit.valueOf(p.getString(K_UNIT, FormUnit.PX.name).orEmpty())
            val dpi = p.getInt(K_DPI, 0)
            val minKb = p.getInt(K_MIN, 0)
            val maxKb = p.getInt(K_MAX, 0)
            val w = p.getFloat(K_W, 0f)
            val h = p.getFloat(K_H, 0f)
            if (w <= 0f || h <= 0f || !w.isFinite() || !h.isFinite()) return null
            if (dpi !in SUPPORTED_DPI) return null
            if (minKb < 1 || maxKb < minKb) return null
            val pxW = toPixels(w, unit, dpi)
            val pxH = toPixels(h, unit, dpi)
            if (!fitsFormLimit(pxW, pxH)) return null
            Editable(w, h, unit, dpi, minKb, maxKb, p.getBoolean(K_CLEANUP, false))
        }.getOrNull()
    }

    data class Spec(
        val id: String,
        val widthPx: Int,
        val heightPx: Int,
        val dpi: Int,
        val minKb: Int,
        val maxKb: Int,
        val signatureCleanup: Boolean = false,
        /**
         * J1: the pixel window Range mode searches for a whole-photo size. It is part of the
         * preset so switching preset never keeps another preset's bounds (Signature 140x60
         * must not inherit Photo's 450x800 window). Bounds are always pixels.
         */
        val minW: Int = widthPx,
        val maxW: Int = widthPx,
        val minH: Int = heightPx,
        val maxH: Int = heightPx
    ) {
        val minBytes: Long get() = minKb * BYTES_PER_KB
        val maxBytes: Long get() = maxKb * DISPLAY_BYTES_PER_KB
        val aspect: Float get() = widthPx.toFloat() / heightPx.coerceAtLeast(1)
    }

    // The Range window is deliberately wider than the example size: a camera portrait is taller
    // than the example, and Range exists to keep that whole portrait inside the form's limits.
    val PHOTO = Spec("photo", 200, 230, DPI_200, 20, 50, minW = 350, maxW = 600, minH = 450, maxH = 800)
    // FX2: cleanup is opt-in. The threshold must never be the default, because a bad threshold
    // destroyed the ink and painted paper shadow black on the owner's phone.
    val SIGNATURE = Spec(
        "signature", 140, 60, DPI_200, 10, 20, signatureCleanup = false,
        minW = 100, maxW = 200, minH = 40, maxH = 80
    )
    val THUMB = Spec("thumb", 240, 240, DPI_200, 20, 50, minW = 150, maxW = 300, minH = 150, maxH = 300)
    /**
     * Passport photo, merged into Form photo (lead decision 29 Nov). 35 x 45 mm is the exact rule
     * the Passport tool has always used; at 300 DPI that is 413 x 531 px, which is also the
     * commonly requested digital passport size.
     */
    val PASSPORT = Spec(
        "passport", 413, 531, DPI_300, 20, 50,
        minW = 300, maxW = 600, minH = 400, maxH = 800
    )
    val DECLARATION = Spec(
        "declaration", 800, 400, DPI_200, 50, 100,
        minW = 500, maxW = 1000, minH = 250, maxH = 500
    )
    val CUSTOM = Spec("custom", 200, 230, DPI_200, 20, 50, minW = 100, maxW = 800, minH = 100, maxH = 800)

    val ALL = listOf(PHOTO, PASSPORT, SIGNATURE, THUMB, DECLARATION, CUSTOM)

    fun byId(id: String): Spec = ALL.firstOrNull { it.id == id } ?: CUSTOM

    /**
     * Physical size to pixels at [dpi]. Pixel entry ignores DPI: the pixel count is the ground
     * truth a form asks for, while cm/mm/inch are a convenience that derives pixels from DPI.
     */
    fun toPixels(value: Float, unit: FormUnit, dpi: Int): Int {
        require(value > 0f && value.isFinite()) { "Size must be positive" }
        require(dpi in 1..65535) { "DPI must be positive" }
        val px = when (unit) {
            FormUnit.PX -> value
            FormUnit.CM -> value / 2.54f * dpi
            FormUnit.MM -> value / 25.4f * dpi
            FormUnit.INCH -> value * dpi
        }
        return px.roundToInt().coerceIn(1, 12000)
    }

    /** The inverse of [toPixels], used when a preset fills the editable fields. */
    fun fromPixels(px: Int, unit: FormUnit, dpi: Int): Float = when (unit) {
        FormUnit.PX -> px.toFloat()
        FormUnit.CM -> px * 2.54f / dpi
        FormUnit.MM -> px * 25.4f / dpi
        FormUnit.INCH -> px.toFloat() / dpi
    }

    /** True when a target is small enough to be a real form photo and safe to rasterize. */
    fun fitsFormLimit(width: Int, height: Int): Boolean =
        width in 1..MAX_FORM_LONG_SIDE && height in 1..MAX_FORM_LONG_SIDE &&
            maxOf(width, height) <= MAX_FORM_LONG_SIDE &&
            width.toLong() * height.toLong() <= MAX_FORM_PIXELS

    fun isSane(spec: Spec): Boolean =
        fitsFormLimit(spec.widthPx, spec.heightPx) &&
            spec.dpi in SUPPORTED_DPI && spec.minKb in 1..10_000 &&
            spec.maxKb >= spec.minKb && spec.maxKb <= 10_000
}
