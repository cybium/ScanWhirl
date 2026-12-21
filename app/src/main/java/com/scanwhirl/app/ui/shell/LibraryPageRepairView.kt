package com.scanwhirl.app.ui.shell

import android.content.Context
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.text.BidiFormatter
import com.scanwhirl.app.R
import com.scanwhirl.app.model.ScanDocument
import com.scanwhirl.app.store.PageRepairStatus
import com.scanwhirl.app.ui.kit.SwStyle

/** One ordinary Library action; it does not show a page thumbnail or hold a pending scan. */
internal class LibraryPageRepairView(
    context: Context,
    onContinue: (PageRepairStatus) -> Unit
) : LinearLayout(context) {
    private val nameLabel: TextView
    private val pageLabel: TextView
    private var offered: PageRepairStatus? = null
    private val action = context.getString(R.string.proofline_continue_page_repair)

    init {
        id = R.id.prooflineContinuePageRepair
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        val inset = SwStyle.dp(context, 12f)
        val outer = SwStyle.dp(context, 16f)
        val vertical = SwStyle.dp(context, 7f)
        setPadding(inset, vertical, inset, vertical)
        minimumHeight = SwStyle.dp(context, 60f)
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            setMargins(outer, SwStyle.dp(context, 8f), outer, SwStyle.dp(context, 2f))
        }
        background = SwStyle.rounded(
            context, OverhaulShellChrome.accentWash(context, R.color.tok_surface, .075f), 10f,
            stroke = SwStyle.color(context, R.color.tok_accent_line)
        )
        foreground = SwStyle.pressRipple(context, 10f)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        isFocusable = true
        isClickable = true
        isSaveEnabled = false
        SwStyle.asButton(this)
        setOnClickListener { if (visibility == View.VISIBLE) offered?.let(onContinue) }

        val icon = ImageView(context).apply {
            setImageResource(R.drawable.ic_proofline_replace)
            imageTintList = OverhaulShellChrome.iconTint(context)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val size = SwStyle.dp(context, 23f)
        addView(icon, LayoutParams(size, size))

        val words = LinearLayout(context).apply {
            orientation = VERTICAL
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        addView(words, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = inset })
        words.addView(SwStyle.text(context, 15f, SwStyle.color(context, R.color.tok_text), bold = true).apply {
            text = action
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        val detail = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        words.addView(detail, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        nameLabel = SwStyle.text(context, 13f, SwStyle.color(context, R.color.tok_text_2)).apply {
            id = R.id.prooflinePageRepairName
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            textDirection = View.TEXT_DIRECTION_FIRST_STRONG
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        detail.addView(nameLabel, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        pageLabel = SwStyle.text(context, 13f, SwStyle.color(context, R.color.tok_text), bold = true).apply {
            id = R.id.prooflinePageRepairPosition
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        detail.addView(pageLabel, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            marginStart = SwStyle.dp(context, 10f)
        })
        bind(null)
    }

    fun bind(status: PageRepairStatus?) {
        if (offered == status && (visibility == View.VISIBLE) == (status != null)) return
        offered = status
        if (status == null) {
            nameLabel.text = null
            pageLabel.text = null
            contentDescription = null
            visibility = View.GONE
            return
        }
        val name = boundedName(status.name)
        val page = context.getString(R.string.proofline_page_repair_position, status.index + 1)
        nameLabel.text = name
        pageLabel.text = page
        contentDescription = context.getString(
            R.string.proofline_continue_page_repair_description, action, BidiFormatter.getInstance().unicodeWrap(name), page
        )
        visibility = View.VISIBLE
    }

    companion object {
        /** Secondary UI safety; the repository owns the actual file and signature checks. */
        fun matchesDocument(status: PageRepairStatus, doc: ScanDocument): Boolean =
            doc.id == status.docId && doc.name == status.name &&
                !doc.isLocked && !doc.isVaulted && status.index in 0 until doc.pageCount
    }

    private fun boundedName(raw: String): String {
        val name = raw.replace('\n', ' ').replace('\r', ' ')
        return if (name.codePointCount(0, name.length) <= 100) name
        else name.substring(0, name.offsetByCodePoints(0, 100)) + "…"
    }
}