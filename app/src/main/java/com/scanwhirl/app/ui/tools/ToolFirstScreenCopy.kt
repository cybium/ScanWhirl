package com.scanwhirl.app.ui.tools

import android.content.Context
import androidx.annotation.StringRes
import com.scanwhirl.app.R

/**
 * VQA V103–V107 / V114: a bare format noun ("ZIP", "Word", "Protect") is not an instruction.
 * Each named tool's first screen gets one short line saying what happens. The Tools hub tile
 * and the shared result screen keep their own owners; this helper only feeds first screens.
 */
object ToolFirstScreenCopy {

    @StringRes
    fun forTool(toolId: String): Int? = when (toolId) {
        "compress" -> R.string.tl14_purpose_compress
        "merge" -> R.string.tl14_purpose_merge
        "duplicate" -> R.string.tl14_purpose_duplicate
        "pdf_to_images" -> R.string.tl14_purpose_pdf_to_images
        "split" -> R.string.w5e_purpose_pages_by_range
        "extract" -> R.string.w5e_purpose_pages_by_range
        "pages_by_range" -> R.string.w5e_purpose_pages_by_range
        "to_word" -> R.string.w5e_purpose_to_word
        "to_excel" -> R.string.w5e_purpose_to_excel
        "to_powerpoint" -> R.string.w5e_purpose_to_powerpoint
        "long_image" -> R.string.w5e_purpose_long_image
        "zip" -> R.string.w5e_purpose_zip
        "pdfa" -> R.string.w5e_purpose_pdfa
        "batch_tools" -> R.string.w5e_purpose_batch_tools
        "searchable_pdf" -> R.string.w5e_purpose_searchable_pdf
        "link_index" -> R.string.w5e_purpose_link_index
        "form_ready" -> R.string.w5e_purpose_form_ready
        "remove_metadata" -> R.string.w5e_purpose_remove_metadata
        "qr_code" -> R.string.w5e_purpose_qr_code
        "protect" -> R.string.w5e_purpose_protect
        "unlock" -> R.string.w5e_purpose_unlock
        // V107: this line belongs to the tool's setup screen, NOT the OCR editor. The editor's
        // 62-word budget and 320 dp text-fit limit stay untouched; the detail is in its menu.
        "read_text" -> R.string.w5e_purpose_read_text
        else -> null
    }

    fun text(context: Context, toolId: String): String? =
        forTool(toolId)?.let(context::getString)
}
