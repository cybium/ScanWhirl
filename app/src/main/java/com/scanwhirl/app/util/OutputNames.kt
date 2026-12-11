package com.scanwhirl.app.util

import java.util.Locale

/**
 * One naming rule for every tool output (1.4.0 redesign, naming flow B).
 *
 * A new tool copy is named `<source stem> - <verb>` (`Rent agreement - compressed`,
 * `Rent agreement - merged`, ...). The stem is the source name with a previous tool verb,
 * a split-part suffix or a `(2)` collision number removed, so re-running a tool never stacks
 * suffixes. `" (2)"`, `" (3)"` ... remain the only collision fallback: they are appended when
 * the name is already in the Library, and the UI tells the person that this happened.
 *
 * Names are sanitised with [ExportNames] (illegal file-name characters removed, 60 code
 * points, Devanagari kept), and the extension stays read-only.
 *
 * Pure and Android-free so every lane can use the same rule. The verb is supplied by the
 * caller, so Hindi verbs come from `strings_tl14.xml`; [canonicalVerb] gives the English verb
 * for the repository's existing labels.
 */
object OutputNames {

    /** Short labels older builds appended, in English and Hindi (read back only). */
    private val TOOL_LABELS = listOf(
        "compressed", "clean", "signed", "watermarked", "numbered", "stamped", "redacted",
        "highlighted", "marked", "drawn", "merged", "copy", "long image", "to word",
        "to powerpoint", "business card", "passport photo", "id card",
        "pages", "page", "text", "searchable", "archive", "protected", "edited",
        "organized", "long", "images", "image", "word", "slides", "powerpoint", "excel",
        "zip", "resized",
        "संपीड़ित", "साफ़", "हस्ताक्षरित", "वॉटरमार्क", "प्रतिलिपि", "क्रमांकित", "छिपाया गया",
        "पृष्ठ", "पेज", "लंबा", "चित्र", "शब्द", "स्लाइड", "एक्सेल", "संग्रह", "सुरक्षित",
        "संपादित", "व्यवस्थित", "आकार बदला", "पन्ने", "मिलाया", "लिखाई",
        "खोजने योग्य", "तस्वीरें", "प्रस्तुति", "छिपाया हुआ"
    )

    /** The default verbs named by the 1.4.0 spec, in English. */
    private val VERBS = setOf(
        "compressed", "pages", "merged", "clean", "signed", "text", "searchable",
        "archive", "protected", "edited", "organized", "long", "images", "word",
        "slides", "excel", "zip"
    )

    // A "Pages" suffix may be a range (1-3) or a comma list (1, 10, 13-15). Both are one suffix.
    private val PAGE_RANGE = "\\d+(?:\\s*-\\s*\\d+)?"
    private val SUFFIX = Regex(
        "(?i)\\s*(?:-\\s*|\\(\\s*)(" +
            TOOL_LABELS.joinToString("|") { Regex.escape(it) } +
            "|pages?\\s*$PAGE_RANGE(?:\\s*,\\s*$PAGE_RANGE)*)\\s*\\)?$"
    )

    /** A split part's old name ended in "part 2" (Hindi "भाग 2"); that is stripped too. */
    private val PART_SUFFIX = Regex("(?i)\\s*(?:-\\s*)?(?:part|भाग)\\s*\\d+$")

    /** The collision fallback this rule itself appends (" (2)", " (3)", ...). */
    private val TRAILING_COUNTER = Regex("\\s*\\(\\d+\\)$")

    /**
     * The English verb for a producer's tool label: `"Compressed"` -> `"compressed"`,
     * `"Pages 2-4"` -> `"pages"`, `"Redacted"`/`"Watermarked"` -> `"edited"`. An unknown label is
     * lower-cased and kept, so a caller that already passes a verb still works.
     */
    fun canonicalVerb(toolLabel: String): String {
        val label = toolLabel.trim().lowercase(Locale.ROOT).replace(Regex("\\s+"), " ")
        return when {
            label.startsWith("page") -> "pages"
            label == "redacted" || label == "watermarked" || label == "marked" ||
                label == "highlighted" || label == "numbered" || label == "stamped" ||
                label == "drawn" -> "edited"
            label == "jpg" || label == "jpeg" || label == "png" || label == "image" -> "images"
            label == "powerpoint" || label == "to powerpoint" || label == "slide" -> "slides"
            label == "long image" || label == "long" -> "long"
            label == "to word" -> "word"
            label == "removed metadata" || label == "clean metadata" -> "clean"
            label == "resized" -> "edited"
            label.isBlank() -> ""
            label in VERBS -> label
            label == "compress" -> "compressed"
            label == "merge" -> "merged"
            label == "convert" -> "edited"
            else -> label
        }
    }

    /**
     * The default for a new tool copy: `<clean stem> - <verb>`, made unique with the existing
     * " (2)", " (3)" fallback. [verb] is localised by the caller (Hindi through strings).
     */
    fun forTool(baseName: String, verb: String, existingNames: Collection<String>): String {
        val stem = ExportNames.sanitizeBase(cleanBase(baseName))
        val cleanVerb = canonicalVerb(verb)
        val suffix = if (cleanVerb.isBlank()) "" else " - $cleanVerb"
        return unique(stem, existingNames, suffix)
    }

    /**
     * The default for a new copy of an object with no tool verb (the merge prefill when a
     * caller wants the stem alone). Kept for the older API; a tool should use [forTool].
     */
    fun forNewCopy(sourceName: String, existingNames: Collection<String>): String {
        val stem = ExportNames.sanitizeBase(cleanBase(sourceName))
        return unique(stem, existingNames)
    }

    /** Normalises a name typed into the editable field before it is published. */
    fun newCopyFromField(typed: String, existingNames: Collection<String>): String {
        val stem = ExportNames.sanitizeBase(
            ExportNames.stripKnownExtension(typed.trim().replace(Regex("\\s+"), " "))
        )
        return unique(stem, existingNames)
    }

    /**
     * Applies the same " (2)", " (3)", ... rule to a name a caller already built in full.
     * H3-6: Compress-to-target passes its own name and still gets a unique one.
     */
    fun uniqueName(candidate: String, existingNames: Collection<String>): String {
        val base = ExportNames.sanitizeBase(
            candidate.trim().replace(Regex("\\s+"), " ")
        )
        return unique(base, existingNames)
    }

    /**
     * A split output is "<document name> part 1", "<name> part 2", ... in page order.
     * A part number is a meaningful result, not a verb suffix, so it is kept. [partWord] is
     * localised by the caller (Hindi: "भाग"). A previous part suffix is cleaned first.
     */
    fun forSplitPart(
        baseName: String,
        part: Int,
        existingNames: Collection<String>,
        partWord: String = "part"
    ): String {
        val base = ExportNames.sanitizeBase(
            PART_SUFFIX.replace(cleanBase(baseName), "").trim()
        ).ifBlank { "Scan" }
        val word = partWord.trim().replace(Regex("\\s+"), " ").ifBlank { "part" }
        return unique("$base $word ${part.coerceAtLeast(1)}", existingNames)
    }

    /**
     * Trims, drops a known extension and strips every old tool suffix / split part / collision
     * number a previous run stacked, so `Rent - compressed (2)` becomes `Rent`.
     */
    private fun cleanBase(baseName: String): String {
        var base = ExportNames.stripKnownExtension(baseName.trim()).replace(Regex("\\s+"), " ")
        // A "(2)" is the collision fallback, never part of the real stem.
        base = TRAILING_COUNTER.replace(base, "").trim()
        while (true) {
            val match = SUFFIX.find(base) ?: break
            if (match.range.last != base.lastIndex) break
            val stripped = base.substring(0, match.range.first).trim()
            if (stripped.isEmpty()) break
            base = stripped
            base = TRAILING_COUNTER.replace(base, "").trim()
        }
        return if (base.isEmpty()) baseName.trim().ifBlank { "Scan" } else base
    }

    /** Appends " (2)", " (3)", ... until the name is free (case-insensitive), within 60 points. */
    private fun unique(
        candidate: String,
        existingNames: Collection<String>,
        suffix: String = ""
    ): String {
        val taken = existingNames.map { it.trim().lowercase(Locale.ROOT) }.toSet()
        fun fit(counter: String): String {
            val capacity = ExportNames.MAX_BASE_CODE_POINTS - counter.length
            val keptSuffix = ExportNames.truncate(suffix, capacity - "Scan".length).trimEnd()
            val room = capacity - keptSuffix.codePointCount(0, keptSuffix.length)
            val stem = ExportNames.truncate(candidate, room).trim().ifBlank { "Scan" }
            return "$stem$keptSuffix$counter"
        }
        val base = fit("")
        if (base.lowercase(Locale.ROOT) !in taken) return base
        var n = 2
        while (true) {
            val proposal = fit(" ($n)")
            if (proposal.lowercase(Locale.ROOT) !in taken) return proposal
            n++
        }
    }
}
