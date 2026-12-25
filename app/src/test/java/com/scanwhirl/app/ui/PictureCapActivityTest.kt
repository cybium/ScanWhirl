package com.scanwhirl.app.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.Spinner
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.model.ScanDocument
import com.scanwhirl.app.store.DocFixtures
import com.scanwhirl.app.store.OpFaults
import com.scanwhirl.app.store.PictureCapReview
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.util.PdfPageRenderer
import com.scanwhirl.app.util.SecureView
import com.scanwhirl.app.util.Sha256
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.io.File
import java.text.NumberFormat
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Mounted host UI and real repository/staging. No system taps, native renderer, or OCR model. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h840dp-xhdpi")
class PictureCapActivityTest {
    private val app get() = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun `secure lens and limit retry lead to one exact saved receipt that survives recreation`() {
        val repo = ScanRepository(app)
        val source = saved(repo, 3, "Fictional range source")
        val inputs = fingerprints(source)
        val priorIds = ids(repo)
        val oldRenderer = PdfPageRenderer.rendererFactory
        // The real service still builds and opens its checked PDF. The host seam supplies
        // coloured pages only to exercise the mounted preview and navigation handlers.
        PdfPageRenderer.rendererFactory = { fd ->
            assertTrue("Opened a seekable candidate, not an empty surface", fd.fileDescriptor.valid() && fd.statSize > 1)
            object : PdfPageRenderer.Renderer {
                override val pageCount = 2
                override fun openPage(index: Int): PdfPageRenderer.Page = object : PdfPageRenderer.Page {
                    override val width = 120
                    override val height = 150
                    override fun render(bitmap: Bitmap, transform: Matrix, mode: Int) {
                        bitmap.eraseColor(if (index == 0) Color.BLUE else Color.RED)
                    }
                    override fun close() = Unit
                }
                override fun close() = Unit
            }
        }
        val reachedRename = CountDownLatch(1)
        val releaseRename = CountDownLatch(1)
        try {
            launch(source).use { screen ->
                awaitScreen(screen, "actual catalog") { it.findViewById<View>(R.id.pictureCapTray) != null }
                screen.onActivity { a ->
                    assertTrue(SecureView.isSecure(a.window))
                    assertTrue(hasText(a, source.name))
                    val tray = requireNotNull(a.findViewById<ViewGroup>(R.id.pictureCapTray))
                    val cards = tray.getChildAt(0) as ViewGroup
                    assertEquals(3, cards.childCount)
                    for (i in 0 until cards.childCount) {
                        val image = (cards.getChildAt(i) as ViewGroup).getChildAt(0) as ImageView
                        assertTrue("Catalog has an actual source thumbnail", image.drawable != null)
                    }
                    assertTrue(cards.getChildAt(1).performClick())
                    assertTrue(cards.getChildAt(2).performClick())
                    assertEquals(range(a), text(a, R.id.pictureCapRange))
                    assertTrue(cards.getChildAt(1).isSelected)
                    assertTrue(cards.getChildAt(2).isSelected)
                    assertFalse(cards.getChildAt(0).isSelected)
                    a.findViewById<Spinner>(R.id.pictureCapUnit).setSelection(0)
                    a.findViewById<EditText>(R.id.pictureCapLimit).setText("1")
                    click(a, R.id.pictureCapPrimary)
                }

                awaitScreen(screen, "measured one-byte miss and first drawn slot") {
                    text(it, R.id.pictureCapVerdict) == it.getString(R.string.pc_over) && mountedPaper(it, 1)
                }
                screen.onActivity { a ->
                    val bytes = File(scratch().single(), "checked.pdf").length()
                    assertTrue(bytes > 1L)
                    assertEquals(a.getString(R.string.pc_measured, number(a, bytes), number(a, 1)),
                        text(a, R.id.pictureCapBytes))
                    assertTrue(hasText(a, a.getString(R.string.pc_unsaved)))
                    assertFalse(hasText(a, a.getString(R.string.pc_save)))
                    assertEquals(a.getString(R.string.pc_change_limit), text(a, R.id.pictureCapPrimary))
                    assertTrue(SecureView.isSecure(a.window))
                    click(a, R.id.pictureCapPrimary)
                }
                // Change limit reloads/refuses the source asynchronously; don't treat stale views
                // or early scratch absence as a returned option screen.
                awaitScreen(screen, "reloaded catalog after the missed preview") {
                    it.findViewById<View>(R.id.pictureCapTray) != null && text(it, R.id.pictureCapRange) == range(it)
                }
                assertTrue("The discarded miss releases its scratch before another preview", await { scratch().isEmpty() })
                assertEquals(priorIds, ids(repo))

                screen.onActivity { a ->
                    assertEquals(range(a), text(a, R.id.pictureCapRange))
                    assertEquals("1", text(a, R.id.pictureCapLimit))
                    val units = a.findViewById<Spinner>(R.id.pictureCapUnit)
                    assertEquals(listOf("B", "KB", "MB"), (0 until units.count).map { units.getItemAtPosition(it).toString() })
                    assertEquals(0, units.selectedItemPosition)
                    units.setSelection(1)
                    a.findViewById<EditText>(R.id.pictureCapLimit).setText("300")
                    click(a, R.id.pictureCapPrimary)
                }
                awaitScreen(screen, "fitting review with actual prepared file") {
                    text(it, R.id.pictureCapVerdict) == it.getString(R.string.pc_within) &&
                        it.findViewById<View>(R.id.pictureCapPrimary)?.isEnabled == true && mountedPaper(it, 1)
                }
                val checked = File(scratch().single(), "checked.pdf")
                val expectedBytes = checked.length()
                val expectedSha = Sha256.of(checked)
                screen.onActivity { a ->
                    val bytes = checked.length()
                    assertTrue(bytes in 2L..300_000L)
                    assertEquals(a.getString(R.string.pc_measured, number(a, bytes), number(a, 300_000)),
                        text(a, R.id.pictureCapBytes))
                    assertEquals(a.getString(R.string.pc_save), text(a, R.id.pictureCapPrimary))
                    assertTrue(hasText(a, a.getString(R.string.pc_unsaved)))
                    click(a, R.id.pictureCapFull)
                    assertTrue(SecureView.isSecure(a.window))
                    assertTrue(a.findViewById<View>(R.id.pictureCapEnlarge).isEnabled)
                    assertTrue(a.findViewById<View>(R.id.pictureCapFit).isEnabled)
                    assertEquals(a.getString(R.string.pc_back_preview), text(a, R.id.pictureCapPrimary))
                    click(a, R.id.pictureCapNext)
                }
                awaitScreen(screen, "second mounted lens slot") { mountedPaper(it, 2) }
                assertEquals(priorIds, ids(repo))
                screen.onActivity { a ->
                    assertFalse(a.findViewById<View>(R.id.pictureCapNext).isEnabled)
                    assertTrue(a.findViewById<View>(R.id.pictureCapPrevious).isEnabled)
                    click(a, R.id.pictureCapPrimary)
                    assertTrue(mountedPaper(a, 2))
                    assertTrue(hasText(a, a.getString(R.string.pc_unsaved)))
                    assertEquals(a.getString(R.string.pc_save), text(a, R.id.pictureCapPrimary))
                    OpFaults.hook = { phase ->
                        if (phase == "op:before_rename") {
                            reachedRename.countDown()
                            check(releaseRename.await(15, TimeUnit.SECONDS)) { "Host held rename timed out" }
                        }
                    }
                    click(a, R.id.pictureCapPrimary)
                }
                assertTrue("Actual writer reached the checkpoint", await { reachedRename.count == 0L })
                try {
                    screen.recreate()
                    awaitScreen(screen, "same retained Save still in progress after recreation") {
                        hasText(it, it.getString(R.string.pc_saving)) &&
                            it.findViewById<View>(R.id.pictureCapTray) == null
                    }
                } finally {
                    releaseRename.countDown()
                }
                awaitScreen(screen, "deliberate committed receipt") { savedReceipt(it) }
                val added = (ids(repo) - priorIds).single()
                val copy = requireNotNull(repo.getDocument(added))
                assertEquals(priorIds + added, ids(repo))
                assertEquals(2, copy.pageFiles.size)
                assertEquals(expectedBytes, copy.pdfFile.length())
                assertEquals(expectedSha, Sha256.of(copy.pdfFile))
                val originalInstance = arrayOfNulls<PictureCapActivity>(1)
                screen.onActivity { originalInstance[0] = it }
                screen.recreate()
                awaitScreen(screen, "same committed receipt after Activity recreation") { savedReceipt(it) }
                screen.onActivity { a ->
                    assertTrue("The old Activity was replaced", a !== originalInstance[0])
                    assertTrue(SecureView.isSecure(a.window))
                    assertTrue(hasText(a, copy.name))
                    assertTrue(hasText(a, a.getString(R.string.pc_saved_bytes, number(a, expectedBytes))))
                    assertFalse(hasText(a, a.getString(R.string.pc_save)))
                }
                assertEquals(priorIds + added, ids(repo))
                assertEquals(expectedSha, Sha256.of(requireNotNull(repo.getDocument(added)).pdfFile))
            }
            assertTrue("Completing the review releases private scratch", await { scratch().isEmpty() })
            assertEquals(inputs, fingerprints(source))
        } finally {
            releaseRename.countDown()
            OpFaults.reset()
            PdfPageRenderer.rendererFactory = oldRenderer
        }
    }

    @Test
    fun `an actually searchable source mounts the typed refusal without selection or save`() {
        val repo = ScanRepository(app)
        val original = saved(repo, 1, "Fictional searchable source")
        DocFixtures.withOcr(repo, original.id)
        assertTrue("The real repository wrote a searchable PDF", repo.makeSearchable(original.id))
        val searchable = requireNotNull(repo.getDocument(original.id))
        assertTrue(searchable.isSearchable)
        val inputs = fingerprints(searchable)
        val priorIds = ids(repo)

        launch(searchable).use { screen ->
            awaitScreen(screen, "typed searchable refusal") { hasText(it, it.getString(R.string.pc_searchable)) }
            screen.onActivity { a ->
                assertTrue(SecureView.isSecure(a.window))
                assertEquals(a.getString(R.string.close), text(a, R.id.pictureCapPrimary))
                assertNull(a.findViewById<View>(R.id.pictureCapTray))
                assertNull(a.findViewById<View>(R.id.pictureCapPaper))
                assertFalse(hasText(a, a.getString(R.string.pc_save)))
            }
        }
        assertTrue("Unsupported source leaves no candidate", await { scratch().isEmpty() })
        assertEquals(priorIds, ids(repo))
        assertEquals(inputs, fingerprints(searchable))
    }

    @Test
    fun `actual viewer More launches only the displayed document and revision`() {
        val repo = ScanRepository(app)
        val original = saved(repo, 2, "Fictional April notes")
        val decoy = saved(repo, 2, "Fictional April notes draft")
        ActivityScenario.launch<DocumentViewerActivity>(DocumentViewerActivity.intent(app, original.id)).use { screen ->
            assertTrue("Real viewer bound the requested record", await {
                var ready = false
                screen.onActivity { a ->
                    ready = a.findViewById<TextView>(R.id.docName)?.text?.toString() == original.name &&
                        a.findViewById<View>(R.id.bottomDock)?.isShown == true
                }
                ready
            })
            screen.onActivity { a ->
                val bottom = a.findViewById<View>(R.id.bottomDock)
                val more = descendants(bottom).single {
                    it.isClickable && it.contentDescription?.toString() == a.getString(R.string.more)
                }
                assertTrue(more.performClick())
                shadowOf(Looper.getMainLooper()).idle()
                val dialog = requireNotNull(ShadowDialog.getLatestDialog())
                val item = requireNotNull(dialog.findViewById<View>(R.id.pictureCapAction))
                assertTrue(item.isEnabled && item.performClick())
                val visibleRecord = requireNotNull(shadowOf(a).nextStartedActivityForResult).intent
                val expected = PictureCapActivity.intent(a, original.id, original.revision)
                assertEquals(expected.component, visibleRecord.component)
                assertEquals(original.id, visibleRecord.getStringExtra("checked_id"))
                assertEquals(original.revision, visibleRecord.getLongExtra("checked_revision", -1))
                assertTrue(decoy.id != visibleRecord.getStringExtra("checked_id"))
                assertNull(visibleRecord.data)
            }
        }
        assertEquals(setOf(original.id, decoy.id), ids(repo))
    }

    @Test
    fun `limit parser accepts exact byte boundaries and decimal units without rounding`() {
        assertEquals(1L, PictureCapActivity.checkedBytes("1", 0))
        assertEquals(1L, PictureCapActivity.checkedBytes("0.001", 1))
        assertEquals(1L, PictureCapActivity.checkedBytes("0.000001", 2))
        assertEquals(2_500L, PictureCapActivity.checkedBytes("२.५", 1))
        assertEquals(PictureCapReview.MAX_PDF_BYTES,
            PictureCapActivity.checkedBytes(PictureCapReview.MAX_PDF_BYTES.toString(), 0))
        assertNull(PictureCapActivity.checkedBytes((PictureCapReview.MAX_PDF_BYTES + 1).toString(), 0))
        assertNull(PictureCapActivity.checkedBytes("0.1", 0))
    }

    private fun launch(source: ScanDocument): ActivityScenario<PictureCapActivity> =
        ActivityScenario.launch(PictureCapActivity.intent(app, source.id, source.revision))

    private fun saved(repo: ScanRepository, pages: Int, name: String): ScanDocument =
        requireNotNull(repo.getDocument(DocFixtures.saved(repo, app, pages = pages, name = name)))

    private fun scratch(): List<File> = File(app.cacheDir, "picture_cap_private").listFiles().orEmpty().toList()
    private fun ids(repo: ScanRepository) = repo.listDocuments().map { it.id }.toSet()
    private fun fingerprints(source: ScanDocument) =
        (listOf(source.pdfFile) + source.pageFiles).map { it.name to Sha256.of(it) }

    private fun number(activity: PictureCapActivity, n: Number) =
        NumberFormat.getIntegerInstance(activity.resources.configuration.locales[0]).format(n)

    private fun range(a: PictureCapActivity) =
        a.getString(R.string.pc_range, number(a, 2), number(a, 3), number(a, 2))

    private fun savedReceipt(a: PictureCapActivity): Boolean =
        hasText(a, a.getString(R.string.pc_saved)) &&
            text(a, R.id.pictureCapPrimary) == a.getString(R.string.pc_open_copy)

    private fun mountedPaper(a: PictureCapActivity, slot: Int): Boolean {
        val paper = a.findViewById<ImageView>(R.id.pictureCapPaper) ?: return false
        val expected = a.getString(R.string.pc_position, number(a, slot), number(a, 2), number(a, slot + 1))
        return paper.drawable != null && paper.contentDescription?.toString() == expected &&
            text(a, R.id.pictureCapPosition) == expected
    }

    private fun text(a: PictureCapActivity, id: Int): String? =
        a.findViewById<TextView>(id)?.text?.toString()

    private fun hasText(a: PictureCapActivity, expected: String): Boolean =
        descendants(a.window.decorView).filterIsInstance<TextView>().any {
            it.visibility == View.VISIBLE && it.text.toString() == expected
        }

    private fun descendants(root: View): Sequence<View> = sequence {
        yield(root)
        if (root is ViewGroup) {
            repeat(root.childCount) { i -> yieldAll(descendants(root.getChildAt(i))) }
        }
    }

    private fun click(a: PictureCapActivity, id: Int) {
        val view = requireNotNull(a.findViewById<View>(id))
        assertTrue("Mounted enabled action " + id, view.visibility == View.VISIBLE && view.isEnabled)
        assertTrue("Real handler on " + id, view.performClick())
    }

    private fun awaitScreen(
        screen: ActivityScenario<PictureCapActivity>,
        state: String,
        predicate: (PictureCapActivity) -> Boolean
    ) {
        assertTrue("Timed out waiting for " + state, await {
            var observed = false
            screen.onActivity { observed = predicate(it) }
            observed
        })
    }

    private fun await(predicate: () -> Boolean): Boolean {
        val deadline = System.nanoTime() + 12_000_000_000L
        while (System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (predicate()) return true
            Thread.sleep(25)
        }
        shadowOf(Looper.getMainLooper()).idle()
        return predicate()
    }
}
