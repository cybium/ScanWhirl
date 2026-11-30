package com.scanwhirl.app.ui.tools

import android.content.Context
import android.util.AttributeSet
import androidx.appcompat.widget.AppCompatRadioButton
import androidx.core.widget.CompoundButtonCompat
import com.google.android.material.chip.ChipGroup
import com.scanwhirl.app.ui.kit.SwStyle
import kotlin.math.ceil

/** Equal preset cells at design widths while keeping ChipGroup's single selection API. */
class ResizePresetGroup(context: Context, attrs: AttributeSet) : ChipGroup(context, attrs) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec) - paddingStart - paddingEnd
        val equal = resources.configuration.fontScale <= 1.05f &&
            MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED &&
            width >= SwStyle.dp(context, 320f)
        if (isSingleLine != equal) setSingleLine(equal)
        if (childCount > 0) {
            val space = width - (childCount - 1) * chipSpacingHorizontal
            for (i in 0 until childCount) {
                getChildAt(i).layoutParams.width = if (equal) {
                    space * (i + 1) / childCount - space * i / childCount
                } else LayoutParams.WRAP_CONTENT
            }
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}

/** Keep the native checked state and center its glyph together with the visible label. */
class ResizeModeButton(context: Context, attrs: AttributeSet) : AppCompatRadioButton(context, attrs) {
    init {
        // The standard radio drawable is pinned to the view edge regardless of padding.
        // As a relative compound drawable it follows the label; RadioButton still owns its state.
        CompoundButtonCompat.getButtonDrawable(this)?.let { marker ->
            setButtonDrawable(null)
            setCompoundDrawablesRelativeWithIntrinsicBounds(marker, null, null, null)
            compoundDrawablePadding = SwStyle.dp(context, 4f)
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val edge = SwStyle.dp(context, 4f)
        val top = paddingTop
        val bottom = paddingBottom
        if (paddingStart != edge || paddingEnd != edge) setPaddingRelative(edge, top, edge, bottom)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val textLayout = layout ?: return
        val glyph = compoundDrawablesRelative[0]?.let { it.bounds.width() + compoundDrawablePadding } ?: 0
        var textWidth = 0f
        for (i in 0 until textLayout.lineCount) textWidth = maxOf(textWidth, textLayout.getLineWidth(i))
        val inset = ((measuredWidth - glyph - ceil(textWidth).toInt()) / 2).coerceAtLeast(edge)
        if (inset != edge) {
            setPaddingRelative(inset, top, inset, bottom)
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }
}
