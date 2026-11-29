package com.scanwhirl.app.ui

import android.app.Application
import android.os.Looper
import android.view.View
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.store.DocFixtures
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.ui.pagegrid.PageGridView
import com.scanwhirl.app.util.ResetDialogShadowsRule
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

/**
 * Device pass copy defects (29 Nov): the save sheet printed "0 moved · 0 deleted" and counted
 * a moved page as edited, and the snackbar said "Pages moved" for one page. The summary now
 * lists only non-zero facts with plurals, and one page reads as "Page moved" (EN and HI).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi")
class J5SummaryCopyTest {

    @get:Rule val dialogs = ResetDialogShadowsRule()
    private lateinit var app: Application
    private lateinit var repo: ScanRepository

    @org.junit.Before fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        repo = ScanRepository(app)
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun waitFor(condition: () -> Boolean) {
        val until = System.currentTimeMillis() + 12_000
        while (System.currentTimeMillis() < until) {
            idle()
            if (condition()) return
            Thread.sleep(20)
        }
        assertTrue("the operation completes", condition())
    }

    private fun openOrganizer(pages: Int, block: (DocumentViewerActivity, PageGridView) -> Unit) {
        val id = DocFixtures.saved(repo, app, pages = pages, name = "Admission form")
        ActivityScenario.launch<DocumentViewerActivity>(
            DocumentViewerActivity.organizeIntent(app, id)
        ).use { scenario ->
            scenario.onActivity { a ->
                waitFor { a.findViewById<TextView>(R.id.pageCount).text.isNotEmpty() }
                val grid = a.findViewById<PageGridView>(R.id.pageList)
                grid.measure(View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(1200, View.MeasureSpec.EXACTLY))
                grid.layout(0, 0, 720, 1200)
                block(a, grid)
                grid.cancelDrag()
            }
        }
    }

    private fun saveSheetMessage(a: DocumentViewerActivity): String {
        waitFor { a.findViewById<View>(R.id.btnDraftSave).isEnabled }
        a.findViewById<View>(R.id.btnDraftSave).performClick()
        waitFor { ShadowDialog.getLatestDialog()?.isShowing == true }
        idle()
        val dialog = ShadowDialog.getLatestDialog()
        val text = dialog.findViewById<TextView>(R.id.swSheetMessage)?.text?.toString().orEmpty()
        dialog.dismiss()
        idle()
        return text
    }

    @Test
    fun `one moved page reads as moved only, with no zero facts`() {
        openOrganizer(3) { a, grid ->
            assertTrue(grid.simulateDrag(2, 0))
            waitFor {
                a.findViewById<View>(android.R.id.content)
                    .findViewWithTag<View>("j5-provenance")?.let {
                        (it as TextView).text.toString().startsWith("was p.")
                    } == true
            }
            val summary = saveSheetMessage(a)
            assertTrue("the summary says moved: $summary", summary.contains("1 moved"))
            assertFalse("a moved page is not edited: $summary", summary.contains("edited"))
            assertFalse("zero facts are omitted: $summary", summary.contains("0 "))
            assertFalse("a zero is omitted: $summary", summary.contains("0 moved"))
            assertFalse("a zero is omitted: $summary", summary.contains("0 deleted"))
            assertTrue("the page count uses a plural: $summary", summary.startsWith("3 pages"))
        }
    }

    @Test
    fun `one rotated page reads as edited and one page snackbar is singular`() {
        openOrganizer(3) { a, grid ->
            a.toggleSelected(0)
            a.findViewById<View>(R.id.btnSelRotate).performClick()
            waitFor {
                a.findViewById<TextView>(com.google.android.material.R.id.snackbar_text)
                    ?.text?.toString()?.contains("Page rotated") == true
            }
            idle()
            val snack = a.findViewById<TextView>(
                com.google.android.material.R.id.snackbar_text)?.text?.toString().orEmpty()
            assertTrue("one page rotated reads singular, was: $snack",
                snack == "Page rotated" || snack.contains("Page rotated"))
            val summary = saveSheetMessage(a)
            assertTrue("the summary says edited: $summary", summary.contains("1 edited"))
            assertTrue("the summary says the page count: $summary", summary.contains("3 pages"))
            assertFalse("rotation is not a move: $summary", summary.contains("moved"))
        }
    }

    @Test
    fun `a two-page group move reads as plural pages moved`() {
        openOrganizer(6) { a, grid ->
            a.toggleSelected(1)
            a.toggleSelected(3)
            repeat(3) {
                grid.measure(View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(1200, View.MeasureSpec.EXACTLY))
                grid.layout(0, 0, 720, 1200)
            }
            assertTrue(grid.simulateDrag(1, 0))
            waitFor {
                a.findViewById<TextView>(
                    com.google.android.material.R.id.snackbar_text)?.text
                    ?.toString()?.contains("Pages moved") == true
            }
            val snack = a.findViewById<TextView>(
                com.google.android.material.R.id.snackbar_text)?.text?.toString().orEmpty()
            assertTrue("two pages read plural, was: $snack", snack == "Pages moved")
        }
    }

    @Test @Config(qualifiers = "hi-rIN-w360dp-h800dp-xhdpi")
    fun `Hindi keeps a singular and a plural move message`() {
        val one = app.getString(R.string.j5_moved_one)
        val many = app.getString(R.string.j5_moved)
        assertTrue("Hindi singular names the page: $one", one.contains("पन्न"))
        assertTrue("Hindi plural differs from the singular", one != many)
        val rotated = app.getString(R.string.j5_rotated_one)
        assertTrue("Hindi singular rotation names the page: $rotated", rotated.contains("पन्न"))
        RuntimeEnvironment.setQualifiers("w360dp-h800dp-xhdpi")
    }
}
