package com.scanwhirl.app.ui

import android.os.Looper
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
}
