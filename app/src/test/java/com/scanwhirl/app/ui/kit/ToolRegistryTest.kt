package com.scanwhirl.app.ui.kit

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.ui.tools.ToolLaunch
import com.scanwhirl.app.ui.tools.form.FormReadyActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.Shadows.shadowOf
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * v2 UI: 03_tools_hub — every tool in 70_APP_DESIGN.md §3 is registered once,
 * with a group, an icon, a free/pro flag, a status and a launch action.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class ToolRegistryTest {

    @Test
    fun `word is not a password suffix and valid password searches remain`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        fun ids(q: String) = ToolRegistry.search(app, q).map { it.id }
        assertEquals(listOf("to_word"), ids("WORD"))
        assertTrue(ids("passw").containsAll(listOf("protect", "unlock")))
        assertTrue(ids("पासपोर्ट").contains("form_ready"))
        assertTrue(ids("reduce-size").contains("compress"))
        assertTrue(ids("   ! ").isEmpty())
    }

    @Test
    fun `organize pages routes to its real viewer and the merged pages tool is live`() {
        // LAUNCH DECISION 29 Nov: Batch rename is not in this launch. It stays in the code
        // (ToolRegistry.dormant) but has no tile, no Soon badge and no search result.
        assertTrue(
            "batch rename must not be a visible catalogue entry",
            ToolRegistry.all.none { it.id == "batch_rename" }
        )
        assertEquals(
            "the dormant batch rename code is still defined and still flagged off",
            ToolStatus.SOON,
            ToolRegistry.dormant.single { it.id == "batch_rename" }.status
        )
        assertEquals(ToolStatus.READY, ToolRegistry.byId("organize_pages")?.status)
        // LAUNCH DECISION 29 Nov: Split + Extract are one visible tool with two outcomes.
        assertEquals(ToolStatus.READY, ToolRegistry.byId("pages_by_range")?.status)
        for (id in listOf("pages_by_range", "split", "extract")) {
            assertNotNull("the old $id door still resolves for old intents", ToolRegistry.byId(id))
        }
        assertEquals(ToolStatus.READY, ToolRegistry.byId("insert_pages")?.status)
        assertNull("Mask Aadhaar folded into Redact's Find", ToolRegistry.byId("mask_aadhaar"))
        assertNull("Hindi is a language choice, not a tile", ToolRegistry.byId("hindi_text"))
        assertEquals(ToolStatus.READY, ToolRegistry.byId("redact")?.status)
    }

    @Test
    fun `old names and synonyms find the merged tools`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        fun ids(query: String) = ToolRegistry.search(app, query).map { it.id }
        assertTrue(
            "searching Split still finds the one Pages by range tool",
            ids("split").contains("pages_by_range")
        )
        assertTrue(
            "searching Extract still finds the one Pages by range tool",
            ids("extract").contains("pages_by_range")
        )
        assertTrue(
            "searching Passport finds Form photo, where the preset now lives",
            ids("passport").contains("form_ready")
        )
        assertTrue(
            "searching Add pages finds the Organize screen's own action",
            ids("add pages").contains("organize_pages")
        )
        assertTrue(
            "the held-off batch rename is never a synonym hit",
            ids("rename").none { it == "batch_rename" }
        )
    }

    @Test
    fun `searching OCR lands on Read text before Text PDF`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val ids = ToolRegistry.search(app, "ocr").map { it.id }
        assertTrue("the old acronym still finds both text tools: $ids", "searchable_pdf" in ids)
        assertEquals("the habit lands on Read text first", "read_text", ids.first())
    }

    @Test
    fun `See all reports zero restricted tools`() {
        assertEquals(0, ToolRegistry.proCount())
    }

    // LAUNCH DECISION 29 Nov: the visible catalogue is 34 entries: Batch rename is held off,
    // Split + Extract are one "Pages by range" tool, Passport is a Form photo preset and Add
    // pages is an Organize action. Every capability stays; the duplicate entries do not.
    @Test
    fun `catalogue holds every tool once`() {
        assertEquals(34, ToolRegistry.all.size)
        assertEquals(34, ToolRegistry.all.count { it.status == ToolStatus.READY })
        assertEquals(0, ToolRegistry.all.count { it.status == ToolStatus.SOON })
        assertEquals(
            "duplicate tool ids",
            ToolRegistry.all.size,
            ToolRegistry.all.map { it.id }.toSet().size
        )
    }

    @Test
    fun `all catalogue entries are unlocked`() {
        assertEquals(0, ToolRegistry.all.count { it.pro })
    }

    @Test
    fun `every READY tool has a visible icon`() {
        val app = androidx.test.core.app.ApplicationProvider
            .getApplicationContext<android.app.Application>()
        for (tool in ToolRegistry.all.filter { it.status == ToolStatus.READY }) {
            val drawable = app.getDrawable(tool.icon)
            assertNotNull("${tool.id} has no drawable", drawable)
            val bitmap = android.graphics.Bitmap.createBitmap(
                48, 48, android.graphics.Bitmap.Config.ARGB_8888
            )
            val canvas = android.graphics.Canvas(bitmap)
            drawable!!.setBounds(0, 0, 48, 48)
            drawable.draw(canvas)
            var visible = false
            outer@ for (x in 0 until 48) {
                for (y in 0 until 48) {
                    if (bitmap.getPixel(x, y) ushr 24 != 0) {
                        visible = true
                        break@outer
                    }
                }
            }
            assertTrue("${tool.id} (${tool.title}) draws an empty icon", visible)
        }
    }

    @Test
    fun `every tool has a title, an icon and a group`() {
        for (tool in ToolRegistry.all) {
            assertTrue("${tool.id} has a title", tool.title != 0)
            assertTrue("${tool.id} has an icon", tool.icon != 0)
            assertNotNull("${tool.id} has a group", tool.group)
            assertTrue("${tool.id} has keywords", tool.keywords.isNotBlank())
        }
    }

    @Test
    fun `every Soon tool explains itself in one line`() {
        for (tool in ToolRegistry.all.filter { it.status == ToolStatus.SOON }) {
            assertNotNull("${tool.id} needs a coming-soon note", tool.soonNote)
        }
    }

    @Test
    fun `every tile launches something - no dead taps`() {
        val host = RecordingHost()
        for (tool in ToolRegistry.all) {
            host.events.clear()
            tool.launch(host, tool)
            assertTrue(
                "${tool.id} (${tool.status}) is a dead tap",
                host.events.isNotEmpty()
            )
        }
    }

    @Test
    fun `Soon tools open the Coming soon sheet`() {
        val host = RecordingHost()
        val soon = ToolRegistry.all.filter { it.status == ToolStatus.SOON }
        // v2 UI: 03_tools_hub - every catalogue tool ships now; the loop still guards any future
        // Soon entry so it can never become a dead tap.
        for (tool in soon) {
            host.events.clear()
            tool.launch(host, tool)
            assertEquals(listOf("soon:${tool.id}"), host.events)
        }
    }

    @Test
    fun `search finds tools by title and by keyword`() {
        assertTrue(ToolRegistry.search("sign").any { it.id == "sign" })
        assertTrue("'smaller' must find Compress", ToolRegistry.search("smaller").any { it.id == "compress" })
        assertTrue(ToolRegistry.search("छोटा").any { it.id == "compress" })
        assertTrue(ToolRegistry.search("").isEmpty())
    }

    @Test
    fun `groups are in catalogue order and non-empty`() {
        assertEquals(ToolGroup.entries, ToolRegistry.all.map { it.group }.distinct())
        for (group in ToolGroup.entries) {
            assertTrue("$group is empty", ToolRegistry.byGroup(group).isNotEmpty())
        }
    }

    @Test
    fun `search ranks title matches before keyword matches`() {
        val app = androidx.test.core.app.ApplicationProvider
            .getApplicationContext<android.app.Application>()
        fun ids(q: String) = ToolRegistry.search(app, q).map { it.id }

        assertEquals("a title starts-with wins", "read_text", ids("read").first())
        assertEquals("Sign is the Sign tool", "sign", ids("sign").first())
        assertEquals("a PDF title starts-with wins (PDF to JPG)", "pdf_to_images", ids("pdf").first())
        assertEquals("keyword 'smaller' finds Compress", "compress", ids("small").first())
        assertTrue("a keyword substring still matches", ids("scan").contains("scan"))
    }

    @Test
    fun `form ready is a free Size-it tool reachable from search and Quick tools`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val tool = requireNotNull(ToolRegistry.byId("form_ready"))
        assertEquals(ToolStatus.READY, tool.status)
        assertEquals("Form ready must stay unlocked", false, tool.pro)
        assertEquals(ToolGroup.OPTIMIZE, tool.group)
        assertEquals(ToolJob.SMALLER, ToolRegistry.jobOf(tool))
        assertTrue("Tools search finds it", ToolRegistry.search(app, "form").any { it.id == "form_ready" })
        assertTrue(
            "Hindi Tools search finds it",
            ToolRegistry.search(app, "हस्ताक्षर").any { it.id == "form_ready" }
        )
        assertTrue(
            "a READY tool is eligible for Quick tools",
            ToolRegistry.all.any { it.status == ToolStatus.READY && it.id == "form_ready" }
        )

        ToolLaunch.start(app, "form_ready")
        val started = requireNotNull(shadowOf(app).nextStartedActivity) { "the tile launched nothing" }
        assertEquals(FormReadyActivity::class.java.name, started.component?.className)
    }

    private class RecordingHost : ToolHost {
        val events = mutableListOf<String>()
        override fun open(tool: SwTool) {
            events += "open:${tool.id}"
        }

        override fun comingSoon(tool: SwTool) {
            events += "soon:${tool.id}"
        }
    }
}
