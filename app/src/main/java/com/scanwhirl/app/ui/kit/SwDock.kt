package com.scanwhirl.app.ui.kit

import android.content.Context
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import com.scanwhirl.app.R

/**
 * 1.4.0 R1 — THE bottom action dock (one style for viewer, selection, reader and editors).
 *
 * Flat full-width `tok_surface` bar with a 1dp `tok_line` top line and 8dp/16dp padding. Items
 * share the width equally, are at least 64dp tall, and stack a 24dp icon over a 12sp/600 label.
 * A `primary` item is a filled accent cell (`tok_accent` fill, `tok_on_accent` ink); a `danger`
 * item is `tok_danger`; a `pro` item carries the one 18dp Pro badge. Disabled items keep their
 * word at 0.4 alpha and stop being tappable.
 *
 * Usage:
 * ```
 * val dock = SwDock.build(this, listOf(
 *     SwDock.Item(R.drawable.ic_sym_edit, getString(R.string.edit)) { edit() },
 *     SwDock.Item(
 *         R.drawable.ic_sym_text_fields, getString(R.string.ocr_title), primary = true
 *     ) { read() }
 * ))
 * root.addView(dock, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
 * dock.setEnabled(0, false)
 * ```
 */
class SwDock(context: Context) : LinearLayout(context) {

    /**
     * One dock action. [label] is user-visible text from a string resource; [onClick] runs only
     * while the slot is enabled.
     */
    data class Item(
        val icon: Int,
        val label: CharSequence,
        val primary: Boolean = false,
        val danger: Boolean = false,
        val enabled: Boolean = true,
        val pro: Boolean = false,
        val onClick: () -> Unit = {}
    )

    private val row: LinearLayout
    private val slots = mutableListOf<Pair<FrameLayout, LinearLayout>>()

    init {
        id = R.id.swDock
        orientation = VERTICAL
        setBackgroundColor(SwStyle.color(context, R.color.tok_surface))

        addView(
            View(context).apply {
                id = R.id.swDockDivider
                setBackgroundColor(SwStyle.color(context, R.color.tok_line))
            },
            LayoutParams(LayoutParams.MATCH_PARENT, SwStyle.dp(context, 1f).coerceAtLeast(1))
        )

        row = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val configuration = resources.configuration
            val rail = if (configuration.screenWidthDp < 360 && configuration.fontScale >= 1.3f) 8f
                else SwStyle.RAIL_DP
            setPadding(
                SwStyle.dp(context, rail),
                SwStyle.dp(context, 8f),
                SwStyle.dp(context, rail),
                SwStyle.dp(context, 8f)
            )
        }
        addView(row, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    /** Enables/disables one slot without removing or rewording it. */
    fun setEnabled(index: Int, enabled: Boolean): SwDock = apply {
        val slot = slots.getOrNull(index) ?: return@apply
        val (frame, cell) = slot
        frame.isEnabled = enabled
        frame.isClickable = enabled
        frame.alpha = if (enabled) 1f else 0.4f
        cell.isEnabled = enabled
    }

    /** The actual focusable target, for returning focus after an action's sheet or editor. */
    internal fun actionTarget(index: Int): View? = slots.getOrNull(index)?.first

    private fun bind(items: List<Item>) {
        items.forEach { item -> buildSlot(item) } // buildSlot adds the slot to the row itself
    }

    private fun buildSlot(item: Item): View {
        val accent = SwStyle.color(context, R.color.tok_accent)
        val ink = SwStyle.color(
            context,
            when {
                item.primary -> R.color.tok_on_accent
                item.danger -> R.color.tok_danger
                else -> R.color.tok_text_2
            }
        )
        val iconTint = SwStyle.color(
            context,
            when {
                item.primary -> R.color.tok_on_accent
                item.danger -> R.color.tok_danger
                else -> R.color.tok_accent
            }
        )

        val cell = LinearLayout(context).apply {
            id = R.id.swDockItem
            orientation = VERTICAL
            gravity = Gravity.CENTER
            isClickable = false
            isFocusable = false
            minimumHeight = SwStyle.dp(context, SwStyle.DOCK_HEIGHT_DP)
            setPadding(
                0, SwStyle.dp(context, 6f), 0, SwStyle.dp(context, 6f)
            )
            if (item.primary) background = SwStyle.rounded(context, accent, SwStyle.RADIUS_CONTROL_DP)
        }

        val icon = ImageView(context).apply {
            id = R.id.swDockIcon
            setImageResource(item.icon)
            imageTintList = ColorStateList.valueOf(iconTint)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        cell.addView(
            icon,
            LayoutParams(SwStyle.dp(context, 24f), SwStyle.dp(context, 24f))
        )
        val label = SwStyle.text(context, SwType.CAPTION_SP, ink, bold = true).apply {
            id = R.id.swDockLabel
            typeface = SwType.semibold(context)
            text = item.label
            gravity = Gravity.CENTER
            maxLines = 2
            ellipsize = null
            hyphenationFrequency = android.text.Layout.HYPHENATION_FREQUENCY_NONE
            //noinspection WrongConstant
            breakStrategy = android.graphics.text.LineBreaker.BREAK_STRATEGY_SIMPLE
            setLineSpacing(0f, 1.05f)
        }
        cell.addView(
            label,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = SwStyle.dp(context, 4f)
            }
        )

        val frame = FrameLayout(context).apply {
            isEnabled = item.enabled
            isFocusable = true
            alpha = if (item.enabled) 1f else 0.4f
            contentDescription = if (item.pro) {
                "${item.label}, ${context.getString(R.string.badge_pro)}"
            } else {
                item.label
            }
            setOnClickListener { if (isEnabled) item.onClick() }
            isClickable = item.enabled
        }
        SwStyle.asButton(frame)
        frame.addView(
            cell,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        if (item.pro) {
            frame.addView(
                SwStyle.proBadge(context).apply {
                    id = R.id.swDockPro
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                },
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP or Gravity.END
                )
            )
        }
        row.addView(
            frame,
            LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        )
        slots += frame to cell
        return frame
    }

    companion object {
        /** Builds a flat dock from [items] (equal weight, caller order left to right). */
        fun build(context: Context, items: List<Item>): SwDock = SwDock(context).apply { bind(items) }
    }
}
