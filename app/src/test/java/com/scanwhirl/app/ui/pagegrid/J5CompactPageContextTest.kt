package com.scanwhirl.app.ui.pagegrid

import android.app.Application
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
import com.scanwhirl.app.util.AppLanguage
import com.scanwhirl.app.util.FontScaleCap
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
import kotlin.math.roundToInt

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "en-w320dp-h568dp-xhdpi")
class J5CompactPageContextTest {
    @get:Rule val dialogs = ResetDialogShadowsRule()
    private val app: Application = ApplicationProvider.getApplicationContext()

    @After fun restoreFont() = RuntimeEnvironment.setFontScale(1f)

    private fun checkCompactSelection(font: Float, minimumVisiblePaperDp: Int) {
        RuntimeEnvironment.setFontScale(font)
        val repo = ScanRepository(app)
        val id = DocFixtures.saved(repo, app, pages = 3, name = "atlas-qa-fixture")
        val source = requireNotNull(repo.getDocument(id)).pageFiles
        val before = source.map { it.readBytes() }
        ActivityScenario.launch<DocumentViewerActivity>(
            DocumentViewerActivity.organizeIntent(app, id)
        ).use { scenario ->
            scenario.onActivity { a ->
                val grid = a.findViewById<PageGridView>(R.id.pageList)
                waitFor { grid.pageCount() == 3 }
                val moved = requireNotNull(grid.pageAt(1))
                a.reorderPages(1, 0)
                waitFor {
                    grid.pageAt(0) == moved && grid.provenanceFor(moved, 0) == 2 &&
                        a.findViewById<View>(R.id.btnDraftSave).isEnabled
                }
                layOut(a)
                assertEquals(FontScaleCap.apply(font), a.resources.configuration.fontScale, 0.001f)
                val restingCard = requireNotNull(grid.findViewHolderForAdapterPosition(0)).itemView
                val restingPaper = restingCard.findViewById<View>(R.id.pageThumb)
                val originalPaperHeight = restingPaper.height
                assertTrue(originalPaperHeight > 0)
                val restingDrag = restingCard.findViewById<View>(R.id.pageDragHandle)
                val firstFoldGrip = visible(restingDrag)
                assertEquals(restingDrag.height, firstFoldGrip.height())
                assertEquals(restingDrag.width, firstFoldGrip.width())
                assertTrue("Arrange opens with a complete grip before the paper",
                    firstFoldGrip.bottom <= visible(restingPaper).top)
                val restingProvenance = restingCard.findViewWithTag<TextView>("j5-provenance")
                assertEquals(a.getString(R.string.j5_was_page, 2), restingProvenance.text.toString())
                val firstFoldReceipt = assertFullLabel(restingProvenance)
                assertSame(restingDrag.parent, restingProvenance.parent)
                assertTrue("the post-drop receipt is completely visible off the paper",
                    firstFoldReceipt.bottom <= visible(restingPaper).top)
                assertTrue("the post-drop receipt does not cover the full-size drag target",
                    !Rect.intersects(firstFoldReceipt, firstFoldGrip))
                val untouched = requireNotNull(grid.findViewHolderForAdapterPosition(1)).itemView
                assertEquals(View.GONE, untouched.findViewWithTag<TextView>("j5-provenance").visibility)
                assertEquals("the compact receipt does not shift a single paper in the row",
                    visible(restingPaper).top,
                    visible(untouched.findViewById<View>(R.id.pageThumb)).top)

                // This is the first selected layout, not a label brought into view by scrolling.
                a.toggleSelected(0)
                layOut(a)
                val card = requireNotNull(grid.findViewHolderForAdapterPosition(0)).itemView
                val adjacent = requireNotNull(grid.findViewHolderForAdapterPosition(1)).itemView
                val ordinal = card.findViewById<TextView>(R.id.pageNum)
                val currentSecond = adjacent.findViewById<TextView>(R.id.pageNum)
                val provenance = card.findViewWithTag<TextView>("j5-provenance")
                val blankProvenance = adjacent.findViewWithTag<TextView>("j5-provenance")
                val paper = card.findViewById<View>(R.id.pageThumb)
                val secondPaper = adjacent.findViewById<View>(R.id.pageThumb)
                val check = card.findViewById<View>(R.id.checkSelectTouch)
                val drag = card.findViewById<View>(R.id.pageDragHandle)

                assertTrue("page one is selected, with its actual previous slot", card.isSelected)
                assertEquals("1", ordinal.text.toString())
                assertEquals("2", currentSecond.text.toString())
                assertEquals(a.getString(R.string.j5_was_page, 2), provenance.text.toString())
                assertEquals(View.INVISIBLE, blankProvenance.visibility)
                assertTrue(blankProvenance.text.isNullOrEmpty())
                assertTrue(card.contentDescription.toString().contains(a.getString(R.string.j5_original_page, 2)))
                assertEquals(a.getString(R.string.muse_deselect_page_of, 1, 3), check.contentDescription)

                val ordinalBounds = assertFullLabel(ordinal)
                assertFullLabel(currentSecond)
                val provenanceBounds = assertFullLabel(provenance)
                val paperBounds = visible(paper)
                assertTrue(ordinalBounds.bottom <= provenanceBounds.top)
                assertTrue("order labels are not on top of the paper", provenanceBounds.bottom <= paperBounds.top)
                assertEquals("adjacent papers align even when only one has a previous slot",
                    paperBounds.top, visible(secondPaper).top)
                assertEquals("paper sizing did not change", originalPaperHeight, paper.height)
                assertTrue("meaningful paper is visible before scrolling", paperBounds.height() >=
                    a.dpForTest(minimumVisiblePaperDp))
                val checkBounds = visible(check)
                assertEquals(check.height, checkBounds.height())
                assertTrue(checkBounds.height() >= a.dpForTest(48) && checkBounds.width() >= a.dpForTest(48))
                assertTrue(drag.height >= a.dpForTest(48) && drag.width >= a.dpForTest(48))
                assertTrue("selected control does not cover any fitted paper pixels",
                    !Rect.intersects(checkBounds, paperBounds))
                val initialDrag = visible(drag)
                assertEquals(drag.height, initialDrag.height())
                assertEquals(drag.width, initialDrag.width())
                assertTrue("reordering is not a control over the photograph",
                    !Rect.intersects(initialDrag, paperBounds))
                assertTrue("Select and Reorder have their own targets",
                    !Rect.intersects(checkBounds, initialDrag))
                val save = a.findViewById<View>(R.id.btnDraftSave)
                assertEquals(save.height, visible(save).height())
                assertTrue(grid.canScrollVertically(1))

                // A deliberate gesture may reveal the unchanged lower preview/handle and last page.
                grid.scrollBy(0, grid.height)
                layOut(a)
                val bottom = requireNotNull(grid.findViewHolderForAdapterPosition(2)).itemView
                assertEquals("3", bottom.findViewById<TextView>(R.id.pageNum).text.toString())
                assertFullLabel(bottom.findViewById(R.id.pageNum))
                grid.scrollBy(0, -grid.height * 2)
                layOut(a)
                assertFullLabel(requireNotNull(grid.findViewHolderForAdapterPosition(0))
                    .itemView.findViewById(R.id.pageNum))
                a.findViewById<View>(R.id.btnSelClose).performClick()
                layOut(a)
                val restored = requireNotNull(grid.findViewHolderForAdapterPosition(0)).itemView
                val restoredOrdinal = restored.findViewById<View>(R.id.pageNum)
                val restoredPaper = restored.findViewById<View>(R.id.pageThumb)
                assertTrue("leave selection restores the normal footer",
                    atY(restoredPaper) + restoredPaper.height <= atY(restoredOrdinal))
                val restoredProvenance = restored.findViewWithTag<TextView>("j5-provenance")
                assertEquals(a.getString(R.string.j5_was_page, 2), restoredProvenance.text.toString())
                assertTrue(assertFullLabel(restoredProvenance).bottom <= visible(restoredPaper).top)
                assertTrue("no source page bytes changed", source.zip(before).all { (file, bytes) ->
                    bytes.contentEquals(file.readBytes())
                })
            }
        }
    }

    @Test
    fun ordinarySelectionTogglesTheSamePageOutsideItsPaper() {
        val repo = ScanRepository(app)
        val id = DocFixtures.saved(repo, app, pages = 3, name = "Ordinary selection")
        val before = requireNotNull(repo.getDocument(id)).pageFiles.map { it.readBytes() }
        ActivityScenario.launch<DocumentViewerActivity>(
            DocumentViewerActivity.intent(app, id)
        ).use { scenario ->
            scenario.onActivity { a ->
                val grid = a.findViewById<PageGridView>(R.id.pageList)
                waitFor { grid.pageCount() == 3 }
                val key = requireNotNull(grid.pageAt(0))
                assertTrue(a.findViewById<View>(R.id.ux130_l4_select_pages).performClick())
                layOut(a)
                fun tile() = requireNotNull(grid.findViewHolderForAdapterPosition(0)).itemView
                val check = tile().findViewById<View>(R.id.checkSelectTouch)
                assertEquals(a.getString(R.string.a11y_select_page_of, 1, 3), check.contentDescription)
                val target = visible(check)
                assertTrue(target.width() >= a.dpForTest(48) && target.height() >= a.dpForTest(48))
                assertTrue(!Rect.intersects(target, visible(tile().findViewById(R.id.pageThumb))))
                assertTrue(check.performClick())
                layOut(a)
                val checked = tile().findViewById<View>(R.id.checkSelectTouch)
                assertTrue(tile().isSelected)
                assertTrue(checked.isSelected)
                assertEquals(a.getString(R.string.muse_deselect_page_of, 1, 3), checked.contentDescription)
                assertTrue(checked.performClick())
                layOut(a)
                assertTrue(!tile().isSelected)
                assertEquals(key, grid.pageAt(0))
                val now = requireNotNull(repo.getDocument(id)).pageFiles
                assertTrue(now.zip(before).all { (page, bytes) -> bytes.contentEquals(page.readBytes()) })
            }
        }
    }

    private fun assertFullLabel(view: TextView): Rect {
        val bounds = visible(view)
        assertEquals("no vertical clipping for ${view.text}", view.height, bounds.height())
        assertEquals("no horizontal clipping for ${view.text}", view.width, bounds.width())
        val layout = requireNotNull(view.layout)
        assertTrue(layout.height <= view.height - view.totalPaddingTop - view.totalPaddingBottom)
        for (line in 0 until layout.lineCount) assertEquals(0, layout.getEllipsisCount(line))
        return bounds
    }

    private fun visible(view: View): Rect = Rect().also {
        assertTrue("view is visible: ${view.id}", view.getGlobalVisibleRect(it))
    }

    private fun atY(view: View): Int = IntArray(2).also(view::getLocationInWindow)[1]

    private fun layOut(a: DocumentViewerActivity) {
        val root = a.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
        val w = a.dpForTest(320)
        val h = a.dpForTest(568)
        repeat(3) {
            root.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
            root.layout(0, 0, w, h)
        }
    }

    private fun DocumentViewerActivity.dpForTest(dp: Int): Int =
        (dp * resources.displayMetrics.density).roundToInt()

    private fun waitFor(condition: () -> Boolean) {
        val until = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < until) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            Thread.sleep(20)
        }
        assertTrue("the real draft move settles", condition())
    }

    @Test(timeout = 45_000)
    fun firstPaintShowsPagePositionAndPreviousSlotAt320dp() = checkCompactSelection(1f, 96)

    @Test(timeout = 45_000)
    @Config(qualifiers = "hi-rIN-w320dp-h568dp-xhdpi")
    fun hindiAtTheExistingFontCapKeepsTheWholePageLabelsAndActions() {
        val tag = AppLanguage.currentTag(app)
        try {
            AppLanguage.apply(app, AppLanguage.HINDI)
            checkCompactSelection(2f, 72)
        } finally {
            AppLanguage.apply(app, tag)
        }
    }
}
