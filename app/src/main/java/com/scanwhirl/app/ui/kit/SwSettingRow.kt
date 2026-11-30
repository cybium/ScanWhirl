package com.scanwhirl.app.ui.kit

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.widget.SwitchCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import com.scanwhirl.app.R

/**
 * C7 — the one list/settings row.
 *
 * Icon, text column and one trailing affordance are placed from the same 16dp padding and the
 * same 12dp gap, so they keep their x positions at 320dp and font 2.0. Minimum 56dp for a title
 * row and 64dp with a subtitle; 16sp/600 title, 14sp/400 subtitle, 4dp between. A row is never a
 * giant chip: the group card supplies the 16dp radius, the row supplies a 12dp state layer.
 *
 * [Trailing.SWITCH] exposes ONE named toggle on the row (the switch itself is decorative to
 * TalkBack), so a Settings row never becomes two nested stops. At font 2.0 the switch moves to a
 * second line, right-aligned, instead of squeezing the label into a mid-word break.
 * [Trailing.RADIO]/[Trailing.CHECK] carry a real checked state, not colour alone. A plain command
 * row keeps a functional chevron in `tok_chevron`, or no affordance when nothing follows.
 */
class SwSettingRow(context: Context) : LinearLayout(context) {

    enum class Trailing { NONE, CHEVRON, RADIO, CHECK, SWITCH, VALUE }

    val iconView: ImageView
    val titleView: TextView
    val subtitleView: TextView
    val chevronView: ImageView
    val valueView: TextView
    val switchView: SwitchCompat
    private val mainRow: LinearLayout

    var trailing: Trailing = Trailing.CHEVRON
        private set
    var isChecked: Boolean = false
        private set
    var onSwitchChanged: ((Boolean) -> Unit)? = null
    private var binding = false

    init {
        id = R.id.swRow
        orientation = VERTICAL
        isClickable = true
        isFocusable = true
        minimumHeight = SwStyle.dp(context, SwStyle.TOUCH_MIN_DP)
        val pad = SwStyle.dp(context, 16f)
        setPadding(pad, SwStyle.dp(context, 8f), pad, SwStyle.dp(context, 8f))
        background = SwStyle.selectableRow(context)
        setOnFocusChangeListener { _, hasFocus ->
            foreground = if (hasFocus) SwStyle.focusOutline(context) else null
        }

        mainRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        addView(mainRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        iconView = ImageView(context).apply {
            id = R.id.swRowIcon
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            imageTintList = ColorStateList.valueOf(SwStyle.color(context, R.color.tok_accent))
        }
        mainRow.addView(
            iconView,
            LayoutParams(SwStyle.dp(context, 24f), SwStyle.dp(context, 24f)).apply {
                marginEnd = SwStyle.dp(context, 12f)
            }
        )

        val texts = LinearLayout(context).apply { orientation = VERTICAL }
        titleView = SwStyle.twoLineLabel(
            context, SwType.BODY_SP, SwStyle.color(context, R.color.tok_text), maxLines = 3
        ).apply {
            id = R.id.swRowTitle
            typeface = SwType.of(context, SwType.SEMIBOLD)
        }
        subtitleView = SwStyle.twoLineLabel(
            context, SwType.LABEL_SP, SwStyle.color(context, R.color.tok_text_2), maxLines = 3
        ).apply { id = R.id.swRowSubtitle }
        texts.addView(
            titleView,
            LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )
        texts.addView(
            subtitleView,
            LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = SwStyle.dp(context, 4f) }
        )
        mainRow.addView(texts, LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        valueView = SwStyle.text(
            context, SwType.LABEL_SP, SwStyle.color(context, R.color.tok_text_2)
        ).apply {
            id = R.id.swRowValue
            gravity = Gravity.END
            maxLines = 2
            ellipsize = null
            visibility = GONE
        }
        mainRow.addView(
            valueView,
            LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { marginStart = SwStyle.dp(context, 12f) }
        )

        chevronView = ImageView(context).apply {
            id = R.id.swRowTrailing
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            setImageResource(R.drawable.ic_sym_chevron_right)
            imageTintList = ColorStateList.valueOf(SwStyle.color(context, R.color.tok_chevron))
            visibility = GONE
        }
        mainRow.addView(
            chevronView,
            LayoutParams(SwStyle.dp(context, 24f), SwStyle.dp(context, 24f)).apply {
                marginStart = SwStyle.dp(context, 12f)
            }
        )

        switchView = SwCompactSwitch(context).apply {
            id = R.id.swRowSwitch
            isClickable = false
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            visibility = GONE
            // One named toggle lives on the row, never on a nested duplicate stop.
            setOnCheckedChangeListener { _, checked ->
                if (!binding && trailing == Trailing.SWITCH) onSwitchChanged?.invoke(checked)
            }
        }
        addView(switchView, LayoutParams(
            SwStyle.dp(context, 48f), SwStyle.dp(context, 48f)
        ).apply { gravity = Gravity.END })

        setOnClickListener {
            if (trailing == Trailing.SWITCH) {
                switchView.isChecked = !switchView.isChecked
            }
        }
    }

    /** The original three-argument call site: a quiet destination row. */
    fun bind(iconRes: Int, title: CharSequence, subtitle: CharSequence? = null): SwSettingRow =
        bind(
            iconRes = iconRes,
            title = title,
            subtitle = subtitle,
            trailing = Trailing.CHEVRON
        )

    fun bind(
        iconRes: Int?,
        title: CharSequence,
        subtitle: CharSequence? = null,
        trailing: Trailing = Trailing.CHEVRON,
        checked: Boolean = false,
        value: CharSequence? = null,
        destructive: Boolean = false,
        enabled: Boolean = true
    ): SwSettingRow = apply {
        this.trailing = trailing
        if (iconRes == null) {
            iconView.visibility = GONE
        } else {
            iconView.setImageResource(iconRes)
            iconView.visibility = VISIBLE
        }
        titleView.text = title
        subtitleView.text = subtitle?.toString().orEmpty()
        subtitleView.visibility = if (subtitle.isNullOrBlank()) GONE else VISIBLE
        minimumHeight = SwStyle.dp(context, if (subtitle.isNullOrBlank()) 56f else 64f)
        mainRow.minimumHeight = minimumHeight
        isChecked = checked
        isEnabled = enabled
        isClickable = enabled
        valueView.text = value?.toString().orEmpty()
        valueView.visibility = if (trailing == Trailing.VALUE && !value.isNullOrBlank()) {
            VISIBLE
        } else {
            GONE
        }
        chevronView.visibility = if (trailing == Trailing.CHEVRON && enabled) VISIBLE else GONE
        switchView.visibility = if (trailing == Trailing.SWITCH) VISIBLE else GONE
        binding = true
        switchView.isChecked = checked
        binding = false
        switchView.isEnabled = enabled
        placeSwitch(stacked = trailing == Trailing.SWITCH && isLargeType())
        paintState(destructive)
        contentDescription = buildString {
            append(title)
            if (!subtitle.isNullOrBlank()) append(", ").append(subtitle)
            when (trailing) {
                Trailing.SWITCH, Trailing.RADIO, Trailing.CHECK -> append(", ").append(
                    context.getString(
                        if (checked) R.string.kit_a11y_checked else R.string.kit_a11y_not_checked,
                        ""
                    ).trim().trim(',')
                )
                Trailing.VALUE -> if (!value.isNullOrBlank()) append(", ").append(value)
                else -> Unit
            }
        }
        if (trailing == Trailing.SWITCH || trailing == Trailing.RADIO || trailing == Trailing.CHECK) {
            ViewCompat.setAccessibilityDelegate(this, object : androidx.core.view.AccessibilityDelegateCompat() {
                override fun onInitializeAccessibilityNodeInfo(
                    host: View,
                    info: AccessibilityNodeInfoCompat
                ) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.className = when (trailing) {
                        Trailing.SWITCH -> android.widget.Switch::class.java.name
                        else -> android.widget.RadioButton::class.java.name
                    }
                    info.isCheckable = true
                    info.isChecked = isChecked
                }
            })
        } else {
            ViewCompat.setAccessibilityDelegate(this, null)
            SwStyle.asButton(this)
        }
    }

    fun setChecked(checked: Boolean): SwSettingRow = apply {
        isChecked = checked
        binding = true
        switchView.isChecked = checked
        binding = false
        paintState(destructive = false)
        contentDescription = buildString {
            append(titleView.text)
            append(", ").append(
                context.getString(
                    if (checked) R.string.kit_a11y_checked else R.string.kit_a11y_not_checked,
                    ""
                ).trim().trim(',')
            )
        }
    }

    private fun isLargeType(): Boolean =
        resources.displayMetrics.scaledDensity / resources.displayMetrics.density >= 1.5f

    private fun placeSwitch(stacked: Boolean) {
        val parent = switchView.parent as? ViewGroup
        if (stacked) {
            if (parent === this) return
            parent?.removeView(switchView)
            addView(switchView, LayoutParams(
                SwStyle.dp(context, 48f), SwStyle.dp(context, 48f)
            ).apply {
                gravity = Gravity.END
                topMargin = SwStyle.dp(context, 4f)
            })
        } else {
            if (parent === mainRow) return
            parent?.removeView(switchView)
            mainRow.addView(switchView, LayoutParams(
                SwStyle.dp(context, 48f), SwStyle.dp(context, 48f)
            ).apply { marginStart = SwStyle.dp(context, 12f) })
        }
    }

    private fun paintState(destructive: Boolean) {
        val ink = when {
            !isEnabled -> R.color.tok_text_2
            destructive -> R.color.tok_danger
            else -> R.color.tok_text
        }
        titleView.setTextColor(SwStyle.color(context, ink))
        subtitleView.setTextColor(SwStyle.color(context, R.color.tok_text_2))
        if (iconView.visibility == VISIBLE) {
            iconView.imageTintList = ColorStateList.valueOf(
                SwStyle.color(
                    context,
                    when {
                        !isEnabled -> R.color.tok_text_2
                        destructive -> R.color.tok_danger
                        else -> R.color.tok_accent
                    }
                )
            )
        }
        val marker = when (trailing) {
            Trailing.RADIO -> if (isChecked) R.drawable.ic_sw_radio_on else R.drawable.ic_sw_radio_off
            Trailing.CHECK -> if (isChecked) R.drawable.ic_sw_checkbox_on else R.drawable.ic_sw_checkbox_off
            Trailing.CHEVRON -> R.drawable.ic_sym_chevron_right
            else -> 0
        }
        if (marker == 0) {
            chevronView.visibility = GONE
        } else {
            chevronView.visibility = if (isEnabled || marker != R.drawable.ic_sym_chevron_right) {
                VISIBLE
            } else {
                GONE
            }
            chevronView.setImageResource(marker)
            chevronView.imageTintList = ColorStateList.valueOf(
                SwStyle.color(
                    context,
                    when {
                        marker == R.drawable.ic_sym_chevron_right -> R.color.tok_chevron
                        isChecked -> R.color.tok_accent
                        else -> R.color.tok_boundary
                    }
                )
            )
        }
        background = SwStyle.selectableRow(
            context,
            selected = isChecked && (trailing == Trailing.RADIO || trailing == Trailing.CHECK)
        )
        alpha = 1f
    }
}

/** Compact paint on a full-size SwitchCompat target; checking, dragging and a11y stay native. */
class SwCompactSwitch @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) :
    SwitchCompat(context, attrs) {
    init {
        fun dp(value: Float) = SwStyle.dp(context, value)
        fun colors(disabled: Int, on: Int, off: Int) = ColorStateList(
            arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(SwStyle.color(context, disabled), SwStyle.color(context, on), SwStyle.color(context, off))
        )

        val trackWidth = dp(44f)
        val trackHeight = dp(24f)
        val dotSize = dp(16f)
        val edge = dp(4f)
        trackDrawable = object : GradientDrawable() {
            // SwitchCompat uses track padding to constrain each endpoint of the thumb's travel.
            override fun getPadding(padding: Rect): Boolean {
                padding.set(edge, 0, edge, 0)
                return true
            }
        }.apply {
            setSize(trackWidth, trackHeight)
            cornerRadius = trackHeight / 2f
            setColor(colors(R.color.tok_surface_3, R.color.tok_accent, R.color.tok_switch_track_off))
        }
        val dot = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setSize(dotSize, dotSize)
            setColor(colors(R.color.tok_text_3, R.color.tok_on_accent, R.color.tok_switch_thumb_off))
        }
        // SwitchCompat assigns the thumb the full track height; center a real 16dp circle in it.
        thumbDrawable = LayerDrawable(arrayOf(dot)).apply {
            setLayerSize(0, dotSize, dotSize)
            setLayerGravity(0, Gravity.CENTER)
        }
        trackTintList = null
        thumbTintList = null
        showText = false
        splitTrack = false
        switchMinWidth = trackWidth
        minimumWidth = dp(SwStyle.TOUCH_MIN_DP)
        minimumHeight = dp(SwStyle.TOUCH_MIN_DP)
        val side = (minimumWidth - trackWidth) / 2
        setPadding(side, 0, side, 0)
        gravity = Gravity.CENTER_VERTICAL
        foreground = SwStyle.focusForeground(context)
    }
}
