package com.scanwhirl.app.ui.shell

import android.app.Application
import android.graphics.Rect
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.store.DocFixtures
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.ui.kit.StudentJob
import com.scanwhirl.app.ui.kit.ToolJob
import com.scanwhirl.app.ui.kit.ToolRegistry
import com.scanwhirl.app.ui.kit.ToolRow
import com.scanwhirl.app.ui.kit.ToolStatus
import com.scanwhirl.app.util.Prefs
import com.scanwhirl.app.util.LegacyAccessPrefs
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.Locale

/**
 * B4-TOOLS: the Tools tab answers "what do I want done?". Seven jobs from UI_PLAN §0b in
 * order, "Make it smaller" first with Compress named, every shipping tool under exactly one
 * job, Pro tools carrying the word Pro on a gold chip, no Soon tile, and search results as
 * readable full-width rows (Read text and Searchable PDF stay two different tools in both
 * languages).
 *
 * The counting and reachability tests fail on the old grouped grid: it had no jobs at all.
 */
abstract class ToolsJobsBase {

    private lateinit var app: Application

    private val density: Float
        get() = app.resources.displayMetrics.density

    private val scaledDensity: Float
        get() = app.resources.displayMetrics.scaledDensity

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        val repo = ScanRepository(app)
        LegacyAccessPrefs.setPro(app, false)
        LegacyAccessPrefs.setTestOverride(app, false) // Free build: every Pro tool draws its chip
        Prefs.clearRecentTools(app)
        DocFixtures.saved(repo, app, pages = 1, name = "Jobs doc")
        RuntimeEnvironment.setFontScale(1.0f)
    }

    @After
    fun tearDown() {
        RuntimeEnvironment.setFontScale(1.0f)
        LegacyAccessPrefs.setTestOverride(app, null)
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun layoutRoot(activity: ShellActivity) {
        val root = (activity.findViewById<ViewGroup>(android.R.id.content)).getChildAt(0)
        val dm = activity.resources.displayMetrics
        val w = View.MeasureSpec.makeMeasureSpec(dm.widthPixels, View.MeasureSpec.EXACTLY)
        val h = View.MeasureSpec.makeMeasureSpec(dm.heightPixels, View.MeasureSpec.EXACTLY)
        repeat(2) {
            root.measure(w, h)
            root.layout(0, 0, dm.widthPixels, dm.heightPixels)
        }
    }

    /** Opens the Tools tab and lays out. T1: every job already lists every tool. */
    private fun toolsTab(block: (ShellActivity, ViewGroup) -> Unit) {
        ActivityScenario.launch(ShellActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                idle()
                activity.findViewById<View>(R.id.swNavTools).performClick()
                idle()
                layoutRoot(activity)
                block(activity, activity.findViewById(R.id.swToolsBody))
            }
        }
    }

    private fun dp(value: Float): Int = (value * density).toInt()

    /** A balanced partial row can have a different width than the first row. */
    private fun cardContentWidth(tile: View): Int {
        val grid = tile.parent as ViewGroup
        val count = ToolsHubScreen.columnsFor(grid.width / grid.resources.displayMetrics.density,
            grid.resources.configuration.fontScale)
        val gap = com.scanwhirl.app.ui.kit.SwStyle.dp(tile.context, 4f)
        return (grid.width - gap * (count - 1)) / count
    }

    /** Search has no grid columns. The tap target spans the whole results container. */
    private fun fillsSearchRow(result: View): Boolean {
        val rail = result.parent as? ViewGroup ?: return false
        return rail.id == R.id.swToolsJobRows &&
            result.left == rail.paddingLeft && result.right == rail.width - rail.paddingRight
    }

    private fun enabledTapTargets(view: View): Int {
        if (!view.isVisible) return 0
        val local = if (view.isEnabled && view.isClickable) 1 else 0
        if (view !is ViewGroup) return local
        return local + (0 until view.childCount).sumOf { enabledTapTargets(view.getChildAt(it)) }
    }

    private fun hasSingleSearchAction(result: View): Boolean =
        result.isEnabled && result.isClickable && result.isFocusable &&
            result.hasOnClickListeners() && enabledTapTargets(result) == 1

    // ---- registry: membership is derived, never counted by hand -------------

    @Test
    fun `the seven jobs are the approved ones in order`() {
        val jobs = ToolRegistry.jobs()
        assertEquals("seven jobs", 7, jobs.size)
        assertEquals("job order", ToolJob.entries.toList(), jobs.map { it.first })
        for ((job, _) in jobs) {
            assertTrue("${job.name} has no name", app.getString(job.title).isNotBlank())
        }
        // English wording is pinned here; Hindi lives in values-hi and is checked by its own run.
        if (Locale.getDefault().language == "en") {
            assertEquals(
                "job names, in reading order",
                listOf(
                    "Size",
                    "Organise",
                    "Markup",
                    "Privacy",
                    "Read & search",
                    "Convert",
                    "Scan & import"
                ),
                jobs.map { app.getString(it.first.title) }
            )
        }
        assertEquals("Make it smaller is first", ToolJob.SMALLER, jobs.first().first)
        assertEquals(
            "Make it smaller names Compress, Resize and the form photo tool",
            listOf("compress", "resize", "form_ready"),
            jobs.first().second.map { it.id }
        )
        assertFalse(jobs.first { it.first == ToolJob.MARKUP }.first.pro)
    }

    @Test
    fun `every shipping tool sits under exactly one job`() {
        val jobs = ToolRegistry.jobs()
        val listed = jobs.flatMap { it.second }
        val shipping = ToolRegistry.all.filter { it.status != ToolStatus.SOON }
        assertEquals(
            "every shipping tool is reachable through one job",
            shipping.map { it.id }.sorted(),
            listed.map { it.id }.sorted()
        )
        assertEquals("no tool is listed twice", listed.size, listed.map { it.id }.toSet().size)
        for (tool in listed) {
            val under = jobs.count { (_, tools) -> tools.any { it.id == tool.id } }
            assertEquals("${tool.id} is under $under jobs", 1, under)
        }
        assertTrue("no Soon tile in the jobs", listed.none { it.status == ToolStatus.SOON })
        for ((job, tools) in jobs) {
            assertTrue("$job is empty and must not render", tools.isNotEmpty())
        }
    }

    @Test
    fun `the explicit job table is not stale or duplicated`() {
        val table = ToolRegistry.jobTable()
        assertEquals("one entry per tool id", table.size, table.map { it.first }.toSet().size)
        for ((id, _) in table) {
            assertTrue(
                "$id is mapped to a job but has no visible catalogue entry",
                ToolRegistry.all.any { it.id == id }
            )
        }
    }

    @Test
    fun `every shipping tool is reachable through search by its own name`() {
        for (tool in ToolRegistry.all.filter { it.status != ToolStatus.SOON }) {
            val title = app.getString(tool.title)
            val hits = ToolRegistry.search(app, title).map { it.id }
            assertTrue("\"$title\" does not find ${tool.id}: $hits", hits.contains(tool.id))
        }
    }

    // ---- hub: jobs, rows, Pro chips, no Soon -------------------------------

    @Test
    fun `the closest tool leads matching jobs without hiding secondary search matches`() {
        toolsTab { activity, body ->
            val search = activity.findViewById<android.widget.EditText>(R.id.swToolsSearch)
            search.setText("aadhaar")
            idle()
            layoutRoot(activity)
            val tiles = ToolsHubScreen.tiles(body)
            val ranked = ToolRegistry.search(activity, "aadhaar").map { it.id }
            val rendered = tiles.mapNotNull { it.tool?.id }
            assertEquals("the best match starts the native results", "id_card", rendered.first())
            assertEquals("the related privacy result remains findable", ranked.toSet(), rendered.toSet())
            assertTrue("hiding private information stays a separate choice", "redact" in rendered)
            assertEquals("no duplicate path or hint tile", rendered.size, rendered.toSet().size)
            assertTrue("the real ID-card action is available", tiles.first().isClickable)

            search.setText("")
            idle()
            layoutRoot(activity)
            assertEquals("clear restores the normal job order", ToolRegistry.jobs().map { it.first },
                (0 until body.childCount).map { body.getChildAt(it).tag })
        }
    }

    @Test
    fun `both page intent phrases surface one unambiguous dual route`() {
        toolsTab { activity, body ->
            val search = activity.findViewById<android.widget.EditText>(R.id.swToolsSearch)
            for (phrase in listOf("split", "extract", "बाँटें", "पन्ने निकालें")) {
                search.setText(phrase)
                idle()
                layoutRoot(activity)
                val tile = ToolsHubScreen.tiles(body).single { it.tool?.id == "pages_by_range" }
                assertEquals("the control names both tasks", activity.getString(R.string.tool_pages_by_range),
                    tile.labelView.text.toString())
                assertTrue("the canonical path is still actionable", tile.isClickable)
                assertTrue("there is no duplicate legacy tile",
                    ToolsHubScreen.tiles(body).none { it.tool?.id in listOf("split", "extract") })
            }
        }
    }

    @Test
    fun `the tools tab shows the seven jobs in order and no Soon word`() {
        toolsTab { _, body ->
            // 1.3.0 order (restored): the grouped catalogue leads; the standalone B3
            // student-jobs card is not rendered.
            assertNull(
                "no unheaded student-jobs card",
                ToolsHubScreen.cardTagged(body, ToolsHubScreen.TAG_STUDENT_JOBS)
            )
            assertEquals(
                "the first group leads",
                ToolJob.SMALLER,
                (body.getChildAt(0) as? ViewGroup)?.tag
            )
            val headers = jobHeaders(body)
            assertEquals(
                "one card per grouped job, in order",
                ToolRegistry.jobs().map { app.getString(it.first.title) },
                headers
            )
            for (text in allText(body)) {
                assertNotEquals("a Soon tag survives in the hub", app.getString(R.string.tool_soon_tag), text)
                assertNotEquals("a Soon note survives in the hub", app.getString(R.string.tool_coming_soon_note), text)
            }
            // T2 owner 2026-11-21: icon grid
            val rows = ToolsHubScreen.rows(body)
            assertTrue("the hub draws tool tiles", rows.isNotEmpty())
            assertTrue(
                "no Coming soon row: ${rows.map { it.tool?.id }}",
                rows.none { it.tool?.status == ToolStatus.SOON }
            )
            for (row in rows) {
                assertTrue("${row.tool?.id} must do something", row.hasOnClickListeners())
            }
        }
    }

    @Test
    fun `Compress stays inside the first job and is reachable on screen`() {
        // 1.3.0 order (restored): the grouped catalogue leads, so Compress is near the top.
        // What must survive is that it is still in the first job, fully named and reachable.
        toolsTab { activity, body ->
            val card = ToolsHubScreen.cardTagged(body, ToolJob.SMALLER) as ViewGroup
            val header = (card.getChildAt(0) as ViewGroup).getChildAt(0) as TextView
            assertEquals(app.getString(R.string.tools_job_smaller), header.text.toString())

            val compress = ToolsHubScreen.rows(body).firstOrNull { it.tool?.id == "compress" }
            assertNotNull("Compress is not a tile in the first job", compress)
            assertEquals(
                "the tile says the real tool name",
                app.getString(R.string.tool_compress),
                compress!!.labelView.text.toString()
            )
            // 1.3.0 grid: every tile fills exactly one equal column of its card.
            assertEquals(
                "a tile fills one grid cell",
                cardContentWidth(compress).toDouble(),
                compress.width.toDouble(),
                1.0
            )
            assertTrue(
                "the tile clears a 48dp touch target (${compress.height / density}dp)",
                compress.height >= dp(48f)
            )
            var parent = body.parent
            while (parent != null && parent !is android.widget.ScrollView) parent = parent.parent
            val scroll = parent as android.widget.ScrollView
            val content = activity.findViewById<View>(R.id.swTabContent)
            val root = (activity.findViewById<ViewGroup>(android.R.id.content)).getChildAt(0) as ViewGroup
            val rect = Rect(0, 0, compress.width, compress.height)
            root.offsetDescendantRectToMyCoords(compress, rect)
            scroll.scrollTo(0, scroll.scrollY + rect.top - content.top - dp(8f))
            idle()
            layoutRoot(activity)
            rect.set(0, 0, compress.width, compress.height)
            root.offsetDescendantRectToMyCoords(compress, rect)
            assertTrue(
                "Compress must be reachable on screen (row ${rect.top}..${rect.bottom}, " +
                    "content ${content.top}..${content.bottom})",
                rect.top >= content.top && rect.bottom <= content.bottom
            )
        }
    }

    @Test
    fun `every available tool has a row without a paid badge`() {
        toolsTab { _, body ->
            val rows = ToolsHubScreen.rows(body)
            assertTrue(ToolRegistry.all.none { it.pro })
            for (tool in ToolRegistry.all.filter { it.status != ToolStatus.SOON }) {
                val row = rows.firstOrNull { it.tool?.id == tool.id }
                assertNotNull("${tool.id} has no row", row)
                assertFalse("Free tool ${tool.id} shows a Pro marker", row!!.proTag.isVisible)
            }
        }
    }

    /**
     * T1 owner-approved 2026-11-20: no hidden tools. Every job lists all of its tools on the
     * first render — no "All N tools" door, no expansion state, nothing behind a tap.
     */
    @Test
    fun `every job lists all of its tools with no extra tap`() {
        toolsTab { _, body ->
            val organises = ToolRegistry.jobs().first { it.first == ToolJob.ORGANISE }.second
            assertTrue("Combine and organise stays a long job", organises.size > 3)
            val ids = ToolsHubScreen.rows(body).mapNotNull { it.tool?.id }
            for ((job, tools) in ToolRegistry.jobs()) {
                for (tool in tools) {
                    assertTrue("${tool.id} is not visible in job $job", tool.id in ids)
                }
            }
            val texts = allText(body)
            assertFalse(
                "\"All N tools\" door wording survives in the hub",
                texts.any { it == app.getString(R.string.tools_job_all, organises.size) }
            )
            assertFalse(
                "\"Show fewer\" door wording survives in the hub",
                texts.any { it == app.getString(R.string.tools_job_fewer) }
            )
        }
    }

    // ---- search ------------------------------------------------------------

    @Test
    fun `search results are full width and free`() {
        toolsTab { activity, body ->
            val search = activity.findViewById<android.widget.EditText>(R.id.swToolsSearch)
            search.setText("word")
            idle()
            layoutRoot(activity)
            val rows = ToolsHubScreen.tiles(body)
            assertTrue("search renders hits", rows.isNotEmpty())
            assertNull("results do not use the catalogue grid", ToolsHubScreen.gridColumns(body))
            val hitIds = rows.map { requireNotNull(it.tool).id }
            assertEquals("one result per matching tool", hitIds.size, hitIds.toSet().size)
            val word = rows.firstOrNull { it.tool?.id == "to_word" }
            assertNotNull("To Word is a search hit", word)
            assertFalse(word!!.proTag.isVisible)
            for (row in rows) {
                assertTrue("the command fills the available parent row", fillsSearchRow(row))
                assertTrue("the whole command has a 56dp tap target",
                    minOf(row.width, row.height) >= dp(56f))
                assertTrue("one live focusable action per result", hasSingleSearchAction(row))
            }
        }
    }

    @Test
    fun `Read text and Searchable PDF stay two different results`() {
        toolsTab { activity, body ->
            val search = activity.findViewById<android.widget.EditText>(R.id.swToolsSearch)
            search.setText(searchQueryForText())
            idle()
            layoutRoot(activity)
            val rows = ToolsHubScreen.rows(body)
            val read = rows.firstOrNull { it.tool?.id == "read_text" }
            val searchable = rows.firstOrNull { it.tool?.id == "searchable_pdf" }
            assertNotNull("Read text is a hit", read)
            assertNotNull("Searchable PDF is a hit", searchable)
            assertNotEquals(
                "the two tools must not read the same",
                read!!.labelView.text.toString(),
                searchable!!.labelView.text.toString()
            )
            assertEquals(app.getString(R.string.tool_read_text), read.labelView.text.toString())
            assertEquals(app.getString(R.string.tool_searchable_pdf), searchable.labelView.text.toString())
        }
    }

    @Test
    fun `clearing search brings the seven jobs back with no stale result`() {
        toolsTab { activity, body ->
            val browseColumns = requireNotNull(ToolsHubScreen.gridColumns(body))
            assertTrue("browse starts in its multi-column grid", browseColumns > 1)
            val search = activity.findViewById<android.widget.EditText>(R.id.swToolsSearch)
            search.setText("sign")
            idle()
            layoutRoot(activity)
            val hits = ToolsHubScreen.tiles(body)
            // Search uses relevance order; clearing below must restore the original browse order.
            val ranked = ToolRegistry.search(activity, "sign").filter { it.status == ToolStatus.READY }
            val expectedJobs = ranked.map(ToolRegistry::jobOf).distinct()
            assertEquals("the explicit Sign result leads weaker matches about signature photos",
                ToolJob.MARKUP, expectedJobs.first())
            assertEquals("only matching job cards remain, in exact relevance order",
                expectedJobs.map { activity.getString(it.title) }, jobHeaders(body))
            assertEquals("every matching tool remains and nothing else is drawn",
                ranked.map { it.id }.sorted(), hits.mapNotNull { it.tool?.id }.sorted())

            activity.findViewById<View>(R.id.swToolsClear).performClick()
            idle()
            layoutRoot(activity)
            assertTrue("the field is empty", search.text.isNullOrEmpty())
            assertNull(
                "no student-jobs card returns on clear",
                ToolsHubScreen.cardTagged(body, ToolsHubScreen.TAG_STUDENT_JOBS)
            )
            assertEquals(
                "the seven grouped jobs are back",
                ToolRegistry.jobs().map { app.getString(it.first.title) },
                jobHeaders(body)
            )
            assertEquals("clear replaces the search rows with the original browse grid",
                browseColumns, ToolsHubScreen.gridColumns(body))
            // T1 owner-approved 2026-11-20: no hidden tools, so the whole catalogue returns.
            assertEquals(
                "no search hit survives: every shipping tool of every job shows",
                ToolRegistry.all.count { it.status != ToolStatus.SOON },
                ToolsHubScreen.rows(body).size
            )
        }
    }

    @Test
    fun `200 percent keeps every search row whole with the keyboard up`() {
        RuntimeEnvironment.setFontScale(2.0f)
        toolsTab { activity, body ->
            val search = activity.findViewById<android.widget.EditText>(R.id.swToolsSearch)
            search.requestFocus()
            val imm = activity.getSystemService(android.content.Context.INPUT_METHOD_SERVICE)
                as android.view.inputmethod.InputMethodManager
            imm.showSoftInput(search, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
            search.setText(longestSearchQuery())
            idle()
            layoutRoot(activity)

            val tiles = ToolsHubScreen.tiles(body)
            assertTrue("search renders tiles at the 1.3x cap", tiles.isNotEmpty())
            val problems = mutableListOf<String>()
            for (tile in tiles) {
                val label = tile.labelView
                val layout = label.layout
                if (layout == null) {
                    problems += "${label.text}: never laid out"
                    continue
                }
                val maxLines = if (Locale.getDefault().language == "hi") 3 else 2
                if (layout.lineCount < 1) problems += "${label.text}: no line"
                if (layout.lineCount > maxLines) problems += "${label.text}: ${layout.lineCount} lines"
                for (line in 0 until layout.lineCount) {
                    if (layout.getEllipsisCount(line) != 0) {
                        problems += "${label.text}: ellipsized on line $line"
                    }
                    if (layout.getLineMax(line) >
                        label.width - label.totalPaddingLeft - label.totalPaddingRight + 0.5f
                    ) {
                        problems += "${label.text}: line $line wider than its cell"
                    }
                }
                if (layout.height + label.totalPaddingTop + label.totalPaddingBottom >
                    label.height + 1
                ) {
                    problems += "${label.text}: clipped (${layout.height}px in ${label.height}px)"
                }
                if (!fillsSearchRow(tile)) problems += "${label.text}: does not fill its result row"
                if (minOf(tile.width, tile.height) < dp(56f)) {
                    problems += "${label.text}: ${tile.width / density}x${tile.height / density}dp"
                }
                if (!hasSingleSearchAction(tile)) problems += "${label.text}: expected one focusable action"
            }
            // The longest hit must prove it kept the whole word and is not cut anywhere.
            val longest = tiles.maxByOrNull { it.labelView.text.length }
            assertNotNull("a longest hit exists", longest)
            val longestLayout = longest!!.labelView.layout
            assertNotNull("the longest hit (${longest.labelView.text}) is laid out", longestLayout)
            for (line in 0 until longestLayout!!.lineCount) {
                assertEquals(
                    "the longest hit (${longest.labelView.text}) is ellipsized on line $line",
                    0,
                    longestLayout.getEllipsisCount(line)
                )
            }
            assertTrue("200% search tile problems: ${problems.joinToString(" | ")}", problems.isEmpty())
        }
    }

    @Test
    fun `200 percent requested keeps balanced wrapping tiles and the last job clears the dock`() {
        com.scanwhirl.app.util.TextSizePrefs.setMode(app, com.scanwhirl.app.util.TextSizePrefs.MODE_DEFAULT)
        RuntimeEnvironment.setFontScale(2.0f)
        toolsTab { activity, body ->
            // T2 owner 2026-11-21: icon grid
            val rows = ToolsHubScreen.rows(body)
            assertEquals(
                "at 200% every shipping tool keeps its tile",
                ToolRegistry.all.count { it.status != ToolStatus.SOON },
                rows.size
            )
            val applied = activity.resources.configuration.fontScale
            assertEquals("the production scale reports the requested 200% after its documented cap",
                com.scanwhirl.app.util.FontScaleCap.apply(2f), applied, 0.001f)
            for (grid in rows.map { it.parent as ViewGroup }.distinct()) {
                val packed = (0 until grid.childCount).map(grid::getChildAt).groupBy { it.top }.values
                assertTrue("partial rows are balanced", packed.maxOf { it.size } - packed.minOf { it.size } <= 1)
                packed.forEach { row ->
                    val cells = row.sortedBy { it.left }
                    val gap = com.scanwhirl.app.ui.kit.SwStyle.dp(grid.context, 4f)
                    assertTrue("row stays within available grid width",
                        cells.first().left >= 0 && cells.last().right <= grid.width)
                    assertEquals("no unintended gaps or overlaps", List(cells.size - 1) { gap },
                        cells.zipWithNext().map { (a, b) -> b.left - a.right })
                    val track = cardContentWidth(cells.first())
                    cells.forEachIndexed { index, cell ->
                        assertEquals("fixed column alignment", index * (track + gap), cell.left)
                    }
                }
            }
            for (row in rows) {
                val grid = row.parent as ViewGroup
                assertTrue("a tile fits its actual row, not the first row",
                    row.left >= 0 && row.right <= grid.width)
                assertEquals("a tile fills its row-specific measured cell", cardContentWidth(row), row.width)
                assertTrue("the whole tile is at least 48dp in both directions",
                    row.width >= dp(48f) && row.height >= dp(48f))
                val label = row.labelView
                val layout = requireNotNull(label.layout) { "No label layout for ${row.tool?.id} at ${applied}x" }
                assertEquals("all characters visible at ${applied}x", label.text.length, layout.getLineEnd(layout.lineCount - 1))
                val maxLines = if (Locale.getDefault().language == "hi") 3 else 2
                assertTrue("${label.text} uses at most $maxLines lines", layout.lineCount in 1..maxLines)
                for (line in 0 until layout.lineCount) {
                    assertTrue(
                        "${label.text} is ellipsized at ${applied}x",
                        layout.getEllipsisCount(line) == 0
                    )
                    assertTrue("${label.text} fits its measured text width",
                        layout.getLineMax(line) <= label.width - label.totalPaddingLeft - label.totalPaddingRight + 0.5f)
                }
                assertTrue(
                    "${label.text} is clipped",
                    layout.height + label.totalPaddingTop + label.totalPaddingBottom <=
                        label.height + 1
                )
            }

            // Scroll to the very bottom: the last row must sit above the dock, not under it.
            var parent = body.parent
            while (parent != null && parent !is android.widget.ScrollView) parent = parent.parent
            val scroll = parent as android.widget.ScrollView
            scroll.scrollTo(0, scroll.getChildAt(0).height)
            idle()
            layoutRoot(activity)

            val last = rows.last()
            val rect = Rect(0, 0, last.width, last.height)
            val root = (activity.findViewById<ViewGroup>(android.R.id.content)).getChildAt(0) as ViewGroup
            root.offsetDescendantRectToMyCoords(last, rect)
            val dock = activity.findViewById<View>(R.id.swNavTools).parent as View
            val dockRect = Rect(0, 0, dock.width, dock.height)
            root.offsetDescendantRectToMyCoords(dock, dockRect)
            assertTrue(
                "the last row (${last.tool?.id}) ends at ${rect.bottom}px but the dock starts at " +
                    "${dockRect.top}px",
                rect.bottom <= dockRect.top
            )
            assertTrue(
                "the last row is the last job's last tool (${last.tool?.id})",
                last.tool?.id == ToolRegistry.jobs().last().second.last().id
            )
        }
    }

    @Test
    fun `job headings are sentence case 16sp and never ALL CAPS`() {
        toolsTab { _, body ->
            val headers = bodyHeaders(body)
            assertEquals(ToolRegistry.jobs().size, headers.size)
            for (header in headers) {
                val text = header.text.toString()
                if (Locale.getDefault().language == "en") {
                    assertNotEquals("a heading is never ALL CAPS", text.uppercase(Locale.ROOT), text)
                }
                val sp = header.textSize / scaledDensity
                assertTrue("$text is a 16sp heading, was $sp", sp >= 15.4f && sp <= 16.6f)
            }
        }
    }

    // ---- helpers -----------------------------------------------------------

    /** The search term that must show both Read text and Searchable PDF. */
    protected abstract fun searchQueryForText(): String

    /** A search whose hits include the longest label in this language. */
    protected abstract fun longestSearchQuery(): String

    private fun jobHeaders(body: ViewGroup): List<String> = bodyHeaders(body).map { it.text.toString() }

    /**
     * The heading of each grouped job card, in order. B3's student-jobs card and T1's
     * "Recent tools" card are not jobs, so they are skipped; their own headings are pinned
     * by the B3 and recents tests.
     */
    private fun bodyHeaders(body: ViewGroup): List<TextView> = (0 until body.childCount).mapNotNull { index ->
        val card = body.getChildAt(index) as? ViewGroup ?: return@mapNotNull null
        if (card.tag == ToolsHubScreen.TAG_RECENT || card.tag == ToolsHubScreen.TAG_STUDENT_JOBS) return@mapNotNull null
        val head = card.getChildAt(0) as? ViewGroup ?: return@mapNotNull null
        head.getChildAt(0) as? TextView
    }

    private fun allText(root: View): List<String> {
        val out = mutableListOf<String>()
        fun walk(v: View) {
            if (v is TextView) out += v.text?.toString().orEmpty()
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(root)
        return out
    }
}

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h740dp-xhdpi")
class ToolsJobsTest : ToolsJobsBase() {
    // "ocr" is a keyword of both Read text and Searchable PDF, so the two rows appear together.
    override fun searchQueryForText(): String = "ocr"
    override fun longestSearchQuery(): String = "pdf"
}

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "hi-w360dp-h740dp-xhdpi")
class ToolsJobsHindiTest : ToolsJobsBase() {
    override fun searchQueryForText(): String = "ocr"
    override fun longestSearchQuery(): String = "pdf"
}
