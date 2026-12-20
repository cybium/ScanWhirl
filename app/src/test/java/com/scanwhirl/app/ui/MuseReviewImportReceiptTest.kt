package com.scanwhirl.app.ui

import android.app.Application
import android.graphics.BitmapFactory
import android.net.Uri
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.tools.V2cReceiptStore
import com.scanwhirl.app.util.ImportFixtures
import com.scanwhirl.app.util.ResetDialogShadowsRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowToast
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class MuseReviewImportReceiptTest {
    @get:Rule val resetDialogShadows = ResetDialogShadowsRule()
    @get:Rule val files = TemporaryFolder()
    private val app get() = ApplicationProvider.getApplicationContext<Application>()

    @Test(timeout = 45_000)
    fun validUnreadableValidReportsOneOfThreeAndKeepsOnlyEarlierPage() {
        val dir = files.newFolder("review")
        val original = page(dir, "page_001.jpg", 120)
        val before = original.readBytes()
        val first = page(files.root, "first.jpg", 90)
        val unreadable = File(files.root, "bad.jpg").apply { writeText("not an image") }
        val last = page(files.root, "last.jpg", 110)
        val firstInputBytes = first.readBytes()
        val laterInputBytes = last.readBytes()
        val intended = listOf(first, unreadable, last).map { Uri.fromFile(it) }
        val title = app.getString(R.string.muse_review_import_partial)
        val detail = app.getString(R.string.muse_review_import_partial_detail, 1, 3)

        ActivityScenario.launch<ScanReviewActivity>(
            ScanReviewActivity.intent(app, dir.path, null, "Practice application")
        ).use { scenario ->
            scenario.onActivity { it.appendGalleryFallbackPages(intended) }
            await { V2cReceiptStore.latestIn(dir)?.name == title }
            assertEquals(detail, V2cReceiptStore.latestIn(dir)?.detail)
            assertEquals(
                app.getString(R.string.ux130_l2_gallery_partial_failure),
                ShadowToast.getTextOfLatestToast()
            )
            assertEquals(listOf("page_001.jpg", "page_002.jpg"), pagesIn(dir))
            assertTrue(before.contentEquals(original.readBytes()))
            assertTrue(firstInputBytes.contentEquals(first.readBytes()))
            assertTrue(laterInputBytes.contentEquals(last.readBytes()))
            val storedFirst = File(dir, "page_002.jpg")
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(storedFirst.path, bounds)
            assertEquals(90, bounds.outWidth)
            scenario.onActivity { assertReceiptAndFocus(it, title, detail, 1) }

            scenario.recreate()
            scenario.onActivity { assertReceiptAndFocus(it, title, detail, 1) }
            assertEquals(listOf("page_001.jpg", "page_002.jpg"), pagesIn(dir))
            assertTrue(before.contentEquals(original.readBytes()))

            // Retry only the remaining readable page. Existing focus and append behavior survives.
            val firstBytes = storedFirst.readBytes()
            scenario.onActivity { it.appendGalleryFallbackPages(listOf(Uri.fromFile(last))) }
            val success = app.getString(R.string.v2c_receipt_scan)
            val one = app.resources.getQuantityString(R.plurals.review_page_count, 1, 1)
            await { V2cReceiptStore.latestIn(dir)?.name == success }
            assertEquals(one, V2cReceiptStore.latestIn(dir)?.detail)
            assertEquals(listOf("page_001.jpg", "page_002.jpg", "page_003.jpg"), pagesIn(dir))
            assertTrue(firstBytes.contentEquals(storedFirst.readBytes()))
            assertTrue(laterInputBytes.contentEquals(last.readBytes()))
            scenario.onActivity { assertReceiptAndFocus(it, success, one, 2) }
        }
    }

    @Test(timeout = 30_000)
    fun unreadableFirstRemainsAFailureWithoutAppendingLaterPages() {
        val dir = files.newFolder("review_no_append")
        page(dir, "page_001.jpg", 120)
        val unreadable = File(files.root, "unreadable.jpg").apply { writeText("not an image") }
        val later = page(files.root, "later.jpg", 110)
        ActivityScenario.launch<ScanReviewActivity>(
            ScanReviewActivity.intent(app, dir.path, null, "Fictional form")
        ).use { scenario ->
            scenario.onActivity {
                it.appendGalleryFallbackPages(listOf(Uri.fromFile(unreadable), Uri.fromFile(later)))
            }
            val failure = app.getString(R.string.v2c_receipt_capture_failed)
            await { V2cReceiptStore.latestIn(dir)?.name == failure }
            assertEquals(listOf("page_001.jpg"), pagesIn(dir))
            scenario.onActivity { assertEquals(0, it.currentIndex) }
        }
    }

    private fun assertReceiptAndFocus(activity: ScanReviewActivity, title: String, detail: String, page: Int) {
        val bubble = activity.findViewById<TextView>(R.id.v2cReceipt)
        val expected = "$title · $detail"
        assertEquals(expected, bubble.text.toString())
        assertEquals(activity.getString(R.string.v2c_receipt_label, expected), bubble.contentDescription)
        assertEquals(page, activity.currentIndex)
    }

    private fun page(dir: File, name: String, width: Int): File =
        File(dir, name).apply { writeBytes(ImportFixtures.image(width = width)) }

    private fun pagesIn(dir: File): List<String> =
        dir.listFiles { file -> file.name.endsWith(".jpg") }.orEmpty().map { it.name }.sorted()

    private fun await(condition: () -> Boolean) {
        val main = shadowOf(app.mainLooper)
        val end = System.nanoTime() + 10_000_000_000L
        while (System.nanoTime() < end) {
            main.idle()
            if (condition()) return
            Thread.sleep(20)
        }
        main.idle()
        assertTrue("Timed out waiting for the staged import receipt", condition())
    }
}
