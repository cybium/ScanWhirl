package com.scanwhirl.app.ui

import android.app.Application
import android.graphics.Bitmap
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.store.DocFixtures
import com.scanwhirl.app.store.ScanRepository
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Founder bug: a PDF page in the reader could not be long-pressed to organize. The reader must
 * select/lift the page and hand it to Organize with that page selected, so the draft, Undo and
 * Save copy / Replace are the organizer's own — never a second save path.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class J5PdfReaderOrganizeTest {

    private lateinit var app: Application
    private lateinit var repo: ScanRepository
    private var defaultPagesFactory: ((ParcelFileDescriptor) -> PdfViewerActivity.PdfPages)? = null

    private class FakePdfPages(override val pageCount: Int) : PdfViewerActivity.PdfPages {
        override fun render(index: Int, maxDim: Int): Bitmap? = null
        override fun close() {}
    }

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        repo = ScanRepository(app)
        defaultPagesFactory = PdfViewerActivity.pagesFactory
        PdfViewerActivity.pagesFactory = { FakePdfPages(3) }
    }

    @After
    fun tearDown() {
        defaultPagesFactory?.let { PdfViewerActivity.pagesFactory = it }
    }

    private fun pollUntil(message: String, timeoutMs: Long = 15_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            shadowOf(android.os.Looper.getMainLooper()).idle()
            if (condition()) return
            Thread.sleep(20)
        }
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertTrue(message, condition())
    }

    @Test
    fun `long press hands the pressed page to organize selected`() {
        val id = DocFixtures.saved(repo, app, pages = 3, name = "Reader pages")
        val controller = Robolectric.buildActivity(
            PdfViewerActivity::class.java,
            PdfViewerActivity.intent(app, id, "Reader pages")
        ).setup()
        try {
            val activity = controller.get()
            shadowOf(android.os.Looper.getMainLooper()).idle()
            pollUntil("the reader pager never bound the document") {
                activity.findViewById<androidx.recyclerview.widget.RecyclerView>(
                    com.scanwhirl.app.R.id.pdfPager
                ).adapter?.itemCount == 3
            }

            activity.organizeLongPressForTest(1)
            shadowOf(android.os.Looper.getMainLooper()).idle()
            pollUntil("the organizer never started") {
                shadowOf(activity).peekNextStartedActivity() != null
            }

            val next = shadowOf(activity).nextStartedActivity
            assertNotNull("the long-press opens Organize", next)
            assertEquals(DocumentViewerActivity::class.java.name, next.component?.className)
            assertTrue("it opens in Organize mode", next.getBooleanExtra("organize", false))
            assertEquals(
                "the pressed page opens selected",
                "page_001.jpg",
                next.getStringExtra("organize_page")
            )
            assertTrue(
                "the reader must not take the needs-pages path",
                org.robolectric.shadows.ShadowToast.getTextOfLatestToast() !=
                    activity.getString(com.scanwhirl.app.R.string.j5_organize_needs_pages)
            )
        } finally {
            controller.destroy()
        }
    }
}
