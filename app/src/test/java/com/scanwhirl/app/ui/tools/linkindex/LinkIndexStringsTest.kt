package com.scanwhirl.app.ui.tools.linkindex

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Link index must stay unlocked and localized. */
class LinkIndexStringsTest {

    private fun text(dir: String): String =
        File("src/main/res/$dir/strings_lx.xml").readText(Charsets.UTF_8)

    private fun value(dir: String, key: String): String {
        val xml = text(dir)
        val match = Regex("<string\\s+name=\"$key\"[^>]*>(.*?)</string>", RegexOption.DOT_MATCHES_ALL)
            .find(xml) ?: error("$key is missing from $dir/strings_lx.xml")
        return match.groupValues[1].trim().replace("\\'", "'")
    }

    @Test
    fun `no visible Link index string contains a brace`() {
        for (dir in listOf("values", "values-hi")) {
            val values = Regex("<string[^>]*>(.*?)</string>", RegexOption.DOT_MATCHES_ALL)
                .findAll(text(dir)).map { it.groupValues[1] }.toList()
            assertTrue("$dir has strings", values.isNotEmpty())
            val braces = values.filter { it.contains('{') || it.contains('}') }
            assertTrue("literal template token left in $dir: $braces", braces.isEmpty())
        }
    }

    @Test
    fun `neither locale exposes a trial or purchase prompt`() {
        for (dir in listOf("values", "values-hi")) {
            val keys = Regex("name=\"(lx_[^\"]+)\"").findAll(text(dir)).map { it.groupValues[1] }
            assertTrue("$dir must define Link index resources", keys.any())
            val forbidden = listOf("lx_trial", "lx_pro_", "lx_try_free", "lx_price", "lx_purchase")
            val gated = keys.filter { key -> forbidden.any { key.startsWith(it) } }.toList()
            assertTrue("Gated resources in $dir: $gated", gated.isEmpty())
        }
    }

    @Test
    fun `copy diet rows for LX are applied`() {
        assertEquals("Select contents", value("values", "lx_choose_pages"))
        assertEquals("Match title", value("values", "lx_calibrate"))
        assertEquals("Match a title to its PDF page", value("values", "lx_calibrate_hint"))
        assertEquals("Confirm suggested links", value("values", "lx_suggestions"))
        assertEquals("Create copy", value("values", "lx_create"))
        assertEquals("%1\$d links · %2\$d bookmarks", value("values", "lx_result"))
        assertEquals("Original kept", value("values", "lx_original_kept"))
        assertEquals("Read this page's text first", value("values", "lx_no_geometry"))
        assertTrue("selected count is a plural", text("values").contains("<plurals name=\"lx_pages_selected\""))
        assertTrue("skipped count is a plural", text("values").contains("<plurals name=\"lx_skipped\""))
    }

    @Test
    fun `both locales format the link and bookmark counts`() {
        for ((dir, expected) in mapOf("values" to "2 links · 3 bookmarks", "values-hi" to "2 लिंक · 3 बुकमार्क")) {
            assertEquals(expected, String.format(java.util.Locale.ROOT, value(dir, "lx_result"), 2, 3))
            assertFalse(value(dir, "lx_create").isBlank())
            assertFalse(value(dir, "lx_original_kept").isBlank())
        }
    }
}
