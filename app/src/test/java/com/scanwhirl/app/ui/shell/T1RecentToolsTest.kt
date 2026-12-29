package com.scanwhirl.app.ui.shell

import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * T1 (1.3.0 look, restored): the Tools tab no longer repeats launched tools in a "Recent tools"
 * card. It caused a duplicate "Form photo" (once in Recent, once in Size) and the founder
 * rejected it. History is still recorded by the one launch choke point; it simply is not drawn
 * in the hub. Every catalogue tool is drawn exactly once, in its job's grid.
 *
 * These tests keep the parts that still matter and pin the absence of the rejected card:
 *  - a first-time Tools tab has no Recent card (and no placeholder);
 *  - A, B, A history reads A, B in storage and never doubles a hub tile;
 *  - the stored list stops at six, newest first, unknown ids are ignored;
 *  - a launch through a tile records it, and a Free person's Pro tool is gated and not recorded;
 *  - every catalogue tool is visible once with zero extra taps;
 *  - searching filters the tiles and hides empty groups (no Recent card returns);
 *  - EN and HI: the Recent heading is gone.
 */
abstract class T1RecentToolsBase {

    protected lateinit var app: Application

    protected val density: Float get() = app.resources.displayMetrics.density

    private val scaledDensity: Float get() = app.resources.displayMetrics.scaledDensity

    /** The rejected card's heading in this language ("Recent tools" / "हाल के काम"). */
    protected abstract val removedHeading: String

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        LegacyAccessPrefs.setPro(app, false)
        LegacyAccessPrefs.setTestOverride(app, false) // Free build: Pro tools are gated and badged
        Prefs.clearRecentTools(app)
        RuntimeEnvironment.setFontScale(1.0f)
    }

    @After
    fun tearDown() {
        RuntimeEnvironment.setFontScale(1.0f)
        LegacyAccessPrefs.setTestOverride(app, null)
        Prefs.clearRecentTools(app)
        ToolsHubScreen.catalogueSource = null
    }

    protected fun idle() = shadowOf(Looper.getMainLooper()).idle()

    protected fun dp(value: Float): Int = (value * density).toInt()

    protected fun shellRoot(activity: ShellActivity): ViewGroup =
        (activity.findViewById<ViewGroup>(android.R.id.content)).getChildAt(0) as ViewGroup

    protected fun layoutRoot(activity: ShellActivity) {
        val r = shellRoot(activity)
        val dm = activity.resources.displayMetrics
        val w = View.MeasureSpec.makeMeasureSpec(dm.widthPixels, View.MeasureSpec.EXACTLY)
        val h = View.MeasureSpec.makeMeasureSpec(dm.heightPixels, View.MeasureSpec.EXACTLY)
        repeat(2) {
            r.measure(w, h)
            r.layout(0, 0, dm.widthPixels, dm.heightPixels)
        }
    }

    /** Opens the Tools tab (a person taps Tools once) and lays it out. */
    protected fun toolsTab(block: (ShellActivity, ViewGroup) -> Unit) {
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

    protected fun recentCard(body: ViewGroup): View? =
        ToolsHubScreen.cardTagged(body, ToolsHubScreen.TAG_RECENT)

    protected fun headingOf(card: View): TextView =
        ((card as ViewGroup).getChildAt(0) as ViewGroup).getChildAt(0) as TextView

    protected fun allText(root: View): List<String> {
        val out = mutableListOf<String>()
        fun walk(v: View) {
            if (v is TextView) out += v.text?.toString().orEmpty()
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(root)
        return out
    }

    protected fun toolTile(body: ViewGroup, id: String): ToolTile? =
        ToolsHubScreen.tiles(body).firstOrNull { it.tool?.id == id }

    protected fun storeRawRecents(value: String) {
        app.getSharedPreferences("scanwhirl_prefs", android.content.Context.MODE_PRIVATE)
            .edit().putString(Prefs.KEY_RECENT_TOOLS, value).apply()
    }

    // ---- the rejected card --------------------------------------------------

    @Test
    fun `a first-time Tools tab has no Recent tools row`() {
        assertTrue("a fresh install has no recents", Prefs.recentTools(app).isEmpty())
        toolsTab { _, body ->
            assertNull("no Recent card before the first launch", recentCard(body))
            assertFalse(
                "no Recent heading placeholder: ${allText(body)}",
                allText(body).contains(removedHeading)
            )
            assertEquals(
                "the first grouped job leads when there are no recents",
                ToolJob.SMALLER,
                (body.getChildAt(0) as? ViewGroup)?.tag
            )
            assertNotEquals(
                "no unheaded student-jobs card",
                ToolsHubScreen.TAG_STUDENT_JOBS,
                (body.getChildAt(0) as? ViewGroup)?.tag
            )
        }
    }

    @Test
    fun `A then B then A reads A then B without doubling a tile`() {
        Prefs.recordRecentTool(app, "merge")
        Prefs.recordRecentTool(app, "compress")
        Prefs.recordRecentTool(app, "merge")
        assertEquals(
            "the most recent launch moves to the front and is never repeated",
            listOf("merge", "compress"),
            Prefs.recentTools(app)
        )
        toolsTab { _, body ->
            assertNull("history never draws a Recent card", recentCard(body))
            val ids = ToolsHubScreen.tiles(body).mapNotNull { it.tool?.id }
            assertEquals("each history tool is in the catalogue once", ids.size, ids.toSet().size)
            assertEquals("the history adds no duplicate of Merge", 1, ids.count { it == "merge" })
            assertEquals("the history adds no duplicate of Compress", 1, ids.count { it == "compress" })
        }
    }

    @Test
    fun `the list stops at six newest first`() {
        val launched = listOf(
            "compress", "merge", "split", "protect", "zip", "read_text", "folders"
        )
        for (id in launched) Prefs.recordRecentTool(app, id)
        val expected = launched.takeLast(Prefs.MAX_RECENT_TOOLS).reversed()
        assertEquals("six is the cap", 6, Prefs.MAX_RECENT_TOOLS)
        assertEquals("newest first, six kept", expected, Prefs.recentTools(app))
        toolsTab { _, body ->
            assertNull("the capped history draws no card", recentCard(body))
            // LAUNCH DECISION 29 Nov: a stored id for a merged/folded tool shows the one
            // surviving tile (Split -> Pages by range); no duplicate or hidden row.
            val shown = expected.mapNotNull { ToolRegistry.canonicalId(it) }.distinct()
            val ids = ToolsHubScreen.tiles(body).mapNotNull { it.tool?.id }
            assertEquals(
                "every canonical history tool is present",
                shown.toSet(),
                ids.filter { it in shown }.toSet()
            )
            assertEquals("no tile is repeated because of history", ids.size, ids.toSet().size)
        }
    }

    @Test
    fun `unknown ids and Coming-soon ids are ignored`() {
        // batch_rename is still SOON; organize_pages is now a real READY tool.
        storeRawRecents("no_such_tool,compress,batch_rename")
        assertEquals(
            "only a READY tool this build ships can be recent",
            listOf("compress"),
            Prefs.recentTools(app)
        )
        toolsTab { _, body ->
            assertNull("no dead Recent card is rendered", recentCard(body))
            assertEquals(
                "the hidden entry never becomes a tile",
                0,
                ToolsHubScreen.tiles(body).count { it.tool?.id in setOf("no_such_tool", "batch_rename") }
            )
        }
    }

    @Test
    fun `history never adds a second copy and search filters groups`() {
        Prefs.recordRecentTool(app, "merge")
        toolsTab { activity, body ->
            assertNull("the Recent card is gone before searching", recentCard(body))

            val search = activity.findViewById<android.widget.EditText>(R.id.swToolsSearch)
            search.setText("compress")
            idle()
            layoutRoot(activity)
            assertNull("search never opens a Recent card", recentCard(body))
            assertEquals(
                "only the job that holds a hit is drawn",
                listOf(app.getString(R.string.tools_job_smaller)),
                jobHeaders(body)
            )

            activity.findViewById<View>(R.id.swToolsClear).performClick()
            idle()
            layoutRoot(activity)
            assertNull("clearing search does not bring a Recent card back", recentCard(body))
            assertEquals(
                "the seven job cards are back",
                ToolRegistry.jobs().map { app.getString(it.first.title) },
                jobHeaders(body)
            )
        }
    }

    private fun jobHeaders(body: ViewGroup): List<String> =
        (0 until body.childCount).mapNotNull { index ->
            ((body.getChildAt(index) as? ViewGroup)?.getChildAt(0) as? ViewGroup)
                ?.getChildAt(0) as? TextView
        }.map { it.text.toString() }

    // ---- the one launch path ------------------------------------------------

    @Test
    fun `launching a tool from a job tile records it`() {
        toolsTab { activity, body ->
            val folders = toolTile(body, "folders")
            assertNotNull("Folders is a tile", folders)
            folders!!.performClick()
            idle()
            layoutRoot(activity)
            assertEquals(
                "the single launch choke point records a real launch",
                listOf("folders"),
                Prefs.recentTools(app)
            )
        }
    }

    @Test
    fun `a Free persons Pro tool is still gated and never recorded`() {
        toolsTab { activity, body ->
            // A visible Pro tool (Watermark) is still gated for a Free person.
            val watermark = toolTile(body, "watermark")
            assertNotNull("Watermark is a Pro tile", watermark)
            watermark!!.performClick()
            idle()
            assertTrue(
                "a Free tap on a Pro tool still opens the Pro screen",
                activity.findViewById<View>(R.id.swProScreen)?.isVisible == true
            )
            assertTrue(
                "a gated tool never ran, so it is never recent: ${Prefs.recentTools(app)}",
                Prefs.recentTools(app).isEmpty()
            )
            assertNull("no Recent card is built from a gated tap", recentCard(body))
        }
    }

    @Test
    fun `every catalogue tool is visible with zero extra taps`() {
        toolsTab { _, body ->
            val ready = ToolRegistry.all.filter { it.status == ToolStatus.READY }
            val tiles = ToolsHubScreen.tiles(body)
            assertEquals(
                "every READY tool is one tile on the first render",
                ready.map { it.id }.sorted(),
                tiles.mapNotNull { it.tool?.id }.sorted()
            )
            assertEquals("no tool is duplicated", tiles.size, tiles.mapNotNull { it.tool?.id }.toSet().size)
            val texts = allText(body)
            assertFalse(
                "no \"All N tools\" door wording",
                (1..50).any { n -> texts.any { it == app.getString(R.string.tools_job_all, n) } }
            )
            assertFalse(
                "no \"Show fewer\" door wording",
                texts.any { it == app.getString(R.string.tools_job_fewer) }
            )
            for (tile in tiles) {
                assertTrue("${tile.tool?.id} has one tap", tile.hasOnClickListeners())
                assertTrue(
                    "${tile.tool?.id} is a 48dp+ target (${tile.height / density}dp)",
                    tile.height >= dp(48f)
                )
            }
        }
    }

    /** The ShellActivity behind a tab body (for layout helpers in nested lambdas). */
    internal fun shellActivityOf(view: View): ShellActivity {
        var context = view.context
        while (context is android.content.ContextWrapper) {
            if (context is ShellActivity) return context
            context = context.baseContext
        }
        throw AssertionError("the Tools page is not inside the shell")
    }

    // ---- EN / HI ------------------------------------------------------------

    @Test
    fun `the Recent heading is gone in this language`() {
        Prefs.recordRecentTool(app, "merge")
        toolsTab { _, body ->
            assertFalse(
                "no \"$removedHeading\" heading anywhere: ${allText(body)}",
                allText(body).contains(removedHeading)
            )
            val first = headingOf(body.getChildAt(0) as ViewGroup)
            assertEquals(
                "the first job heading is the judged wording in this language",
                app.getString(ToolJob.SMALLER.title),
                first.text.toString()
            )
            val sp = first.textSize / scaledDensity
            assertTrue("the job heading is 16sp, was $sp", sp >= 15.4f && sp <= 16.6f)
        }
    }
}

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h740dp-xhdpi")
class T1RecentToolsTest : T1RecentToolsBase() {
    override val removedHeading: String = "Recent tools"
}

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "hi-w360dp-h740dp-xhdpi")
class T1RecentToolsHindiTest : T1RecentToolsBase() {
    // The Tools tab is "काम", so the rejected card read "हाल के काम".
    override val removedHeading: String = "हाल के काम"
}

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w320dp-h640dp-xhdpi")
class T1RecentToolsNarrowTest : T1RecentToolsBase() {
    override val removedHeading: String = "Recent tools"

    /**
     * The narrowest leg at the 1.3x cap: history still adds nothing, every tool keeps its one
     * tile and a real 48dp target, and every label is complete — no ellipsis, no clipped line.
     */
    @Test
    fun `history adds nothing and every tile stays whole on 320dp`() {
        RuntimeEnvironment.setFontScale(2.0f)
        val launched = listOf(
            "searchable_pdf", "add_text", "remove_metadata", "pdf_to_images", "batch_tools", "protect"
        )
        for (id in launched) Prefs.recordRecentTool(app, id)
        toolsTab { _, body ->
            assertNull("no Recent card at 320dp", recentCard(body))
            assertEquals(
                "the catalogue leads at 320dp",
                ToolJob.SMALLER,
                (body.getChildAt(0) as? ViewGroup)?.tag
            )

            val tiles = ToolsHubScreen.tiles(body)
            assertEquals(
                "all shipping tools stay visible",
                ToolRegistry.all.count { it.status != ToolStatus.SOON },
                tiles.size
            )
            for (tile in tiles) {
                assertTrue(
                    "${tile.tool?.id} keeps a 48dp target (${tile.height / density}dp)",
                    tile.height >= dp(48f)
                )
                assertEquals(
                    "${tile.tool?.id} keeps a TalkBack label",
                    app.getString(tile.tool!!.title),
                    tile.contentDescription.toString().substringBefore(", ")
                )
                val label = tile.labelView
                val layout = label.layout
                assertNotNull("${label.text} is laid out", layout)
                val maxLines = if (java.util.Locale.getDefault().language == "hi") 3 else 2
                assertTrue("${label.text} uses at most $maxLines lines", layout!!.lineCount in 1..maxLines)
                for (line in 0 until layout.lineCount) {
                    assertEquals(
                        "\"${label.text}\" is ellipsized at the 1.3x cap on 320dp",
                        0,
                        layout.getEllipsisCount(line)
                    )
                    assertTrue(
                        "\"${label.text}\" spills past its cell",
                        layout.getLineMax(line) <=
                            label.width - label.totalPaddingLeft - label.totalPaddingRight + 0.5f
                    )
                }
                assertTrue(
                    "\"${label.text}\" is clipped",
                    layout.height + label.totalPaddingTop + label.totalPaddingBottom <=
                        label.height + 1
                )
            }
        }
    }
}
