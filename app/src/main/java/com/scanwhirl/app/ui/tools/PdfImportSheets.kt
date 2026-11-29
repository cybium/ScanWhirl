package com.scanwhirl.app.ui.tools

import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.scanwhirl.app.R
import com.scanwhirl.app.store.DigitalOffer
import com.scanwhirl.app.store.DigitalRefusal
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.ui.ImportRasterNotice
import com.scanwhirl.app.ui.kit.SwSheet
import com.scanwhirl.app.ui.kit.SwStyle
import com.scanwhirl.app.util.PdfImportBudget
import com.scanwhirl.app.util.SizeUnits

/**
 * v2 UI: 03_tools_hub — the swsheets around a big PDF import: the pre-check decision, the page
 * range and the "Importing page k of N" progress with Cancel.
 */
object PdfImportSheets {

    /** CP1: the shared decimal formatter; the old local one counted 1024-byte MB. */
    fun formatSize(bytes: Long): String = SizeUnits.format(bytes)

    /** "This PDF has N pages": Import all / Choose pages / Cancel. */
    fun ask(
        activity: AppCompatActivity,
        plan: PdfImportBudget.Plan,
        onDecision: (ScanRepository.ImportDecision) -> Unit
    ): SwSheet = ask(activity, plan, null, onDecision)

    /**
     * W7b-3: the same pre-check, aware of whether the bytes can be kept.
     *
     * - digital keep-text: no D1 warning; "Import all" keeps the exact PDF and
     *   "Choose pages" builds a fresh copy of the chosen range;
     * - refused/ineligible: only the explicit image-copy consent, with the D1
     *   raster warning, exactly as the legacy path states it;
     * - [digital] null: the legacy raster sheet (still used by Protect/Vault).
     */
    fun ask(
        activity: AppCompatActivity,
        plan: PdfImportBudget.Plan,
        digital: DigitalOffer?,
        onDecision: (ScanRepository.ImportDecision) -> Unit
    ): SwSheet = when (digital) {
        is DigitalOffer.ImageOnly -> imageConsent(activity, plan, digital.refusal, onDecision)
        is DigitalOffer.KeepText -> keepText(activity, plan, digital.hasText, onDecision)
        else -> rasterAsk(activity, plan, onDecision)
    }

    private fun rasterAsk(
        activity: AppCompatActivity,
        plan: PdfImportBudget.Plan,
        onDecision: (ScanRepository.ImportDecision) -> Unit
    ): SwSheet {
        var settled = false
        fun decide(decision: ScanRepository.ImportDecision, sheet: SwSheet) {
            if (settled) return
            settled = true
            sheet.dismiss()
            onDecision(decision)
        }
        val sheet = SwSheet.builder(activity)
            .setTitle(activity.getString(R.string.tools_import_plan_title, plan.pageCount))
            // D1: the import plan is the last door before rasterisation; the notice is the same
            // sentence used by the Library and Scan FAB doors (single helper, no copy drift).
            .setMessage(
                ImportRasterNotice.appendTo(
                    activity,
                    activity.getString(
                        R.string.tools_import_plan_msg,
                        formatSize(plan.estimateBytes),
                        formatSize(plan.freeBytes)
                    )
                )
            )
            .setSecondary(R.string.sheet_cancel)
            .build()
        sheet.setPrimary(R.string.tools_import_all) { decide(ScanRepository.ImportDecision.All, sheet) }
        sheet.setSecondary(R.string.sheet_cancel) { decide(ScanRepository.ImportDecision.Cancel, sheet) }
        val choose = rangeEntry(
            activity, plan.pageCount, keepText = false, sheet,
            isSettled = { settled }, markSettled = { settled = true }, onDecision = onDecision
        )
        sheet.setContent(choose)
        sheet.setOnDismissListener {
            if (!settled) {
                settled = true
                onDecision(ScanRepository.ImportDecision.Cancel)
            }
        }
        return sheet
    }

    /** Eligible digital source: the original PDF is kept, so no D1 raster warning. */
    private fun keepText(
        activity: AppCompatActivity,
        plan: PdfImportBudget.Plan,
        hasText: Boolean,
        onDecision: (ScanRepository.ImportDecision) -> Unit
    ): SwSheet {
        var settled = false
        fun decide(decision: ScanRepository.ImportDecision, sheet: SwSheet) {
            if (settled) return
            settled = true
            sheet.dismiss()
            onDecision(decision)
        }
        val sheet = SwSheet.builder(activity)
            .setTitle(activity.getString(R.string.tools_import_plan_title, plan.pageCount))
            .setMessage(
                if (hasText) R.string.tools_import_keep_msg
                else R.string.tools_import_keep_no_text
            )
            .setSecondary(R.string.sheet_cancel)
            .build()
        sheet.setPrimary(R.string.tools_import_all) { decide(ScanRepository.ImportDecision.All, sheet) }
        sheet.setSecondary(R.string.sheet_cancel) { decide(ScanRepository.ImportDecision.Cancel, sheet) }
        val choose = rangeEntry(
            activity, plan.pageCount, keepText = true, sheet,
            isSettled = { settled }, markSettled = { settled = true }, onDecision = onDecision
        )
        sheet.setContent(choose)
        sheet.setOnDismissListener {
            if (!settled) {
                settled = true
                onDecision(ScanRepository.ImportDecision.Cancel)
            }
        }
        return sheet
    }

    /** The D1 consent for a PDF the engine refused: images only, and only by this tap. */
    private fun imageConsent(
        activity: AppCompatActivity,
        plan: PdfImportBudget.Plan,
        refusal: DigitalRefusal,
        onDecision: (ScanRepository.ImportDecision) -> Unit
    ): SwSheet {
        var settled = false
        fun decide(decision: ScanRepository.ImportDecision, sheet: SwSheet) {
            if (settled) return
            settled = true
            sheet.dismiss()
            onDecision(decision)
        }
        val reason = activity.getString(
            when (refusal) {
                DigitalRefusal.ENCRYPTED -> R.string.digital_refused_encrypted
                DigitalRefusal.INTERACTIVE_FORM -> R.string.digital_refused_form
                DigitalRefusal.XFA -> R.string.digital_refused_xfa
                DigitalRefusal.SCRIPT -> R.string.digital_refused_script
                DigitalRefusal.ATTACHMENTS -> R.string.digital_refused_attachments
                DigitalRefusal.BUDGET -> R.string.digital_refused_budget
                DigitalRefusal.MALFORMED -> R.string.digital_refused_malformed
                DigitalRefusal.UNSUPPORTED -> R.string.digital_refused_unsupported
                DigitalRefusal.UNAVAILABLE -> R.string.digital_refused_unavailable
            }
        )
        val detail = activity.getString(
            R.string.tools_import_image_detail,
            formatSize(plan.estimateBytes)
        )
        val sheet = SwSheet.builder(activity)
            .setTitle(R.string.tools_import_image_title)
            .setMessage(
                "$reason\n\n$detail\n\n" + ImportRasterNotice.text(activity)
            )
            .setSecondary(R.string.tools_import_choose_another)
            .build()
        sheet.setPrimary(R.string.tools_import_image_primary) {
            decide(ScanRepository.ImportDecision.All, sheet)
        }
        sheet.setSecondary(R.string.tools_import_choose_another) {
            decide(ScanRepository.ImportDecision.ChooseAnother, sheet)
        }
        val choose = rangeEntry(
            activity, plan.pageCount, keepText = false, sheet,
            isSettled = { settled }, markSettled = { settled = true }, onDecision = onDecision
        )
        sheet.setContent(choose)
        sheet.setOnDismissListener {
            if (!settled) {
                settled = true
                onDecision(ScanRepository.ImportDecision.Cancel)
            }
        }
        return sheet
    }

    private fun rangeEntry(
        activity: AppCompatActivity,
        pageCount: Int,
        keepText: Boolean,
        sheet: SwSheet,
        isSettled: () -> Boolean,
        markSettled: () -> Unit,
        onDecision: (ScanRepository.ImportDecision) -> Unit
    ): android.widget.TextView {
        val choose = SwStyle.text(
            activity, 14f, SwStyle.color(activity, R.color.cyan_primary), bold = true
        ).apply {
            id = R.id.toolImportChoosePages
            text = activity.getString(R.string.tools_import_choose_pages)
            gravity = Gravity.CENTER
            minimumHeight = SwStyle.dp(activity, 48f)
            isClickable = true
            setOnClickListener {
                if (isSettled()) return@setOnClickListener
                markSettled()
                sheet.dismiss()
                showRange(activity, pageCount, keepText) { decision ->
                    onDecision(
                        if (decision is ScanRepository.ImportDecision.Pages) decision
                        else ScanRepository.ImportDecision.Cancel
                    )
                }.show()
            }
        }
        return choose
    }

    /** The page-range sheet ("1-20, 45"); invalid input stays open with a clear line. */
    fun showRange(
        activity: AppCompatActivity,
        pageCount: Int,
        keepText: Boolean = false,
        onDecision: (ScanRepository.ImportDecision) -> Unit
    ): SwSheet {
        val sheet = SwSheet.builder(activity)
            .setTitle(R.string.tools_import_range_title)
            .setMessage(if (keepText) R.string.tools_import_keep_range_msg else R.string.tools_import_range_msg)
            .setSecondary(R.string.sheet_cancel)
            .build()
        var settled = false
        val input = EditText(activity).apply {
            id = R.id.toolImportRange
            hint = activity.getString(R.string.tools_setup_ranges_hint)
            setHintTextColor(SwStyle.color(activity, R.color.text_hologram_dim))
            setTextColor(SwStyle.color(activity, R.color.text_hologram_hi))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            background = SwStyle.rounded(
                activity,
                SwStyle.color(activity, R.color.glass_surface),
                radiusDp = 14f,
                stroke = SwStyle.color(activity, R.color.sw_field_border)
            )
            val pad = SwStyle.dp(activity, 14f)
            setPadding(pad, pad, pad, pad)
            inputType = InputType.TYPE_CLASS_TEXT
            isSingleLine = true
        }
        sheet.setContent(input)
        sheet.setPrimary(R.string.tools_import_pages)
        sheet.keepOpenOnPrimary()
        sheet.primaryButton.setOnClickListener {
            if (settled) return@setOnClickListener
            val indices = PdfImportBudget.indices(input.text.toString(), pageCount)
            if (indices == null) {
                sheet.setMessage(R.string.tools_import_range_error)
            } else {
                settled = true
                sheet.dismiss()
                onDecision(ScanRepository.ImportDecision.Pages(indices))
            }
        }
        sheet.setSecondary(R.string.sheet_cancel) {
            if (!settled) {
                settled = true
                onDecision(ScanRepository.ImportDecision.Cancel)
            }
        }
        sheet.setOnDismissListener {
            // Closing without a range means no import.
            if (!settled) {
                settled = true
                onDecision(ScanRepository.ImportDecision.Cancel)
            }
        }
        return sheet
    }

    /** "Importing page k of N" with Cancel. Update with [SwSheet.setMessage]. */
    fun progress(
        activity: AppCompatActivity,
        keepText: Boolean = false,
        onCancel: () -> Unit
    ): SwSheet {
        val sheet = SwSheet.builder(activity)
            .setTitle(R.string.tools_import_progress_title)
            .setMessage(if (keepText) R.string.tools_import_keep_progress else R.string.tools_import_starting)
            .setSecondary(R.string.sheet_cancel) { onCancel() }
            .build()
        sheet.setContent(
            LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                addView(
                    SwStyle.text(activity, 13f, SwStyle.color(activity, R.color.text_hologram_dim)).apply {
                        text = activity.getString(R.string.tools_import_cancel_note)
                    },
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = SwStyle.dp(activity, 4f) }
                )
            }
        )
        return sheet
    }

    /** "Not enough free space": the same refusal copy for every device-PDF path. */
    fun refuse(activity: AppCompatActivity, plan: PdfImportBudget.Plan): SwSheet =
        SwSheet.builder(activity)
            .setTitle(R.string.tools_import_low_space_title)
            .setMessage(
                activity.getString(
                    R.string.tools_import_no_space,
                    SizeUnits.format(plan.estimateBytes),
                    SizeUnits.format(plan.freeBytes)
                )
            )
            .setPrimary(R.string.sheet_got_it)
            .build()

    /** Progress line for [SwSheet.setMessage]. */
    fun progressText(activity: AppCompatActivity, done: Int, total: Int): String =
        activity.getString(R.string.tools_import_progress_msg, done, total)
}
