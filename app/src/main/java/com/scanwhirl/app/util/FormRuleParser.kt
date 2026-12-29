package com.scanwhirl.app.util

import java.util.Locale

/**
 * ScanWhirl Cybium — Offline portal-rule parser.
 *
 * Parses plain text pasted from exam/KYC/visa notices like:
 *  - "JPG, 200x230 px, 20-50 KB"
 *  - "35 x 45 mm, 300 DPI, 20 KB to 100 KB"
 *  - "under 200 KB"
 *
 * Zero network, deterministic regex extraction, returns null when no rule is recognized.
 */
object FormRuleParser {

    enum class Unit { PX, MM, CM, IN }

    data class ParsedRules(
        val width: Int? = null,
        val height: Int? = null,
        val unit: Unit? = null,
        val minKb: Int? = null,
        val maxKb: Int? = null,
        val dpi: Int? = null
    ) {
        val isEmpty: Boolean
            get() = width == null && height == null && minKb == null && maxKb == null && dpi == null

        fun summary(): String = buildList {
            if (width != null && height != null) {
                val u = (unit ?: Unit.PX).name.lowercase(Locale.ROOT)
                add("${width} × ${height} $u")
            }
            when {
                minKb != null && maxKb != null -> add("$minKb–$maxKb KB")
                maxKb != null -> add("≤ $maxKb KB")
                minKb != null -> add("≥ $minKb KB")
            }
            if (dpi != null) add("$dpi DPI")
        }.joinToString(" · ")
    }

    // Reject ambiguous or unsupported input as a whole. A pasted list may contain
    // different instructions for a photograph and a signature.
    private val dimensions = Regex("""(?<![\d.,])(\d{1,4})\s*[x×]\s*(\d{1,4})(?![\d.])\s*(pixels?|px|mm|cm|inches|inch|in)?(?![a-z])""")
    private val range = Regex("""(?<![\d.])(\d{1,5})\s*(?:kb)?\s*(?:-|–|—|to)\s*(\d{1,5})\s*kb\b""")
    private val upper = Regex("""(?:\bunder|\bmax(?:imum)?|\bup\s+to|<=|≤|\bless\s+than)\s*:?\s*(\d{1,5})\s*kb\b""")
    private val lower = Regex("""(?:\bmin(?:imum)?|\bat\s+least|>=|≥)\s*:?\s*(\d{1,5})\s*kb\b""")
    private val resolution = Regex("""(?<![\d.])(\d{2,4})\s*dpi\b""")
    private val unhandled = Regex("""\d\s*(?:[x×]\s*\d|kb\b|mb\b|dpi\b|bytes\b|inches\b|cm\b|mm\b|px\b)|\d[.,]\d""")

    fun parse(raw: String): ParsedRules? {
        if (raw.length !in 1..2000) return null
        var rest = raw.lowercase(Locale.ROOT).trim()
        if (Regex("""\d[.,]\d|\d\s*(?:mb|gb|bytes)\b""").containsMatchIn(rest)) return null
        fun take(regex: Regex): MatchResult? {
            val m = regex.find(rest) ?: return null
            rest = rest.replaceRange(m.range, " ")
            return m
        }
        val dim = take(dimensions)
        val width = dim?.groupValues?.get(1)?.toInt()
        val height = dim?.groupValues?.get(2)?.toInt()
        val unit = dim?.let {
            when (it.groupValues[3]) {
                "mm" -> Unit.MM
                "cm" -> Unit.CM
                "in", "inch", "inches" -> Unit.IN
                else -> Unit.PX
            }
        }
        if (width != null && height != null) {
            val min = if (unit == Unit.PX) 10 else 1
            if (width !in min..4000 || height !in min..4000) return null
        }
        val band = take(range)
        val minKb = (band?.groupValues?.get(1) ?: take(lower)?.groupValues?.get(1))?.toInt()
        val maxKb = (band?.groupValues?.get(2) ?: take(upper)?.groupValues?.get(1))?.toInt()
        val dpi = take(resolution)?.groupValues?.get(1)?.toInt()
        if (unhandled.containsMatchIn(rest)) return null
        if (dpi != null && dpi !in setOf(100, 200, 300)) return null
        if (minKb != null && minKb !in 1..10000) return null
        if (maxKb != null && maxKb !in (minKb ?: 1)..10000) return null
        return ParsedRules(width, height, unit, minKb, maxKb, dpi).takeUnless { it.isEmpty }
    }
}
