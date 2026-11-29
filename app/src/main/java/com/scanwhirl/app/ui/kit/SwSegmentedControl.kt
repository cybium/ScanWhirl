package com.scanwhirl.app.ui.kit

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.RippleDrawable
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import com.scanwhirl.app.R

/**
 * C5 — one required selection with retained per-mode values.
 *
 * A single `tok_surface_2` track at 12dp radius; each segment is a 48dp-minimum button with
 * 12dp/8dp inside padding, a 14sp/600 label and one internal boundary. The selected segment is
 * unmistakably ON: `tok_accent_soft` on the track, a 1dp `tok_accent` stroke, a visible check and
 * `tok_text` 700 ink, with real radio semantics. Two peer modes never become two disconnected
 * outlined pills. When the measured localized labels cannot share the width, the peer pair joins
 * vertically at full width, preserving the same state and the same order.
 */
class SwSegmentedControl @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : LinearLayout(context, attrs) {

    data class Segment(
        val id: String,
        val label: CharSequence,
        val enabled: Boolean = true
    )

    private var segments: List<Segment> = emptyList()
    private var buttons = LinkedHashMap<String, SegmentButton>()
    private var dividers = mutableListOf<View>()
    private var selected: String? = null
    private var vertical = false

    /** The host owns the value; this fires only for a real change. */
    var onSelect: ((String) -> Unit)? = null

    init {
        id = R.id.swSegmented
        orientation = HORIZONTAL
        background = SwStyle.rounded(
            context,
            SwStyle.color(context, R.color.tok_surface_2),
            SwStyle.RADIUS_CONTROL_DP,
            stroke = SwStyle.color(context, R.color.tok_line)
        )
        setPadding(
            SwStyle.dp(context, 2f), SwStyle.dp(context, 2f),
            SwStyle.dp(context, 2f), SwStyle.dp(context, 2f)
        )
        gravity = Gravity.CENTER_VERTICAL
    }

    fun setSegments(
        segments: List<Segment>,
        selectedId: String?,
        onSelect: ((String) -> Unit)? = this.onSelect
    ): SwSegmentedControl = apply {
        this.segments = segments
        this.onSelect = onSelect
        this.selected = selectedId
        removeAllViews()
        buttons.clear()
        dividers.clear()
        segments.forEachIndexed { index, segment ->
            val button = SegmentButton(context, segment.label)
            button.tag = segment.id
            button.isEnabled = segment.enabled
            button.setOnClickListener {
                if (!segment.enabled) return@setOnClickListener
                if (selected != segment.id) {
                    selected = segment.id
                    renderSelection()
                    onSelect?.invoke(segment.id)
                }
            }
            buttons[segment.id] = button
            addView(button, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            if (index < segments.lastIndex) {
                val divider = View(context).apply {
                    setBackgroundColor(SwStyle.color(context, R.color.tok_line))
                }
                dividers += divider
                addView(divider, dividerParams(vertical = false))
            }
        }
        renderSelection()
        requestLayout()
    }

    fun setSelected(id: String) {
        if (selected == id) return
        selected = id
        renderSelection()
    }

    val selectedId: String? get() = selected

    private fun dividerParams(vertical: Boolean): LayoutParams = if (vertical) {
        LayoutParams(LayoutParams.MATCH_PARENT, SwStyle.dp(context, 1f).coerceAtLeast(1))
    } else {
        LayoutParams(SwStyle.dp(context, 1f).coerceAtLeast(1), LayoutParams.MATCH_PARENT)
    }

    private fun renderSelection() {
        segments.forEach { segment ->
            buttons[segment.id]?.setOn(
                on = selected == segment.id,
                enabled = segment.enabled
            )
        }
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val available = (MeasureSpec.getSize(widthSpec) - paddingLeft - paddingRight)
            .coerceAtLeast(1)
        if (segments.size > 1) {
            // Would every measured label share the track? If not, join the peer pair vertically.
            var needed = paddingLeft + paddingRight
            segments.forEach { segment ->
                needed += buttons[segment.id]?.naturalWidth() ?: 0
            }
            needed += (segments.size - 1) * SwStyle.dp(context, 1f)
            val shouldStack = needed > available && available > 0
            if (shouldStack != vertical) {
                vertical = shouldStack
                orientation = if (vertical) VERTICAL else HORIZONTAL
                for (i in 0 until childCount) {
                    val child = getChildAt(i)
                    val divider = child in dividers
                    child.layoutParams = if (divider) {
                        dividerParams(vertical)
                    } else if (vertical) {
                        LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
                    } else {
                        LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
                    }
                }
            }
        }
        super.onMeasure(widthSpec, heightSpec)
    }

    /** One button inside the track. */
    private class SegmentButton(context: Context, label: CharSequence) : LinearLayout(context) {
        private val check: ImageView
        private val labelView: TextView
        private var on = false

        init {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER
            minimumHeight = SwStyle.dp(context, 48f)
            val padH = SwStyle.dp(context, 12f)
            val padV = SwStyle.dp(context, 8f)
            setPadding(padH, padV, padH, padV)
            isClickable = true
            isFocusable = true

            check = ImageView(context).apply {
                setImageResource(R.drawable.ic_sw_check)
                imageTintList = ColorStateList.valueOf(
                    SwStyle.color(context, R.color.tok_accent)
                )
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                visibility = View.INVISIBLE
            }
            addView(
                check,
                LayoutParams(SwStyle.dp(context, 18f), SwStyle.dp(context, 18f)).apply {
                    marginEnd = SwStyle.dp(context, 8f)
                }
            )
            labelView = SwStyle.text(
                context, SwType.LABEL_SP, SwStyle.color(context, R.color.tok_text_2), bold = true
            ).apply {
                text = label
                maxLines = 2
                ellipsize = null
                hyphenationFrequency = android.text.Layout.HYPHENATION_FREQUENCY_NONE
                breakStrategy = android.graphics.text.LineBreaker.BREAK_STRATEGY_SIMPLE
                gravity = Gravity.CENTER
            }
            addView(labelView, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
            setOnFocusChangeListener { _, hasFocus ->
                foreground = if (hasFocus) SwStyle.focusOutline(context, 10f) else null
            }
            SwMotion.press(this)
        }

        fun setOn(on: Boolean, enabled: Boolean) {
            this.on = on
            isSelected = on
            isEnabled = enabled
            labelView.typeface = SwType.of(context, if (on) SwType.BOLD else SwType.SEMIBOLD)
            labelView.setTextColor(
                SwStyle.color(
                    context,
                    when {
                        !enabled -> R.color.tok_text_2
                        on -> R.color.tok_text
                        else -> R.color.tok_text_2
                    }
                )
            )
            check.visibility = if (on) View.VISIBLE else View.INVISIBLE
            val fill = when {
                on && enabled -> SwStyle.color(context, R.color.tok_accent_soft)
                else -> Color.TRANSPARENT
            }
            val stroke = when {
                on && enabled -> SwStyle.color(context, R.color.tok_accent)
                else -> Color.TRANSPARENT
            }
            val content = SwStyle.rounded(context, fill, 10f, stroke = stroke)
            val press = ColorStateList.valueOf(
                androidx.core.graphics.ColorUtils.setAlphaComponent(
                    SwStyle.color(context, R.color.tok_on_accent), 30
                )
            )
            background = RippleDrawable(
                press, content, SwStyle.rounded(context, Color.WHITE, 10f)
            )
            alpha = if (enabled) 1f else 0.6f
            contentDescription = context.getString(
                if (on) R.string.kit_a11y_checked else R.string.kit_a11y_not_checked,
                labelView.text
            )
            ViewCompat.setAccessibilityDelegate(this, object : AccessibilityDelegateCompat() {
                override fun onInitializeAccessibilityNodeInfo(
                    host: View,
                    info: AccessibilityNodeInfoCompat
                ) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.className = android.widget.RadioButton::class.java.name
                    info.isCheckable = true
                    info.isChecked = on
                }
            })
        }

        fun naturalWidth(): Int {
            val unlimited = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            measure(
                MeasureSpec.makeMeasureSpec(
                    resources.displayMetrics.widthPixels, MeasureSpec.AT_MOST
                ),
                unlimited
            )
            return measuredWidth
        }
    }
}
