package com.scanwhirl.app.ui.shell
import com.scanwhirl.app.util.ResetDialogShadowsRule
import org.junit.Rule

import android.app.Application
import android.os.Looper
import android.view.View
import androidx.core.view.isVisible
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.ui.tools.linkindex.LinkIndexActivity
import com.scanwhirl.app.store.DocFixtures
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.ui.kit.ToolRegistry

import com.scanwhirl.app.util.LegacyAccessPrefs
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

/**
 * v2 UI: 06_pro — a Pro tool tapped in a Free build opens the Pro screen from
 * the one dispatch point; Free tools and Pro builds are unchanged.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class ShellProGateTest {


    @get:Rule val resetDialogShadows = ResetDialogShadowsRule()
    private lateinit var app: Application
    private lateinit var repo: ScanRepository

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        repo = ScanRepository(app)
        LegacyAccessPrefs.setPro(app, false)
        LegacyAccessPrefs.setTestOverride(app, null)
        DocFixtures.saved(repo, app, pages = 1, name = "Gate doc")
    }

    @After
    fun tearDown() {
        LegacyAccessPrefs.setTestOverride(app, null)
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

    private fun proVisible(activity: ShellActivity): Boolean =
        activity.findViewById<View>(R.id.swProScreen)?.isVisible == true

    @Test
    fun `Free - Link index first tap opens the tool screen, not the Pro screen`() {
        LegacyAccessPrefs.setTestOverride(app, false)


        launch { activity ->
            activity.findViewById<View>(R.id.swNavTools).performClick()
            idle()
            openAllToolsDoors(activity)
            val tile = ToolsHubScreen.rows(activity.findViewById(R.id.swToolsBody))
                .firstOrNull { it.tool?.id == LinkIndexActivity.TOOL_ID }
            assertNotNull("the Link index tile is on the hub", tile)
            tile!!.performClick()
            idle()
            assertEquals(
                LinkIndexActivity::class.java.name,
                shadowOf(activity).nextStartedActivity?.component?.className
            )
            assertFalse(proVisible(activity))
        }
    }

    @Test
    fun `Free - a Free Create entry still runs instead of the Pro screen`() {
        LegacyAccessPrefs.setTestOverride(app, false)
        launch { activity ->
            activity.findViewById<View>(R.id.swNavScan).performLongClick()
            idle()
            val dialog = ShadowDialog.getLatestDialog()
            assertNotNull("the Create sheet opens", dialog)
            val idCard = dialog!!.findViewById<View>(R.id.swCreateIdCard)
            assertNotNull("the Create sheet offers ID card", idCard)
            idCard!!.performClick()
            idle()
            assertFalse(
                "a Free tool must not be gated",
                proVisible(activity)
            )
            val started = shadowOf(activity).nextStartedActivity
            assertNotNull("the ID card tool opens", started)
            assertEquals(
                com.scanwhirl.app.ui.tools.IdCardActivity::class.java.name,
                started.component?.className
            )
        }
    }

    @Test
    fun `Word and PDF-A launch on an install with no legacy purchase`() {
        LegacyAccessPrefs.setTestOverride(app, false)
        launch { activity ->
            activity.findViewById<View>(R.id.swNavTools).performClick()
            idle()
            openAllToolsDoors(activity)
            val toWord = ToolsHubScreen.rows(activity.findViewById(R.id.swToolsBody))
                .first { it.tool?.id == "to_word" }
            toWord.performClick()
            idle()
            assertFalse(
                "Pro must not see the pitch when the tool is allowed",
                proVisible(activity)
            )
            val started = shadowOf(activity).nextStartedActivity
            assertNotNull("the tool screen opens", started)
            assertEquals(
                com.scanwhirl.app.ui.tools.ToolSetupActivity::class.java.name,
                started.component?.className
            )

            // v2 UI: 03_tools_hub - Save as PDF/A ships now: in Pro it opens its real picker.
            val pdfa = ToolsHubScreen.rows(activity.findViewById(R.id.swToolsBody))
                .first { it.tool?.id == "pdfa" }
            pdfa.performClick()
            idle()
            val dialog = ShadowDialog.getLatestDialog()
            assertNotNull(dialog)
            // UI-W6: the shared document picker carries its own title id.
            val title = dialog.findViewById<android.widget.TextView>(R.id.docPickerTitle)
                ?: dialog.findViewById(R.id.swSheetTitle)
            assertEquals(
                activity.getString(R.string.pdfa_pick),
                title.text.toString()
            )
            dialog.dismiss()
        }
    }
}
