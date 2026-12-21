package com.scanwhirl.app.ui.shell

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.Drawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.LayerDrawable
import androidx.annotation.DrawableRes
import androidx.core.graphics.ColorUtils
import com.scanwhirl.app.R
import com.scanwhirl.app.ui.kit.SwStyle
import com.scanwhirl.app.ui.kit.SwTool
import com.scanwhirl.app.ui.kit.ToolJob

/** Semantic shell surfaces for Proofline. These work with every saved theme, not a new theme. */
internal object OverhaulShellChrome {
    fun hasDeskWidth(context: Context): Boolean =
        context.resources.configuration.screenWidthDp >= 384

    fun color(context: Context, token: Int) = SwStyle.color(context, token)

    fun accentWash(context: Context, surface: Int, amount: Float): Int = ColorUtils.blendARGB(
        color(context, surface), color(context, R.color.tok_accent), amount
    )

    fun iconTint(context: Context) = ColorStateList.valueOf(color(context, R.color.tok_accent))

    /** A continuous index, not seven identical cards. The accent marks the start of a job. */
    fun sectionRule(context: Context) = if (hasDeskWidth(context)) accentWash(context, R.color.tok_line, .35f)
        else color(context, R.color.tok_line)

    fun quietRail(context: Context): Drawable = SwStyle.rounded(
        context, accentWash(context, R.color.tok_surface, .035f), 10f,
        stroke = color(context, R.color.tok_line)
    )

    /** Subtle paper edge under the real row, with accent reserved for an actual selection. */
    fun paperRecord(context: Context, checked: Boolean): Drawable {
        val line = color(context, if (checked) R.color.tok_accent else R.color.tok_line)
        val inset = SwStyle.dp(context, 2f)
        return LayerDrawable(arrayOf(
            SwStyle.rounded(context, line, 10f),
            InsetDrawable(
                SwStyle.rounded(context, color(context, R.color.tok_surface), 10f, stroke = line),
                0, 0, 0, inset
            )
        ))
    }

    /** Edge-lit geometry; there is no moving or non-action decoration on the library records. */
    fun scanEntry(context: Context, radius: Float): Drawable = SwStyle.scanGradient(context, radius)

    @DrawableRes fun toolGlyph(tool: SwTool): Int = when (tool.id) {
        "scan" -> R.drawable.ic_proofline_scan
        "form_ready" -> R.drawable.ic_proofline_crop
        "import_pdf" -> R.drawable.ic_proofline_import
        "merge" -> R.drawable.ic_proofline_merge
        "pages_by_range" -> R.drawable.ic_proofline_split
        "organize_pages" -> R.drawable.ic_proofline_arrange
        "folders" -> R.drawable.ic_proofline_library
        "compress", "resize" -> R.drawable.ic_proofline_size
        "protect" -> R.drawable.ic_proofline_protect
        "redact" -> R.drawable.ic_proofline_hide
        "vault" -> R.drawable.ic_proofline_vault
        else -> tool.icon
    }

    @DrawableRes fun jobGlyph(job: ToolJob): Int = when (job) {
        ToolJob.SMALLER -> R.drawable.ic_proofline_size
        ToolJob.ORGANISE -> R.drawable.ic_proofline_arrange
        ToolJob.MARKUP -> R.drawable.ic_sym_signature
        ToolJob.PRIVATE -> R.drawable.ic_proofline_protect
        ToolJob.TEXT -> R.drawable.ic_proofline_inspect
        ToolJob.FORMAT -> R.drawable.ic_sym_description
        ToolJob.NEW -> R.drawable.ic_proofline_scan
    }
}