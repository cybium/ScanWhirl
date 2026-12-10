package com.scanwhirl.app.ui

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.scanwhirl.app.R
import com.scanwhirl.app.ui.kit.SwSheet
import com.scanwhirl.app.ui.kit.SwStyle
import com.scanwhirl.app.util.CategoryLabels
import com.scanwhirl.app.util.CategoryRules
import com.scanwhirl.app.util.CategoryStyle

/**
 * T4.2: the category picker sheet — five coloured rows, plus **Unsorted**
 * when that is the value being changed from. One entry point, [show];
 * T4.3 (Home chip / long-press Move / bulk Move), T4.4 (Quick Sort) and
 * T4.6 (document chip) all drive it.
 *
 * 1.4.0: the picker uses the same [SwSheet] frame as Import/Protect/Unlock
 * (24dp top corners, 16dp padding, 48dp close). Rows are built in code because
 * the Unsorted row is conditional; the row's `tag` is the stored category value,
 * which is also what [onPick] reports.
 */
object CategoryPickerSheet {

    fun show(activity: Activity, current: String?, onPick: (String) -> Unit) {
        val rows = LinearLayout(activity).apply {
            id = R.id.pickerRows
            orientation = LinearLayout.VERTICAL
        }

        // Unsorted first when present (same order as Home's filter rail).
        val entries = buildList {
            if (current == CategoryRules.UNSORTED) add(CategoryRules.UNSORTED)
            addAll(CategoryRules.ALL)
        }
        val sheet = SwSheet.builder(activity)
            .setTitle(activity.getString(R.string.category_picker_title))
            .setContent(rows)
            .build()
        sheet.titleView.id = R.id.pickerTitle
        for (cat in entries) {
            rows.addView(row(activity, sheet, cat, current, onPick))
        }
        sheet.show()
    }

    private fun row(
        activity: Activity,
        sheet: SwSheet,
        cat: String,
        current: String?,
        onPick: (String) -> Unit
    ): View {
        val d = activity.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val color = CategoryStyle.color(cat, activity)

        val dot = View(activity).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setSize(dp(12), dp(12))
                setColor(color)
            }
        }

        val label = TextView(activity).apply {
            text = CategoryLabels.display(activity, cat)
            textSize = 16f
            setTextColor(SwStyle.color(activity, R.color.tok_text))
            letterSpacing = SwStyle.tracking(activity, 0f)
        }

        val check = ImageView(activity).apply {
            setImageResource(R.drawable.ic_check)
            imageTintList = ColorStateList.valueOf(color)
            visibility = if (cat == current) View.VISIBLE else View.GONE
        }

        return LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            tag = cat
            minimumHeight = dp(56)
            setPaddingRelative(dp(12), 0, dp(12), 0)
            val attrs = activity.obtainStyledAttributes(
                intArrayOf(android.R.attr.selectableItemBackground)
            )
            background = attrs.getDrawable(0)
            attrs.recycle()

            addView(
                dot,
                LinearLayout.LayoutParams(dp(12), dp(12)).apply { marginEnd = dp(12) }
            )
            addView(
                label,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            )
            addView(check, LinearLayout.LayoutParams(dp(20), dp(20)))

            setOnClickListener {
                onPick(cat)
                sheet.dismiss()
            }
        }
    }
}
