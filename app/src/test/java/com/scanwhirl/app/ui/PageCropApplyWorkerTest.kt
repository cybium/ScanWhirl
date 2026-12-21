package com.scanwhirl.app.ui

import android.app.Application
import android.content.Intent
import android.graphics.RectF
import android.os.Looper
import android.view.View
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.store.DocFixtures
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.ui.kit.SwDock
import com.scanwhirl.app.util.ImportFixtures
import com.scanwhirl.app.util.PageReplace
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "en-w411dp-h820dp-xhdpi")
class PageCropApplyWorkerTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val repo = ScanRepository(app)

    @After fun clearWorkerObserver() {
        PageViewerActivity.cropBoundsProbe = null
    }

    @Test(timeout = 30_000)
    fun stagedApplyWritesOnlyTheShownPageWithTheChosenRectangle() {
        val dir = kotlin.io.path.createTempDirectory("scanwhirl-staged-crop-").toFile()
        try {
            val staged = (1..3).map { index ->
                File(dir, "page_00$index.jpg").apply {
                    writeBytes(ImportFixtures.image(width = 170 + 10 * index, height = 210))
                }
            }
            val original = staged.map(File::readBytes)
            launch(PageViewerActivity.stagingIntent(app, dir.path, 1)) { scenario ->
                openCrop(scenario)
                apply(scenario, RectF(12f, 18f, 112f, 168f))
                awaitActivity(scenario, "the staged crop closed only after writing page 2") { a ->
                    !a.findViewById<View>(R.id.cropOverlay).isShown &&
                        a.findViewById<TextView>(R.id.pageIndicator).text.toString() == "2 / 3"
                }
                assertEquals(100 to 150, PageReplace.bounds(staged[1]))
                assertFalse(original[1].contentEquals(staged[1].readBytes()))
                assertArrayEquals(original[0], staged[0].readBytes())
                assertArrayEquals(original[2], staged[2].readBytes())
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test(timeout = 30_000)
    fun savedPageCropUpdatesOnlyItsDraftAndLeavesThePublishedPdfAndPagesUntouched() {
        val id = DocFixtures.saved(repo, app, pages = 3, name = "Fictional crop original")
        val stored = requireNotNull(repo.getDocument(id))
        val original = stored.pageFiles.map(File::readBytes)
        val pdf = stored.authoritativePdf.readBytes()

        launch(PageViewerActivity.intent(app, id, 1)) { scenario ->
            openCrop(scenario)
            apply(scenario, RectF(12f, 18f, 112f, 168f))
            awaitActivity(scenario, "the saved-document draft crop closed and kept page 2") { a ->
                !a.findViewById<View>(R.id.cropOverlay).isShown &&
                    a.findViewById<TextView>(R.id.pageIndicator).text.toString() == "2 / 3"
            }
            val draft = runBlocking { repo.draftPages(id) }
            assertEquals(3, draft.size)
            assertEquals(stored.pageFiles[0], draft[0])
            assertEquals(100 to 150, PageReplace.bounds(draft[1]))
            assertNotEquals(stored.pageFiles[1], draft[1])
            assertEquals(stored.pageFiles[2], draft[2])
            assertOriginals(stored.pageFiles, original)
            assertArrayEquals(pdf, stored.authoritativePdf.readBytes())
        }
    }

    @Test(timeout = 30_000)
    fun pendingBoundsReadIsOffMainAndCancelCannotWriteToAnyPageEvenAfterItReturns() {
        val id = DocFixtures.saved(repo, app, pages = 2, name = "Fictional cancelled crop")
        val stored = requireNotNull(repo.getDocument(id))
        val original = stored.pageFiles.map(File::readBytes)
        val pdf = stored.authoritativePdf.readBytes()
        val entered = CountDownLatch(1)
        val unblock = CountDownLatch(1)
        val ranOnMain = AtomicBoolean(true)

        try {
            launch(PageViewerActivity.intent(app, id, 1)) { scenario ->
                openCrop(scenario)
                PageViewerActivity.cropBoundsProbe = {
                    ranOnMain.set(Looper.myLooper() == Looper.getMainLooper())
                    entered.countDown()
                    unblock.await(10, TimeUnit.SECONDS)
                }
                apply(scenario, RectF(12f, 18f, 112f, 168f))
                awaitUntil("actual source bounds preparation starts", timeoutSeconds = 5) {
                    entered.count == 0L
                }
                assertFalse("bounds must not run on Main", ranOnMain.get())
                scenario.onActivity { a ->
                    assertEquals(a.getString(R.string.muse_crop_preparing),
                        a.findViewById<TextView>(R.id.museCropStatus).text.toString())
                    assertFalse(a.findViewById<View>(R.id.btnApplyCrop).isEnabled)
                    val cancel = a.findViewById<View>(R.id.btnCancelCrop)
                    assertTrue(cancel.isEnabled && cancel.performClick())
                    assertFalse(a.findViewById<View>(R.id.cropOverlay).isShown)
                }
                unblock.countDown()
                PageViewerActivity.cropBoundsProbe = null
                // Opening the saved crop again takes the same gate. A ready preview proves
                // the earlier Apply was allowed to return, rather than merely hidden by Cancel.
                openCrop(scenario)
                assertNull(runBlocking { repo.draftOf(id) })
                assertOriginals(stored.pageFiles, original)
                assertArrayEquals(pdf, stored.authoritativePdf.readBytes())
            }
        } finally {
            unblock.countDown()
        }
    }

    @Test(timeout = 30_000)
    fun concurrentDraftReorderCannotRedirectAQueuedCropToTheNeighbor() {
        val id = DocFixtures.saved(repo, app, pages = 3, name = "Fictional reordered crop")
        val stored = requireNotNull(repo.getDocument(id))
        val original = stored.pageFiles.map(File::readBytes)
        val pdf = stored.authoritativePdf.readBytes()
        val entered = CountDownLatch(1)
        val unblock = CountDownLatch(1)

        try {
            launch(PageViewerActivity.intent(app, id, 1)) { scenario ->
                openCrop(scenario)
                PageViewerActivity.cropBoundsProbe = {
                    entered.countDown()
                    unblock.await(10, TimeUnit.SECONDS)
                }
                apply(scenario, RectF(10f, 12f, 110f, 162f))
                awaitUntil("the reorder fixture reaches the held bounds read", timeoutSeconds = 5) {
                    entered.count == 0L
                }
                // Another editor moves page 2 into slot 3 after this screen resolved slot 2.
                val reorderedOnDisk = runBlocking {
                    repo.draftMove(id, 1, 2)
                    // The save increments the on-disk revision and reload derives its
                    // checkpoint. Snapshot both before allowing the queued crop to resume.
                    requireNotNull(repo.draftOf(id))
                }
                unblock.countDown()
                awaitActivity(scenario, "a stale index produces a visible failure, not a crop") { a ->
                    val status = a.findViewById<TextView>(R.id.museCropStatus)
                    status.isShown && status.text == a.getString(R.string.muse_crop_source_changed) &&
                        !a.findViewById<View>(R.id.btnApplyCrop).isEnabled &&
                        a.findViewById<View>(R.id.btnCancelCrop).isEnabled
                }
                assertEquals("the stale crop must leave the entire saved reorder unchanged",
                    reorderedOnDisk, runBlocking { repo.draftOf(id) })
                assertEquals(listOf(stored.pageFiles[0], stored.pageFiles[2], stored.pageFiles[1]),
                    runBlocking { repo.draftPages(id) })
                assertOriginals(stored.pageFiles, original)
                assertArrayEquals(pdf, stored.authoritativePdf.readBytes())
                scenario.onActivity { a ->
                    assertTrue(a.findViewById<View>(R.id.btnCancelCrop).performClick())
                }
            }
        } finally {
            unblock.countDown()
        }
    }

    private fun launch(intent: Intent, body: (ActivityScenario<PageViewerActivity>) -> Unit) {
        ActivityScenario.launch<PageViewerActivity>(intent).use(body)
    }

    private fun openCrop(scenario: ActivityScenario<PageViewerActivity>) {
        scenario.onActivity { a ->
            val host = a.findViewById<View>(R.id.pageDock)
            val dock = requireNotNull(host.findViewById<SwDock>(R.id.swDock))
            val label = a.getString(R.string.crop_action)
            val action = generateSequence(0) { it + 1 }
                .map(dock::actionTarget)
                .takeWhile { it != null }
                .filterNotNull()
                .single { it.contentDescription?.toString() == label }
            assertTrue(action.isShown && action.isClickable && action.isEnabled && action.performClick())
        }
        awaitActivity(scenario, "the live Crop surface decoded the requested page") { a ->
            a.findViewById<View>(R.id.cropOverlay).isShown &&
                a.findViewById<View>(R.id.btnApplyCrop).isEnabled &&
                a.findViewById<CropView>(R.id.cropView).getCropRect().width() > 0f
        }
    }

    private fun apply(scenario: ActivityScenario<PageViewerActivity>, rect: RectF) {
        scenario.onActivity { a ->
            a.findViewById<CropView>(R.id.cropView).setCropRect(rect)
            val apply = a.findViewById<View>(R.id.btnApplyCrop)
            assertTrue(apply.isShown && apply.isEnabled && apply.performClick())
        }
    }

    private fun awaitActivity(
        scenario: ActivityScenario<PageViewerActivity>,
        reason: String,
        condition: (PageViewerActivity) -> Boolean
    ) = awaitUntil(reason) {
        var ready = false
        scenario.onActivity { ready = condition(it) }
        ready
    }

    private fun awaitUntil(reason: String, timeoutSeconds: Long = 10, condition: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds)
        while (System.nanoTime() < end) {
            // Applying a saved crop resumes Main between two IO hops. A blocking
            // latch wait here would prevent that resume under Robolectric's paused looper.
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            Thread.sleep(15)
        }
        fail(reason)
    }

    private fun assertOriginals(files: List<File>, originals: List<ByteArray>) {
        files.forEachIndexed { index, file -> assertArrayEquals(originals[index], file.readBytes()) }
    }
}
