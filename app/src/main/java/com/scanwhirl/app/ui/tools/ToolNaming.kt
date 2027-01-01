package com.scanwhirl.app.ui.tools

import android.content.Context
import android.widget.TextView
import androidx.annotation.StringRes
import com.scanwhirl.app.R
import com.scanwhirl.app.util.OutputNames

/**
 * 1.4.0 R1 — the per-tool half of the naming rule: which verb a tool appends, the fixed
 * extension its editable 'File name' field shows, and the collision-safe default name.
 *
 * The verb itself is a string resource, so Hindi gets "Rent - संपीड़ित" and English gets
 * "Rent - compressed". [OutputNames] stays Android-free and pure.
 */
object ToolNaming {

    /** The verbs shown by the setup screen and the result card. */
    @StringRes
    fun verbRes(toolId: String): Int? = when (toolId) {
        "compress" -> R.string.tl14_verb_compressed
        "pages_by_range", "split", "extract" -> R.string.tl14_verb_pages
        "merge" -> R.string.tl14_verb_merged
        "duplicate" -> R.string.tl14_verb_copy
        "remove_metadata" -> R.string.tl14_verb_clean
        "long_image" -> R.string.tl14_verb_long
        "pdf_to_images" -> R.string.tl14_verb_images
        "to_word" -> R.string.tl14_verb_word
        "to_powerpoint" -> R.string.tl14_verb_slides
        "to_excel" -> R.string.tl14_verb_excel
        "zip" -> R.string.tl14_verb_zip
        "resize" -> R.string.tl14_verb_edited
        "form_ready", "id_card" -> R.string.tl14_verb_edited
        else -> null
    }

    fun verb(context: Context, toolId: String): String =
        verbRes(toolId)?.let(context::getString) ?: ""

    /** The read-only extension the field shows; null when the tool takes no name. */
    fun suffix(toolId: String): String? = when (toolId) {
        "compress", "pages_by_range", "split", "extract", "merge", "duplicate",
        "remove_metadata" -> ".pdf"
        "long_image" -> ".jpg"
        "pdf_to_images" -> ".jpg"
        "to_word" -> ".docx"
        "to_powerpoint" -> ".pptx"
        "to_excel" -> ".xlsx"
        "zip" -> ".zip"
        "resize" -> ".jpg"
        else -> null
    }

    /** True for every tool whose run writes a new named file. */
    fun createsFile(toolId: String): Boolean = suffix(toolId) != null

    /** `<stem> - <localised verb>`, collision-safe against [existingNames]. */
    fun suggested(
        context: Context,
        toolId: String,
        sourceName: String,
        existingNames: Collection<String>
    ): String = if (toolId == "zip") {
        // The field already displays .zip. Source PDFs do not collide with the archive.
        OutputNames.forNewCopy(sourceName, existingNames.filter { it.endsWith(".zip", ignoreCase = true) })
    } else OutputNames.forTool(sourceName, verb(context, toolId), existingNames)

    /** A chosen verb for a file that has no tool id (Compress from the viewer, Resize). */
    fun suggestedWithVerb(
        sourceName: String,
        verb: String,
        existingNames: Collection<String>
    ): String = OutputNames.forTool(sourceName, verb, existingNames)

    /** Keeps the result caption short while still naming the extension in the card label. */
    fun extensionLabel(suffix: String?): String =
        suffix?.trimStart('.')?.uppercase(java.util.Locale.ROOT).orEmpty()

    /** A chip label is the one text child of the kit's chip cell. */
    fun chipLabel(cell: android.view.View): TextView? {
        if (cell is TextView) return cell
        return cell.findViewById<TextView>(R.id.swStripLabel)
    }
}
