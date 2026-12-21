package com.scanwhirl.app.ui

import android.app.Activity
import android.content.Intent
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.ScanWhirlApp
import com.scanwhirl.app.store.DocFixtures
import com.scanwhirl.app.store.RepairPhotoFixture
import com.scanwhirl.app.util.ImportFixtures
import com.scanwhirl.app.util.PageReplace
import com.scanwhirl.app.util.ResetDialogShadowsRule
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w320dp-h568dp-xhdpi")
class PageRepairEditorTest {
    @get:Rule val dialogs = ResetDialogShadowsRule()
    private val app = ApplicationProvider.getApplicationContext<ScanWhirlApp>()
    private val repo get() = app.repository

    @Test(timeout = 45_000)
    fun pickerTargetsItsLaunchPageAcrossNavigationAndUndoRedoOnlyThatDraftPage() {
        val id = DocFixtures.saved(repo, app, name = "Fictional page repair")
        val original = requireNotNull(repo.getDocument(id))
        val originalPages = original.pageFiles.map { it.readBytes() }
        val originalPdf = original.pdfFile.readBytes()
        requireNotNull(runBlocking { repo.pageRepairTarget(id, 1) }) { "Saved fixture must be repairable" }
        val picked = RepairPhotoFixture(app, width = 172, height = 228)
        try {
            val photo = picked.uri
            ActivityScenario.launch<PageViewerActivity>(PageViewerActivity.intent(app, id, 1)).use { flow ->
                awaitShown(flow, R.id.museReplacePage)
                flow.onActivity { a ->
                    val replacement = a.findViewById<View>(R.id.museReplacePage)
                    val ws = a.findViewById<View>(R.id.pageEditorWorkspace)
                    val d = a.resources.displayMetrics.density
                    val width = (320 * d).toInt()
                    val height = (496 * d).toInt()
                    ws.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
                    ws.layout(0, 0, width, height)
                    assertTrue(replacement.height >= 48 * d)
                    val bar = a.findViewById<View>(R.id.musePageRepairBar)
                    val paper = a.findViewById<View>(R.id.pager)
                    assertTrue(paper.bottom <= bar.top)
                    assertTrue(paper.height >= 160 * d)
                    assertTrue(replacement.performClick())
                    val request = requireNotNull(shadowOf(a).nextStartedActivityForResult)
                    assertEquals(Intent.ACTION_GET_CONTENT, request.intent.action)
                    assertEquals("image/*", request.intent.type)
                    // Reproduce navigation before this asynchronous picker result is accepted.
                    jump(a, "3")
                    shadowOf(a).receiveResult(request.intent, Activity.RESULT_OK, Intent().setData(photo))
                }
                assertTrue(await {
                    runBlocking { repo.pageRepairStatus(id) }?.applied == true
                })
                assertDraft(id, originalPages, true)
                flow.onActivity { a ->
                    assertEquals("3 / 3", a.findViewById<TextView>(R.id.pageIndicator).text.toString())
                    jump(a, "2")
                }
                awaitShown(flow, R.id.museTogglePageRepair, R.string.muse_page_repair_undo)
                flow.onActivity { a ->
                    assertTrue(a.findViewById<View>(R.id.musePageRepairNotSaved).isShown)
                    assertTrue(a.findViewById<View>(R.id.museTogglePageRepair).performClick())
                }
                awaitShown(flow, R.id.museTogglePageRepair, R.string.muse_page_repair_redo)
                assertDraft(id, originalPages, false)
                flow.recreate()
                awaitShown(flow, R.id.museTogglePageRepair, R.string.muse_page_repair_redo)
                assertFilterSelectionCount(flow, 0)
                flow.onActivity { a ->
                    assertEquals("2 / 3", a.findViewById<TextView>(R.id.pageIndicator).text.toString())
                    assertTrue(a.findViewById<View>(R.id.museTogglePageRepair).performClick())
                }
                awaitShown(flow, R.id.museTogglePageRepair, R.string.muse_page_repair_undo)
                assertDraft(id, originalPages, true)
                assertFilterSelectionCount(flow, 0)
                flow.onActivity { a -> jump(a, "3") }
                assertFilterSelectionCount(flow, 1)
            }
            assertArrayEquals(originalPdf, original.pdfFile.readBytes())
            original.pageFiles.forEachIndexed { i, page -> assertArrayEquals(originalPages[i], page.readBytes()) }
        } finally { picked.close() }
    }

    @Test(timeout = 30_000)
    fun canceledPickerDoesNotEditAndStagedPageNeverOffersReplacement() {
        val id = DocFixtures.saved(repo, app, name = "Fictional canceled repair")
        requireNotNull(runBlocking { repo.pageRepairTarget(id, 1) }) { "Saved fixture must be repairable" }
        ActivityScenario.launch<PageViewerActivity>(PageViewerActivity.intent(app, id, 1)).use { flow ->
            awaitShown(flow, R.id.museReplacePage)
            flow.onActivity { a ->
                assertTrue(a.findViewById<View>(R.id.museReplacePage).performClick())
                val request = requireNotNull(shadowOf(a).nextStartedActivityForResult)
                shadowOf(a).receiveResult(request.intent, Activity.RESULT_CANCELED, null)
            }
            awaitShown(flow, R.id.museReplacePage)
            assertNull(runBlocking { repo.pageRepairStatus(id) })
            assertNull(runBlocking { repo.draftOf(id) })
        }
        val staged = kotlin.io.path.createTempDirectory("scanwhirl-repair-stage-").toFile()
        try {
            staged.resolve("page_001.jpg").writeBytes(ImportFixtures.image(width = 140, height = 190))
            ActivityScenario.launch<PageViewerActivity>(PageViewerActivity.stagingIntent(app, staged.path, 0)).use { flow ->
                flow.onActivity { a ->
                    assertFalse(a.findViewById<View>(R.id.musePageRepairBar).isShown)
                    assertFalse(a.findViewById<View>(R.id.museReplacePage).isShown)
                    assertTrue(a.findViewById<View>(R.id.pageDock).isShown)
                }
            }
        } finally { staged.deleteRecursively() }
    }

    private fun assertDraft(id: String, originals: List<ByteArray>, applied: Boolean) {
        val draft = runBlocking { repo.draftPages(id) }
        assertEquals(3, draft.size)
        assertArrayEquals(originals[0], draft[0].readBytes())
        assertArrayEquals(originals[2], draft[2].readBytes())
        if (applied) assertEquals(172 to 228, PageReplace.bounds(draft[1]))
        else assertArrayEquals(originals[1], draft[1].readBytes())
    }

    private fun jump(a: PageViewerActivity, page: String) {
        assertTrue(a.findViewById<View>(R.id.pageIndicator).performClick())
        val dialog = requireNotNull(ShadowDialog.getLatestDialog())
        dialog.findViewById<EditText>(R.id.swSheetInput).setText(page)
        assertTrue(dialog.findViewById<View>(R.id.swSheetPrimary).performClick())
    }

    private fun awaitShown(flow: ActivityScenario<PageViewerActivity>, view: Int, text: Int? = null) {
        assertTrue("expected an enabled, visible paper action", await {
            var shown = false
            flow.onActivity { a ->
                val v = a.findViewById<TextView>(view)
                shown = v.isShown && v.isEnabled && (text == null || v.text == a.getString(text))
            }
            shown
        })
    }

    private fun assertFilterSelectionCount(flow: ActivityScenario<PageViewerActivity>, selected: Int) {
        flow.onActivity { a -> assertTrue(a.findViewById<View>(R.id.btnFilter).performClick()) }
        assertTrue(await {
            val sheet = ShadowDialog.getLatestDialog()
            sheet?.isShowing == true && sheet.findViewById<ViewGroup>(R.id.swSheetItems) != null
        })
        flow.onActivity {
            val sheet = requireNotNull(ShadowDialog.getLatestDialog())
            val rows = requireNotNull(sheet.findViewById<ViewGroup>(R.id.swSheetItems))
            assertTrue(rows.childCount > 1)
            assertEquals(selected, (0 until rows.childCount).count { rows.getChildAt(it).isSelected })
            sheet.dismiss()
        }
    }

    private fun await(condition: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + 12_000
        do {
            // The editor coalesces page changes with a delayed main-thread authority lookup.
            // Paused Robolectric must advance virtual time, not just drain already-due work.
            shadowOf(Looper.getMainLooper()).idleFor(100, TimeUnit.MILLISECONDS)
            if (condition()) return true
            Thread.sleep(20)
        } while (System.currentTimeMillis() < deadline)
        return false
    }
}
