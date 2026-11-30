package com.scanwhirl.app.ux130.sb

import android.app.Application
import android.graphics.drawable.StateListDrawable
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.ImageView
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.ui.kit.SwMotion
import com.scanwhirl.app.ui.shell.ShellActivity
import com.scanwhirl.app.util.Prefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * UI-identity — 1.3.0's Scan disc is a layout/state contract, not a screenshot claim.
 * Bounds come from a real Robolectric layout at 100% font on 360dp and 411dp in English
 * and Hindi. The disc is 62dp face inside a 74dp footprint, with no caption in any
 * language and one localized accessibility label on the same focus stop.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi")
class ScanDiscWinnerTest {

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        Prefs.setIndexBackfillDone(app, true)
        Prefs.setShowGreeting(app, false)
        RuntimeEnvironment.setFontScale(1f)
        RuntimeEnvironment.setQualifiers("en-w360dp-h800dp-xhdpi")
    }

    private fun dp(value: Float): Int = (value * app.resources.displayMetrics.density).toInt()

    private fun measure(
        qualifiers: String,
        fontScale: Float,
        block: (ShellActivity, View, ImageView) -> Unit
    ) {
        RuntimeEnvironment.setQualifiers(qualifiers)
        RuntimeEnvironment.setFontScale(fontScale)
        val controller = Robolectric.buildActivity(ShellActivity::class.java).setup()
        try {
            val activity = controller.get()
            shadowOf(Looper.getMainLooper()).idle()
            val root = activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
            val dm = activity.resources.displayMetrics
            repeat(3) {
                root.measure(
                    View.MeasureSpec.makeMeasureSpec(dm.widthPixels, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(dm.heightPixels, View.MeasureSpec.EXACTLY)
                )
                root.layout(0, 0, dm.widthPixels, dm.heightPixels)
            }
            val disc = activity.findViewById<View>(R.id.swNavScan)
            val icon = (disc as ViewGroup).getChildAt(0) as ImageView
            block(activity, disc, icon)
        } finally {
            controller.pause().stop().destroy()
            RuntimeEnvironment.setFontScale(1f)
            RuntimeEnvironment.setQualifiers("en-w360dp-h800dp-xhdpi")
        }
    }

    @Test(timeout = 60_000)
    fun `84dp host gives a 74dp visible footprint with a 62dp face`() {
        measure("en-w360dp-h800dp-xhdpi", 1f) { _, disc, _ ->
            assertEquals("84dp host width", dp(84f), disc.width)
            assertEquals("84dp host height", dp(84f), disc.height)
            assertTrue("touch target >= 48dp", disc.width >= dp(48f) && disc.height >= dp(48f))
            assertTrue("clickable", disc.isClickable)
            assertTrue("focusable", disc.isFocusable)
            assertTrue("focusable in touch mode", disc.isFocusableInTouchMode)
            assertTrue("state-list background", disc.background is StateListDrawable)

            val rest = File("src/main/res/drawable/bg_scan_disc_rest.xml").readText()
            for (edge in listOf("left", "top", "right", "bottom")) {
                assertTrue("74dp halo on the $edge", rest.contains("android:$edge=\"5dp\""))
                assertTrue("62dp face on the $edge", rest.contains("android:$edge=\"11dp\""))
            }
            assertTrue("1.3.0 cyan face", rest.contains("@color/scan_face"))
            assertTrue("1.3.0 deeper cyan end", rest.contains("@color/scan_face_end"))
            assertTrue("upper-left to lower-right sheen", rest.contains("android:angle=\"315\""))
            assertFalse(
                "the disc is still a state list, not a flat drawable",
                File("src/main/res/drawable/bg_scan_disc.xml").readText()
                    .contains("gradient", ignoreCase = true)
            )
        }
    }

    @Test(timeout = 120_000)
    fun `the glyph is a centred 32dp mark and there is no caption`() {
        for (qualifiers in listOf(
            "en-w360dp-h800dp-xhdpi", "hi-w360dp-h800dp-xhdpi",
            "en-w411dp-h800dp-xhdpi", "hi-w411dp-h800dp-xhdpi"
        )) {
            measure(qualifiers, 1f) { activity, disc, icon ->
                assertNull(
                    "$qualifiers has no visible Scan caption",
                    activity.findViewById<TextView>(R.id.uxL1ScanCaption)
                )
                assertEquals("$qualifiers 32dp glyph", dp(32f), icon.width)
                assertEquals("$qualifiers 32dp glyph", dp(32f), icon.height)
                assertEquals(
                    "$qualifiers glyph is centred",
                    disc.width / 2f, (icon.left + icon.right) / 2f, 1f
                )
                assertEquals(
                    "$qualifiers glyph is centred",
                    disc.height / 2f, (icon.top + icon.bottom) / 2f, 1f
                )
                assertEquals(
                    "$qualifiers glyph is silent to TalkBack",
                    View.IMPORTANT_FOR_ACCESSIBILITY_NO, icon.importantForAccessibility
                )
            }
        }
    }

    @Test(timeout = 120_000)
    fun `the glyph keeps its 32dp body in both themes at 100 percent`() {
        for (qualifiers in listOf(
            "en-w360dp-h800dp-notnight-xhdpi", "en-w360dp-h800dp-night-xhdpi"
        )) {
            measure(qualifiers, 1f) { _, _, icon ->
                assertEquals("$qualifiers 32dp glyph", dp(32f), icon.width)
                assertEquals("$qualifiers 32dp glyph", dp(32f), icon.height)
                assertTrue("$qualifiers has a colour-state tint", icon.imageTintList != null)
            }
        }
    }

    @Test(timeout = 120_000)
    fun `TalkBack hears one Button named for opening Create in both languages`() {
        measure("en-w360dp-h800dp-xhdpi", 1f) { activity, disc, icon ->
            assertEquals(
                activity.getString(R.string.scan_capture_desc),
                disc.contentDescription?.toString()
            )
            assertEquals("Scan. Open scan and import options.", disc.contentDescription.toString())
            val info = AccessibilityNodeInfo.obtain()
            disc.onInitializeAccessibilityNodeInfo(info)
            assertEquals(Button::class.java.name, info.className.toString())
            assertTrue("the one node is clickable", info.isClickable)
            assertEquals(
                "icon is silent to TalkBack",
                View.IMPORTANT_FOR_ACCESSIBILITY_NO, icon.importantForAccessibility
            )
        }
        measure("hi-w360dp-h800dp-xhdpi", 1f) { activity, disc, _ ->
            assertEquals(
                "स्कैन। स्कैन और फ़ाइल जोड़ने के विकल्प खोलें।",
                disc.contentDescription.toString()
            )
        }
    }

    @Test(timeout = 60_000)
    fun `state list has pressed and disabled faces and the disc never breathes`() {
        measure("en-w360dp-h800dp-xhdpi", 1f) { _, disc, _ ->
            val selector = File("src/main/res/drawable/bg_scan_disc.xml").readText()
            assertTrue("disabled state", selector.contains("android:state_enabled=\"false\""))
            assertTrue("pressed state", selector.contains("android:state_pressed=\"true\""))
            assertTrue("focused state", selector.contains("android:state_focused=\"true\""))

            val pressed = File("src/main/res/drawable/bg_scan_disc_pressed.xml").readText()
            assertTrue("pressed face keeps the cyan sheen", pressed.contains("android:angle=\"315\""))
            val disabled = File("src/main/res/drawable/bg_scan_disc_disabled.xml").readText()
            assertTrue("muted disabled face", disabled.contains("#29363C"))
            val foreground = File("src/main/res/color/scan_disc_foreground.xml").readText()
            assertTrue(
                "disabled glyph and the pinned Scan ink",
                foreground.contains("android:state_enabled=\"false\"") &&
                    foreground.contains("@color/scan_ink")
            )

            assertNull("no ambient animator on the disc", SwMotion.ambientAnimator(disc))
            val shell = File("src/main/java/com/scanwhirl/app/ui/shell/ShellActivity.kt").readText()
            assertFalse("no perpetual breathing in the shell", shell.contains("SwMotion.breathe"))
        }
    }
}
