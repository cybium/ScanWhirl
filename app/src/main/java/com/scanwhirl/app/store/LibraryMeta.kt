package com.scanwhirl.app.store

/**
 * Folders, tags, and explicit document lineage live in `meta.txt` as key lines
 * after the three fixed header lines (`name`, `createdAt`, `category`):
 *
 *     folder=<name>
 *     tags=<tag> <tag>...
 *     parent_id=<sourceDocId>
 *     variant_kind=<redacted|compressed|signed|organized|edited>
 *     variant_label=<short human label>
 *     source_count=<N>
 *
 * Old builds ignore unknown lines and old documents have none of them.
 * Values never contain newlines; tags use Unit Separator so commas are safe.
 */
object LibraryMeta {

    const val FOLDER_KEY = "folder="
    const val TAGS_KEY = "tags="
    const val PARENT_ID_KEY = "parent_id="
    const val VARIANT_KIND_KEY = "variant_kind="
    const val VARIANT_LABEL_KEY = "variant_label="
    const val SOURCE_COUNT_KEY = "source_count="
    internal const val MAX_TAGS = 30
    const val TAG_SEP = "\u001F"

    /** Folder names are one line, trimmed, at most 40 characters. */
    fun normalizeFolder(raw: String?): String? =
        raw?.replace('\n', ' ')?.replace('\r', ' ')?.trim()
            ?.replace(Regex("\\s+"), " ")
            ?.takeIf { it.isNotBlank() }
            ?.take(40)

    /** Tags are trimmed, de-duplicated case-insensitively, at most 24 chars, 30 max. */
    fun normalizeTags(raw: List<String>): List<String> {
        val seen = LinkedHashSet<String>()
        for (tag in raw) {
            val clean = tag.replace('\n', ' ').replace('\r', ' ').trim()
                .replace(Regex("\\s+"), " ").take(24)
            if (clean.isNotBlank() && seen.none { it.equals(clean, true) }) seen += clean
            if (seen.size >= MAX_TAGS) break
        }
        return seen.toList()
    }

    private fun cleanSingleLine(raw: String?, maxLen: Int): String? =
        raw?.replace('\n', ' ')?.replace('\r', ' ')?.trim()
            ?.takeIf { it.isNotBlank() }
            ?.take(maxLen)

    data class Organised(
        val folder: String?,
        val tags: List<String>,
        val parentId: String? = null,
        val variantKind: String? = null,
        val variantLabel: String? = null,
        val sourceCount: Int = 0
    )

    /** Reads the extra lines; anything unreadable or absent means "not set". */
    fun read(lines: List<String>): Organised {
        var folder: String? = null
        var tags: List<String> = emptyList()
        var parentId: String? = null
        var variantKind: String? = null
        var variantLabel: String? = null
        var sourceCount = 0
        for (line in lines.drop(HEADER_LINES)) {
            when {
                line.startsWith(FOLDER_KEY) ->
                    folder = normalizeFolder(line.substring(FOLDER_KEY.length))
                line.startsWith(TAGS_KEY) -> tags = normalizeTags(
                    line.substring(TAGS_KEY.length).split(TAG_SEP).filter { it.isNotBlank() }
                )
                line.startsWith(PARENT_ID_KEY) ->
                    parentId = cleanSingleLine(line.substring(PARENT_ID_KEY.length), 120)
                line.startsWith(VARIANT_KIND_KEY) ->
                    variantKind = cleanSingleLine(line.substring(VARIANT_KIND_KEY.length), 32)
                line.startsWith(VARIANT_LABEL_KEY) ->
                    variantLabel = cleanSingleLine(line.substring(VARIANT_LABEL_KEY.length), 48)
                line.startsWith(SOURCE_COUNT_KEY) ->
                    sourceCount = line.substring(SOURCE_COUNT_KEY.length).trim().toIntOrNull()?.coerceAtLeast(0) ?: 0
            }
        }
        return Organised(folder, tags, parentId, variantKind, variantLabel, sourceCount)
    }

    /**
     * Replaces folder and tags, keeping every other line (including lineage) untouched.
     * Iterates strictly after the 3-line header so a title starting with a key is safe.
     */
    fun write(lines: MutableList<String>, folder: String?, tags: List<String>) {
        for (i in lines.lastIndex downTo HEADER_LINES) {
            val line = lines[i]
            if (line.startsWith(FOLDER_KEY) || line.startsWith(TAGS_KEY)) lines.removeAt(i)
        }
        normalizeFolder(folder)?.let { lines += FOLDER_KEY + it }
        val clean = normalizeTags(tags)
        if (clean.isNotEmpty()) lines += TAGS_KEY + clean.joinToString(TAG_SEP)
    }

    /** Writes explicit provenance keys after the 3-line header without disturbing folder/tags. */
    fun writeLineage(
        lines: MutableList<String>,
        parentId: String?,
        variantKind: String?,
        variantLabel: String?,
        sourceCount: Int = 0
    ) {
        for (i in lines.lastIndex downTo HEADER_LINES) {
            val line = lines[i]
            if (line.startsWith(PARENT_ID_KEY) ||
                line.startsWith(VARIANT_KIND_KEY) ||
                line.startsWith(VARIANT_LABEL_KEY) ||
                line.startsWith(SOURCE_COUNT_KEY)
            ) {
                lines.removeAt(i)
            }
        }
        cleanSingleLine(parentId, 120)?.let { lines += PARENT_ID_KEY + it }
        cleanSingleLine(variantKind, 32)?.let { lines += VARIANT_KIND_KEY + it }
        cleanSingleLine(variantLabel, 48)?.let { lines += VARIANT_LABEL_KEY + it }
        if (sourceCount > 0) lines += SOURCE_COUNT_KEY + sourceCount
    }

    /** `meta.txt` header: name, createdAt, category (see [read]). */
    private const val HEADER_LINES = 3
}
