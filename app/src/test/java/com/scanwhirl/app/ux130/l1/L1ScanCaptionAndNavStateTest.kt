package com.scanwhirl.app.ux130.l1

import android.app.Application
import android.os.Looper
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.ui.shell.ShellActivity
import com.scanwhirl.app.util.Prefs
import org.junit.Assert.assertEquals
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

/**
 * L1-03 (1.3.0 identity): the centre action has NO visible caption — 1.3.0 drew a
 * glyph-only disc — and the four destinations expose real selection state to TalkBack.
 * The one localized accessibility label on the disc keeps the action named.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi")
class L1ScanCaptionAndNavStateTest {

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        Prefs.setIndexBackfillDone(app, true)
        Prefs.setShowGreeting(app, false)
    }

    private fun info(view: View): AccessibilityNodeInfo {
        val i = AccessibilityNodeInfo.obtain()
        view.onInitializeAccessibilityNodeInfo(i)
        return i
    }

    @Test(timeout = 30_000)
    fun `the centre disc has no caption and one localized named action`() {
        val controller = Robolectric.buildActivity(ShellActivity::class.java).setup()
        try {
            val activity = controller.get()
            shadowOf(Looper.getMainLooper()).idle()
            val disc = activity.findViewById<View>(R.id.swNavScan)
            assertNull(
                "1.3.0's disc has no visible Scan caption",
                activity.findViewById<View>(R.id.uxL1ScanCaption)
            )
            assertEquals(
                "the disc keeps one localized named action",
                activity.getString(R.string.scan_capture_desc),
                disc.contentDescription?.toString()
            )
            assertEquals(
                "the a11y label is a Button, not a bare icon",
                android.widget.Button::class.java.name,
                info(disc).className.toString()
            )
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test(timeout = 30_000)
    fun `the selected destination exposes a selectable current state`() {
        val controller = Robolectric.buildActivity(ShellActivity::class.java).setup()
        try {
            val activity = controller.get()
            shadowOf(Looper.getMainLooper()).idle()
            val ids = intArrayOf(R.id.swNavLibrary, R.id.swNavTools, R.id.swNavVault, R.id.swNavMe)
            fun selected(): Set<Int> = ids.filter { info(activity.findViewById(it)).isSelected }.toSet()
            assertEquals("Library starts selected", setOf(R.id.swNavLibrary), selected())
            for (id in ids) {
                val node = info(activity.findViewById(id))
                assertTrue("full label stays in contentDescription", !node.contentDescription.isNullOrBlank())
                assertTrue("className is a stable focus role", !node.className.isNullOrBlank())
            }
            activity.findViewById<View>(R.id.swNavTools).performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("selection follows the tab", setOf(R.id.swNavTools), selected())

            // P2: the advertised SELECT action actually changes the tab, not just a word.
            val vault = activity.findViewById<View>(R.id.swNavVault)
            assertTrue(
                "SELECT was performed",
                vault.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SELECT, null)
            )
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(setOf(R.id.swNavVault), selected())
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test(timeout = 30_000)
    fun `the Scan action is named in both languages`() {
        val en = java.io.File("src/main/res/values/strings_sb.xml").readText()
        val hi = java.io.File("src/main/res/values-hi/strings_sb.xml").readText()
        assertTrue(en.contains("name=\"scan_capture_desc\">Scan."))
        assertTrue(hi.contains("name=\"scan_capture_desc\">स्कैन।"))
        // The old visible caption string stays in resources for compatibility, but the
        // 1.3.0 disc no longer draws it.
        val shell = java.io.File(
            "src/main/java/com/scanwhirl/app/ui/shell/ShellActivity.kt"
        ).readText()
        assertTrue(
            "the shell no longer references the removed caption",
            !shell.contains("uxL1ScanCaption")
        )
    }
}
