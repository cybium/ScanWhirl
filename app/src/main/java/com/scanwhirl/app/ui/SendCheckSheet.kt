package com.scanwhirl.app.ui

import android.app.Activity
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.scanwhirl.app.R
import com.scanwhirl.app.model.ScanDocument
import com.scanwhirl.app.store.ExportAuthorization
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.tools.CompressFlow
import com.scanwhirl.app.tools.HomeHost
import com.scanwhirl.app.ui.kit.SwProgress
import com.scanwhirl.app.ui.kit.SwSheet
import com.scanwhirl.app.ui.kit.SwStyle
import com.scanwhirl.app.util.ShareUtils
import com.scanwhirl.app.util.StatusLine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Pure policy evaluator for Send Check before leaving ScanWhirl.
 * Unit-tested in SendCheckFirewallTest.
 */
object SendCheckEvaluator {

    const val PORTAL_CAP_BYTES: Long = 200L * 1024L

    data class Verdict(
        val redactedSibling: ScanDocument?,
        val isOverPortalCap: Boolean,
        val canStripMetadata: Boolean,
        val fileSizeBytes: Long
    )

    fun evaluate(
        doc: ScanDocument,
        family: List<ScanDocument>,
        fileSizeBytes: Long
    ): Verdict {
        val redactedSibling = if (doc.variantKind == "redacted") {
            null
        } else {
            family.firstOrNull {
                it.id != doc.id && it.variantKind == "redacted" && it.isVaulted == doc.isVaulted
            }
        }
        return Verdict(
            redactedSibling = redactedSibling,
            isOverPortalCap = fileSizeBytes > PORTAL_CAP_BYTES,
            canStripMetadata = !doc.isLocked && !doc.isVaulted,
            fileSizeBytes = fileSizeBytes
        )
    }
}

/**
 * Send Check sheet opened from the Reader's primary Send action.
 * Surfaces the Safe-Share Firewall (when a redacted sibling exists), metadata stripping,
 * portal >200 KB notice, and routes every share strictly through SHAREGATE (ExportAuthorization).
 */
object SendCheckSheet {

    fun show(
        activity: AppCompatActivity,
        repo: ScanRepository,
        doc: ScanDocument,
        family: List<ScanDocument>,
        onSwitchToDoc: (ScanDocument) -> Unit
    ) {
        val sizeBytes = if (doc.pdfFile.isFile) doc.pdfFile.length() else doc.cachedSize
        val verdict = SendCheckEvaluator.evaluate(doc, family, sizeBytes)

        val content = LinearLayout(activity).apply {
            id = R.id.cyb_send_check_sheet
            orientation = LinearLayout.VERTICAL
        }

        // Document summary line
        content.addView(
            SwStyle.text(activity, 13.5f, SwStyle.color(activity, R.color.tok_text_2)).apply {
                text = activity.getString(
                    R.string.cyb_send_meta,
                    doc.pageCount.coerceAtLeast(1),
                    StatusLine.formatBytes(sizeBytes)
                )
            },
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = SwStyle.dp(activity, 12f) }
        )

        lateinit var sheet: SwSheet

        // 1. Safe-Share Firewall warning when a redacted sibling exists
        val redacted = verdict.redactedSibling
        if (redacted != null) {
            val firewall = LinearLayout(activity).apply {
                id = R.id.cyb_send_firewall_card
                orientation = LinearLayout.VERTICAL
                background = SwStyle.rounded(
                    activity,
                    SwStyle.color(activity, R.color.tok_danger_soft),
                    radiusDp = 14f,
                    stroke = SwStyle.color(activity, R.color.tok_danger),
                    strokeDp = 1f
                )
                val pad = SwStyle.dp(activity, 14f)
                setPadding(pad, pad, pad, pad)
            }
            firewall.addView(
                SwStyle.text(activity, 15f, SwStyle.color(activity, R.color.tok_danger), bold = true).apply {
                    text = activity.getString(R.string.cyb_send_firewall_title)
                }
            )
            firewall.addView(
                SwStyle.text(activity, 13f, SwStyle.color(activity, R.color.tok_text)).apply {
                    text = activity.getString(R.string.cyb_send_firewall_body)
                },
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = SwStyle.dp(activity, 4f) }
            )
            val switchBtn = SwStyle.text(
                activity, 14f, SwStyle.color(activity, R.color.tok_on_accent), bold = true
            ).apply {
                id = R.id.cyb_send_use_redacted
                text = activity.getString(R.string.cyb_send_switch_redacted)
                gravity = Gravity.CENTER
                minimumHeight = SwStyle.dp(activity, 48f)
                background = SwStyle.rounded(
                    activity, SwStyle.color(activity, R.color.tok_danger), radiusDp = 12f
                )
                isClickable = true
                isFocusable = true
                SwStyle.asButton(this)
                setOnClickListener {
                    sheet.dismiss()
                    onSwitchToDoc(redacted)
                }
            }
            firewall.addView(
                switchBtn,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = SwStyle.dp(activity, 10f) }
            )
            content.addView(
                firewall,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = SwStyle.dp(activity, 12f) }
            )
        }

        // 2. Metadata strip toggle
        val stripRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = SwStyle.rounded(
                activity, SwStyle.color(activity, R.color.tok_surface_2),
                radiusDp = 12f, stroke = SwStyle.color(activity, R.color.tok_line), strokeDp = 1f
            )
            val pad = SwStyle.dp(activity, 12f)
            setPadding(pad, pad, pad, pad)
        }
        val stripTextCol = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        stripTextCol.addView(
            SwStyle.text(activity, 14.5f, SwStyle.color(activity, R.color.tok_text), bold = true).apply {
                text = activity.getString(R.string.cyb_send_strip_meta_title)
            }
        )
        stripTextCol.addView(
            SwStyle.text(activity, 12.5f, SwStyle.color(activity, R.color.tok_text_2)).apply {
                text = activity.getString(
                    if (verdict.canStripMetadata) R.string.cyb_send_strip_meta_sub
                    else R.string.cyb_send_strip_meta_locked
                )
            },
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = SwStyle.dp(activity, 2f) }
        )
        stripRow.addView(stripTextCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val stripSwitch = Switch(activity).apply {
            id = R.id.cyb_send_strip_meta
            isEnabled = verdict.canStripMetadata
            isChecked = verdict.canStripMetadata
            thumbTintList = ColorStateList.valueOf(SwStyle.color(activity, R.color.tok_accent))
        }
        stripRow.addView(stripSwitch)
        content.addView(
            stripRow,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = SwStyle.dp(activity, 10f) }
        )

        // 3. >200 KB portal size notice
        if (verdict.isOverPortalCap) {
            val sizeCard = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                background = SwStyle.rounded(
                    activity, SwStyle.color(activity, R.color.tok_warn_soft),
                    radiusDp = 12f, stroke = SwStyle.color(activity, R.color.tok_warn), strokeDp = 1f
                )
                val pad = SwStyle.dp(activity, 12f)
                setPadding(pad, pad, pad, pad)
            }
            sizeCard.addView(
                SwStyle.text(activity, 14f, SwStyle.color(activity, R.color.tok_warn), bold = true).apply {
                    text = activity.getString(
                        R.string.cyb_send_size_warn_title, StatusLine.formatBytes(sizeBytes)
                    )
                }
            )
            sizeCard.addView(
                SwStyle.text(activity, 12.5f, SwStyle.color(activity, R.color.tok_text)).apply {
                    text = activity.getString(R.string.cyb_send_size_warn_body)
                },
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = SwStyle.dp(activity, 2f) }
            )
            val shrinkBtn = SwStyle.text(
                activity, 13.5f, SwStyle.color(activity, R.color.tok_warn), bold = true
            ).apply {
                id = R.id.cyb_send_shrink_btn
                text = activity.getString(R.string.cyb_send_shrink_cta)
                minimumHeight = SwStyle.dp(activity, 40f)
                gravity = Gravity.CENTER_VERTICAL
                isClickable = true
                isFocusable = true
                SwStyle.asButton(this)
                setOnClickListener {
                    sheet.dismiss()
                    val host = object : HomeHost {
                        override fun refreshList() = Unit
                        override fun showProgress(titleRes: Int): SwProgress =
                            SwProgress.show(activity, activity.getString(titleRes))
                        override fun toast(res: Int, duration: Int) =
                            Toast.makeText(activity, res, duration).show()
                        override fun toast(message: CharSequence, duration: Int) =
                            Toast.makeText(activity, message, duration).show()
                    }
                    CompressFlow(activity, repo, host, pickPdf = {}, docs = { repo.listDocuments() })
                        .startWith(doc)
                }
            }
            sizeCard.addView(
                shrinkBtn,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = SwStyle.dp(activity, 4f) }
            )
            content.addView(
                sizeCard,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = SwStyle.dp(activity, 10f) }
            )
        }

        // Honest note
        content.addView(
            SwStyle.text(activity, 12.5f, SwStyle.color(activity, R.color.tok_text_2)).apply {
                text = activity.getString(R.string.cyb_send_share_note)
            }
        )

        val primaryLabel = when {
            redacted != null -> R.string.cyb_send_share_original_anyway
            doc.variantKind == "redacted" -> R.string.cyb_send_share_safe_btn
            else -> R.string.cyb_send_share_btn
        }

        sheet = SwSheet.builder(activity)
            .setTitle(R.string.cyb_send_title)
            .setContent(content)
            .setPrimary(primaryLabel) {
                dispatchShare(activity, repo, doc, stripMeta = stripSwitch.isChecked && verdict.canStripMetadata)
            }
            .setSecondary(android.R.string.cancel)
            .build()
        sheet.show()
    }

    private fun dispatchShare(
        activity: AppCompatActivity,
        repo: ScanRepository,
        doc: ScanDocument,
        stripMeta: Boolean
    ) {
        ProtectionDialogs.guardExport(activity, repo, doc, onResolved = {}) {
            if (!ExportAuthorization.guard(activity, doc, ExportAuthorization.Route.SHARE)) return@guardExport
            if (!stripMeta) {
                ShareUtils.share(activity, doc)
                return@guardExport
            }
            activity.lifecycleScope.launch {
                val cleaned = withContext(Dispatchers.IO) {
                    runCatching {
                        val copy = repo.removeMetadata(doc.id)
                        repo.setLineage(
                            copy.id,
                            parentId = doc.parentId ?: doc.id,
                            variantKind = doc.variantKind ?: "edited",
                            variantLabel = "Clean metadata"
                        )
                        copy
                    }.getOrNull()
                }
                if (activity.isFinishing || activity.isDestroyed) return@launch
                if (cleaned != null) {
                    if (!ExportAuthorization.guard(activity, cleaned, ExportAuthorization.Route.SHARE)) {
                        return@launch
                    }
                    ShareUtils.share(activity, cleaned)
                } else {
                    ShareUtils.share(activity, doc)
                }
            }
        }
    }
}
