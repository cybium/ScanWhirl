package com.scanwhirl.app.ui.stamp

import android.app.Application
import android.content.res.Configuration
import android.os.Looper
import android.view.View
import android.widget.CheckBox
import android.widget.TextView
import androidx.core.widget.NestedScrollView
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.store.DocFixtures
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.util.PageStamp
import com.scanwhirl.app.util.ResetDialogShadowsRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.time.Duration

/**
 * ST2 (S1 on the phone): the redaction review body was a measured frame nested inside the
 * sheet's own locked scroll and it opened scrolled past the mode/status rows, so "I checked every
 * page" could not be reached by touch or focus. These tests pin the fix's delivery contract:
 *
 *  - ONE bare, normally intercepting scroll replaces the sheet body; there is no fixed nested
 *    frame, and the first paint is at the top (modes and status stay on screen);
 *  - the acknowledgement is inside that scroll, after the pager and before the pinned commit;
 *  - while disabled it is still visible; once the drawn Hidden dwell completes it is enabled,
 *    reachable by scrolling and checkable, and the pinned commit follows it;
 *  - Original still clears and denies the acknowledgement.
 *
 * The CI atlas journey (`j34-hide`) taps the acknowledgement through the real accessibility tree,
 * so touch reachability is proven on a device, not only in Robolectric.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class ReviewReachabilityTest {
    @get:Rule val dialogs = ResetDialogShadowsRule()
    private val app: Application get() = ApplicationProvider.getApplicationContext()

    private fun setFontScale(fontScale: Float) {
        val res = app.resources
        val config = Configuration(res.configuration)
        config.fontScale = fontScale
        res.updateConfiguration(config, res.displayMetrics)
        res.displayMetrics.scaledDensity = res.displayMetrics.density * fontScale
    }

    private fun find(root: View, tag: String): View =
        J34TestFlow.all(root).first { it.tag == tag }

    private fun openReview(): View {
        val id = DocFixtures.saved(ScanRepository(app), app, pages = 3)
        val screen = Robolectric.buildActivity(
            StampEditorActivity::class.java,
            StampEditorActivity.intent(app, id, StampEditorActivity.TOOL_REDACT)
        ).setup().get()
        screen.editor.add(PageStamp.Mark.Redact(PageStamp.Box(.1f, .1f, .4f, .2f)))
        screen.refresh()
        screen.openReview()
        val dialog = ShadowDialog.getLatestDialog()!!
        val root = dialog.window!!.decorView
        val dm = app.resources.displayMetrics
        root.measure(
            View.MeasureSpec.makeMeasureSpec(dm.widthPixels, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(dm.heightPixels, View.MeasureSpec.AT_MOST)
        )
        root.layout(0, 0, root.measuredWidth, root.measuredHeight)
        return root
    }

    /** Vertical offset of [view] inside [container], walking the real parent chain. */
    private fun offsetWithin(view: View, container: View): Int {
        var y = 0
        var cursor: View? = view
        while (cursor != null && cursor !== container) {
            y += cursor.top
            cursor = cursor.parent as? View
        }
        return y
    }

    private fun visibleWithin(view: View, container: View): Boolean {
        val at = IntArray(2)
        val containerAt = IntArray(2)
        view.getLocationOnScreen(at)
        container.getLocationOnScreen(containerAt)
        return at[1] >= containerAt[1] &&
            at[1] + view.height <= containerAt[1] + container.height
    }

    private fun isInside(view: View, container: View): Boolean {
        var cursor: View? = view.parent as? View
        while (cursor != null) {
            if (cursor === container) return true
            cursor = cursor.parent as? View
        }
        return false
    }

    private fun assertReachableAt(fontScale: Float, mustScroll: Boolean) {
        setFontScale(fontScale)
        val root = openReview()
        val viewport = find(root, "review-body") as NestedScrollView
        val content = viewport.getChildAt(0)
        val check = find(root, "review-checked") as CheckBox
        val preview = find(root, "review-page") as StampCanvasView
        val status = find(root, "review-status") as TextView
        val save = root.findViewById<View>(R.id.swSheetPrimary)

        // One bare viewport, not a measured frame nested inside the sheet's locked body.
        assertEquals("the review body is a single scroll", 1, viewport.childCount)
        assertTrue("the body is bounded by the sheet", viewport.height < app.resources.displayMetrics.heightPixels)
        if (mustScroll) {
            assertTrue("the body actually needs to scroll", content.height > viewport.height)
        }
        assertEquals("the review opens at the top", 0, viewport.scrollY)
        assertTrue("the mode/status rows are on screen at first paint", visibleWithin(status, viewport))

        // The acknowledgement sits inside the scroll after the pager; the commit is pinned outside.
        assertTrue("the acknowledgement scrolls with the body", isInside(check, viewport))
        assertFalse("the commit is pinned below the scroll", isInside(save, viewport))
        val next = requireNotNull(root.findViewById<View>(R.id.hideReviewNext))
        assertEquals(app.getString(R.string.stamp_next_page), next.contentDescription)
        val pager = next.parent as View
        val zoomIn = requireNotNull(root.findViewById<View>(R.id.hideReviewZoomIn))
        val zoomOut = requireNotNull(root.findViewById<View>(R.id.hideReviewZoomOut))
        val previous = requireNotNull(root.findViewById<View>(R.id.hideReviewPrevious))
        val step = root.findViewById<TextView>(R.id.hideReviewStep)
        val touch = (48f * root.resources.displayMetrics.density + .5f).toInt()
        listOf(previous, next, zoomOut, zoomIn).forEach {
            assertTrue("true minimum hit area", it.width >= touch && it.height >= touch)
            assertTrue("keyboard target", it.isFocusable)
            assertEquals("named button", "android.widget.Button", it.createAccessibilityNodeInfo().className)
        }
        assertEquals(app.getString(R.string.stamp_prev_page), previous.contentDescription)
        assertEquals(app.getString(R.string.j34_zoom_out), zoomOut.contentDescription)
        assertEquals(app.getString(R.string.j34_zoom_in), zoomIn.contentDescription)
        assertEquals(app.getString(R.string.hide_review_affected_step, 1, 1), step.text.toString())
        assertFalse(previous.isEnabled)
        assertFalse(next.isEnabled)
        assertTrue("each zoom key has its own target", zoomOut.right < zoomIn.left)
        zoomIn.performClick()
        assertEquals(1.5f, preview.zoom, .01f)
        zoomOut.performClick()
        assertEquals(1f, preview.zoom, .01f)
        assertTrue("the acknowledgement follows the page pager", check.top >= pager.bottom)

        // Disabled is visible, not hidden.
        assertFalse("the acknowledgement starts locked", check.isEnabled)
        assertEquals("a locked acknowledgement is still visible", View.VISIBLE, check.visibility)
        assertTrue("a locked acknowledgement is on the surface", check.isShown)

        // A real person scrolls the review to look at the drawn Hidden page, then to the box.
        viewport.scrollTo(0, offsetWithin(preview, viewport))
        assertTrue("scrolling reaches the Hidden preview", visibleWithin(preview, viewport))
        J34TestFlow.drawReview()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(700))
        assertTrue("the drawn Hidden dwell unlocks the acknowledgement", check.isEnabled)

        viewport.scrollTo(0, offsetWithin(check, viewport))
        assertTrue("scrolling reaches the acknowledgement", visibleWithin(check, viewport))
        assertTrue("the unlocked acknowledgement is focusable", check.isFocusable)
        check.performClick()
        assertTrue("touch/click checks the acknowledgement", check.isChecked)
        assertTrue("the pinned commit follows the checked acknowledgement", save.isEnabled)

        // Original still denies, and the label stays visible while it is disabled again.
        find(root, "review-original").performClick()
        assertFalse("Original denies the commit", save.isEnabled)
        assertFalse("Original clears the acknowledgement", check.isChecked)
        assertFalse("Original locks the acknowledgement", check.isEnabled)
        assertEquals("the locked label stays visible", View.VISIBLE, check.visibility)
    }

    @Test @Config(qualifiers = "w320dp-h568dp")
    fun `acknowledgement is reachable and checkable at 320 dp font 2`() = assertReachableAt(2f, mustScroll = true)

    @Test @Config(qualifiers = "w360dp-h640dp")
    fun `acknowledgement is reachable and checkable at 360 dp font 1`() = assertReachableAt(1f, mustScroll = false)
}
