package com.scanwhirl.app.ui.shell

import android.app.Activity
import android.graphics.Rect
import android.os.Parcelable
import android.util.SparseArray
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.scanwhirl.app.R
import com.scanwhirl.app.ui.kit.ToolRegistry
import com.scanwhirl.app.ui.kit.ToolStatus
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * P1: "All N Pro tools" expands every enabled Pro tool in place, in the same two-column tile
 * style as the summary grid. It never navigates to Tools and never starts a purchase.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ProToolsExpandTest {

    private var controller: org.robolectric.android.controller.ActivityController<Activity>? = null

    private data class Counters(
        var all: Int = 0,
        var buy: Int = 0,
        var close: Int = 0,
        var restore: Int = 0
    )

    @After
    fun tearDown() {
        controller?.pause()?.stop()?.destroy()
        controller = null
        RuntimeEnvironment.setQualifiers("en-rUS-w360dp-h800dp-xhdpi")
    }

    private fun screen(lang: String = "en"): Triple<Activity, ProScreen, Counters> {
        RuntimeEnvironment.setQualifiers("$lang-w360dp-h800dp-xhdpi")
        controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller!!.get()
        val counters = Counters()
        val pro = ProScreen(activity, object : ProScreen.Callbacks {
            override fun onClose() { counters.close++ }
            override fun onBuy() { counters.buy++ }
            override fun onRestore() { counters.restore++ }
            override fun onSeeAllProTools() { counters.all++ }
        })
        activity.setContentView(pro)
        controller!!.visible()
        return Triple(activity, pro, counters)
    }

    private fun layout(activity: Activity, pro: ProScreen, heightDp: Int = 800) {
        val d = activity.resources.displayMetrics.density
        val w = (360 * d).toInt()
        val h = (heightDp * d).toInt()
        repeat(3) {
            // The click changed visibility and text; force the manual traverse to include it.
            pro.requestLayout()
            pro.measure(
                View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)
            )
            pro.layout(0, 0, w, h)
        }
    }

    private fun rows(panel: View): List<ViewGroup> {
        val box = panel as ViewGroup
        return (0 until box.childCount).map { box.getChildAt(it) as ViewGroup }
    }

    private fun cells(panel: View): List<LinearLayout> {
        val out = mutableListOf<LinearLayout>()
        for (row in rows(panel)) {
            for (i in 0 until row.childCount) {
                (row.getChildAt(i) as? LinearLayout)?.let { out += it }
            }
        }
        return out
    }

    private fun label(cell: ViewGroup): TextView =
        (0 until cell.childCount).map { cell.getChildAt(it) }.filterIsInstance<TextView>().single()

    private fun icon(cell: ViewGroup): ImageView =
        (0 until cell.childCount).map { cell.getChildAt(it) }.filterIsInstance<ImageView>().single()

    private fun proTools() =
        ToolRegistry.all.filter { it.pro && it.status != ToolStatus.SOON }

    @Test(timeout = 30_000)
    fun `tapping All Pro tools expands in place and never navigates or buys`() {
        val (activity, pro, counters) = screen()
        layout(activity, pro)
        val more = pro.findViewById<View>(R.id.swProMore) as TextView
        assertEquals(
            activity.getString(R.string.copydiet_pro2_all_tools, ToolRegistry.proCount()),
            more.text.toString()
        )
        assertEquals(View.GONE, pro.allToolsPanelForTest().visibility)

        more.performClick()
        layout(activity, pro)

        assertEquals("no Tools navigation", 0, counters.all)
        assertEquals("no purchase starts", 0, counters.buy)
        assertEquals("the Pro screen stays open", 0, counters.close)
        assertSame(
            "the same Pro screen is still the activity's content",
            pro,
            activity.findViewById<View>(R.id.swProScreen)
        )
        assertTrue("the Pro screen is still attached", pro.isAttachedToWindow)
        assertEquals(View.VISIBLE, pro.allToolsPanelForTest().visibility)
        assertEquals(
            "the summary grid is replaced, not repeated",
            View.GONE,
            pro.summaryGridForTest().visibility
        )
        assertEquals(
            activity.getString(R.string.copydiet_pro2_show_fewer),
            more.text.toString()
        )
        assertTrue("the control keeps a 48dp target", more.minimumHeight >= dp(activity, 48f))
        val parent = pro.allToolsPanelForTest().parent as ViewGroup
        assertEquals(
            "the list opens directly beneath its trigger",
            parent.indexOfChild(more) + 1,
            parent.indexOfChild(pro.allToolsPanelForTest())
        )
    }

    @Test(timeout = 30_000)
    fun `the expanded list holds exactly the enabled Pro tools from the registry`() {
        val (activity, pro, _) = screen()
        layout(activity, pro)
        (pro.findViewById<View>(R.id.swProMore) as TextView).performClick()
        layout(activity, pro)

        val expected = proTools()
        assertEquals("the registry count is the honest number", ToolRegistry.proCount(), expected.size)
        assertTrue("nothing SOON or disabled is advertised", expected.all { it.status == ToolStatus.READY })

        val cells = cells(pro.allToolsPanelForTest())
        assertEquals("one tile per enabled Pro tool", expected.size, cells.size)
        assertEquals(
            "every tile is in catalogue order with its name",
            expected.map { activity.getString(it.title) },
            cells.map { label(it).text.toString() }
        )
        for (cell in cells) {
            assertNotNull("every tile keeps its icon", icon(cell).drawable)
        }

        val labels = cells.map { label(it).text.toString() }
        for (heldOff in ToolRegistry.dormant.filter { it.pro }) {
            assertFalse(
                "held-off Pro tool ${heldOff.id} must not appear",
                labels.contains(activity.getString(heldOff.title))
            )
        }

        // The replaced summary is gone, so no visible tile repeats another visible tile.
        assertFalse("the bundled summary is not visible", pro.summaryGridForTest().isShown)
        val visible = cells(pro.allToolsPanelForTest())
            .filter { it.isShown }
            .map { label(it).text.toString() }
        assertEquals("no visible tool title appears twice", visible.size, visible.toSet().size)
    }

    @Test(timeout = 30_000)
    fun `expanding replaces the summary grid and collapsing restores it`() {
        val (activity, pro, _) = screen()
        layout(activity, pro)
        val summary = pro.summaryGridForTest()
        val panel = pro.allToolsPanelForTest()
        assertEquals(View.VISIBLE, summary.visibility)
        assertEquals(View.GONE, panel.visibility)

        (pro.findViewById<View>(R.id.swProMore) as TextView).performClick()
        layout(activity, pro)
        assertEquals("the summary grid is gone while expanded", View.GONE, summary.visibility)
        assertEquals(View.VISIBLE, panel.visibility)

        (pro.findViewById<View>(R.id.swProMore) as TextView).performClick()
        layout(activity, pro)
        assertEquals("the summary grid returns when collapsed", View.VISIBLE, summary.visibility)
        assertEquals(View.GONE, panel.visibility)
    }

    @Test(timeout = 30_000)
    fun `a second tap collapses the list and restores the counted control`() {
        val (activity, pro, _) = screen()
        layout(activity, pro)
        val more = pro.findViewById<View>(R.id.swProMore) as TextView
        more.performClick()
        layout(activity, pro)
        assertEquals(View.VISIBLE, pro.allToolsPanelForTest().visibility)

        more.performClick()
        layout(activity, pro)
        assertEquals(View.GONE, pro.allToolsPanelForTest().visibility)
        assertEquals("the summary grid comes back", View.VISIBLE, pro.summaryGridForTest().visibility)
        assertEquals(
            activity.getString(R.string.copydiet_pro2_all_tools, ToolRegistry.proCount()),
            more.text.toString()
        )
        assertFalse(pro.isExpandedForTest())
    }

    @Test(timeout = 30_000)
    fun `the trigger flips its chevron and tells accessibility whether the list is open`() {
        val (activity, pro, _) = screen()
        layout(activity, pro)
        val more = pro.findViewById<View>(R.id.swProMore) as TextView
        assertEquals("collapsed chevron points down", R.drawable.ic_chevron_down, pro.moreChevronForTest())
        assertEquals(
            "collapsed state is announced",
            activity.getString(R.string.copydiet_pro2_tools_collapsed),
            more.createAccessibilityNodeInfo().stateDescription
        )

        more.performClick()
        layout(activity, pro)
        assertEquals("expanded chevron points up", R.drawable.ic_chevron_up, pro.moreChevronForTest())
        assertEquals(
            "expanded state is announced",
            activity.getString(R.string.copydiet_pro2_tools_expanded),
            more.createAccessibilityNodeInfo().stateDescription
        )

        more.performClick()
        assertEquals("collapsing points the chevron down again", R.drawable.ic_chevron_down, pro.moreChevronForTest())
    }

    @Test(timeout = 30_000)
    fun `expanding keeps the trigger under the finger`() {
        val (activity, pro, _) = screen()
        pro.setPrice("$4.99")
        // A short viewport leaves enough scroll range to compensate for the hidden summary.
        layout(activity, pro, heightDp = 360)
        val page = scroller(pro)
        val more = pro.findViewById<View>(R.id.swProMore) as TextView
        val summaryHeight = pro.summaryGridForTest().height
        // Put the whole trigger comfortably in view, deeper than the summary is tall, so a
        // full scroll compensation must be possible.
        val content = page.getChildAt(0) as ViewGroup
        val triggerRect = Rect()
        content.offsetDescendantRectToMyCoords(more, triggerRect)
        val maxScroll = (content.height - page.height + page.paddingTop + page.paddingBottom)
            .coerceAtLeast(0)
        val target = (triggerRect.top - dp(activity, 24f))
            .coerceAtLeast(summaryHeight)
            .coerceAtMost(maxScroll)
        page.scrollTo(0, target)
        assertEquals("the test's scroll target is reachable", target, page.scrollY)

        val beforeScroll = page.scrollY
        assertTrue(
            "the page can scroll further than the summary is tall ($beforeScroll vs $summaryHeight)",
            beforeScroll >= summaryHeight
        )

        val before = triggerTopInViewport(page, more)
        assertTrue("the trigger is on screen before the tap", before >= 0)
        assertTrue(
            "the whole trigger is visible before the tap ($before + ${more.height} vs ${page.height})",
            before + more.height <= page.height
        )

        val beforeContentBottom = content.bottom
        more.performClick()
        layout(activity, pro, heightDp = 360)

        assertEquals(
            "the page scrolls up by exactly the hidden summary's height " +
                "(summary=$summaryHeight, scroll=$beforeScroll->${page.scrollY})",
            beforeScroll - summaryHeight,
            page.scrollY
        )
        val after = triggerTopInViewport(page, more)
        assertTrue(
            "the trigger stays at the same screen position ($before -> $after; " +
                "content ${beforeContentBottom}->${content.bottom}, " +
                "summary ${pro.summaryGridForTest().height} " +
                "${pro.summaryGridForTest().visibility}/${pro.allToolsPanelForTest().visibility}, " +
                "panel ${pro.allToolsPanelForTest().height}, " +
                "scroll $beforeScroll->${page.scrollY}, page ${page.height})",
            kotlin.math.abs(after - before) <= 1
        )
        assertTrue("the trigger is still on screen", after >= 0)
        assertTrue(
            "the trigger is not pushed below the viewport " +
                "(after=$after h=${more.height} page=${page.height} before=$before)",
            after + more.height <= page.height
        )
    }

    private fun triggerTopInViewport(page: ScrollView, more: View): Int {
        val content = page.getChildAt(0) as ViewGroup
        val rect = Rect()
        content.offsetDescendantRectToMyCoords(more, rect)
        return rect.top - page.scrollY
    }

    @Test(timeout = 30_000)
    fun `the last tool scrolls fully clear of the sticky offer by 16dp`() {
        val (activity, pro, _) = screen()
        pro.setPrice("$4.99")
        layout(activity, pro)
        (pro.findViewById<View>(R.id.swProMore) as TextView).performClick()
        layout(activity, pro)

        val page = scroller(pro)
        val offer = pro.findViewById<View>(R.id.swProOffer)
        assertNotNull("the offer is pinned once Play has a price", offer)
        assertTrue("the page ends above the sticky offer", page.bottom <= offer.top)

        assertTrue("the expanded list can be scrolled to its end", page.canScrollVertically(1))

        val content = page.getChildAt(0) as ViewGroup
        val panel = pro.allToolsPanelForTest() as ViewGroup
        val lastRow = panel.getChildAt(panel.childCount - 1)
        val rect = Rect()
        content.offsetDescendantRectToMyCoords(lastRow, rect)
        val air = content.height - rect.bottom
        assertTrue(
            "the last tool keeps 16dp of air at the end of the scroll, got ${air}px",
            air >= dp(activity, 16f)
        )
    }

    private fun scroller(pro: ProScreen): ScrollView =
        (0 until pro.childCount).map { pro.getChildAt(it) }.filterIsInstance<ScrollView>().single()

    @Test(timeout = 30_000)
    fun `the two-column tiles are equal and their labels are never cut at 100 percent`() {
        val (activity, pro, _) = screen()
        layout(activity, pro)
        (pro.findViewById<View>(R.id.swProMore) as TextView).performClick()
        layout(activity, pro)

        val gap = dp(activity, 10f)
        val rows = rows(pro.allToolsPanelForTest())
        for ((index, row) in rows.withIndex()) {
            val params = row.layoutParams as LinearLayout.LayoutParams
            assertEquals("10dp between rows; the viewport supplies the final gap",
                if (index == rows.lastIndex) 0 else gap, params.bottomMargin)
            if (index > 0) {
                assertEquals("10dp between laid-out rows", gap, row.top - rows[index - 1].bottom)
            }
            if (row.childCount != 2 || row.getChildAt(1) !is LinearLayout) continue
            val left = row.getChildAt(0) as LinearLayout
            val right = row.getChildAt(1) as LinearLayout
            assertEquals("pair widths are equal", left.width, right.width)
            assertEquals("pair heights are equal", left.height, right.height)
            assertEquals("the gap between the pair is 10dp", gap, right.left - left.right)
        }

        for (cell in cells(pro.allToolsPanelForTest())) {
            val text = label(cell)
            val body = text.layout
            assertNotNull("${text.text} was laid out", body)
            assertTrue("${text.text} wraps to at most two lines", body!!.lineCount <= 2)
            for (line in 0 until body.lineCount) {
                assertEquals("${text.text} line $line is not ellipsized", 0, body.getEllipsisCount(line))
            }
            assertEquals(
                "${text.text} keeps its whole label",
                text.text.length,
                body.getLineEnd(body.lineCount - 1)
            )
        }
    }

    @Test(timeout = 30_000)
    fun `the expanded state survives view-state save and restore`() {
        val (activity, pro, _) = screen()
        layout(activity, pro)
        (pro.findViewById<View>(R.id.swProMore) as TextView).performClick()
        layout(activity, pro)
        assertTrue(pro.isExpandedForTest())

        val state = SparseArray<Parcelable>()
        pro.saveHierarchyState(state)

        controller!!.pause()!!.stop()!!.destroy()
        controller = null
        val (activity2, restored, _) = screen()
        restored.restoreHierarchyState(state)
        layout(activity2, restored)

        assertTrue("the restored screen is expanded", restored.isExpandedForTest())
        assertEquals(View.VISIBLE, restored.allToolsPanelForTest().visibility)
        assertEquals(View.GONE, restored.summaryGridForTest().visibility)
        assertEquals(
            activity2.getString(R.string.copydiet_pro2_show_fewer),
            (restored.findViewById<View>(R.id.swProMore) as TextView).text.toString()
        )
    }

    @Test(timeout = 30_000)
    fun `Hindi gets the Show fewer label and the same honest list`() {
        val (activity, pro, _) = screen(lang = "hi")
        layout(activity, pro)
        val more = pro.findViewById<View>(R.id.swProMore) as TextView
        more.performClick()
        layout(activity, pro)

        assertEquals("कम दिखाएँ", more.text.toString())
        assertEquals(proTools().size, cells(pro.allToolsPanelForTest()).size)
        assertTrue(
            activity.getString(R.string.copydiet_pro2_show_fewer) == "कम दिखाएँ"
        )
    }

    private fun dp(activity: Activity, value: Float): Int =
        (value * activity.resources.displayMetrics.density + 0.5f).toInt()
}
