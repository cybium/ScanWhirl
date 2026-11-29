package com.scanwhirl.app.ui.kit

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.util.AttributeSet
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.DrawableCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.scanwhirl.app.R

/**
 * C1 — the one bottom primary action bar.
 *
 * A flat `tok_surface` dock with a 1dp `tok_line` top separator, no rounded outer container and
 * exactly one 56dp-minimum commit button. It is a normal sibling of the scrolling viewport, so it
 * reserves its own layout space and can never float over the last row of a form, a page or a
 * receipt. The owning root applies window insets once; [padForInsets] is the opt-in helper for
 * hosts that do not already pad their root (never use both).
 *
 * Not for navigation or tool cells: a tool row is [SwEditorToolRail], a destination list is
 * `ToolRow`, and the shell's own nav is not this bar.
 */
open class SwPrimaryBar @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : LinearLayout(context, attrs) {

    /** The one filled commit. Kept public so a host can bind an existing id/callback. */
    lateinit var primaryButton: TextView
        private set

    private val divider: View
    private var working = false
    private var actionIcon: android.graphics.drawable.Drawable? = null

    init {
        id = R.id.swPrimaryBar
        orientation = VERTICAL
        setBackgroundColor(SwStyle.color(context, R.color.tok_surface))
        clipToPadding = false

        val padV = SwStyle.dp(context, 8f)
        setPadding(0, 0, 0, padV)

        divider = View(context).apply {
            id = R.id.swPrimaryDivider
            setBackgroundColor(SwStyle.color(context, R.color.tok_line))
        }
        addView(
            divider,
            LayoutParams(LayoutParams.MATCH_PARENT, SwStyle.dp(context, 1f).coerceAtLeast(1))
        )

        primaryButton = SwStyle.actionLabel(context, SwType.BODY_SP).apply {
            id = R.id.swPrimaryAction
            minHeight = SwStyle.dp(context, 56f)
            val innerH = SwStyle.dp(context, 16f)
            val innerV = SwStyle.dp(context, 12f)
            setPadding(innerH, innerV, innerH, innerV)
            setTextColor(ContextCompat.getColorStateList(context, R.color.sel_kit_primary_text))
            compoundDrawablePadding = SwStyle.dp(context, 8f)
            maxLines = 2
            ellipsize = null
            hyphenationFrequency = android.text.Layout.HYPHENATION_FREQUENCY_NONE
            breakStrategy = android.graphics.text.LineBreaker.BREAK_STRATEGY_SIMPLE
            background = commitBackground()
            setOnFocusChangeListener { _, hasFocus ->
                foreground = if (hasFocus) SwStyle.focusOutline(context, 16f) else null
            }
            SwMotion.press(this)
        }
        addView(
            primaryButton,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = SwStyle.dp(context, 8f)
                marginStart = SwStyle.dp(context, 16f)
                marginEnd = SwStyle.dp(context, 16f)
            }
        )
    }

    private fun commitBackground(): RippleDrawable {
        val states = StateListDrawable().apply {
            addState(
                intArrayOf(-android.R.attr.state_enabled),
                SwStyle.rounded(context, SwStyle.color(context, R.color.tok_surface_3), 16f)
            )
            addState(
                intArrayOf(),
                SwStyle.rounded(context, SwStyle.color(context, R.color.tok_accent), 16f)
            )
        }
        val press = ColorStateList.valueOf(
            androidx.core.graphics.ColorUtils.setAlphaComponent(
                SwStyle.color(context, R.color.tok_on_accent), 30
            )
        )
        return RippleDrawable(press, states, SwStyle.rounded(context, Color.WHITE, 16f))
    }

    /** The one commit. [iconRes] is optional and 20dp; the group stays centred. */
    fun setPrimary(
        text: CharSequence,
        iconRes: Int? = null,
        onClick: (() -> Unit)? = null
    ): SwPrimaryBar = apply {
        working = false
        primaryButton.text = text
        primaryButton.contentDescription = text
        setIcon(iconRes)
        primaryButton.isEnabled = true
        primaryButton.isClickable = true
        primaryButton.setOnClickListener {
            if (working) return@setOnClickListener
            onClick?.invoke()
        }
    }

    fun setPrimary(
        res: Int,
        iconRes: Int? = null,
        onClick: (() -> Unit)? = null
    ): SwPrimaryBar = setPrimary(context.getString(res), iconRes, onClick)

    /** Label only, keeping the installed action (a host that owns the listener). */
    fun setLabel(text: CharSequence): SwPrimaryBar = apply {
        working = false
        primaryButton.text = text
        primaryButton.contentDescription = text
        primaryButton.isEnabled = true
        primaryButton.isClickable = true
    }

    fun setLabel(res: Int): SwPrimaryBar = setLabel(context.getString(res))

    /**
     * While work is running the bar keeps its exact footprint and blocks a second submit.
     * The label states the real activity; it is not a second call to action.
     */
    fun setWorking(label: CharSequence): SwPrimaryBar = apply {
        working = true
        primaryButton.text = label
        primaryButton.contentDescription = context.getString(R.string.kit_working)
        primaryButton.isClickable = false
    }

    fun setWorking(res: Int): SwPrimaryBar = setWorking(context.getString(res))

    /** True disabled: neutral fill, secondary ink, no ripple, real disabled semantics. */
    fun setActionEnabled(enabled: Boolean): SwPrimaryBar = apply {
        primaryButton.isEnabled = enabled
        primaryButton.isClickable = enabled
        if (enabled) working = false
    }

    val isWorking: Boolean get() = working

    fun setOnActionClickListener(listener: (() -> Unit)?): SwPrimaryBar = apply {
        primaryButton.setOnClickListener(
            listener?.let { action -> View.OnClickListener { action() } }
        )
    }

    fun setTopSeparatorVisible(visible: Boolean): SwPrimaryBar = apply {
        divider.visibility = if (visible) View.VISIBLE else View.GONE
    }

    private fun setIcon(iconRes: Int?) {
        actionIcon = iconRes?.let {
            ContextCompat.getDrawable(context, it)?.mutate()?.apply {
                val size = SwStyle.dp(context, 20f)
                setBounds(0, 0, size, size)
            }
        }
        tintIcon()
        primaryButton.setCompoundDrawablesRelative(actionIcon, null, null, null)
    }

    private fun tintIcon() {
        val tint = if (primaryButton.isEnabled) {
            SwStyle.color(context, R.color.tok_on_accent)
        } else {
            SwStyle.color(context, R.color.tok_text_2)
        }
        actionIcon?.let { DrawableCompat.setTint(it, tint) }
    }

    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        if (!::primaryButton.isInitialized) return
        primaryButton.isEnabled = enabled
        primaryButton.isClickable = enabled
        tintIcon()
    }

    /**
     * For a host whose ROOT does not already apply system-bar/IME padding: pad this bar's own
     * bottom by max(navigation bar, IME). Applying insets here AND on the root would double the
     * gap, so call this only on one of the two.
     */
    fun padForInsets(root: View): SwPrimaryBar = apply {
        val base = Rectish(paddingLeft, paddingTop, paddingRight, paddingBottom)
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            setPadding(
                base.left,
                base.top,
                base.right,
                base.bottom + maxOf(bars.bottom, ime.bottom)
            )
            insets
        }
        ViewCompat.requestApplyInsets(root)
    }

    private data class Rectish(val left: Int, val top: Int, val right: Int, val bottom: Int)
}
