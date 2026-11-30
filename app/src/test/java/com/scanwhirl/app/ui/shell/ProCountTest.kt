package com.scanwhirl.app.ui.shell

import android.app.Application
import android.os.Looper
import android.view.View
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.ui.kit.ToolRegistry
import com.scanwhirl.app.util.ProGate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * v2 UI: 06_pro — "See all N Pro tools" is copy generated from the catalogue, not a literal:
 * N is the number of Pro tools that are on sale (a Pro tool still tagged Soon is not), and it
 * matches the PRO tags a Free user sees in the hub that the button opens.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class ProCountTest {

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        ProGate.setPro(app, false)
        ProGate.setTestOverride(app, false)
    }

    @After
    fun tearDown() {
        ProGate.setTestOverride(app, null)
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    @Test
    fun `a SOON Pro entry is excluded from the count`() {
        // There is no visible SOON entry now, so exercise the rule directly: one on-sale
        // Pro tool + the held-off Pro entry must count as one.
        val onSale = ToolRegistry.all.first { it.pro }
        val heldOff = ToolRegistry.dormant.first {
            it.pro && it.status == com.scanwhirl.app.ui.kit.ToolStatus.SOON
        }
        assertEquals(1, ToolRegistry.proCountOf(listOf(onSale, heldOff)))
    }

    @Test
    fun `the See all label counts the Pro tools on sale`() {
        val expected = ToolRegistry.proCount()
        // LAUNCH DECISION 29 Nov: no visible entry is Coming soon (Batch rename is held off
        // in ToolRegistry.dormant), so every visible Pro tool is on sale.
        val soonPro = ToolRegistry.all.count { it.pro && it.status == com.scanwhirl.app.ui.kit.ToolStatus.SOON }
        assertEquals("no visible Pro tool is Coming soon", 0, soonPro)
        assertEquals(
            "every visible Pro tool is counted",
            ToolRegistry.all.count { it.pro },
            expected
        )

        ActivityScenario.launch(ShellActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                idle()
                activity.showPro()
                idle()
                val more = activity.findViewById<TextView>(R.id.swProMore)
                assertEquals(
                    "the label is generated from the registry",
                    activity.getString(R.string.copydiet_pro2_all_tools, expected),
                    more.text.toString()
                )

                more.performClick()
                idle()
                // P1: the counted link expands the catalogue in place; it never opens the hub.
                assertEquals(
                    "tapping the counted link expands in place",
                    activity.getString(R.string.copydiet_pro2_show_fewer),
                    more.text.toString()
                )
                // T1 owner-approved 2026-11-20: the whole catalogue is on screen already, so the
                // hub can be checked directly without the Pro link navigating anywhere.
                activity.showTab(ShellActivity.Tab.TOOLS)
                idle()
                openAllToolsDoors(activity)
                // T2 owner 2026-11-21: icon grid
                val badges = ToolsHubScreen.rows(activity.findViewById(R.id.swToolsBody))
                    .count { it.proTag.visibility == View.VISIBLE }
                assertEquals(
                    "the advertised number matches the PRO tags in the hub",
                    expected,
                    badges
                )
            }
        }
    }
}
