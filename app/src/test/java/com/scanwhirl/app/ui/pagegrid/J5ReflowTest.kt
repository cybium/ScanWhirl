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

                val cells = organizeDockCells(a)
                assertEquals(
                    listOf(R.string.action_rotate, R.string.extract, R.string.delete).map(a::getString),
                    cells.map { it.contentDescription.toString() }
                )
                for (cell in cells + a.findViewById<View>(R.id.btnDraftSave)) {
                    assertTrue("the action is shown", cell.isShown)
                    assertTrue("action keeps its 48dp target", cell.height >= 48 * dm.density)
                    assertTrue("action keeps its 48dp width", cell.width >= 48 * dm.density)
                    val text = cell.findViewById<TextView>(R.id.swDockLabel)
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

                val row = cells.first().parent as LinearLayout
                assertTrue("the flat dock takes the full rail", row.width > 0)
                assertEquals("slots fill the available width", row.width - row.paddingStart - row.paddingEnd,
                    cells.sumOf { it.width })
                assertTrue("all slots have equal width",
                    cells.maxOf { it.width } - cells.minOf { it.width } <= 1)
                for ((left, right) in cells.zipWithNext()) {
                    assertTrue("adjacent slots do not overlap", left.right <= right.left)
                }
                if (a.resources.configuration.screenWidthDp <= 320) {
                    assertFalse("duplicate metadata no longer occupies the selection viewport",
                        a.findViewById<View>(R.id.docHeader).isShown)
                    assertEquals("filename remains visible in the short header",
                        a.findViewById<TextView>(R.id.docName).text.toString(),
                        a.findViewById<TextView>(R.id.swHeaderTitle).text.toString())
                    assertTrue("the grid does not reserve space again for sibling docks",
                        grid.paddingBottom <= 16 * dm.density + 1)
                    val bar = a.findViewById<LinearLayout>(R.id.selectionActionBar)
                    assertTrue("one compact horizontal rail",
                        row.orientation == LinearLayout.HORIZONTAL)
                    val barAt = IntArray(2).also(bar::getLocationInWindow)
                    val saveAt = IntArray(2).also(a.findViewById<View>(R.id.draftBar)::getLocationInWindow)
                    assertTrue("the rail sits above the Save dock",
                        barAt[1] + bar.height <= saveAt[1] + 1)
                }
                if (font >= 2f && a.resources.configuration.screenWidthDp <= 320) {
                    val count = a.findViewById<TextView>(R.id.selCount)
                    assertTrue("the selection count stays on one line", count.lineCount <= 1)
                }
            }
        }
    }

    @Test fun `360dp keeps two legible page columns`() = check(2)
    @Test @Config(qualifiers = "w320dp-h640dp-xhdpi")
    fun `320dp keeps all three Organize actions visible`() = check(2)
    @Test @Config(qualifiers = "w412dp-h900dp-night-xhdpi")
    fun `dark 412dp keeps the page grid dominant`() = check(2)
    @Test fun `font two keeps labels reachable without shrinking page coordinates`() =
        check(2, 2f)
    @Test @Config(qualifiers = "w320dp-h640dp-xhdpi")
    fun `font two at 320dp keeps whole labels and distinct tap targets`() = check(2, 2f)
    @Test @Config(qualifiers = "w412dp-h900dp-xhdpi")
    fun `font two at 412dp keeps the three equal dock slots`() = check(2, 2f)
    @Test @Config(qualifiers = "hi-rIN-w360dp-h800dp-xhdpi")
    fun `Hindi page actions fit without ellipses`() = check(2)
    @Test @Config(qualifiers = "hi-rIN-w320dp-h640dp-xhdpi")
    fun `Hindi font two at 320dp keeps whole labels`() = check(2, 2f)
}

internal fun organizeDockCells(activity: DocumentViewerActivity): List<View> {
    val dock = activity.findViewById<View>(R.id.selectionActionBar)
        .findViewById<ViewGroup>(R.id.swDock)
    val row = dock.getChildAt(1) as ViewGroup
    return (0 until row.childCount).map(row::getChildAt)
}
