package com.scanwhirl.app.ui

import android.app.Application
import android.content.Intent
import android.os.Looper
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.store.DocFixtures
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.util.ResetDialogShadowsRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * V035/V037/V040 (S1): with nothing read, no text action may look usable: the action block
 * is hidden, Try again is the one filled primary and the banner is the one empty/error state.
 * The pane hint no longer repeats the banner's "Tap Try again" instruction.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi")
class OcrEmptyStateTest {

    @get:Rule val resetDialogShadows = ResetDialogShadowsRule()
    private lateinit var app: Application
    private lateinit var repo: ScanRepository

    @Before fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        repo = ScanRepository(app)
    }

    private fun launch(id: String, block: (OcrEditorActivity) -> Unit) {
        val intent = Intent(app, OcrEditorActivity::class.java)
            .putExtra(OcrEditorActivity.EXTRA_DOC_ID, id)
            .putExtra(OcrEditorActivity.EXTRA_TITLE, "Invoice 0231")
        Robolectric.buildActivity(OcrEditorActivity::class.java, intent).setup().use { controller ->
            shadowOf(Looper.getMainLooper()).idle()
            block(controller.get())
        }
    }

    @Test
    fun `nothing read hides the text actions and leaves one precise empty state`() {
        val id = DocFixtures.saved(repo, app, pages = 3, name = "Invoice 0231")
        launch(id) { a ->
            assertTrue("the honest status banner is shown",
                a.findViewById<View>(R.id.ocrStatus).isShown)
            assertTrue("the banner carries the one recovery action",
                a.findViewById<View>(R.id.btnOcrRetry).isShown)
            assertFalse("no text action is offered when nothing was read",
                a.findViewById<View>(R.id.ocrActions).isShown)
            for (rid in listOf(R.id.btnCopyAll, R.id.btnTidyText, R.id.btnCopy,
                R.id.btnShare, R.id.btnSave, R.id.btnToWord)) {
                val view = a.findViewById<View>(rid) ?: continue
                assertFalse("${a.resources.getResourceEntryName(rid)} is disabled or hidden",
                    view.isShown && view.isEnabled)
            }
            val hint = a.findViewById<EditText>(R.id.editText).hint.toString()
            assertTrue("the pane hint does not repeat the banner",
                !hint.contains("Try again") && !hint.contains("फिर कोशिश"))
            assertTrue("the empty hint names the Edit control", hint.contains("Tap Edit,"))
        }
    }

    @Test
    fun `read text enables the actions and one filled primary Save`() {
        val id = DocFixtures.saved(repo, app, pages = 2, name = "Invoice 0231")
        DocFixtures.withOcr(repo, id)
        launch(id) { a ->
            assertTrue("the action block is back", a.findViewById<View>(R.id.ocrActions).isShown)
            for (rid in listOf(R.id.btnTidyText, R.id.btnCopy, R.id.btnShare,
                R.id.btnSave, R.id.btnToWord)) {
                assertTrue("${a.resources.getResourceEntryName(rid)} is enabled",
                    a.findViewById<View>(rid).isEnabled)
            }
            assertFalse("Try again disappears once every page is read",
                a.findViewById<View>(R.id.btnOcrRetry).isShown)
            assertEquals("Edit keeps its explicit mode label", "Edit",
                a.findViewById<TextView>(R.id.btnEditText).text.toString())
        }
    }

    @Test
    fun `page chips wrap instead of clipping and stay compact at large type`() {
        val id = DocFixtures.saved(repo, app, pages = 3, name = "Invoice 0231")
        launch(id) { a ->
            val group = a.findViewById<com.google.android.material.chip.ChipGroup>(R.id.pageTabs)
            assertTrue("every page has a tab", group.childCount == 3)
            val root = a.findViewById<android.view.ViewGroup>(android.R.id.content).getChildAt(0)
            val dm = a.resources.displayMetrics
            root.measure(View.MeasureSpec.makeMeasureSpec(dm.widthPixels, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(dm.heightPixels, View.MeasureSpec.EXACTLY))
            root.layout(0, 0, dm.widthPixels, dm.heightPixels)
            for (i in 0 until group.childCount) {
                val chip = group.getChildAt(i) as TextView
                assertTrue("chip $i stays inside the screen",
                    chip.right <= group.width + 1 && chip.left >= 0)
                assertTrue("chip $i is a full 48dp target", chip.height >= 48 * dm.density)
            }
            assertEquals("full labels at 1.0", "Page 1 · not read",
                (group.getChildAt(0) as TextView).text.toString())
        }
    }

    @Test
    fun `the selected page tab uses the segment accent treatment`() {
        val id = DocFixtures.saved(repo, app, pages = 3, name = "Invoice 0231")
        launch(id) { a ->
            val group = a.findViewById<com.google.android.material.chip.ChipGroup>(R.id.pageTabs)
            val selected = group.getChildAt(0) as com.google.android.material.chip.Chip
            val other = group.getChildAt(1) as com.google.android.material.chip.Chip
            val checked = intArrayOf(android.R.attr.state_checked)
            val idle = intArrayOf()
            assertEquals("the selected tab has a pale-cyan fill",
                com.scanwhirl.app.ui.kit.SwStyle.color(a, R.color.sw_cyan_soft),
                selected.chipBackgroundColor!!.getColorForState(checked, 0))
            assertEquals("the selected tab uses accent text",
                com.scanwhirl.app.ui.kit.SwStyle.color(a, R.color.cyan_primary),
                selected.textColors.getColorForState(checked, 0))
            assertEquals("the selected tab has the accent outline",
                com.scanwhirl.app.ui.kit.SwStyle.color(a, R.color.cyan_primary),
                selected.chipStrokeColor!!.getColorForState(checked, 0))
            assertEquals("an unselected tab keeps the hairline outline",
                com.scanwhirl.app.ui.kit.SwStyle.color(a, R.color.sw_cyan_hair),
                other.chipStrokeColor!!.getColorForState(idle, 0))
            assertTrue("the two states are visibly different",
                selected.chipBackgroundColor!!.getColorForState(checked, 0) !=
                    other.chipBackgroundColor!!.getColorForState(idle, 0))
        }
    }

    @Test @Config(qualifiers = "w320dp-h640dp-xhdpi")
    fun `at the 130 percent cap compact page tabs stay on one row`() {
        RuntimeEnvironment.setFontScale(2f)
        try {
            val id = DocFixtures.saved(repo, app, pages = 3, name = "Invoice 0231")
            launch(id) { a ->
                assertEquals(
                    "the phone's 200 % is capped",
                    com.scanwhirl.app.util.FontScaleCap.MAX_FONT_SCALE,
                    a.resources.configuration.fontScale,
                    0.001f
                )
                val group = a.findViewById<com.google.android.material.chip.ChipGroup>(R.id.pageTabs)
                val root = a.findViewById<android.view.ViewGroup>(android.R.id.content).getChildAt(0)
                val dm = a.resources.displayMetrics
                root.measure(View.MeasureSpec.makeMeasureSpec(dm.widthPixels, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(dm.heightPixels, View.MeasureSpec.EXACTLY))
                root.layout(0, 0, dm.widthPixels, dm.heightPixels)
                val first = group.getChildAt(0) as TextView
                val full = a.getString(R.string.ocr_page_label_unread, 1)
                assertEquals("compact tab keeps the not-read marker", "1 !", first.text.toString())
                assertEquals("the full label is announced", full,
                    first.contentDescription.toString())
                assertTrue("all three tabs share one row",
                    (group.getChildAt(2) as TextView).top == first.top)
                assertTrue("the last tab is fully inside the screen",
                    (group.getChildAt(2) as TextView).right <= dm.widthPixels)
            }
        } finally {
            RuntimeEnvironment.setFontScale(1f)
        }
    }

    @Test @Config(qualifiers = "w411dp-h845dp-xhdpi")
    fun `modern three page rail keeps whole direct page targets in both locales`() {
        val language = com.scanwhirl.app.util.AppLanguage
        val old = language.currentTag(app)
        try {
            for (tag in listOf(language.ENGLISH, language.HINDI)) {
                language.apply(app, tag)
                val id = DocFixtures.saved(repo, app, pages = 3, name = "Fictional OCR fixture")
                launch(id) { a ->
                    assertEquals(tag == language.HINDI, language.showingHindi(a))
                    assertEquals(1f, a.resources.configuration.fontScale, 0.001f)
                    val root = a.findViewById<android.view.ViewGroup>(android.R.id.content).getChildAt(0)
                    val dm = a.resources.displayMetrics
                    repeat(2) {
                        root.measure(View.MeasureSpec.makeMeasureSpec(dm.widthPixels, View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(dm.heightPixels, View.MeasureSpec.EXACTLY))
                        root.layout(0, 0, dm.widthPixels, dm.heightPixels)
                    }
                    val rail = a.findViewById<android.widget.HorizontalScrollView>(R.id.pageTabsScroll)
                    val group = a.findViewById<com.google.android.material.chip.ChipGroup>(R.id.pageTabs)
                    val chips = (0 until group.childCount).map {
                        group.getChildAt(it) as com.google.android.material.chip.Chip
                    }
                    assertEquals(3, chips.size)
                    val target = (48 * dm.density).toInt()
                    for ((index, chip) in chips.withIndex()) {
                        assertEquals(chips.first().top, chip.top)
                        assertTrue(chip.width >= target && chip.height >= target)
                        assertTrue(chip.left >= rail.scrollX && chip.right <= rail.scrollX + rail.width)
                        val full = a.getString(R.string.ocr_page_label_unread, index + 1)
                        assertEquals(full, chip.contentDescription.toString())
                        assertTrue(chip.text.toString() in listOf(full, "${index + 1} !"))
                    }
                    assertTrue(chips.first().isChecked)
                    assertTrue(chips.last().performClick())
                    assertTrue(chips.last().isChecked)
                    assertFalse(chips.first().isChecked)
                    val indicator = a.findViewById<TextView>(R.id.ocrPageIndicator)
                    assertEquals(a.getString(R.string.ocr_w5_page_of, 3, 3), indicator.text.toString())
                    assertTrue(a.findViewById<View>(R.id.ocrModePage).performClick())
                    assertTrue(chips.last().isChecked)
                    assertEquals(a.getString(R.string.ocr_w5_page_of, 3, 3), indicator.text.toString())
                }
            }
        } finally {
            language.apply(app, old)
        }
    }

}
