package com.scanwhirl.app.ui.shell

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.RippleDrawable
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.isVisible
import com.scanwhirl.app.R
import com.scanwhirl.app.ui.kit.SwStyle
import com.scanwhirl.app.ui.kit.SwTool
import com.scanwhirl.app.ui.kit.SwType
import com.scanwhirl.app.ui.kit.ToolHost
import com.scanwhirl.app.ui.kit.ToolJob
import com.scanwhirl.app.ui.kit.ToolRegistry
import com.scanwhirl.app.ui.kit.ToolStatus
import com.scanwhirl.app.ui.kit.ToolTile
import com.scanwhirl.app.ui.kit.TrustPill
import com.scanwhirl.app.ui.kit.launchTool

/**
 * Browse is a ruled index on a modern phone and a contained grid on the compatibility floor.
 * A job, its rule and real tool targets remain in reading order; word wrap, 48dp targets and the
 * truthful Pro badge use the same grid contract. Each tool launches through [ToolHost.launchTool].
 *
 * Every tool the catalogue ships appears exactly once: membership comes from
 * [ToolRegistry.jobs], and there is no "Recent tools" card any more (1.3.1's Recent card
 * repeated "Form photo" under two names, which the founder rejected). Search shows ranked,
 * full-width commands under the same job headings; the browse and no-match layouts remain.
 */
class ToolsHubScreen(
    private val context: Context,
    private val host: ToolHost
) : LinearLayout(context) {

    val searchInput: EditText
    private lateinit var clearButton: ImageButton
    private lateinit var searchBox: LinearLayout
    val body: LinearLayout
    private val compactCatalogue get() = resources.configuration.screenWidthDp in 1 until 360
    private val desk get() = OverhaulShellChrome.hasDeskWidth(context)
    private var packetEntry: (() -> Unit)? = null

    /** The owner supplies a real destination. Null means there is no visible entry at all. */
    fun setPacketEntry(action: (() -> Unit)?) {
        if (packetEntry === action) return
        packetEntry = action
        render(searchInput.text?.toString().orEmpty())
    }

    init {
        orientation = VERTICAL

        val bar = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val pad = SwStyle.dp(context, SwStyle.RAIL_DP)
            setPadding(pad, SwStyle.dp(context, 6f), pad, SwStyle.dp(context, 2f))
            minimumHeight = SwStyle.dp(context, SwStyle.HEADER_HEIGHT_DP)
        }
        if (desk) {
            val size = SwStyle.dp(context, 24f)
            bar.addView(ImageView(context).apply {
                setImageResource(R.drawable.ic_proofline_tools)
                imageTintList = OverhaulShellChrome.iconTint(context)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LayoutParams(size, size).apply { marginEnd = SwStyle.dp(context, 10f) })
        }
        bar.addView(
            SwStyle.text(context, SwType.TITLE_SP, SwStyle.color(context, R.color.tok_text), bold = true).apply {
                text = context.getString(R.string.tools_title)
                typeface = SwType.extraBold(context)
                maxLines = 2
            },
            LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        )
        bar.addView(TrustPill.allOffline(context))
        addView(bar)

        val box = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = if (desk) OverhaulShellChrome.quietRail(context) else SwStyle.rounded(
                context,
                SwStyle.color(context, R.color.tok_surface_2),
                radiusDp = SwStyle.RADIUS_CONTROL_DP,
                stroke = SwStyle.color(context, R.color.tok_line)
            )
            setPadding(SwStyle.dp(context, 16f), 0, SwStyle.dp(context, 16f), 0)
            // 48dp is the minimum, not a cap: at large text the query must not be clipped.
            minimumHeight = SwStyle.dp(context, 48f)
        }
        searchBox = box
        box.addView(
            ImageView(context).apply {
                setImageResource(R.drawable.ic_sym_search)
                imageTintList = ColorStateList.valueOf(SwStyle.color(context, R.color.tok_text_2))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            },
            LayoutParams(SwStyle.dp(context, 22f), SwStyle.dp(context, 22f))
                .apply { marginEnd = SwStyle.dp(context, 12f) }
        )
        searchInput = EditText(context).apply {
            id = R.id.swToolsSearch
            hint = context.getString(R.string.tools_search_hint)
            contentDescription = context.getString(R.string.tools_search_hint)
            setHintTextColor(SwStyle.color(context, R.color.tok_text_2))
            setTextColor(SwStyle.color(context, R.color.tok_text))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            background = null
            isSingleLine = true
            inputType = android.text.InputType.TYPE_CLASS_TEXT
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            setPadding(0, 0, 0, 0)
            minHeight = SwStyle.dp(context, 48f)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    render(s?.toString().orEmpty())
                    if (::clearButton.isInitialized) {
                        clearButton.isVisible = !s.isNullOrBlank()
                    }
                }
            })
        }
        box.addView(searchInput, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        clearButton = SwStyle.iconButton(
            context, R.drawable.ic_sym_close, SwStyle.color(context, R.color.tok_text_2)
        ).apply {
            id = R.id.swToolsClear
            contentDescription = context.getString(R.string.tools_clear_search)
            layoutParams = LayoutParams(SwStyle.dp(context, 48f), SwStyle.dp(context, 48f))
            setPadding(SwStyle.dp(context, 12f), SwStyle.dp(context, 12f), SwStyle.dp(context, 12f), SwStyle.dp(context, 12f))
            isVisible = false
            setOnClickListener {
                searchInput.setText("")
                render("")
                isVisible = false
            }
        }
        box.addView(clearButton)
        addView(
            box,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                val m = SwStyle.dp(context, SwStyle.RAIL_DP)
                setMargins(m, SwStyle.dp(context, 4f), m, SwStyle.dp(context, 8f))
            }
        )

        body = LinearLayout(context).apply {
            id = R.id.swToolsBody
            orientation = VERTICAL
        }
        addView(body, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        render("")
    }

    /** Re-binds after a Free/Pro change; keeps the current search. */
    fun refreshProState() {
        render(searchInput.text?.toString().orEmpty())
    }

    /**
     * Rebuilds the body for [query]; blank shows the seven job cards.
     *
     * W7 states, each distinct and honest:
     *  - blank query, jobs present: the job cards;
     *  - blank query, nothing READY: "no tools available", never "no match";
     *  - query with no hit: the query is echoed, with a Clear search action;
     *  - catalogue failure: "tools could not load" with Try again, never an empty page.
     */
    fun render(query: String) {
        if (::clearButton.isInitialized) clearButton.isVisible = query.isNotBlank()
        body.removeAllViews()
        try {
            renderBody(query)
        } catch (failure: Throwable) {
            // A registry fault must not leave a blank tab that looks like "no tools".
            body.removeAllViews()
            body.addView(
                stateCard(
                    title = context.getString(R.string.w7_tools_error_title),
                    detail = context.getString(R.string.w7_tools_error_body),
                    action = context.getString(R.string.w7_tools_retry),
                    actionTag = TAG_RETRY
                ) { render(query) }
            )
        }
        if (query.isNotBlank()) showResultsFromTop()
    }

    private fun renderBody(query: String) {
        // Only READY tools: a Coming-soon or unshipped entry is never a reachable tile.
        val jobs = catalogue().map { (job, tools) ->
            job to tools.filter { it.status == ToolStatus.READY }
        }.filter { it.second.isNotEmpty() }
        if (query.isBlank()) {
            if (jobs.isEmpty()) {
                body.addView(
                    stateCard(
                        title = context.getString(R.string.w7_tools_empty_title),
                        detail = context.getString(R.string.w7_tools_empty_body)
                    )
                )
                return
            }
            for ((job, tools) in jobs) body.addView(jobCard(job, tools))
            return
        }
        // Browse stays in catalogue order. For search, the best matching tool must also
        // lead its job, and that job must lead the results. Still render each eligible
        // tile only once, under its existing job and with its original route and gate.
        val available = jobs.flatMap { (job, tools) ->
            tools.map { it.id to (job to it) }
        }.toMap()
        val hits = ToolRegistry.search(context, query).mapNotNull { available[it.id] }
        if (hits.isEmpty()) {
            body.addView(
                stateCard(
                    title = context.getString(R.string.tools_no_match, query.trim()),
                    detail = null,
                    action = context.getString(R.string.tools_clear_search),
                    actionTag = TAG_CLEAR_EMPTY
                ) { clearSearch(keepFocus = true) }
            )
            return
        }
        val leadingId = hits.first().second.id
        for ((job, matches) in hits.groupBy { it.first }) {
            body.addView(resultGroup(job, matches.map { it.second }, leadingId))
        }
    }

    /**
     * W7: a query is typed while the person may have scrolled far down the job list. Scrolling
     * to the search field's own row puts the field and its results at the top of the viewport,
     * so the keyboard never leaves the results off screen.
     */
    private fun showResultsFromTop() {
        if (!::searchBox.isInitialized) return
        val top = searchBox.top
        post {
            val scroll = ancestorScroll() ?: return@post
            if (scroll.scrollY != top) scroll.scrollTo(0, top)
        }
    }

    private fun ancestorScroll(): android.widget.ScrollView? {
        var parent = parent
        while (parent != null && parent !is android.widget.ScrollView) parent = parent.parent
        return parent as? android.widget.ScrollView
    }

    /** v2 UI: 03_tools_hub — entering the tab from the nav starts from the full catalogue. */
    fun clearSearch() = clearSearch(keepFocus = false)

    /**
     * Clears the query and shows the jobs again. [keepFocus] is the Clear-search action inside
     * the page (WINNER_SPEC "collapse/clear preserve focus"); entering the tab from the dock
     * must not steal focus or raise the keyboard.
     */
    fun clearSearch(keepFocus: Boolean) {
        searchInput.setText("")
        render("")
        if (::clearButton.isInitialized) clearButton.isVisible = false
        post { ancestorScroll()?.scrollTo(0, 0) }
        if (keepFocus) focusAndAnnounce(searchInput)
    }

    /** The catalogue the hub renders: the registry, or a test's replacement. */
    private fun catalogue(): List<Pair<ToolJob, List<SwTool>>> =
        catalogueSource?.invoke() ?: ToolRegistry.jobs()

    /** One job: its title, hairline and every shipping tile in the equal-width grid. */
    private fun jobCard(job: ToolJob, tools: List<SwTool>): View {
        val card = card()
        // The card remembers its job, so a rebuild keeps its place and tests can find it.
        card.tag = job
        card.addView(jobHeader(context.getString(job.title), job = job))
        card.addView(headRule())
        val packet = if (job == ToolJob.ORGANISE) packetEntry else null
        if (desk && packet != null) card.addView(packetRow(packet))
        val grid = ToolGrid()
        grid.id = R.id.swToolsJobRows
        for (tool in tools) {
            grid.addView(tile(tool), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        // 1.3.0 grid inset: 8dp inside the card, starting 4dp below the divider and ending
        // 12dp below the last label.
        card.addView(
            grid,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                val inset = SwStyle.dp(context, 8f)
                setMargins(inset, SwStyle.dp(context, 4f), inset, SwStyle.dp(context, 12f))
            }
        )
        if (!desk && packet != null) card.addView(packetRow(packet))
        return card
    }

    private fun packetRow(action: () -> Unit): View = LinearLayout(context).apply {
        val gutter = SwStyle.dp(context, 12f)
        val gap = SwStyle.dp(context, 8f)
        val title = context.getString(R.string.proofline_prepare_packet)
        val purpose = context.getString(R.string.proofline_prepare_packet_purpose)
        id = R.id.prooflinePreparePacketAction
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = SwStyle.dp(context, 60f)
        setPadding(gutter, gap, gutter, gap)
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            setMargins(gutter, gap, gutter, gap)
        }
        background = SwStyle.rounded(
            context, OverhaulShellChrome.accentWash(context, R.color.tok_surface, .085f), 10f,
            stroke = SwStyle.color(context, R.color.tok_accent_line)
        )
        foreground = SwStyle.pressRipple(context, 10f)
        contentDescription = "$title. $purpose"
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        isFocusable = true
        isClickable = true
        SwStyle.asButton(this)
        setOnClickListener { if (packetEntry === action && searchInput.text.isNullOrBlank()) action() }
        addView(ImageView(context).apply {
            setImageResource(R.drawable.ic_proofline_inspect)
            imageTintList = OverhaulShellChrome.iconTint(context)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LayoutParams(SwStyle.dp(context, 28f), SwStyle.dp(context, 28f)))
        val words = LinearLayout(context).apply {
            orientation = VERTICAL
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            addView(SwStyle.text(context, 15f, SwStyle.color(context, R.color.tok_text), bold = true).apply {
                text = title
            })
            addView(SwStyle.text(context, 12f, SwStyle.color(context, R.color.tok_text_2)).apply {
                text = purpose
            })
        }
        addView(words, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = gutter })
    }

    /** Search is a decision list, not a partly empty browse grid. Preserve its job order and IDs. */
    private fun resultGroup(job: ToolJob, tools: List<SwTool>, leadingId: String): View =
        LinearLayout(context).apply {
            tag = job
            orientation = VERTICAL
            val gutter = SwStyle.dp(context, SwStyle.RAIL_DP)
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                setMargins(gutter, 0, gutter, SwStyle.dp(context, 8f))
            }
            addView(jobHeader(context.getString(job.title), searchResult = true))
            addView(LinearLayout(context).apply {
                id = R.id.swToolsJobRows
                orientation = VERTICAL
                tools.forEachIndexed { index, tool ->
                    addView(
                        tile(tool, searchResult = true, leadingMatch = tool.id == leadingId),
                        LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                            if (index > 0) topMargin = SwStyle.dp(context, 4f)
                        }
                    )
                }
            }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }

    /** Use a second line only where nearby intents are easy to confuse. */
    private fun resultPurpose(tool: SwTool): String? = when (tool.id) {
        "id_card" -> context.getString(R.string.tools_search_purpose_id_card)
        "redact" -> context.getString(R.string.tools_search_purpose_hide_info)
        "pages_by_range" -> context.getString(R.string.tools_search_purpose_split_extract)
        else -> null
    }

    private fun tile(
        tool: SwTool, searchResult: Boolean = false, leadingMatch: Boolean = false
    ): ToolTile = ToolTile(context).apply {
        host = this@ToolsHubScreen.host
        bind(tool)
        // bind() keeps the one launch path and the original entitlement/Pro badge.
        if (searchResult) asSearchResult(resultPurpose(tool), leadingMatch) else asHubTile()
        if (desk && !searchResult) {
            restyleHubWell(OverhaulShellChrome.accentWash(context, R.color.tok_surface, .085f))
        }
        iconView.setImageResource(OverhaulShellChrome.toolGlyph(tool))
        // The hub renders READY tools only, so it has no Soon placeholder, even as a hidden node.
        (soonTag.parent as? ViewGroup)?.removeView(soonTag)
        // One focus stop, full tool name + Pro from bind(), not separate icon/label/badge nodes.
        (getChildAt(0) as ViewGroup).importantForAccessibility =
            View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(
                host: View, info: android.view.accessibility.AccessibilityNodeInfo
            ) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = android.widget.Button::class.java.name
            }
        }
    }

    /**
     * The equal-width 1.3.0 tile grid.
     *
     * Five columns at 360dp and at 412dp, even in a partly filled row: cells pack from the
     * start and unused cells stay empty (a two-tool job keeps the same 62.4dp cells as a
     * five-tool job). The grid inset is 8dp on each side and columns are separated by a 4dp
     * gap, so the cell is `(inner - 4 * gap) / 5`: 62.4dp at 360, 72.8dp at 412. A row is as
     * tall as its tallest tile and rows are 12dp apart; the last row stays left-aligned.
     * Children stay in row-major order for TalkBack.
     */
    inner class ToolGrid : ViewGroup(context) {
        var columnCount: Int = GRID_COLUMNS
            private set
        private var columnWidth = 0
        private var rowHeights: List<Int> = emptyList()
        private val columnGap = SwStyle.dp(context, 4f)
        private val rowGap = SwStyle.dp(context, 12f)

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val available = MeasureSpec.getSize(widthMeasureSpec)
            // 1.3.0's five columns at 360/412dp. The legacy 320dp leg keeps four: a 54dp cell
            // cannot hold "Watermark" at 13sp, and the design forbids a mid-word cut.
            columnCount = columnsFor(
                available / resources.displayMetrics.density,
                resources.configuration.fontScale
            )
            columnWidth = maxOf(0, (available - columnGap * (columnCount - 1)) / columnCount)
            val heights = MutableList(0) { 0 }
            for (index in 0 until childCount) {
                val child = getChildAt(index)
                child.measure(
                    MeasureSpec.makeMeasureSpec(columnWidth, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
                )
                val row = index / columnCount
                if (row == heights.size) heights += 0
                heights[row] = maxOf(heights[row], child.measuredHeight)
            }
            rowHeights = heights
            val gaps = rowGap * maxOf(0, heights.size - 1)
            setMeasuredDimension(available, heights.sum() + gaps)
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            var y = 0
            for (row in rowHeights.indices) {
                val height = rowHeights[row]
                for (column in 0 until columnCount) {
                    val index = row * columnCount + column
                    if (index >= childCount) break
                    val x = column * (columnWidth + columnGap)
                    // The tile fills its cell: the whole cell is the ripple and the touch target.
                    getChildAt(index).layout(x, y, x + columnWidth, y + height)
                }
                y += height + rowGap
            }
        }
    }

    /**
     * A page state that is not a list of tools: nothing READY, no search hit, or a catalogue
     * failure. Title first, then why, then one action when the person can do something.
     */
    private fun stateCard(
        title: String,
        detail: String?,
        action: String? = null,
        actionTag: String? = null,
        onAction: (() -> Unit)? = null
    ): View {
        val card = card()
        card.setPadding(
            SwStyle.dp(context, 16f), SwStyle.dp(context, 16f),
            SwStyle.dp(context, 16f), SwStyle.dp(context, 16f)
        )
        card.addView(
            SwStyle.text(context, 16f, SwStyle.color(context, R.color.tok_text)).apply {
                id = R.id.swToolsEmpty
                typeface = SwType.semibold(context)
                text = title
                androidx.core.view.ViewCompat.setAccessibilityHeading(this, true)
            }
        )
        if (detail != null) {
            card.addView(
                SwStyle.text(context, 14f, SwStyle.color(context, R.color.tok_text_2)).apply {
                    text = detail
                    setPadding(0, SwStyle.dp(context, 6f), 0, 0)
                }
            )
        }
        if (action != null && onAction != null) {
            val button = SwStyle.text(
                context, 15f, SwStyle.color(context, R.color.tok_accent), bold = true
            ).apply {
                text = action
                gravity = Gravity.CENTER
                minimumHeight = SwStyle.dp(context, 48f)
                isClickable = true
                isFocusable = true
                tag = actionTag
                setPadding(
                    SwStyle.dp(context, 12f), SwStyle.dp(context, 8f),
                    SwStyle.dp(context, 12f), SwStyle.dp(context, 8f)
                )
                background = SwStyle.rounded(context, android.graphics.Color.TRANSPARENT, radiusDp = 12f)
                foreground = RippleDrawable(
                    ColorStateList.valueOf(SwStyle.color(context, R.color.tok_accent_soft)),
                    null,
                    SwStyle.rounded(context, SwStyle.color(context, R.color.tok_text), radiusDp = 12f)
                )
                setOnClickListener { onAction() }
            }
            card.addView(
                button,
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    topMargin = SwStyle.dp(context, 8f)
                }
            )
        }
        return card
    }

    /** Modern jobs share the shell's open index; compact jobs keep a stronger group boundary. */
    private fun card(): LinearLayout = LinearLayout(context).apply {
        orientation = VERTICAL
        // Full-width modern jobs form one ruled index, not a nested stack of outlined cards.
        background = if (desk) null else SwStyle.card(context)
        setPadding(0, 0, 0, 0)
        val gutter = SwStyle.dp(context, SwStyle.RAIL_DP)
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            setMargins(gutter, 0, gutter, SwStyle.dp(context, if (compactCatalogue) 8f else 12f))
        }
    }

    /** One real heading per job. The small compound glyph is decoration, not a focus stop. */
    private fun jobHeader(title: String, searchResult: Boolean = false, job: ToolJob? = null): View {
        val inset = SwStyle.dp(context, 12f)
        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            // On the compatibility floor reclaim ornamental header room, never text or tap size.
            // A taller translated or enlarged heading can still grow.
            minimumHeight = SwStyle.dp(context, when {
                searchResult -> 28f
                compactCatalogue -> 36f
                else -> 44f
            })
            setPadding(inset, SwStyle.dp(context, when {
                searchResult -> 0f
                compactCatalogue -> 8f
                else -> 12f
            }), inset, 0)
        }
        header.addView(
            SwStyle.text(
                context, if (searchResult) 13f else if (desk) 18f else 16f,
                SwStyle.color(context, if (searchResult) R.color.tok_text_2 else R.color.tok_text),
                metadata = searchResult
            ).apply {
                typeface = if (desk && !searchResult) SwType.extraBold(context) else SwType.semibold(context)
                text = title
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                if (desk && job != null) {
                    val glyph = OverhaulShellChrome.jobGlyph(job)
                    val size = SwStyle.dp(context, 19f)
                    val mark = androidx.core.content.ContextCompat.getDrawable(context, glyph)?.mutate()
                    if (mark != null) {
                        mark.setBounds(0, 0, size, size)
                        androidx.core.graphics.drawable.DrawableCompat.setTint(
                            mark, OverhaulShellChrome.color(context, R.color.tok_accent)
                        )
                        setCompoundDrawablesRelative(mark, null, null, null)
                        compoundDrawablePadding = SwStyle.dp(context, 8f)
                    }
                }
                androidx.core.view.ViewCompat.setAccessibilityHeading(this, true)
            },
            LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        )
        return header
    }

    /** 1dp tok_line divider, 4dp below the title band and inset 12dp. */
    private fun headRule(): View = View(context).apply {
        setBackgroundColor(OverhaulShellChrome.sectionRule(context))
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        val inset = SwStyle.dp(context, 12f)
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, SwStyle.dp(context, 1f).coerceAtLeast(1)).apply {
            setMargins(inset, SwStyle.dp(context, 4f), inset, 0)
        }
    }

    /** Keyboard and TalkBack focus in one stop: a list that rebuilds must not drop either. */
    private fun focusAndAnnounce(view: View) {
        view.requestFocus()
        androidx.core.view.ViewCompat.performAccessibilityAction(
            view,
            android.view.accessibility.AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS,
            null
        )
    }

    companion object {
        /** 1.3.0's widest grid: five columns, partly filled rows included. */
        const val GRID_COLUMNS = 5

        /**
         * The grid width at which five 13sp cells fit the widest hub word ("PowerPoint")
         * at its true width. 412dp gives a 380dp grid (72.8dp cells); 360dp gives 328dp.
         */
        const val GRID_FIVE_COLUMN_MIN_DP = 376f

        /** Below this grid width (the legacy 320dp phone) four columns stop fitting. */
        const val GRID_FOUR_COLUMN_MIN_DP = 300f

        /**
         * One column count for the whole hub at a given width and font scale. Chosen so every
         * tile label fits whole at 13sp with `textScaleX = 1`: 5 columns where they fit
         * (412dp), 4 at 360dp, and fewer on the legacy 320dp leg or at the 1.3x cap.
         */
        fun columnsFor(gridWidthDp: Float, fontScale: Float): Int = when {
            fontScale >= 1.25f ->
                if (gridWidthDp >= GRID_FOUR_COLUMN_MIN_DP) 3 else 2
            // 1.4.0: four equal columns on a phone (360dp), three on the legacy 320dp leg.
            gridWidthDp >= GRID_FOUR_COLUMN_MIN_DP -> 4
            else -> 3
        }

        /** Kept so a test can prove the rejected "Recent tools" card is gone. */
        const val TAG_STUDENT_JOBS = "swToolsStudentJobs"

        /** Kept so a test can prove the rejected "Recent tools" card is gone. */
        const val TAG_RECENT = "swToolsRecent"

        /** Tag of the Clear search action inside the no-match state. */
        const val TAG_CLEAR_EMPTY = "swToolsClearEmpty"

        /** Tag of the Try again action inside the catalogue-error state. */
        const val TAG_RETRY = "swToolsRetry"

        /**
         * Tests only: replaces the catalogue the hub renders, so the empty and failure states
         * can be proven. Null (every real build) uses [ToolRegistry.jobs].
         */
        @Volatile
        internal var catalogueSource: (() -> List<Pair<ToolJob, List<SwTool>>>)? = null

        /** Every tile in the hub, in screen (row-major) order. */
        fun tiles(root: View): List<ToolTile> {
            val found = mutableListOf<ToolTile>()
            fun walk(view: View) {
                if (view is ToolTile) found += view
                if (view is ViewGroup) for (i in 0 until view.childCount) walk(view.getChildAt(i))
            }
            walk(root)
            return found
        }

        /**
         * The hub's tool cells in screen order. Groups are grids now, so every tool is a
         * [ToolTile]; the name is kept for the screens' existing call sites.
         */
        fun rows(root: View): List<ToolTile> = tiles(root)

        /** B3's three destination rows were removed in 1.3.0's grouped catalogue. */
        fun studentJobRows(root: View): List<View> = emptyList()

        /** No card is a full-width-row destination any more (kept for callers/tests). */
        fun destinations(root: View): List<com.scanwhirl.app.ui.kit.ToolRow> = emptyList()

        /** The cards the hub renders, by tag (tests find a job card). */
        fun cardTagged(root: View, tag: Any): View? {
            if (root.tag == tag) return root
            if (root is ViewGroup) {
                for (i in 0 until root.childCount) cardTagged(root.getChildAt(i), tag)?.let { return it }
            }
            return null
        }

        /**
         * Tests: the column count of the first grid under [root] after layout, or null when
         * the hub has no grid (a state card). 5 at >=330dp interior, 4 below it.
         */
        fun gridColumns(root: View): Int? {
            if (root is ToolGrid) return root.columnCount
            if (root is ViewGroup) {
                for (i in 0 until root.childCount) {
                    gridColumns(root.getChildAt(i))?.let { return it }
                }
            }
            return null
        }
    }
}
