package com.scanwhirl.app.ui

import android.app.Application
import android.graphics.Bitmap
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.view.View
import android.widget.TextView
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import java.io.File
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.store.DocFixtures
import com.scanwhirl.app.store.ScanRepository
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

/**
 * v2 UI: 07_reader_dock — Share · Pages · Text · Sign · More, a page strip and
 * the protection status in the header. PdfRenderer does not run under Robolectric, so
 * the fake pages seam (F22) carries the screen.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class ReaderDockTest {

    private lateinit var app: Application
    private lateinit var repo: ScanRepository
    private lateinit var defaultFactory: (ParcelFileDescriptor) -> PdfViewerActivity.PdfPages
    private lateinit var defaultPreviewBuilder: (List<File>, File) -> Unit

    private class FakePages(override val pageCount: Int) : PdfViewerActivity.PdfPages {
        override fun render(index: Int, maxDim: Int) = null
        override fun close() = Unit
    }

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        repo = ScanRepository(app)
        defaultFactory = PdfViewerActivity.pagesFactory
        PdfViewerActivity.pagesFactory = { FakePages(3) }
        defaultPreviewBuilder = PdfViewerActivity.previewBuilder
        // A locked scan's preview is otherwise encoded from page images off the main thread;
        // the bytes do not matter (pagesFactory is faked), only that the file is non-empty.
        PdfViewerActivity.previewBuilder = { _, out -> out.writeText("fake preview") }
    }

    @After
    fun tearDown() {
        PdfViewerActivity.pagesFactory = defaultFactory
        PdfViewerActivity.previewBuilder = defaultPreviewBuilder
    }

    private fun pollUntil(timeoutMs: Long = 5_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            Thread.sleep(20)
        }
        shadowOf(Looper.getMainLooper()).idle()
        check(condition()) { "the reader did not finish opening in ${timeoutMs}ms" }
    }

    private fun open(docId: String, name: String, block: (PdfViewerActivity) -> Unit) {
        ActivityScenario.launch<PdfViewerActivity>(PdfViewerActivity.intent(app, docId, name))
            .use { scenario ->
                var ref: PdfViewerActivity? = null
                scenario.onActivity { ref = it }
                // A protected document builds its preview on Dispatchers.IO and only then runs
                // afterOpen(), which binds the dock and sets the protection status. Wait
                // for the loaded dock before inspecting the header or pressing a cell.
                pollUntil {
                    ref?.findViewById<View>(R.id.readerDockPages)?.isShown == true
                }
                scenario.onActivity { activity -> block(activity) }
            }
    }

    @Test
    fun `dock has five actions and a page strip`() {
        val id = DocFixtures.saved(repo, app, pages = 2, name = "Rent agreement")
        open(id, "Rent agreement") { activity ->
            for (viewId in listOf(
                R.id.readerDockShare,
                R.id.readerDockPages,
                R.id.readerDockText,
                R.id.readerDockSign,
                R.id.readerDockMore
            )) {
                val cell = activity.findViewById<View>(viewId)
                assertNotNull("dock cell $viewId is missing", cell)
                assertEquals(View.VISIBLE, cell.visibility)
            }
            assertEquals(View.GONE, activity.findViewById<View>(R.id.readerStrip).visibility)
            activity.findViewById<View>(R.id.readerDockPages).performClick()
            assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.readerStrip).visibility)
            assertEquals(
                3,
                (activity.findViewById<View>(R.id.readerStripPages) as android.view.ViewGroup).childCount
            )
        }
    }

    @Test
    fun `Reader paper never intersects page controls or the open page deck`() {
        val id = DocFixtures.saved(repo, app, pages = 2, name = "Fictional Reader")
        open(id, "Fictional Reader") { a ->
            val root = a.findViewById<View>(android.R.id.content)
            val indicator = a.findViewById<View>(R.id.pdfPageIndicator)
            val pager = a.findViewById<View>(R.id.pdfPager)
            val dock = a.findViewById<View>(R.id.readerDockRoot)
            val dp = a.resources.displayMetrics.density
            fun layout(widthDp: Int) = measure(root, (widthDp * dp).toInt(), (744 * dp).toInt())
            fun y(v: View): Int = IntArray(2).also(v::getLocationInWindow)[1]
            for (width in listOf(411, 320)) {
                layout(width)
                assertTrue("Go to page remains 48dp", indicator.width >= (48 * dp).toInt() &&
                    indicator.height >= (48 * dp).toInt())
                assertTrue("Go to page is above the paper", y(indicator) + indicator.height <= y(pager))
                assertTrue("the dock is below the paper", y(pager) + pager.height <= y(dock))
                val before = pager.height
                assertTrue(a.findViewById<View>(R.id.readerDockPages).performClick())
                layout(width)
                assertTrue("the paper reflows when the page deck opens", pager.height < before && pager.height > 0)
                assertTrue("the open deck never overpaints the paper", y(pager) + pager.height <= y(dock))
                val cell = a.findViewById<LinearLayout>(R.id.readerStripPages).getChildAt(0)
                assertTrue("actual numbered page target is at least 48 by 48dp",
                    cell.width >= (48 * dp).toInt() && cell.height >= (48 * dp).toInt())
                assertEquals("1 / 3", cell.contentDescription)
                assertTrue(a.findViewById<View>(R.id.readerDockPages).performClick())
            }
        }
    }

    @Test
    fun `reader title and actions have independent measured rows at phone widths`() {
        val name = "atlas-qa-fixture - merged"
        val id = DocFixtures.saved(repo, app, pages = 2, name = name)
        open(id, name) { a ->
            val root = a.findViewById<View>(android.R.id.content)
            val header = a.findViewById<View>(R.id.swHeader)
            val title = header.findViewById<TextView>(R.id.swHeaderTitle)
            val back = header.findViewById<View>(R.id.swHeaderBack)
            val find = header.findViewById<View>(R.id.swHeaderAction)
            val go = a.findViewById<View>(R.id.pdfPageIndicator)
            val pager = a.findViewById<View>(R.id.pdfPager)
            val dp = a.resources.displayMetrics.density
            fun box(v: View) = IntArray(2).also(v::getLocationInWindow).let {
                android.graphics.Rect(it[0], it[1], it[0] + v.width, it[1] + v.height)
            }
            for (width in listOf(411, 320)) {
                measure(root, (width * dp).toInt(), (744 * dp).toInt())
                assertEquals(name, title.text.toString())
                assertEquals(name, title.contentDescription?.toString())
                assertTrue("ordinary truncated names do not become lost doc IDs", title.lineCount in 1..2)
                if (width == 411) {
                    assertEquals("the original modern wrapped filename fits a whole line", 1, title.lineCount)
                    assertEquals(0, title.layout.getEllipsisCount(0))
                }
                val head = box(header)
                val named = box(title)
                val openPage = box(go)
                val findAction = box(find)
                assertTrue("the entire live title is above both controls",
                    named.bottom <= minOf(openPage.top, findAction.top))
                assertTrue("both targets are measured inside the visible header",
                    head.contains(openPage) && head.contains(findAction))
                assertTrue(!android.graphics.Rect.intersects(box(back), named))
                assertTrue(!android.graphics.Rect.intersects(openPage, findAction))
                for (target in listOf(back, find, go)) {
                    assertTrue(target.width >= (48 * dp).toInt() && target.height >= (48 * dp).toInt())
                    assertTrue("header work never covers page ink", box(target).bottom <= box(pager).top)
                }
            }
        }
    }

    @Test
    fun `opening Pages at a paper boundary does not turn the page`() {
        val id = DocFixtures.saved(repo, app, pages = 2, name = "Fictional boundary")
        open(id, "Fictional boundary") { a ->
            val root = a.findViewById<View>(android.R.id.content)
            val pager = a.findViewById<RecyclerView>(R.id.pdfPager)
            val lm = pager.layoutManager as LinearLayoutManager
            val indicator = a.findViewById<TextView>(R.id.pdfPageIndicator)
            val dp = a.resources.displayMetrics.density
            fun layout() = measure(root, (411 * dp).toInt(), (744 * dp).toInt())
            layout()
            // Use the real scroll callback to land near the incoming page's
            // boundary. A bare layout with the same attached holders need not send it.
            pager.scrollBy(0, pager.height / 2)
            val incoming = requireNotNull(lm.findViewByPosition(1))
            val desiredTop = pager.height / 2 - (16 * dp).toInt()
            val correction = lm.getDecoratedTop(incoming) - desiredTop
            pager.scrollBy(0, if (correction != 0) correction else (2 * dp).toInt())
            val beforeTop = lm.getDecoratedTop(requireNotNull(lm.findViewByPosition(1)))
            assertTrue("the original midpoint is just inside page 2",
                beforeTop < pager.height / 2 && beforeTop >= pager.height / 2 - (24 * dp).toInt())
            assertEquals("2 / 3", indicator.text.toString())
            assertTrue(a.findViewById<View>(R.id.readerDockPages).performClick())
            layout()
            val top = lm.getDecoratedTop(requireNotNull(lm.findViewByPosition(1)))
            assertTrue("the new midpoint is on the previous page, not on the chosen page",
                top > pager.height / 2 && top < pager.height)
            assertEquals("Pages must preserve the current paper", "2 / 3", indicator.text.toString())
            assertTrue(a.findViewById<LinearLayout>(R.id.readerStripPages).getChildAt(1).isSelected)

            pager.scrollBy(0, 2 * pager.height)
            assertEquals("an actual document scroll can turn the page", "3 / 3", indicator.text.toString())
        }
    }

    @Test
    fun `long page deck loads only visible paper and keeps the selected source`() {
        val strip = HorizontalScrollView(app).apply { visibility = View.GONE }
        val row = LinearLayout(app).apply { orientation = LinearLayout.HORIZONTAL }
        strip.addView(row, android.widget.FrameLayout.LayoutParams(
            android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
            android.view.ViewGroup.LayoutParams.MATCH_PARENT
        ))
        val calls = mutableListOf<Pair<Int, (Bitmap?) -> Unit>>()
        val clicks = mutableListOf<Int>()
        val deck = ReaderPageDeck(strip, row, app.getColor(R.color.sw_cc_canvas),
            { index, done -> calls += index to done }, { clicks += it }, { true })
        val dp = app.resources.displayMetrics.density
        try {
            deck.toggle(64, 37)
            measure(strip, (320 * dp).toInt(), (84 * dp).toInt())
            assertEquals(listOf(37), calls.map { it.first })
            assertTrue("the current page moves into the visible deck", strip.scrollX > 0)
            val page = row.getChildAt(37)
            assertTrue("page 38 is the selected source", page.isSelected)
            assertEquals("38 / 64", page.contentDescription)
            assertTrue(page.performClick())
            assertEquals(listOf(37), clicks)

            // Real bitmap ownership crosses the callback once, then another visible
            // page is requested rather than greedily queueing the whole document.
            calls[0].second(Bitmap.createBitmap(8, 12, Bitmap.Config.ARGB_8888))
            assertEquals(2, calls.size)
            assertTrue("the second request is near the visible selection",
                calls[1].first in 31..42 && calls[1].first != 37)
            deck.toggle(64, 37)
            val pending = Bitmap.createBitmap(8, 12, Bitmap.Config.ARGB_8888)
            calls[1].second(pending)
            assertTrue("a late thumbnail is discarded when its deck closes", pending.isRecycled)
            assertEquals(2, calls.size)
        } finally {
            deck.dispose()
        }
        assertEquals(0, row.childCount)
    }

    private fun measure(view: View, width: Int, height: Int) {
        view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, width, height)
    }

    // v2 UI: 07_reader_dock - Sign opens the stamp editor armed with Sign for this document.
    @Test
    fun `sign opens the stamp editor with the sign tool`() {
        val id = DocFixtures.saved(repo, app, pages = 1, name = "Sign me")
        open(id, "Sign me") { activity ->
            activity.findViewById<View>(R.id.readerDockSign).performClick()
            shadowOf(android.os.Looper.getMainLooper()).idle()
            val started = requireNotNull(shadowOf(activity).nextStartedActivity) {
                "Sign must open the editor"
            }
            assertEquals(
                com.scanwhirl.app.ui.stamp.StampEditorActivity::class.java.name,
                started.component?.className
            )
            assertEquals(
                id,
                started.getStringExtra(
                    com.scanwhirl.app.ui.stamp.StampEditorActivity.EXTRA_DOC_ID
                )
            )
            assertEquals(
                com.scanwhirl.app.ui.stamp.StampEditorActivity.TOOL_SIGN,
                started.getStringExtra(
                    com.scanwhirl.app.ui.stamp.StampEditorActivity.EXTRA_TOOL
                )
            )
        }
    }

    @Test
    fun `a protected document shows the protection status in the header`() {
        val id = DocFixtures.locked(repo, app, password = "1234", pages = 1)
        open(id, "Rent agreement") { activity ->
            assertBadge(activity)
        }
    }

    /**
     * C1 item 1: the badge assertion once raced the off-main preview build (NPE on
     * reading the toolbar). Ten consecutive cold opens prove the synchronisation is
     * deterministic, not a lucky idle. Same assertion, never skipped or weakened.
     */
    @Test
    fun `the protected badge is deterministic across ten cold opens`() {
        val id = DocFixtures.locked(repo, app, password = "1234", pages = 1)
        repeat(10) { run ->
            // C1 review: otherwise opens 2..10 reuse the cached preview PDF and never exercise
            // the asynchronous path that caused the original getLogoDescription() NPE.
            PdfViewerActivity.clearPreviewCacheForTest(app, id)
            open(id, "Rent agreement") { activity ->
                assertBadge(activity, "open ${run + 1}/10")
            }
        }
    }

    private fun assertBadge(activity: PdfViewerActivity, label: String = "") {
        val subtitle = activity.findViewById<TextView>(R.id.swHeaderSubtitle)
        assertEquals("$label protection status is visible", View.VISIBLE, subtitle.visibility)
        assertEquals(
            "$label protected status",
            activity.resources.getQuantityString(R.plurals.pages, 3, 3) +
                " · " + activity.getString(R.string.home_protected),
            subtitle.text.toString()
        )
    }
}
