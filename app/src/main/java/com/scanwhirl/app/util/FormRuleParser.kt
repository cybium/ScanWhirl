package com.scanwhirl.app.util

/**
 * Offline regex parser for pasted exam/portal instructions.
 * Example inputs:
 * - "JPG, 200x230 px, 20-50 KB, 300 DPI"
 * - "3.5 x 4.5 cm, max 100 KB"
 * - "Signature: 140 x 60 px, 10 to 20 KB"
 */
object FormRuleParser {

    data class ParsedRule(
        val width: Float? = null,
        val height: Float? = null,
        val unit: FormUnit? = null,
        val minKb: Int? = null,
        val maxKb: Int? = null,
        val dpi: Int? = null
    ) {
        val hasAny: Boolean
            get() = (width != null && height != null) || minKb != null || maxKb != null || dpi != null

        fun summary(): String = buildList {
            if (width != null && height != null && unit != null) {
                val w = if (width % 1f == 0f) width.toInt().toString() else width.toString()
                val h = if (height % 1f == 0f) height.toInt().toString() else height.toString()
                val u = when (unit) {
                    FormUnit.PX -> "px"
                    FormUnit.CM -> "cm"
                    FormUnit.MM -> "mm"
                    FormUnit.INCH -> "in"
                }
                add("${w}x${h} $u")
            }
            if (minKb != null && maxKb != null) add("$minKb-$maxKb KB")
            else if (maxKb != null) add("max $maxKb KB")
            else if (minKb != null) add("min $minKb KB")
            if (dpi != null) add("$dpi DPI")
        }.joinToString(" · ")
    }

    private val dimRegex = Regex(
        """(\d+(?:\.\d+)?)\s*(px|pixels?|cm|mm|in(?:ch(?:es)?)?)?\s*[xX×*]\s*(\d+(?:\.\d+)?)\s*(px|pixels?|cm|mm|in(?:ch(?:es)?)?)?""",
        RegexOption.IGNORE_CASE
    )
    private val kbRangeRegex = Regex(
        """(\d{1,4})\s*(?:kb|kbytes?)?\s*(?:-|–|—|to)\s*(\d{1,4})\s*(?:kb|kbytes?)""",
        RegexOption.IGNORE_CASE
    )
    private val kbMaxRegex = Regex(
        """(?:max(?:imum)?|up\s*to|under|<=?)\s*(\d{1,4})\s*(?:kb|kbytes?)""",
        RegexOption.IGNORE_CASE
    )
    private val kbMinRegex = Regex(
        """(?:min(?:imum)?|at\s*least|>=?)\s*(\d{1,4})\s*(?:kb|kbytes?)""",
        RegexOption.IGNORE_CASE
    )
    private val dpiRegex = Regex("""(\d{2,4})\s*dpi""", RegexOption.IGNORE_CASE)

    fun parse(raw: String): ParsedRule {
        val text = raw.trim()
        if (text.isEmpty()) return ParsedRule()

        var width: Float? = null
        var height: Float? = null
        var unit: FormUnit? = null
        dimRegex.find(text)?.let { m ->
            val w = m.groupValues[1].toFloatOrNull()
            val h = m.groupValues[3].toFloatOrNull()
            val uRaw = (m.groupValues[4].ifBlank { m.groupValues[2] }).lowercase()
            if (w != null && h != null && w > 0f && h > 0f) {
                width = w
                height = h
                unit = parseUnit(uRaw, w, h)
            }
        }

        var minKb: Int? = null
        var maxKb: Int? = null
        kbRangeRegex.find(text)?.let { m ->
            val lo = m.groupValues[1].toIntOrNull()
            val hi = m.groupValues[2].toIntOrNull()
            if (lo != null && hi != null && lo in 1..2000 && hi in lo..5000) {
                minKb = lo
                maxKb = hi
            }
        }
        if (maxKb == null) {
            kbMaxRegex.find(text)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 1..5000 }?.let {
                maxKb = it
            }
        }
        if (minKb == null) {
            kbMinRegex.find(text)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 1..2000 }?.let {
                minKb = it
            }
        }
        if (minKb != null && maxKb != null && minKb!! > maxKb!!) {
            val tmp = minKb
            minKb = maxKb
            maxKb = tmp
        }

        val dpi = dpiRegex.find(text)?.groupValues?.get(1)?.toIntOrNull()?.let { rawDpi ->
            when {
                rawDpi <= 150 -> FormPresets.DPI_100
                rawDpi <= 250 -> FormPresets.DPI_200
                else -> FormPresets.DPI_300
            }
        }

        return ParsedRule(width, height, unit, minKb, maxKb, dpi)
    }

    private fun parseUnit(raw: String, w: Float, h: Float): FormUnit = when {
        raw.startsWith("cm") -> FormUnit.CM
        raw.startsWith("mm") -> FormUnit.MM
        raw.startsWith("in") -> FormUnit.INCH
        raw.startsWith("px") || raw.startsWith("pixel") -> FormUnit.PX
        w <= 15f && h <= 15f -> FormUnit.CM
        else -> FormUnit.PX
    }
}
