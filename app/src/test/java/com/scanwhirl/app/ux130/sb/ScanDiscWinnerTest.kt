package com.scanwhirl.app.ux130.sb

import android.app.Application
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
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

/**
 * The central Scan slot of the flat nav, including its label, dimensions, pressed
 * feedback and one localized accessibility action.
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
            val slot = activity.findViewById<View>(R.id.swNavScan)
            val plate = slot.findViewById<ViewGroup>(R.id.swNavScanPlate)
            block(activity, slot, plate.getChildAt(0) as ImageView)
        } finally {
            controller.pause().stop().destroy()
            RuntimeEnvironment.setFontScale(1f)
            RuntimeEnvironment.setQualifiers("en-w360dp-h800dp-xhdpi")
        }
    }

    @Test(timeout = 60_000)
    fun `Scan occupies the middle slot with a 52 by 30 dp accent plate`() {
        measure("en-w360dp-h800dp-xhdpi", 1f) { activity, slot, icon ->
            val nav = activity.findViewById<ViewGroup>(R.id.swShellNav)
            assertEquals(5, nav.childCount)
            assertEquals(slot, nav.getChildAt(2))
            val widths = (0 until nav.childCount).map { nav.getChildAt(it).width }
            assertTrue("the five slots are equal", widths.max() - widths.min() <= 1)
            assertTrue("touch target >= 48dp", slot.width >= dp(48f) && slot.height >= dp(48f))
            assertTrue("one clickable focus target", slot.isClickable && slot.isFocusable && slot.isFocusableInTouchMode)
            val plate = slot.findViewById<View>(R.id.swNavScanPlate)
            assertEquals(dp(52f), plate.width)
            assertEquals(dp(30f), plate.height)
            val accent = com.scanwhirl.app.ui.kit.SwStyle.color(activity, R.color.tok_accent)
            val end = androidx.core.graphics.ColorUtils.blendARGB(
                accent,
                com.scanwhirl.app.ui.kit.SwStyle.color(activity, R.color.tok_bg),
                0.18f
            )
            val face = plate.background as GradientDrawable
            assertTrue(
                "the pill is the themed accent gradient",
                face.colors!!.contentEquals(intArrayOf(accent, end))
            )
            assertEquals(
                "the glyph ink is on-accent",
                com.scanwhirl.app.ui.kit.SwStyle.color(activity, R.color.tok_on_accent),
                icon.imageTintList!!.defaultColor
            )
        }
    }

    @Test(timeout = 120_000)
    fun `the glyph is centred in its plate above a localized caption`() {
        for (qualifiers in listOf(
            "en-w360dp-h800dp-xhdpi", "hi-w360dp-h800dp-xhdpi",
            "en-w411dp-h800dp-xhdpi", "hi-w411dp-h800dp-xhdpi"
        )) {
            measure(qualifiers, 1f) { activity, slot, icon ->
                val plate = slot.findViewById<View>(R.id.swNavScanPlate)
                val label = (slot as ViewGroup).getChildAt(1) as TextView
                assertEquals(activity.getString(R.string.shell_nav_scan), label.text.toString())
                assertTrue("the label is below the Scan plate", label.isShown && label.top >= plate.bottom)
                assertEquals("$qualifiers 22dp glyph", dp(22f), icon.width)
                assertEquals("$qualifiers 22dp glyph", dp(22f), icon.height)
                assertEquals(
                    "$qualifiers glyph is centred",
                    plate.width / 2f, (icon.left + icon.right) / 2f, 1f
                )
                assertEquals(
                    "$qualifiers glyph is centred",
                    plate.height / 2f, (icon.top + icon.bottom) / 2f, 1f
                )
                assertEquals(
                    "$qualifiers glyph is silent to TalkBack",
                    View.IMPORTANT_FOR_ACCESSIBILITY_NO, icon.importantForAccessibility
                )
            }
        }
    }

    @Test(timeout = 120_000)
    fun `the glyph keeps its 22dp body in both themes at 100 percent`() {
        for (qualifiers in listOf(
            "en-w360dp-h800dp-notnight-xhdpi", "en-w360dp-h800dp-night-xhdpi"
        )) {
            measure(qualifiers, 1f) { _, _, icon ->
                assertEquals("$qualifiers 22dp glyph", dp(22f), icon.width)
                assertEquals("$qualifiers 22dp glyph", dp(22f), icon.height)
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
            androidx.core.view.ViewCompat.onInitializeAccessibilityNodeInfo(
                disc, androidx.core.view.accessibility.AccessibilityNodeInfoCompat.wrap(info)
            )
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
    fun `Scan has press feedback and a tap opens Create without an ambient animation`() {
        measure("en-w360dp-h800dp-xhdpi", 1f) { activity, slot, _ ->
            assertTrue("the slot has a stateful press ripple", slot.foreground is RippleDrawable)
            assertNull("no ambient animator on Scan", SwMotion.ambientAnimator(slot))
            assertFalse("Scan is an action rather than a selected tab", slot.isSelected)
            assertTrue(slot.performClick())
            shadowOf(Looper.getMainLooper()).idle()
            val sheet = requireNotNull(org.robolectric.shadows.ShadowDialog.getLatestDialog())
            assertTrue("Scan opens the Create sheet", sheet.isShowing)
        }
    }
}
