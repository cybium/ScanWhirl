package com.scanwhirl.app.ui
import com.scanwhirl.app.util.ResetDialogShadowsRule
import org.junit.Rule

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.lifecycle.Lifecycle
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.scanwhirl.app.R
import com.scanwhirl.app.store.PendingScans
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.ui.pagegrid.PageGridView
import com.scanwhirl.app.util.CategoryRules
import com.scanwhirl.app.util.Durable
import com.scanwhirl.app.util.ImageTools
import com.scanwhirl.app.util.ImportFixtures
import com.scanwhirl.app.util.ScanFilter
import com.scanwhirl.app.util.SwActivitySession
import com.scanwhirl.app.util.WorkIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowToast
import java.io.File

/**
 * Review slice 1 (Index + Focus): Focus page + filmstrip, Arrange grid with
 * Earlier / Later / Move to…, viewer round-trip, Save from both modes, and the
 * accessibility floor (48dp targets, 200 % text, contrast). Pages are synthetic
 * images whose WIDTH encodes their original position, so order is checkable
 * through every rename and through the saved document.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h740dp-xhdpi")
class ScanReviewFocusArrangeTest {


    @get:Rule val resetDialogShadows = ResetDialogShadowsRule()
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val repo by lazy { ScanRepository(app) }
    private val dirs = mutableListOf<File>()

    @Before fun installSeams() = WorkIdle.install()

    @After fun cleanup() {
        WorkIdle.reset()
        RuntimeEnvironment.setFontScale(1.0f)
        Durable.resetForTests()
        ScanReviewActivity.stagingRename = { from, to -> from.renameTo(to) }
        dirs.forEach { it.deleteRecursively() }
    }

    // ------------------------------------------------------------- 1 / 5 / 30 pages

    @Test(timeout = 30_000) fun `one page opens in Focus with Page 1 of 1 and a singular save label`() {
        val dir = stage(1)
        launch(dir).use { scenario ->
            scenario.onActivity { a ->
                assertFalse(a.arrangeMode)
                assertTrue(a.findViewById<View>(R.id.focusPanel).isShown)
                assertEquals(View.GONE, a.findViewById<View>(R.id.arrangePanel).visibility)
                assertTrue("one visible status names the page: " + a.text(R.id.reviewStatus),
                    a.text(R.id.reviewStatus).contains("Page 1 of 1"))
                assertEquals(View.GONE, a.findViewById<View>(R.id.btnPrevPage).visibility)
                assertEquals(View.GONE, a.findViewById<View>(R.id.btnNextPage).visibility)
                assertEquals("no order-check control exists", View.GONE, a.findViewById<View>(R.id.orderLink).visibility)
                assertEquals("Save 1 page", a.text(R.id.btnSavePdf))
                assertTrue(a.text(R.id.reviewStatus).endsWith("Not saved yet"))
            }
            await { scenario.get { a ->
                a.findViewById<android.widget.ImageView>(R.id.focusImage).drawable != null &&
                    a.findViewById<View>(R.id.focusLoading).visibility == View.GONE
            } }
            scenario.onActivity { a ->
                assertEquals(View.GONE, a.findViewById<View>(R.id.focusError).visibility)
            }
        }
    }

    @Test(timeout = 30_000) fun `five pages - filmstrip and arrows move the current page and the order check is explicit`() {
        val dir = stage(5)
        launch(dir).use { scenario ->
            scenario.onActivity { a ->
                val film = a.findViewById<RecyclerView>(R.id.filmstrip)
                assertEquals(5, film.adapter!!.itemCount)
                layout(film, 1080, 200)
                film.findViewHolderForAdapterPosition(3)!!.itemView.performClick()
                assertEquals(3, a.currentIndex)
                assertTrue("one visible status names the page: " + a.text(R.id.reviewStatus),
                    a.text(R.id.reviewStatus).contains("Page 4 of 5"))
                layout(film, 1080, 200)
                val cell = film.findViewHolderForAdapterPosition(3)!!.itemView
                assertTrue("current filmstrip cell is marked", cell.isSelected)
                assertEquals("Page 4, shown", cell.contentDescription)

                a.findViewById<View>(R.id.btnNextPage).performClick()
                assertTrue("one visible status names the page: " + a.text(R.id.reviewStatus),
                    a.text(R.id.reviewStatus).contains("Page 5 of 5"))
                assertFalse("no next page after the last", a.findViewById<View>(R.id.btnNextPage).isEnabled)
                a.findViewById<View>(R.id.btnPrevPage).performClick()
                assertEquals(3, a.currentIndex)

                // L2-03: no unenforced "Order looks right" ritual. Arrange is still
                // reachable from the labelled mode toggle; order correctness is
                // proven by the move/save tests and their width assertions below.
                assertEquals("no order-check link", View.GONE, a.findViewById<View>(R.id.orderLink).visibility)
                assertEquals("no order-check card", View.GONE, a.findViewById<View>(R.id.orderCard).visibility)
                assertFalse("no order-confirm button", a.findViewById<View>(R.id.btnOrderOk).isShown)
                a.findViewById<View>(R.id.btnModeArrange).performClick()
                assertTrue("the mode toggle opens Arrange", a.arrangeMode)
                assertEquals("Save 5 pages", a.text(R.id.btnSavePdf))
            }
        }
    }

    @Test(timeout = 30_000) fun `thirty pages stay bounded and every control stays reachable`() {
        val dir = stage(30)
        launch(dir).use { scenario ->
            scenario.onActivity { a ->
                assertEquals(30, a.findViewById<RecyclerView>(R.id.filmstrip).adapter!!.itemCount)
                a.findViewById<View>(R.id.btnModeArrange).performClick()
                val grid = a.findViewById<PageGridView>(R.id.pageGrid)
                assertEquals(30, grid.pageCount())
                assertEquals("two large page tiles across", 2, grid.spanCount)
                layoutRoot(a)
                assertTrue("grid recycles cells (${grid.childCount} bound of 30)", grid.childCount in 1 until 30)
                val save = a.findViewById<View>(R.id.btnSavePdf)
                assertTrue(save.isShown)
                assertEquals("Save 30 pages", a.text(R.id.btnSavePdf))
                a.showPage(29)
                assertTrue("one visible status names the page: " + a.text(R.id.reviewStatus),
                    a.text(R.id.reviewStatus).contains("Page 30 of 30"))
                grid.scrollToPage(29)
                layoutRoot(a)
                val last = requireNotNull(grid.findViewHolderForAdapterPosition(29)).itemView
                assertTrue("the final page has a drag handle", last.findViewById<View>(R.id.pageDragHandle).isShown)
                assertFalse("the legacy move strip is hidden", a.findViewById<View>(R.id.arrangeTools).isShown)
            }
        }
    }

    // ------------------------------------------------------------- Focus <-> Arrange

    @Test(timeout = 30_000) fun `Focus and Arrange share the current page and survive a recreate`() {
        val dir = stage(5)
        launch(dir).use { scenario ->
            scenario.onActivity { a ->
                a.showPage(2)
                a.findViewById<View>(R.id.btnModeArrange).performClick()
                assertTrue(a.arrangeMode)
                assertEquals(View.VISIBLE, a.findViewById<View>(R.id.arrangePanel).visibility)
                assertEquals(View.GONE, a.findViewById<View>(R.id.focusPanel).visibility)
                assertEquals("category rail yields its room to the grid", View.GONE,
                    a.findViewById<View>(R.id.categoryBlock).visibility)
                val grid = a.findViewById<PageGridView>(R.id.pageGrid)
                assertTrue(grid.currentAt(2))
                layout(grid, 1080, 2000)
                val cur = grid.findViewHolderForAdapterPosition(2)!!.itemView
                assertTrue("current page ringed in Arrange", cur.isActivated)
                assertEquals("ring drawn above the thumb", View.VISIBLE, cur.findViewById<View>(R.id.currentRing).visibility)
                val other = grid.findViewHolderForAdapterPosition(1)!!.itemView
                assertFalse(other.isActivated)
                assertEquals(View.GONE, other.findViewById<View>(R.id.currentRing).visibility)

                // Tap selects without changing Focus; the contextual Edit opens that page.
                grid.findViewHolderForAdapterPosition(4)!!.itemView.performClick()
                assertEquals(2, a.currentIndex)
                val edit = a.findViewById<View>(R.id.btnSelEdit)
                assertTrue(edit.isShown && edit.isEnabled)
                assertTrue(edit.performClick())
                assertFalse(a.arrangeMode)
                assertEquals(4, a.currentIndex)
                assertTrue("one visible status names the page: " + a.text(R.id.reviewStatus),
                    a.text(R.id.reviewStatus).contains("Page 5 of 5"))

                a.findViewById<View>(R.id.btnModeArrange).performClick()
                a.showPage(1)
            }
            scenario.recreate()
            scenario.onActivity { a ->
                assertTrue("mode restored", a.arrangeMode)
                assertEquals("current page restored", 1, a.currentIndex)
                assertTrue(a.findViewById<MaterialButton>(R.id.btnModeArrange).isChecked)
            }
        }
    }

    // ------------------------------------------------------------- reorder durability

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test(timeout = 30_000) fun `dragging forward back and to the last slot persists the order`() {
        // TEST3: queue the activity's Main dispatcher for the busy window. reorderStaging sets
        // pageOpBusy synchronously BEFORE launching its IO coroutine, so with the worker queued
        // the busy state (and therefore Save's refusal) is deterministic on any runner speed.
        val scheduler = kotlinx.coroutines.test.TestCoroutineScheduler()
        val testDispatcher = kotlinx.coroutines.test.StandardTestDispatcher(scheduler)
        kotlinx.coroutines.Dispatchers.setMain(testDispatcher)
        // The review screen's own IO work goes on the same scheduler, so the rename passes and
        // their Main continuations all run inside one advanceUntilIdle: the busy window and the
        // final order are deterministic on any runner speed (no real IO thread in between).
        ScanReviewActivity.workDispatcherOverride = testDispatcher
        fun awaitRenamed(condition: () -> Boolean) {
            scheduler.advanceUntilIdle()
            shadowOf(Looper.getMainLooper()).idle()
            if (!condition()) fail("Timed out")
        }
        try {
        val dir = stage(5)
        launch(dir).use { scenario ->
            scenario.onActivity { a ->
                a.showPage(1)
                a.findViewById<View>(R.id.btnModeArrange).performClick()
                // TEST3: the rename's IO work can finish before a synchronous read of pageOpBusy.
                // Hold the activity's Main dispatcher queued for this one window: the click sets
                // pageOpBusy synchronously BEFORE launching the coroutine, so with the worker
                // queued the busy state is deterministic. After the Save-refusal is proven we
                // drain the queued work and the existing width assertions check the rename.
                drag(a, from = 1, to = 2)
                assertTrue(a.pageOpBusy)
                // While the rename pass runs, Save waits instead of reading half-renamed pages.
                a.findViewById<View>(R.id.btnSavePdf).performClick()
                assertEquals(app.getString(R.string.review_busy), ShadowToast.getTextOfLatestToast())
                // Now let the queued rename (and any launch-time decode) run to completion.
                scheduler.advanceUntilIdle()
            }
            awaitRenamed { widths(dir) == listOf(120, 122, 121, 123, 124) && !scenario.get { it.pageOpBusy } }
            assertEquals("nothing saved while busy", 0, repo.listDocuments().size)
            scenario.onActivity { a ->
                assertEquals("selection follows the moved page", 2, a.currentIndex)
                assertEquals("Page moved to position 3", snackbarText(a))
                drag(a, from = 2, to = 1)
            }
            awaitRenamed { widths(dir) == listOf(120, 121, 122, 123, 124) && !scenario.get { it.pageOpBusy } }
            scenario.onActivity { a ->
                assertEquals(1, a.currentIndex)
                drag(a, from = 1, to = 4)
            }
            awaitRenamed { widths(dir) == listOf(120, 122, 123, 124, 121) && !scenario.get { it.pageOpBusy } }
            scenario.onActivity { a -> assertEquals(4, a.currentIndex) }
            assertEquals("no duplicate or temp pages", 5, dir.listFiles()!!.count { it.extension == "jpg" })
            assertTrue(dir.listFiles()!!.none { it.name.startsWith("tmp_") })
        }
        // Durable: a fresh review reads the same order from disk.
        launch(dir).use { scenario ->
            scenario.onActivity { a ->
                val grid = a.findViewById<PageGridView>(R.id.pageGrid)
                assertEquals(listOf(120, 122, 123, 124, 121), grid.pageOrder().map { width(it) })
            }
        }
        } finally {
            kotlinx.coroutines.Dispatchers.resetMain()
        }
    }

    @Test(timeout = 30_000) fun `moved index follows the page through any move`() {
        assertEquals(4, ScanReviewActivity.movedIndex(1, 1, 4))
        assertEquals(1, ScanReviewActivity.movedIndex(2, 0, 4))
        assertEquals(3, ScanReviewActivity.movedIndex(2, 4, 0))
        assertEquals(0, ScanReviewActivity.movedIndex(0, 3, 4))
        assertEquals(2, ScanReviewActivity.movedIndex(1, 2, 1))
    }

    // ------------------------------------------------------------- viewer round trip

    @Test(timeout = 30_000) fun `back from the viewer Focus lands on the page shown there with its edited file`() {
        val dir = stage(4)
        val files = PendingScans.pages(dir)
        launch(dir).use { scenario ->
            var request: Intent? = null
            scenario.onActivity { a ->
                assertTrue(focusTool(a, R.string.crop_action).performClick())
                val crop = shadowOf(a).nextStartedActivity
                assertEquals(PageViewerActivity::class.java.name, crop.component?.className)
                assertTrue("Crop opens the viewer's crop overlay", crop.getBooleanExtra("start_crop", false))
                assertEquals(0, crop.getIntExtra("page_index", -1))

                a.findViewById<View>(R.id.focusImage).performClick()
                request = shadowOf(a).nextStartedActivity
                assertEquals(dir.path, request!!.getStringExtra("staging_dir"))
            }
            // The owner swiped to page 3 in the viewer and rotated it there.
            ImageTools.rotate90(files[2], clockwise = true)
            scenario.onActivity { a ->
                shadowOf(a).receiveResult(
                    request, Activity.RESULT_OK,
                    Intent().putExtra(PageViewerActivity.RESULT_PAGE_NAME, "page_002.jpg")
                )
            }
            scenario.moveToState(Lifecycle.State.STARTED)
            scenario.moveToState(Lifecycle.State.RESUMED)
            scenario.onActivity { a ->
                assertEquals(2, a.currentIndex)
                assertTrue("one visible status names the page: " + a.text(R.id.reviewStatus),
                    a.text(R.id.reviewStatus).contains("Page 3 of 4"))
                val tag = a.findViewById<View>(R.id.focusImage).tag as String
                assertTrue("Focus shows the edited file, not a stale decode",
                    tag.contains("|${files[2].lastModified()}|${files[2].length()}|"))
                assertTrue(a.text(R.id.reviewStatus).endsWith("Edited · not saved"))
            }
        }
    }

    // ------------------------------------------------------------- page edits

    @Test(timeout = 30_000) fun `Rotate in Focus turns the real file and Undo turns it back`() {
        val dir = stage(2)
        val page = PendingScans.pages(dir)[0]
        launch(dir).use { scenario ->
            scenario.onActivity { a -> assertTrue(focusTool(a, R.string.review_tool_rotate).performClick()) }
            await { ImageTools.imageSize(page.readBytes()) == (80 to 120) && !scenario.get { it.pageOpBusy } }
            scenario.onActivity { a ->
                assertEquals("Page 1 rotated", snackbarText(a))
                a.findViewById<View>(com.google.android.material.R.id.snackbar_action).performClick()
            }
            await { ImageTools.imageSize(page.readBytes()) == (120 to 80) && !scenario.get { it.pageOpBusy } }
        }
    }

    @Test(timeout = 30_000) fun `Delete in Focus keeps the position and Undo restores the page`() {
        val dir = stage(3)
        launch(dir).use { scenario ->
            scenario.onActivity { a -> a.showPage(1) }
            // Delete is refused while a page operation (the Focus decode) is in flight.
            await { !scenario.get { it.pageOpBusy } }
            scenario.onActivity { a ->
                assertTrue(focusTool(a, R.string.delete).performClick())
                // Delete is synchronous: it renames the page to `.del` and calls
                // reloadFromDisk() -> renderPages() -> renderStatus() on this very
                // call. A wall-clock await here only added a 20s flake window on a
                // loaded runner (the merge's 3.9k-test gate hit it once); assert the
                // real product effect at the point it must exist instead.
                assertFalse("delete refused while busy", a.pageOpBusy)
                assertTrue("page was not hidden", File(dir, "page_001.jpg.del").exists())
                assertTrue("status did not follow the delete: " + a.text(R.id.reviewStatus),
                    a.text(R.id.reviewStatus).contains("Page 2 of 2"))
            }
            scenario.onActivity { a ->
                assertTrue(File(dir, "page_001.jpg.del").exists())
                assertEquals(1, a.currentIndex)
                assertTrue("one visible status names the page: " + a.text(R.id.reviewStatus),
                    a.text(R.id.reviewStatus).contains("Page 2 of 2"))
                assertEquals("Save 2 pages", a.text(R.id.btnSavePdf))
            }
            shadowOf(Looper.getMainLooper()).idle()
            scenario.onActivity { a ->
                a.findViewById<View>(com.google.android.material.R.id.snackbar_action).performClick()
            }
            // Undo is synchronous too: the action click restores the `.del` page and
            // re-renders the Save label before performClick() returns.
            scenario.onActivity { a ->
                assertTrue("undo did not restore the page: " + deleteSnapshot(a, dir),
                    File(dir, "page_001.jpg").exists())
                assertEquals("Save label did not follow the undo: " + deleteSnapshot(a, dir),
                    "Save 3 pages", a.text(R.id.btnSavePdf))
            }
        }
    }

    @Test(timeout = 30_000) fun `Filter in Focus is stored for that page and survives a relaunch`() {
        val dir = stage(2)
        val staged = PendingScans.pages(dir).associateWith(File::readBytes)
        val optionsFile = File(dir, "filters.txt")
        val before = optionsFile.takeIf(File::exists)?.readBytes()
        launch(dir).use { scenario ->
            scenario.onActivity { a ->
                a.showPage(1)
                assertTrue(focusTool(a, R.string.filter_action).performClick())
                val dialog = ShadowDialog.getLatestDialog()
                assertEquals("Page 2 filter", dialog.findViewById<TextView>(R.id.swSheetTitle).text.toString())
                val choices = dialog.findViewById<ViewGroup>(R.id.museFilterProofChoices)
                assertTrue(choices.findViewWithTag<View>(ScanFilter.BLACKWHITE.id).performClick())
                assertTrue("preview selection never changes staging",
                    before.contentEquals(optionsFile.takeIf(File::exists)?.readBytes()))
            }
            await { ShadowDialog.getLatestDialog().findViewById<View>(R.id.swSheetPrimary).isEnabled }
            scenario.onActivity { a ->
                assertTrue(ShadowDialog.getLatestDialog().findViewById<View>(R.id.swSheetPrimary).performClick())
                assertTrue(optionsFile.readText().contains("page_001.jpg=${ScanFilter.BLACKWHITE.id}"))
                staged.forEach { (file, bytes) -> assertTrue(bytes.contentEquals(file.readBytes())) }
                assertTrue(a.text(R.id.reviewStatus).endsWith("Edited · not saved"))
            }
            scenario.recreate()
            // The status line is painted by the screen's reload, which runs off main after the
            // recreate finishes: wait for the reloaded end state, then keep the assertion.
            await { scenario.get { a -> a.text(R.id.reviewStatus).endsWith("not saved") } }
            scenario.onActivity { a ->
                assertTrue("edited state survives a configuration change",
                    a.text(R.id.reviewStatus).endsWith("Edited · not saved"))
            }
        }
        launch(dir).use { scenario ->
            scenario.onActivity { a ->
                val grid = a.findViewById<PageGridView>(R.id.pageGrid)
                assertEquals(ScanFilter.BLACKWHITE, grid.filterFor(File(dir, "page_001.jpg")))
                assertEquals(ScanFilter.ORIGINAL, grid.filterFor(File(dir, "page_000.jpg")))
            }
        }
    }

    @Test(timeout = 30_000) fun `Filter proof compares real pixels on the same page and cancel writes nothing`() {
        val dir = stage(2)
        val source = PendingScans.pages(dir).associateWith(File::readBytes)
        val optionsFile = File(dir, "filters.txt")
        val optionsBefore = optionsFile.takeIf(File::exists)?.readBytes()
        fun currentPreview(): android.graphics.Bitmap? =
            (ShadowDialog.getLatestDialog().findViewById<android.widget.ImageView>(R.id.museFilterProofImage)
                .drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap
        fun sample(b: android.graphics.Bitmap): Int = b.getPixel(b.width / 4, b.height / 4)

        launch(dir).use { scenario ->
            scenario.onActivity { a ->
                a.showPage(1)
                assertTrue(focusTool(a, R.string.filter_action).performClick())
                val dialog = ShadowDialog.getLatestDialog()
                assertFalse(dialog.findViewById<View>(R.id.swSheetPrimary).isEnabled)
                val presets = dialog.findViewById<ViewGroup>(R.id.museFilterProofChoices)
                assertTrue(presets.findViewWithTag<View>(ScanFilter.COLOUR.id).performClick())
                assertTrue(presets.findViewWithTag<View>(ScanFilter.GREY.id).performClick())
            }
            await { ShadowDialog.getLatestDialog().findViewById<View>(R.id.swSheetPrimary).isEnabled }
            val grey = requireNotNull(currentPreview())
            assertEquals("preview must be the second fixture, not the first", 121, grey.width)
            val greySample = sample(grey)
            assertTrue("the latest Grey selection must not display the superseded color raster",
                android.graphics.Color.red(greySample) in 20..230)
            assertEquals(android.graphics.Color.red(greySample), android.graphics.Color.green(greySample))
            assertEquals(android.graphics.Color.red(greySample), android.graphics.Color.blue(greySample))
            scenario.onActivity {
                assertTrue(ShadowDialog.getLatestDialog().findViewById<View>(R.id.museFilterProofCompare).performClick())
            }
            await { currentPreview() != null }
            val original = requireNotNull(currentPreview())
            assertFalse("Apply cannot commit a different preview while comparing original",
                ShadowDialog.getLatestDialog().findViewById<View>(R.id.swSheetPrimary).isEnabled)
            assertEquals(grey.width, original.width)
            assertEquals(grey.height, original.height)
            assertTrue("actual fixture source is red, not the already filtered raster",
                android.graphics.Color.red(sample(original)) > android.graphics.Color.green(sample(original)) + 40)
            scenario.onActivity {
                val dialog = ShadowDialog.getLatestDialog()
                assertTrue(dialog.findViewById<View>(R.id.museFilterProofCompare).performClick())
                assertEquals("same cached filtered pixels after comparison", greySample, sample(requireNotNull(currentPreview())))
                assertTrue(dialog.findViewById<View>(R.id.swSheetSecondary).performClick())
            }
            await { !ShadowDialog.getLatestDialog().isShowing }
            scenario.onActivity { a ->
                assertEquals(1, a.currentIndex)
                assertEquals("Save 2 pages", a.text(R.id.btnSavePdf))
                assertTrue(a.text(R.id.reviewStatus).endsWith("Not saved yet"))
            }
        }
        source.forEach { (file, bytes) -> assertTrue("staged JPEG was touched", bytes.contentEquals(file.readBytes())) }
        assertTrue("Cancel must not create or change filters.txt",
            optionsBefore.contentEquals(optionsFile.takeIf(File::exists)?.readBytes()))
    }

    @Test(timeout = 30_000) fun `Filter proof respects the ordinary document capture policy`() {
        val dir = stage(1)
        val previous = com.scanwhirl.app.util.Prefs.blockDocScreenshots(app)
        try {
            com.scanwhirl.app.util.Prefs.setBlockDocScreenshots(app, true)
            launch(dir).use { scenario ->
                scenario.onActivity { a ->
                    assertTrue(com.scanwhirl.app.util.SecureView.isSecure(a.window))
                    assertTrue(focusTool(a, R.string.filter_action).performClick())
                    assertTrue("the proof owns a separate window with the same policy",
                        com.scanwhirl.app.util.SecureView.isSecure(ShadowDialog.getLatestDialog().window))
                }
            }
        } finally {
            com.scanwhirl.app.util.Prefs.setBlockDocScreenshots(app, previous)
        }
    }

    // ------------------------------------------------------------- saving

    @Test(timeout = 30_000) fun `Save from Arrange after a move saves exactly one document in the shown order`() {
        val dir = stage(3)
        launch(dir).use { scenario ->
            scenario.onActivity { a ->
                a.findViewById<View>(R.id.btnModeArrange).performClick()
                drag(a, from = 0, to = 1)
            }
            await { widths(dir) == listOf(121, 120, 122) && !scenario.get { it.pageOpBusy } }
            scenario.onActivity { a ->
                a.findViewById<View>(R.id.btnSavePdf).performClick()
                a.findViewById<View>(R.id.btnSavePdf).performClick() // a double tap must not duplicate
            }
            awaitSaved { repo.listDocuments().size == 1 && !dir.exists() }
        }
        val doc = repo.listDocuments().single()
        assertEquals(3, doc.pageCount)
        assertEquals(listOf(121, 120, 122), doc.pageFiles.map { width(it) })
    }

    @Test(timeout = 30_000) fun `Save from Focus saves exactly one document with title and category`() {
        val dir = stage(2)
        launch(dir).use { scenario ->
            scenario.onActivity { a ->
                a.findViewById<android.widget.EditText>(R.id.titleInput).setText("Focus save")
                chip(a, CategoryRules.FORMS).performClick()
                a.showPage(1)
                a.findViewById<View>(R.id.btnSavePdf).performClick()
            }
            awaitSaved { repo.listDocuments().size == 1 && !dir.exists() }
        }
        val doc = repo.listDocuments().single()
        assertEquals("Focus save", doc.name)
        assertEquals(CategoryRules.FORMS, doc.category)
        assertEquals(listOf(120, 121), doc.pageFiles.map { width(it) })
    }

    // ------------------------------------------------------------- visibility & a11y

    @Test(timeout = 30_000) fun `the chosen category chip is visibly marked, not only checked`() {
        val dir = stage(1)
        launch(dir).use { scenario ->
            scenario.onActivity { a ->
                val density = a.resources.displayMetrics.density
                chip(a, CategoryRules.FORMS).performClick()
                val forms = chip(a, CategoryRules.FORMS)
                val study = chip(a, CategoryRules.STUDY)
                assertTrue(forms.isChecked)
                assertEquals(2f * density, forms.chipStrokeWidth, 0.01f)
                assertTrue("tick shown on the chosen chip", forms.isCheckedIconVisible)
                assertEquals(1f * density, study.chipStrokeWidth, 0.01f)
                assertFalse(study.isCheckedIconVisible)
                assertTrue(a.text(R.id.reviewStatus).contains(CategoryRules.label(CategoryRules.FORMS)))
            }
        }
    }

    @Test(timeout = 30_000)
    @Config(qualifiers = "w320dp-h568dp-xhdpi")
    fun `compact More reaches Retake without a swipe and cancellation changes no page`() {
        val dir = stage(3)
        val pages = dir.listFiles { f -> f.extension == "jpg" }!!.sortedBy { it.name }
        val contents = pages.map { it.readBytes().toList() }
        launch(dir).use { scenario ->
            scenario.onActivity { a ->
                val root = layoutRoot(a)
                val density = a.resources.displayMetrics.density
                val more = a.findViewById<View>(R.id.museReviewMore)
                assertTrue(more.isShown && more.isFocusable)
                assertTrue(more.width >= 48 * density && more.height >= 48 * density)
                assertTrue(absBottom(a.findViewById(R.id.btnSavePdf), root) <= root.height)
                a.showPage(1)
                assertTrue(more.performClick())
                val options = requireNotNull(ShadowDialog.getLatestDialog())
                val retake = options.findViewById<View>(R.id.swSheetCommands)
                    .findViewWithTag<View>("retake")
                assertTrue(retake.performClick())
                val confirm = requireNotNull(ShadowDialog.getLatestDialog())
                assertEquals(a.getString(R.string.v2c_retake_title),
                    confirm.findViewById<TextView>(R.id.swSheetTitle).text.toString())
                confirm.findViewById<View>(R.id.swSheetSecondary).performClick()
                assertTrue(a.text(R.id.reviewStatus).contains("Page 2 of 3"))
                assertTrue(a.text(R.id.reviewStatus).endsWith("Not saved yet"))
            }
            assertEquals(contents, pages.map { it.readBytes().toList() })
        }
    }

    @Test(timeout = 30_000)
    @Config(qualifiers = "en-w411dp-h914dp-420dpi")
    fun `modern Focus keeps paper and whole controls before optional categories`() {
        modernReviewPrioritizesPaper("en", 1.0f)
    }

    @Test(timeout = 30_000)
    @Config(qualifiers = "hi-w411dp-h914dp-420dpi")
    fun `modern Hindi at 130 percent retains whole edit controls and nonduplicated More`() {
        modernReviewPrioritizesPaper("hi", 1.3f)
    }

    private fun modernReviewPrioritizesPaper(language: String, textScale: Float) {
        RuntimeEnvironment.setFontScale(textScale)
        val dir = stage(2)
        launch(dir).use { scenario ->
            scenario.onActivity { a ->
                val cfg = a.resources.configuration
                val dp = a.resources.displayMetrics.density
                assertEquals(language, cfg.locales[0].language)
                assertEquals(textScale, cfg.fontScale, 0.01f)
                assertEquals(411, cfg.screenWidthDp)
                val root = a.findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as ViewGroup
                // Budget separately for two system bars, which the host test doesn't render.
                layout(root, (cfg.screenWidthDp * dp).toInt(), ((cfg.screenHeightDp - 48) * dp).toInt())
                val stage = a.findViewById<View>(R.id.focusStage)
                val viewport = a.findViewById<View>(R.id.focusPanel)
                val navigation = a.findViewById<View>(R.id.museReviewPageNavigation)
                val category = a.findViewById<View>(R.id.categoryBlock)
                val row = a.findViewById<View>(R.id.focusTools)
                val save = a.findViewById<View>(R.id.btnSavePdf)
                val more = a.findViewById<View>(R.id.museReviewMore)

                fun rect(v: View): android.graphics.Rect =
                    android.graphics.Rect(0, 0, v.width, v.height).also {
                        root.offsetDescendantRectToMyCoords(v, it)
                    }
                fun inViewport(v: View, atLeast: Int = 48) {
                    assertTrue(v.isShown && v.isEnabled && v.isClickable)
                    assertTrue("Whole target fits above pinned Save", rect(viewport).contains(rect(v)))
                    assertTrue("Width for ${v.contentDescription}", rect(v).width() >= atLeast * dp)
                    assertTrue("Height for ${v.contentDescription}", rect(v).height() >= atLeast * dp)
                }

                assertEquals("The paper starts right inside Focus", rect(viewport).top, rect(stage).top)
                assertTrue("Paper canvas keeps useful height", stage.height >= 200 * dp)
                assertTrue("Page navigator sits outside the paper", rect(stage).bottom <= rect(navigation).top)
                assertTrue("Optional category is after the direct edit controls", rect(row).bottom <= rect(category).top)
                val rail = row.findViewById<ViewGroup>(R.id.swStripContent)
                val expected = listOf(R.string.crop_action, R.string.review_tool_rotate,
                    R.string.filter_action, R.string.review_tool_add)
                assertEquals(expected.map(a::getString), (0 until rail.childCount).map {
                    rail.getChildAt(it).contentDescription.toString()
                })
                val scrolling = row.findViewById<View>(R.id.swStripScroll)
                assertFalse("No partly exposed fifth action", scrolling.canScrollHorizontally(1))
                for (name in expected) {
                    val cell = focusTool(a, name)
                    inViewport(cell)
                    val label = cell.findViewById<TextView>(R.id.swStripLabel)
                    val lp = checkNotNull(label.layout)
                    assertEquals(label.text.length, lp.getLineEnd(lp.lineCount - 1))
                    for (i in 0 until lp.lineCount) assertEquals(0, lp.getEllipsisCount(i))
                }
                inViewport(more)
                assertTrue("56dp Save remains pinned", save.height >= 56 * dp)
                assertTrue("Save never intersects the preview tool viewport", rect(save).top >= rect(viewport).bottom)
                assertTrue(rect(save).bottom <= root.height)
                assertTrue(a.text(R.id.reviewStatus).endsWith(a.getString(R.string.review_status_unsaved)))

                val study = chip(a, CategoryRules.STUDY)
                assertTrue("Manual category still responds after the move", study.performClick())
                assertTrue(study.isChecked)
                assertTrue(a.text(R.id.reviewStatus).contains(study.text))
                assertTrue(more.performClick())
                val sheet = requireNotNull(ShadowDialog.getLatestDialog())
                val overflow = sheet.findViewById<View>(R.id.swSheetCommands)
                for (gone in listOf("crop", "rotate", "filter", "add")) {
                    assertTrue("Direct ${gone} is not repeated", overflow.findViewWithTag<View>(gone) == null)
                }
                for ((key, resource) in listOf("retake" to R.string.vw14_retake, "delete" to R.string.delete)) {
                    val command = requireNotNull(overflow.findViewWithTag<View>(key))
                    assertTrue(command.isShown && command.isClickable)
                    assertEquals(a.getString(resource), command
                        .findViewById<TextView>(R.id.swSheetCommandLabel).text.toString())
                }
                sheet.findViewById<View>(R.id.swSheetSecondary).performClick()
            }
        }
    }

    @Test(timeout = 30_000) fun `at 200 percent text Save stays on screen and every tool keeps a 48dp target`() {
        RuntimeEnvironment.setFontScale(2.0f)
        val dir = stage(5)
        launch(dir).use { scenario ->
            scenario.onActivity { a ->
                val root = layoutRoot(a)
                val dp = a.resources.displayMetrics.density
                fun check(target: View, label: TextView) {
                    assertTrue("${label.text} is shown", target.isShown)
                    assertTrue("${label.text} is >= 48dp tall (${target.height}px)", target.height >= 48 * dp)
                    assertTrue("${label.text} is >= 48dp wide", target.width >= 48 * dp)
                    for (line in 0 until label.layout.lineCount) {
                        assertEquals("${label.text} label not cut", 0, label.layout.getEllipsisCount(line))
                    }
                }
                for (name in listOf(
                    R.string.crop_action, R.string.review_tool_rotate, R.string.filter_action,
                    R.string.review_tool_add, R.string.delete, R.string.vw14_retake
                )) {
                    val cell = focusTool(a, name)
                    check(cell, cell.findViewById(R.id.swStripLabel))
                }
                val save = a.findViewById<View>(R.id.btnSavePdf)
                assertTrue(save.isShown)
                assertTrue("Save fully on screen", absBottom(save, root) <= root.height)
                assertTrue("Focus page keeps real room (${a.findViewById<View>(R.id.focusStage).height / dp}dp)",
                    a.findViewById<View>(R.id.focusStage).height >= 120 * dp)

                a.findViewById<View>(R.id.btnModeArrange).performClick()
                a.toggleSelect(0)
                layoutRoot(a)
                assertFalse("the Focus tool strip leaves Arrange", a.findViewById<View>(R.id.focusTools).isShown)
                for (id in listOf(R.id.btnSelEdit, R.id.btnSelDelete)) {
                    val action = a.findViewById<TextView>(id)
                    check(action, action)
                }
                assertTrue(absBottom(save, root) <= root.height)
                assertTrue("grid keeps at least one row (${a.findViewById<View>(R.id.pageGrid).height / dp}dp)",
                    a.findViewById<View>(R.id.pageGrid).height >= 100 * dp)
            }
        }
    }

    @Test(timeout = 30_000) fun `review colours are legible on the dark theme and the icon glyphs resolve`() {
        fun c(id: Int) = ContextCompat.getColor(app, id)
        val bg = c(R.color.rv_bg)
        listOf(R.color.rv_ink, R.color.rv_ink_2, R.color.rv_ink_3, R.color.rv_accent,
            R.color.rv_warn, R.color.rv_danger).forEach { fg ->
            val ratio = ColorUtils.calculateContrast(c(fg), bg)
            assertTrue("${app.resources.getResourceEntryName(fg)} on rv_bg is $ratio:1", ratio >= 4.5)
        }
        assertTrue(ColorUtils.calculateContrast(c(R.color.rv_on_commit), c(R.color.rv_commit)) >= 4.5)
        // App theme is fixed dark ("no DayNight drift"): a values-night twin would
        // flip Review alone with the system setting, so there must not be one.
        assertFalse(File("src/main/res/values-night/colors.xml").exists())
        listOf(R.drawable.ic_sw_focus_page, R.drawable.ic_sw_arrange, R.drawable.ic_sw_crop,
            R.drawable.ic_sw_rotate, R.drawable.ic_sw_filter, R.drawable.ic_sw_add_page,
            R.drawable.ic_sw_delete, R.drawable.ic_sw_move_page, R.drawable.ic_sw_earlier,
            R.drawable.ic_sw_later, R.drawable.ic_sw_saved).forEach {
            assertNotNull(ContextCompat.getDrawable(app, it))
        }
    }

    // ------------------------------------------------------------- page delete safety (SW-2)

    /**
     * SW-2: a rotation inside the Undo window must not make the page delete permanent.
     * The reference is the page viewer's H5-5 test: a configuration change restores the
     * hidden page instead of committing it.
     */
    @Test(timeout = 30_000) fun `rotation inside the delete Undo window restores the hidden page`() {
        val dir = stage(3)
        val page = PendingScans.pages(dir)[1]
        launch(dir).use { scenario ->
            scenario.onActivity { a ->
                a.showPage(1)
                assertTrue(focusTool(a, R.string.delete).performClick())
                assertTrue("the page is hidden for Undo", File(page.path + ".del").exists())
            }
            scenario.recreate()
            shadowOf(Looper.getMainLooper()).idle()
            scenario.onActivity { a ->
                assertTrue("rotation must not delete the page", page.isFile)
                assertFalse("the .del marker is renamed back", File(page.path + ".del").exists())
                assertEquals("every page is back", 3, PendingScans.pages(dir).size)
            }
        }
        assertTrue(page.isFile)
    }

    /** SW-2: a `.del` left by a process death is restored the next time review opens. */
    @Test(timeout = 30_000) fun `orphaned del page is restored on a fresh launch`() {
        val dir = stage(2)
        val orphan = File(dir, "page_001.jpg.del")
        File(dir, "page_001.jpg").renameTo(orphan)
        launch(dir).use { scenario ->
            scenario.onActivity { a ->
                assertTrue("the orphaned page is back", File(dir, "page_001.jpg").isFile)
                assertFalse(orphan.exists())
                assertEquals(2, PendingScans.pages(dir).size)
            }
        }
    }

    /** SW-2: a tombstone means the delete really committed - never resurrect it. */
    @Test(timeout = 30_000) fun `tombstoned del page stays deleted on a fresh launch`() {
        val dir = stage(2)
        File(dir, "page_001.jpg").renameTo(File(dir, "page_001.jpg.del"))
        File(dir, "page_001.jpg.gone").writeText("1")
        launch(dir).use { scenario ->
            scenario.onActivity { a ->
                assertFalse("committed delete is not resurrected", File(dir, "page_001.jpg").exists())
                assertFalse(File(dir, "page_001.jpg.del").exists())
                assertFalse(File(dir, "page_001.jpg.gone").exists())
                assertEquals(1, PendingScans.pages(dir).size)
            }
        }
    }

    /** SW-2: a failed hide rename keeps the page and says so - never a silent loss. */
    @Test(timeout = 30_000) fun `a failed hide rename keeps the page and reports it`() {
        val dir = stage(2)
        val page = PendingScans.pages(dir)[0]
        ScanReviewActivity.stagingRename = { _, _ -> false }
        try {
            launch(dir).use { scenario ->
                scenario.onActivity { a ->
                    a.showPage(0)
                    ShadowToast.reset()
                    assertTrue(focusTool(a, R.string.delete).performClick())
                    assertTrue("the page is not hidden", page.isFile)
                    assertFalse(File(page.path + ".del").exists())
                    val toast = ShadowToast.getTextOfLatestToast().toString()
                    assertTrue("the failure is named: $toast",
                        toast.contains(app.getString(R.string.review_page_hide_failed)))
                }
            }
        } finally {
            ScanReviewActivity.stagingRename = { from, to -> from.renameTo(to) }
        }
    }

    /** SW-2: if the undo rename fails, the copy fallback still brings the page back. */
    @Test(timeout = 30_000) fun `undo after a failed rename still restores the page by copy`() {
        val dir = stage(2)
        val page = PendingScans.pages(dir)[0]
        launch(dir).use { scenario ->
            scenario.onActivity { a ->
                a.showPage(0)
                assertTrue(focusTool(a, R.string.delete).performClick())
                assertTrue(File(page.path + ".del").exists())
            }
            // One transient rename failure: the fallback copy must still bring the page back.
            var failNext = true
            ScanReviewActivity.stagingRename = { from, to ->
                if (failNext) { failNext = false; false } else from.renameTo(to)
            }
            try {
                shadowOf(Looper.getMainLooper()).idle()
                scenario.onActivity { a ->
                    a.findViewById<View>(com.google.android.material.R.id.snackbar_action).performClick()
                }
                scenario.onActivity {
                    assertTrue("copy fallback restores the page", page.isFile)
                    assertFalse(File(page.path + ".del").exists())
                }
            } finally {
                ScanReviewActivity.stagingRename = { from, to -> from.renameTo(to) }
            }
        }
    }

    /**
     * SW-2: a page path can be reused. Hiding the new page must never rename over
     * an older unmarked `.del` - that would silently lose the older page.
     */
    @Test(timeout = 30_000) fun `hiding a reused page path never overwrites an orphaned del`() {
        val dir = stage(2)
        val page = PendingScans.pages(dir)[0]
        val orphan = File(page.path + ".del")
        orphan.writeText("older hidden page")
        launch(dir).use { scenario ->
            scenario.onActivity { a ->
                a.showPage(0)
                ShadowToast.reset()
                assertTrue(focusTool(a, R.string.delete).performClick())
                assertTrue("the page stays visible", page.isFile)
                assertEquals("the older .del is untouched", "older hidden page", orphan.readText())
                val toast = ShadowToast.getTextOfLatestToast().toString()
                assertTrue("the refusal is named: $toast",
                    toast.contains(app.getString(R.string.review_page_hide_failed)))
            }
        }
    }

    /**
     * SW-2: a `.gone` tombstone left at a reused path belongs to an older file. It
     * must be removed before the new page is hidden; otherwise the next open takes
     * the new Undo-pending `.del` for a committed delete and drops the page.
     *
     * The second session opens the same staging folder while the first never ran
     * onDestroy: that is the process-death case the restore exists for.
     */
    @Test(timeout = 30_000) fun `a stale tombstone does not turn a new Undo-pending delete into a committed one on reopen`() {
        val dir = stage(2)
        val page = PendingScans.pages(dir)[0]
        File(page.path + ".gone").writeText("1")
        launch(dir).use { first ->
            first.onActivity { a ->
                a.showPage(0)
                assertTrue(focusTool(a, R.string.delete).performClick())
                assertTrue("the page is hidden for Undo", File(page.path + ".del").exists())
            }
            launch(dir).use { second ->
                second.onActivity {
                    assertTrue("the Undo-pending page is restored, not deleted", page.isFile)
                    assertFalse(File(page.path + ".del").exists())
                    assertFalse(File(page.path + ".gone").exists())
                }
            }
        }
    }

    /**
     * SW-2: after a verified save, a configuration change must not restore a
     * pending delete: the page is already absent from the saved document.
     */
    @Test(timeout = 30_000) fun `a saved review does not restore pending deletes on rotation`() {
        val dir = stage(2)
        val page = PendingScans.pages(dir)[0]
        launch(dir).use { scenario ->
            scenario.onActivity { a ->
                // Even stale in-memory pending state must not undo a published delete.
                assertTrue(page.renameTo(File(page.path + ".del")))
                File(page.path + ".gone").writeText("1")
                ScanReviewActivity::class.java.getDeclaredField("saved")
                    .apply { isAccessible = true }.setBoolean(a, true)
                val pending = ScanReviewActivity::class.java.getDeclaredField("pendingDeletes")
                    .apply { isAccessible = true }
                @Suppress("UNCHECKED_CAST")
                (pending.get(a) as MutableSet<String>).add(page.path)
            }
            scenario.recreate()
            shadowOf(Looper.getMainLooper()).idle()
            scenario.onActivity {
                assertFalse("a published delete is not undone by rotation", page.exists())
                assertFalse(File(page.path + ".del").exists())
                assertFalse(File(page.path + ".gone").exists())
            }
        }
    }

    // ------------------------------------------------------------- helpers

    private fun drag(activity: ScanReviewActivity, from: Int, to: Int) {
        val grid = activity.findViewById<PageGridView>(R.id.pageGrid)
        grid.scrollToPage(from)
        layoutRoot(activity)
        val cell = requireNotNull(grid.findViewHolderForAdapterPosition(from)).itemView
        assertTrue("the page offers a visible drag handle", cell.findViewById<View>(R.id.pageDragHandle).isShown)
        assertTrue("the page can be dragged from $from to $to", grid.simulateDrag(from, to))
    }

    private fun stage(count: Int) = PendingScans.create(app).also { dir ->
        dirs.add(dir)
        repeat(count) { File(dir, "page_%03d.jpg".format(it)).writeBytes(ImportFixtures.image(width = 120 + it)) }
    }

    private fun launch(dir: File) =
        SwActivitySession.launch<ScanReviewActivity>(ScanReviewActivity.intent(app, dir.path, null, "Doc"))

    private fun width(f: File) = ImageTools.imageSize(f.readBytes())!!.first
    /** Null while a rename pass is mid-flight (page -> tmp -> page). */
    private fun widths(dir: File): List<Int>? =
        try { PendingScans.pages(dir).map { width(it) } } catch (_: Exception) { null }

    private fun Activity.text(id: Int) = findViewById<TextView>(id).text.toString()

    private fun chip(a: ScanReviewActivity, category: String): Chip {
        val rail = a.findViewById<ChipGroup>(R.id.categoryRail)
        return (0 until rail.childCount).map { rail.getChildAt(it) as Chip }.first { it.tag == category }
    }

    private fun snackbarText(a: Activity): String? =
        a.findViewById<TextView>(com.google.android.material.R.id.snackbar_text)?.text?.toString()

    private fun deleteSnapshot(a: ScanReviewActivity, dir: File): String =
        "status=" + a.text(R.id.reviewStatus) +
            " save=" + a.text(R.id.btnSavePdf) +
            " busy=" + a.pageOpBusy + " index=" + a.currentIndex +
            " files=" + (dir.listFiles()?.map { it.name }?.sorted() ?: emptyList<String>()) +
            " snack=" + snackbarText(a) +
            " action=" + a.findViewById<View>(com.google.android.material.R.id.snackbar_action)

    private fun <T> SwActivitySession<ScanReviewActivity>.get(block: (ScanReviewActivity) -> T): T =
        block(activity)

    private fun layout(v: View, w: Int, h: Int) {
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, w, h)
    }

    /** Lays the screen out as the configured device (360x740dp), no system bars. */
    private fun layoutRoot(a: Activity): View {
        val root = a.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
        val d = a.resources.displayMetrics.density
        val cfg = a.resources.configuration
        repeat(2) { layout(root, Math.round(cfg.screenWidthDp * d), Math.round(cfg.screenHeightDp * d)) }
        return root
    }

    private fun absBottom(v: View, root: View): Int {
        var b = v.bottom
        var p = v.parent as? View
        while (p != null && p !== root) { b += p.top; p = p.parent as? View }
        return b
    }

    /**
     * The review screen's disk work runs on the seam WorkIdle installs (its own IO in the app):
     * drain joins it and runs its Main continuation, so the condition is read after the work
     * finished. A condition that includes the library save (`repo.saveScan`, which owns its own
     * IO pool) still needs [awaitSaved].
     */
    private fun await(condition: () -> Boolean) {
        if (!WorkIdle.await(condition)) fail("Timed out")
    }

    /** The save-to-library path runs inside ScanRepository's own `Dispatchers.IO`; keep its bound. */
    private fun awaitSaved(condition: () -> Boolean) {
        val deadline = System.nanoTime() + 20_000_000_000L
        while (System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            Thread.sleep(5)
        }
        fail("Timed out")
    }
}

internal fun focusTool(activity: ScanReviewActivity, label: Int): View {
    val tools = activity.findViewById<View>(R.id.focusTools)
        .findViewById<ViewGroup>(R.id.swStripContent)
    return (0 until tools.childCount).map(tools::getChildAt).single {
        it.contentDescription == activity.getString(label) && it.isShown
    }
}
