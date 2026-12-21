package com.scanwhirl.app.ui.pagegrid

import android.app.Application
import android.content.Intent
import android.os.Looper
import android.view.View
import android.view.HapticFeedbackConstants
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.store.DocFixtures
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.ui.DocumentViewerActivity
import com.scanwhirl.app.ui.tools.ToolResultActivity
import com.scanwhirl.app.util.ResetDialogShadowsRule
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Identity, cancellation and protection are independent of screenshot acceptance. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi")
class J5OrganizeIntegrityTest {
    @get:Rule val dialogs = ResetDialogShadowsRule()
    private lateinit var app: Application
    private lateinit var repo: ScanRepository

    @Before fun setup() {
        app = ApplicationProvider.getApplicationContext()
        repo = ScanRepository(app)
    }

    private fun waitFor(condition: () -> Boolean) {
        val until = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < until) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            Thread.sleep(20)
        }
        assertTrue("the actual operation completes", condition())
    }

    private fun open(id: String, block: (DocumentViewerActivity, PageGridView) -> Unit) {
        ActivityScenario.launch<DocumentViewerActivity>(
            DocumentViewerActivity.organizeIntent(app, id)
        ).use { scenario ->
            scenario.onActivity { a ->
                waitFor { a.findViewById<TextView>(R.id.pageCount).text.isNotEmpty() }
                val grid = a.findViewById<PageGridView>(R.id.pageList)
                layoutGrid(grid)
                block(a, grid)
                grid.cancelDrag()
            }
        }
    }

    private fun actual(id: String): List<File> = runBlocking { repo.draftPages(id) }

    private fun layoutGrid(grid: PageGridView) {
        grid.measure(View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1200, View.MeasureSpec.EXACTLY))
        grid.layout(0, 0, 720, 1200)
    }

    private fun settled(activity: DocumentViewerActivity): Boolean =
        activity.findViewById<View>(android.R.id.content)
            .findViewWithTag<View>("j5-undo")?.isEnabled == true

    @Test fun `top grip reaches the actual target on the dark and compact screens`() {
        // The recorded dark-profile finger ended inside slot 1, but the
        // translated top of the dragged card stayed below slot 1's top edge.
        val translatedLeft = -190
        val translatedTop = 894
        val grabOffsetX = 396f
        val grabOffsetY = 63f
        val x = translatedLeft + grabOffsetX
        val y = translatedTop + grabOffsetY
        assertTrue(translatedTop > 711)
        assertTrue(reorderGripInsideCard(x, y, 53, 711, 512, 1450, 21))
        assertFalse(reorderGripInsideCard(x, y, 534, 711, 994, 1450, 21))
        assertFalse("crossing only the gutter does not move the page",
            reorderGripInsideCard(520f, y, 53, 711, 512, 1450, 21))
        assertFalse("a few pixels at the edge do not move the page",
            reorderGripInsideCard(55f, y, 53, 711, 512, 1450, 21))
        // The recorded compact horizontal drop lands in the first card's
        // control band, not its paper. That still belongs to the same slot.
        assertTrue(reorderGripInsideCard(226f, 540f, 40, 492, 300, 880, 16))
        assertFalse(reorderGripInsideCard(226f, 540f, 316, 492, 576, 880, 16))
    }

    @Test fun `drag reorder keeps page identity and content`() {
        val id = DocFixtures.saved(repo, app, pages = 3, name = "Admission form")
        val before = actual(id)
        val bytes = before.associateWith { it.readBytes() }
        open(id) { _, grid ->
            assertEquals(2, grid.spanCount)
            assertTrue(grid.simulateDrag(2, 0))
            waitFor { actual(id) == listOf(before[2], before[0], before[1]) }
            actual(id).forEach { assertArrayEquals(bytes.getValue(it), it.readBytes()) }
            assertEquals(before, repo.getDocument(id)!!.pageFiles)
        }
    }

    @Test fun `cancelled drag restores the exact order`() {
        val id = DocFixtures.saved(repo, app, pages = 6)
        open(id) { activity, grid ->
            val before = grid.pageOrder()
            val haptics = mutableListOf<Int>()
            grid.hapticProbe = { haptics.add(it) }
            activity.toggleSelected(1)
            activity.toggleSelected(3)
            layoutGrid(grid)
            assertTrue(grid.startDragAt(1))
            grid.previewDragTo(0)
            assertNotEquals(before, grid.pageOrder())
            activity.onBackPressedDispatcher.onBackPressed()
            assertEquals(before, grid.pageOrder())
            assertTrue(grid.checkedAt(1))
            assertTrue(grid.checkedAt(3))
            assertNull(runBlocking { repo.draftOf(id) })
            assertEquals(before, actual(id))
            assertEquals("cancel has lift feedback only", listOf(HapticFeedbackConstants.DRAG_START), haptics)
            assertFalse("a cancelled drag is not left settling", grid.isSettlingForTest())
            // The screen is ready for the next gesture, not stuck until Back.
            layoutGrid(grid)
            assertTrue("the next drag can start after cancel", grid.startDragAt(0))
            grid.cancelDrag()
            assertEquals(before, grid.pageOrder())
        }
    }

    @Test fun `group drag keeps relative order`() {
        val id = DocFixtures.saved(repo, app, pages = 6)
        val before = actual(id)
        open(id) { activity, grid ->
            activity.toggleSelected(1)
            activity.toggleSelected(3)
            layoutGrid(grid)
            val haptics = mutableListOf<Int>()
            grid.hapticProbe = { haptics.add(it) }
            assertTrue(grid.simulateDrag(1, 0))
            val expected = listOf(before[1], before[3], before[0], before[2], before[4], before[5])
            waitFor { actual(id) == expected && grid.pageOrder() == expected && settled(activity) }
            assertEquals(listOf(HapticFeedbackConstants.DRAG_START, HapticFeedbackConstants.CONFIRM), haptics)
            assertEquals(1, runBlocking { repo.draftOf(id) }!!.history.size)
            activity.undoOrganize()
            waitFor { actual(id) == before && grid.pageOrder() == before &&
                grid.checkedAt(1) && grid.checkedAt(3) }
            assertEquals(0, runBlocking { repo.draftOf(id) }!!.changes)
            assertTrue(grid.checkedAt(1))
            assertTrue(grid.checkedAt(3))
        }
    }

    @Test fun `the last page cannot be deleted`() {
        val id = DocFixtures.saved(repo, app, pages = 1)
        val before = actual(id).single().readBytes()
        open(id) { activity, _ ->
            activity.toggleSelected(0)
            assertFalse(activity.findViewById<View>(R.id.btnSelDelete).isEnabled)
            activity.deleteSelectedPages() // Defensive guard, not only disabled styling.
            assertEquals(1, actual(id).size)
            assertArrayEquals(before, actual(id).single().readBytes())
            assertNull(runBlocking { repo.draftOf(id) })
        }
    }

    @Test fun `TalkBack move action reorders`() {
        val id = DocFixtures.saved(repo, app, pages = 3)
        val before = actual(id)
        open(id) { _, grid ->
            val page3 = grid.findViewHolderForAdapterPosition(2)!!.itemView
            assertTrue(page3.performAccessibilityAction(R.string.j5_move_first, null))
            waitFor { actual(id).first() == before[2] }
            assertEquals(before.toSet(), actual(id).toSet())
        }
    }

    @Test fun `provenance shows only on moved pages`() {
        val id = DocFixtures.saved(repo, app, pages = 3)
        open(id) { activity, grid ->
            val third = grid.pageAt(2)!!
            assertTrue(grid.simulateDrag(2, 0))
            // Wait for the first edit to finish: the next reorder is deliberately ignored while
            // the durable commit is in flight, and "was p.3" must clear when moved back.
            waitFor { actual(id).first() == third && grid.provenanceFor(third, 0) == 3 && settled(activity) }
            assertNull(grid.provenanceFor(grid.pageAt(1)!!, 1))
            assertNull(grid.provenanceFor(grid.pageAt(2)!!, 2))
            activity.reorderPages(0, 2)
            waitFor { actual(id).last() == third && grid.provenanceFor(third, 2) == null && settled(activity) }
        }
    }

    @Test fun `provenance keeps an 8dp bottom inset inside the card`() {
        val id = DocFixtures.saved(repo, app, pages = 3)
        open(id) { _, grid ->
            val third = grid.pageAt(2)!!
            assertTrue(grid.simulateDrag(2, 0))
            waitFor { grid.provenanceFor(third, 0) == 3 }
            grid.refresh()
            layoutGrid(grid)
            // The move animator holds pre-move bounds until it ends; measuring the inset
            // mid-animation reads a stale card height (the label then appears to overflow).
            // Settle first, exactly as the render leg does, then force a fresh layout pass.
            grid.itemAnimator?.endAnimations()
            shadowOf(Looper.getMainLooper()).idle()
            grid.requestLayout()
            repeat(3) { layoutGrid(grid) }
            val card = grid.findViewHolderForAdapterPosition(0)!!.itemView
            val prov = card.findViewWithTag<View>("j5-provenance")
            assertNotNull("the moved page carries a provenance label", prov)
            assertEquals("the provenance label is visible", View.VISIBLE, prov!!.visibility)
            assertTrue("the provenance label is laid out", prov.width > 0 && prov.height > 0)
            assertTrue((prov as TextView).text.isNotEmpty())
            // prov.bottom is relative to the column that parents it; card.bottom is relative
            // to the RecyclerView. Walk the parent chain so the inset is in card coordinates.
            var provBottomInCard = prov!!.bottom
            var ancestor = prov.parent
            while (ancestor !== card) {
                provBottomInCard += (ancestor as View).top
                ancestor = ancestor.parent
            }
            val inset = card.height - provBottomInCard
            val min = (8 * grid.resources.displayMetrics.density).toInt()
            assertTrue("the provenance label sits ${inset}px above the card bottom " +
                "(card h=${card.height}, prov bottom-in-card=$provBottomInCard, " +
                "prov h=${prov.height}); at least $min px (8dp) is required", inset >= min - 1)
        }
    }

    @Test fun `the page number does not jump when the selection check appears`() {
        val id = DocFixtures.saved(repo, app, pages = 3)
        open(id) { activity, grid ->
            layoutGrid(grid)
            val number = grid.findViewHolderForAdapterPosition(0)!!.itemView
                .findViewById<TextView>(R.id.pageNum)
            val before = (number.left + number.right) / 2
            activity.toggleSelected(0)
            layoutGrid(grid)
            val after = (number.left + number.right) / 2
            assertTrue("the number stays centred when the check appears (was $before, now $after)",
                kotlin.math.abs(before - after) <= 1)
            assertTrue(after > 0)
        }
    }

    @Test fun `a drop outside the grid leaves the exact order with no undo`() {
        val id = DocFixtures.saved(repo, app, pages = 4)
        open(id) { _, grid ->
            val before = grid.pageOrder()
            layoutGrid(grid)
            val haptics = mutableListOf<Int>()
            grid.hapticProbe = { haptics.add(it) }
            assertTrue(grid.startDragAt(1))
            grid.previewDragTo(0)
            assertNotEquals(before, grid.pageOrder())
            assertTrue(grid.dropForTest(-40f, 10f))
            assertEquals("an outside drop restores the exact order", before, grid.pageOrder())
            assertNull("an invalid drop creates no undo entry", runBlocking { repo.draftOf(id) })
            assertEquals("no success pulse for an invalid drop",
                listOf(HapticFeedbackConstants.DRAG_START), haptics)
        }
    }

    @Test fun `a second drag cannot interleave with a commit in flight`() {
        val id = DocFixtures.saved(repo, app, pages = 4)
        open(id) { _, grid ->
            val before = grid.pageOrder()
            layoutGrid(grid)
            assertTrue(grid.startDragAt(2))
            grid.previewDragTo(0)
            assertTrue(grid.dropForTest(grid.width / 2f, grid.height / 4f))
            if (grid.isSettlingForTest()) {
                assertFalse("the grid refuses a second lift while settling",
                    grid.startDragAt(0))
            }
            waitFor { !grid.isSettlingForTest() && settledOrder(id, before[2]) }
            val draft = runBlocking { repo.draftOf(id) }!!
            assertEquals("one gesture is one undo entry", 1, draft.history.size)
            assertEquals("the drop survives", before[2], actual(id).first())
        }
    }

    private fun settledOrder(id: String, first: File): Boolean =
        actual(id).firstOrNull() == first

    @Test fun `recreation mid-drag keeps the order and creates no draft`() {
        val id = DocFixtures.saved(repo, app, pages = 4)
        val before = actual(id)
        ActivityScenario.launch<DocumentViewerActivity>(
            DocumentViewerActivity.organizeIntent(app, id)
        ).use { scenario ->
            scenario.onActivity { a ->
                waitFor { a.findViewById<TextView>(R.id.pageCount).text.isNotEmpty() }
                val grid = a.findViewById<PageGridView>(R.id.pageList)
                layoutGrid(grid)
                assertTrue(grid.startDragAt(2))
                grid.previewDragTo(0)
            }
            scenario.recreate()
            scenario.onActivity { a ->
                waitFor { a.findViewById<TextView>(R.id.pageCount).text.isNotEmpty() }
                val grid = a.findViewById<PageGridView>(R.id.pageList)
                assertEquals("the interrupted drag never mutates the order", before, grid.pageOrder())
                assertNull("an interrupted drag creates no undo entry", runBlocking { repo.draftOf(id) })
            }
        }
    }

    @Test fun `a normal open clears the published draft and shows the saved source`() {
        val id = DocFixtures.saved(repo, app, pages = 3, name = "Admission form")
        val before = actual(id)
        val stores = com.scanwhirl.app.store.DraftStore(app.filesDir)
        open(id) { _, grid ->
            assertTrue(grid.simulateDrag(2, 0))
            waitFor { actual(id).first() == before[2] }
            runBlocking { repo.saveDraftAsNew(id, "Admission form (organized)", listOf(0, 1, 2)) }
            stores.markPublished(id)
        }
        assertNotNull("the arrangement is kept for Adjust", runBlocking { repo.draftOf(id) })
        ActivityScenario.launch<DocumentViewerActivity>(
            DocumentViewerActivity.intent(app, id)
        ).use { scenario ->
            scenario.onActivity { a ->
                waitFor { a.findViewById<TextView>(R.id.pageCount).text.isNotEmpty() }
                waitFor { runBlocking { repo.draftOf(id) } == null }
                assertEquals("the normal viewer shows the saved source order",
                    before, a.findViewById<PageGridView>(R.id.pageList).pageOrder())
                assertFalse("no stale draft bar in the normal viewer",
                    a.findViewById<View>(R.id.draftHeader).isShown)
            }
        }
    }

    @Test fun `save keeps a marked draft and opens the shared result`() {
        val id = DocFixtures.saved(repo, app, pages = 3, name = "Admission form")
        val stores = com.scanwhirl.app.store.DraftStore(app.filesDir)
        var resultIntent: Intent? = null
        ActivityScenario.launch<DocumentViewerActivity>(
            DocumentViewerActivity.organizeIntent(app, id)
        ).use { scenario ->
            scenario.onActivity { a ->
                waitFor { a.findViewById<TextView>(R.id.pageCount).text.isNotEmpty() }
                val grid = a.findViewById<PageGridView>(R.id.pageList)
                layoutGrid(grid)
                assertTrue(grid.simulateDrag(2, 0))
                waitFor { !grid.isSettlingForTest() &&
                    a.findViewById<View>(R.id.btnDraftSave).isEnabled }
                a.findViewById<View>(R.id.btnDraftSave).performClick()
                waitFor { org.robolectric.shadows.ShadowDialog.getLatestDialog()?.isShowing == true }
                org.robolectric.shadows.ShadowToast.reset()
                org.robolectric.shadows.ShadowDialog.getLatestDialog()
                    .findViewById<View>(R.id.swSheetPrimary).performClick()
            }
            waitFor {
                stores.isPublished(id) &&
                    repo.listDocuments().count { it.name.contains("organized") } == 1
            }
            scenario.onActivity { a -> resultIntent = shadowOf(a).nextStartedActivity }
        }
        assertNotNull("the save opens the shared result", resultIntent)
        assertEquals(ToolResultActivity::class.java.name, resultIntent!!.component?.className)
        assertNull("no duplicate toast can cover the Result dock",
            org.robolectric.shadows.ShadowToast.getTextOfLatestToast())
    }

    @Test fun `a vaulted document with a residual draft cannot publish or extract`() {
        val id = DocFixtures.saved(repo, app, pages = 3, name = "Vault draft")
        val before = actual(id)
        open(id) { _, grid ->
            assertTrue(grid.simulateDrag(2, 0))
            waitFor { actual(id).first() == before[2] }
            assertEquals(1, repo.listDocuments(includeVaulted = true).size)
            repo.setVaulted(id, true)
            var failed = false
            try {
                runBlocking { repo.saveDraftAsNew(id, "leak", listOf(0, 1, 2)) }
            } catch (e: Exception) {
                failed = true
            }
            assertTrue("a vaulted document must not publish from a residual draft", failed)
            assertEquals("nothing new in the library", 1,
                repo.listDocuments(includeVaulted = true).size)
            assertEquals("the vaulted document stays vaulted", true, repo.getDocument(id)!!.isVaulted)
        }
    }

    @Test fun `thumbnail revision ignores page order so a reorder never rebinds a placeholder`() {
        val id = DocFixtures.saved(repo, app, pages = 3)
        val pages = actual(id)
        open(id) { _, grid ->
            val base = grid.revisionForTest(pages)
            assertEquals("a reversed order keeps the same revision",
                base, grid.revisionForTest(pages.reversed()))
            assertEquals("a single move keeps the same revision",
                base, grid.revisionForTest(listOf(pages[1], pages[0], pages[2])))
        }
    }

    @Test fun `lifting a page hides the dock so the preview is never clipped`() {
        val id = DocFixtures.saved(repo, app, pages = 3)
        open(id) { activity, grid ->
            layoutGrid(grid)
            assertTrue(grid.simulateDrag(2, 0))
            waitFor { !grid.isSettlingForTest() &&
                activity.findViewById<View>(R.id.btnDraftSave).isEnabled &&
                activity.findViewById<View>(R.id.draftBar).visibility == View.VISIBLE }
            assertEquals("the dock is shown before a lift", View.VISIBLE,
                activity.findViewById<View>(R.id.draftBar).visibility)
            assertTrue(grid.startDragAt(1))
            assertEquals("the dock hides for the lift (no clipping, no cover)", View.INVISIBLE,
                activity.findViewById<View>(R.id.draftBar).visibility)
            grid.cancelDrag()
            assertEquals("the dock returns after cancel", View.VISIBLE,
                activity.findViewById<View>(R.id.draftBar).visibility)
        }
    }

    @Test fun `opening a trashed document does not erase its draft or corrected OCR`() {
        val id = DocFixtures.saved(repo, app, pages = 2)
        val geometry = com.scanwhirl.app.model.OcrPage(
            600, 800, listOf(com.scanwhirl.app.model.OcrLine("corrected words", 10, 20, 300, 60))
        )
        repo.ocrStore.putPage(id, "page_000.jpg", "corrected words", geometry)
        runBlocking { repo.draftMove(id, 0, 1) }
        // A previously published arrangement is cleared on a live non-Adjust entry, never in Trash.
        assertTrue(com.scanwhirl.app.store.DraftStore(app.filesDir).markPublished(id))
        val draft = requireNotNull(runBlocking { repo.draftOf(id) })
        val key = requireNotNull(repo.moveToTrash(id))
        assertNull("the viewer cannot load the trashed record as a live document", repo.getDocument(id))

        val controller = Robolectric.buildActivity(
            DocumentViewerActivity::class.java, DocumentViewerActivity.intent(app, id)
        ).create()
        try {
            val viewer = controller.get()
            assertFalse(runBlocking { viewer.reloadDocument() })
            assertTrue("the missing-document route closes the viewer", viewer.isFinishing)
        } finally { controller.destroy() }

        assertEquals("the same document remains restorable", id, repo.restoreFromTrash(key).id)
        assertEquals("the published arrangement survives", draft, runBlocking { repo.draftOf(id) })
        assertEquals("corrected words", repo.ocrDoc(id)["page_000.jpg"])
        assertEquals(geometry, repo.ocrGeometry(id)["page_000.jpg"])
    }

    @Test fun `protecting and reopening a document keeps corrected OCR text and geometry`() {
        val id = DocFixtures.saved(repo, app, pages = 2)
        // The user's corrections: both the text and the line boxes the editor saved.
        repo.ocrStore.putPage(
            id, "page_000.jpg", "corrected words",
            com.scanwhirl.app.model.OcrPage(
                600, 800,
                listOf(com.scanwhirl.app.model.OcrLine("corrected words", 10, 20, 300, 60))
            )
        )
        // The Vault/protect transition on open must invalidate caches only; the saved OCR is
        // the user's data and is removed only when the document itself is deleted or purged.
        repo.setVaulted(id, true)
        ActivityScenario.launch<DocumentViewerActivity>(
            DocumentViewerActivity.intent(app, id)
        ).use { scenario ->
            scenario.onActivity { a ->
                waitFor { a.findViewById<TextView>(R.id.pageCount).text.isNotEmpty() }
            }
        }
        repo.setVaulted(id, false)
        assertEquals("corrected words", repo.ocrDoc(id)["page_000.jpg"])
        val geometry = repo.ocrGeometry(id)["page_000.jpg"]
        assertNotNull("the corrected geometry survives a protect/open cycle", geometry)
        assertEquals(1, geometry!!.lines.size)
        assertEquals("corrected words", geometry.lines.first().text)
    }

    @Test fun `protecting and unlocking a document keeps corrected OCR text and geometry`() {
        val id = DocFixtures.saved(repo, app, pages = 2)
        repo.ocrStore.putPage(
            id, "page_000.jpg", "corrected words",
            com.scanwhirl.app.model.OcrPage(
                600, 800,
                listOf(com.scanwhirl.app.model.OcrLine("corrected words", 10, 20, 300, 60))
            )
        )
        runBlocking { repo.protectPdf(id, "1234") }
        // Opening a protected document must invalidate caches only, exactly like the Vault path.
        ActivityScenario.launch<DocumentViewerActivity>(
            DocumentViewerActivity.intent(app, id)
        ).use { scenario ->
            scenario.onActivity { shadowOf(Looper.getMainLooper()).idle() }
        }
        runBlocking { repo.unlockPdf(id, "1234") }
        assertEquals("corrected words", repo.ocrDoc(id)["page_000.jpg"])
        val geometry = repo.ocrGeometry(id)["page_000.jpg"]
        assertNotNull("the corrected geometry survives protect/open/unlock", geometry)
        assertEquals(1, geometry!!.lines.size)
        assertEquals("corrected words", geometry.lines.first().text)
    }

    @Test fun `the handle lifts its page without changing selection`() {
        val id = DocFixtures.saved(repo, app, pages = 3)
        open(id) { activity, grid ->
            val page = requireNotNull(grid.findViewHolderForAdapterPosition(1)).itemView
            val handle = page.findViewById<View>(R.id.pageDragHandle)
            assertTrue(handle.isShown)
            val down = android.view.MotionEvent.obtain(0, 0, android.view.MotionEvent.ACTION_DOWN, 1f, 1f, 0)
            try {
                assertTrue("the visible handle consumes the press", handle.dispatchTouchEvent(down))
            } finally {
                down.recycle()
            }
            val lift = requireNotNull(grid.liftForTest()) { "the page lifts" }
            assertTrue("the lifted page has elevation", lift.elevation > 0f)
            assertFalse("a handle press is not a selection tap", grid.checkedAt(1))
            assertFalse("selection actions do not cover the drag",
                activity.findViewById<View>(R.id.selectionActionBar).isShown)
            // Robolectric runs with motion off by default, so the lift must not scale.
            assertEquals("reduce motion keeps the page at 1x", 1f, lift.scaleX, 0.001f)
            assertTrue(grid.cancelDrag())
            layoutGrid(grid)
            val restored = requireNotNull(grid.findViewHolderForAdapterPosition(1)).itemView
            assertTrue(restored.performClick())
            assertTrue("tapping the page still selects it", grid.checkedAt(1))
        }
    }

    @Test fun `reduce motion keeps the lift without scaling`() {
        val id = DocFixtures.saved(repo, app, pages = 3)
        val previous = com.scanwhirl.app.ui.kit.SwMotion.animatorOverride
        com.scanwhirl.app.ui.kit.SwMotion.animatorOverride = false
        try {
            open(id) { _, grid ->
                assertTrue(grid.startDragAt(0))
                val lift = requireNotNull(grid.liftForTest())
                assertEquals(1f, lift.scaleX, 0.001f)
                assertEquals(1f, lift.scaleY, 0.001f)
                assertTrue(lift.elevation > 0f)
            }
        } finally {
            com.scanwhirl.app.ui.kit.SwMotion.animatorOverride = previous
        }
    }

    @Test fun `long press drag from first to third commits the draft and undo restores`() {
        val id = DocFixtures.saved(repo, app, pages = 3)
        val before = actual(id)
        open(id) { activity, grid ->
            assertTrue(grid.simulateDrag(0, 2))
            // ItemTouchHelper moved the neighbour live through notifyItemMoved.
            assertEquals(listOf(before[1], before[2], before[0]), grid.pageOrder())
            waitFor { actual(id) == listOf(before[1], before[2], before[0]) }
            waitFor { settled(activity) }
            activity.undoOrganize()
            waitFor { actual(id) == before }
        }
    }

    @Test fun `talkback move later then earlier reorders the draft`() {
        val id = DocFixtures.saved(repo, app, pages = 3)
        val before = actual(id)
        open(id) { activity, grid ->
            val page = requireNotNull(grid.findViewHolderForAdapterPosition(0)?.itemView)
            val info = requireNotNull(page.createAccessibilityNodeInfo())
            val later = requireNotNull(
                info.actionList.firstOrNull {
                    it.label?.toString() == app.getString(R.string.j5_move_later, 1)
                }
            ) { "the page offers Move later: ${info.actionList.map { it.label }}" }
            page.performAccessibilityAction(later.id, null)
            waitFor { actual(id) == listOf(before[1], before[0], before[2]) }
            waitFor { settled(activity) }

            val moved = requireNotNull(grid.findViewHolderForAdapterPosition(1)?.itemView)
            val movedInfo = requireNotNull(moved.createAccessibilityNodeInfo())
            val earlier = requireNotNull(
                movedInfo.actionList.firstOrNull {
                    it.label?.toString() == app.getString(R.string.j5_move_earlier, 2)
                }
            ) { "the page offers Move earlier: ${movedInfo.actionList.map { it.label }}" }
            moved.performAccessibilityAction(earlier.id, null)
            waitFor { actual(id) == before }
        }
    }

    @Test fun `protected docs block selected extract and share`() {
        val id = DocFixtures.locked(repo, app, password = "1234", pages = 3)
        val original = repo.getDocument(id)!!.pdfFile.readBytes()
        ActivityScenario.launch<DocumentViewerActivity>(
            DocumentViewerActivity.intent(app, id)
        ).use { scenario ->
            scenario.onActivity { activity ->
                waitFor { activity.findViewById<TextView>(R.id.pageCount).text.isNotEmpty() }
                activity.toggleSelected(0)
                for (button in listOf(R.id.btnSelShare, R.id.btnSelExtract)) {
                    assertFalse(activity.findViewById<View>(button).isEnabled)
                    activity.findViewById<View>(button).performClick()
                }
                assertNull(shadowOf(activity).peekNextStartedActivity())
                assertFalse(activity.findViewById<PageGridView>(R.id.pageList).dragEnabled)
                assertArrayEquals(original, repo.getDocument(id)!!.pdfFile.readBytes())
                assertNull(runBlocking { repo.draftOf(id) })
            }
        }
    }

    @Test @Config(sdk = [24], qualifiers = "w360dp-h800dp-xhdpi")
    fun `older Android uses supported lift and drop feedback`() {
        val id = DocFixtures.saved(repo, app, pages = 3)
        open(id) { _, grid ->
            val haptics = mutableListOf<Int>()
            grid.hapticProbe = { haptics.add(it) }
            assertTrue(grid.simulateDrag(2, 0))
            assertEquals(listOf(HapticFeedbackConstants.LONG_PRESS,
                HapticFeedbackConstants.VIRTUAL_KEY), haptics)
        }
    }

}
