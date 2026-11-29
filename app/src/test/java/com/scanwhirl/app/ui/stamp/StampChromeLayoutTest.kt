package com.scanwhirl.app.ui.stamp

import android.app.Application
import android.graphics.drawable.ColorDrawable
import android.view.View
import androidx.core.content.ContextCompat
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.store.DocFixtures
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.ui.kit.SwEditorToolRail
import com.scanwhirl.app.ui.kit.SwStyle
import com.scanwhirl.app.ui.kit.SwToolCell
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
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

    private fun editor(widthDp: Int, heightDp: Int): StampEditorActivity {
        val id = DocFixtures.saved(ScanRepository(app), app, pages = 1)
        val activity = Robolectric.buildActivity(
            StampEditorActivity::class.java,
            StampEditorActivity.intent(app, id, StampEditorActivity.TOOL_REDACT)
        ).setup().get()
        layout(activity, widthDp, heightDp)
        return activity
    }

    private fun dp(value: Int): Int =
        (value * app.resources.displayMetrics.density).toInt()

    private fun assertOneSurface(widthDp: Int, heightDp: Int) {
        val activity = editor(widthDp, heightDp)
        val scroll = activity.findViewById<android.widget.HorizontalScrollView>(R.id.toolScroll)
        val rail = activity.findViewById<SwEditorToolRail>(R.id.swEditorToolRail)
        val save = activity.findViewById<View>(R.id.saveCopy)
        val surface = SwStyle.color(activity, R.color.tok_surface)

        assertEquals(
            "the rail surface and its container are one excluded token",
            surface, (scroll.background as ColorDrawable).color
        )
        assertEquals(
            "the rail paints the same surface as its container",
            surface, (rail.background as ColorDrawable).color
        )
        assertTrue(
            "the rail spans the strip instead of stopping after More " +
                "(${rail.width} of ${scroll.width - scroll.paddingEnd})",
            rail.width >= scroll.width - scroll.paddingEnd - 1
        )
        // The first rail cell and the full-width commit share one content gutter.
        val cell = rail.getChildAt(0)
        val cellAt = IntArray(2)
        val saveAt = IntArray(2)
        cell.getLocationInWindow(cellAt)
        save.getLocationInWindow(saveAt)
        assertEquals(
            "the rail and the commit share one gutter",
            saveAt[0].toFloat(), cellAt[0].toFloat(), 1f
        )
        assertTrue("the commit is the full-width footer", save.width > rail.width / 2)
    }

    private fun assertHintIsHelperText(widthDp: Int, heightDp: Int) {
        val activity = editor(widthDp, heightDp)
        val hint = activity.findViewById<View>(R.id.hint)
        val rail = activity.findViewById<SwEditorToolRail>(R.id.swEditorToolRail)
        rail.getChildAt(0).performClick()
        assertEquals("the armed hint is shown", View.VISIBLE, hint.visibility)
        assertNull("the armed hint is not a bordered input", hint.background)
        assertTrue(
            "the armed hint is inset from the screen edge",
            hint.paddingLeft >= dp(24) - 1
        )
    }

    @Test @Config(qualifiers = "w360dp-h640dp")
    fun `rail is one full-width surface at 360 dp`() = assertOneSurface(360, 640)

    @Test @Config(qualifiers = "w320dp-h568dp")
    fun `rail is one full-width surface at 320 dp`() = assertOneSurface(320, 568)

    @Test @Config(qualifiers = "w320dp-h568dp")
    fun `armed hint is inset helper text`() = assertHintIsHelperText(320, 568)

    @Test @Config(qualifiers = "w360dp-h640dp")
    fun `hide box keeps the shared redact glyph`() {
        val activity = editor(360, 640)
        val rail = activity.findViewById<SwEditorToolRail>(R.id.swEditorToolRail)
        val cell = rail.getChildAt(0) as SwToolCell
        assertEquals("the armed tool is Hide box", "hide", cell.tag)
        assertNotNull("the Hide box cell has a glyph", cell.glyph.drawable)
        assertEquals(
            "Hide box references the same redact glyph as the hub",
            ContextCompat.getDrawable(activity, R.drawable.ic_sym_ink_eraser)!!.constantState,
            cell.glyph.drawable.constantState
        )
        assertTrue(cell.labelView.text.toString().isNotEmpty())
    }
}
