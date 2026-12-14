package com.scanwhirl.app.ui.stamp

import android.app.Application
import android.content.res.Configuration
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.store.DocFixtures
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.util.PageStamp
import com.scanwhirl.app.util.ResetDialogShadowsRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

/**
 * Device review finding: the More sheet stacked text-width pills and grew past the window, so
 * Draw and later rows were cut off at 360 dp. It must be full-width rows in a bounded, scrolling
 * viewport at 320/360 dp and font 1.0/2.0.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class MoreSheetLayoutTest {
    @get:Rule val dialogs = ResetDialogShadowsRule()
    private val app: Application get() = ApplicationProvider.getApplicationContext()

    private fun openMore(fontScale: Float): Pair<View, ViewGroup> {
        val res = app.resources
        val config = Configuration(res.configuration)
        config.fontScale = fontScale
        res.updateConfiguration(config, res.displayMetrics)
        res.displayMetrics.scaledDensity = res.displayMetrics.density * fontScale

        val id = DocFixtures.saved(ScanRepository(app), app, pages = 3)
        val activity = Robolectric.buildActivity(
            StampEditorActivity::class.java,
            StampEditorActivity.intent(app, id, StampEditorActivity.TOOL_REDACT)
        ).setup().get()
        activity.editor.add(PageStamp.Mark.Redact(PageStamp.Box(.1f, .1f, .4f, .2f)))
        activity.refresh()
        val more = activity.findViewById<View>(R.id.toolMore)
        assertTrue(more.isShown && more.performClick())
        val dialog = ShadowDialog.getLatestDialog()!!
        val root = dialog.window!!.decorView
        val width = res.displayMetrics.widthPixels
        val height = res.displayMetrics.heightPixels
        root.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.AT_MOST)
        )
        root.layout(0, 0, root.measuredWidth, root.measuredHeight)
        val viewport = J34TestFlow.all(root).first { it.tag == "bounded-body" } as ViewGroup
        return root to viewport
    }

    private fun assertMore(fontScale: Float) {
        val (root, viewport) = openMore(fontScale)
        // S2-8: SwSheet re-hosts the bare viewport as its body, so the rows now live under
        // swSheetContent; the viewport's direct child is the sheet body column.
        val content = (viewport.findViewById<ViewGroup>(R.id.swSheetContent)).getChildAt(0) as ViewGroup
        val rows = (0 until content.childCount).map { content.getChildAt(it) }
            .filterIsInstance<android.widget.LinearLayout>()
        val density = app.resources.displayMetrics.density
        val hideActions = listOf(R.string.j34_marks, R.string.v2v_apply_signature_short, R.string.j34_position,
            R.string.j34_add_box, R.string.stamp_delete, R.string.j34_zoom_in, R.string.j34_zoom_out,
            R.string.j34_page_jump, R.string.j34_help).map(app::getString)
        assertEquals("the Hide journey offers every applicable action", hideActions,
            rows.map { (it.getChildAt(1) as TextView).text.toString() })
        rows.forEach { row ->
            val params = row.layoutParams as ViewGroup.MarginLayoutParams
            assertEquals("every row spans the sheet", ViewGroup.LayoutParams.MATCH_PARENT, params.width)
            assertTrue("rows keep the 48 dp floor", row.minimumHeight >= (48 * density).toInt() - 1)
        }
        assertTrue(
            "the sheet never grows past the window (${root.measuredHeight} > ${app.resources.displayMetrics.heightPixels})",
            root.measuredHeight <= app.resources.displayMetrics.heightPixels
        )
        assertTrue("the rows scroll inside the window", viewport.height < app.resources.displayMetrics.heightPixels)
        val body = viewport.getChildAt(0)
        assertTrue(
            "content taller than the viewport is reachable",
            body.height > viewport.height - viewport.paddingTop - viewport.paddingBottom
        )
        // S2-8: the last row must be whole at the end of the scroll, not sliced at the edge.
        viewport.scrollTo(0, body.height)
        val last = content.getChildAt(content.childCount - 1)
        val lastAt = IntArray(2)
        val viewportAt = IntArray(2)
        last.getLocationOnScreen(lastAt)
        viewport.getLocationOnScreen(viewportAt)
        assertTrue(
            "the last row is fully inside the viewport when scrolled to the end " +
                "(row ${lastAt[1]}..${lastAt[1] + last.height}, viewport " +
                "${viewportAt[1]}..${viewportAt[1] + viewport.height})",
            lastAt[1] >= viewportAt[1] &&
                lastAt[1] + last.height <= viewportAt[1] + viewport.height
        )
    }

    private fun openReview(fontScale: Float): Pair<View, View> {
        val res = app.resources
        val config = Configuration(res.configuration)
        config.fontScale = fontScale
        res.updateConfiguration(config, res.displayMetrics)
        res.displayMetrics.scaledDensity = res.displayMetrics.density * fontScale

        val id = DocFixtures.saved(ScanRepository(app), app, pages = 3)
        val activity = Robolectric.buildActivity(
            StampEditorActivity::class.java,
            StampEditorActivity.intent(app, id, StampEditorActivity.TOOL_REDACT)
        ).setup().get()
        activity.editor.add(PageStamp.Mark.Redact(PageStamp.Box(.1f, .1f, .4f, .2f)))
        activity.refresh()
        activity.openReview()
        val dialog = ShadowDialog.getLatestDialog()!!
        val root = dialog.window!!.decorView
        val width = res.displayMetrics.widthPixels
        val height = res.displayMetrics.heightPixels
        root.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.AT_MOST)
        )
        root.layout(0, 0, root.measuredWidth, root.measuredHeight)
        val primary = J34TestFlow.all(root).first { it.id == R.id.swSheetPrimary }
        return root to primary
    }

    /** Device finding: the review body overflowed 320 dp and hid its own Save button. */
    @Test @Config(qualifiers = "w320dp-h568dp")
    fun `review body is bounded at 320 dp font 2`() {
        val (root, _) = openReview(2f)
        val viewport = J34TestFlow.all(root).first { it.tag == "review-body" } as ViewGroup
        assertTrue(
            "the review body is the bare, normally intercepting sheet viewport",
            viewport is androidx.core.widget.NestedScrollView
        )
        assertEquals("no fixed nested frame inside the review viewport", 1, viewport.childCount)
        assertTrue(
            "the review body is bounded (${viewport.height} of ${app.resources.displayMetrics.heightPixels})",
            viewport.height < app.resources.displayMetrics.heightPixels
        )
        assertTrue(
            "the body scrolls instead of pushing the footer",
            viewport.getChildAt(0).height > viewport.height
        )
    }

    @Test @Config(qualifiers = "w320dp-h568dp")
    fun `more sheet is full width and scrolls at 320 dp`() = assertMore(1f)

    @Test @Config(qualifiers = "w320dp-h568dp")
    fun `more sheet fits at 320 dp font 2`() = assertMore(2f)

    @Test @Config(qualifiers = "w360dp-h640dp")
    fun `more sheet is full width and scrolls at 360 dp`() = assertMore(1f)

    @Test @Config(qualifiers = "w360dp-h640dp")
    fun `more sheet fits at 360 dp font 2`() = assertMore(2f)
}
