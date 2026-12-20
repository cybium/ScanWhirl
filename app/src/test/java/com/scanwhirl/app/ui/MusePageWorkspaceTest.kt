package com.scanwhirl.app.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.Looper
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.util.ImportFixtures
import com.scanwhirl.app.util.PageReplace
import com.scanwhirl.app.util.ResetDialogShadowsRule
import org.junit.Assert.*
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
@Config(sdk = [35], qualifiers = "w320dp-h568dp-xhdpi")
class MusePageWorkspaceTest {
    @get:Rule val dialogs = ResetDialogShadowsRule()
    private val app: Application = ApplicationProvider.getApplicationContext()

    @Test(timeout = 30_000)
    fun paperDoesNotShareBoundsWithTheHeaderOrDock() {
        val dir = kotlin.io.path.createTempDirectory("scanwhirl-page-workspace-").toFile()
        try {
            dir.resolve("page_001.jpg").writeBytes(ImportFixtures.image(width = 140, height = 190))
            ActivityScenario.launch<PageViewerActivity>(
                PageViewerActivity.stagingIntent(app, dir.path, 0)
            ).use { scenario ->
                scenario.onActivity { a ->
                    val root = a.findViewById<View>(R.id.pageEditorWorkspace)
                    val density = a.resources.displayMetrics.density
                    val w = (320 * density).toInt()
                    val h = (568 * density).toInt()
                    root.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
                    root.layout(0, 0, w, h)
                    val header = root.findViewById<View>(R.id.pageEditorHeader)
                    val pager = root.findViewById<View>(R.id.pager)
                    val dock = root.findViewById<View>(R.id.pageDock)
                    assertTrue(header.bottom <= pager.top && pager.bottom <= dock.top)
                    assertTrue("the paper still has a meaningful height", pager.height >= 160 * density)
                    assertTrue(header.findViewById<View>(R.id.btnClose).height >= 48 * density)
                    assertFalse("one page is a count, not a dead button",
                        header.findViewById<View>(R.id.pageIndicator).isClickable)
                }
            }
        } finally { dir.deleteRecursively() }
    }

    @Test(timeout = 30_000)
    fun aPageJumpImmediatelyEditsOnlyTheChosenPageAndSurvivesRecreation() {
        val dir = kotlin.io.path.createTempDirectory("scanwhirl-page-navigation-").toFile()
        try {
            val files = (1..3).map { index ->
                dir.resolve("page_00$index.jpg").apply {
                    writeBytes(ImportFixtures.image(width = 120 + index, height = 188))
                }
            }
            val originals = files.map { it.readBytes() }
            ActivityScenario.launch<PageViewerActivity>(
                PageViewerActivity.stagingIntent(app, dir.path, 0)
            ).use { scenario ->
                scenario.onActivity { a ->
                    val position = a.findViewById<TextView>(R.id.pageIndicator)
                    assertEquals("1 / 3", position.text.toString())
                    assertTrue(position.performClick())
                    val dialog = requireNotNull(ShadowDialog.getLatestDialog())
                    val input = dialog.findViewById<EditText>(R.id.swSheetInput)
                    val go = dialog.findViewById<View>(R.id.swSheetPrimary)
                    input.setText("4")
                    assertTrue(go.performClick())
                    assertTrue(dialog.isShowing)
                    assertNotNull(input.error)
                    assertEquals("1 / 3", position.text.toString())
                    input.setText("3")
                    assertTrue(go.performClick())
                    assertEquals("3 / 3", position.text.toString())
                    // Before the RecyclerView gets its next layout, edit the explicitly chosen page.
                    assertTrue(a.findViewById<View>(R.id.btnRotateRight).performClick())
                }
                assertTrue("only page three is rotated", until {
                    PageReplace.bounds(files[2]) == 188 to 123
                })
                assertArrayEquals(originals[0], files[0].readBytes())
                assertArrayEquals(originals[1], files[1].readBytes())
                scenario.recreate()
                scenario.onActivity { a ->
                    assertEquals("3 / 3", a.findViewById<TextView>(R.id.pageIndicator).text.toString())
                }
            }
        } finally { dir.deleteRecursively() }
    }

    @Test(timeout = 30_000)
    fun unreadableCropCannotApplyAndCancelDoesNotChangeThePage() {
        val dir = kotlin.io.path.createTempDirectory("scanwhirl-crop-unreadable-").toFile()
        try {
            val bytes = "intentionally not an image".toByteArray()
            val page = dir.resolve("page_001.jpg").apply { writeBytes(bytes) }
            ActivityScenario.launch<PageViewerActivity>(
                PageViewerActivity.stagingCropIntent(app, dir.path, 0)
            ).use { scenario ->
                var explained = false
                assertTrue(until {
                    scenario.onActivity { a ->
                        val status = a.findViewById<TextView>(R.id.museCropStatus)
                        explained = status.isShown &&
                            status.text == a.getString(R.string.muse_crop_unreadable)
                    }
                    explained
                })
                scenario.onActivity { a ->
                    assertFalse(a.findViewById<View>(R.id.btnApplyCrop).isEnabled)
                    assertFalse(a.findViewById<View>(R.id.pageEditorWorkspace).isShown)
                    assertTrue(a.findViewById<View>(R.id.btnCancelCrop).performClick())
                    assertTrue(a.findViewById<View>(R.id.pageEditorWorkspace).isShown)
                }
                assertArrayEquals(bytes, page.readBytes())
            }
        } finally { dir.deleteRecursively() }
    }

    @Test fun repeatedNamedZoomActionsNeverToggleToTheOppositeState() {
        val view = ZoomableImageView(app)
        view.layout(0, 0, 200, 200)
        view.setImageBitmap(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888))
        fun scale(): Float = FloatArray(9).also { view.imageMatrix.getValues(it) }[Matrix.MSCALE_X]
        val fitted = scale()
        assertTrue(view.fitPage())
        assertEquals(fitted, scale(), 0.001f)
        assertTrue(view.magnifyPage())
        val magnified = scale()
        assertTrue(magnified > fitted)
        assertTrue(view.magnifyPage())
        assertEquals(magnified, scale(), 0.001f)
        assertTrue(view.fitPage())
        assertEquals(fitted, scale(), 0.001f)
    }

    private fun until(condition: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + 12_000
        do {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return true
            Thread.sleep(20)
        } while (System.currentTimeMillis() < deadline)
        return false
    }
}
