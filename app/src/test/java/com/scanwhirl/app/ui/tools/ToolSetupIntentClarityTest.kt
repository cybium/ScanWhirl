package com.scanwhirl.app.ui.tools

import android.app.Application
import android.graphics.Rect
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.ViewParent
import android.widget.EditText
import android.widget.ScrollView
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.store.DocFixtures
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.ui.kit.SwNameField
import com.scanwhirl.app.ui.kit.SwStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Model-level intended UI state; native viewports and output bytes need separate proof. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h914dp-420dpi")
class ToolSetupIntentClarityTest {
    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private val repo get() = ScanRepository(app)

    private fun waitUntilReady(scenario: ActivityScenario<ToolSetupActivity>, name: String) {
        val end = System.currentTimeMillis() + 8000
        while (System.currentTimeMillis() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            var found = false
            scenario.onActivity { a ->
                found = a.findViewById<TextView>(R.id.toolSetupDocName)?.text?.toString() == name &&
                    a.findViewById<EditText>(R.id.toolSetupName)?.text?.isNotEmpty() == true
            }
            if (found) return
            Thread.sleep(25)
        }
        error("Exact fictional source and its proposed copy name never settled")
    }

    @Test(timeout = 60_000)
    fun oneActiveCompressionIntentAndInlineInvalidSize() {
        val sourceName = "Workshop Compression"
        val docId = DocFixtures.saved(repo, app, pages = 3, name = sourceName)
        val before = repo.listDocuments().map { it.id }.toSet()
        ActivityScenario.launch<ToolSetupActivity>(ToolSetupActivity.intent(app, "compress", docId)).use { scenario ->
            waitUntilReady(scenario, sourceName)
            scenario.onActivity { a ->
                val target = a.findViewById<EditText>(R.id.toolSetupTarget)
                val run = a.findViewById<View>(R.id.toolSetupRun)
                val error = a.findViewById<TextView>(R.id.toolIntentSizeError)
                val size = a.findViewById<TextView>(R.id.toolIntentSizeLabel)
                val levels = listOf(R.id.toolSetupLevelBest, R.id.toolSetupLevelBalanced,
                    R.id.toolSetupLevelSmaller, R.id.toolSetupLevelSmallest).map { a.findViewById<View>(it) }
                assertEquals(listOf(levels[1]), levels.filter { it.isSelected })
                assertFalse(size.isSelected)
                assertTrue(run.isEnabled)
                a.findViewById<View>(R.id.v2t_quick_100).performClick()
                assertEquals("100 KB", target.text.toString())
                assertTrue(size.isSelected)
                assertTrue(levels.none { it.isSelected })
                assertEquals(View.GONE, error.visibility)
                assertTrue(run.isEnabled)
                target.setText("103 KB")
                assertEquals("103 KB", target.text.toString())
                assertTrue(size.isSelected && run.isEnabled)
                assertTrue(levels.none { it.isSelected })
                assertTrue(listOf(R.id.v2t_quick_20, R.id.v2t_quick_50, R.id.v2t_quick_100,
                    R.id.v2t_quick_200).all { !a.findViewById<View>(it).isSelected })

                target.setText("not a size")
                assertFalse(size.isSelected)
                assertTrue(levels.none { it.isSelected })
                assertFalse(run.isEnabled)
                assertEquals(View.VISIBLE, error.visibility)
                assertEquals(a.getString(R.string.tools_setup_bad_target), error.text.toString())
                target.setText("3000 MB")
                assertFalse(run.isEnabled)
                assertEquals(a.getString(R.string.compress_target_too_large), error.text.toString())

                levels[3].performClick()
                assertEquals("", target.text.toString())
                assertEquals(listOf(levels[3]), levels.filter { it.isSelected })
                assertFalse(size.isSelected)
                assertEquals(View.GONE, error.visibility)
                assertTrue(run.isEnabled)
            }
        }
        assertEquals(before, repo.listDocuments().map { it.id }.toSet())
    }

    @Test(timeout = 60_000)
    fun shortcutFocusesWholeExistingFieldWithoutChangingCompressionChoiceOrName() {
        val sourceName = "Workshop Custom Size"
        val docId = DocFixtures.saved(repo, app, pages = 3, name = sourceName)
        val before = repo.listDocuments().map { it.id }.toSet()
        ActivityScenario.launch<ToolSetupActivity>(ToolSetupActivity.intent(app, "compress", docId)).use { scenario ->
            waitUntilReady(scenario, sourceName)
            scenario.onActivity { a ->
                val root = a.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
                val dm = a.resources.displayMetrics
                val cfg = a.resources.configuration
                val width = (cfg.screenWidthDp * dm.density).toInt()
                val height = (cfg.screenHeightDp * dm.density).toInt()
                repeat(2) {
                    root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
                    root.layout(0, 0, width, height)
                }
                val scroll = a.findViewById<ScrollView>(R.id.toolSetupScroll)
                val shortcut = a.findViewById<TextView>(R.id.toolIntentCustomSize)
                val existing = a.findViewById<EditText>(R.id.toolSetupTarget)
                val name = a.findViewById<EditText>(R.id.toolSetupName)
                val originalName = name.text.toString()
                val balance = a.findViewById<View>(R.id.toolSetupLevelBalanced)
                val submit = a.findViewById<View>(R.id.toolSetupRun)
                val targetHint = existing.hint
                val whole = Rect()
                assertEquals("Custom size", shortcut.text.toString())
                assertTrue(shortcut.isClickable && shortcut.isFocusable && shortcut.isEnabled)
                assertTrue(shortcut.height >= SwStyle.dp(a, 48f))
                assertTrue(shortcut.width >= SwStyle.dp(a, 48f))
                assertTrue(shortcut.getGlobalVisibleRect(whole))
                assertEquals(shortcut.height, whole.height())
                assertEquals(shortcut.width, whole.width())
                assertTrue(balance.isSelected && submit.isEnabled && existing.text.isEmpty())
                scroll.scrollTo(0, 0)
                assertTrue(shortcut.performClick())
                shadowOf(Looper.getMainLooper()).idle()
                assertTrue("the original editable field owns focus", existing.isFocused)
                assertTrue("the click reveals the lower field", scroll.scrollY > 0)
                assertTrue(existing.getGlobalVisibleRect(whole))
                assertEquals(existing.height, whole.height())
                assertEquals(existing.width, whole.width())
                assertEquals(targetHint, existing.hint)
                assertEquals("", existing.text.toString())
                assertEquals(originalName, name.text.toString())
                assertTrue(balance.isSelected && submit.isEnabled)
                existing.setText("not a size")
                assertFalse(submit.isEnabled)
                val message = a.findViewById<TextView>(R.id.toolIntentSizeError).text
                // Reopening is still navigation only, even when the existing input is invalid.
                assertTrue(shortcut.performClick())
                assertEquals("not a size", existing.text.toString())
                assertEquals(message, a.findViewById<TextView>(R.id.toolIntentSizeError).text)
                assertFalse(balance.isSelected || submit.isEnabled)
            }
        }
        assertEquals("navigation alone cannot publish a copy", before, repo.listDocuments().map { it.id }.toSet())
    }

    @Test(timeout = 60_000)
    @Config(qualifiers = "hi-w411dp-h914dp-420dpi")
    fun hindiCompressionNameIsWholeBeforeOptionsAndAction() {
        val sourceName = "Workshop Copy"
        val docId = DocFixtures.saved(repo, app, pages = 3, name = sourceName)
        ActivityScenario.launch<ToolSetupActivity>(ToolSetupActivity.intent(app, "compress", docId)).use { scenario ->
            waitUntilReady(scenario, sourceName)
            scenario.onActivity { a ->
                assertEquals("hi", a.resources.configuration.locales[0].language)
                val root = a.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
                val dm = a.resources.displayMetrics
                val cfg = a.resources.configuration
                val width = (cfg.screenWidthDp * dm.density).toInt()
                val height = (cfg.screenHeightDp * dm.density).toInt()
                repeat(2) {
                    root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
                    root.layout(0, 0, width, height)
                }
                val name = a.findViewById<EditText>(R.id.toolSetupName)
                val action = a.findViewById<View>(R.id.toolSetupRun)
                val options = a.findViewById<View>(R.id.toolSetupOptions)
                val nameAt = Rect()
                val actionAt = Rect()
                assertTrue(name.getGlobalVisibleRect(nameAt))
                assertTrue(action.getGlobalVisibleRect(actionAt))
                assertEquals(name.height, nameAt.height())
                var ancestor: ViewParent? = name.parent
                while (ancestor is View && ancestor !is SwNameField) ancestor = ancestor.parent
                val suffix = requireNotNull((ancestor as? SwNameField)?.suffixView)
                val suffixAt = Rect()
                assertEquals(".pdf", suffix.text.toString())
                assertTrue(suffix.getGlobalVisibleRect(suffixAt))
                assertEquals(suffix.height, suffixAt.height())
                assertEquals(suffix.width, suffixAt.width())
                assertTrue(nameAt.bottom <= actionAt.top && suffixAt.bottom <= actionAt.top)
                val nameLoc = IntArray(2)
                val optsLoc = IntArray(2)
                name.getLocationOnScreen(nameLoc)
                options.getLocationOnScreen(optsLoc)
                assertTrue(nameLoc[1] + name.height < optsLoc[1])
                val shortcut = a.findViewById<TextView>(R.id.toolIntentCustomSize)
                val shortcutAt = Rect()
                assertEquals("मनचाहा आकार", shortcut.text.toString())
                assertTrue(shortcut.getGlobalVisibleRect(shortcutAt))
                assertEquals(shortcut.height, shortcutAt.height())
                assertEquals(shortcut.width, shortcutAt.width())
                assertTrue(nameAt.bottom <= shortcutAt.top && shortcutAt.bottom <= actionAt.top)
                assertEquals(0, requireNotNull(shortcut.layout).getEllipsisCount(0))
                assertTrue(name.isEnabled && name.isFocusable)
            }
        }
    }

    @Test(timeout = 60_000)
    fun displayedRangeExampleIsValidForActualSource() {
        for ((pageCount, valid) in mapOf(1 to "1", 2 to "1-2", 3 to "1, 3", 8 to "1, 8")) {
            val sourceName = "Workshop $pageCount"
            val docId = DocFixtures.saved(repo, app, pages = pageCount, name = sourceName)
            val before = repo.listDocuments().map { it.id }.toSet()
            ActivityScenario.launch<ToolSetupActivity>(
                ToolSetupActivity.intent(app, "pages_by_range", docId)
            ).use { scenario ->
                waitUntilReady(scenario, sourceName)
                scenario.onActivity { a ->
                    val input = a.findViewById<EditText>(R.id.toolSetupRanges)
                    val preview = a.findViewById<TextView>(R.id.toolSetupRangePreview)
                    val run = a.findViewById<View>(R.id.toolSetupRun)
                    assertTrue(a.findViewById<View>(R.id.toolIntentCustomSize) == null)
                assertEquals(a.getString(R.string.tool_intent_page_numbers), input.hint)
                    assertEquals(a.getString(R.string.tool_intent_ranges_example, valid), preview.text.toString())
                    assertFalse(run.isEnabled)
                    input.setText(valid)
                    assertTrue(run.isEnabled)
                    assertTrue(preview.text.contains(pageCount.toString()))
                    input.setText((pageCount + 1).toString())
                    assertFalse(run.isEnabled)
                    assertTrue(preview.text.contains("not in this document"))
                }
            }
            assertEquals(before, repo.listDocuments().map { it.id }.toSet())
        }
    }
}
