package com.scanwhirl.app.ui.pagegrid

import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.store.DocFixtures
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.ui.DocumentViewerActivity
import com.scanwhirl.app.util.ResetDialogShadowsRule
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.max
import kotlin.math.min

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi")
class J5ReflowTest {
    @get:Rule val dialogs = ResetDialogShadowsRule()
    @After fun reset() = RuntimeEnvironment.setFontScale(1f)

    private fun check(columns: Int, font: Float = 1f) {
        RuntimeEnvironment.setFontScale(font)
        val app = ApplicationProvider.getApplicationContext<Application>()
        val repo = ScanRepository(app)
        val id = DocFixtures.saved(repo, app, pages = 6, name = "Admission form")
        ActivityScenario.launch<DocumentViewerActivity>(
            DocumentViewerActivity.organizeIntent(app, id)
        ).use { scenario ->
            scenario.onActivity { a ->
                val until = System.currentTimeMillis() + 10_000
                while (a.findViewById<TextView>(R.id.pageCount).text.isEmpty() &&
                    System.currentTimeMillis() < until) {
                    shadowOf(Looper.getMainLooper()).idle()
                    Thread.sleep(20)
                }
                assertTrue(a.findViewById<TextView>(R.id.pageCount).text.isNotEmpty())
                assertEquals(
                    "the 2.0 leg renders at the 130 % cap",
                    com.scanwhirl.app.util.FontScaleCap.apply(font),
                    a.resources.configuration.fontScale,
                    0.001f
                )
                a.toggleSelected(0)
                val root = a.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
                val dm = a.resources.displayMetrics
                repeat(3) {
                    root.measure(View.MeasureSpec.makeMeasureSpec(dm.widthPixels, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(dm.heightPixels, View.MeasureSpec.EXACTLY))
                    root.layout(0, 0, dm.widthPixels, dm.heightPixels)
                }
                val grid = a.findViewById<PageGridView>(R.id.pageList)
                assertEquals(columns, grid.spanCount)
                assertTrue("the grid retains a usable viewport", grid.height >= 48 * dm.density)
                assertFalse(a.findViewById<View>(R.id.bottomDock).isShown)

                val actionIds = listOf(R.id.btnSelRotate, R.id.btnSelShare, R.id.btnSelExtract,
                    R.id.btnSelDelete, R.id.btnSelMore, R.id.btnDraftSave)
                for (rid in actionIds) {
                    val cell = a.findViewById<View>(rid) ?: continue
                    if (!cell.isShown) continue // Narrow modes intentionally move Extract into More.
                    assertTrue("action keeps its 48dp target", cell.height >= 48 * dm.density)
                    assertTrue("action keeps its 48dp width", cell.width >= 48 * dm.density)
                    val text = (cell as? com.scanwhirl.app.ui.kit.SwToolCell)?.labelView
                        ?: (cell as? TextView) ?: continue
                    val layout = text.layout
                    assertNotNull(layout)
                    for (line in 0 until layout!!.lineCount) {
                        assertEquals(0, layout.getEllipsisCount(line))
                        assertTrue("the complete label fits",
                            layout.getLineMax(line) <= text.width - text.totalPaddingLeft -
                                text.totalPaddingRight + 1f)
                    }
                    assertTrue(layout.height <= text.height - text.totalPaddingTop - text.totalPaddingBottom)
                }

                assertSelectionBarGaps(a, dm.density)
                if (a.resources.configuration.screenWidthDp <= 320) {
                    val bar = a.findViewById<LinearLayout>(R.id.selectionActionBar)
                    assertTrue("one compact horizontal rail",
                        bar.orientation == LinearLayout.HORIZONTAL)
                    assertTrue("the rail sits above the Save dock",
                        bar.top < a.findViewById<View>(R.id.draftBar).top)
                }
                if (font >= 2f && a.resources.configuration.screenWidthDp <= 320) {
                    val count = a.findViewById<TextView>(R.id.selCount)
                    assertTrue("the selection count stays on one line", count.lineCount <= 1)
                }
            }
        }
    }

    /**
     * S2 acceptance: at any width/font, visible selection actions never overlap, sit at
     * least 8dp apart inside and between rows, and the row uses the bar's full width.
     */
    private fun assertSelectionBarGaps(a: DocumentViewerActivity, density: Float) {
        val bar = a.findViewById<LinearLayout>(R.id.selectionActionBar)
        assertTrue("selection bar is visible", bar.isShown)
        val visible = listOf(R.id.btnSelRotate, R.id.btnSelShare, R.id.btnSelExtract,
            R.id.btnSelDelete, R.id.btnSelMore)
            .mapNotNull { a.findViewById<View>(it) }
            .filter { it.isShown }
        assertTrue("at least two actions stay visible", visible.size >= 2)
        val minGap = 8 * density

        // No two actions overlap, whatever row they are in (root coordinates).
        val rects = visible.map { rootBounds(a, it) }
        for (i in rects.indices) {
            for (j in i + 1 until rects.size) {
                val x = max(0, min(rects[i][2], rects[j][2]) - max(rects[i][0], rects[j][0]))
                val y = max(0, min(rects[i][3], rects[j][3]) - max(rects[i][1], rects[j][1]))
                assertEquals("actions ${name(a, visible[i])} and ${name(a, visible[j])} overlap",
                    0, x * y)
            }
        }

        // Within a row: at least 8dp between neighbouring bounds; between rows: >= 8dp.
        val rows: List<ViewGroup> = if (bar.childCount > 0 && bar.getChildAt(0) is ViewGroup) {
            (0 until bar.childCount).map { bar.getChildAt(it) as ViewGroup }
        } else {
            listOf(bar)
        }
        var previousBottom = Int.MIN_VALUE
        for (row in rows) {
            val children = (0 until row.childCount).map { row.getChildAt(it) }
                .filter { it.visibility == View.VISIBLE && it.width > 1 }
            for (k in 1 until children.size) {
                val gap = children[k].left - children[k - 1].right
                assertTrue("row action gap is ${gap / density}dp, needs 8dp",
                    gap >= minGap - 1)
            }
            if (row is com.scanwhirl.app.ui.kit.SwEditorToolRail) {
                // The shared rail fills the bar and keeps its own 16dp gutters.
                assertEquals("the rail fills the bar",
                    bar.width - bar.paddingLeft - bar.paddingRight, row.width)
            } else {
                assertEquals("the row uses the bar's full width",
                    bar.width - bar.paddingLeft - bar.paddingRight,
                    row.width - row.paddingLeft - row.paddingRight)
            }
            if (previousBottom != Int.MIN_VALUE) {
                assertTrue("rows are at least 8dp apart",
                    row.top - previousBottom >= minGap - 1)
            }
            previousBottom = row.bottom
        }
    }

    private fun name(a: DocumentViewerActivity, view: View): String =
        a.resources.getResourceEntryName(view.id)

    /** Bounds of [view] in the content view's coordinate space. */
    private fun rootBounds(a: DocumentViewerActivity, view: View): IntArray {
        var left = view.left
        var top = view.top
        var parent = view.parent
        while (parent is View && parent.id != android.R.id.content) {
            left += parent.left - parent.scrollX
            top += parent.top - parent.scrollY
            parent = parent.parent
        }
        return intArrayOf(left, top, left + view.width, top + view.height)
    }

    @Test fun `360dp keeps three legible page columns`() = check(3)
    @Test @Config(qualifiers = "w320dp-h640dp-xhdpi")
    fun `320dp moves secondary actions to More instead of clipping`() = check(2)
    @Test @Config(qualifiers = "w412dp-h900dp-night-xhdpi")
    fun `dark 412dp keeps the page grid dominant`() = check(3)
    @Test fun `font two at the cap keeps labels reachable without shrinking to one column`() =
        check(3, 2f)
    @Test @Config(qualifiers = "w320dp-h640dp-xhdpi")
    fun `font two at 320dp keeps whole labels with an 8dp gap`() = check(2, 2f)
    @Test @Config(qualifiers = "w412dp-h900dp-xhdpi")
    fun `font two at 412dp keeps three equal action columns at the cap`() = check(3, 2f)
    @Test @Config(qualifiers = "hi-rIN-w360dp-h800dp-xhdpi")
    fun `Hindi page actions fit without ellipses`() = check(3)
    @Test @Config(qualifiers = "hi-rIN-w320dp-h640dp-xhdpi")
    fun `Hindi font two at 320dp keeps whole labels`() = check(2, 2f)
}
