package com.scanwhirl.app.ui.stamp

import android.app.Application
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.store.DocFixtures
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.ui.kit.SwStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * ST1 (S2): the editor rail painted a raised slab that stopped after More while the footer below
 * it ran full width, and the armed hint was a full-bleed outlined field. These pins prevent the
 * two from drifting apart again: one continuous rail surface under the same gutter as the commit,
 * and the hint as plain inset helper text.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class StampChromeLayoutTest {
    @get:Rule val dialogs = com.scanwhirl.app.util.ResetDialogShadowsRule()
    private val app: Application get() = ApplicationProvider.getApplicationContext()

    private fun layout(activity: StampEditorActivity, widthDp: Int, heightDp: Int) {
        val density = app.resources.displayMetrics.density
        val root = activity.window.decorView
        root.measure(
            View.MeasureSpec.makeMeasureSpec((widthDp * density).toInt(), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec((heightDp * density).toInt(), View.MeasureSpec.EXACTLY)
        )
        root.layout(0, 0, root.measuredWidth, root.measuredHeight)
    }

    private fun editor(
        widthDp: Int,
        heightDp: Int,
        tool: String = StampEditorActivity.TOOL_REDACT,
        name: String = "Fictional form",
        pages: Int = 1
    ): StampEditorActivity {
        val id = DocFixtures.saved(ScanRepository(app), app, pages = pages, name = name)
        val activity = Robolectric.buildActivity(
            StampEditorActivity::class.java,
            StampEditorActivity.intent(app, id, tool)
        ).setup().get()
        layout(activity, widthDp, heightDp)
        return activity
    }

    private fun dp(value: Int): Int =
        (value * app.resources.displayMetrics.density).toInt()

    private fun assertOneSurface(widthDp: Int, heightDp: Int) {
        val activity = editor(widthDp, heightDp)
        val row = activity.findViewById<android.widget.LinearLayout>(R.id.stampToolRow)
        val rail = row.findViewById<View>(R.id.swToolStrip)
        val save = activity.findViewById<View>(R.id.saveCopy)
        val surface = SwStyle.color(activity, R.color.tok_surface)

        assertEquals(
            "the rail bar is one tok_surface container",
            surface,
            ((row.parent as View).background as android.graphics.drawable.ColorDrawable).color
        )
        assertNull("the rail itself must not paint a second slab", rail.background)
        assertEquals(
            "the rail spans the bar instead of stopping after More " +
                "(${rail.width} of ${row.width})",
            row.width - row.paddingStart - row.paddingEnd, rail.width
        )
        // The rail bar and the full-width commit share one 16 dp gutter.
        val barAt = IntArray(2)
        val saveAt = IntArray(2)
        rail.getLocationInWindow(barAt)
        save.getLocationInWindow(saveAt)
        assertEquals(
            "the rail bar and the commit share one gutter",
            saveAt[0].toFloat(), barAt[0].toFloat(), 1f
        )
        assertTrue("the commit is the full-width footer", save.width > rail.width / 2)
    }

    private fun assertHintIsHelperText(widthDp: Int, heightDp: Int) {
        val activity = editor(widthDp, heightDp)
        val hint = activity.findViewById<View>(R.id.hint)
        assertTrue(activity.findViewById<View>(R.id.toolRedact).performClick())
        assertEquals("the armed hint is shown", View.VISIBLE, hint.visibility)
        assertNull("the armed hint is not a bordered input", hint.background)
        assertTrue(
            "the armed hint is inset from the screen edge",
            hint.paddingStart >= dp(16) && hint.paddingEnd >= dp(16)
        )
    }

    private fun assertSignChrome(widthDp: Int) {
        val name = "Admission form 2026-27"
        val activity = editor(widthDp, 800, StampEditorActivity.TOOL_SIGN, name, pages = 2)
        val title = activity.findViewById<TextView>(R.id.stampDocumentTitle)
        val undo = activity.findViewById<View>(R.id.undo)
        val redo = activity.findViewById<View>(R.id.redo)
        val header = activity.findViewById<View>(R.id.swHeader)
        assertTrue(header.height >= dp(60))
        assertEquals(name, title.text.toString())
        val titleLayout = requireNotNull(title.layout)
        assertTrue(titleLayout.lineCount in 1..2)
        for (line in 0 until titleLayout.lineCount) assertEquals(0, titleLayout.getEllipsisCount(line))
        assertEquals(name.length, titleLayout.getLineEnd(titleLayout.lineCount - 1))
        val editRow = activity.findViewById<View>(R.id.editRow)
        assertTrue("both editing actions sit below the header", undo.parent === editRow && redo.parent === editRow)
        assertEquals(dp(8), redo.left - undo.right)
        val pager = activity.findViewById<com.scanwhirl.app.ui.kit.SwPagePager>(R.id.swPagePager)
        val nextBounds = android.graphics.Rect()
        assertTrue("the next-page tap target is entirely visible",
            pager.nextButton.getGlobalVisibleRect(nextBounds) && nextBounds.width() >= dp(48))
        listOf(activity.findViewById<View>(R.id.stampBack), undo, redo).forEach {
            assertTrue(it.width >= dp(48))
            assertTrue(it.height >= dp(48))
        }

        val row = activity.findViewById<LinearLayout>(R.id.stampToolRow)
        val scroll = row.findViewById<HorizontalScrollView>(R.id.swStripScroll)
        assertNull(row.background)
        val toolPager = requireNotNull(row.findViewById<View>(R.id.stampToolRailPager))
        assertEquals("full original rail width is split between viewport and pager",
            dp(widthDp - 32), scroll.width + toolPager.width)
        assertEquals("the pager owns its own 48dp, not an overlay", dp(48), toolPager.width)
        assertEquals(View.VISIBLE, row.findViewById<View>(R.id.swStripTrack).visibility)
        assertTrue(scroll.canScrollHorizontally(1))
        fun assertVisible(id: Int) {
            val cell = activity.findViewById<View>(id)
            scroll.scrollTo(cell.left, 0)
            assertEquals(dp(72), cell.width)
            assertTrue("tool ${activity.resources.getResourceEntryName(id)} fits at this scroll position",
                cell.left >= scroll.scrollX && cell.right <= scroll.scrollX + scroll.width)
            val label = cell.findViewById<TextView>(R.id.swStripLabel)
            val layout = requireNotNull(label.layout)
            assertTrue(layout.lineCount in 1..2)
            assertEquals(label.text.length, layout.getLineEnd(layout.lineCount - 1))
            for (line in 0 until layout.lineCount) assertEquals(0, layout.getEllipsisCount(line))
        }
        assertVisible(R.id.toolHighlight)
        listOf(R.id.toolStamp, R.id.toolWatermark, R.id.toolPageNumbers, R.id.toolRedact, R.id.toolDate)
            .forEach(::assertVisible)

        val delete = activity.findViewById<View>(R.id.deleteMark)
        val selection = activity.findViewById<View>(R.id.selectionArea)
        val save = activity.findViewById<View>(R.id.saveCopy)
        val footerPos = IntArray(2)
        val savePos = IntArray(2)
        assertEquals(View.GONE, delete.visibility)
        assertEquals(View.GONE, selection.visibility)
        save.getLocationInWindow(savePos)
        assertTrue("Save copy is laid out below the strip", save.isShown && save.height >= dp(48))

        activity.findViewById<View>(R.id.toolPageNumbers).performClick()
        layout(activity, widthDp, 800)
        assertTrue("the selected mark exposes its Delete action", delete.isShown)
        assertTrue(delete.height >= dp(48))
        delete.getLocationInWindow(footerPos)
        save.getLocationInWindow(savePos)
        assertTrue("the footer does not overlap Delete", savePos[1] >= footerPos[1] + delete.height)
    }

    private fun assertWholeSignToolPages(
        width: Int,
        expectedAtFirst: Int,
        language: String,
        effectiveFontScale: Float = 1f
    ) {
        val activity = editor(width, 800, StampEditorActivity.TOOL_SIGN)
        val configuration = activity.resources.configuration
        assertEquals(language, configuration.locales[0].language)
        assertEquals(effectiveFontScale, configuration.fontScale, 0.001f)
        val scroll = activity.findViewById<HorizontalScrollView>(R.id.swStripScroll)
        val contents = activity.findViewById<LinearLayout>(R.id.swStripContent)
        val pager = activity.findViewById<View>(R.id.stampToolRailPager)
        val position = activity.findViewById<TextView>(R.id.stampToolRailPosition)
        val canvas = activity.findViewById<StampCanvasView>(R.id.canvas)
        val markIds = List(contents.childCount) { contents.getChildAt(it).id }
        val allGroups = (markIds.size + expectedAtFirst - 1) / expectedAtFirst
        val moreAction = activity.findViewById<View>(R.id.toolMore)
        val moreLabel = activity.getString(R.string.astra_page_mark_options)
        assertEquals(moreLabel, moreAction.contentDescription.toString())
        val shortAndSpoken = listOf(
            Triple(R.id.toolDraw, R.string.stamp_sign_rail_draw, R.string.stamp_tool_draw),
            Triple(R.id.toolWatermark, R.string.stamp_sign_rail_watermark, R.string.stamp_tool_watermark),
            Triple(R.id.toolPageNumbers, R.string.stamp_sign_rail_page_numbers, R.string.stamp_tool_page_numbers)
        )
        for ((id, short, spoken) in shortAndSpoken) {
            val cell = activity.findViewById<View>(id)
            assertEquals(activity.getString(short),
                cell.findViewById<TextView>(R.id.swStripLabel).text.toString())
            assertEquals(activity.getString(spoken), cell.contentDescription.toString())
        }
        fun assertGroup(group: Int) {
            val x = scroll.scrollX
            val end = x + scroll.width
            val active = List(contents.childCount) { contents.getChildAt(it) }
                .filter { it.right > x && it.left < end }
            assertTrue("each intersecting action is completely inside the viewport",
                active.all { it.left >= x && it.right <= end && it.width == dp(72) })
            assertEquals(markIds.drop((group - 1) * expectedAtFirst).take(expectedAtFirst),
                active.map { it.id })
            for (cell in active) {
                val label = cell.findViewById<TextView>(R.id.swStripLabel)
                val laidOut = requireNotNull(label.layout) { "missing layout for " + label.text }
                assertTrue("one or two lines for " + label.text, laidOut.lineCount in 1..2)
                assertEquals("full text for " + label.text, label.text.length,
                    laidOut.getLineEnd(laidOut.lineCount - 1))
                for (line in 0 until laidOut.lineCount) assertEquals(0, laidOut.getEllipsisCount(line))
                assertTrue("label height fits for " + label.text,
                    laidOut.height <= label.height - label.totalPaddingTop - label.totalPaddingBottom)
                val bounds = android.graphics.Rect()
                assertTrue("complete label bounds visible for " + label.text,
                    label.getGlobalVisibleRect(bounds) &&
                        bounds.width() == label.width && bounds.height() == label.height)
            }
            assertEquals(activity.getString(R.string.astra_editing_tools), pager.contentDescription)
            assertNull("only the document pager should have a page number", position)
        }
        assertEquals(11, markIds.size)
        assertTrue(pager.width >= dp(48) && pager.height >= dp(48))
        assertTrue("the scroll fade never paints over these tools",
            activity.findViewById<View>(R.id.swStripFade).visibility != View.VISIBLE)
        assertGroup(1)

        val draw = activity.findViewById<View>(R.id.toolDraw)
        assertTrue(draw.requestFocusFromTouch())
        assertTrue(draw.performClick())
        layout(activity, width, 800)
        assertTrue("the real Draw action stays the same focused view on repaint",
            draw === activity.findViewById<View>(R.id.toolDraw) && draw.isFocused && draw.isSelected)

        assertTrue("the independent pager receives keyboard focus", pager.requestFocusFromTouch())
        val before = activity.editor.marks().toList()
        val page = activity.editor.currentPage
        val armed = canvas.tool
        val undo = activity.findViewById<View>(R.id.undo)
        val save = activity.findViewById<View>(R.id.saveCopy)
        val undoEnabled = undo.isEnabled
        val saveEnabled = save.isEnabled
        assertTrue(save.height >= dp(56))
        // The rail still supports direct scrolling and exposes complete, readable tool cells.
        for (group in 2..allGroups) {
            scroll.scrollTo((group - 1) * scroll.width, 0)
            assertGroup(group)
            if (R.id.toolWatermark in markIds.drop((group - 1) * expectedAtFirst).take(expectedAtFirst)) {
                assertTrue(activity.findViewById<View>(R.id.toolWatermark).performClick())
                val sheet = requireNotNull(org.robolectric.shadows.ShadowDialog.getLatestDialog())
                assertEquals(activity.getString(R.string.stamp_watermark_title),
                    sheet.findViewById<TextView>(R.id.swSheetTitle).text.toString())
                // The real text prompt only has Add and a header Close, not a secondary action.
                assertTrue(sheet.isShowing)
                val close = sheet.findViewById<View>(R.id.swSheetClose)
                assertTrue(close.isShown && close.isEnabled && close.isClickable)
                assertTrue(close.performClick())
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                assertFalse("dismissal closed the real Watermark prompt", sheet.isShowing)
                assertGroup(group)
            }
        }
        // From the last swipe position, every action is addressable by name in one sheet.
        assertTrue(pager.performClick())
        val chooser = requireNotNull(org.robolectric.shadows.ShadowDialog.getLatestDialog())
        assertEquals(activity.getString(R.string.astra_editing_tools),
            chooser.findViewById<TextView>(R.id.swSheetTitle).text)
        for (id in markIds) {
            val original = activity.findViewById<View>(id)
            val row = requireNotNull(chooser.findViewById<TextView>(id))
            assertEquals(original.contentDescription, row.text)
            assertEquals(original.isEnabled, row.isEnabled)
            assertEquals(original.isSelected, row.isSelected)
            assertTrue(row.minimumHeight >= dp(48))
        }
        assertTrue(chooser.findViewById<View>(R.id.toolMore).performClick())
        val more = requireNotNull(org.robolectric.shadows.ShadowDialog.getLatestDialog())
        assertEquals(activity.getString(R.string.j34_more),
            more.findViewById<TextView>(R.id.swSheetTitle).text.toString())
        assertTrue(more.findViewById<View>(R.id.swSheetClose).performClick())
        assertFalse(chooser.isShowing)
        assertGroup(allGroups)
        scroll.scrollTo(0, 0)
        assertGroup(1)
        assertEquals(before, activity.editor.marks().toList())
        assertEquals(page, activity.editor.currentPage)
        assertEquals(armed, canvas.tool)
        assertEquals(undoEnabled, undo.isEnabled)
        assertEquals(saveEnabled, save.isEnabled)
    }

    @Test @Config(qualifiers = "en-w412dp-h800dp-xhdpi")
    fun `Sign pager shows four whole tools and reaches real Watermark and More`() =
        assertWholeSignToolPages(412, 4, language = "en")

    @Test @Config(qualifiers = "hi-w320dp-h800dp-xhdpi")
    fun `Sign pager shows three whole tools at the compact floor`() =
        assertWholeSignToolPages(320, 3, language = "hi")

    @Test @Config(qualifiers = "hi-w412dp-h800dp-xhdpi")
    fun `Sign pager lays out all Hindi labels at the effective 130 percent cap`() {
        org.robolectric.RuntimeEnvironment.setFontScale(1.3f)
        try {
            assertWholeSignToolPages(412, 4, language = "hi", effectiveFontScale = 1.3f)
        } finally {
            org.robolectric.RuntimeEnvironment.setFontScale(1f)
        }
    }

    @Test @Config(qualifiers = "w360dp-h800dp-xhdpi")
    fun `Sign title rail and footer fit at 360 dp`() = assertSignChrome(360)

    @Test @Config(qualifiers = "w412dp-h800dp-xhdpi")
    fun `Sign title rail and footer fit at 412 dp`() = assertSignChrome(412)

    @Test @Config(qualifiers = "w360dp-h640dp")
    fun `rail is one full-width surface at 360 dp`() = assertOneSurface(360, 640)

    @Test @Config(qualifiers = "hi-w320dp-h568dp-xhdpi")
    fun `compact editor leaves room for the page without clipping history actions`() {
        org.robolectric.RuntimeEnvironment.setFontScale(1.3f)
        try {
            val screen = editor(320, 568, StampEditorActivity.TOOL_SIGN, "Field notes 2026", pages = 3)
            assertTrue(screen.findViewById<View>(R.id.canvas).height >= dp(145))
            for (id in listOf(R.id.undo, R.id.redo)) {
                val button = screen.findViewById<TextView>(id)
                assertTrue(button.width >= dp(48) && button.height >= dp(48))
                val layout = requireNotNull(button.layout)
                assertEquals(button.text.length, layout.getLineEnd(layout.lineCount - 1))
                assertTrue(layout.height <= button.height)
                for (line in 0 until layout.lineCount) assertEquals(0, layout.getEllipsisCount(line))
            }
        } finally {
            org.robolectric.RuntimeEnvironment.setFontScale(1f)
        }
    }

    @Test @Config(qualifiers = "w320dp-h568dp")
    fun `rail is one full-width surface at 320 dp`() = assertOneSurface(320, 568)

    @Test @Config(qualifiers = "w320dp-h568dp")
    fun `armed hint is inset helper text`() = assertHintIsHelperText(320, 568)
}
