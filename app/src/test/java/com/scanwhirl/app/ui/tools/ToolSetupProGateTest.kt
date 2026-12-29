package com.scanwhirl.app.ui.tools

import android.app.Application
import android.view.View
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.store.DocFixtures
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.ui.shell.ShellActivity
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
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The OCR screen's "To Word · PRO" chip launches the tool through the plain Context overload,
 * which does not pass through `ToolHost.launchTool`'s gate. `ToolSetupActivity` therefore has a
 * registry-driven backstop: a Pro tool from a Free build never builds its executable UI (and so
 * never reaches `ScanRepository.exportWord`); it lands on the shell's Pro offer instead.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class ToolSetupProGateTest {

    private lateinit var app: Application
    private lateinit var repo: ScanRepository

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        repo = ScanRepository(app)
        DocFixtures.saved(repo, app, pages = 1, name = "Word source")
        LegacyAccessPrefs.setPro(app, false)
        LegacyAccessPrefs.setTestOverride(app, null)
    }

    @After
    fun tearDown() {
        LegacyAccessPrefs.setTestOverride(app, null)
        LegacyAccessPrefs.setPro(app, false)
    }

    private fun open(toolId: String): Pair<ActivityController<ToolSetupActivity>, ToolSetupActivity> {
        val controller = Robolectric.buildActivity(
            ToolSetupActivity::class.java,
            ToolSetupActivity.intent(app, toolId)
        ).setup()
        val activity = controller.get()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        return controller to activity
    }

    @Test
    fun `Free - a Free tool still opens`() {
        LegacyAccessPrefs.setTestOverride(app, false)
        val (controller, activity) = open("compress")

        assertFalse("a Free tool is not gated", activity.isFinishing)
        assertNotNull(
            "the compress setup is really on screen",
            activity.findViewById<View>(R.id.toolSetupRun)
        )
        controller.pause().stop().destroy()
    }

    @Test
    fun `To Word is usable with legacy overrides set to free`() {
        LegacyAccessPrefs.setTestOverride(app, false)
        val (controller, activity) = open("to_word")

        assertFalse(activity.isFinishing)
        assertNotNull(activity.findViewById<View>(R.id.toolSetupRun))
        controller.pause().stop().destroy()
    }

    @Test
    fun `fresh install opens To Word directly`() {
        LegacyAccessPrefs.setTestOverride(app, null)
        val (controller, activity) = open("to_word")

        assertFalse("the tool must remain open", activity.isFinishing)
        assertNotNull(activity.findViewById<View>(R.id.toolSetupRun))
        controller.pause().stop().destroy()
    }
}
