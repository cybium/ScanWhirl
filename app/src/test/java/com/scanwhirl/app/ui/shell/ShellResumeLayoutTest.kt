package com.scanwhirl.app.ui.shell

import android.content.res.Configuration
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import com.scanwhirl.app.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * D2: the shell must fill the window again after a recreate, a background configuration
 * change, or returning from a tool. A search focus that kept the IME up used to leave
 * swTabContent at keyboard height with navHost GONE until relaunch.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi")
class ShellResumeLayoutTest {

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun layout(activity: ShellActivity) {
        val root = activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
        val dm = activity.resources.displayMetrics
        repeat(3) {
            root.measure(
                View.MeasureSpec.makeMeasureSpec(dm.widthPixels, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(dm.heightPixels, View.MeasureSpec.EXACTLY)
            )
            root.layout(0, 0, dm.widthPixels, dm.heightPixels)
        }
        idle()
    }

    private fun assertFullShell(activity: ShellActivity, where: String) {
        layout(activity)
        val content = activity.findViewById<View>(R.id.swTabContent)
        val navHost = (activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as ViewGroup)
            .getChildAt(1)
        val nav = activity.findViewById<View>(R.id.swShellNav)
        assertEquals("$where: the nav host is visible", View.VISIBLE, navHost.visibility)
        assertEquals("$where: the nav is visible", View.VISIBLE, nav.visibility)
        assertTrue("$where: the nav has height", nav.height > 0)
        assertEquals("$where: content ends at the nav host", navHost.top, content.bottom)
        assertTrue("$where: content is tall enough (${content.height}px)", content.height > 0)
        activity.findViewById<View>(R.id.swNavTools).performClick()
        idle()
        assertNotNull(
            "$where: a nav tap works",
            activity.findViewById<View>(R.id.swToolsBody)
        )
    }

    @Test
    fun `returning from a stopped activity restores the nav and full content`() {
        val controller = Robolectric.buildActivity(ShellActivity::class.java).setup()
        val activity = controller.get()
        idle()
        assertFullShell(activity, "fresh")
        // Simulate the stuck state: the IME path hid the dock before the activity stopped.
        activity.findViewById<View>(R.id.swShellNav).visibility = View.GONE
        controller.pause().stop().start().resume()
        idle()
        assertFullShell(activity, "returned")
    }

    @Test
    fun `a background configuration change fills the shell again`() {
        val controller = Robolectric.buildActivity(ShellActivity::class.java).setup()
        idle()
        val config = Configuration(controller.get().resources.configuration)
        config.fontScale = 1.3f
        controller.configurationChange(config)
        controller.start().resume()
        val activity = controller.get()
        idle()
        assertFullShell(activity, "config change")
    }
}
