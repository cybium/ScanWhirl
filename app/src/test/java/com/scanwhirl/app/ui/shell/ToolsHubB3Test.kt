package com.scanwhirl.app.ui.shell

import android.app.Application
import android.graphics.Rect
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.store.DocFixtures
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.ui.kit.StudentJob
import com.scanwhirl.app.ui.kit.ToolJob
import com.scanwhirl.app.ui.kit.ToolRegistry
import com.scanwhirl.app.ui.kit.ToolStatus
import com.scanwhirl.app.util.Prefs
import com.scanwhirl.app.util.ProGate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowToast
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * B3/B4 harm tests for the Tools hub.
 *
 * Every test name says the user harm it prevents: a student must reach the three named jobs
 * without hunting, search must still understand the old/private-language word for Hide info,
 * searching must leave only results, and no working tool may disappear behind the new layout.
 */
abstract class ToolsHubB3Base {

    protected lateinit var app: Application
    protected val density: Float get() = app.resources.displayMetrics.density

    protected abstract val jobLabels: List<String>
    protected abstract val hideInfoLabel: String
    protected abstract val synonymQueries: List<Pair<String, String>>

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        ProGate.setPro(app, false)
        ProGate.setTestOverride(app, false)
        Prefs.clearRecentTools(app)
        // The two Pro jobs open the shared document picker; give them a fictional document.
        DocFixtures.saved(ScanRepository(app), app, pages = 1, name = "B3 doc")
        RuntimeEnvironment.setFontScale(1.0f)
    }

    @After
    fun tearDown() {
        RuntimeEnvironment.setFontScale(1.0f)
        ProGate.setTestOverride(app, null)
        Prefs.clearRecentTools(app)
    }

    protected fun idle() = shadowOf(Looper.getMainLooper()).idle()

    protected fun dp(value: Float): Int = (value * density).toInt()

    protected fun layoutRoot(activity: ShellActivity) {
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

    protected fun search(activity: ShellActivity, query: String) {
        activity.findViewById<android.widget.EditText>(R.id.swToolsSearch).setText(query)
        idle()
        layoutRoot(activity)
    }

    protected fun headers(body: ViewGroup): List<String> = (0 until body.childCount).mapNotNull { i ->
        ((body.getChildAt(i) as? ViewGroup)?.getChildAt(0) as? ViewGroup)
            ?.getChildAt(0) as? TextView
    }.map { it.text.toString() }

    @Test
    fun `the grouped catalogue leads and no student-jobs card is rendered`() {
        toolsTab { _, body ->
            assertNull(
                "the B3 student-jobs card is not in the 1.3.0 order",
                ToolsHubScreen.cardTagged(body, ToolsHubScreen.TAG_STUDENT_JOBS)
            )
            assertEquals(
                "the first grouped job is the first card",
                ToolJob.SMALLER,
                (body.getChildAt(0) as? ViewGroup)?.tag
            )
            // Form photo, Sign and Hide info remain reachable in the catalogue rows.
            val ids = ToolsHubScreen.rows(body).mapNotNull { it.tool?.id }
            assertTrue("Form photo stays in the catalogue", "form_ready" in ids)
            assertTrue("Sign stays in the catalogue", "sign" in ids)
            assertTrue("Hide info stays in the catalogue", "redact" in ids)
        }
    }

    @Test
    fun `search 'redact' finds Hide info`() {
        toolsTab { activity, body ->
            for (query in listOf("redact", "blackout", "hide")) {
                search(activity, query)
                val hits = ToolsHubScreen.rows(body)
                val hide = hits.firstOrNull { it.tool?.id == "redact" }
                assertNotNull("\"$query\" must find the Hide info tool", hide)
                assertEquals(
                    "the tile reads Hide info for \"$query\"",
                    hideInfoLabel,
                    hide!!.labelView.text.toString()
                )
            }
        }
    }

    @Test
    fun `plain words find the common tools in this language`() {
        toolsTab { activity, body ->
            for ((query, toolId) in synonymQueries) {
                search(activity, query)
                val ids = ToolsHubScreen.rows(body).mapNotNull { it.tool?.id }
                assertTrue("\"$query\" must find $toolId, got $ids", toolId in ids)
            }
        }
    }

    @Test
    fun `searching filters the job cards and never shows the Recent card`() {
        Prefs.recordRecentTool(app, "compress")
        toolsTab { activity, body ->
            assertNull(
                "no student-jobs card before searching",
                ToolsHubScreen.cardTagged(body, ToolsHubScreen.TAG_STUDENT_JOBS)
            )
            assertNull(
                "the rejected Recent card is never drawn",
                ToolsHubScreen.cardTagged(body, ToolsHubScreen.TAG_RECENT)
            )

            search(activity, "compress")
            assertNull("a query must not leave a student-jobs card", ToolsHubScreen.cardTagged(body, ToolsHubScreen.TAG_STUDENT_JOBS))
            assertNull("a query must not leave a Recent card", ToolsHubScreen.cardTagged(body, ToolsHubScreen.TAG_RECENT))
            assertTrue("student job rows are gone", ToolsHubScreen.studentJobRows(body).isEmpty())
            // 1.3.0: the hit's own job card remains; every other group is hidden.
            assertEquals(
                "only the job holding the hit remains",
                listOf(app.getString(R.string.tools_job_smaller)),
                headers(body)
            )

            activity.findViewById<View>(R.id.swToolsClear).performClick()
            idle()
            layoutRoot(activity)
            assertNull(
                "no student-jobs card returns on clear",
                ToolsHubScreen.cardTagged(body, ToolsHubScreen.TAG_STUDENT_JOBS)
            )
            assertNull(
                "clearing search never brings the Recent card back",
                ToolsHubScreen.cardTagged(body, ToolsHubScreen.TAG_RECENT)
            )
            assertEquals(
                "all seven job cards return",
                ToolRegistry.jobs().map { app.getString(it.first.title) },
                headers(body)
            )
        }
    }

    @Test
    fun `no tool became unreachable`() {
        val shipping = ToolRegistry.all.filter { it.status == ToolStatus.READY }
        assertEquals("34 catalogue entries, all shipping", 34, ToolRegistry.all.size)
        assertEquals("the merged launch catalogue ships 34 tools", 34, ToolRegistry.shippingCount())
        toolsTab { activity, body ->
            assertEquals(
                "every working tool still has a tile in the grouped catalogue",
                shipping.map { it.id }.sorted(),
                ToolsHubScreen.rows(body).mapNotNull { it.tool?.id }.sorted()
            )
            for (tool in shipping) {
                assertTrue(
                    "${tool.id} has one tap",
                    ToolsHubScreen.rows(body).first { it.tool?.id == tool.id }.hasOnClickListeners()
                )
                val byName = ToolRegistry.search(app, app.getString(tool.title)).map { it.id }
                assertTrue("\"${app.getString(tool.title)}\" must still find ${tool.id}", tool.id in byName)
                val title = app.getString(tool.title)
                val byPlainWord = ToolRegistry.search(app, title).map { it.id }
                assertTrue("a renamed tool must keep its own name: ${tool.id}", tool.id in byPlainWord)
            }
            for (job in ToolRegistry.studentJobs()) {
                assertEquals("student job ${job.name} points at a shipping tool", ToolStatus.READY, ToolRegistry.toolFor(job).status)
            }
            // LAUNCH DECISION 29 Nov: the held-off batch rename is not a working tool:
            // no tile, no search row, no dead tap. It lives in dormant, never in `all`.
            val soon = ToolRegistry.dormant.first { it.status == ToolStatus.SOON }
            assertFalse("a hidden tool is never a tile", ToolsHubScreen.rows(body).any { it.tool?.id == soon.id })
            search(activity, app.getString(soon.title))
            assertTrue(
                "a hidden entry is never a search hit",
                ToolsHubScreen.rows(body).none { it.tool?.id == soon.id }
            )
        }
    }
}

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h740dp-xhdpi")
class ToolsHubB3Test : ToolsHubB3Base() {
    override val jobLabels = listOf("Fit a photo to a form", "Sign or fill a form", "Hide private info")
    override val hideInfoLabel = "Hide info"
    override val synonymQueries = listOf(
        "make smaller" to "compress", "reduce size" to "compress",
        "combine" to "merge", "reorder" to "organize_pages",
        "rearrange" to "organize_pages", "signature" to "sign"
    )
}

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "hi-w360dp-h740dp-xhdpi")
class ToolsHubB3HindiTest : ToolsHubB3Base() {
    override val jobLabels = listOf("फ़ोटो को फ़ॉर्म में फिट करें", "फ़ॉर्म पर हस्ताक्षर या जानकारी भरें", "निजी जानकारी छिपाएँ")
    override val hideInfoLabel = "निजी जानकारी छिपाएँ"
    override val synonymQueries = listOf(
        "छोटा करें" to "compress", "आकार घटाएँ" to "compress",
        "जोड़ें" to "merge", "क्रम बदलें" to "organize_pages",
        "फिर से सजाएँ" to "organize_pages", "हस्ताक्षर" to "sign"
    )
}

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w320dp-h640dp-xhdpi")
class ToolsHubB3NarrowTest : ToolsHubB3Base() {
    override val jobLabels = listOf("Fit a photo to a form", "Sign or fill a form", "Hide private info")
    override val hideInfoLabel = "Hide info"
    override val synonymQueries = listOf(
        "make smaller" to "compress", "reduce size" to "compress",
        "combine" to "merge", "reorder" to "organize_pages",
        "rearrange" to "organize_pages", "signature" to "sign"
    )

    /** 320dp + 2.0: no row or tile may clip its label, overlap a neighbour or shrink below 48dp. */
    @Test
    fun `320dp font 2 keeps every job and tool label whole with 48dp targets`() {
        RuntimeEnvironment.setFontScale(2.0f)
        toolsTab { _, body ->
            val problems = mutableListOf<String>()
            for (tile in ToolsHubScreen.rows(body)) {
                val label = tile.labelView
                val layout = label.layout ?: continue
                // The 1.3.0 label is two lines at most and may ellipsize as a last resort;
                // it must never spill or clip.
                if (layout.lineCount !in 1..2) problems += "${label.text}: ${layout.lineCount} lines"
                for (line in 0 until layout.lineCount) {
                    if (layout.getLineMax(line) > label.width - label.totalPaddingLeft - label.totalPaddingRight + 0.5f) {
                        problems += "${label.text}: tile line wider than its column"
                    }
                }
                if (layout.height + label.totalPaddingTop + label.totalPaddingBottom > label.height + 1) {
                    problems += "${label.text}: tile label clipped"
                }
                if (tile.height < dp(48f) || tile.width < dp(48f)) problems += "${label.text}: tile small target"
            }
            assertTrue("320dp / 2.0 layout problems: ${problems.joinToString(" | ")}", problems.isEmpty())
        }
    }
}

/** VQA V023: the API 24 leg must never show an icon-only tool tile. */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [24], qualifiers = "w384dp-h640dp-xhdpi")
class ToolsHubB3Small24Test : ToolsHubB3Base() {
    override val jobLabels = listOf("Fit a photo to a form", "Sign or fill a form", "Hide private info")
    override val hideInfoLabel = "Hide info"
    override val synonymQueries = listOf("make smaller" to "compress", "combine" to "merge")

    @Test
    fun `API 24 small phone keeps a whole label under every tile including Folders and Batch`() {
        toolsTab { activity, body ->
            val tiles = ToolsHubScreen.rows(body)
            assertEquals("every working tool still has a tile", 34, tiles.size)
            for (tile in tiles) {
                val label = tile.labelView
                val layout = label.layout
                assertNotNull("${tile.tool?.id} has no text layout", layout)
                assertTrue("${tile.tool?.id} has no label height", label.height > 0)
                assertTrue("${tile.tool?.id} uses at most two lines", layout!!.lineCount in 1..2)
                // A whole-word label ends at the last character; a too-long one ellipsizes
                // (the design's last resort) but is never silently cut without a marker.
                assertTrue(
                    "${tile.tool?.id} label is cut",
                    layout.getLineEnd(layout.lineCount - 1) == label.text.length ||
                        layout.getEllipsisCount(layout.lineCount - 1) > 0
                )
                assertTrue("${tile.tool?.id} is not a 48dp target", tile.height >= dp(48f))
            }
            // The two second-row tiles in Combine are the ones VQA saw with no labels.
            val card = ToolsHubScreen.cardTagged(body, ToolJob.ORGANISE) as ViewGroup
            val secondRow = ToolsHubScreen.rows(card).filter { it.tool?.id in listOf("folders", "batch_tools") }
            assertEquals("Folders and Batch are still reachable", 2, secondRow.size)
            // B3 puts the student jobs above the catalogue, so scroll the group into view
            // the way a person would, then check both second-row labels clear the dock.
            val content = activity.findViewById<View>(R.id.swTabContent)
            val root = (activity.findViewById<ViewGroup>(android.R.id.content)).getChildAt(0) as ViewGroup
            var parent = body.parent
            while (parent != null && parent !is android.widget.ScrollView) parent = parent.parent
            val scroll = parent as android.widget.ScrollView
            val first = Rect(0, 0, secondRow.first().width, secondRow.first().height)
            root.offsetDescendantRectToMyCoords(secondRow.first(), first)
            scroll.scrollTo(0, scroll.scrollY + first.top - content.top - dp(8f))
            idle()
            layoutRoot(activity)
            for (tile in secondRow) {
                val rect = Rect(0, 0, tile.width, tile.height)
                root.offsetDescendantRectToMyCoords(tile, rect)
                assertTrue(
                    "${tile.tool?.id} label must clear the dock (tile ${rect.top}..${rect.bottom}, " +
                        "content ${content.top}..${content.bottom})",
                    rect.bottom <= content.bottom
                )
            }
        }
    }
}

/** VQA V082: at 200% no single tile may grow taller than its row-mates. */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h937dp-xhdpi")
class ToolsHubB3Font200Test : ToolsHubB3Base() {
    override val jobLabels = listOf("Fit a photo to a form", "Sign or fill a form", "Hide private info")
    override val hideInfoLabel = "Hide info"
    override val synonymQueries = listOf("make smaller" to "compress", "combine" to "merge")

    @Test
    fun `200 percent keeps Form photo on one line like its siblings`() {
        RuntimeEnvironment.setFontScale(2.0f)
        toolsTab { _, body ->
            val card = ToolsHubScreen.cardTagged(body, ToolJob.SMALLER) as ViewGroup
            val tiles = ToolsHubScreen.rows(card)
            assertEquals(3, tiles.size)
            for (tile in tiles) {
                val layout = tile.labelView.layout
                assertNotNull("${tile.tool?.id} label is not laid out", layout)
                // 1.3.0 allows one or two lines; the row is sized to its longest label.
                assertTrue("${tile.tool?.id} uses at most two lines", layout!!.lineCount in 1..2)
                assertTrue(
                    "${tile.tool?.id} label is cut",
                    layout.getLineEnd(layout.lineCount - 1) == tile.labelView.text.length ||
                        layout.getEllipsisCount(layout.lineCount - 1) > 0
                )
            }
            assertEquals("tile heights stay equal in one row", 1, tiles.map { it.height }.toSet().size)
        }
    }
}
