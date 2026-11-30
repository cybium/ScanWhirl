package com.scanwhirl.app.ui.shell

import android.app.Application
import android.graphics.Rect
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import androidx.core.view.isVisible
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.store.DocFixtures
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.ui.kit.DocCard
import com.scanwhirl.app.ui.kit.SwChip
import com.scanwhirl.app.util.ProGate
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * T32 (phone build 3, DEVICE_BUILD3 minor finding 2): the multi-select bar was part
 * of the scrolling content, so it slid off screen after one scroll, and its bottom
 * overlapped the first row by ~19 dp although the list reserved 92 dp.
 *
 * The bar is now a pinned sibling of a bounded viewport, not an overlay on its rows.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class SelectionBarPinTest {

    private lateinit var app: Application
    private lateinit var repo: ScanRepository

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        repo = ScanRepository(app)
        ProGate.setPro(app, false)
        ProGate.setTestOverride(app, null)
        RuntimeEnvironment.setFontScale(1.0f)
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun scrollOf(activity: ShellActivity): ScrollView {
        val host = activity.findViewById<ViewGroup>(R.id.swTabContent)
        return host.getChildAt(0) as ScrollView
    }

    private fun firstCard(activity: ShellActivity): DocCard =
        activity.findViewById<ViewGroup>(R.id.swDocList).getChildAt(0) as DocCard

    private fun layout(activity: ShellActivity) {
        val decor = activity.window.decorView
        val dm = activity.resources.displayMetrics
        repeat(3) {
            decor.measure(
                View.MeasureSpec.makeMeasureSpec(dm.widthPixels, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(dm.heightPixels, View.MeasureSpec.EXACTLY)
            )
            decor.layout(0, 0, dm.widthPixels, dm.heightPixels)
            idle()
        }
    }

    private fun rectInWindow(view: View): Rect {
        val loc = IntArray(2)
        view.getLocationInWindow(loc)
        return Rect(loc[0], loc[1], loc[0] + view.width, loc[1] + view.height)
    }

    /** Waits for [rows] cards, then long-presses the first one to enter selection. */
    private fun waitForRows(activity: ShellActivity, rows: Int) {
        val deadline = System.currentTimeMillis() + 8_000
        while (System.currentTimeMillis() < deadline &&
            activity.findViewById<ViewGroup>(R.id.swDocList).childCount < rows
        ) {
            idle()
            Thread.sleep(20)
        }
    }

    private fun enterSelection(activity: ShellActivity, rows: Int): View {
        waitForRows(activity, rows)
        firstCard(activity).performLongClick()
        idle()
        layout(activity)
        val bar = activity.findViewById<View>(R.id.swSelectionBar)
        assertTrue("the selection bar is up in selection mode", bar.isVisible && bar.isShown)
        return bar
    }

    private fun assertNoRowCovered(scale: Float) {
        RuntimeEnvironment.setFontScale(scale)
        try {
            DocFixtures.saved(repo, app, pages = 1, name = "Bar one")
            DocFixtures.saved(repo, app, pages = 1, name = "Bar two")
            ActivityScenario.launch(ShellActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    idle()
                    val bar = enterSelection(activity, rows = 2)
                    val barRect = rectInWindow(bar)
                    val rowRect = rectInWindow(firstCard(activity))
                    assertTrue(
                        "at ${scale}x the bar bottom (${barRect.bottom}) covers the first row top " +
                            "(${rowRect.top}); the list must reserve the bar's measured height",
                        barRect.bottom <= rowRect.top
                    )
                    assertTrue(
                        "at ${scale}x the bar itself must be on screen (top ${barRect.top})",
                        barRect.top >= 0 && barRect.height() > 0
                    )
                }
            }
        } finally {
            RuntimeEnvironment.setFontScale(1.0f)
        }
    }

    @Test
    fun `the selection bar never covers the first row at 1 point 0`() {
        assertNoRowCovered(1.0f)
    }

    @Test
    fun `the selection bar never covers the first row at 2 point 0`() {
        assertNoRowCovered(2.0f)
    }

    @Test
    fun `the four actions fit their equal 48dp slots at both 1x target widths`() {
        DocFixtures.saved(repo, app, pages = 1, name = "Slot fit")
        for (width in listOf(360, 412)) {
            RuntimeEnvironment.setQualifiers("en-w${width}dp-h800dp-xhdpi")
            ActivityScenario.launch(ShellActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    val bar = enterSelection(activity, rows = 1)
                    val barRect = rectInWindow(bar)
                    val host = rectInWindow(bar.parent as View)
                    val density = activity.resources.displayMetrics.density
                    fun dp(value: Int) = (value * density).toInt()
                    assertEquals(dp(16), barRect.left - host.left)
                    assertEquals(dp(16), host.right - barRect.right)
                    val ids = listOf(R.id.swSelMove, R.id.swSelTags, R.id.swSelShare, R.id.cbSelMore)
                    val cells = ids.map { activity.findViewById<SwChip>(it) }
                    assertTrue(cells.maxOf { it.width } - cells.minOf { it.width } <= 1)
                    val rects = cells.map { rectInWindow(it) }
                    assertEquals(barRect.left, rects.first().left)
                    assertEquals(barRect.right, rects.last().right)
                    rects.zipWithNext().forEach { (left, right) -> assertEquals(dp(8), right.left - left.right) }
                    for (cell in cells) {
                        assertEquals(dp(48), cell.height)
                        assertEquals(dp(16), cell.iconView.width)
                        assertEquals(dp(16), cell.iconView.height)
                        assertEquals(12f * activity.resources.displayMetrics.scaledDensity,
                            cell.labelView.textSize, 0.01f)
                        assertTrue(cell.labelView.layout.getEllipsisCount(0) == 0)
                        assertEquals(1, cell.labelView.layout.lineCount)
                    }
                }
            }
        }
    }

    @Test
    fun `the selection bar stays in the viewport after the library scrolls`() {
        DocFixtures.saved(repo, app, pages = 1, name = "Bar one")
        DocFixtures.saved(repo, app, pages = 1, name = "Bar two")
        repeat(10) { i -> DocFixtures.saved(repo, app, pages = 1, name = "Filler $i") }
        ActivityScenario.launch(ShellActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                idle()
                val bar = enterSelection(activity, rows = 12)
                val scroll = scrollOf(activity)
                val hostTop = rectInWindow(scroll.parent as View).top
                val gap = (8 * activity.resources.displayMetrics.density).toInt()
                val before = rectInWindow(bar)

                scroll.scrollTo(0, 10_000) // clamped to the content's real end
                idle()
                layout(activity)

                val after = rectInWindow(bar)
                assertTrue(
                    "the test needs a real scroll to prove the pin (scrollY=${scroll.scrollY})",
                    scroll.scrollY > before.top + 10
                )
                assertEquals("the bar stays pinned as the list moves", before, after)
                assertEquals("the bar starts at the tab's top", hostTop, after.top)
                assertTrue(
                    "the bar is still fully visible after scrolling",
                    after.height() > 0 && after.bottom <= rectInWindow(scroll).bottom + 1
                )
                assertEquals("8dp separates the strip and the hard list boundary",
                    after.bottom + gap, rectInWindow(scroll).top)
            }
        }
    }
}
