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
    fun `Scan occupies the middle slot with a 60 by 36 dp accent plate`() {
        measure("en-w360dp-h800dp-xhdpi", 1f) { activity, slot, icon ->
            val nav = activity.findViewById<ViewGroup>(R.id.swShellNav)
            assertEquals(5, nav.childCount)
            assertEquals(slot, nav.getChildAt(2))
            val widths = (0 until nav.childCount).map { nav.getChildAt(it).width }
            assertTrue("the five slots are equal", widths.max() - widths.min() <= 1)
            assertTrue("touch target >= 48dp", slot.width >= dp(48f) && slot.height >= dp(48f))
            assertTrue("one clickable focus target", slot.isClickable && slot.isFocusable && slot.isFocusableInTouchMode)
            val plate = slot.findViewById<View>(R.id.swNavScanPlate)
            // U1: the owner asked for a bigger Scan pill (52x30 -> 60x36). The shipped
            // 1.4.0 pill measured 51.9% of screen width, exactly like the Muse build, so
            // this pin is an explicit design change - never a silent weakening.
            assertEquals(dp(60f), plate.width)
            assertEquals(dp(36f), plate.height)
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
    fun `at 200 percent font the 60 by 36 plate keeps the target and the whole label`() {
        // U1: the enlarged plate must not cost the 48dp target or clip the caption.
        // The app caps the phone's 200% at 130% (FontScaleCap), so this is the real worst case.
        measure("en-w360dp-h800dp-xhdpi", 2f) { _, slot, icon ->
            val plate = slot.findViewById<View>(R.id.swNavScanPlate)
            assertEquals("the plate keeps its fixed 60dp", dp(60f), plate.width)
            assertEquals("the plate keeps its fixed 36dp", dp(36f), plate.height)
            assertTrue(
                "the slot is still a 48dp target",
                slot.width >= dp(48f) && slot.height >= dp(48f)
            )
            val label = (slot as ViewGroup).getChildAt(1) as TextView
            assertTrue("the caption is shown", label.isShown)
            assertTrue(
                "the caption is not clipped (${label.height}px for ${label.lineHeight}px lines)",
                label.height >= label.lineHeight
            )
            assertTrue(
                "the 22dp glyph still fits inside the plate",
                icon.width <= plate.width && icon.height <= plate.height
            )
        }
    }

    @Test(timeout = 120_000)
    fun `TalkBack hears one Button named for opening the camera in both languages`() {
        measure("en-w360dp-h800dp-xhdpi", 1f) { activity, disc, icon ->
            assertEquals(
                activity.getString(R.string.scan_capture_desc),
                disc.contentDescription?.toString()
            )
            assertEquals("Scan. Open camera.", disc.contentDescription.toString())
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
                "स्कैन। कैमरा खोलें।",
                disc.contentDescription.toString()
            )
        }
    }

    @Test(timeout = 60_000)
    fun `one Scan tap requests the camera and only a long press opens Create`() {
        measure("en-w360dp-h800dp-xhdpi", 1f) { activity, slot, _ ->
            assertTrue("the slot has a stateful press ripple", slot.foreground is RippleDrawable)
            assertNull("no ambient animator on Scan", SwMotion.ambientAnimator(slot))
            assertFalse("Scan is an action rather than a selected tab", slot.isSelected)
            var requests = 0
            activity.scanLauncher.cameraRequestForTest = { requests++ }
            assertTrue(slot.performClick())
            assertEquals("camera requested on first click", 1, requests)
            assertFalse(org.robolectric.shadows.ShadowDialog.getLatestDialog()?.isShowing == true)
            assertTrue(slot.performLongClick())
            assertEquals(1, requests)
            shadowOf(Looper.getMainLooper()).idle()
            val sheet = requireNotNull(org.robolectric.shadows.ShadowDialog.getLatestDialog())
            assertTrue("holding Scan opens Create", sheet.isShowing)
        }
    }
}
