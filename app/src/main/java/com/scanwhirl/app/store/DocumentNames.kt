package com.scanwhirl.app.store

import java.util.Locale

/** Library titles, not export filenames. Keep the batch-rename limit, including any suffix. */
internal object DocumentNames {
    private const val MAX_LENGTH = 80

    fun unique(proposed: String, existing: Collection<String>): String {
        val base = proposed.trim().replace('\n', ' ').replace('\r', ' ').ifBlank { "Scan" }
        val taken = existing.mapTo(HashSet()) { it.trim().lowercase(Locale.ROOT) }
        val clean = shorten(base, MAX_LENGTH)
        if (clean.lowercase(Locale.ROOT) !in taken) return clean
        // R22: an existing trailing " (n)" is a number to bump, not text to number again.
        val existingNumber = TRAILING_NUMBER.find(clean)
        val stem = existingNumber?.groupValues?.get(1)?.trimEnd() ?: clean
        var number = (existingNumber?.groupValues?.get(2)?.toIntOrNull() ?: 1) + 1
        while (true) {
            val suffix = " ($number)"
            val candidate = shorten(stem, MAX_LENGTH - suffix.length) + suffix
            if (candidate.lowercase(Locale.ROOT) !in taken) return candidate
            number++
        }
    }

    private val TRAILING_NUMBER = Regex("""^(.*?)\s*\((\d+)\)$""")

    private fun shorten(value: String, limit: Int): String {
        var end = minOf(value.length, limit)
        // Never split a supplementary Unicode character at the length boundary.
        if (end > 0 && end < value.length && value[end - 1].isHighSurrogate()) end--
        return value.substring(0, end).trimEnd()
    }
}
