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
        assertEquals(dp(widthDp - 32), scroll.width)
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

    @Test @Config(qualifiers = "w360dp-h800dp-xhdpi")
    fun `Sign title rail and footer fit at 360 dp`() = assertSignChrome(360)

    @Test @Config(qualifiers = "w412dp-h800dp-xhdpi")
    fun `Sign title rail and footer fit at 412 dp`() = assertSignChrome(412)

    @Test @Config(qualifiers = "w360dp-h640dp")
    fun `rail is one full-width surface at 360 dp`() = assertOneSurface(360, 640)

    @Test @Config(qualifiers = "w320dp-h568dp")
    fun `rail is one full-width surface at 320 dp`() = assertOneSurface(320, 568)

    @Test @Config(qualifiers = "w320dp-h568dp")
    fun `armed hint is inset helper text`() = assertHintIsHelperText(320, 568)
}
