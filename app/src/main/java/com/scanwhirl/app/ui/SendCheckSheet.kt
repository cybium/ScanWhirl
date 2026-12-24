package com.scanwhirl.app.ui

import android.content.res.ColorStateList
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import com.scanwhirl.app.R
import com.scanwhirl.app.ScanWhirlApp
import com.scanwhirl.app.model.ScanDocument
import com.scanwhirl.app.store.ExportAuthorization
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.ui.kit.SwSheet
import com.scanwhirl.app.ui.kit.SwStyle
import com.scanwhirl.app.ui.kit.SwType
import com.scanwhirl.app.util.ShareUtils
import com.scanwhirl.app.util.SizeUnits
import java.util.Locale

/**
 * ScanWhirl Cybium — Send Check Sheet & Safe-Share Firewall.
 *
 * Shown before opening the Android Sharesheet for a saved document:
 *  - Clearly names the exact outgoing file, page count, and real measured size.
 *  - Warns if a redacted copy of this same document already exists in the Library
 *    ("Share redacted copy" primary, "Share original anyway" secondary).
 *  - Flags PDFs larger than 200 KB with a 1-tap Compress shortcut.
 *  - Always gates the actual export through [ExportAuthorization.guard] (SHAREGATE).
 */
object SendCheckSheet {

    const val PORTAL_WARN_BYTES = 200_000L

    /** Finds a likely redacted sibling copy created from [doc] in the same Library. */
    fun findRedactedSibling(doc: ScanDocument, allDocs: List<ScanDocument>): ScanDocument? {
        if (isRedactedName(doc.name)) return null
        val base = doc.name.trim().lowercase(Locale.ROOT)
        if (base.isBlank()) return null
        return allDocs.firstOrNull { candidate ->
            candidate.id != doc.id &&
                !candidate.isVaulted &&
                isRedactedName(candidate.name) &&
                candidate.name.trim().lowercase(Locale.ROOT).startsWith(base)
        }
    }

    /** True when [name] matches ScanWhirl's redaction copy suffix convention. */
    fun isRedactedName(name: String): Boolean {
        val lower = name.trim().lowercase(Locale.ROOT)
        return lower.endsWith(" - hidden") ||
            lower.endsWith("- hidden") ||
            lower.contains("redacted")
    }

    fun show(
        activity: AppCompatActivity,
        repo: ScanRepository,
        doc: ScanDocument,
        onCompressFirst: ((ScanDocument) -> Unit)? = null,
        onProceedShare: (ScanDocument) -> Unit = { target -> ShareUtils.share(activity, target) }
    ) {
        if (doc.isVaulted) {
            return
        }
        val allDocs = runCatching { repo.listDocuments() }.getOrDefault(emptyList())
        val redactedSibling = findRedactedSibling(doc, allDocs)
        val isRedacted = isRedactedName(doc.name)
        val sizeBytes = runCatching {
            if (doc.pdfFile.exists()) doc.pdfFile.length() else doc.pageFiles.sumOf { it.length() }
        }.getOrDefault(doc.cachedSize)

        val body = LinearLayout(activity).apply {
            id = R.id.cybiumSendCheckRoot
            orientation = LinearLayout.VERTICAL
        }

        // Document summary card
        val summaryCard = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = SwStyle.rounded(
                activity,
                SwStyle.color(activity, R.color.tok_surface_2),
                SwStyle.RADIUS_CONTROL_DP,
                stroke = SwStyle.color(activity, R.color.tok_line)
            )
            val pad = SwStyle.dp(activity, 12f)
            setPadding(pad, pad, pad, pad)
        }
        summaryCard.addView(
            SwStyle.text(activity, 16f, SwStyle.color(activity, R.color.tok_text), bold = true).apply {
                text = doc.name
                typeface = SwType.editorial(activity, SwType.BOLD)
            }
        )
        val pagesText = activity.resources.getQuantityString(R.plurals.pages, doc.pageCount, doc.pageCount)
        summaryCard.addView(
            SwStyle.text(activity, 13f, SwStyle.color(activity, R.color.tok_text_2)).apply {
                text = "$pagesText · ${SizeUnits.format(sizeBytes)}"
            },
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = SwStyle.dp(activity, 2f) }
        )
        body.addView(summaryCard)

        // Verified redaction check row
        if (isRedacted) {
            body.addView(
                checkRow(
                    activity,
                    R.drawable.ic_sym_check_circle_filled,
                    R.color.tok_ok,
                    R.color.tok_ok_soft,
                    activity.getString(R.string.cybium_send_check_redacted_ok)
                ),
                gapParams(activity, 10f)
            )
        }

        // Safe-Share Firewall warning when sharing an original that already has a redacted copy
        if (redactedSibling != null) {
            val warnCard = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                background = SwStyle.rounded(
                    activity,
                    SwStyle.color(activity, R.color.tok_danger_soft),
                    SwStyle.RADIUS_CONTROL_DP,
                    stroke = SwStyle.color(activity, R.color.tok_danger)
                )
                val pad = SwStyle.dp(activity, 12f)
                setPadding(pad, pad, pad, pad)
            }
            warnCard.addView(
                SwStyle.text(activity, 14f, SwStyle.color(activity, R.color.tok_danger), bold = true).apply {
                    text = activity.getString(R.string.cybium_send_check_firewall_title)
                }
            )
            warnCard.addView(
                SwStyle.text(activity, 13f, SwStyle.color(activity, R.color.tok_text)).apply {
                    text = activity.getString(
                        R.string.cybium_send_check_firewall_body, redactedSibling.name
                    )
                    setLineSpacing(0f, 1.15f)
                },
                gapParams(activity, 4f)
            )
            body.addView(warnCard, gapParams(activity, 10f))
        }

        // Portal size notice (> 200 KB)
        if (sizeBytes > PORTAL_WARN_BYTES && onCompressFirst != null) {
            val sizeCard = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = SwStyle.rounded(
                    activity,
                    SwStyle.color(activity, R.color.tok_warn_soft),
                    SwStyle.RADIUS_CONTROL_DP
                )
                val pad = SwStyle.dp(activity, 12f)
                setPadding(pad, pad, pad, pad)
            }
            sizeCard.addView(
                SwStyle.text(activity, 12.5f, SwStyle.color(activity, R.color.tok_warn), bold = true).apply {
                    text = activity.getString(
                        R.string.cybium_send_check_size_warn, SizeUnits.format(sizeBytes)
                    )
                },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            )
            body.addView(sizeCard, gapParams(activity, 10f))
        }

        // Metadata strip switch (default ON)
        val metaRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = SwStyle.dp(activity, 48f)
        }
        val metaText = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        metaText.addView(
            SwStyle.text(activity, 14f, SwStyle.color(activity, R.color.tok_text), bold = true).apply {
                text = activity.getString(R.string.cybium_send_check_metadata_toggle)
            }
        )
        metaText.addView(
            SwStyle.text(activity, 12f, SwStyle.color(activity, R.color.tok_text_2)).apply {
                text = activity.getString(R.string.cybium_send_check_metadata_sub)
            }
        )
        metaRow.addView(metaText, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val metaSwitch = SwitchCompat(activity).apply {
            isChecked = true
            minimumWidth = SwStyle.dp(activity, 48f)
            minimumHeight = SwStyle.dp(activity, 48f)
        }
        metaRow.addView(metaSwitch)
        body.addView(metaRow, gapParams(activity, 12f))

        fun dispatchAuthorized(target: ScanDocument) {
            if (!ExportAuthorization.guard(activity, target, ExportAuthorization.Route.SHARE)) return
            onProceedShare(target)
        }

        val builder = SwSheet.builder(activity)
            .setTitle(R.string.cybium_send_check_title)
            .setContent(body)

        if (redactedSibling != null) {
            builder.setPrimary(R.string.cybium_send_check_share_redacted) {
                dispatchAuthorized(redactedSibling)
            }
            builder.setSecondary(R.string.cybium_send_check_share_original_anyway) {
                dispatchAuthorized(doc)
            }
        } else {
            val ctaRes = if (isRedacted) R.string.cybium_send_check_share_safe_cta
            else R.string.cybium_send_check_share_cta
            builder.setPrimary(ctaRes) {
                dispatchAuthorized(doc)
            }
            if (sizeBytes > PORTAL_WARN_BYTES && onCompressFirst != null) {
                builder.setSecondary(R.string.cybium_send_check_compress_action) {
                    onCompressFirst(doc)
                }
            } else {
                builder.setSecondary(R.string.sheet_cancel)
            }
        }
        builder.build().show()
    }

    private fun checkRow(
        activity: AppCompatActivity,
        iconRes: Int,
        inkRes: Int,
        fillRes: Int,
        text: String
    ): View = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = SwStyle.rounded(
            activity, SwStyle.color(activity, fillRes), SwStyle.RADIUS_CONTROL_DP
        )
        val pad = SwStyle.dp(activity, 10f)
        setPadding(pad, pad, pad, pad)
        addView(
            ImageView(activity).apply {
                setImageResource(iconRes)
                imageTintList = ColorStateList.valueOf(SwStyle.color(activity, inkRes))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            },
            LinearLayout.LayoutParams(SwStyle.dp(activity, 20f), SwStyle.dp(activity, 20f)).apply {
                marginEnd = SwStyle.dp(activity, 8f)
            }
        )
        addView(
            SwStyle.text(activity, 13f, SwStyle.color(activity, inkRes), bold = true).apply {
                this.text = text
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
    }

    private fun gapParams(activity: AppCompatActivity, topDp: Float) =
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = SwStyle.dp(activity, topDp) }
}
