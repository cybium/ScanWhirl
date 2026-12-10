package com.scanwhirl.app.ui.kit

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import com.scanwhirl.app.R

/**
 * 1.4.0 R1 — THE back button for every pushed screen.
 *
 * A 40dp circular control (1dp `tok_hairline_functional`, `tok_surface` fill, 24dp
 * `ic_sym_arrow_back` in `tok_text`) wrapped in a 48dp square touch target, 16dp from the
 * screen's left rail when the host places it as the first header child.
 *
 * Usage:
 * ```
 * val back = SwBackButton.create(this) { finish() }
 * header.addView(back)
 * ```
 */
object SwBackButton {

    /**
     * Builds the button. [onClick] is optional so a host can install its own listener; the
     * returned view is always clickable and speaks as "Back" to TalkBack.
     */
    fun create(context: Context, onClick: (() -> Unit)? = null): View {
        val touch = SwStyle.dp(context, SwStyle.TOUCH_MIN_DP)
        val visual = SwStyle.dp(context, SwStyle.BACK_BUTTON_DP)
        val inset = ((touch - visual) / 2).coerceAtLeast(0)
        val radius = SwStyle.dp(context, 999f).toFloat()

        val face = SwStyle.rounded(
            context,
            SwStyle.color(context, R.color.tok_surface),
            radiusDp = 999f,
            stroke = SwStyle.color(context, R.color.tok_hairline_functional)
        )
        val press = ColorStateList.valueOf(
            androidx.core.graphics.ColorUtils.setAlphaComponent(
                SwStyle.color(context, R.color.tok_text), 30
            )
        )
        val ripple = RippleDrawable(
            press,
            null,
            InsetDrawable(SwStyle.rounded(context, Color.WHITE, 999f), inset, inset, inset, inset)
        )
        // The mask is circular; the visible face is the 40dp inset circle.

        val host = FrameLayout(context).apply {
            id = R.id.swBackButton
            isClickable = true
            isFocusable = true
            contentDescription = context.getString(R.string.kit_back)
            background = InsetDrawable(face, inset, inset, inset, inset)
            foreground = ripple
            layoutParams = LinearLayout.LayoutParams(touch, touch)
            setOnClickListener { onClick?.invoke() }
        }
        SwStyle.asButton(host)
        host.addView(
            ImageView(context).apply {
                setImageResource(R.drawable.ic_sym_arrow_back)
                imageTintList = ColorStateList.valueOf(SwStyle.color(context, R.color.tok_text))
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            },
            FrameLayout.LayoutParams(
                SwStyle.dp(context, 24f), SwStyle.dp(context, 24f), Gravity.CENTER
            )
        )
        return host
    }
}
