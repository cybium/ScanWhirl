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
import com.scanwhirl.app.ui.kit.ToolStatus
import com.scanwhirl.app.util.Prefs
import com.scanwhirl.app.util.ProGate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * T1/T2 (1.3.0 look, restored): the Tools hub is a horizontal icon grid.
 *
 * The grid is five columns at 360dp and at 412dp, partly filled rows included; the cell is
 * `(card inner - 8dp grid inset * 2 - 4dp gaps) / 5` (62.4dp at 360, 72.8dp at 412). The icon
 * well is 48x48dp with a 22dp accent glyph; the label is 13sp medium, two lines at most, 8dp
 * under the well. Every tool appears exactly once, every cell is one accessible button, and
 * TalkBack order is row by row.
 */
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

    private fun layOut(activity: ShellActivity) {
        val root = (activity.findViewById<ViewGroup>(android.R.id.content)).getChildAt(0)
        val dm = activity.resources.displayMetrics
        repeat(2) {
            root.measure(
                View.MeasureSpec.makeMeasureSpec(dm.widthPixels, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(dm.heightPixels, View.MeasureSpec.EXACTLY)
            )
            root.layout(0, 0, dm.widthPixels, dm.heightPixels)
        }
    }

    @Test fun `the grid keeps every tool once in job order with five equal columns`() {
        for (scale in listOf(1f, 1.3f, 2f)) {
            RuntimeEnvironment.setFontScale(scale)
            ActivityScenario.launch(ShellActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    shadowOf(Looper.getMainLooper()).idle()
                    activity.findViewById<View>(R.id.swNavTools).performClick()
                    shadowOf(Looper.getMainLooper()).idle()
                    layOut(activity)
                    val root = (activity.findViewById<ViewGroup>(android.R.id.content)).getChildAt(0)
                    val body = activity.findViewById<ViewGroup>(R.id.swToolsBody)
                    val dm = activity.resources.displayMetrics

                    // One card per job, in registry order, and no rejected Recent/student card.
                    assertEquals("one card per job", ToolJob.entries.size, body.childCount)
                    assertNull(
                        "the rejected Recent card is gone",
                        ToolsHubScreen.cardTagged(body, ToolsHubScreen.TAG_RECENT)
                    )
                    assertEquals(
                        "the grouped catalogue leads",
                        ToolJob.entries.first(),
                        (body.getChildAt(0) as ViewGroup).tag
                    )

                    val allTiles = ToolsHubScreen.tiles(body)
                    val ready = ToolRegistry.all.filter { it.status == ToolStatus.READY }
                    assertEquals(
                        "every READY tool is a tile once",
                        ready.map { it.id }.sorted(),
                        allTiles.mapNotNull { it.tool?.id }.sorted()
                    )
                    assertEquals("no tile is duplicated", allTiles.size, allTiles.mapNotNull { it.tool?.id }.toSet().size)

                    for ((job, tools) in ToolRegistry.jobs()) {
                        val card = ToolsHubScreen.cardTagged(body, job) as ViewGroup
                        val heading = (card.getChildAt(0) as ViewGroup).getChildAt(0) as TextView
                        assertTrue("job is a TalkBack heading", ViewCompat.isAccessibilityHeading(heading))
                        assertEquals("job title", app.getString(job.title), heading.text.toString())
                        // 100%: five columns at 360/412 even when a job has fewer tiles, four
                        // on the legacy 320dp leg. At the 1.3x cap one column is shed so the
                        // 13sp words stay whole (the design targets 100%).
                        val gridDp = card.findViewById<View>(R.id.swToolsJobRows).width / dm.density
                        val scale = dm.scaledDensity / dm.density
                        val wide = gridDp >= ToolsHubScreen.GRID_FIVE_COLUMN_MIN_DP
                        val columns = when {
                            scale >= 1.25f -> 3
                            wide -> 5
                            else -> 4
                        }
                        assertEquals("$job uses $columns grid columns", columns, ToolsHubScreen.gridColumns(card))

                        val tiles = ToolsHubScreen.tiles(card)
                        assertEquals("every tool in registry order", tools.map { it.id }, tiles.map { it.tool!!.id })
                        for ((index, tile) in tiles.withIndex()) {
                            val tool = tile.tool!!
                            assertEquals(
                                "the icon well is 48dp wide",
                                48f,
                                tile.iconBox.width / dm.density,
                                0.6f
                            )
                            assertEquals(
                                "the icon well is 48dp tall",
                                48f,
                                tile.iconBox.height / dm.density,
                                0.6f
                            )
                            assertEquals(
                                "the glyph is 22dp",
                                22f,
                                tile.iconView.width / dm.density,
                                0.6f
                            )
                            val labelSp = tile.labelView.textSize / dm.scaledDensity
                            assertTrue("label is 13sp, was $labelSp", labelSp in 12.4f..13.6f)
                            val hindi = tile.labelView.resources.configuration
                                .locales.get(0).language == "hi"
                            val maxLines = if (hindi) 3 else 2
                            assertEquals("at most $maxLines label lines", maxLines, tile.labelView.maxLines)
                            assertNull("a hub label is never ellipsized", tile.labelView.ellipsize)
                            assertEquals(
                                "the label sits 8dp under the well",
                                8f,
                                (tile.labelView.top - tile.iconSlot.bottom) / dm.density,
                                1f
                            )
                            val layout = tile.labelView.layout
                            assertNotNull("${tool.id} label laid out", layout)
                            assertTrue("at most $maxLines lines", layout.lineCount in 1..maxLines)
                            assertEquals(
                                "${tool.id} keeps every character",
                                tile.labelView.text.length,
                                layout.getLineEnd(layout.lineCount - 1)
                            )
                            for (line in 0 until layout.lineCount) {
                                assertEquals(
                                    "${tool.id} is not ellipsized on line $line",
                                    0,
                                    layout.getEllipsisCount(line)
                                )
                                assertTrue(
                                    "${tool.id} line $line fits its cell",
                                    layout.getLineMax(line) <=
                                        tile.labelView.width - tile.labelView.totalPaddingLeft -
                                        tile.labelView.totalPaddingRight + 0.5f
                                )
                            }
                            assertTrue(
                                "${tool.id} label is not clipped",
                                layout.height + tile.labelView.totalPaddingTop +
                                    tile.labelView.totalPaddingBottom <= tile.labelView.height + 1
                            )
                            assertTrue("48dp target width", tile.width >= 48 * dm.density)
                            assertTrue("48dp target height", tile.height >= 48 * dm.density)
                            assertEquals(
                                "full spoken name and entitlement",
                                app.getString(tool.title) +
                                    if (tool.pro) ", ${app.getString(R.string.badge_pro)}" else "",
                                tile.contentDescription.toString()
                            )
                            val node = tile.createAccessibilityNodeInfo()
                            assertEquals("button role", "android.widget.Button", node.className.toString())
                            assertTrue("one focusable button", node.isFocusable && node.isClickable)
                            if (index > 0) {
                                val previous = tiles[index - 1]
                                assertTrue(
                                    "row-major reading order",
                                    tile.top > previous.top ||
                                        (tile.top == previous.top && tile.left > previous.left)
                                )
                                if (tile.top == previous.top) {
                                    assertEquals(
                                        "equal cells in one row",
                                        previous.width,
                                        tile.width
                                    )
                                }
                            }
                        }
                        // The grid width is the card's inner width: 8dp inset on both sides.
                        val grid = card.findViewById<View>(R.id.swToolsJobRows)
                        val expected = card.width - 2 * (8 * dm.density)
                        assertTrue(
                            "the grid uses the 8dp card inset",
                            kotlin.math.abs(grid.width - expected) <= 2
                        )
                    }
                    // The last labelled row is reachable when the page is laid out.
                    assertTrue("the hub has real height", root.height > 0)
                }
            }
        }
    }

    @Test fun `recent history never adds a second copy of a tool`() {
        val ids = listOf("searchable_pdf", "add_text", "remove_metadata", "pdf_to_images", "batch_tools", "protect")
        ids.forEach { Prefs.recordRecentTool(app, it) }
        ActivityScenario.launch(ShellActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                shadowOf(Looper.getMainLooper()).idle()
                activity.findViewById<View>(R.id.swNavTools).performClick()
                shadowOf(Looper.getMainLooper()).idle()
                layOut(activity)
                val body = activity.findViewById<ViewGroup>(R.id.swToolsBody)
                assertNull(
                    "the rejected Recent card is not drawn",
                    ToolsHubScreen.cardTagged(body, ToolsHubScreen.TAG_RECENT)
                )
                val tiles = ToolsHubScreen.tiles(body)
                assertEquals(
                    "every shipping tool is still exactly one tile",
                    ToolRegistry.all.count { it.status != ToolStatus.SOON },
                    tiles.size
                )
                assertEquals(
                    "no duplicate tile ids",
                    tiles.size,
                    tiles.mapNotNull { it.tool?.id }.toSet().size
                )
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

/**
 * GPT-DESIGN-SPEC §3: five columns at both target widths, with flat, equal cells. 360dp gives
 * 62.4dp cells and 412dp gives 72.8dp cells; a partly filled row packs from the start.
 */
abstract class ToolsHubColumnsBase {
    private lateinit var app: Application

    @Before fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        ProGate.setTestOverride(app, false)
        Prefs.clearRecentTools(app)
    }

    @After fun tearDown() {
        ProGate.setTestOverride(app, null)
        Prefs.clearRecentTools(app)
    }

    private fun layOut(activity: ShellActivity) {
        val root = (activity.findViewById<ViewGroup>(android.R.id.content)).getChildAt(0)
        val dm = activity.resources.displayMetrics
        repeat(2) {
            root.measure(
                View.MeasureSpec.makeMeasureSpec(dm.widthPixels, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(dm.heightPixels, View.MeasureSpec.EXACTLY)
            )
            root.layout(0, 0, dm.widthPixels, dm.heightPixels)
        }
    }

    @Test fun `five equal columns pack from the start`() {
        ActivityScenario.launch(ShellActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                shadowOf(Looper.getMainLooper()).idle()
                activity.findViewById<View>(R.id.swNavTools).performClick()
                shadowOf(Looper.getMainLooper()).idle()
                layOut(activity)
                val body = activity.findViewById<ViewGroup>(R.id.swToolsBody)
                val dm = activity.resources.displayMetrics

                for ((job, _) in ToolRegistry.jobs()) {
                    val card = ToolsHubScreen.cardTagged(body, job) as ViewGroup
                    assertEquals("$job is five columns", 5, ToolsHubScreen.gridColumns(card))
                }

                val card = ToolsHubScreen.cardTagged(body, ToolJob.SMALLER) as ViewGroup
                val grid = card.findViewById<View>(R.id.swToolsJobRows)
                val expectedInner = card.width - 2 * (8 * dm.density)
                assertEquals("the grid is the card inner width", expectedInner.toFloat(), grid.width.toFloat(), 1f)
                val expectedCell = (grid.width - 4 * (4 * dm.density)) / 5f
                val tiles = ToolsHubScreen.tiles(card)
                for (tile in tiles) {
                    assertEquals(
                        "the cell width is (inner - gaps) / 5",
                        expectedCell,
                        tile.width.toFloat(),
                        1.5f
                    )
                }
                // Three tools in Size: the first row starts at the grid's left edge and leaves
                // the two unused cells empty.
                assertEquals("the first cell starts at the grid's start", 0, tiles.first().left)
                assertTrue(
                    "partly filled rows pack from the start",
                    tiles.map { it.left }.zipWithNext().all { (a, b) -> b > a }
                )
            }
        }
    }
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h740dp-xhdpi")
class ToolsHubColumns360Test : ToolsHubColumnsBase()

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi")
class ToolsHubColumns412Test : ToolsHubColumnsBase()
