package com.scanwhirl.app.ui.kit

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.RippleDrawable
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import com.scanwhirl.app.R

/**
 * C2 — the one editor/viewer tool rail.
 *
 * A single row of equal-width icon+label cells over `tok_surface`, with a labelled **More pinned
 * at the end**. Cells are allocated from their real measured localized label widths (EN and HI),
 * not from the screen width or the font scale alone, so a translated tool never splits a word or
 * pushes More off the edge. Tools that do not fit are reported through [onMore] and the host
 * opens them as command rows in the shared sheet; the rail never scrolls sideways and never
 * wraps onto a second row.
 *
 * Armed/ON is persistent: `tok_accent_soft` over the surface, a 1dp `tok_accent` functional
 * outline, a distinct accent check and `tok_text` label, exposed as a real checked state to
 * TalkBack. A pressed armed cell keeps its check. Launch actions (More, Find) are buttons, not
 * checkable modes.
 */
class SwEditorToolRail @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : ViewGroup(context, attrs) {

    data class EditorTool(
        val id: String,
        val label: CharSequence,
        val iconRes: Int,
        val checkable: Boolean = false,
        val checked: Boolean = false,
        val enabled: Boolean = true
    )

    /** A tap on a visible tool. */
    var onTool: ((EditorTool) -> Unit)? = null

    /** A tap on More, with the tools that did not fit (possibly empty). */
    var onMore: ((List<EditorTool>) -> Unit)? = null

    private var tools: List<EditorTool> = emptyList()
    private val cells = LinkedHashMap<String, SwToolCell>()
    private var moreCell: SwToolCell? = null
    private var cellWidth = 0
    private var rowHeight = 0
    private var overflow: List<EditorTool> = emptyList()

    init {
        id = R.id.swEditorToolRail
        setBackgroundColor(SwStyle.color(context, R.color.tok_surface))
        val pad = SwStyle.dp(context, 16f)
        setPadding(pad, SwStyle.dp(context, 8f), pad, SwStyle.dp(context, 4f))
    }

    /** Caller order is priority order: the first tools are the last to overflow. */
    fun setTools(tools: List<EditorTool>): SwEditorToolRail = apply {
        this.tools = tools
        removeAllViews()
        cells.clear()
        tools.forEach { tool ->
            val cell = SwToolCell(context, tool.checkable)
            cell.bind(tool)
            cell.setOnClickListener { if (tool.enabled) onTool?.invoke(current(tool.id)) }
            cells[tool.id] = cell
            addView(cell)
        }
        val more = SwToolCell(context, checkable = false).also { cell ->
            cell.bind(
                EditorTool(
                    id = MORE_ID,
                    label = context.getString(R.string.kit_more),
                    iconRes = R.drawable.ic_sw_more,
                    checkable = false,
                    checked = false
                )
            )
            cell.setOnClickListener { onMore?.invoke(overflow) }
        }
        moreCell = more
        addView(more)
        requestLayout()
    }

    fun setChecked(id: String, checked: Boolean): SwEditorToolRail = apply {
        tools = tools.map { if (it.id == id) it.copy(checked = checked) else it }
        cells[id]?.setArmed(checked)
        requestLayout()
    }

    fun setToolEnabled(id: String, enabled: Boolean): SwEditorToolRail = apply {
        tools = tools.map { if (it.id == id) it.copy(enabled = enabled) else it }
        cells[id]?.isEnabled = enabled
        requestLayout()
    }

    /** The tools that fit after the last layout pass (More excluded). */
    fun visibleTools(): List<EditorTool> =
        tools.filter { cells[it.id]?.visibility == View.VISIBLE }

    /** The tools the More sheet must offer after the last layout pass. */
    fun overflowTools(): List<EditorTool> = overflow

    val moreButton: View? get() = moreCell

    val hasOverflow: Boolean get() = overflow.isNotEmpty()

    private fun current(id: String): EditorTool =
        tools.firstOrNull { it.id == id } ?: tools.first()

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val available = (MeasureSpec.getSize(widthSpec) - paddingLeft - paddingRight)
            .coerceAtLeast(1)
        val gap = SwStyle.dp(context, 8f)
        val minW = SwStyle.dp(context, 56f)
        val minH = SwStyle.dp(context, 64f)
        val maxCellWidth = (available - gap).coerceAtLeast(minW)
        val more = moreCell ?: return

        more.measure(
            MeasureSpec.makeMeasureSpec(maxCellWidth, MeasureSpec.AT_MOST),
            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        )
        val moreNeed = maxOf(minW, more.measuredWidth)

        // Allocate by measured need. Caller order is priority order, so the armed tool is first
        // and More is reserved before any other cell. A label may fall back to two whole-word
        // lines (its longest word) before it is moved into More.
        val chosen = mutableListOf<SwToolCell>()
        val chosenTools = mutableListOf<EditorTool>()
        val dropped = mutableListOf<EditorTool>()
        var equal = moreNeed
        for (tool in tools) {
            val cell = cells[tool.id] ?: continue
            val ideal = idealWidth(cell, maxCellWidth)
            val minimum = minimumWidth(cell, minW, maxCellWidth)
            val count = chosenTools.size + 1
            fun fits(width: Int): Boolean =
                (count + 1) * width + count * gap <= available
            val nextIdeal = maxOf(equal, ideal, moreNeed)
            val nextMinimum = maxOf(equal, minimum, moreNeed)
            when {
                fits(nextIdeal) -> {
                    chosen += cell
                    chosenTools += tool
                    equal = nextIdeal
                }
                fits(nextMinimum) -> {
                    chosen += cell
                    chosenTools += tool
                    equal = nextMinimum
                }
                chosenTools.isEmpty() -> {
                    // At 320dp/font 2.0 the armed tool + More must still be present.
                    chosen += cell
                    chosenTools += tool
                    equal = nextMinimum
                }
                else -> dropped += tool
            }
        }
        overflow = dropped

        // Equal cell widths, never wider than the remaining row after the reserved More.
        val maxRow = ((available - gap * chosen.size) / (chosen.size + 1)).coerceAtLeast(minW)
        // N9: an EXACT-width host (the full-width editor rail) spends its whole width on equal
        // cells plus More; an intrinsic-width rail keeps its measured needs laid from the left.
        cellWidth = if (MeasureSpec.getMode(widthSpec) == MeasureSpec.EXACTLY) {
            maxRow
        } else {
            minOf(maxOf(minW, equal, moreNeed), maxRow)
        }

        var height = minH
        for (cell in chosen + more) {
            cell.measure(
                MeasureSpec.makeMeasureSpec(cellWidth, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            )
            height = maxOf(height, cell.measuredHeight)
        }
        rowHeight = height
        for (cell in chosen + more) {
            cell.measure(
                MeasureSpec.makeMeasureSpec(cellWidth, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(rowHeight, MeasureSpec.EXACTLY)
            )
        }
        for (cell in cells.values) if (cell !in chosen) cell.visibility = View.GONE
        chosen.forEach { it.visibility = View.VISIBLE }
        more.visibility = View.VISIBLE

        val width = if (MeasureSpec.getMode(widthSpec) == MeasureSpec.EXACTLY) {
            MeasureSpec.getSize(widthSpec)
        } else {
            cellWidth * (chosen.size + 1) + gap * chosen.size + paddingLeft + paddingRight
        }
        setMeasuredDimension(width, rowHeight + paddingTop + paddingBottom)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val gap = SwStyle.dp(context, 8f)
        val more = moreCell ?: return
        var x = paddingLeft
        for (tool in tools) {
            val cell = cells[tool.id] ?: continue
            if (cell.visibility != View.VISIBLE) continue
            cell.layout(x, paddingTop, x + cellWidth, paddingTop + rowHeight)
            x += cellWidth + gap
        }
        more.layout(x, paddingTop, x + cellWidth, paddingTop + rowHeight)
    }

    /**
     * The single-line width a cell would like. Real localized strings decide, not a fixed
     * column count.
     */
    private fun idealWidth(cell: SwToolCell, maxW: Int): Int {
        cell.measure(
            MeasureSpec.makeMeasureSpec(maxW, MeasureSpec.AT_MOST),
            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        )
        return minOf(maxW, cell.measuredWidth)
    }

    /**
     * The narrowest width that still keeps every word whole: enough for the longest word on its
     * own line. A cell that cannot fit even this is overflowed into More, never clipped.
     */
    private fun minimumWidth(cell: SwToolCell, minW: Int, maxW: Int): Int =
        minOf(maxW, maxOf(minW, cell.longestWordWidth() + cell.horizontalPadding()))

    override fun generateDefaultLayoutParams(): LayoutParams =
        LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)

    companion object {
        const val MORE_ID = "more"
    }
}

/**
 * One tool cell. Hosts create rails and hand over [SwEditorToolRail.EditorTool]s, so the cell's
 * geometry, state layer and semantics stay identical on every screen.
 */
class SwToolCell internal constructor(context: Context, private val checkable: Boolean) : LinearLayout(context) {

    val glyph: ImageView
    val labelView: TextView
    val checkView: ImageView
    private var armed = false
    private var boundLabel: CharSequence = ""

    init {
        id = R.id.swToolCell
        orientation = VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        minimumWidth = SwStyle.dp(context, 56f)
        minimumHeight = SwStyle.dp(context, 64f)
        val padH = SwStyle.dp(context, 8f)
        val padV = SwStyle.dp(context, 8f)
        setPadding(padH, padV, padH, padV)
        isClickable = true
        isFocusable = true
        background = rowBackground()
        setOnFocusChangeListener { _, hasFocus ->
            foreground = if (hasFocus) SwStyle.focusOutline(context, 12f) else null
        }

        val glyphHost = FrameLayout(context).apply { id = R.id.swToolCellGlyph }
        glyph = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        glyphHost.addView(
            glyph,
            FrameLayout.LayoutParams(
                SwStyle.dp(context, 24f), SwStyle.dp(context, 24f), Gravity.CENTER
            )
        )
        checkView = ImageView(context).apply {
            id = R.id.swToolCellCheck
            setImageResource(R.drawable.ic_sw_check)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            visibility = View.GONE
        }
        glyphHost.addView(
            checkView,
            FrameLayout.LayoutParams(
                SwStyle.dp(context, 18f), SwStyle.dp(context, 18f),
                Gravity.TOP or Gravity.END
            )
        )
        addView(glyphHost, LayoutParams(SwStyle.dp(context, 32f), SwStyle.dp(context, 24f)))

        labelView = SwStyle.text(
            context, SwType.LABEL_SP, SwStyle.color(context, R.color.tok_text_2), bold = true
        ).apply {
            id = R.id.swToolCellLabel
            gravity = Gravity.CENTER
            maxLines = 3
            ellipsize = null
            hyphenationFrequency = android.text.Layout.HYPHENATION_FREQUENCY_NONE
            breakStrategy = android.graphics.text.LineBreaker.BREAK_STRATEGY_SIMPLE
            includeFontPadding = com.scanwhirl.app.util.AppLanguage.showingHindi(context)
            setLineSpacing(0f, 1.05f)
        }
        addView(
            labelView,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = SwStyle.dp(context, 4f)
            }
        )
        paintInk()
    }

    fun bind(tool: SwEditorToolRail.EditorTool): SwToolCell = apply {
        tag = tool.id
        boundLabel = tool.label
        glyph.setImageResource(tool.iconRes)
        labelView.text = tool.label
        isEnabled = tool.enabled
        setArmed(tool.checked)
        ViewCompat.setAccessibilityDelegate(this, object : androidx.core.view.AccessibilityDelegateCompat() {
            override fun onInitializeAccessibilityNodeInfo(
                host: View,
                info: AccessibilityNodeInfoCompat
            ) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = android.widget.Button::class.java.name
                if (checkable) {
                    info.isCheckable = true
                    info.isChecked = armed
                } else {
                    info.isCheckable = false
                }
            }
        })
    }

    fun setArmed(checked: Boolean): SwToolCell = apply {
        armed = checked
        background = rowBackground()
        paintInk()
        checkView.visibility = if (checked) View.VISIBLE else View.GONE
        contentDescription = if (checkable) {
            context.getString(
                if (checked) R.string.kit_a11y_armed else R.string.kit_a11y_not_checked,
                boundLabel
            )
        } else {
            boundLabel
        }
    }

    val isArmed: Boolean get() = armed

    private fun rowBackground(): RippleDrawable {
        val fill = if (armed) SwStyle.color(context, R.color.tok_accent_soft) else Color.TRANSPARENT
        val stroke = if (armed) SwStyle.color(context, R.color.tok_accent) else Color.TRANSPARENT
        val content = SwStyle.rounded(context, fill, 12f, stroke = stroke)
        val press = ColorStateList.valueOf(
            androidx.core.graphics.ColorUtils.setAlphaComponent(
                SwStyle.color(context, R.color.tok_on_accent), 30
            )
        )
        return RippleDrawable(press, content, SwStyle.rounded(context, Color.WHITE, 12f))
    }

    private fun paintInk() {
        val ink = SwStyle.color(
            context,
            when {
                !isEnabled -> R.color.tok_text_2
                armed -> R.color.tok_text
                else -> R.color.tok_text_2
            }
        )
        labelView.setTextColor(ink)
        labelView.typeface = SwType.of(context, if (armed) SwType.BOLD else SwType.SEMIBOLD)
        glyph.imageTintList = ColorStateList.valueOf(
            SwStyle.color(
                context,
                when {
                    !isEnabled -> R.color.tok_chevron
                    armed -> R.color.tok_accent
                    else -> R.color.tok_text_2
                }
            )
        )
        checkView.imageTintList = ColorStateList.valueOf(
            SwStyle.color(context, R.color.tok_accent)
        )
        alpha = if (isEnabled) 1f else 0.55f
    }

    fun longestWordWidth(): Int {
        val paint = labelView.paint
        return labelView.text.toString().split(' ', '\n')
            .maxOfOrNull { paint.measureText(it).toInt() } ?: 0
    }

    fun horizontalPadding(): Int = paddingLeft + paddingRight

    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        paintInk()
    }
}
