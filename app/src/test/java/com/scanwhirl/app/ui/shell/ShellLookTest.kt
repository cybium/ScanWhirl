package com.scanwhirl.app.ui.shell

import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.store.DocFixtures
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.util.LegacyAccessPrefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * v2 UI: 01_home_A / 03_tools_hub / 04_vault / 06_pro — the shell's look on a
 * 360dp phone: six equal quick columns, two-line tool labels, one tag per tile,
 * the real brand mark and the nav glyphs.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-xhdpi")
class ShellLookTest {

    private lateinit var app: Application
    private lateinit var repo: ScanRepository

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        repo = ScanRepository(app)
        LegacyAccessPrefs.setPro(app, false)
        LegacyAccessPrefs.setTestOverride(app, null) // test build: Pro
        DocFixtures.saved(repo, app, pages = 2, name = "Look doc")
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun launch(block: (ShellActivity) -> Unit) {
        ActivityScenario.launch(ShellActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                idle()
                block(activity)
            }
        }
    }

    /** Lays the whole shell out exactly as a 360dp wide phone would. */
    private fun layoutRoot(activity: ShellActivity): View {
        val root = (activity.findViewById<ViewGroup>(android.R.id.content)).getChildAt(0)
        val dm = activity.resources.displayMetrics
        val w = android.view.View.MeasureSpec.makeMeasureSpec(dm.widthPixels, android.view.View.MeasureSpec.EXACTLY)
        val h = android.view.View.MeasureSpec.makeMeasureSpec(dm.heightPixels, android.view.View.MeasureSpec.EXACTLY)
        repeat(2) {
            root.measure(w, h)
            root.layout(0, 0, dm.widthPixels, dm.heightPixels)
        }
        return root
    }

    private fun drawableId(view: ImageView): Int = shadowOf(view.drawable).createdFromResId

    @Test
    fun `tool hub labels are fully visible and never ellipsized`() {
        launch { activity ->
            activity.findViewById<View>(R.id.swNavTools).performClick()
            idle()
            openAllToolsDoors(activity)
            layoutRoot(activity)
            val body = activity.findViewById<View>(R.id.swToolsBody)
            // T2 owner 2026-11-21: icon grid
            val rows = ToolsHubScreen.rows(body)
            // T1 owner-approved 2026-11-20: no hidden tools, so every shipping tool is already
            // a row on the first render.
            assertEquals(
                com.scanwhirl.app.ui.kit.ToolRegistry.all
                    .count { it.status != com.scanwhirl.app.ui.kit.ToolStatus.SOON },
                rows.size
            )
            for (row in rows) {
                val label = row.findViewById<TextView>(R.id.swToolLabel)
                val l = label.layout
                assertNotNull("${label.text} is laid out", l)
                for (line in 0 until l!!.lineCount) {
                    assertEquals("${label.text} line $line is not ellipsized", 0, l.getEllipsisCount(line))
                }
                assertTrue(
                    "${label.text} is fully visible (needs ${l.height}px, has ${label.height}px)",
                    l.height + label.totalPaddingTop + label.totalPaddingBottom <= label.height + 1
                )
            }
        }
    }

    @Test
    fun `a Pro Soon tile shows only the Soon tag and keeps it readable`() {
        // v2 UI: 03_tools_hub - no catalogue tile is Soon any more, so bind a Pro+Soon tool here.
        val soonTool = com.scanwhirl.app.ui.kit.SwTool(
            "test_soon", com.scanwhirl.app.ui.kit.ToolGroup.CONVERT, R.string.tool_pdfa,
            R.drawable.ic_sym_approval, true, com.scanwhirl.app.ui.kit.ToolStatus.SOON, "test",
            soonNote = R.string.soon_generic
        )
        launch { activity ->
            val tile = com.scanwhirl.app.ui.kit.ToolTile(activity)
            tile.bind(soonTool)
            val soon = tile.findViewById<View>(R.id.swToolSoonTag)
            val pro = tile.findViewById<View>(R.id.swToolProTag)
            assertTrue("Soon wins", soon.isVisible)
            assertFalse("the PRO tag is not shown beside Soon", pro.isVisible)
            assertEquals("the tile itself is not dimmed", 1f, tile.alpha, 0f)
            assertTrue("the Soon tag is not dimmed", soon.alpha > 0.9f)
        }
    }

    @Test
    fun `Me rows use the real glyphs and the header uses the brand mark`() {
        launch { activity ->
            assertEquals(
                "header mark",
                R.drawable.ic_brand_mark,
                drawableId(activity.findViewById(R.id.swBrandMark))
            )
            activity.findViewById<View>(R.id.swNavMe).performClick()
            idle()
            val expected = mapOf(
                R.id.swMePro to R.drawable.ic_sym_star_filled,
                R.id.swMeSettings to R.drawable.ic_sym_settings,
                R.id.swMeTrash to R.drawable.ic_sym_delete,
                R.id.swMeAbout to R.drawable.ic_sym_info
            )
            for ((rowId, iconRes) in expected) {
                val row = activity.findViewById<ViewGroup>(rowId)
                assertEquals("row $rowId icon", iconRes, drawableId(row.getChildAt(0) as ImageView))
            }
        }
    }

    @Test
    fun `the nav uses filled glyphs for the open tab and outlines for the rest`() {
        launch { activity ->
            fun navIcon(id: Int) =
                (activity.findViewById<ViewGroup>(id).getChildAt(0) as ViewGroup)
                    .getChildAt(0) as ImageView
            fun assertGlyphFits(id: Int) {
                val icon = navIcon(id)
                val plate = icon.parent as View
                assertTrue("the selection marker must not clip the glyph",
                    icon.height > 0 && icon.top >= 0 && icon.bottom <= plate.height &&
                        icon.left >= 0 && icon.right <= plate.width)
            }
            layoutRoot(activity)
            assertEquals(R.drawable.ic_sym_folder_filled, drawableId(navIcon(R.id.swNavLibrary)))
            assertGlyphFits(R.id.swNavLibrary)
            assertEquals(R.drawable.ic_sym_apps, drawableId(navIcon(R.id.swNavTools)))
            assertEquals(R.drawable.ic_sym_shield_lock, drawableId(navIcon(R.id.swNavVault)))
            assertEquals(R.drawable.ic_sym_person, drawableId(navIcon(R.id.swNavMe)))

            activity.findViewById<View>(R.id.swNavVault).performClick()
            idle()
            layoutRoot(activity)
            assertEquals(R.drawable.ic_sym_folder_open, drawableId(navIcon(R.id.swNavLibrary)))
            assertEquals(R.drawable.ic_sym_shield_lock_filled, drawableId(navIcon(R.id.swNavVault)))
            assertGlyphFits(R.id.swNavLibrary)
            assertGlyphFits(R.id.swNavVault)
        }
    }

    @Test
    fun `every tab scrolls above the flat nav`() {
        launch { activity ->
            val host = activity.findViewById<ViewGroup>(R.id.swTabContent)
            val nav = activity.findViewById<ViewGroup>(R.id.swShellNav)
            val navHost = (nav.parent as View).parent as View
            assertEquals("five equal slots including Scan", 5, nav.childCount)
            assertEquals(R.id.swNavScan, nav.getChildAt(2).id)
            for (tab in ShellActivity.Tab.entries) {
                activity.showTab(tab)
                idle()
                layoutRoot(activity)
                val scroll = host.getChildAt(0) as ScrollView
                assertTrue("$tab has a visible nav", nav.isShown && nav.height > 0)
                assertEquals("$tab content ends at the nav", navHost.top, host.bottom)
                assertEquals("$tab scroll stays in the content viewport", host.height, scroll.bottom)
                assertFalse("$tab content may draw into its own padding", scroll.clipToPadding)
            }
        }
    }
}
