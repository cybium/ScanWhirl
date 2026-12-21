package com.scanwhirl.app.ui

import android.graphics.Bitmap
import android.os.Looper
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import androidx.recyclerview.widget.RecyclerView
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.ScanWhirlApp
import com.scanwhirl.app.model.OcrPage
import com.scanwhirl.app.store.DocFixtures
import com.scanwhirl.app.store.OcrIndexer
import com.scanwhirl.app.util.OcrEngine
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h914dp-420dpi")
class DocumentViewerIndexedReviewHandoffTest {
    private fun await(label: String, test: () -> Boolean) {
        val end = System.nanoTime() + 8_000_000_000L
        while (System.nanoTime() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            if (test()) return
            Thread.sleep(20)
        }
        assertTrue(label, test())
    }

    @Test(timeout = 30_000)
    fun firstEnabledTapUsesSettledPdfWhileTheSavedWorkspaceWasAlreadyAvailable() {
        val app = ApplicationProvider.getApplicationContext<ScanWhirlApp>()
        val repo = app.repository
        val id = DocFixtures.saved(repo, app, pages = 2, name = "Fictional two-page scan")
        val original = requireNotNull(repo.getDocument(id))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val publishEntered = CompletableDeferred<Unit>()
        val allowPublish = CompletableDeferred<Unit>()
        val changedPdfTime = CompletableDeferred<Boolean>()
        val previous = app.indexer
        val controlled = OcrIndexer(repo, scope,
            recognize = { OcrEngine.OcrResult("fictional", OcrPage(0, 0, emptyList())) },
            afterIndexed = { changed ->
                assertEquals(id, changed)
                publishEntered.complete(Unit)
                allowPublish.await()
                // Simulate the known index callback's same-ID publication without arbitrary sleeps.
                changedPdfTime.complete(original.authoritativePdf.setLastModified(
                    maxOf(System.currentTimeMillis(), original.revision) + 10_000L))
            }
        )
        try {
            app.indexer = controlled
            controlled.enqueue(id)
            runBlocking { withTimeout(5_000) { publishEntered.await() } }
            ActivityScenario.launch<DocumentViewerActivity>(
                DocumentViewerActivity.afterReviewSaveIntent(app, id)
            ).use { scenario ->
                scenario.onActivity { workspace ->
                    val view = workspace.findViewById<TextView>(R.id.museViewSavedPdf)
                    await("the saved workspace remains available during the background callback") {
                        workspace.findViewById<TextView>(R.id.pageCount).text.toString().contains("2 pages")
                    }
                    assertEquals(original.name, workspace.findViewById<TextView>(R.id.docName).text.toString())
                    assertFalse("the intermediate revision must not be available for a tap", view.isShown && view.isEnabled)
                    assertNull(shadowOf(workspace).peekNextStartedActivity())

                    allowPublish.complete(Unit)
                    assertTrue(runBlocking { withTimeout(5_000) { changedPdfTime.await() } })
                    await("the settled current PDF is positively bound") { view.isShown && view.isEnabled }
                    val settled = requireNotNull(repo.getDocument(id))
                    assertNotEquals(original.revision, settled.revision)
                    assertTrue(view.performClick())
                    await("first enabled tap opens the exact ordinary saved PDF") {
                        shadowOf(workspace).peekNextStartedActivity() != null
                    }
                    val opened = requireNotNull(shadowOf(workspace).nextStartedActivity)
                    assertEquals(PdfViewerActivity::class.java.name, opened.component?.className)
                    assertEquals(id, opened.getStringExtra("doc_id"))
                    assertEquals(settled.revision, opened.getLongExtra("pdf_review_revision", Long.MIN_VALUE))
                    assertNull(opened.data)
                }
            }
        } finally {
            allowPublish.complete(Unit)
            app.indexer = previous
            scope.cancel()
        }
    }

    @Test(timeout = 30_000)
    fun openingPagesKeepsTheDisplayedPageWhenTheSecondShortPageCrossesTheMidpoint() {
        val app = ApplicationProvider.getApplicationContext<ScanWhirlApp>()
        val id = DocFixtures.saved(app.repository, app, pages = 2, name = "Two landscape pages")
        val doc = requireNotNull(app.repository.getDocument(id))
        val originalFactory = PdfViewerActivity.pagesFactory
        // Test the real Reader/deck binding, not native PDF pixels.
        PdfViewerActivity.pagesFactory = {
            object : PdfViewerActivity.PdfPages {
                override val pageCount = 2
                override fun render(index: Int, maxDim: Int): Bitmap =
                    Bitmap.createBitmap(160, 120, Bitmap.Config.ARGB_8888)
                override fun close() = Unit
            }
        }
        try {
            ActivityScenario.launch<PdfViewerActivity>(
                PdfViewerActivity.reviewSavedPdfIntent(app, id, doc.name, doc.revision)
            ).use { scenario ->
                scenario.onActivity { reader ->
                    val root = reader.findViewById<View>(android.R.id.content)
                    val pager = reader.findViewById<RecyclerView>(R.id.pdfPager)
                    val indicator = reader.findViewById<TextView>(R.id.pdfPageIndicator)
                    val metrics = reader.resources.displayMetrics
                    fun measure() {
                        val width = (411 * metrics.density).toInt()
                        val height = (936 * metrics.density).toInt()
                        root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
                        root.layout(0, 0, width, height)
                    }
                    await("page 2 lies under the viewport midpoint") {
                        measure()
                        val loaded = (0..1).all { pos ->
                            pager.findViewHolderForAdapterPosition(pos)?.itemView
                                ?.findViewById<android.widget.ImageView>(R.id.pageImage)?.drawable != null
                        }
                        loaded && pager.findChildViewUnder(pager.width / 2f, pager.height / 2f)
                            ?.let(pager::getChildAdapterPosition) == 1
                    }
                    val pages = reader.findViewById<View>(R.id.readerDockPages)
                    // Go to page changes the displayed ordinal immediately. Open Pages in
                    // that event turn so its geometric midpoint still lies on the other page.
                    assertTrue(indicator.performClick())
                    val dialog = requireNotNull(ShadowDialog.getLatestDialog())
                    requireNotNull(dialog.findViewById<EditText>(R.id.swSheetInput)).setText("1")
                    requireNotNull(dialog.findViewById<View>(R.id.swSheetPrimary)).performClick()
                    assertEquals("1 / 2", indicator.text.toString())
                    assertEquals(1, pager.findChildViewUnder(pager.width / 2f, pager.height / 2f)
                        ?.let(pager::getChildAdapterPosition))
                    assertTrue(pages.performClick())
                    val thumbnails = reader.findViewById<LinearLayout>(R.id.readerStripPages)
                    assertEquals(2, thumbnails.childCount)
                    assertEquals("1 / 2", thumbnails.getChildAt(0).contentDescription)
                    assertTrue("the deck selects the visible page already named by the badge",
                        thumbnails.getChildAt(0).isSelected)
                    assertFalse(thumbnails.getChildAt(1).isSelected)
                    measure()
                    assertEquals("1 / 2", indicator.text.toString())
                    assertTrue(thumbnails.getChildAt(0).isSelected)
                }
            }
        } finally {
            PdfViewerActivity.pagesFactory = originalFactory
        }
    }
}
