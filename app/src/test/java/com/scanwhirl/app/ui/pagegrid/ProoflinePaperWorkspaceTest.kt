package com.scanwhirl.app.ui.pagegrid

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.store.DocFixtures
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.ui.DocumentViewerActivity
import com.scanwhirl.app.ui.ProoflinePaperFrame
import com.scanwhirl.app.ui.kit.SwStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.roundToInt

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "en-w411dp-h891dp-xhdpi")
class ProoflinePaperWorkspaceTest {
    private val app: Application = ApplicationProvider.getApplicationContext()

    private fun waitFor(label: String, done: () -> Boolean) {
        val until = System.nanoTime() + 8_000_000_000L
        while (System.nanoTime() < until) {
            shadowOf(Looper.getMainLooper()).idle()
            if (done()) return
            Thread.sleep(20)
        }
        assertTrue(label, done())
    }

    private fun verifyOrganize(wide: Boolean) {
        val repo = ScanRepository(app)
        val id = DocFixtures.saved(repo, app, pages = 3, name = "Fictional Proofline pages")
        val source = requireNotNull(repo.getDocument(id)).pageFiles
        val bytes = source.map { it.readBytes() }
        ActivityScenario.launch<DocumentViewerActivity>(DocumentViewerActivity.organizeIntent(app, id)).use { s ->
            s.onActivity { a ->
                val grid = a.findViewById<PageGridView>(R.id.pageList)
                val save = a.findViewById<View>(R.id.btnDraftSave)
                waitFor("three original source pages appear") { grid.pageCount() == 3 }
                val moved = requireNotNull(grid.pageAt(1))
                a.reorderPages(1, 0)
                waitFor("the real move and Save copy become available") {
                    grid.pageAt(0) == moved && grid.provenanceFor(moved, 0) == 2 && save.isEnabled
                }
                val root = a.findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as ViewGroup
                val cfg = a.resources.configuration
                val d = a.resources.displayMetrics.density
                val width = (cfg.screenWidthDp * d).roundToInt()
                assertEquals(if (wide) 411 else 320, cfg.screenWidthDp)
                val systemBars = if (wide) 48 else 72
                val height = ((cfg.screenHeightDp - systemBars) * d).roundToInt()

                fun layout() {
                    root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
                    root.layout(0, 0, width, height)
                    shadowOf(Looper.getMainLooper()).idle()
                }
                fun bounds(view: View): Rect = Rect(0, 0, view.width, view.height).also {
                    root.offsetDescendantRectToMyCoords(view, it)
                }
                fun card() = requireNotNull(grid.findViewHolderForAdapterPosition(0)).itemView

                layout()
                val initial = card()
                val firstThumb = initial.findViewById<View>(R.id.pageThumb)
                val thumbHeight = firstThumb.height
                val firstGrip = bounds(initial.findViewById(R.id.pageDragHandle))
                assertTrue("first grip must be located in an off-paper band", firstGrip.bottom <= bounds(firstThumb).top)
                val atRest = bounds(initial.findViewById(R.id.pageNum))
                if (wide) assertTrue(atRest.bottom <= bounds(firstThumb).top)
                else assertTrue(bounds(firstThumb).bottom <= atRest.top)

                a.toggleSelected(0)
                layout()
                val selected = card()
                val other = requireNotNull(grid.findViewHolderForAdapterPosition(1)).itemView
                val paper = selected.findViewById<View>(R.id.pageThumb)
                val ordinal = selected.findViewById<TextView>(R.id.pageNum)
                val provenance = selected.findViewWithTag<TextView>("j5-provenance")
                val check = selected.findViewById<View>(R.id.checkSelectTouch)
                val grip = selected.findViewById<View>(R.id.pageDragHandle)
                val canvas = bounds(paper)
                val viewport = bounds(grid)
                val minimum = (48 * d).roundToInt()
                assertEquals("the source thumb did not get smaller", thumbHeight, paper.height)
                assertEquals("1", ordinal.text.toString())
                assertEquals(a.getString(R.string.j5_was_page, 2), provenance.text.toString())
                assertEquals(a.getString(R.string.muse_deselect_page_of, 1, 3), check.contentDescription)
                assertTrue("the real ordinal and full-width provenance precede the image",
                    bounds(ordinal).bottom <= bounds(provenance).top && bounds(provenance).bottom <= canvas.top)
                assertEquals(canvas.top, bounds(other.findViewById(R.id.pageThumb)).top)
                listOf(check, grip).forEach {
                    val hit = bounds(it)
                    assertTrue("whole focusable 48dp action is initially visible",
                        it.isShown && it.isFocusable && hit.width() >= minimum &&
                            hit.height() >= minimum && viewport.contains(hit))
                    assertFalse("not even the touch rectangle reaches ink", Rect.intersects(hit, canvas))
                }
                assertFalse("checkbox and move grip are separate targets", Rect.intersects(bounds(check), bounds(grip)))
                assertTrue("the pinned action remains a full-width Save copy", save.isShown && save.isEnabled &&
                    bounds(save).height() >= (56 * d).roundToInt())
                assertTrue("the same checkbox still deselects its actual page", check.performClick())
                assertFalse("the checkbox is not decorative", grid.checkedAt(0))
            }
        }
        assertTrue("a layout/selection change cannot modify source bytes", source.zip(bytes).all { (f, data) ->
            f.readBytes().contentEquals(data)
        })
    }

    @Test(timeout = 30_000)
    fun modernArrangeKeepsTheFullPageControlsAndIdentityOutsidePaper() = verifyOrganize(wide = true)

    @Test(timeout = 30_000)
    @Config(qualifiers = "hi-w320dp-h568dp-xhdpi")
    fun narrowHindiSelectionKeepsBothTargetsAndRealPageContextOutsidePaper() {
        RuntimeEnvironment.setFontScale(2f)
        try {
            verifyOrganize(wide = false)
        } finally {
            RuntimeEnvironment.setFontScale(1f)
        }
    }

    @Test
    fun registrationDoesNotPaintAcrossThePaperArea() {
        val frame = ProoflinePaperFrame(app)
        val width = 160
        val height = 120
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            frame.setBounds(0, 0, width, height)
            frame.draw(Canvas(bitmap))
            val d = app.resources.displayMetrics.density
            val gutter = (6 * d).roundToInt()
            val field = SwStyle.color(app, R.color.sw_cc_canvas)
            val accent = SwStyle.color(app, R.color.tok_accent)
            assertEquals("upper left registration is real stage ink",
                accent, bitmap.getPixel((2 * d).roundToInt(), (6 * d).roundToInt()))
            for (y in gutter until height - gutter) for (x in gutter until width - gutter) {
                assertEquals("only the plain field can sit beneath the paper", field, bitmap.getPixel(x, y))
            }
        } finally {
            bitmap.recycle()
        }
    }
}
