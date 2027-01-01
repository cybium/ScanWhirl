package com.scanwhirl.app.ui.shell

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.LocaleList
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.ui.kit.SwTool
import com.scanwhirl.app.ui.kit.SwType
import com.scanwhirl.app.ui.kit.ToolHost
import com.scanwhirl.app.ui.kit.ToolJob
import com.scanwhirl.app.ui.kit.ToolRegistry
import com.scanwhirl.app.ui.kit.ToolTile
import com.scanwhirl.app.ui.tools.IdCardActivity
import com.scanwhirl.app.ui.tools.ToolSetupActivity
import com.scanwhirl.app.ui.tools.form.FormReadyActivity
import com.scanwhirl.app.util.LegacyAccessPrefs
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.Locale
import kotlin.math.roundToInt

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "en-rIN-w412dp-h915dp-xhdpi")
class MuseToolsSearchFocusTest {
    private val app get() = ApplicationProvider.getApplicationContext<Application>()

    @After
    fun clearEntitlementOverride() {
        LegacyAccessPrefs.setTestOverride(app, null)
    }

    @Test
    fun `ranked aadhaar rows occupy the rail and ID dispatch still opens the real route`() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val host = RecordingHost(app)
            val hub = ToolsHubScreen(host, host)
            // A detached View delegates the label but cannot populate normal window-node flags.
            controller.get().setContentView(hub)
            val width = dp(host, 412)
            layout(hub, width)
            val browseJobs = jobs(hub)
            assertEquals(ToolRegistry.jobs().map { it.first }, browseJobs)
            val firstBrowse = requireNotNull(ToolsHubScreen.tiles(hub.body).firstOrNull())
            assertTrue("the original browse is still a grid", firstBrowse.width < width / 2)
            assertTrue(requireNotNull(ToolsHubScreen.gridColumns(hub.body)) > 1)

            hub.searchInput.setText("aadhaar")
            layout(hub, width)
            val rows = ToolsHubScreen.tiles(hub.body)
            assertEquals(listOf("id_card", "redact"), rows.map { it.tool?.id })
            assertEquals(listOf(ToolJob.NEW, ToolJob.PRIVATE), jobs(hub))
            assertNull("only search switches off the grid", ToolsHubScreen.gridColumns(hub.body))
            assertTrue("two relevant choices should not take up two browse cards",
                hub.body.height <= dp(host, 220))
            val idCard = rows.first()
            val hide = rows.last()
            assertEquals(SwType.bold(host), idCard.labelView.typeface)
            assertEquals(SwType.semibold(host), hide.labelView.typeface)
            for ((row, purpose) in listOf(
                idCard to R.string.tools_search_purpose_id_card,
                hide to R.string.tools_search_purpose_hide_info
            )) {
                assertAction(row, width)
                assertEquals(row.labelView, row.findViewById<TextView>(R.id.swToolLabel))
                assertTrue(row.contentDescription.toString().startsWith(row.labelView.text.toString()))
                assertTrue(row.contentDescription.toString().endsWith(host.getString(purpose)))
                assertTrue("the result is attached to the activity window", row.isAttachedToWindow)
                val info = requireNotNull(row.createAccessibilityNodeInfo())
                try {
                    assertEquals("android.widget.Button", info.className?.toString())
                    assertTrue("the attached framework node exposes click", info.isClickable)
                } finally {
                    info.recycle()
                }
            }
            assertTrue(idCard.performClick())
            assertEquals(IdCardActivity::class.java.name, host.opens.single().component?.className)

            hub.findViewById<View>(R.id.swToolsClear).performClick()
            layout(hub, width)
            assertEquals("", hub.searchInput.text.toString())
            assertEquals(browseJobs, jobs(hub))
            assertTrue(requireNotNull(ToolsHubScreen.gridColumns(hub.body)) > 1)
            assertEquals(firstBrowse.width, ToolsHubScreen.tiles(hub.body).first().width)
        }
    }

    @Test
    @Config(sdk = [24], qualifiers = "hi-rIN-w320dp-h568dp-xhdpi")
    fun `compact Hindi has one whole Split or extract action at large text`() {
        val settings = Configuration(app.resources.configuration).apply {
            setLocales(LocaleList(Locale.forLanguageTag("hi-IN")))
            fontScale = 2f
        }
        val host = RecordingHost(app.createConfigurationContext(settings))
        val hub = ToolsHubScreen(host, host)
        val width = dp(host, 320)
        for (query in listOf("split", "extract", "बाँटें", "पन्ने निकालें")) {
            hub.searchInput.setText(query)
            layout(hub, width)
            val rows = ToolsHubScreen.tiles(hub.body)
            val pages = rows.single { it.tool?.id == "pages_by_range" }
            assertEquals("बाँटें या निकालें", pages.labelView.text.toString())
            assertTrue(pages.contentDescription.toString().contains("चुने हुए पन्नों से PDF बनाएँ"))
            assertTrue(rows.none { it.tool?.id in setOf("split", "extract") })
            assertAction(pages, width)
            val visiblePurpose = requireNotNull(descendant(
                pages, host.getString(R.string.tools_search_purpose_split_extract)
            ))
            assertWhole(visiblePurpose)
        }

        hub.searchInput.setText("no-search-focus-match")
        layout(hub, width)
        assertTrue(ToolsHubScreen.tiles(hub.body).isEmpty())
        assertTrue(hub.findViewById<TextView>(R.id.swToolsEmpty).text.contains("no-search-focus-match"))
        assertTrue(requireNotNull(ToolsHubScreen.cardTagged(hub.body, ToolsHubScreen.TAG_CLEAR_EMPTY)).isClickable)
    }

    @Test
    fun `explicit passport queries open the preset without duplicating generic Form photo`() {
        val host = RecordingHost(app)
        val hub = ToolsHubScreen(host, host)
        val width = dp(host, 412)
        layout(hub, width)
        assertTrue(ToolsHubScreen.tiles(hub.body).none { it.tool?.id == "passport" })
        assertTrue(ToolsHubScreen.tiles(hub.body).any { it.tool?.id == "form_ready" })

        for (query in listOf("  PASSPORT  ", "passport photo", "पासपोर्ट", "पासपोर्ट फ़ोटो")) {
            hub.searchInput.setText(query)
            layout(hub, width)
            val hits = ToolsHubScreen.tiles(hub.body)
            val row = hits.first()
            assertEquals("passport", row.tool?.id)
            assertEquals(host.getString(R.string.form1_preset_passport), row.labelView.text.toString())
            assertTrue(hits.none { it.tool?.id == "form_ready" })
            assertEquals(1, hits.count { it.tool?.id == "passport" })
            assertAction(row, width)
            assertTrue(row.performClick())
            val launched = host.opens.last()
            assertEquals(FormReadyActivity::class.java.name, launched.component?.className)
            assertEquals(FormReadyActivity.PRESET_PASSPORT, launched.getStringExtra(FormReadyActivity.EXTRA_PRESET))
        }
        hub.searchInput.setText("passport")
        layout(hub, width)
        assertTrue("keep the distinct privacy action", ToolsHubScreen.tiles(hub.body).any { it.tool?.id == "redact" })
        hub.searchInput.setText("form")
        layout(hub, width)
        val generic = ToolsHubScreen.tiles(hub.body).single { it.tool?.id == "form_ready" }
        assertTrue(generic.performClick())
        assertNull("generic entry keeps ordinary Photo", host.opens.last().getStringExtra(FormReadyActivity.EXTRA_PRESET))

        // At compact width a genuine Hindi result is a whole actionable row, not a glyph hint.
        val hi = RecordingHost(app.createConfigurationContext(Configuration(app.resources.configuration).apply {
            setLocales(LocaleList(Locale.forLanguageTag("hi-IN")))
        }))
        val hiHub = ToolsHubScreen(hi, hi)
        hiHub.searchInput.setText("पासपोर्ट")
        layout(hiHub, dp(hi, 320))
        val hiRow = ToolsHubScreen.tiles(hiHub.body).first()
        assertEquals("passport", hiRow.tool?.id)
        assertEquals("पासपोर्ट फ़ोटो", hiRow.labelView.text.toString())
        assertAction(hiRow, dp(hi, 320))
    }

    @Test
    fun `passport heading names the bound preset and resets when picking ordinary photo`() {
        val intent = FormReadyActivity.intent(app)
            .putExtra(FormReadyActivity.EXTRA_PRESET, FormReadyActivity.PRESET_PASSPORT)
        Robolectric.buildActivity(FormReadyActivity::class.java, intent).setup().use { controller ->
            val a = controller.get()
            val title = a.findViewById<TextView>(R.id.formReadyTitle)
            assertEquals(a.getString(R.string.form1_preset_passport), title.text.toString())
            assertEquals(title.text.toString(), title.contentDescription.toString())
            assertEquals(FormReadyActivity.PRESET_PASSPORT, a.currentSpecIdForTest())
            assertEquals("413", a.findViewById<TextView>(R.id.formReadyWidth).text.toString())
            assertEquals("531", a.findViewById<TextView>(R.id.formReadyHeight).text.toString())
            assertTrue(a.findViewById<View>(R.id.formReadyDpi300).isSelected)
            val photo = a.findViewById<View>(R.id.formReadyPresetPhoto)
            assertTrue(photo.performClick())
            assertEquals(a.getString(R.string.form1_title), title.text.toString())
            assertEquals(title.text.toString(), title.contentDescription.toString())
            assertEquals("photo", a.currentSpecIdForTest())
            assertEquals("200", a.findViewById<TextView>(R.id.formReadyWidth).text.toString())
            assertEquals("230", a.findViewById<TextView>(R.id.formReadyHeight).text.toString())
            assertTrue(a.findViewById<View>(R.id.formReadyDpi200).isSelected)
        }
    }

    @Test
    fun `sign result is available with no entitlement prompt`() {
        LegacyAccessPrefs.setTestOverride(app, false)
        val host = RecordingHost(app)
        val hub = ToolsHubScreen(host, host)
        hub.searchInput.setText("sign")
        layout(hub, dp(host, 412))
        val sign = ToolsHubScreen.tiles(hub.body).single { it.tool?.id == "sign" }
        assertEquals(View.GONE, sign.proTag.visibility)
        assertTrue(!sign.contentDescription.toString().contains(host.getString(R.string.badge_pro)))
        assertTrue(sign.performClick())
        assertTrue(host.gated.isEmpty())
        assertEquals(listOf("sign"), host.activityRoutes)
    }

    @Test
    fun `returning to unfiltered tools reuses the grid and clears a real query`() {
        val host = RecordingHost(app)
        val hub = ToolsHubScreen(host, host)
        val first = ToolsHubScreen.tiles(hub.body).first()
        hub.clearSearch()
        assertTrue(first === ToolsHubScreen.tiles(hub.body).first())
        hub.searchInput.setText("merge")
        hub.clearSearch()
        assertTrue(hub.searchInput.text.isEmpty())
        assertTrue(ToolsHubScreen.tiles(hub.body).any { it.tool?.id == "compress" })
    }

    @Test
    fun `only the four familiar commands share recognizable artwork across the grid and search`() {
        LegacyAccessPrefs.setTestOverride(app, false)
        val host = RecordingHost(app)
        val hub = ToolsHubScreen(host, host)
        val width = dp(host, 412)
        val familiar = linkedMapOf(
            "merge" to R.drawable.ic_library_quick_merge,
            "compress" to R.drawable.ic_library_quick_compress,
            "sign" to R.drawable.ic_library_quick_sign,
            "protect" to R.drawable.ic_library_quick_protect
        )
        layout(hub, width)
        val browse = ToolsHubScreen.tiles(hub.body)
        val browseMasks = mutableMapOf<String, IntArray>()
        for ((id, art) in familiar) {
            val row = browse.single { it.tool?.id == id }
            // The catalogue no longer paints oversized empty wells. The distinctive
            // 32dp glyph must remain whole, and the enclosing command is the touch target.
            assertEquals(dp(host, 36), row.iconBox.width)
            assertEquals(dp(host, 36), row.iconBox.height)
            assertTrue("the compact glyph well still contains the artwork",
                row.iconBox.width >= row.iconView.width && row.iconBox.height >= row.iconView.height)
            assertTrue("whole command remains clickable and focusable", row.isClickable && row.isFocusable)
            assertTrue("whole command remains at least 48dp in both directions",
                minOf(row.width, row.height) >= dp(host, 48))
            assertWhole(row.labelView)
            browseMasks[id] = assertArtwork(row, art, glyphDp = 32)
            if (row.proTag.visibility == View.VISIBLE) {
                val pixels = Rect(0, 0, row.iconView.width, row.iconView.height)
                row.offsetDescendantRectToMyCoords(row.iconView, pixels)
                val badge = Rect(0, 0, row.proTag.width, row.proTag.height)
                row.offsetDescendantRectToMyCoords(row.proTag, badge)
                assertTrue("the Pro label stays fully above the familiar glyph", badge.bottom <= pixels.top)
            }
        }
        assertEquals("four distinct silhouettes, not one icon reused for four commands",
            familiar.size, browseMasks.values.map { it.contentHashCode() }.distinct().size)
        val split = browse.single { it.tool?.id == "pages_by_range" }
        assertArtwork(split, R.drawable.ic_sw_split_extract, glyphDp = 22)
        assertWhole(split.labelView)

        for ((id, art) in familiar) {
            hub.searchInput.setText(id)
            layout(hub, width)
            val hit = ToolsHubScreen.tiles(hub.body).single { it.tool?.id == id }
            assertAction(hit, width)
            assertEquals(dp(host, 40), hit.iconBox.width)
            assertEquals(dp(host, 40), hit.iconBox.height)
            assertArrayEquals("the same familiar drawing in browse and search",
                browseMasks.getValue(id), assertArtwork(hit, art, glyphDp = 32))
            assertEquals(host.getString(requireNotNull(hit.tool).title), hit.labelView.text.toString())
            when (id) {
                "merge", "compress" -> {
                    assertTrue(hit.performClick())
                    val intent = host.opens.last()
                    assertEquals(ToolSetupActivity::class.java.name, intent.component?.className)
                    assertEquals(id, ToolSetupActivity.toolIdOf(intent))
                }
                "sign" -> {
                    assertTrue(hit.performClick())
                    assertTrue(host.gated.isEmpty())
                    assertEquals(listOf("sign"), host.activityRoutes)
                }
            }
        }

        hub.searchInput.setText("extract")
        layout(hub, width)
        val ordinary = ToolsHubScreen.tiles(hub.body).single { it.tool?.id == "pages_by_range" }
        assertAction(ordinary, width)
        assertArtwork(ordinary, R.drawable.ic_sw_split_extract, glyphDp = 24)
        assertWhole(ordinary.labelView)
    }

    private fun assertArtwork(row: ToolTile, res: Int, glyphDp: Int): IntArray {
        val icon = row.iconView
        val width = dp(row.context, glyphDp)
        assertEquals("glyph width for ${row.tool?.id}", width, icon.width)
        assertEquals("glyph height for ${row.tool?.id}", width, icon.height)
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, icon.importantForAccessibility)
        val sample = ImageView(row.context).apply {
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setImageResource(res)
            imageTintList = icon.imageTintList
            val bound = View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY)
            measure(bound, bound)
            layout(0, 0, width, width)
        }
        val pixels = raster(icon)
        assertArrayEquals("actual tool keeps the intended drawing", raster(sample), pixels)
        val ink = Rect()
        for (y in 0 until width) for (x in 0 until width) {
            if ((pixels[y * width + x] ushr 24) >= 64) ink.union(x, y, x + 1, y + 1)
        }
        val floor = dp(row.context, if (glyphDp == 32) 24 else 12)
        assertTrue("the art isn't a tiny or empty mark: $ink", ink.width() >= floor && ink.height() >= floor)
        return pixels
    }

    private fun raster(icon: ImageView): IntArray {
        val w = icon.width
        val h = icon.height
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        try {
            icon.draw(Canvas(bitmap))
            return IntArray(w * h).also { bitmap.getPixels(it, 0, w, 0, 0, w, h) }
        } finally {
            bitmap.recycle()
        }
    }

    private fun jobs(hub: ToolsHubScreen) =
        (0 until hub.body.childCount).map { hub.body.getChildAt(it).tag }

    private fun layout(hub: ToolsHubScreen, width: Int) {
        hub.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        hub.layout(0, 0, width, hub.measuredHeight)
    }

    private fun assertAction(row: ToolTile, available: Int) {
        assertTrue(row.isEnabled && row.isClickable && row.isFocusable)
        assertTrue("the command fills the search rail", row.width >= available - dp(row.context, 34))
        assertTrue("at least 48dp both ways", minOf(row.width, row.height) >= dp(row.context, 48))
        assertWhole(row.labelView)
    }

    private fun assertWhole(label: TextView) {
        val layout = requireNotNull(label.layout)
        assertEquals(label.text.length, layout.getLineEnd(layout.lineCount - 1))
        assertTrue((0 until layout.lineCount).all { layout.getEllipsisCount(it) == 0 })
        assertTrue(layout.height + label.totalPaddingTop + label.totalPaddingBottom <= label.height + 1)
    }

    private fun descendant(node: View, text: String): TextView? {
        if (node is TextView && node.text.toString() == text) return node
        if (node is ViewGroup) for (index in 0 until node.childCount) {
            descendant(node.getChildAt(index), text)?.let { return it }
        }
        return null
    }

    private fun dp(context: Context, value: Int) =
        (context.resources.displayMetrics.density * value).roundToInt()

    private class RecordingHost(context: Context) : ContextWrapper(context), ToolHost {
        val opens = mutableListOf<Intent>()
        val gated = mutableListOf<String>()
        override fun startActivity(intent: Intent) { opens += intent }
        override fun open(tool: SwTool) = error("Unexpected fallback: ${tool.id}")
        // A ContextWrapper cannot open the Sign picker. StampToolWiringTest exercises that Activity.
        val activityRoutes = mutableListOf<String>()
        override fun comingSoon(tool: SwTool) {
            check(tool.id == "sign" && tool.status == com.scanwhirl.app.ui.kit.ToolStatus.READY)
            activityRoutes += tool.id
        }
        override fun proGate(tool: SwTool): Boolean {
            gated += tool.id
            return true
        }
    }
}
