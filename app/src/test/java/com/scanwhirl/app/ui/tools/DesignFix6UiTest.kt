package com.scanwhirl.app.ui.tools

import android.app.Application
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.store.DocFixtures
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.ui.kit.SwStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Design-fix 6 (GPT-DESIGN-REVIEW rows ET1, ET2, the Merge setup receipt and the selected
 * chip check marks).
 *
 * ET1: a tool with no input must not print a bare "Options" heading or the "This tool has no
 * options." placeholder; a truthful outcome fact stays as supporting text.
 * ET2: the combined Pages Continue follows the selected source and the real range.
 * Merge: the prospective original-kept note, never the completion receipt, before a run.
 * Chips: the tick uses the same selected ink as the label.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi")
class DesignFix6UiTest {

    private val app: Application get() = ApplicationProvider.getApplicationContext()
    private val repo get() = ScanRepository(app)

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun waitUntil(timeoutMs: Long = 8_000, condition: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            idle()
            if (condition()) return true
            Thread.sleep(25)
        }
        idle()
        return condition()
    }

    private fun walk(view: View, visit: (View) -> Unit) {
        visit(view)
        if (view is ViewGroup) for (i in 0 until view.childCount) walk(view.getChildAt(i), visit)
    }

    private fun sectionLabels(activity: android.app.Activity): List<String> {
        val out = mutableListOf<String>()
        walk(activity.findViewById(android.R.id.content)) { view ->
            if (view is TextView && view.id == R.id.toolSetupSection) out += view.text.toString()
        }
        return out
    }

    private fun allText(activity: android.app.Activity): List<String> {
        val out = mutableListOf<String>()
        walk(activity.findViewById(android.R.id.content)) { view ->
            if (view is TextView) out += view.text?.toString().orEmpty()
        }
        return out
    }

    private fun sourceRows(activity: android.app.Activity): List<View> {
        val host = activity.findViewById<LinearLayout>(R.id.toolSetupSource) ?: return emptyList()
        return (0 until host.childCount).map { host.getChildAt(it) }
            .filter { it.id == R.id.toolSetupDocRow }
    }

    // ---- ET1: no Options heading and no placeholder without inputs ----------

    @Test(timeout = 60_000)
    fun `zip has no Options heading and no no-options placeholder`() {
        DocFixtures.saved(repo, app, pages = 1, name = "ZIP source")
        ActivityScenario.launch<ToolSetupActivity>(ToolSetupActivity.intent(app, "zip")).use { scenario ->
            scenario.onActivity { activity ->
                assertTrue("the document is listed", waitUntil { sourceRows(activity).isNotEmpty() })
                idle()
                assertEquals(
                    "only the source heading remains",
                    listOf(app.getString(R.string.tools_pick_choose_doc)),
                    sectionLabels(activity)
                )
                val options = requireNotNull(activity.findViewById<View>(R.id.toolSetupOptions))
                assertEquals("ZIP has no options", 0, (options as ViewGroup).childCount)
                assertFalse(
                    "the scaffold's own placeholder is gone",
                    allText(activity).any { it == app.getString(R.string.tools_setup_nothing) }
                )
            }
        }
    }

    @Test(timeout = 60_000)
    fun `long image keeps its outcome fact without an Options heading`() {
        DocFixtures.saved(repo, app, pages = 2, name = "Long source")
        ActivityScenario.launch<ToolSetupActivity>(ToolSetupActivity.intent(app, "long_image")).use { scenario ->
            scenario.onActivity { activity ->
                assertTrue("the document is listed", waitUntil { sourceRows(activity).isNotEmpty() })
                assertEquals(
                    "a fact is not a choice",
                    listOf(app.getString(R.string.tools_pick_choose_doc)),
                    sectionLabels(activity)
                )
                val info = requireNotNull(activity.findViewById<TextView>(R.id.toolSetupInfo))
                assertTrue("the measured outcome fact stays", info.text.isNotBlank())
            }
        }
    }

    @Test(timeout = 60_000)
    fun `clear metadata keeps its outcome fact without an Options heading`() {
        DocFixtures.saved(repo, app, pages = 1, name = "Metadata source")
        ActivityScenario.launch<ToolSetupActivity>(ToolSetupActivity.intent(app, "remove_metadata")).use { scenario ->
            scenario.onActivity { activity ->
                assertTrue("the document is listed", waitUntil { sourceRows(activity).isNotEmpty() })
                assertEquals(
                    listOf(app.getString(R.string.tools_pick_choose_doc)),
                    sectionLabels(activity)
                )
                assertTrue(
                    "the honest outcome fact is the supporting text",
                    allText(activity).any { it == app.getString(R.string.cdf1_setup_metadata_note) }
                )
            }
        }
    }

    @Test(timeout = 60_000)
    fun `slides keep their outcome fact without an Options heading`() {
        DocFixtures.saved(repo, app, pages = 1, name = "Slides source")
        ActivityScenario.launch<ToolSetupActivity>(ToolSetupActivity.intent(app, "to_powerpoint")).use { scenario ->
            scenario.onActivity { activity ->
                assertTrue("the document is listed", waitUntil { sourceRows(activity).isNotEmpty() })
                assertEquals(
                    listOf(app.getString(R.string.tools_pick_choose_doc)),
                    sectionLabels(activity)
                )
                assertTrue(
                    "the slides outcome fact stays",
                    allText(activity).any { it == app.getString(R.string.cdf1_setup_pptx_note) }
                )
                assertFalse(
                    "no empty placeholder",
                    allText(activity).any { it == app.getString(R.string.tools_setup_nothing) }
                )
            }
        }
    }

    @Test(timeout = 60_000)
    fun `a real choice keeps its Options heading`() {
        DocFixtures.saved(repo, app, pages = 1, name = "Excel source")
        ActivityScenario.launch<ToolSetupActivity>(ToolSetupActivity.intent(app, "to_excel")).use { scenario ->
            scenario.onActivity { activity ->
                assertTrue("the document is listed", waitUntil { sourceRows(activity).isNotEmpty() })
                idle()
                assertEquals(
                    "the heading describes a real choice",
                    listOf(
                        app.getString(R.string.tools_pick_choose_doc),
                        app.getString(R.string.tools_setup_options)
                    ),
                    sectionLabels(activity)
                )
                assertNotNull(activity.findViewById<View>(R.id.toolSetupExcelTables))
                assertNotNull(activity.findViewById<View>(R.id.toolSetupExcelAll))
            }
        }
    }

    // ---- ET2: Pages follows the real source and range ----------------------

    @Test(timeout = 60_000)
    fun `empty Pages can acquire input before showing range or Continue`() {
        ActivityScenario.launch<ToolSetupActivity>(
            ToolSetupActivity.intent(app, "pages_by_range")
        ).use { scenario ->
            scenario.onActivity { activity ->
                val root = activity.findViewById<ViewGroup>(android.R.id.content)
                assertTrue("real intake actions arrive", waitUntil {
                    root.findViewWithTag<View>("tool-source-pdf")?.isShown == true
                })
                for (tag in listOf("tool-source-camera","tool-source-photos","tool-source-pdf")) {
                    val action = requireNotNull(root.findViewWithTag<View>(tag))
                    assertTrue("$tag must be actionable", action.isShown && action.isEnabled && action.isClickable)
                }
                assertFalse("no fake Continue before source", activity.findViewById<View>(R.id.toolSetupRun)?.isShown == true)
                assertFalse("no range input before a real document", activity.findViewById<View>(R.id.toolSetupRanges)?.isShown == true)
            }
            val saved = DocFixtures.saved(repo, app, pages=3, name="New intake for Pages")
            scenario.onActivity { activity ->
                activity.scanSaved(requireNotNull(repo.getDocument(saved)),null)
                assertTrue("resume the same tool with the actual input",waitUntil {
                    activity.findViewById<View>(R.id.toolSetupRanges)?.isShown == true
                })
                val run = requireNotNull(activity.findViewById<View>(R.id.toolSetupRun))
                assertFalse("newly acquired source still needs a valid range",run.isEnabled)
                assertFalse("disabled Continue cannot be tapped",run.isClickable)
                assertEquals("disabled action retains restrained emphasis",0.38f,run.alpha,0.01f)
            }
        }
    }

    @Test(timeout = 60_000)
    fun `pages with a document follows the range text exactly`() {
        DocFixtures.saved(repo, app, pages = 3, name = "Range source")
        ActivityScenario.launch<ToolSetupActivity>(
            ToolSetupActivity.intent(app, "pages_by_range")
        ).use { scenario ->
            scenario.onActivity { activity ->
                assertTrue("the document is listed", waitUntil { sourceRows(activity).isNotEmpty() })
                val run = requireNotNull(activity.findViewById<View>(R.id.toolSetupRun))
                val ranges = requireNotNull(activity.findViewById<android.widget.EditText>(R.id.toolSetupRanges))

                assertFalse("a blank range is not ready", run.isEnabled)
                ranges.setText("0")
                idle()
                assertFalse("page 0 does not exist", run.isEnabled)
                ranges.setText("3-1")
                idle()
                assertFalse("a backwards range is not ready", run.isEnabled)
                ranges.setText("2-")
                idle()
                assertTrue("one document and a real range enable Continue", run.isEnabled)
                assertTrue("the enabled Continue is clickable", run.isClickable)
                assertEquals(1f, run.alpha, 0.01f)
            }
        }
    }

    // ---- Merge: prospective copy, not a receipt ---------------------------

    @Test(timeout = 60_000)
    fun `merge setup states the prospective outcome and never a receipt`() {
        DocFixtures.saved(repo, app, pages = 1, name = "Merge source")
        ActivityScenario.launch<ToolSetupActivity>(ToolSetupActivity.intent(app, "merge")).use { scenario ->
            scenario.onActivity { activity ->
                assertTrue("the document is listed", waitUntil { sourceRows(activity).isNotEmpty() })
                val scroll = requireNotNull(activity.findViewById<View>(R.id.toolSetupScroll))
                var note: TextView? = null
                walk(scroll) { view ->
                    if (view is TextView && view.tag == ToolSetupActivity.RECEIPT_TAG) note = view
                }
                assertEquals(
                    app.getString(R.string.co_new_copy_prospective),
                    note?.text?.toString()
                )
                assertFalse(
                    "the past-tense receipt must not appear before a merge",
                    note?.text?.toString() == app.getString(R.string.co_new_copy_receipt)
                )
            }
        }
        val setupSource = File(
            "src/main/java/com/scanwhirl/app/ui/tools/ToolSetupActivity.kt"
        ).readText()
        assertTrue(
            "setup uses the prospective copy",
            setupSource.contains("R.string.co_new_copy_prospective")
        )
        assertFalse(
            "setup never resolves the completion receipt",
            setupSource.contains("R.string.co_new_copy_receipt")
        )
    }

    // ---- Selected chips: one ink for label and tick ------------------------

    @Test(timeout = 60_000)
    fun `a selected chip tints its check with the same ink as its label`() {
        DocFixtures.saved(repo, app, pages = 1, name = "Chip source")
        ActivityScenario.launch<ToolSetupActivity>(
            ToolSetupActivity.intent(app, "pdf_to_images")
        ).use { scenario ->
            scenario.onActivity { activity ->
                val png = requireNotNull(activity.findViewById<TextView>(R.id.toolSetupFormatPng))
                png.performClick()
                idle()
                assertTrue("the PNG chip is selected", png.isSelected)
                val ink = SwStyle.color(activity, R.color.cyan_primary)
                assertEquals("the label uses the selected ink", ink, png.currentTextColor)
                val tick = requireNotNull(png.compoundDrawablesRelative.getOrNull(0)) {
                    "the selected chip keeps its tick"
                }
                assertEquals(
                    "the tick uses the same selected ink",
                    PorterDuffColorFilter(ink, PorterDuff.Mode.SRC_IN),
                    tick.colorFilter
                )
                assertNotNull("the outlined selected surface stays", png.background)
            }
        }
    }

    @Test(timeout = 60_000)
    fun `an unselected chip has no tick and no selected ink`() {
        DocFixtures.saved(repo, app, pages = 1, name = "Chip source")
        ActivityScenario.launch<ToolSetupActivity>(
            ToolSetupActivity.intent(app, "pdf_to_images")
        ).use { scenario ->
            scenario.onActivity { activity ->
                val jpg = requireNotNull(activity.findViewById<TextView>(R.id.toolSetupFormatJpg))
                assertTrue("JPG is the default", jpg.isSelected)
                val png = requireNotNull(activity.findViewById<TextView>(R.id.toolSetupFormatPng))
                assertFalse(png.isSelected)
                assertEquals(null, png.compoundDrawablesRelative.getOrNull(0))
                assertEquals(
                    "an unselected label keeps the quiet ink",
                    SwStyle.color(activity, R.color.text_hologram_dim),
                    png.currentTextColor
                )
            }
        }
    }
}
