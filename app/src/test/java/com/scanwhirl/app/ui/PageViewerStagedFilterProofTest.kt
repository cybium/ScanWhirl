package com.scanwhirl.app.ui

import android.app.Application
import android.app.Dialog
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.os.Looper
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.util.Prefs
import com.scanwhirl.app.util.ResetDialogShadowsRule
import com.scanwhirl.app.util.ScanFilter
import com.scanwhirl.app.util.SecureView
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
class PageViewerStagedFilterProofTest {
    @get:Rule val dialogs = ResetDialogShadowsRule()
    private val app: Application = ApplicationProvider.getApplicationContext()

    @Test(timeout = 30_000)
    fun looksOnlyChangeThePreviewUntilExplicitApplyOnPageTwo() = withStage { dir, pages ->
        val sources = pages.map(File::readBytes)
        val metadata = dir.resolve("filters.txt")
        ActivityScenario.launch<PageViewerActivity>(
            PageViewerActivity.stagingIntent(app, dir.path, 1)
        ).use { scenario ->
            scenario.onActivity { a ->
                assertEquals("2 / 3", a.findViewById<TextView>(R.id.pageIndicator).text.toString())
                assertTrue(a.findViewById<View>(R.id.btnFilter).performClick())
            }
            val first = sheet()
            assertEquals(app.getString(R.string.muse_filter_proof_title, 2),
                first.findViewById<TextView>(R.id.swSheetTitle).text.toString())
            eventually("actual second-page raster") {
                raster(first)?.let { it.width == 181 && chroma(center(it)) > 50 } == true
            }
            val original = center(requireNotNull(raster(first)))
            assertTrue(preset(first, ScanFilter.GREY).performClick())
            eventually("Grey comparison raster") {
                raster(first)?.let { it.width == 181 && chroma(center(it)) <= 2 } == true &&
                    primary(first).isEnabled
            }
            assertFalse("preview selection must not create metadata", metadata.exists())
            assertTrue(first.findViewById<View>(R.id.museFilterProofCompare).performClick())
            assertEquals(original, center(requireNotNull(raster(first))))
            assertFalse("cannot apply Grey while looking at Original", primary(first).isEnabled)
            assertTrue(first.findViewById<View>(R.id.swSheetSecondary).performClick())
            assertFalse(first.isShowing)
            assertFalse(metadata.exists())

            scenario.onActivity { a ->
                assertTrue(a.findViewById<View>(R.id.btnFilter).performClick())
            }
            val second = sheet()
            assertTrue(preset(second, ScanFilter.GREY).performClick())
            eventually("explicit Apply available") { primary(second).isEnabled }
            assertTrue(primary(second).performClick())
            assertFalse(second.isShowing)
            assertEquals(listOf("page_001.jpg=original", "page_002.jpg=grey", "page_003.jpg=original"),
                metadata.readLines())
            scenario.onActivity { a ->
                assertEquals("2 / 3", a.findViewById<TextView>(R.id.pageIndicator).text.toString())
            }
        }
        pages.forEachIndexed { i, page -> assertArrayEquals(sources[i], page.readBytes()) }
    }

    @Test(timeout = 30_000)
    fun staleSourceIsNotAppliedAndScreenshotOptInCoversBothWindows() = withStage { dir, pages ->
        val previous = Prefs.blockDocScreenshots(app)
        Prefs.setBlockDocScreenshots(app, true)
        try {
            ActivityScenario.launch<PageViewerActivity>(
                PageViewerActivity.stagingIntent(app, dir.path, 1)
            ).use { scenario ->
                scenario.onActivity { a ->
                    assertTrue(SecureView.isSecure(a.window))
                    assertTrue(a.findViewById<View>(R.id.btnFilter).performClick())
                }
                val dialog = sheet()
                assertTrue(SecureView.isSecure(dialog.window))
                assertTrue(preset(dialog, ScanFilter.GREY).performClick())
                eventually("complete preview before fixture revision") { primary(dialog).isEnabled }
                val oldTime = pages[1].lastModified()
                assertTrue(pages[1].setLastModified(oldTime + 10_000))
                assertTrue("fixture must have a different observable revision",
                    oldTime != pages[1].lastModified())
                assertTrue(primary(dialog).performClick())
                assertFalse(dialog.isShowing)
                assertFalse(dir.resolve("filters.txt").exists())
            }
        } finally {
            Prefs.setBlockDocScreenshots(app, previous)
        }
    }

    @Test(timeout = 30_000)
    fun anotherPagesUpdatedMetadataIsNotOverwrittenByAStalePreview() = withStage { dir, _ ->
        ActivityScenario.launch<PageViewerActivity>(
            PageViewerActivity.stagingIntent(app, dir.path, 1)
        ).use { scenario ->
            scenario.onActivity { a ->
                assertTrue(a.findViewById<View>(R.id.btnFilter).performClick())
            }
            val dialog = sheet()
            assertTrue(preset(dialog, ScanFilter.GREY).performClick())
            eventually("valid selection before another page metadata changes") { primary(dialog).isEnabled }
            val metadata = dir.resolve("filters.txt")
            val newer = "page_001.jpg=colour"
            metadata.writeText(newer)
            assertTrue(primary(dialog).performClick())
            assertFalse(dialog.isShowing)
            assertEquals(newer, metadata.readText())
        }
    }

    @Test(timeout = 30_000)
    fun applyingToTheNextPageRetainsThePresetOfAPageStillAvailableForUndo() = withStage { dir, pages ->
        val metadata = dir.resolve("filters.txt")
        metadata.writeText("page_001.jpg=colour")
        ActivityScenario.launch<PageViewerActivity>(
            PageViewerActivity.stagingIntent(app, dir.path, 0)
        ).use { scenario ->
            scenario.onActivity { a ->
                assertTrue(a.findViewById<View>(R.id.btnDelete).performClick())
            }
            var twoPages = false
            eventually("first page hidden but available for Undo") {
                scenario.onActivity { a ->
                    twoPages = a.findViewById<TextView>(R.id.pageIndicator).text.toString() == "1 / 2"
                }
                twoPages && !pages.first().exists() && dir.listFiles().orEmpty().any {
                    it.name.startsWith("page_001.jpg.")
                }
            }
            scenario.onActivity { a ->
                assertTrue(a.findViewById<View>(R.id.btnFilter).performClick())
            }
            val dialog = sheet()
            assertTrue(preset(dialog, ScanFilter.GREY).performClick())
            eventually("only the remaining first page is being inspected") {
                primary(dialog).isEnabled && raster(dialog)?.width == 181
            }
            assertTrue(primary(dialog).performClick())
            val lines = metadata.readLines().toSet()
            assertTrue("the Undo page keeps its prior look", "page_001.jpg=colour" in lines)
            assertTrue("the filtered page keeps its own identity", "page_002.jpg=grey" in lines)
            assertTrue("the untouched neighbour is unchanged", "page_003.jpg=original" in lines)
        }
    }

    private fun sheet(): Dialog = requireNotNull(ShadowDialog.getLatestDialog()).also {
        assertTrue(it.isShowing)
        requireNotNull(it.findViewById<View>(R.id.museFilterProofChoices))
    }

    private fun preset(dialog: Dialog, filter: ScanFilter): View =
        requireNotNull(dialog.findViewById<View>(R.id.museFilterProofChoices).findViewWithTag<View>(filter.id))

    private fun primary(dialog: Dialog): View = requireNotNull(dialog.findViewById(R.id.swSheetPrimary))

    private fun raster(dialog: Dialog): Bitmap? =
        (dialog.findViewById<ImageView>(R.id.museFilterProofImage).drawable as? BitmapDrawable)?.bitmap

    private fun center(bitmap: Bitmap): Int = bitmap.getPixel(bitmap.width / 2, bitmap.height / 2)

    private fun chroma(color: Int): Int =
        maxOf(Color.red(color), Color.green(color), Color.blue(color)) -
            minOf(Color.red(color), Color.green(color), Color.blue(color))

    private fun eventually(label: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + 12_000_000_000L
        do {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            Thread.sleep(8)
        } while (System.nanoTime() < deadline)
        error("Timed out waiting for " + label)
    }

    private fun withStage(exercise: (File, List<File>) -> Unit) {
        val dir = Files.createTempDirectory("edit-staged-filter-proof-").toFile()
        try {
            val pages = List(3) { i ->
                val file = dir.resolve("page_00" + (i + 1) + ".jpg")
                val bitmap = Bitmap.createBitmap(180 + i, 150, Bitmap.Config.ARGB_8888)
                bitmap.eraseColor(listOf(0xff2156a5.toInt(), 0xffc65b3c.toInt(), 0xff287153.toInt())[i])
                try {
                    file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it)) }
                } finally {
                    bitmap.recycle()
                }
                file
            }
            exercise(dir, pages)
        } finally {
            dir.deleteRecursively()
        }
    }
}
