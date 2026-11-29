package com.scanwhirl.app.ui.kit

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import com.scanwhirl.app.R

/** One command in a shared action/More sheet. */
data class SwSheetCommand(
    val id: String,
    val label: CharSequence,
    val iconRes: Int? = null,
    val destructive: Boolean = false,
    val enabled: Boolean = true,
    /** null = a plain command; true/false = a one-of radio choice. */
    val checked: Boolean? = null
)

/** A contextual group of commands: optional 14sp/500 label, rows, then one separator. */
data class SwSheetCommandGroup(
    val title: CharSequence?,
    val commands: List<SwSheetCommand>
)

/**
 * C4 — one full-width command row in the shared sheet.
 *
 * 56dp minimum, 12dp horizontal / 8dp vertical padding, a 24dp icon then 12dp to a 16sp/600
 * label, and one trailing affordance at most. Commands are never outlined pills. A checked
 * command is a real radio with `tok_accent_soft` on the row and an accent marker; a destructive
 * command uses `tok_danger` text and icon and is separated by its group.
 */
class SwSheetActionRow @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : LinearLayout(context, attrs) {

    enum class Trailing { NONE, CHEVRON, RADIO, CHECK }

    val iconView: ImageView
    val labelView: TextView
    val trailingView: ImageView
    private var destructive = false
    private var checked = false
    private var trailing = Trailing.CHEVRON

    init {
        id = R.id.swSheetCommandRow
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        isClickable = true
        isFocusable = true
        minimumHeight = SwStyle.dp(context, 56f)
        setPadding(
            SwStyle.dp(context, 12f), SwStyle.dp(context, 8f),
            SwStyle.dp(context, 12f), SwStyle.dp(context, 8f)
        )
        background = SwStyle.selectableRow(context)

        iconView = ImageView(context).apply {
            id = R.id.swSheetCommandIcon
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        addView(
            iconView,
            LayoutParams(SwStyle.dp(context, 24f), SwStyle.dp(context, 24f)).apply {
                marginEnd = SwStyle.dp(context, 12f)
            }
        )

        labelView = SwStyle.text(
            context, SwType.BODY_SP, SwStyle.color(context, R.color.tok_text), bold = true
        ).apply {
            id = R.id.swSheetCommandLabel
            maxLines = 3
            ellipsize = null
            hyphenationFrequency = android.text.Layout.HYPHENATION_FREQUENCY_NONE
            breakStrategy = android.graphics.text.LineBreaker.BREAK_STRATEGY_SIMPLE
        }
        addView(labelView, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))

        trailingView = ImageView(context).apply {
            id = R.id.swSheetCommandTrailing
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        addView(
            trailingView,
            LayoutParams(SwStyle.dp(context, 24f), SwStyle.dp(context, 24f)).apply {
                marginStart = SwStyle.dp(context, 12f)
            }
        )
        SwMotion.press(this)
    }

    fun bind(
        command: SwSheetCommand,
        trailing: Trailing = if (command.checked != null) Trailing.RADIO else Trailing.CHEVRON
    ): SwSheetActionRow = apply {
        tag = command.id
        destructive = command.destructive
        checked = command.checked == true
        this.trailing = trailing
        labelView.text = command.label
        if (command.iconRes != null) {
            iconView.setImageResource(command.iconRes)
            iconView.visibility = View.VISIBLE
        } else {
            iconView.visibility = View.GONE
        }
        isEnabled = command.enabled
        isClickable = command.enabled
        paint()
        if (command.checked != null) {
            ViewCompat.setAccessibilityDelegate(this, object : androidx.core.view.AccessibilityDelegateCompat() {
                override fun onInitializeAccessibilityNodeInfo(
                    host: View,
                    info: AccessibilityNodeInfoCompat
                ) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.className = android.widget.RadioButton::class.java.name
                    info.isCheckable = true
                    info.isChecked = checked
                }
            })
        }
    }

    fun setChecked(value: Boolean): SwSheetActionRow = apply {
        checked = value
        paint()
    }

    val isChecked: Boolean get() = checked

    private fun paint() {
        val textColour = when {
            !isEnabled -> R.color.tok_text_2
            destructive -> R.color.tok_danger
            else -> R.color.tok_text
        }
        labelView.setTextColor(SwStyle.color(context, textColour))
        labelView.typeface = SwType.of(context, if (checked) SwType.BOLD else SwType.SEMIBOLD)
        if (iconView.visibility == View.VISIBLE) {
            iconView.imageTintList = ColorStateList.valueOf(SwStyle.color(context, textColour))
        }
        background = SwStyle.selectableRow(context, selected = checked && isEnabled)
        alpha = 1f
        val marker = when (trailing) {
            Trailing.RADIO -> if (checked) R.drawable.ic_sw_radio_on else R.drawable.ic_sw_radio_off
            Trailing.CHECK -> if (checked) R.drawable.ic_sw_checkbox_on else R.drawable.ic_sw_checkbox_off
            Trailing.CHEVRON -> R.drawable.ic_sym_chevron_right
            Trailing.NONE -> 0
        }
        if (marker == 0) {
            trailingView.visibility = View.GONE
            return
        }
        trailingView.visibility = View.VISIBLE
        trailingView.setImageResource(marker)
        val tint = when {
            trailing == Trailing.CHEVRON -> R.color.tok_chevron
            checked -> R.color.tok_accent
            else -> R.color.tok_boundary
        }
        trailingView.imageTintList = ColorStateList.valueOf(SwStyle.color(context, tint))
    }

    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        isClickable = enabled
        paint()
    }

    /** A quiet group caption above a run of commands. */
    class GroupLabel(context: Context, text: CharSequence) : androidx.appcompat.widget.AppCompatTextView(context) {
        init {
            id = R.id.swSheetCommandGroup
            this.text = text
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, SwType.LABEL_SP)
            typeface = SwType.medium(context)
            setTextColor(SwStyle.color(context, R.color.tok_text_2))
            gravity = Gravity.START
            includeFontPadding = com.scanwhirl.app.util.AppLanguage.showingHindi(context)
            setPadding(SwStyle.dp(context, 12f), 0, SwStyle.dp(context, 12f), SwStyle.dp(context, 4f))
        }
    }

    /** A 1dp inset separator that belongs between groups, never between sibling rows. */
    class GroupSeparator(context: Context) : FrameLayout(context) {
        init {
            addView(View(context).apply {
                setBackgroundColor(SwStyle.color(context, R.color.tok_line))
            }, LayoutParams(LayoutParams.MATCH_PARENT, SwStyle.dp(context, 1f).coerceAtLeast(1)).apply {
                leftMargin = SwStyle.dp(context, 12f)
                rightMargin = SwStyle.dp(context, 12f)
            })
        }
    }
}
