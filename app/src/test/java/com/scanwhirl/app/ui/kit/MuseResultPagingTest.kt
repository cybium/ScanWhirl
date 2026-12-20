package com.scanwhirl.app.ui.kit

import android.app.Activity
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.TextView
import androidx.core.view.ViewCompat
import com.scanwhirl.app.R
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w320dp-h568dp-xhdpi")
class MuseResultPagingTest {
    private fun layOut(strip: SwToolStrip) {
        val width = SwStyle.dp(strip.context, 320f)
        val height = SwStyle.dp(strip.context, 200f)
        repeat(4) {
            strip.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.AT_MOST))
            strip.layout(0, 0, width, strip.measuredHeight)
            strip.refresh()
        }
    }

    @Test fun pagingExposesTheWholeFinalChipAndReturnsWithoutTakingAnAction() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val a = controller.get()
            var calls = 0
            val actions = (1..8).map {
                SwToolStrip.ChipItem(null, "Document action $it") { calls++ }
            }
            val strip = SwToolStrip.chips(a, actions).apply { enableActionPaging() }
            a.setContentView(strip)
            layOut(strip)
            val pager = strip.findViewById<View>(R.id.museResultRailPager)
            val rail = strip.findViewById<HorizontalScrollView>(R.id.swStripScroll)
            val position = pager.findViewById<TextView>(R.id.museResultRailPosition)
            val firstPosition = position.text.toString()
            val firstGroupDescription = ViewCompat.getStateDescription(pager)
            assertTrue("first group shows visible progress", firstPosition.startsWith("1 / "))
            assertNotNull(firstGroupDescription)
            val content = strip.findViewById<ViewGroup>(R.id.swStripContent)
            assertTrue(pager.isShown && pager.isFocusable)
            assertEquals(a.getString(R.string.muse_next_actions), pager.contentDescription)
            assertTrue(pager.width >= SwStyle.dp(a, 48f) && pager.height >= SwStyle.dp(a, 48f))
            var advances = 0
            while (rail.canScrollHorizontally(1) && advances < actions.size + 1) {
                val before = rail.scrollX
                val previousPosition = position.text.toString()
                assertTrue(pager.performClick())
                strip.refresh()
                assertTrue("every forward press advances", rail.scrollX > before)
                assertNotEquals("the actual advance changes the visible group", previousPosition,
                    position.text.toString())
                advances++
            }
            assertTrue(advances > 0)
            val terminal = content.getChildAt(content.childCount - 1)
            assertTrue("last complete chip inside the viewport",
                terminal.left >= rail.scrollX && terminal.right <= rail.scrollX + rail.width)
            assertEquals(a.getString(R.string.muse_first_actions), pager.contentDescription)
            assertEquals(a.getString(R.string.page_indicator, advances + 1, advances + 1),
                position.text.toString())
            assertEquals(a.getString(R.string.muse_action_group, advances + 1, advances + 1),
                ViewCompat.getStateDescription(pager))
            assertTrue(pager.performClick())
            strip.refresh()
            assertEquals(0, rail.scrollX)
            assertEquals(firstPosition, position.text.toString())
            assertEquals(firstGroupDescription, ViewCompat.getStateDescription(pager))
            assertEquals(a.getString(R.string.muse_next_actions), pager.contentDescription)
            assertEquals("navigation did not invoke an output action", 0, calls)
        } finally { controller.destroy() }
    }

    @Test fun shortRailAndOtherCallersDoNotPayForPaging() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val a = controller.get()
            val strip = SwToolStrip.chips(a, listOf(SwToolStrip.ChipItem(null, "Open")))
            a.setContentView(strip)
            layOut(strip)
            assertNull(strip.findViewById<View>(R.id.museResultRailPager))
            strip.enableActionPaging()
            layOut(strip)
            assertEquals(View.GONE, strip.findViewById<View>(R.id.museResultRailPager).visibility)
            assertEquals(strip.width, strip.findViewById<View>(R.id.swStripScroll).width)
        } finally { controller.destroy() }
    }
}
