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
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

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
                val expected = PdfViewerActivity.intent(a, id, doc.name)
                assertEquals(expected.component, actual.component)
                assertEquals(id, actual.getStringExtra("doc_id"))
                assertEquals(doc.name, actual.getStringExtra("pdf_title"))
                assertEquals(expected.extras?.keySet(), actual.extras?.keySet())
                assertNull(actual.data)
                assertNull(actual.clipData)
                assertFalse("one tap remains latched during reader launch", open.isEnabled)
            }
        }
        assertEquals(before, repo.listDocuments().map { it.id }.toSet())
        assertArrayEquals(bytes, requireNotNull(repo.getDocument(id)).authoritativePdf.readBytes())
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
