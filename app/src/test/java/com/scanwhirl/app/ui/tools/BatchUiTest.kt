package com.scanwhirl.app.ui.tools
import com.scanwhirl.app.util.ResetDialogShadowsRule
import org.junit.Rule

import android.app.Application
import android.os.Looper
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.store.DocFixtures
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.ui.kit.ToolRegistry
import com.scanwhirl.app.ui.kit.ToolStatus
import com.scanwhirl.app.ui.shell.ShellActivity
import com.scanwhirl.app.util.LegacyAccessPrefs
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

/**
 * v2 UI: 03_tools_hub — Batch tools: registry entry, the L1 launcher signature, the multi-select
 * chooser, the action/progress/summary sheets, and Free landing on the Pro screen.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class BatchUiTest {


    @get:Rule val resetDialogShadows = ResetDialogShadowsRule()
    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private val repo get() = ScanRepository(app)

    @Before
    fun setUp() {
        LegacyAccessPrefs.setTestOverride(app, true)
        DocFixtures.saved(repo, app, pages = 1, name = "One")
        DocFixtures.saved(repo, app, pages = 1, name = "Two")
    }

    @After
    fun tearDown() {
        LegacyAccessPrefs.setTestOverride(app, null)
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun waitUntil(timeoutMs: Long = 10_000, condition: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            idle()
            if (condition()) return true
            Thread.sleep(25)
        }
        idle()
        return condition()
    }

    @Test
    fun `the batch registry entry is ready without payment`() {
        val tool = requireNotNull(ToolRegistry.byId("batch_tools"))
        assertEquals(ToolStatus.READY, tool.status)
        assertTrue(!tool.pro)
    }

    @Test
    fun `the primary button carries its label for the screen and TalkBack`() {
        ActivityScenario.launch<BatchActivity>(BatchActivity.intent(app, emptyList())).use { scenario ->
            scenario.onActivity { activity ->
                idle()
                val go = activity.findViewById<TextView>(R.id.batchContinue)
                assertNotNull("the primary button exists", go)
                assertEquals(
                    "the blank cyan pill must show its label",
                    activity.getString(R.string.tools_batch_continue),
                    go.text.toString()
                )
                val node = go.createAccessibilityNodeInfo()
                assertEquals("the primary is a Button", "android.widget.Button", node.className)
                assertEquals(
                    "TalkBack must hear the same label",
                    activity.getString(R.string.tools_batch_continue),
                    (node.contentDescription ?: node.text)?.toString()
                )
            }
        }
    }

    @Test
    fun `batch opens for a legacy free install`() {
        LegacyAccessPrefs.setTestOverride(app, false)
        val controller = Robolectric.buildActivity(
            BatchActivity::class.java,
            BatchActivity.intent(app, emptyList())
        ).setup()
        val activity = controller.get()
        idle()

        assertTrue(!activity.isFinishing)
        assertNotNull(activity.findViewById<View>(R.id.batchList))
        controller.pause().stop().destroy()
    }

    @Test
    fun `the chooser selects all documents`() {
        ActivityScenario.launch<BatchActivity>(BatchActivity.intent(app, emptyList())).use { scenario ->
            scenario.onActivity { activity ->
                idle()
                val list = activity.findViewById<LinearLayout>(R.id.batchList)
                assertEquals(2, list.childCount)
                activity.findViewById<View>(R.id.batchSelectAll).performClick()
                idle()
                assertEquals(
                    activity.getString(R.string.tools_batch_count, 2, 2),
                    activity.findViewById<TextView>(R.id.batchCount).text.toString()
                )
            }
        }
    }

    private fun assertFilteredSelection(language: String, fontScale: Float) {
        org.robolectric.RuntimeEnvironment.setFontScale(fontScale)
        try {
            val matchingIds = listOf("Visible Alpha", "Visible Beta").map { name ->
                DocFixtures.saved(repo, app, pages = 1, name = name)
            }.toSet()
            repeat(5) { DocFixtures.saved(repo, app, pages = 1, name = "Unmatched " + it) }
            val original = repo.listDocuments().single { it.name == "One" }.id
            ActivityScenario.launch<BatchActivity>(BatchActivity.intent(app, emptyList())).use { scenario ->
                scenario.onActivity { activity ->
                    val body = activity.findViewById<LinearLayout>(R.id.batchList)
                    val counter = activity.findViewById<TextView>(R.id.batchCount)
                    val all = activity.findViewById<TextView>(R.id.batchSelectAll)
                    val go = activity.findViewById<View>(R.id.batchContinue)
                    assertTrue("library and search finish loading", waitUntil {
                        body.childCount == 9 && activity.findViewById<EditText>(R.id.batchSearch) != null
                    })
                    val config = activity.resources.configuration
                    assertEquals(language, config.locales[0].language)
                    assertEquals(fontScale, config.fontScale, 0.001f)
                    val density = activity.resources.displayMetrics.density
                    fun layout() {
                        val decor = activity.window.decorView
                        decor.measure(View.MeasureSpec.makeMeasureSpec((412 * density).toInt(), View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec((880 * density).toInt(), View.MeasureSpec.EXACTLY))
                        decor.layout(0, 0, decor.measuredWidth, decor.measuredHeight)
                    }
                    fun row(id: String) = (0 until body.childCount).map(body::getChildAt).single { it.tag == id }
                    fun state(view: View, checked: Boolean) {
                        val node = view.createAccessibilityNodeInfo()
                        assertTrue(node.isCheckable && node.isClickable)
                        assertEquals("android.widget.CheckBox", node.className.toString())
                        assertEquals(checked, node.isChecked)
                        assertTrue(!node.contentDescription.isNullOrBlank())
                    }
                    fun command(res: Int, enabled: Boolean = true) {
                        layout()
                        assertEquals(activity.getString(res), all.text.toString())
                        assertEquals(enabled, all.isEnabled)
                        assertEquals(enabled, all.isClickable)
                        assertTrue(all.width >= 48 * density && all.height >= 48 * density)
                        val text = requireNotNull(all.layout)
                        assertEquals(all.text.length, text.getLineEnd(text.lineCount - 1))
                        assertTrue(text.height <= all.height - all.totalPaddingTop - all.totalPaddingBottom)
                        for (line in 0 until text.lineCount) assertEquals(0, text.getEllipsisCount(line))
                    }
                    fun count(n: Int) {
                        assertEquals(activity.getString(R.string.tools_batch_count, n, 9), counter.text.toString())
                        assertEquals(n > 0, go.isEnabled)
                    }
                    command(R.string.tools_batch_select_all)
                    count(0)
                    val hidden = row(original)
                    state(hidden, false)
                    assertTrue(hidden.performClick())
                    assertSame("one bound row retains identity across its check toggle", hidden, row(original))
                    state(hidden, true)
                    count(1)
                    val search = activity.findViewById<EditText>(R.id.batchSearch)
                    search.setText("Visible")
                    command(R.string.tools_batch_select_shown)
                    val matching = (0 until body.childCount).map(body::getChildAt)
                    assertEquals(matchingIds, matching.map { it.tag }.toSet())
                    assertTrue(matching[0].bottom <= matching[1].top)
                    matching.forEach { state(it, false) }
                    assertTrue(all.performClick())
                    command(R.string.tools_batch_clear_shown)
                    matching.forEach {
                        assertSame(it, row(it.tag as String))
                        state(it, true)
                    }
                    count(3)
                    search.setText("no-match-synthetic")
                    command(R.string.tools_batch_select_shown, enabled = false)
                    assertEquals("filter miss is not an empty Library", 1, body.childCount)
                    assertEquals(activity.getString(R.string.w6_picker_no_match_title),
                        (body.getChildAt(0) as TextView).text.toString())
                    count(3)
                    search.setText("Visible")
                    command(R.string.tools_batch_clear_shown)
                    assertTrue(all.performClick())
                    command(R.string.tools_batch_select_shown)
                    matchingIds.forEach { state(row(it), false) }
                    count(1)
                    search.setText("")
                    state(row(original), true)
                    command(R.string.tools_batch_select_all)
                    assertTrue(all.performClick())
                    command(R.string.tools_batch_clear_all)
                    count(9)
                    assertTrue(all.performClick())
                    command(R.string.tools_batch_select_all)
                    count(0)
                }
            }
        } finally {
            org.robolectric.RuntimeEnvironment.setFontScale(1f)
        }
    }

    @Test @Config(qualifiers = "en-w412dp-h880dp-xhdpi")
    fun `filtered selection preserves hidden checks and reports the current command`() =
        assertFilteredSelection(language = "en", fontScale = 1f)

    @Test @Config(qualifiers = "hi-w412dp-h880dp-xhdpi")
    fun `Hindi filtered commands and targets stay whole at the effective text cap`() =
        assertFilteredSelection(language = "hi", fontScale = 1.3f)

    @Test
    fun `the library launcher opens the batch with the selected ids`() {
        val ids = repo.listDocuments().map { it.id }
        ActivityScenario.launch(ShellActivity::class.java).use { scenario ->
            scenario.onActivity { activity -> BatchLauncher.start(activity, ids) }
            idle()
            val started = shadowOf(app).nextStartedActivity
            assertNotNull("batch opens", started)
            assertEquals(BatchActivity::class.java.name, started.component?.className)
            assertEquals(ids, started.getStringArrayListExtra(BatchActivity.EXTRA_DOC_IDS))
        }
    }

    @Test
    @Config(qualifiers = "hi-w320dp-h568dp-xhdpi")
    fun `compact Hindi batch compression shows the full custom size example`() {
        org.robolectric.RuntimeEnvironment.setFontScale(1.3f)
        try {
            val ids = repo.listDocuments().map { it.id }
            ActivityScenario.launch<BatchActivity>(BatchActivity.intent(app, ids)).use { scenario ->
                assertTrue(waitUntil {
                    ShadowDialog.getLatestDialog()?.findViewById<View>(R.id.batchActionCompress) != null
                })
                scenario.onActivity {
                    ShadowDialog.getLatestDialog().findViewById<View>(R.id.batchActionCompress).performClick()
                    idle()
                    val field = ShadowDialog.getLatestDialog().findViewById<EditText>(R.id.batchTarget)
                    assertEquals(LinearLayout.LayoutParams.WRAP_CONTENT, field.layoutParams.height)
                    val width = (288 * field.resources.displayMetrics.density).toInt()
                    field.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                    assertTrue(field.hint.toString().endsWith("500 KB"))
                    assertTrue(field.paint.measureText(field.hint.toString()) >
                        width - field.compoundPaddingLeft - field.compoundPaddingRight)
                    assertTrue(field.measuredHeight - field.compoundPaddingTop - field.compoundPaddingBottom >=
                        2 * field.lineHeight - 2)
                }
            }
        } finally {
            org.robolectric.RuntimeEnvironment.setFontScale(1f)
        }
    }

    @Test
    fun `a selected document that cannot be read is refused, not silently skipped`() {
        val ids = repo.listDocuments().map { it.id }
        assertEquals(2, ids.size)
        ActivityScenario.launch<BatchActivity>(BatchActivity.intent(app, ids)).use { scenario ->
            assertTrue("the action sheet opens", waitUntil {
                ShadowDialog.getLatestDialog()?.findViewById<View>(R.id.batchActionCompress) != null
            })
            // The document becomes unreadable between the chooser and the run.
            repo.moveToTrash(ids.first())
            scenario.onActivity { _ ->
                ShadowDialog.getLatestDialog().findViewById<View>(R.id.batchActionCompress).performClick()
                idle()
                val options = ShadowDialog.getLatestDialog()
                assertNotNull("compress options", options.findViewById<View>(R.id.batchTarget))
                options.findViewById<View>(R.id.swSheetPrimary).performClick()
                idle()
            }
            scenario.onActivity { activity ->
                val error = activity.findViewById<TextView>(R.id.batchError)
                assertEquals("the refusal is visible", View.VISIBLE, error.visibility)
                assertEquals(
                    "the refusal names the unreadable selection",
                    activity.resources.getQuantityString(R.plurals.tools_batch_unreadable, 1, 1),
                    error.text.toString()
                )
            }
            // Nothing ran: the only remaining document was not compressed.
            assertEquals(0, repo.listDocuments().count { it.name.endsWith(" - compressed") })
        }
    }

    @Test @Config(qualifiers = "en-w360dp-h640dp-xhdpi")
    fun originalPdfWarningRemainsAtAuthorizationAfterInvalidPassword() = verifyProtectionWarning()

    @Test @Config(qualifiers = "hi-w360dp-h640dp-xhdpi")
    fun hindiProtectionWarningRemainsAtAuthorization() = verifyProtectionWarning()

    private fun verifyProtectionWarning() {
        val ids = repo.listDocuments().map { it.id }
        ActivityScenario.launch<BatchActivity>(BatchActivity.intent(app, ids)).use { scenario ->
            assertTrue(waitUntil { ShadowDialog.getLatestDialog()?.findViewById<View>(R.id.batchActionProtect) != null })
            scenario.onActivity { activity ->
                ShadowDialog.getLatestDialog().findViewById<View>(R.id.batchActionProtect).performClick()
                idle()
                val dialog = ShadowDialog.getLatestDialog()
                val button = dialog.findViewById<TextView>(R.id.swSheetPrimary)
                button.performClick()
                idle()
                assertTrue(dialog.isShowing)
                assertEquals(activity.getString(R.string.tools_batch_protect_originals), button.text.toString())
                assertEquals(activity.getString(R.string.tools_batch_protect_effect),
                    dialog.findViewById<TextView>(R.id.swSheetMessage).text.toString())
                val visible = android.graphics.Rect()
                assertTrue(button.getGlobalVisibleRect(visible))
                assertEquals(button.height, visible.height())
                assertEquals(button.width, visible.width())
                assertEquals(0, button.layout.getEllipsisCount(button.lineCount - 1))
                assertEquals(button.text.length, button.layout.getLineEnd(button.lineCount - 1))
                assertTrue(button.layout.height + button.totalPaddingTop + button.totalPaddingBottom <= button.height)
            }
        }
    }

    @Test
    fun `batch action copy describes the real effect and a target miss is not done`() {
        val ids = repo.listDocuments().map { it.id }
        val before = ids.associateWith { requireNotNull(repo.getDocument(it)).pdfFile.readBytes() }
        ActivityScenario.launch<BatchActivity>(BatchActivity.intent(app, ids)).use { scenario ->
            assertTrue(waitUntil {
                ShadowDialog.getLatestDialog()?.findViewById<View>(R.id.batchActionCompress) != null
            })
            scenario.onActivity { activity ->
                val action = ShadowDialog.getLatestDialog()
                val msg = action.findViewById<TextView>(R.id.swSheetMessage).text.toString()
                assertTrue(msg.contains(activity.getString(R.string.tools_batch_action_effect)))
                assertFalse(msg.contains(activity.getString(R.string.co_new_copy_receipt)))
                action.findViewById<View>(R.id.batchActionCompress).performClick()
                idle()
                val specific = ShadowDialog.getLatestDialog()
                specific.findViewById<EditText>(R.id.batchTarget).setText("1 B")
                specific.findViewById<View>(R.id.swSheetPrimary).performClick()
            }
            assertTrue("real summary arrives", waitUntil {
                ShadowDialog.getLatestDialog()?.findViewById<View>(R.id.batchSummary) != null
            })
            scenario.onActivity { activity ->
                val summary = ShadowDialog.getLatestDialog()
                val rows = summary.findViewById<LinearLayout>(R.id.batchSummary)
                val copies = repo.listDocuments().filter { it.id !in ids }
                assertEquals(2, copies.size)
                assertEquals(activity.getString(R.string.tools_batch_summary_with_misses, 0, 2, 0, 0),
                    summary.findViewById<TextView>(R.id.swSheetTitle).text.toString())
                assertEquals(2, rows.childCount)
                val rowLabels = (0 until rows.childCount).map { (rows.getChildAt(it) as TextView).text.toString() }
                ids.forEach { id ->
                    val src = requireNotNull(repo.getDocument(id))
                    val copy = copies.single { it.name == src.name + " - compressed" }
                    assertTrue(before.getValue(id).contentEquals(src.pdfFile.readBytes()))
                    assertTrue(copy.pdfFile.length() in 2 until src.pdfFile.length())
                    assertTrue(rowLabels.contains(activity.getString(R.string.tools_batch_limit_miss,
                        src.name, copy.pdfFile.length(), 1L)))
                }
                assertEquals(activity.getString(R.string.tools_batch_share_all),
                    summary.findViewById<TextView>(R.id.swSheetPrimary).text.toString())
            }
        }
    }

    @Test
    fun `running compress from the action sheet ends in a summary`() {
        val ids = repo.listDocuments().map { it.id }
        ActivityScenario.launch<BatchActivity>(BatchActivity.intent(app, ids)).use { scenario ->
            assertTrue("the action sheet opens", waitUntil {
                ShadowDialog.getLatestDialog()?.findViewById<View>(R.id.batchActionCompress) != null
            })
            scenario.onActivity { _ ->
                ShadowDialog.getLatestDialog().findViewById<View>(R.id.batchActionCompress).performClick()
                idle()
                val options = ShadowDialog.getLatestDialog()
                assertNotNull("compress options", options.findViewById<View>(R.id.batchTarget))
                options.findViewById<View>(R.id.swSheetPrimary).performClick()
            }
            assertTrue("two copies are published", waitUntil {
                repo.listDocuments().count { it.name.endsWith(" - compressed") } == 2
            })
            assertTrue("the summary opens", waitUntil {
                ShadowDialog.getLatestDialog()?.findViewById<View>(R.id.batchSummary) != null
            })
            idle()
            val summary = ShadowDialog.getLatestDialog()
            val title = summary.findViewById<TextView>(R.id.swSheetTitle).text.toString()
            assertTrue("summary title: $title", title.contains("2 done") && title.contains("0 failed"))
        }
    }
}
