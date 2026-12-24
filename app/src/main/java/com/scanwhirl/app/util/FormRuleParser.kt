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

    private val DIM_REGEX = Regex(
        """(\d{2,4})\s*[x×X]\s*(\d{2,4})\s*(px|pixels?|mm|cm|in|inch(?:es)?)?""",
        RegexOption.IGNORE_CASE
    )
    private val RANGE_KB_REGEX = Regex(
        """(\d{1,4})\s*(?:kb)?\s*(?:-|–|—|to)\s*(\d{1,4})\s*kb""",
        RegexOption.IGNORE_CASE
    )
    private val UNDER_KB_REGEX = Regex(
        """(?:under|max(?:imum)?|up\s+to|<=|≤|less\s+than)\s*(\d{1,4})\s*kb""",
        RegexOption.IGNORE_CASE
    )
    private val MIN_KB_REGEX = Regex(
        """(?:min(?:imum)?|at\s+least|>=|≥)\s*(\d{1,4})\s*kb""",
        RegexOption.IGNORE_CASE
    )
    private val DPI_REGEX = Regex(
        """(\d{2,4})\s*dpi""",
        RegexOption.IGNORE_CASE
    )

    fun parse(raw: String): ParsedRules? {
        val text = raw.trim()
        if (text.isEmpty()) return null

        var width: Int? = null
        var height: Int? = null
        var unit: Unit? = null
        DIM_REGEX.find(text)?.let { m ->
            val w = m.groupValues[1].toIntOrNull()
            val h = m.groupValues[2].toIntOrNull()
            if (w != null && h != null && w in 10..4000 && h in 10..4000) {
                width = w
                height = h
                unit = when (m.groupValues[3].lowercase(Locale.ROOT)) {
                    "mm" -> Unit.MM
                    "cm" -> Unit.CM
                    "in", "inch", "inches" -> Unit.IN
                    else -> Unit.PX
                }
            }
        }

        var minKb: Int? = null
        var maxKb: Int? = null
        val rangeMatch = RANGE_KB_REGEX.find(text)
        if (rangeMatch != null) {
            val a = rangeMatch.groupValues[1].toIntOrNull()
            val b = rangeMatch.groupValues[2].toIntOrNull()
            if (a != null && b != null && a > 0 && b >= a) {
                minKb = a
                maxKb = b
            }
        } else {
            UNDER_KB_REGEX.find(text)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it > 0 }?.let {
                maxKb = it
            }
            MIN_KB_REGEX.find(text)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it > 0 }?.let {
                minKb = it
            }
        }

        val dpi = DPI_REGEX.find(text)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 72..600 }

        val parsed = ParsedRules(width, height, unit, minKb, maxKb, dpi)
        return parsed.takeUnless { it.isEmpty }
    }
}
