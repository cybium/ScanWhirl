package com.scanwhirl.app.ui.shell

import android.app.Application
import android.graphics.Rect
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.store.DocFixtures
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.ui.kit.SwStyle
import com.scanwhirl.app.ui.kit.ToolJob
import com.scanwhirl.app.ui.kit.ToolRegistry
import com.scanwhirl.app.ui.kit.ToolStatus
import com.scanwhirl.app.ui.kit.ToolTile
import com.scanwhirl.app.util.Prefs
import com.scanwhirl.app.util.LegacyAccessPrefs
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.Locale

/**
 * T1 1.3.0 look (GPT-DESIGN-SPEC §3, `02_tools.png`):
 *  - 48x48dp icon well, 14dp radius, `tok_surface_3`, 22dp `tok_accent` glyph;
 *  - 13sp medium label on a 17sp line, 8dp below the well; English wraps to two lines,
 *    Hindi to three, and no label is ever ellipsized;
 *  - a gold PRO pill on the well's top-end corner: end flush with the well, 18dp tall,
 *    12sp semibold, top edge 10dp above the well so it overlaps by 8dp without hiding the glyph;
 *  - job cards are 18dp, `tok_surface`, a 1dp `tok_line` border and a 16sp semibold title.
 *
 * Run in English and Hindi at 360dp.
 */
abstract class ToolsLookBase {

    private lateinit var app: Application

    private val density: Float
        get() = app.resources.displayMetrics.density

    private val scaledDensity: Float
        get() = app.resources.displayMetrics.scaledDensity

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        val repo = ScanRepository(app)
        LegacyAccessPrefs.setPro(app, false)
        LegacyAccessPrefs.setTestOverride(app, false) // a Free build draws every PRO badge
        Prefs.clearRecentTools(app)
        DocFixtures.saved(repo, app, pages = 1, name = "Look doc")
        RuntimeEnvironment.setFontScale(1.0f)
    }

    @After
    fun tearDown() {
        RuntimeEnvironment.setFontScale(1.0f)
        LegacyAccessPrefs.setTestOverride(app, null)
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun dp(value: Float): Int = (value * density).toInt()

    /** Lays the whole shell out as the 360dp phone would. */
    private fun layoutRoot(activity: ShellActivity) {
        val root = (activity.findViewById<ViewGroup>(android.R.id.content)).getChildAt(0)
        val dm = activity.resources.displayMetrics
        val w = View.MeasureSpec.makeMeasureSpec(dm.widthPixels, View.MeasureSpec.EXACTLY)
        val h = View.MeasureSpec.makeMeasureSpec(dm.heightPixels, View.MeasureSpec.EXACTLY)
        repeat(2) {
            root.measure(w, h)
            root.layout(0, 0, dm.widthPixels, dm.heightPixels)
        }
    }

    /** Opens the Tools tab and lays the whole shell out as the 360dp phone would. */
    private fun toolsTab(block: (ShellActivity, ViewGroup) -> Unit) {
        ActivityScenario.launch(ShellActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                idle()
                activity.findViewById<View>(R.id.swNavTools).performClick()
                idle()
                layoutRoot(activity)
                block(activity, activity.findViewById(R.id.swToolsBody))
            }
        }
    }

    /** One hub tile measured at the 1.3.0 cell width on a 360dp phone (62.4dp). */
    private fun tileOf(toolId: String, widthDp: Int = 63): ToolTile {
        val tile = ToolTile(app)
        tile.bind(ToolRegistry.byId(toolId)!!)
        tile.asHubTile()
        val w = View.MeasureSpec.makeMeasureSpec(dp(widthDp.toFloat()), View.MeasureSpec.EXACTLY)
        val h = View.MeasureSpec.makeMeasureSpec(dp(400f), View.MeasureSpec.AT_MOST)
        tile.measure(w, h)
        tile.layout(0, 0, tile.measuredWidth, tile.measuredHeight)
        return tile
    }

    @Test
    fun `a hub tile is a 48dp well with a 22dp glyph and a 13sp label 8dp below`() {
        val tile = tileOf("compress")

        assertEquals("well width", 48f, tile.iconBox.width / density, 0.5f)
        assertEquals("well height", 48f, tile.iconBox.height / density, 0.5f)
        assertEquals("glyph width", 22f, tile.iconView.width / density, 0.5f)
        assertEquals("glyph height", 22f, tile.iconView.height / density, 0.5f)
        assertEquals(
            "the glyph is the 1.3.0 accent",
            SwStyle.color(app, R.color.tok_accent),
            tile.iconView.imageTintList?.defaultColor
        )

        val labelSp = tile.labelView.textSize / scaledDensity
        assertTrue("label is 13sp, was $labelSp", labelSp >= 12.4f && labelSp <= 13.6f)
        val maxLines = if (
            tile.labelView.resources.configuration.locales.get(0).language == "hi"
        ) 3 else 2
        assertEquals("$maxLines label lines in this language", maxLines, tile.labelView.maxLines)
        org.junit.Assert.assertNull(
            "a hub label is never ellipsized",
            tile.labelView.ellipsize
        )
        assertEquals(
            "a hub label is never condensed horizontally",
            1f,
            tile.labelView.textScaleX,
            0.001f
        )

        assertTrue("the label sits under the well", tile.labelView.top >= tile.iconSlot.bottom)
        val labelGap = (tile.labelView.top - tile.iconSlot.bottom) / density
        assertEquals("the label sits 8dp under the well", 8f, labelGap, 1f)
        assertTrue(
            "the icon group is centred in the tile",
            kotlin.math.abs(tile.iconSlot.left - (tile.width - tile.iconSlot.right)) <= 1
        )
        // The 10dp badge lane sits above the 48dp well inside the slot.
        assertEquals(
            "a 10dp badge lane sits above the well",
            10f,
            (tile.iconSlot.height - tile.iconBox.height) / density,
            1f
        )
        assertTrue("the whole cell keeps a 48dp target", tile.height >= dp(48f))
    }

    @Test
    fun `the PRO badge sits on the well top-end corner and clears the glyph`() {
        val tile = tileOf("sign")
        val tag = tile.proTag
        assertTrue("a Free build shows the PRO badge", tag.isVisible)
        assertEquals("the badge says PRO", app.getString(R.string.badge_pro), tag.text.toString())
        assertEquals("the badge is 12sp", 12f, tag.textSize / scaledDensity, 0.6f)
        assertEquals(
            "the badge is tok_pro on tok_pro_soft",
            SwStyle.color(app, R.color.tok_pro),
            tag.currentTextColor
        )
        assertEquals("the badge is 18dp tall", 18f, tag.height / density, 1f)
        assertEquals(
            "the badge's end edge is flush with the well",
            tile.iconBox.right,
            tag.right
        )
        assertEquals(
            "the badge top is 10dp above the well",
            tile.iconBox.top - dp(10f),
            tag.top
        )
        assertEquals(
            "the badge overlaps the well by 8dp",
            tile.iconBox.top + dp(8f),
            tag.bottom
        )
        // The 22dp glyph starts 13dp below the well top, so an 8dp overlap never reaches it.
        val glyphTop = tile.iconSlot.top + tile.iconBox.top + (tile.iconBox.height - tile.iconView.height) / 2
        assertTrue(
            "the badge never reaches the glyph",
            tile.iconSlot.top + tag.bottom <= glyphTop
        )
        assertTrue(
            "the badge is not a second focus stop",
            tag.importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_NO
        )
        assertTrue("the badge is not interactive", !tag.hasOnClickListeners())
    }

    @Test
    fun `the tools tab renders no Coming soon tile and every tile has an action`() {
        toolsTab { _, body ->
            val tiles = ToolsHubScreen.tiles(body)
            assertTrue("the hub renders tiles", tiles.isNotEmpty())
            val soon = tiles.filter { it.tool?.status == ToolStatus.SOON }
            assertTrue("no Coming soon tile in the hub: ${soon.map { it.tool?.id }}", soon.isEmpty())
            for (tile in tiles) {
                assertTrue("${tile.tool?.id} must do something", tile.hasOnClickListeners())
            }
            // Every cell in a row has the same width, so columns never look ragged.
            for (job in ToolJob.entries) {
                val card = ToolsHubScreen.cardTagged(body, job) as? ViewGroup ?: continue
                val widths = ToolsHubScreen.tiles(card).map { it.width }.toSet()
                assertEquals("one cell width per grid", 1, widths.size)
            }
        }
    }

    @Test
    fun `job headings are sentence case 16sp and never ALL CAPS`() {
        toolsTab { _, body ->
            val headers = (0 until body.childCount).mapNotNull { index ->
                ((body.getChildAt(index) as? ViewGroup)?.getChildAt(0) as? ViewGroup)
                    ?.getChildAt(0) as? TextView
            }
            val expected = ToolRegistry.jobs().map { app.getString(it.first.title) }
            assertEquals("one heading per job", expected, headers.map { it.text.toString() })
            for ((index, header) in headers.withIndex()) {
                val text = header.text.toString()
                assertEquals("the heading is not case-shifted", expected[index], text)
                if (Locale.getDefault().language == "en") {
                    assertNotEquals("a heading is never ALL CAPS", text.uppercase(Locale.ROOT), text)
                }
                val sp = header.textSize / scaledDensity
                assertTrue("$text is a 16sp heading, was $sp", sp >= 15.4f && sp <= 16.6f)
            }
        }
    }

    @Test
    fun `tool labels stay inside their cell at 100 and 130 percent`() {
        for (scale in listOf(1.0f, 1.3f)) {
            RuntimeEnvironment.setFontScale(scale)
            toolsTab { _, body ->
                val bad = mutableListOf<String>()
                for (tile in ToolsHubScreen.tiles(body)) {
                    val label = tile.labelView
                    val layout = label.layout
                    if (layout == null) {
                        bad += "${label.text}: never laid out"
                        continue
                    }
                    val avail = label.width - label.totalPaddingLeft - label.totalPaddingRight
                    val maxLines = if (label.resources.configuration.locales.get(0).language == "hi") 3 else 2
                    if (layout.lineCount !in 1..maxLines) {
                        bad += "${label.text}: ${layout.lineCount} lines (max $maxLines)"
                    }
                    for (line in 0 until layout.lineCount) {
                        // B4: no label is ever cut with "…", on any line.
                        if (layout.getEllipsisCount(line) != 0) {
                            bad += "${label.text}: ellipsized on line $line"
                        }
                        if (layout.getLineMax(line) > avail + 0.5f) {
                            bad += "${label.text}: line $line overflows ($avail)"
                        }
                    }
                    if (layout.height + label.totalPaddingTop + label.totalPaddingBottom > label.height + 1) {
                        bad += "${label.text}: clipped (${layout.height}px in ${label.height}px)"
                    }
                    val sp = label.textSize / scaledDensity
                    if (sp < 12.4f || sp > 13.6f) bad += "${label.text}: label ${sp}sp"
                }
                assertTrue(
                    "tile labels at ${scale}x on 360dp: ${bad.joinToString(" | ")}",
                    bad.isEmpty()
                )
            }
        }
    }
}

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h740dp-xhdpi")
class ToolsLookTest : ToolsLookBase()

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "hi-w360dp-h740dp-xhdpi")
class ToolsLookHindiTest : ToolsLookBase()

/**
 * 1.3.0 density: the first job is "Make it smaller" with Compress named, and one scroll brings
 * its grid into view without a cut label.
 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h780dp-xhdpi")
class ToolsDensityTest {

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        val repo = ScanRepository(app)
        LegacyAccessPrefs.setPro(app, false)
        LegacyAccessPrefs.setTestOverride(app, null)
        Prefs.clearRecentTools(app)
        DocFixtures.saved(repo, app, pages = 1, name = "Density doc")
        RuntimeEnvironment.setFontScale(1.0f)
    }

    @After
    fun tearDown() {
        RuntimeEnvironment.setFontScale(1.0f)
        LegacyAccessPrefs.setTestOverride(app, null)
    }

    @Test
    fun `the first tools screen starts with Make it smaller and names Compress`() {
        ActivityScenario.launch(ShellActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                shadowOf(Looper.getMainLooper()).idle()
                activity.findViewById<View>(R.id.swNavTools).performClick()
                shadowOf(Looper.getMainLooper()).idle()

                val root = (activity.findViewById<ViewGroup>(android.R.id.content)).getChildAt(0)
                val dm = activity.resources.displayMetrics
                val w = View.MeasureSpec.makeMeasureSpec(dm.widthPixels, View.MeasureSpec.EXACTLY)
                val h = View.MeasureSpec.makeMeasureSpec(dm.heightPixels, View.MeasureSpec.EXACTLY)
                repeat(2) { root.measure(w, h); root.layout(0, 0, dm.widthPixels, dm.heightPixels) }

                // The tab content stops where the bottom dock starts (780 - 100dp dock).
                val content = activity.findViewById<View>(R.id.swTabContent)
                val body = activity.findViewById<ViewGroup>(R.id.swToolsBody)
                assertEquals(
                    "the first grouped job leads",
                    ToolJob.SMALLER,
                    (body.getChildAt(0) as? ViewGroup)?.tag
                )
                val firstHeader = ((body.getChildAt(0) as ViewGroup).getChildAt(0) as ViewGroup)
                    .getChildAt(0) as TextView
                assertEquals(
                    app.getString(R.string.tools_job_smaller),
                    firstHeader.text.toString()
                )

                // One normal scroll down from the jobs brings the first group into view.
                var scrollParent = body.parent
                while (scrollParent != null && scrollParent !is android.widget.ScrollView) {
                    scrollParent = scrollParent.parent
                }
                val scroll = scrollParent as android.widget.ScrollView
                val compress = ToolsHubScreen.tiles(body).first { it.tool?.id == "compress" }
                val start = Rect(0, 0, compress.width, compress.height)
                (root as ViewGroup).offsetDescendantRectToMyCoords(compress, start)
                scroll.scrollTo(0, scroll.scrollY + start.top - content.top - 24)
                shadowOf(Looper.getMainLooper()).idle()
                repeat(2) { root.measure(w, h); root.layout(0, 0, dm.widthPixels, dm.heightPixels) }

                val visible = mutableListOf<String>()
                val bad = mutableListOf<String>()
                for (tile in ToolsHubScreen.tiles(body)) {
                    val rect = Rect(0, 0, tile.width, tile.height)
                    (root as ViewGroup).offsetDescendantRectToMyCoords(tile, rect)
                    if (rect.top >= content.top && rect.bottom <= content.bottom) {
                        visible += tile.tool?.id.orEmpty()
                    }
                    val label = tile.labelView
                    val layout = label.layout ?: continue
                    for (line in 0 until layout.lineCount) {
                        if (layout.getEllipsisCount(line) != 0) bad += "${label.text}: ellipsized"
                    }
                    if (layout.height + label.totalPaddingTop + label.totalPaddingBottom >
                        label.height + 1
                    ) {
                        bad += "${label.text}: clipped"
                    }
                }
                assertTrue(
                    "Compress and Resize are reachable in the first job after one scroll, saw " +
                        "${visible.joinToString(",")}; labels=${bad.joinToString(" | ")}",
                    visible.containsAll(listOf("compress", "resize"))
                )
                assertTrue("labels stay whole: ${bad.joinToString(" | ")}", bad.isEmpty())
            }
        }
    }
}
