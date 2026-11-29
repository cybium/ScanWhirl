package com.scanwhirl.app.ui.kit

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import com.scanwhirl.app.R

/**
 * The kit chip.
 *
 * Two behaviours share one class:
 *  - [bind] is the original action chip (a 48dp target painted 38dp tall, glass fill, cyan
 *    hairline, 18dp glyph). Existing callers keep their button semantics.
 *  - [bindChoice] / [setChecked] is C5's explicit checkable choice: 14sp/600 label,
 *    12dp radius, a real check marker before the label, `tok_accent_soft` + `tok_accent`
 *    1dp stroke when ON, `tok_surface` + `tok_boundary` when OFF, and CheckBox semantics
 *    to TalkBack. The ON state never relies on a faint fill or a cyan label alone.
 */
class SwChip(context: Context) : LinearLayout(context) {

    val iconView: ImageView
    val labelView: TextView
    private val checkView: ImageView
    private var choice = false
    private var checked = false

    init {
        id = R.id.swChip
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        isClickable = true
        isFocusable = true
        background = actionFace()
        val padH = SwStyle.dp(context, 10f)
        setPadding(padH, 0, padH, 0)
        minimumHeight = SwStyle.dp(context, 48f)
        // V2R R1 state/focus audit: the chip is a named action, so it speaks as a Button.
        SwStyle.asButton(this)
        SwMotion.press(this)

        checkView = ImageView(context).apply {
            id = R.id.swChipCheck
            setImageResource(R.drawable.ic_sw_check)
            imageTintList = ColorStateList.valueOf(
                SwStyle.color(context, R.color.tok_accent)
            )
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            visibility = View.GONE
        }
        addView(
            checkView,
            LayoutParams(SwStyle.dp(context, 18f), SwStyle.dp(context, 18f)).apply {
                marginEnd = SwStyle.dp(context, 8f)
            }
        )

        iconView = ImageView(context).apply {
            id = R.id.swChipIcon
            imageTintList = ColorStateList.valueOf(SwStyle.color(context, R.color.cyan_primary))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        addView(
            iconView,
            LayoutParams(SwStyle.dp(context, 16f), SwStyle.dp(context, 16f))
                .apply { marginEnd = SwStyle.dp(context, 6f) }
        )

        // L1-04: 12sp is the readable floor. The OCR chip row now wraps whole chips so a
        // label never has to split a word (OcrLabelFitTest, no mid-word break / no clipping).
        labelView = SwStyle.text(
            context, 12f, SwStyle.color(context, R.color.text_hologram_hi), bold = true
        ).apply {
            id = R.id.swChipLabel
            maxLines = 1
            isSingleLine = true
            includeFontPadding = false
            // W5a-2 (V017/V072): a clipped word gets an ellipsis, never a mid-word cut.
            ellipsize = android.text.TextUtils.TruncateAt.END
            // L1-04: when a host relaxes this to two lines, wrap only at whole words.
            hyphenationFrequency = android.text.Layout.HYPHENATION_FREQUENCY_NONE
            //noinspection WrongConstant
            breakStrategy = android.text.Layout.BREAK_STRATEGY_SIMPLE
        }
        addView(labelView, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
    }

    fun bind(iconRes: Int?, label: CharSequence): SwChip = apply {
        choice = false
        checked = false
        checkView.visibility = View.GONE
        val padH = SwStyle.dp(context, 10f)
        setPadding(padH, 0, padH, 0)
        background = actionFace()
        setTextSizeForAction()
        setTextColor(SwStyle.color(context, R.color.text_hologram_hi))
        if (iconRes != null) {
            iconView.setImageResource(iconRes)
            iconView.visibility = View.VISIBLE
        } else {
            iconView.visibility = View.GONE
        }
        labelView.text = label
        contentDescription = label
        isSelected = false
        ViewCompat.setAccessibilityDelegate(this, null)
        SwStyle.asButton(this)
    }

    /**
     * A checkable choice (filter, size cap, a short peer choice). The host owns the value and
     * calls [setChecked]; the chip stays a 48dp target and keeps its label position.
     */
    fun bindChoice(
        iconRes: Int?,
        label: CharSequence,
        checked: Boolean = false
    ): SwChip = apply {
        choice = true
        val padH = SwStyle.dp(context, 12f)
        val padV = SwStyle.dp(context, 8f)
        setPadding(padH, padV, padH, padV)
        minimumHeight = SwStyle.dp(context, 48f)
        labelView.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, SwType.LABEL_SP)
        labelView.includeFontPadding = com.scanwhirl.app.util.AppLanguage.showingHindi(context)
        labelView.isSingleLine = false
        labelView.maxLines = 1
        checkView.visibility = View.VISIBLE
        if (iconRes != null) {
            iconView.setImageResource(iconRes)
            iconView.visibility = View.VISIBLE
        } else {
            iconView.visibility = View.GONE
        }
        labelView.text = label
        setChecked(checked)
    }

    fun setChecked(value: Boolean): SwChip = apply {
        checked = value
        if (!choice) return@apply
        isSelected = value
        labelView.typeface = SwType.of(context, if (value) SwType.BOLD else SwType.SEMIBOLD)
        labelView.setTextColor(SwStyle.color(context, R.color.tok_text))
        checkView.visibility = if (value) View.VISIBLE else View.INVISIBLE
        background = choiceFace(value)
        contentDescription = context.getString(
            if (value) R.string.kit_a11y_checked else R.string.kit_a11y_not_checked,
            labelView.text
        )
        ViewCompat.setAccessibilityDelegate(this, object : AccessibilityDelegateCompat() {
            override fun onInitializeAccessibilityNodeInfo(
                host: View,
                info: AccessibilityNodeInfoCompat
            ) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = android.widget.CheckBox::class.java.name
                info.isCheckable = true
                info.isChecked = value
            }
        })
    }

    val isChecked: Boolean get() = checked

    private fun actionFace(): android.graphics.drawable.Drawable {
        val face = SwStyle.rounded(
            context,
            SwStyle.color(context, R.color.glass_surface_raised),
            radiusDp = 12f,
            stroke = SwStyle.color(context, R.color.sw_cyan_hair)
        )
        // KT1: the touch target is 48dp, but the painted face keeps its 38dp look.
        val inset = (SwStyle.dp(context, 48f) - SwStyle.dp(context, 38f)) / 2
        return android.graphics.drawable.InsetDrawable(face, 0, inset, 0, inset)
    }

    private fun choiceFace(on: Boolean): RippleDrawable {
        val fill = SwStyle.color(
            context,
            if (on) R.color.tok_accent_soft else R.color.tok_surface
        )
        val stroke = SwStyle.color(
            context,
            if (on) R.color.tok_accent else R.color.tok_boundary
        )
        val content = SwStyle.rounded(context, fill, 12f, stroke = stroke)
        val press = ColorStateList.valueOf(
            androidx.core.graphics.ColorUtils.setAlphaComponent(
                SwStyle.color(context, R.color.tok_on_accent), 30
            )
        )
        return RippleDrawable(press, content, SwStyle.rounded(context, Color.WHITE, 12f))
    }

    private fun setTextSizeForAction() {
        labelView.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12f)
        labelView.includeFontPadding = false
    }

    private fun setTextColor(colour: Int) {
        labelView.setTextColor(colour)
    }

    /**
     * v2 UI: 74_motion — "Copied" morph: the chip turns into a check for 1.2 s,
     * then back. No animation (and no flicker) when animations are off.
     */
    fun flashDone(textRes: Int) {
        if (labelView.text == context.getString(textRes)) return
        val oldIcon = iconView.drawable
        val oldText = labelView.text
        iconView.setImageResource(R.drawable.ic_sym_check_circle_filled)
        labelView.text = context.getString(textRes)
        val delay = SwMotion.duration(context, 1200L).coerceAtLeast(1L)
        postDelayed({
            iconView.setImageDrawable(oldIcon)
            labelView.text = oldText
        }, delay)
    }

    /** Adds the small gold PRO pill after the label. */
    fun withProTag(): SwChip = apply {
        // V2R R1: the pill was 8sp — below every readable floor. The chip keeps its 48dp
        // target; the pill grows with the system font instead of a fixed small size.
        val pill = SwStyle.text(context, 12f, SwStyle.color(context, R.color.gold_pro_primary), bold = true)
            .apply {
                text = context.getString(R.string.badge_pro)
                isSingleLine = true
                maxLines = 1
                gravity = Gravity.CENTER
                background = SwStyle.pill(
                    context,
                    SwStyle.color(context, R.color.gold_pro_primary),
                    SwStyle.color(context, R.color.gold_pro_glow),
                    SwStyle.color(context, R.color.gold_tile_border)
                )
                setPadding(
                    SwStyle.dp(context, 4f), SwStyle.dp(context, 1f),
                    SwStyle.dp(context, 4f), SwStyle.dp(context, 1f)
                )
            }
        addView(
            pill,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
                .apply { marginStart = SwStyle.dp(context, 6f) }
        )
    }

    /** Unavailable chips are visibly greyed (38%), matching the tiles. */
    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        alpha = if (enabled) 1f else 0.38f
    }
}
