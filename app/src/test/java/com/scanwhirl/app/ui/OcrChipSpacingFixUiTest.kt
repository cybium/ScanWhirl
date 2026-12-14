package com.scanwhirl.app.ui

import android.app.Application
import android.content.Intent
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.store.DocFixtures
import com.scanwhirl.app.store.ScanRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Owner F8: the Text (OCR) screen action chips were packed together. They now keep an 8dp gap
 * between chips, 12dp between the two rows, and a 48dp touch height for every chip.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class OcrChipSpacingFixUiTest {

    private lateinit var app: Application
    private lateinit var repo: ScanRepository

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        repo = ScanRepository(app)
    }

    private fun dp(activity: OcrEditorActivity, value: Int): Int =
        (value * activity.resources.displayMetrics.density).toInt()

    private fun launch(block: (OcrEditorActivity) -> Unit) {
        val id = DocFixtures.saved(repo, app, pages = 1, name = "Invoice 0231")
        DocFixtures.withOcr(repo, id)
        val intent = Intent(app, OcrEditorActivity::class.java)
            .putExtra(OcrEditorActivity.EXTRA_DOC_ID, id)
            .putExtra(OcrEditorActivity.EXTRA_TITLE, "Invoice 0231")
        ActivityScenario.launch<OcrEditorActivity>(intent).use { scenario ->
            scenario.onActivity { activity ->
                shadowOf(Looper.getMainLooper()).idle()
                block(activity)
            }
        }
    }

    @Test
    fun `action chips keep their gaps and touch height`() {
        launch { activity ->
            val actions = activity.findViewById<ViewGroup>(R.id.ocrActions)
            val row = actions.findViewById<ViewGroup>(R.id.swStripContent)
            assertEquals("one strip with four actions", 4, row.childCount)
            for (i in 0 until row.childCount) {
                val chip = row.getChildAt(i)
                assertTrue("chip $i has a 48dp target", chip.minimumHeight >= dp(activity, 48))
                val end = (chip.layoutParams as ViewGroup.MarginLayoutParams).marginEnd
                assertEquals("8dp between adjacent chips", if (i == row.childCount - 1) 0 else dp(activity, 8), end)
            }
        }
    }

    @Test
    fun `the action chips share one scroll row in reading order`() {
        launch { activity ->
            val actions = activity.findViewById<ViewGroup>(R.id.ocrActions)
            assertEquals("the actions host has just the strip", 1, actions.childCount)
            val scroll = actions.findViewById<android.widget.HorizontalScrollView>(R.id.swStripScroll)
            val row = scroll.findViewById<ViewGroup>(R.id.swStripContent)
            assertEquals(listOf(R.id.btnCopy, R.id.btnShare, R.id.btnTidyText, R.id.btnToWord),
                (0 until row.childCount).map { row.getChildAt(it).id })
        }
    }
}
