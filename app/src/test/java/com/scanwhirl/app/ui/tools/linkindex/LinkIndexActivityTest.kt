package com.scanwhirl.app.ui.tools.linkindex
import com.scanwhirl.app.util.ResetDialogShadowsRule
import org.junit.Rule

import android.app.Activity
import android.app.Application
import android.view.View
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.ui.kit.ToolJob
import com.scanwhirl.app.ui.kit.ToolRegistry
import com.scanwhirl.app.ui.kit.ToolStatus
import com.scanwhirl.app.ui.shell.ShellActivity


import com.scanwhirl.app.util.LegacyAccessPrefs
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import java.io.File

/** LX: lifecycle + the one-free-use gate. No real documents, no ADB. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LinkIndexActivityTest {


    @get:Rule val resetDialogShadows = ResetDialogShadowsRule()
    /** Play's billing seam: answers one price (or null when offline). */

    private val app: Application get() = ApplicationProvider.getApplicationContext()
    private var controller: ActivityController<LinkIndexActivity>? = null

    @After
    fun tearDown() {
        controller?.pause()?.stop()?.destroy()
        controller = null

        LegacyAccessPrefs.setPro(app, false)
        LegacyAccessPrefs.setTestOverride(app, null)
        ShadowDialog.reset()
    }

    @Test(timeout = 30_000)
    fun `the pick step is reachable and the close button finishes`() {

        controller = Robolectric.buildActivity(LinkIndexActivity::class.java).setup()
        val activity = controller!!.get()
        shadowOf(app.mainLooper).idle()

        assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.lxStepPick).visibility)
        assertEquals(View.GONE, activity.findViewById<View>(R.id.lxStepSet).visibility)
        assertEquals(View.GONE, activity.findViewById<View>(R.id.lxStepResult).visibility)
        activity.findViewById<View>(R.id.lxClose).performClick()
        assertTrue(activity.isFinishing)
    }

    @Test(timeout = 30_000)
    fun `a legacy use counter cannot block the picker`() {
        val old = app.getSharedPreferences("scanwhirl_link_index", 0)
        old.edit().putInt("free_uses", 9).commit()
        try {
            controller = Robolectric.buildActivity(LinkIndexActivity::class.java).setup()
            shadowOf(app.mainLooper).idle()
            val activity = controller!!.get()
            assertTrue(!activity.isFinishing)
            assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.lxStepPick).visibility)
            assertTrue(ShadowDialog.getLatestDialog()?.isShowing != true)
        } finally { old.edit().clear().commit() }
    }

    @Test(timeout = 30_000)
    fun `manifest entry is internal and the tool id is stable`() {
        val manifest = File("src/main/AndroidManifest.xml").readText()
        assertTrue(
            manifest.contains(".ui.tools.linkindex.LinkIndexActivity") &&
                manifest.contains("android:exported=\"false\"")
        )
        assertEquals("link_index", LinkIndexActivity.TOOL_ID)
        assertNotNull(LinkIndexActivity.intent(app))
    }

    @Test(timeout = 30_000)
    fun `the free Link index tool is ready in the OCR job`() {
        val tool = ToolRegistry.byId(LinkIndexActivity.TOOL_ID)
        assertNotNull(tool)
        assertTrue(!tool!!.pro)
        assertEquals(ToolStatus.READY, tool.status)
        assertEquals(ToolJob.TEXT, ToolRegistry.jobOf(tool))
        assertEquals("Link index", app.getString(tool.title))
    }

}
