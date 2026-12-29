package com.scanwhirl.app.ui.shell
import com.scanwhirl.app.util.ResetDialogShadowsRule
import org.junit.Rule

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.store.DocFixtures
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.tools.PdfAFlow
import com.scanwhirl.app.ui.SettingsActivity
import com.scanwhirl.app.ui.kit.DocCard
import com.scanwhirl.app.ui.stamp.StampToolLauncher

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
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.io.File
import java.util.Locale

/**
 * P2pro regression tests: purchase-UI honesty and the tool-picker privacy leak.
 * The base SHA these were written against belongs in the lane commit, not in source.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class P2ProHonestyTest {


    @get:Rule val resetDialogShadows = ResetDialogShadowsRule()
    private lateinit var app: Application
    private lateinit var repo: ScanRepository

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        repo = ScanRepository(app)
        app.getSharedPreferences("scanwhirl_prefs", 0).edit().clear().commit()
        LegacyAccessPrefs.setPro(app, false)
        LegacyAccessPrefs.setTestOverride(app, null)
    }

    @After
    fun tearDown() {
        LegacyAccessPrefs.setTestOverride(app, null)
        LegacyAccessPrefs.setPro(app, false)
        app.getSharedPreferences("scanwhirl_prefs", 0).edit().clear().commit()
    }

    private fun launch(block: (ShellActivity) -> Unit) {
        ActivityScenario.launch(ShellActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                idle()
                block(activity)
            }
        }
    }

    private fun openToolPicker(activity: ShellActivity, toolId: String): ViewGroup {
        activity.findViewById<View>(R.id.swNavTools).performClick()
        idle()
        val tile = ToolsHubScreen.rows(activity.findViewById(R.id.swToolsBody))
            .firstOrNull { it.tool?.id == toolId }
        assertNotNull("$toolId tile is missing", tile)
        tile!!.performClick()
        idle()
        return requireNotNull(ShadowDialog.getLatestDialog()) { "the document chooser opens" }
            .findViewById(R.id.swDocPickerList)
    }

    @Test
    fun `the tool document chooser never offers a password protected document`() {
        DocFixtures.saved(repo, app, pages = 1, name = "Open doc")
        DocFixtures.locked(repo, app, pages = 1)

        launch { activity ->
            val list = openToolPicker(activity, "read_text")
            assertEquals("only the unlocked document is offered", 1, list.childCount)
            assertEquals("Open doc", (list.getChildAt(0) as DocCard).doc?.name)
        }
    }

    @Test
    fun `the tool document chooser never offers a vaulted document`() {
        DocFixtures.saved(repo, app, pages = 1, name = "Open doc")
        val secret = DocFixtures.saved(repo, app, pages = 1, name = "Vault doc")
        File(File(repo.docsDir, secret), "vault.flag").writeText("1")

        launch { activity ->
            val list = openToolPicker(activity, "read_text")
            assertEquals("only the non-vaulted document is offered", 1, list.childCount)
            assertEquals("Open doc", (list.getChildAt(0) as DocCard).doc?.name)
        }
    }

    @Test
    fun `when only protected documents exist the chooser shows the honest empty message`() {
        DocFixtures.locked(repo, app, pages = 1)

        launch { activity ->
            activity.findViewById<View>(R.id.swNavTools).performClick()
            idle()
            ToolsHubScreen.rows(activity.findViewById(R.id.swToolsBody))
                .first { it.tool?.id == "read_text" }
                .performClick()
            idle()
            val sheet = requireNotNull(ShadowDialog.getLatestDialog()) { "an empty-state sheet opens" }
            assertNull("no document rows", sheet.findViewById<View>(R.id.swDocPickerList))
            val message = sheet.findViewById<android.widget.TextView>(R.id.swSheetMessage)
            assertNotNull("the honest note is shown", message)
            assertEquals(app.getString(R.string.tool_pick_document_note), message!!.text.toString())
        }
    }
}
