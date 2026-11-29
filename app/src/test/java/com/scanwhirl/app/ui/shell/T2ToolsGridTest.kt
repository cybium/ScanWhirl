package com.scanwhirl.app.ui.shell

import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.ui.kit.ToolJob
import com.scanwhirl.app.ui.kit.ToolRegistry
import com.scanwhirl.app.util.Prefs
import com.scanwhirl.app.util.ProGate
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** T2 owner 2026-11-21: icon grid. Geometry, complete labels and one accessible button. */
abstract class T2ToolsGridBase {
    private lateinit var app: Application

    @Before fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        Prefs.clearRecentTools(app)
        ProGate.setTestOverride(app, false)
    }

    @After fun tearDown() {
        RuntimeEnvironment.setFontScale(1f)
        ProGate.setTestOverride(app, null)
        Prefs.clearRecentTools(app)
    }

    @Test fun `rows adapt without losing names targets headings or reading order`() {
        for (scale in listOf(1f, 1.3f, 2f)) {
            RuntimeEnvironment.setFontScale(scale)
            ActivityScenario.launch(ShellActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    shadowOf(Looper.getMainLooper()).idle()
                    activity.findViewById<View>(R.id.swNavTools).performClick()
                    shadowOf(Looper.getMainLooper()).idle()
                    val root = (activity.findViewById<ViewGroup>(android.R.id.content)).getChildAt(0)
                    val dm = activity.resources.displayMetrics
                    repeat(2) {
                        root.measure(
                            View.MeasureSpec.makeMeasureSpec(dm.widthPixels, View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(dm.heightPixels, View.MeasureSpec.EXACTLY)
                        )
                        root.layout(0, 0, dm.widthPixels, dm.heightPixels)
                    }
                    val body = activity.findViewById<ViewGroup>(R.id.swToolsBody)
                    // Design #13: grouped destinations are C7 rows, never a tile grid.
                    assertTrue("jobs are rows, not tiles", ToolsHubScreen.tiles(body).isEmpty())
                    for ((job, tools) in ToolRegistry.jobs()) {
                        val card = ToolsHubScreen.cardTagged(body, job) as ViewGroup
                        val heading = (card.getChildAt(0) as ViewGroup).getChildAt(0) as TextView
                        assertTrue("job is a TalkBack heading", ViewCompat.isAccessibilityHeading(heading))
                        val rows = ToolsHubScreen.rows(card)
                        assertEquals("every tool in registry order", tools.map { it.id }, rows.map { it.tool!!.id })
                        for ((index, row) in rows.withIndex()) {
                            val tool = row.tool!!
                            val label = row.labelView
                            val layout = label.layout
                            assertNotNull("${tool.id} label laid out", layout)
                            assertNull("no ellipsis policy", label.ellipsize)
                            assertEquals("all characters laid out", label.text.length, layout.getLineEnd(layout.lineCount - 1))
                            for (line in 0 until layout.lineCount) {
                                assertEquals("no ellipsis", 0, layout.getEllipsisCount(line))
                                assertTrue("${label.text} fits its row at $scale", layout.getLineMax(line) <=
                                    label.width - label.totalPaddingLeft - label.totalPaddingRight + 0.5f)
                            }
                            assertTrue("48dp target width", row.width >= 48 * dm.density)
                            assertTrue("48dp target height", row.height >= 48 * dm.density)
                            assertEquals("full spoken name and entitlement",
                                app.getString(tool.title) + if (tool.pro) ", ${app.getString(R.string.badge_pro)}" else "",
                                row.contentDescription.toString())
                            val node = row.createAccessibilityNodeInfo()
                            assertEquals("button role", "android.widget.Button", node.className.toString())
                            assertTrue("one focusable button", node.isFocusable && node.isClickable)
                            if (index > 0) {
                                val previous = rows[index - 1]
                                assertTrue("vertical reading order", row.top > previous.top)
                            }
                        }
                    }
                    // 1.3.0 order (restored): only the grouped catalogue; no student-jobs card.
                    assertEquals(ToolJob.entries.size, body.childCount)
                    assertEquals(
                        "the grouped catalogue leads the tab in every font/width leg",
                        ToolJob.entries.first(),
                        (body.getChildAt(0) as ViewGroup).tag
                    )
                }
            }
        }
    }

    @Test fun `six recent tools keep order as full-width rows above the jobs`() {
        RuntimeEnvironment.setFontScale(2f)
        val ids = listOf("searchable_pdf", "add_text", "remove_metadata", "pdf_to_images", "batch_tools", "protect")
        ids.forEach { Prefs.recordRecentTool(app, it) }
        ActivityScenario.launch(ShellActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                shadowOf(Looper.getMainLooper()).idle()
                activity.findViewById<View>(R.id.swNavTools).performClick()
                shadowOf(Looper.getMainLooper()).idle()
                val root = (activity.findViewById<ViewGroup>(android.R.id.content)).getChildAt(0)
                val dm = activity.resources.displayMetrics
                repeat(2) {
                    root.measure(
                        View.MeasureSpec.makeMeasureSpec(dm.widthPixels, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(dm.heightPixels, View.MeasureSpec.EXACTLY)
                    )
                    root.layout(0, 0, dm.widthPixels, dm.heightPixels)
                }
                val body = activity.findViewById<ViewGroup>(R.id.swToolsBody)
                val card = ToolsHubScreen.cardTagged(body, ToolsHubScreen.TAG_RECENT) as ViewGroup
                // 1.3.0 order (restored): Recent is the first card and its entries are rows.
                assertEquals("Recent leads with history", card, body.getChildAt(0))
                val rows = ToolsHubScreen.rows(card)
                assertEquals(ids.reversed(), rows.map { it.tool!!.id })
                for (index in 1 until rows.size) {
                    assertTrue("vertical reading order", rows[index].top > rows[index - 1].top)
                }
                for (row in rows) {
                    val label = row.labelView
                    val layout = label.layout
                    assertNotNull(layout)
                    assertEquals("full recent label", label.text.length, layout.getLineEnd(layout.lineCount - 1))
                    assertTrue("full recent label height", layout.height <= label.height)
                    assertTrue("real touch width", row.width >= 48 * dm.density)
                }
            }
        }
    }
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h740dp-xhdpi")
class T2ToolsGridTest : T2ToolsGridBase()

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "hi-w360dp-h740dp-xhdpi")
class T2ToolsGridHindiTest : T2ToolsGridBase()

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w320dp-h640dp-xhdpi")
class T2ToolsGridNarrowTest : T2ToolsGridBase()

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "hi-w320dp-h640dp-xhdpi")
class T2ToolsGridNarrowHindiTest : T2ToolsGridBase()
