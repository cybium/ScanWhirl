package com.scanwhirl.app.ui.kit

import android.content.Context
import android.graphics.Color
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.scanwhirl.app.R

/**
 * C8 — the one in-flow instruction/helper banner.
 *
 * Full width inside the screen's 16dp gutters, content-sized, 12dp radius, 12dp/8dp padding and
 * an optional 20dp semantic icon. It sits in the content flow 8–12dp before the surface it
 * describes; it never floats over paper, editor handles or the IME. Neutral is quiet
 * (`tok_surface_2`/`tok_text_2`); warning and error use the semantic soft fills and keep the
 * understandable text in `tok_text`. Passive: no pressed, checked or disabled variants, and no
 * clickable text slab — Help/Info belongs to a named row in the More sheet.
 *
 * One short instruction only: <= 12 words / 80 characters is the content rule; the view never
 * truncates what it was given, it grows vertically at large type.
 */
class SwHelperBanner @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : LinearLayout(context, attrs) {

    enum class Kind { NEUTRAL, WARN, ERROR, OK }

    val iconView: ImageView
    val textView: TextView

    init {
        id = R.id.swHelperBanner
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        val padH = SwStyle.dp(context, 12f)
        val padV = SwStyle.dp(context, 8f)
        setPadding(padH, padV, padH, padV)
        isClickable = false
        isFocusable = false

        iconView = ImageView(context).apply {
            id = R.id.swHelperIcon
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            visibility = GONE
        }
        addView(
            iconView,
            LayoutParams(SwStyle.dp(context, 20f), SwStyle.dp(context, 20f)).apply {
                marginEnd = SwStyle.dp(context, 8f)
            }
        )

        textView = SwStyle.text(
            context, SwType.BODY_SP, SwStyle.color(context, R.color.tok_text_2)
        ).apply {
            id = R.id.swHelperText
            typeface = SwType.medium(context)
            maxLines = 6
            ellipsize = null
            hyphenationFrequency = android.text.Layout.HYPHENATION_FREQUENCY_NONE
            breakStrategy = android.graphics.text.LineBreaker.BREAK_STRATEGY_SIMPLE
        }
        addView(textView, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        bind("", Kind.NEUTRAL)
    }

    fun bind(
        text: CharSequence,
        kind: Kind = Kind.NEUTRAL,
        iconRes: Int? = null
    ): SwHelperBanner = apply {
        textView.text = text
        val fill: Int
        val ink: Int
        val iconTint: Int
        when (kind) {
            Kind.NEUTRAL -> {
                fill = SwStyle.color(context, R.color.tok_surface_2)
                ink = SwStyle.color(context, R.color.tok_text_2)
                iconTint = SwStyle.color(context, R.color.tok_text)
            }
            Kind.WARN -> {
                fill = SwStyle.color(context, R.color.tok_warn_soft)
                ink = SwStyle.color(context, R.color.tok_text)
                iconTint = SwStyle.color(context, R.color.tok_warn)
            }
            Kind.ERROR -> {
                fill = SwStyle.color(context, R.color.tok_danger_soft)
                ink = SwStyle.color(context, R.color.tok_text)
                iconTint = SwStyle.color(context, R.color.tok_danger)
            }
            Kind.OK -> {
                fill = SwStyle.color(context, R.color.tok_ok_soft)
                ink = SwStyle.color(context, R.color.tok_text)
                iconTint = SwStyle.color(context, R.color.tok_ok)
            }
        }
        background = SwStyle.rounded(context, fill, SwStyle.RADIUS_CONTROL_DP)
        textView.setTextColor(ink)
        val resolvedIcon = iconRes ?: defaultIcon(kind)
        if (resolvedIcon == 0) {
            iconView.visibility = GONE
        } else {
            iconView.setImageResource(resolvedIcon)
            iconView.imageTintList = android.content.res.ColorStateList.valueOf(iconTint)
            iconView.visibility = VISIBLE
        }
        // A settled warning or error is announced once; a passive hint is not a live region.
        accessibilityLiveRegion = if (kind == Kind.NEUTRAL) {
            View.ACCESSIBILITY_LIVE_REGION_NONE
        } else {
            View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        contentDescription = text
        visibility = if (text.isBlank()) GONE else VISIBLE
    }

    private fun defaultIcon(kind: Kind): Int = when (kind) {
        Kind.NEUTRAL -> R.drawable.ic_sym_info
        Kind.WARN -> R.drawable.ic_sw_warning
        Kind.ERROR -> R.drawable.ic_sym_error
        Kind.OK -> R.drawable.ic_sym_check_circle
    }

    /** Colour is never the only cue: keep the icon and the words together. */
    override fun setEnabled(enabled: Boolean) {
        // Passive banners have no disabled variant; a host that hides one sets visibility.
        super.setEnabled(true)
    }
}
