package com.scanwhirl.app.ui

import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.store.DocFixtures
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.util.SecureView
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w320dp-h568dp-xhdpi")
class DocumentViewerSavedReviewHandoffTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val repo = ScanRepository(app)

    private fun saved(name: String) = DocFixtures.saved(repo, app, pages = 2, name = name)

    private fun action(a: DocumentViewerActivity): TextView = a.findViewById(R.id.museViewSavedPdf)

    private fun loaded(a: DocumentViewerActivity): Boolean =
        !a.findViewById<TextView>(R.id.pageCount).text.isNullOrEmpty()

    private fun await(reason: String, condition: () -> Boolean) {
        val end = System.nanoTime() + 8_000_000_000L
        while (System.nanoTime() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            Thread.sleep(25)
        }
        assertTrue(reason, condition())
    }

    @Test(timeout = 30_000)
    fun freshReviewOpensOnlyTheOriginallyBoundSavedPdfAndKeepsTheWorkspace() {
        val id = saved("Reviewed fictional scan")
        val decoy = saved("Newer fictional scan")
        val doc = requireNotNull(repo.getDocument(id))
        val bytes = doc.authoritativePdf.readBytes()
        val before = repo.listDocuments().map { it.id }.toSet()
        assertTrue(before.containsAll(listOf(id, decoy)))
        ActivityScenario.launch<DocumentViewerActivity>(
            DocumentViewerActivity.afterReviewSaveIntent(app, id)
        ).use { s ->
            s.onActivity { a ->
                await("committed PDF is positively ready") { action(a).isShown && action(a).isEnabled }
                val content = a.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
                val density = a.resources.displayMetrics.density
                val w = (320 * density).toInt()
                val h = (496 * density).toInt()
                content.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
                content.layout(0, 0, w, h)
                val open = action(a)
                val select = a.findViewById<View>(R.id.ux130_l4_select_pages)
                assertEquals("View PDF", open.text.toString())
                assertTrue(open.isFocusable && open.width >= 48 * density && open.height >= 48 * density)
                assertTrue(select.isShown && select.isClickable && select.right <= open.left)
                assertTrue(a.findViewById<View>(R.id.bottomDock).isShown)
                assertTrue(open.performClick())
                await("existing internal reader received an intent") {
                    shadowOf(a).peekNextStartedActivity() != null
                }
                val actual = requireNotNull(shadowOf(a).nextStartedActivity)
                val expected = PdfViewerActivity.reviewSavedPdfIntent(a, id, doc.name, doc.revision)
                assertEquals(expected.component, actual.component)
                assertEquals(id, actual.getStringExtra("doc_id"))
                assertEquals(doc.name, actual.getStringExtra("pdf_title"))
                assertEquals(expected.extras?.keySet(), actual.extras?.keySet())
                assertTrue(actual.hasExtra("pdf_review_revision"))
                assertEquals(doc.revision, actual.getLongExtra("pdf_review_revision", Long.MIN_VALUE))
                assertNull(actual.data)
                assertNull(actual.clipData)
                assertFalse("one tap remains latched during reader launch", open.isEnabled)
            }
        }
        assertEquals(before, repo.listDocuments().map { it.id }.toSet())
        assertArrayEquals(bytes, requireNotNull(repo.getDocument(id)).authoritativePdf.readBytes())
    }

    @Test(timeout = 30_000)
    @Config(qualifiers = "hi-w320dp-h568dp-xhdpi")
    fun eligibleHindiHandoffKeepsBothCompleteTargetsAtTheExistingFontCap() {
        RuntimeEnvironment.setFontScale(1.3f)
        try {
            val id = saved("Fictional Hindi layout")
            ActivityScenario.launch<DocumentViewerActivity>(
                DocumentViewerActivity.afterReviewSaveIntent(app, id)
            ).use { s ->
                s.onActivity { a ->
                    assertEquals("hi", a.resources.configuration.locales[0].language)
                    await("eligible Hindi action is positively shown") { action(a).isShown && action(a).isEnabled }
                    val content = a.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
                    val density = a.resources.displayMetrics.density
                    val w = (320 * density).toInt()
                    val h = (496 * density).toInt()
                    content.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
                    content.layout(0, 0, w, h)
                    val open = action(a)
                    val select = a.findViewById<TextView>(R.id.ux130_l4_select_pages)
                    val row = open.parent as View
                    assertEquals("PDF \u0926\u0947\u0916\u0947\u0902", open.text.toString())
                    assertTrue(select.isShown && select.isClickable && select.right <= open.left)
                    for (v in listOf(open, select)) {
                        assertTrue(v.width >= 48 * density && v.height >= 48 * density)
                        assertTrue(v.right <= row.width && v.bottom <= row.height)
                        val label = checkNotNull(v.layout)
                        assertEquals(v.text.length, label.getLineEnd(label.lineCount - 1))
                        for (line in 0 until label.lineCount) assertEquals(0, label.getEllipsisCount(line))
                    }
                }
            }
        } finally {
            RuntimeEnvironment.setFontScale(1.0f)
        }
    }

    @Test(timeout = 30_000)
    fun newerSameIdPdfDoesNotOpenUsingTheOlderDisplayedRevision() {
        val id = saved("Fictional updated PDF")
        ActivityScenario.launch<DocumentViewerActivity>(
            DocumentViewerActivity.afterReviewSaveIntent(app, id)
        ).use { s ->
            s.onActivity { a ->
                await("initial revision is visible") { action(a).isShown && action(a).isEnabled }
                val before = requireNotNull(repo.getDocument(id))
                val newerStamp = maxOf(System.currentTimeMillis(), before.revision) + 10_000L
                assertTrue(before.authoritativePdf.setLastModified(newerStamp))
                val after = requireNotNull(repo.getDocument(id))
                assertTrue("The same document now has a newer revision", after.revision > before.revision)
                assertTrue(action(a).performClick())
                await("the newer revision is rebound on the visible workspace") { action(a).isShown && action(a).isEnabled }
                assertNull("stale tap did not open the reader", shadowOf(a).peekNextStartedActivity())
                assertTrue(action(a).performClick())
                await("a new deliberate tap opens the refreshed revision") { shadowOf(a).peekNextStartedActivity() != null }
                val opened = requireNotNull(shadowOf(a).nextStartedActivity)
                assertEquals(id, opened.getStringExtra("doc_id"))
                assertEquals(after.revision, opened.getLongExtra("pdf_review_revision", Long.MIN_VALUE))
            }
        }
    }

    @Test(timeout = 30_000)
    fun readerRefusesAnOldReviewRevisionBeforeBuildingOrRenderingAnyPreview() {
        val id = saved("Fictional changed on handoff")
        val current = requireNotNull(repo.getDocument(id))
        val originalFactory = PdfViewerActivity.pagesFactory
        val originalBuilder = PdfViewerActivity.previewBuilder
        var rendererOpens = 0
        val fallbackBuilds = java.util.concurrent.atomic.AtomicInteger()
        try {
            PdfViewerActivity.pagesFactory = {
                rendererOpens++
                error("An old review revision cannot be rendered")
            }
            PdfViewerActivity.previewBuilder = { _, _ ->
                fallbackBuilds.incrementAndGet()
                error("A guarded Review entry cannot build a fallback preview")
            }
            val intent = PdfViewerActivity.reviewSavedPdfIntent(app, id, current.name, current.revision - 1)
            val controller = Robolectric.buildActivity(PdfViewerActivity::class.java, intent).setup()
            try {
                await("Reader independently refused the old revision") { controller.get().isFinishing }
                assertEquals(app.getString(R.string.muse_saved_review_updated), ShadowToast.getTextOfLatestToast())
                assertEquals(0, rendererOpens)
                assertEquals(0, fallbackBuilds.get())
            } finally {
                controller.pause().stop().destroy()
            }
        } finally {
            PdfViewerActivity.pagesFactory = originalFactory
            PdfViewerActivity.previewBuilder = originalBuilder
        }
    }

    @Test(timeout = 30_000)
    fun ordinaryLibraryAndOrganizeEntriesNeverShowTheReviewAction() {
        val id = saved("Saved fixture")
        for (intent in listOf(DocumentViewerActivity.intent(app, id),
            DocumentViewerActivity.organizeIntent(app, id))) {
            ActivityScenario.launch<DocumentViewerActivity>(intent).use { s ->
                s.onActivity { a ->
                    await("normal viewer loaded") { loaded(a) }
                    assertEquals(View.GONE, action(a).visibility)
                    action(a).performClick()
                    assertNull(shadowOf(a).peekNextStartedActivity())
                }
            }
        }
    }

    @Test(timeout = 30_000)
    fun aProtectedDocumentDoesNotBecomeAReviewPdfAction() {
        val id = DocFixtures.locked(repo, app, pages = 2)
        ActivityScenario.launch<DocumentViewerActivity>(
            DocumentViewerActivity.afterReviewSaveIntent(app, id)
        ).use { s ->
            s.onActivity { a ->
                await("protected viewer loaded") { loaded(a) }
                assertTrue(SecureView.isSecure(a.window))
                assertEquals(View.GONE, action(a).visibility)
                action(a).performClick()
                assertNull(shadowOf(a).peekNextStartedActivity())
            }
        }
    }

    @Test(timeout = 30_000)
    fun aPdfRemovedAfterTheFirstFrameIsRefusedWhenTapped() {
        val id = saved("Fictional missing PDF")
        ActivityScenario.launch<DocumentViewerActivity>(
            DocumentViewerActivity.afterReviewSaveIntent(app, id)
        ).use { s ->
            s.onActivity { a ->
                await("positive PDF was available at first paint") { action(a).isEnabled && action(a).isShown }
                val doc = requireNotNull(repo.getDocument(id))
                assertTrue(doc.authoritativePdf.delete())
                assertTrue(doc.pageFiles.all { it.isFile })
                assertTrue(action(a).performClick())
                await("stale affordance is removed after tap-time recheck") {
                    action(a).visibility == View.GONE
                }
                assertNull(shadowOf(a).peekNextStartedActivity())
            }
        }
    }

    @Test(timeout = 30_000)
    fun draftAndInFlightSelectionDoNotOfferAnExactSavedViewer() {
        val id = saved("Fictional changed layout")
        runBlocking { repo.draftRotate(id, 0, true) }
        ActivityScenario.launch<DocumentViewerActivity>(
            DocumentViewerActivity.afterReviewSaveIntent(app, id)
        ).use { s ->
            s.onActivity { a ->
                await("draft loaded") { loaded(a) }
                assertEquals(View.GONE, action(a).visibility)
                assertNotNull(repo.getDocument(id))
                assertNull(shadowOf(a).peekNextStartedActivity())
            }
        }
        val fresh = saved("Fictional selection")
        val ordinary = saved("Fictional incoming")
        ActivityScenario.launch<DocumentViewerActivity>(
            DocumentViewerActivity.afterReviewSaveIntent(app, fresh)
        ).use { s ->
            s.onActivity { a ->
                await("fresh PDF ready") { action(a).isShown }
                assertTrue(a.findViewById<View>(R.id.ux130_l4_select_pages).performClick())
                assertEquals(View.GONE, action(a).visibility)
                a.handleIncomingIntent(DocumentViewerActivity.intent(app, ordinary))
                await("new document bound") {
                    a.findViewById<TextView>(R.id.docName).text.toString() == "Fictional incoming"
                }
                assertEquals(View.GONE, action(a).visibility)
                assertNull(shadowOf(a).peekNextStartedActivity())
            }
        }
    }
}
