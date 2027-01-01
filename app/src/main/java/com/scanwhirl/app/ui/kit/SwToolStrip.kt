package com.scanwhirl.app.ui.kit

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import com.scanwhirl.app.R

/**
 * 1.4.0 R1 — THE one horizontally scrolling strip for tools and actions.
 *
 * Two variants share this component:
 *  - [tools]: 72dp cells, a 48x28dp icon plate (selected = `tok_accent_soft` plate with an
 *    accent icon and label), a 12sp/600 label, and the one 18dp Pro badge when needed.
 *  - [chips]: 44dp visual chips (12dp radius, hairline, 20dp icon + 14sp/700 word; `primary`
 *    is a filled accent chip, `selected` is accent-soft with an accent boundary).
 *
 * Both show a 2dp scroll indicator (track `tok_line`, thumb `tok_hairline_functional`, thumb
 * width = viewport/content) and a 32dp right-edge fade that is drawn only while more content is
 * off-screen. There is no native scrollbar.
 *
 * The strip is full-bleed to its own width: place it inside the screen's 16dp rail (it has no
 * horizontal padding of its own, so the first cell lines up with the screen header).
 *
 * Usage:
 * ```
 * val strip = SwToolStrip.tools(this, listOf(
 *     SwToolStrip.ToolItem(R.drawable.ic_sym_rotate_right, getString(R.string.rotate_right), selected = true) { rotate() },
 *     SwToolStrip.ToolItem(R.drawable.ic_sym_aspect_ratio, getString(R.string.edit)) { crop() }
 * ))
 * root.addView(strip, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
 * strip.updateTools(newItems)                       // after a selection change
 *
 * val actions = SwToolStrip.chips(this, listOf(
 *     SwToolStrip.ChipItem(R.drawable.ic_sym_share, getString(R.string.share_pdf)) { share() }
 * ))
 * ```
 */
class SwToolStrip private constructor(
    context: Context,
    private val kind: Kind,
    private val fadeColor: Int
) : LinearLayout(context) {

    private enum class Kind { TOOLS, CHIPS }

    /** One tool cell. [selected] paints the tinted plate and the accent label. */
    data class ToolItem(
        val icon: Int,
        val label: CharSequence,
        val selected: Boolean = false,
        val enabled: Boolean = true,
        val pro: Boolean = false,
        val onClick: () -> Unit = {}
    )

    /** One action chip. [primary] is the one filled call to action. */
    data class ChipItem(
        val icon: Int?,
        val label: CharSequence,
        val selected: Boolean = false,
        val primary: Boolean = false,
        val enabled: Boolean = true,
        val pro: Boolean = false,
        val onClick: () -> Unit = {}
    )

    private val scroller: HorizontalScrollView
    private val content: LinearLayout
    private val fade: View
    private val track: FrameLayout
    private val thumb: View
    private data class ActionPager(
        val control: LinearLayout,
        val arrow: ImageView,
        val cue: TextView,
        val position: TextView
    )
    private var pager: ActionPager? = null
    private var chooserTitle = 0
    private var wholeActionPages = false
    private var wholeToolPages = false
    private var boundTools = emptyList<ToolItem>()
    private var wholePageReflowPending = false
    private var wholePageBeforeReflow: Int? = null

    init {
        id = R.id.swToolStrip
        orientation = VERTICAL

        content = LinearLayout(context).apply {
            id = R.id.swStripContent
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            if (kind == Kind.CHIPS) setPadding(0, 0, SwStyle.dp(context, 8f), 0)
        }
        scroller = HorizontalScrollView(context).apply {
            id = R.id.swStripScroll
            isHorizontalScrollBarEnabled = false
            overScrollMode = OVER_SCROLL_NEVER
            isFillViewport = false
            addView(
                content,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }

        val host = object : FrameLayout(context) {
            private val slop = ViewConfiguration.get(context).scaledTouchSlop
            private var initialX = 0f
            private var initialY = 0f
            // -1 outside the rail, 0 undecided, 1 horizontal, 2 rejected vertical.
            private var direction = -1

            override fun dispatchTouchEvent(event: MotionEvent): Boolean {
                if (!wholeActionPages) return super.dispatchTouchEvent(event)
                val action = event.actionMasked
                if (action == MotionEvent.ACTION_DOWN) {
                    initialX = event.x
                    initialY = event.y
                    // Only the scroll viewport owns this gesture, not the adjacent pager.
                    direction = if (scroller.isVisible && initialX >= scroller.left && initialX < scroller.right &&
                        initialY >= scroller.top && initialY < scroller.bottom) 0 else -1
                }
                if (direction == 2) return true
                if (direction == 0 && (action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_UP)) {
                    val dx = kotlin.math.abs(event.x - initialX)
                    val dy = kotlin.math.abs(event.y - initialY)
                    if (dy > slop && dy > dx) {
                        direction = 2
                        // Deliver cancellation even if both endpoints still lie in the same chip.
                        val cancel = MotionEvent.obtain(event)
                        try {
                            cancel.action = MotionEvent.ACTION_CANCEL
                            super.dispatchTouchEvent(cancel)
                        } finally {
                            cancel.recycle()
                        }
                        return true
                    }
                    if (dx > slop) direction = 1
                }
                return super.dispatchTouchEvent(event)
            }

            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                // Read the intrinsic strip width from the first pass, then measure
                // the chosen shape before layout. A GONE pager must never become
                // visible after measure without receiving its real 48dp bounds.
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
                if (fitPager(measuredWidth)) super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            }

            override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
                super.onLayout(changed, left, top, right, bottom)
                realignWholePagesAfterLayout()
            }
        }
        host.addView(
            scroller,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        fade = object : View(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                // Let the scrolling content set the host height, then fill that height
                // when the overlay is measured against the host's exact bounds.
                setMeasuredDimension(
                    resolveSize(suggestedMinimumWidth, widthMeasureSpec),
                    resolveSize(suggestedMinimumHeight, heightMeasureSpec)
                )
            }
        }.apply {
            id = R.id.swStripFade
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(Color.TRANSPARENT, fadeColor)
            )
            isVisible = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        host.addView(
            fade,
            FrameLayout.LayoutParams(
                SwStyle.dp(context, SwStyle.STRIP_FADE_DP),
                ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.END or Gravity.TOP
            )
        )
        addView(host, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        track = FrameLayout(context).apply {
            id = R.id.swStripTrack
            background = SwStyle.rounded(
                context, SwStyle.color(context, R.color.tok_line), radiusDp = 1f
            )
            visibility = INVISIBLE
        }
        thumb = View(context).apply {
            id = R.id.swStripThumb
            background = SwStyle.rounded(
                context, SwStyle.color(context, R.color.tok_hairline_functional), radiusDp = 1f
            )
        }
        track.addView(
            thumb,
            FrameLayout.LayoutParams(SwStyle.dp(context, 12f), ViewGroup.LayoutParams.MATCH_PARENT)
        )
        addView(
            track,
            LayoutParams(LayoutParams.MATCH_PARENT, SwStyle.dp(context, SwStyle.STRIP_INDICATOR_DP))
                .apply {
                    topMargin = SwStyle.dp(context, 4f)
                    if (kind == Kind.CHIPS) {
                        marginStart = SwStyle.dp(context, SwStyle.RAIL_DP)
                        marginEnd = SwStyle.dp(context, SwStyle.RAIL_DP)
                    }
                }
        )

        scroller.setOnScrollChangeListener { _, _, _, _, _ -> refresh() }
        scroller.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> refresh() }
        post { refresh() }
    }

    /**
     * Rebinds whichever variant this strip is (tool items or chip items). The typed helpers
     * [updateTools] / [updateChips] remain available; this overload exists so a host that keeps
     * a `List<*>` can rebind without an unchecked cast at the call site.
     */
    fun update(items: List<*>): SwToolStrip = apply {
        when (kind) {
            Kind.TOOLS -> updateTools(items.filterIsInstance<ToolItem>())
            Kind.CHIPS -> updateChips(items.filterIsInstance<ChipItem>())
        }
    }

    /** Rebinds the strip with a fresh list of tool cells, keeping the scroll position. */
    fun updateTools(items: List<ToolItem>): SwToolStrip = apply {
        if (kind != Kind.TOOLS) return@apply
        // Stamp updates selection/availability while editing. Keeping the existing action
        // views avoids losing the focused cell or moving to a different group on each repaint.
        val sameTools = wholeToolPages && items.size == boundTools.size && items.indices.all { i ->
            val old = boundTools[i]
            val new = items[i]
            old.icon == new.icon && old.label == new.label && old.pro == new.pro
        }
        boundTools = items.toList()
        if (sameTools) {
            items.forEachIndexed { i, item -> paintExistingTool(content.getChildAt(i), item) }
            return@apply
        }
        content.removeAllViews()
        items.forEach { item ->
            content.addView(
                toolCell(item),
                LayoutParams(SwStyle.dp(context, SwStyle.STRIP_CELL_DP), LayoutParams.WRAP_CONTENT)
            )
        }
        requestLayout()
        post { refresh() }
    }

    /** Rebinds the strip with a fresh list of action chips. */
    fun updateChips(items: List<ChipItem>): SwToolStrip = apply {
        if (kind != Kind.CHIPS) return@apply
        content.removeAllViews()
        items.forEachIndexed { index, item ->
            content.addView(
                chipCell(item),
                LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                    if (index != items.lastIndex) marginEnd = SwStyle.dp(context, 8f)
                }
            )
        }
        requestLayout()
        post { refresh() }
    }

    /** Non-destructive navigation. A result can opt into complete, measured action pages. */
    fun enableActionPaging(wholeActions: Boolean = false, chooserTitleRes: Int = 0) {
        if (kind != Kind.CHIPS || pager != null) return
        chooserTitle = chooserTitleRes
        wholeActionPages = wholeActions
        attachPager()
    }

    /** Sign uses fixed-width whole tool groups; ordinary tool strips remain swipe-only. */
    fun enableWholeToolPaging(chooserTitleRes: Int = 0) {
        if (kind != Kind.TOOLS || pager != null) return
        chooserTitle = chooserTitleRes
        wholeToolPages = true
        attachPager()
    }

    private fun attachPager() {
        val host = scroller.parent as FrameLayout
        val size = SwStyle.dp(context, SwStyle.TOUCH_MIN_DP)
        val arrow = ImageView(context).apply {
            setImageResource(if (chooserTitle != 0) R.drawable.ic_sym_more_horiz else R.drawable.ic_sym_chevron_right)
            imageTintList = ColorStateList.valueOf(SwStyle.color(context, R.color.tok_accent))
            scaleType = ImageView.ScaleType.FIT_CENTER
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val cue = SwStyle.text(context, SwType.CAPTION_SP,
            SwStyle.color(context, R.color.tok_accent), bold = true, metadata = true).apply {
            id = R.id.museResultRailCue
            text = context.getString(R.string.muse_actions_more_label)
            gravity = Gravity.CENTER
            maxLines = 1
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val position = SwStyle.text(context, SwType.CAPTION_SP,
            SwStyle.color(context, R.color.tok_text), bold = true, metadata = true).apply {
            id = if (wholeToolPages) R.id.stampToolRailPosition else R.id.museResultRailPosition
            gravity = Gravity.CENTER
            maxLines = 1
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val button = LinearLayout(context).apply {
            id = if (wholeToolPages) R.id.stampToolRailPager else R.id.museResultRailPager
            orientation = VERTICAL
            gravity = Gravity.CENTER
            minimumHeight = size
            isVisible = false
            background = SwStyle.rounded(context, SwStyle.color(context, R.color.tok_surface_2),
                12f, SwStyle.color(context, R.color.tok_hairline_functional))
            foreground = SwStyle.pressRipple(context, 12f)
            setOnFocusChangeListener { v, focused ->
                v.foreground = if (focused) SwStyle.focusOutline(context, 12f)
                    else SwStyle.pressRipple(context, 12f)
            }
            SwStyle.asButton(this)
            if (chooserTitle != 0) {
                contentDescription = context.getString(chooserTitle)
                val glyph = SwStyle.dp(context, 20f)
                addView(arrow, LayoutParams(glyph, glyph))
                // An icon stays usable at very large type; its full spoken name never shrinks.
                if (resources.configuration.fontScale <= 1.3f) {
                    addView(cue, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
                }
            } else if (wholeActionPages) {
                addView(cue, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            } else {
                val glyph = SwStyle.dp(context, 16f)
                addView(arrow, LayoutParams(glyph, glyph))
            }
            if (chooserTitle == 0) addView(position, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            setOnClickListener {
                if (chooserTitle != 0) {
                    showActionChooser()
                    return@setOnClickListener
                }
                val rtl = scroller.layoutDirection == View.LAYOUT_DIRECTION_RTL
                val direction = if (rtl) -1 else 1
                val maxX = railScrollRange()
                val x = if (scroller.canScrollHorizontally(direction)) {
                    if (wholeActionPages || wholeToolPages) {
                        val step = pagerStep()
                        val offset = if (rtl) maxX - scroller.scrollX else scroller.scrollX
                        val next = ((offset.coerceAtLeast(0) / step + 1) * step).coerceAtMost(maxX)
                        if (rtl) maxX - next else next
                    } else {
                        (scroller.scrollX + direction * pagerStep()).coerceIn(0, maxX)
                    }
                } else if (rtl) maxX else 0
                scroller.scrollTo(x, 0)
                syncPager()
            }
        }
        pager = ActionPager(button, arrow, cue, position)
        // Results show two real lines. Let both set the height at the existing font size;
        // a fixed 48dp cuts the lower line's Hindi font metrics on compact screens.
        // Keep the 48dp width so rail page boundaries and swipe thresholds do not move.
        val height = if (chooserTitle != 0 || wholeActionPages || (wholeToolPages && resources.configuration.fontScale > 1.3f))
            LayoutParams.WRAP_CONTENT else size
        host.addView(button, FrameLayout.LayoutParams(size, height, Gravity.END or Gravity.CENTER_VERTICAL))
        host.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> syncPager() }
        post { syncPager() }
    }

    /** Every action is one selection away, even if its full-size cell is outside the viewport.
     * Read the live cells on each open: export labels, availability and editor selection change.
     * The original view dispatches the action, so file checks and confirmations are not copied. */
    private fun showActionChooser() {
        lateinit var sheet: SwSheet
        val rows = LinearLayout(context).apply { orientation = VERTICAL }
        for (index in 0 until content.childCount) {
            val source = content.getChildAt(index)
            if (source.visibility != View.VISIBLE) continue
            val title = source.contentDescription ?: continue
            val on = source.isEnabled && source.isClickable
            val ink = SwStyle.color(context, if (source.isSelected) R.color.tok_accent else R.color.tok_text)
            val label = source.findViewById<TextView>(R.id.swStripLabel)
            val tint = label?.currentTextColor ?: ink
            val row = SwStyle.text(context, SwType.BODY_SP, tint, bold = source.isSelected).apply {
                id = source.id
                text = title
                gravity = Gravity.CENTER_VERTICAL or Gravity.START
                minimumHeight = SwStyle.dp(context, SwStyle.TOUCH_MIN_DP)
                val pad = SwStyle.dp(context, 12f)
                setPaddingRelative(pad, pad / 2, pad, pad / 2)
                val drawable = (source.findViewById<ImageView>(if (kind == Kind.TOOLS)
                    R.id.swStripIcon else R.id.swChipIcon))?.drawable?.constantState?.newDrawable()?.mutate()
                if (drawable != null) {
                    val edge = SwStyle.dp(context, 22f)
                    drawable.setBounds(0, 0, edge, edge)
                    drawable.setTint(tint)
                    setCompoundDrawablesRelative(drawable, null, null, null)
                    compoundDrawablePadding = pad
                }
                isSelected = source.isSelected
                if (isSelected) background = SwStyle.rounded(context,
                    SwStyle.color(context, R.color.tok_accent_soft), 8f)
                isEnabled = on
                alpha = if (on) 1f else 0.45f
                isFocusable = on
                foreground = SwStyle.pressRipple(context, 8f)
                SwStyle.asButton(this)
                setOnClickListener {
                    if (source.parent === content && source.isEnabled && source.isClickable) {
                        sheet.dismiss()
                        source.performClick()
                    }
                }
                isClickable = on
            }
            rows.addView(row, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        val body = androidx.core.widget.NestedScrollView(context).apply { addView(rows) }
        sheet = SwSheet.builder(context).setTitle(chooserTitle).setContent(body).build()
        // The sheet must not open an unprotected window on a protected document.
        val activity = context as? android.app.Activity
        if (activity != null && (activity.window.attributes.flags and
                android.view.WindowManager.LayoutParams.FLAG_SECURE) != 0) sheet.secure()
        sheet.show()
    }

    private fun railScrollRange(): Int = (content.width - scroller.width).coerceAtLeast(0)

    private fun pagerStep(): Int =
        (scroller.width - if (wholeActionPages || wholeToolPages) 0 else SwStyle.dp(context, 16f))
            .coerceAtLeast(1)

    private fun fitPager(hostWidth: Int): Boolean {
        if (pager == null || hostWidth <= 0) return false
        if (wholeActionPages) return fitWholeActionPages(hostWidth)
        if (wholeToolPages) return fitWholeToolPages(hostWidth)
        return reservePagerSpace(content.measuredWidth > hostWidth + 2)
    }

    private fun reservePagerSpace(overflow: Boolean): Boolean {
        val button = pager?.control ?: return false
        val space = if (overflow) SwStyle.dp(context, SwStyle.TOUCH_MIN_DP) else 0
        var changed = button.isVisible != overflow
        button.isVisible = overflow
        for (view in listOf(scroller, fade)) {
            val params = view.layoutParams as FrameLayout.LayoutParams
            if (params.marginEnd != space) {
                params.marginEnd = space
                view.layoutParams = params
                changed = true
            }
        }
        return changed
    }

    /**
     * Lay out the same chip views in contiguous logical groups. Spaces between groups are
     * real margins, so no interactive or accessibility node is masked to hide a clipped label.
     * The scroller still owns physical dragging and focus scrolling; the pager uses group edges.
     */
    private fun fitWholeActionPages(hostWidth: Int): Boolean {
        val gap = SwStyle.dp(context, 8f)
        val target = SwStyle.dp(context, SwStyle.TOUCH_MIN_DP)
        val widths = IntArray(content.childCount) { intrinsicChipWidth(content.getChildAt(it) as LinearLayout) }
        val overflow = widths.isNotEmpty() && widths.sum() + widths.size * gap > hostWidth
        var changed = reservePagerSpace(overflow)
        val viewport = (hostWidth - if (overflow) target else 0).coerceAtLeast(1)
        val endInset = gap.coerceAtMost((viewport - target).coerceAtLeast(0))
        val budget = (viewport - endInset).coerceAtLeast(1)
        val assigned = IntArray(widths.size) { i ->
            if (overflow) widths[i].coerceAtMost(budget) else widths[i]
        }
        val after = IntArray(widths.size) { if (it < widths.lastIndex) gap else 0 }
        var used = 0
        if (overflow) {
            assigned.forEachIndexed { i, width ->
                if (used > 0 && used + gap + width > budget) {
                    after[i - 1] = viewport - used
                    used = 0
                }
                used += (if (used == 0) 0 else gap) + width
            }
        }
        val tail = if (overflow && used > 0) viewport - used else gap
        if (content.paddingEnd != tail) {
            content.setPaddingRelative(0, 0, tail, 0)
            changed = true
        }
        widths.indices.forEach { i ->
            val cell = content.getChildAt(i)
            val lp = cell.layoutParams as LayoutParams
            val width = if (overflow) assigned[i] else LayoutParams.WRAP_CONTENT
            if (lp.width != width || lp.marginEnd != after[i]) {
                lp.width = width
                lp.marginEnd = after[i]
                cell.layoutParams = lp
                changed = true
            }
            val label = cell.findViewById<TextView>(R.id.swStripLabel)
            val lines = if (widths[i] > assigned[i]) Int.MAX_VALUE else 1
            if (label.maxLines != lines) {
                label.setHorizontallyScrolling(false)
                label.maxLines = lines
                changed = true
            }
        }
        if (changed && !wholePageReflowPending) {
            // While measuring, the last laid-out widths and offset still describe the old groups.
            val oldRange = railScrollRange()
            val rtl = scroller.layoutDirection == View.LAYOUT_DIRECTION_RTL
            val oldOffset = if (rtl) oldRange - scroller.scrollX else scroller.scrollX
            wholePageBeforeReflow = scroller.width.takeIf { it > 0 }?.let {
                oldOffset.coerceIn(0, oldRange) / it
            }
            wholePageReflowPending = true
        }
        return changed
    }

    /**
     * Keep real 72dp tool cells. Empty space at each group edge is a layout margin, not
     * a mask over the next button. Direct swipe and keyboard scrolling still work; only
     * the explicit pager promises navigation to group boundaries.
     */
    private fun fitWholeToolPages(hostWidth: Int): Boolean {
        val cellWidth = SwStyle.dp(context, if (resources.configuration.fontScale > 1.5f) 108f else SwStyle.STRIP_CELL_DP)
        val target = SwStyle.dp(context, SwStyle.TOUCH_MIN_DP)
        val count = content.childCount
        val overflow = count * cellWidth > hostWidth
        var changed = reservePagerSpace(overflow)
        val viewport = (hostWidth - if (overflow) target else 0).coerceAtLeast(1)
        val perGroup = (viewport / cellWidth).coerceAtLeast(1)
        val tail = if (overflow) {
            (viewport - ((count - 1) % perGroup + 1) * cellWidth).coerceAtLeast(0)
        } else 0
        if (content.paddingEnd != tail) {
            content.setPaddingRelative(0, 0, tail, 0)
            changed = true
        }
        for (i in 0 until count) {
            val cell = content.getChildAt(i)
            val params = cell.layoutParams as LayoutParams
            val after = if (overflow && i < count - 1 && (i + 1) % perGroup == 0) {
                (viewport - perGroup * cellWidth).coerceAtLeast(0)
            } else 0
            if (params.marginEnd != after || params.width != cellWidth) {
                params.width = cellWidth
                params.marginEnd = after
                cell.layoutParams = params
                changed = true
            }
        }
        if (changed && !wholePageReflowPending) {
            val oldRange = railScrollRange()
            val rtl = scroller.layoutDirection == View.LAYOUT_DIRECTION_RTL
            val offset = if (rtl) oldRange - scroller.scrollX else scroller.scrollX
            wholePageBeforeReflow = scroller.width.takeIf { it > 0 }?.let {
                offset.coerceIn(0, oldRange) / it
            }
            wholePageReflowPending = true
        }
        return changed
    }

    private fun realignWholePagesAfterLayout() {
        if (!wholePageReflowPending || scroller.width <= 0) return
        wholePageReflowPending = false
        val oldPage = wholePageBeforeReflow
        wholePageBeforeReflow = null
        val rtl = scroller.layoutDirection == View.LAYOUT_DIRECTION_RTL
        val range = railScrollRange()
        val actual = if (rtl) range - scroller.scrollX else scroller.scrollX
        val step = pagerStep()
        // If a chip itself owns keyboard focus, keep it on screen across the reflow instead.
        var focused = content.findFocus()
        while (focused != null && focused !== content && focused.parent !== content) {
            focused = focused.parent as? View
        }
        val focusPage = focused?.takeIf { it.parent === content }?.let {
            (if (rtl) content.width - it.right else it.left) / step
        }
        val page = focusPage ?: oldPage ?: (actual.coerceIn(0, range) / step)
        val aligned = (page * step).coerceIn(0, range)
        scroller.scrollTo(if (rtl) range - aligned else aligned, 0)
        syncPager()
    }

    private fun intrinsicChipWidth(chip: LinearLayout): Int {
        var width = chip.paddingStart + chip.paddingEnd
        for (i in 0 until chip.childCount) {
            val part = chip.getChildAt(i)
            if (part.visibility == GONE) continue
            val p = part.layoutParams as LayoutParams
            val body = if (p.width >= 0) p.width
            else if (part is TextView) {
                kotlin.math.ceil(android.text.Layout.getDesiredWidth(part.text, part.paint).toDouble()).toInt() +
                    part.compoundPaddingStart + part.compoundPaddingEnd + 2
            } else part.measuredWidth
            width += maxOf(body, part.minimumWidth) + p.marginStart + p.marginEnd
        }
        return maxOf(chip.minimumWidth, width)
    }

    private fun syncPager() {
        if (chooserTitle != 0) return // The chooser is not a document or tool page.
        val indicator = pager?.takeIf { it.control.isVisible } ?: return
        val rtl = scroller.layoutDirection == View.LAYOUT_DIRECTION_RTL
        val next = scroller.canScrollHorizontally(if (rtl) -1 else 1)
        indicator.arrow.scaleX = if (next != rtl) 1f else -1f
        val label = context.getString(
            if (wholeToolPages) {
                if (next) R.string.stamp_next_tool_group else R.string.stamp_first_tool_group
            } else if (next) R.string.muse_next_actions else R.string.muse_first_actions
        )
        if (indicator.control.contentDescription != label) indicator.control.contentDescription = label
        if (wholeActionPages) {
            val word = context.getString(if (next) R.string.muse_actions_more_label else R.string.muse_actions_start_label)
            if (indicator.cue.text != word) indicator.cue.text = word
        }

        val range = railScrollRange()
        if (range == 0) return
        val step = pagerStep()
        val groupCount = 2 + (range - 1) / step
        val offset = (if (rtl) range - scroller.scrollX else scroller.scrollX).coerceIn(0, range)
        // Swiping or keyboard navigation can also change the position. Report the
        // real rail viewport, never an index that advances merely because of a tap.
        val group = if (offset == range) groupCount else 1 + offset / step
        val position = context.getString(R.string.page_indicator, group, groupCount).let {
            if (wholeToolPages && resources.configuration.fontScale > 1.3f) it.replace(" ", "") else it
        }
        if (indicator.position.text != position) {
            indicator.position.text = position
            ViewCompat.setStateDescription(indicator.control,
                context.getString(
                    if (wholeToolPages) R.string.stamp_tool_group_position else R.string.muse_action_group,
                    group, groupCount
                )
            )
        }
    }

    /** Recomputes the edge fade and the scroll indicator (also called on every scroll). */
    fun refresh(): SwToolStrip = apply {
        syncPager()
        val child = scroller.getChildAt(0) ?: return@apply
        val viewport = scroller.width - scroller.paddingLeft - scroller.paddingRight
        val contentWidth = child.width
        if (viewport <= 0 || contentWidth <= 0) return@apply
        val more = contentWidth > viewport + 2
        val scroll = kotlin.math.abs(scroller.scrollX)
        val atEnd = scroll + viewport >= contentWidth - 2
        // Whole groups have an explicit navigation control and no art over their labels.
        fade.isVisible = !wholeActionPages && !wholeToolPages && more && !atEnd
        track.visibility = if (more) VISIBLE else INVISIBLE
        val trackWidth = track.width
        if (trackWidth > 0) {
            val thumbWidth = maxOf(
                SwStyle.dp(context, 12f),
                (viewport.toFloat() / contentWidth * trackWidth).toInt()
            ).coerceAtMost(trackWidth)
            val maxLeft = (trackWidth - thumbWidth).coerceAtLeast(0)
            val progress = if (contentWidth > viewport) {
                scroll.toFloat() / (contentWidth - viewport)
            } else {
                0f
            }
            val params = thumb.layoutParams as FrameLayout.LayoutParams
            params.width = thumbWidth
            params.leftMargin = (maxLeft * progress).toInt()
            thumb.layoutParams = params
        }
    }

    private fun toolCell(item: ToolItem): View {
        val accent = SwStyle.color(context, R.color.tok_accent)
        val labelInk = if (item.selected) accent else SwStyle.color(context, R.color.tok_text_2)

        val column = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            minimumHeight = SwStyle.dp(context, 68f)
            setPadding(0, SwStyle.dp(context, 6f), 0, SwStyle.dp(context, 4f))
        }

        val plate = FrameLayout(context).apply {
            id = R.id.swStripPlate
            if (item.selected) {
                background = SwStyle.rounded(context, SwStyle.color(context, R.color.tok_accent_soft), 14f)
            }
        }
        plate.addView(
            ImageView(context).apply {
                id = R.id.swStripIcon
                setImageResource(item.icon)
                imageTintList = ColorStateList.valueOf(accent)
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            },
            FrameLayout.LayoutParams(
                SwStyle.dp(context, 24f), SwStyle.dp(context, 24f), Gravity.CENTER
            )
        )
        column.addView(
            plate,
            LayoutParams(
                SwStyle.dp(context, SwStyle.STRIP_PLATE_WIDTH_DP),
                SwStyle.dp(context, SwStyle.STRIP_PLATE_HEIGHT_DP)
            )
        )

        val label = SwStyle.text(context, SwType.CAPTION_SP, labelInk, bold = true).apply {
            id = R.id.swStripLabel
            typeface = SwType.semibold(context)
            text = item.label
            gravity = Gravity.CENTER
            maxLines = 2
            ellipsize = null
            hyphenationFrequency = android.text.Layout.HYPHENATION_FREQUENCY_NONE
            //noinspection WrongConstant
            breakStrategy = android.graphics.text.LineBreaker.BREAK_STRATEGY_SIMPLE
            setLineSpacing(0f, 1.05f)
            includeFontPadding = com.scanwhirl.app.util.AppLanguage.showingHindi(context)
        }
        column.addView(
            label,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = SwStyle.dp(context, 4f)
            }
        )

        val frame = FrameLayout(context).apply {
            id = R.id.swStripCell
            isEnabled = item.enabled
            isSelected = item.selected
            isFocusable = true
            minimumHeight = SwStyle.dp(context, SwStyle.TOUCH_MIN_DP)
            alpha = if (item.enabled) 1f else 0.4f
            setOnClickListener { if (isEnabled) item.onClick() }
            isClickable = item.enabled
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            contentDescription = if (item.pro) {
                "${item.label}, ${context.getString(R.string.badge_pro)}"
            } else {
                item.label
            }
        }
        SwStyle.asButton(frame)
        frame.addView(
            column,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        if (item.pro) {
            frame.addView(
                SwStyle.proBadge(context).apply {
                    id = R.id.swStripPro
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                },
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP or Gravity.END
                ).apply {
                    topMargin = SwStyle.dp(context, 2f)
                    rightMargin = SwStyle.dp(context, 8f)
                }
            )
        }
        column.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        return frame
    }

    private fun paintExistingTool(cell: View, item: ToolItem) {
        val accent = SwStyle.color(context, R.color.tok_accent)
        cell.isEnabled = item.enabled
        cell.isSelected = item.selected
        cell.alpha = if (item.enabled) 1f else 0.4f
        cell.setOnClickListener { if (cell.isEnabled) item.onClick() }
        cell.isClickable = item.enabled
        cell.findViewById<View>(R.id.swStripPlate).background = if (item.selected) {
            SwStyle.rounded(context, SwStyle.color(context, R.color.tok_accent_soft), 14f)
        } else null
        cell.findViewById<TextView>(R.id.swStripLabel).setTextColor(
            if (item.selected) accent else SwStyle.color(context, R.color.tok_text_2)
        )
    }

    private fun chipCell(item: ChipItem): View {
        val ink = SwStyle.color(
            context,
            when {
                item.primary -> R.color.tok_on_accent
                item.selected -> R.color.tok_accent
                else -> R.color.tok_text
            }
        )
        val chip = LinearLayout(context).apply {
            id = R.id.swStripCell
            orientation = HORIZONTAL
            gravity = Gravity.CENTER
            isEnabled = item.enabled
            isSelected = item.selected
            isFocusable = true
            minimumHeight = SwStyle.dp(context, SwStyle.TOUCH_MIN_DP)
            minimumWidth = SwStyle.dp(context, SwStyle.TOUCH_MIN_DP)
            contentDescription = if (item.pro) {
                "${item.label}, ${context.getString(R.string.badge_pro)}"
            } else {
                item.label
            }
            setOnClickListener { if (isEnabled) item.onClick() }
            isClickable = item.enabled
            alpha = if (item.enabled) 1f else 0.4f
        }
        SwStyle.asButton(chip)
        val vertical = SwStyle.dp(context, 2f)
        chip.background = InsetDrawable(chipFace(item), 0, vertical, 0, vertical)
        chip.setPadding(SwStyle.dp(context, 14f), 0, SwStyle.dp(context, 14f), 0)
        chip.foreground = SwStyle.pressRipple(context, 12f)
        // The 44dp visual chip keeps its full 48dp tap box.

        item.icon?.let { iconRes ->
            chip.addView(
                ImageView(context).apply {
                    id = R.id.swChipIcon
                    setImageResource(iconRes)
                    imageTintList = ColorStateList.valueOf(
                        if (item.primary) {
                            SwStyle.color(context, R.color.tok_on_accent)
                        } else {
                            SwStyle.color(context, R.color.tok_accent)
                        }
                    )
                    scaleType = ImageView.ScaleType.CENTER_INSIDE
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                },
                LayoutParams(SwStyle.dp(context, 20f), SwStyle.dp(context, 20f)).apply {
                    marginEnd = SwStyle.dp(context, 8f)
                }
            )
        }
        val label = SwStyle.text(context, SwType.LABEL_SP, ink, bold = true).apply {
            id = R.id.swStripLabel
            typeface = SwType.bold(context)
            text = item.label
            maxLines = 1
            ellipsize = null
            includeFontPadding = com.scanwhirl.app.util.AppLanguage.showingHindi(context)
        }
        chip.addView(label, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        if (item.pro) {
            chip.addView(
                SwStyle.proBadge(context).apply {
                    id = R.id.swStripPro
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                },
                LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = SwStyle.dp(context, 6f) }
            )
        }
        return chip
    }

    private fun chipFace(item: ChipItem): android.graphics.drawable.Drawable {
        val face = when {
            item.primary -> SwStyle.rounded(
                context, SwStyle.color(context, R.color.tok_accent), SwStyle.RADIUS_CONTROL_DP
            )
            item.selected -> SwStyle.rounded(
                context,
                SwStyle.color(context, R.color.tok_accent_soft),
                SwStyle.RADIUS_CONTROL_DP,
                stroke = SwStyle.color(context, R.color.tok_accent)
            )
            else -> SwStyle.gradient(
                context,
                SwStyle.color(context, R.color.tok_surface_2),
                SwStyle.color(context, R.color.tok_surface),
                SwStyle.RADIUS_CONTROL_DP,
                stroke = SwStyle.color(context, R.color.tok_hairline_functional)
            )
        }
        return face
    }

    companion object {
        /** The tool variant: 72dp cells with a 48x28dp plate and a 12sp/600 label. */
        fun tools(
            context: Context,
            items: List<ToolItem>,
            fadeColor: Int = SwStyle.color(context, R.color.tok_surface)
        ): SwToolStrip = SwToolStrip(context, Kind.TOOLS, fadeColor).apply { updateTools(items) }

        /** The action variant: 44dp chips with an icon and a 14sp/700 word. */
        fun chips(
            context: Context,
            items: List<ChipItem>,
            fadeColor: Int = SwStyle.color(context, R.color.tok_surface)
        ): SwToolStrip = SwToolStrip(context, Kind.CHIPS, fadeColor).apply { updateChips(items) }
    }
}
