package com.scanwhirl.app.ui
import com.scanwhirl.app.util.ResetDialogShadowsRule
import org.junit.Rule

import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.store.DocFixtures
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.ui.pagegrid.PageGridView
import com.scanwhirl.app.util.CategoryRules
import com.scanwhirl.app.util.StatusLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

/**
 * V3 (screenshot critique runs 5-6): the saved-document screen keeps ONE compact dock row of
 * four NAMED actions — Edit &amp; crop (the only filled cyan button), OCR, Share and Actions.
 * Compress, Sign and Save-copy moved into the Actions sheet. From 160 % type the panel moves
 * into the scroll flow above the pages as two growing columns. The category pill is
 * sentence-case metadata, the name wraps and is never ellipsized, the meta line reads
 * "3 pages · 544 KB", and a long document's grid keeps a visible vertical scrollbar and
 * legible page badges.
 *
 * Red first: written against the seven-action 4 + 3 panel; updated for the V3 four-cell dock.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-xhdpi")
class DocumentViewerReaderUiTest {


    @get:Rule val resetDialogShadows = ResetDialogShadowsRule()
    private lateinit var app: Application
    private lateinit var repo: ScanRepository

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        repo = ScanRepository(app)
        com.scanwhirl.app.util.LegacyAccessPrefs.setPro(app, false)
        com.scanwhirl.app.util.LegacyAccessPrefs.setTestOverride(app, null)
    }

    private fun dp(value: Float): Int = Math.round(value * app.resources.displayMetrics.density)

    private fun idle() = shadowOf(android.os.Looper.getMainLooper()).idle()

    private fun pollUntil(timeoutMs: Long = 8_000, condition: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            idle()
            if (condition()) return true
            Thread.sleep(25)
        }
        idle()
        return condition()
    }

    /**
     * Seeds a document, opens the screen, waits for the async first load and lays the screen
     * out at the 360 dp phone width the qualifier promises (Robolectric does not lay out the
     * decor itself, so widths/heights would otherwise stay 0).
     */
    private fun open(
        name: String = "Physics notes - Chapter 4",
        pages: Int = 3,
        category: String? = null,
        block: (DocumentViewerActivity) -> Unit
    ) {
        val id = DocFixtures.saved(repo, app, pages = pages, name = name)
        category?.let { repo.setCategory(id, it) }
        ActivityScenario.launch<DocumentViewerActivity>(DocumentViewerActivity.intent(app, id))
            .use { scenario ->
                scenario.onActivity { activity ->
                    assertTrue(
                        "the first load must fill the meta line",
                        pollUntil {
                            activity.findViewById<TextView>(R.id.pageCount)
                                ?.text?.isNotEmpty() == true
                        }
                    )
                    val content = activity.findViewById<ViewGroup>(android.R.id.content)
                    val root = content.getChildAt(0) ?: content
                    val w = dp(360f)
                    val h = dp(640f)
                    root.measure(
                        View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)
                    )
                    root.layout(0, 0, w, h)
                    idle()
                    block(activity)
                }
            }
    }

    private fun panel(activity: DocumentViewerActivity): ViewGroup =
        activity.findViewById(R.id.bottomDock)

    private fun dockCells(activity: DocumentViewerActivity): List<View> {
        val dock = panel(activity).findViewById<ViewGroup>(R.id.swDock)
        val row = dock.getChildAt(1) as ViewGroup
        return (0 until row.childCount).map(row::getChildAt)
    }

    private fun actionLabel(cell: View): TextView = cell.findViewById(R.id.swDockLabel)

    // --- 1. the panel's order and shape -------------------------------------

    @Test
    fun `the workspace reads four named actions in one order`() {
        open { activity ->
            val buttons = dockCells(activity)
            val labels = listOf(
                R.string.doc_action_edit_crop,
                R.string.vw14_read_text,
                R.string.share_pdf,
                R.string.more
            ).map(activity::getString)
            assertEquals("the four actions read in order", labels, buttons.map { actionLabel(it).text.toString() })
            assertEquals("TalkBack reads the same order", labels, buttons.map { it.contentDescription.toString() })
            assertEquals(
                "the dock no longer prints a heading",
                View.GONE,
                activity.findViewById<View>(R.id.actionPanelTitle).visibility
            )
            assertEquals(
                "the dock no longer prints a save explanation",
                View.GONE,
                activity.findViewById<View>(R.id.actionPanelHint).visibility
            )
        }
    }

    @Test
    fun `at 100 percent the actions read one compact row of four`() {
        open { activity ->
            val cells = dockCells(activity)
            assertEquals(4, cells.size)
            assertEquals("one horizontal row", 1, cells.map { it.top }.distinct().size)
        }
    }

    @Test
    fun `at the 130 percent cap the dock stays one compact row below the pages`() {
        RuntimeEnvironment.setFontScale(2.0f)
        try {
            open { activity ->
                assertEquals(
                    "the phone's 200 % is capped",
                    com.scanwhirl.app.util.FontScaleCap.MAX_FONT_SCALE,
                    activity.resources.configuration.fontScale,
                    0.001f
                )
                val scroll = activity.findViewById<View>(R.id.actionFlowScroll)
                assertFalse("the capped type keeps the pinned dock, not the scroller", scroll.isShown)
                assertTrue("the pinned dock is shown", panel(activity).isShown)

                val cells = dockCells(activity)
                assertEquals(4, cells.size)
                assertEquals("one compact row at 130 %", 1, cells.map { it.top }.distinct().size)
                for (cell in cells) {
                    val item = actionLabel(cell)
                    val layout = requireNotNull(item.layout)
                    for (line in 0 until layout.lineCount) {
                        assertEquals(
                            "grid label '${item.text}' is not truncated",
                            0,
                            layout.getEllipsisCount(line)
                        )
                    }
                    assertTrue("a capped cell stays a 48 dp target", cell.height >= dp(48f))
                }

                assertTrue(cells.last().performClick())
                idle()
                assertNotNull("Actions opens the document sheet", ShadowDialog.getLatestDialog())
            }
        } finally {
            RuntimeEnvironment.setFontScale(1.0f)
        }
    }

    @Test
    fun `the flat dock actions are equal width and at least 64 dp tall`() {
        open { activity ->
            val cells = dockCells(activity)
            val widths = cells.map { it.width }
            assertTrue("all actions are laid out", widths.all { it > 0 })
            assertTrue("actions are equally wide: $widths", widths.max() - widths.min() <= dp(1f))
            for (cell in cells) {
                assertEquals("every slot is weighted equally", 1f, weight(cell), 0f)
                assertEquals(dp(64f), cell.findViewById<View>(R.id.swDockItem).minimumHeight)
                assertTrue("the target is at least 64 dp tall", cell.height >= dp(64f))
            }
        }
    }

    private fun weight(view: View): Float {
        val lp = view.layoutParams
        return if (lp is android.widget.LinearLayout.LayoutParams) lp.weight else -1f
    }

    // --- 2. labels never clip, EN and HI -----------------------------------

    @Test
    fun `no action label clips at 360 dp in English`() {
        open { activity -> assertActionLabelsFit(activity) }
    }

    @Test
    @Config(sdk = [35], qualifiers = "hi-w360dp-h640dp-xhdpi")
    fun `no action label clips at 360 dp in Hindi`() {
        open { activity ->
            assertEquals(
                // hindi lane: the judged glossary replaced "शेयर करें" with "भेजें".
                "the Hindi Share label is the judged glossary word",
                "भेजें",
                activity.getString(R.string.share_pdf)
            )
            val labels = dockCells(activity).map { actionLabel(it).text.toString() }
            assertEquals(activity.getString(R.string.vw14_read_text), labels[1])
            assertEquals(activity.getString(R.string.more), labels[3])
            assertActionLabelsFit(activity)
        }
    }

    private fun assertActionLabelsFit(activity: DocumentViewerActivity) {
        dockCells(activity).map(::actionLabel).forEachIndexed { index, label ->
            assertEquals(
                "action label $index may wrap to two lines at most",
                2,
                label.maxLines
            )
            val layout = label.layout
            assertNotNull("action label $index is laid out", layout)
            for (line in 0 until layout!!.lineCount) {
                assertEquals(
                    "action label '${label.text}' is not truncated with an ellipsis",
                    0,
                    layout.getEllipsisCount(line)
                )
                assertTrue(
                    "action label '${label.text}' line $line fits between its paddings",
                    layout.getLineWidth(line) <=
                        (label.width - label.totalPaddingLeft - label.totalPaddingRight) + 0.5f
                )
            }
            assertEquals(
                "action label $index uses the dock's 12sp role",
                12f,
                label.textSize / activity.resources.displayMetrics.scaledDensity,
                0.5f
            )
        }
    }

    // --- 3. the folder chip beside document metadata ----------------------

    @Test
    fun `folder chip is a 48 dp action on the metadata row`() {
        open(category = CategoryRules.STUDY) { activity ->
            val chip = activity.findViewById<TextView>(R.id.docFolderChip)
            val meta = activity.findViewById<TextView>(R.id.pageCount)
            assertTrue(chip.isShown && chip.isClickable)
            assertTrue("the folder target is 48 dp high and wide", chip.height >= dp(48f) && chip.width >= dp(48f))
            assertFalse("a saved category does not create another control",
                activity.findViewById<View>(R.id.docCategoryTouch).isShown)
            assertEquals(activity.getString(R.string.vw14_no_folder), chip.text.toString())
            assertTrue(chip.contentDescription.startsWith(activity.getString(R.string.folder_move_title)))
            // Same row as the meta line: the two centres line up.
            val chipY = IntArray(2).also { chip.getLocationOnScreen(it) }[1] + chip.height / 2
            val metaY = IntArray(2).also { meta.getLocationOnScreen(it) }[1] + meta.height / 2
            assertTrue(
                "the chip sits on the meta line (chip $chipY, meta $metaY)",
                kotlin.math.abs(chipY - metaY) <= dp(4f)
            )

            assertTrue(chip.performClick())
            val sheet = requireNotNull(ShadowDialog.getLatestDialog())
            assertEquals(activity.getString(R.string.folder_move_title),
                sheet.findViewById<TextView>(R.id.swSheetTitle).text.toString())
        }
    }

    @Test
    @Config(sdk = [35], qualifiers = "hi-w360dp-h640dp-xhdpi")
    fun `Hindi folder chip uses localized wording`() {
        open(category = CategoryRules.UNSORTED) { activity ->
            val label = activity.findViewById<TextView>(R.id.docFolderChip)
            assertTrue(label.isShown)
            assertEquals(
                "the Hindi chip uses the localized no-folder label",
                activity.getString(R.string.vw14_no_folder),
                label.text.toString()
            )
            assertTrue("visible wording is Hindi", label.text.any { it in '\u0900'..'\u097f' })
            assertFalse("the pill must not be all-caps", label.isAllCaps)
        }
    }

    // --- 4. the name wraps; the meta line carries pages and size -----------

    @Test
    fun `the document name is the header H1 and wraps without an ellipsis`() {
        val long = "Physics notes - Chapter 4 - thermodynamics, entropy and the second law"
        open(name = long) { activity ->
            val name = activity.findViewById<TextView>(R.id.docName)
            assertEquals("the header shows the document name", long, name.text.toString())
            assertTrue("a long name takes more than one line", name.lineCount >= 2)
            val layout = requireNotNull(name.layout) { "the name is laid out" }
            for (line in 0 until layout.lineCount) {
                assertEquals(
                    "the name is never ellipsized (line $line)",
                    0,
                    layout.getEllipsisCount(line)
                )
            }
            val header = activity.findViewById<View>(R.id.swHeader)
            assertTrue("the standard Back action is visible", header.findViewById<View>(R.id.swHeaderBack).isShown)
            assertTrue("the header does not duplicate the document name",
                header.findViewById<TextView>(R.id.swHeaderTitle).text.toString() != long)
        }
    }

    @Test
    fun `meta line reads pages, size`() {
        open { activity ->
            val meta = activity.findViewById<TextView>(R.id.pageCount).text.toString()
            val doc = requireNotNull(repo.listDocuments().firstOrNull()) { "seeded document" }
            val size = StatusLine.formatBytes(
                if (doc.pdfFile.isFile && doc.pdfFile.length() > 0L) doc.pdfFile.length()
                else doc.pageFiles.sumOf { it.length() }
            )
            assertEquals("3 pages · $size", meta)
            assertTrue("the meta line keeps the middle dot", meta.contains(" · "))
        }
    }

    // --- 5. long document: visible scrollbar, legible badges ---------------

    @Test
    fun `a long document grid keeps a visible vertical scrollbar`() {
        open(pages = 12) { activity ->
            val grid = activity.findViewById<PageGridView>(R.id.pageList)
            assertTrue("the page grid scrolls vertically", grid.isVerticalScrollBarEnabled)
            assertFalse("the grid has no horizontal bar", grid.isHorizontalScrollBarEnabled)
            assertFalse(
                "the bar must not fade away (fadeScrollbars=false)",
                grid.isScrollbarFadingEnabled
            )
            assertEquals(12, grid.adapter?.itemCount ?: 0)
        }
    }

    @Test
    fun `page numbers sit below the paper, never on it`() {
        open(pages = 4) { activity ->
            val grid = activity.findViewById<PageGridView>(R.id.pageList)
            var checked = 0
            for (i in 0 until grid.childCount) {
                val cell = grid.getChildAt(i) as? ViewGroup ?: continue
                val number = cell.findViewById<TextView>(R.id.pageNum)
                val paper = cell.findViewById<View>(R.id.pageThumb)
                if (number == null || paper == null) continue

                val paperRect = android.graphics.Rect(0, 0, paper.width, paper.height)
                cell.offsetDescendantRectToMyCoords(paper, paperRect)
                val numberRect = android.graphics.Rect(0, 0, number.width, number.height)
                cell.offsetDescendantRectToMyCoords(number, numberRect)

                assertFalse(
                    "page number '${number.text}' is drawn over the page image " +
                        "(number $numberRect, paper $paperRect)",
                    android.graphics.Rect.intersects(paperRect, numberRect)
                )
                assertTrue(
                    "page number '${number.text}' sits below the paper",
                    numberRect.top >= paperRect.bottom
                )
                // F6: the paper is a real portrait 3:4 page, not the collapsed sliver the
                // self-referential height listener used to leave behind.
                assertTrue(
                    "page '${number.text}' art is a portrait box, was ${paper.width}x${paper.height}",
                    paper.width >= dp(48f) && paper.height > paper.width
                )
                val art = paper as? android.widget.ImageView
                assertTrue(
                    "page '${number.text}' art settles as real bitmap pixels",
                    pollUntil {
                        (art?.drawable as? android.graphics.drawable.BitmapDrawable)
                            ?.bitmap?.let { it.width > 8 && it.height > 8 } == true
                    }
                )
                assertTrue(
                    "page number '${number.text}' is centred under its page",
                    kotlin.math.abs(numberRect.centerX() - paperRect.centerX()) <= dp(2f)
                )
                assertEquals("the number is the page position", "${i + 1}", number.text.toString())
                assertTrue(
                    "the page number is a deciding P14 value",
                    number.textSize >= 14f * activity.resources.displayMetrics.scaledDensity - 0.5f
                )
                assertEquals(
                    "the number is mid-grey, not a floating badge",
                    activity.getColor(R.color.text_hologram_mid),
                    number.currentTextColor
                )
                assertTrue(
                    "the number has no chip background over the paper",
                    number.background == null
                )
                checked++
            }
            assertTrue("the grid laid out at least one page cell", checked >= 1)
        }
    }
}
