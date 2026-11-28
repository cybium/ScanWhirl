package com.scanwhirl.app.ui.render

import android.app.Activity
import android.graphics.Color
import android.os.Looper
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.scanwhirl.app.R
import com.scanwhirl.app.ui.shell.ShellActivity
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The Scan disc is the one control whose ink is a themed ColorStateList, and Robolectric serves
 * the previous variant's list inside one multi-variant loop. Each look therefore gets its own
 * fresh environment here: the light face uses the light on-accent ink, the dark face the dark
 * one, and both must clear the founder's 4.5:1 text / 3:1 icon floor.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScanDiscContrastTest {

    @Test(timeout = 120_000)
    @Config(sdk = [35], qualifiers = "en-rUS-w320dp-h640dp-notnight-xhdpi")
    fun `scan disc ink is legible on the light face`() = checkDisc(2f)

    @Test(timeout = 120_000)
    @Config(sdk = [35], qualifiers = "en-rUS-w320dp-h640dp-night-xhdpi")
    fun `scan disc ink is legible on the dark face`() = checkDisc(2f)

    @Test(timeout = 120_000)
    @Config(sdk = [35], qualifiers = "hi-rIN-w360dp-h800dp-night-xhdpi")
    fun `scan disc ink is legible on the hindi dark face`() = checkDisc(1f)

    private fun checkDisc(fontScale: Float) {
        RuntimeEnvironment.setFontScale(fontScale)
        val controller = Robolectric.buildActivity(ShellActivity::class.java).setup()
        try {
            val activity = controller.get()
            val root = activity.window.decorView
            val dm = activity.resources.displayMetrics
            repeat(3) {
                root.measure(
                    View.MeasureSpec.makeMeasureSpec(dm.widthPixels, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(dm.heightPixels, View.MeasureSpec.EXACTLY)
                )
                root.layout(0, 0, dm.widthPixels, dm.heightPixels)
                shadowOf(Looper.getMainLooper()).idle()
            }
            val face = activity.findViewById<View>(R.id.swNavScan)
            val caption = activity.findViewById<TextView>(R.id.uxL1ScanCaption)
            val icon = firstIcon(face)
            val bg = discFaceColor(activity, face)
                ?: com.scanwhirl.app.ui.kit.SwStyle.color(activity, R.color.sw_scan)
            val text = ColorUtils.calculateContrast(
                ColorUtils.compositeColors(caption.currentTextColor, bg), bg
            )
            assertTrue(
                "Scan caption contrast ${text} over #${Integer.toHexString(bg)}",
                text >= UiInvariants.TEXT_CONTRAST
            )
            val tint = icon?.imageTintList?.defaultColor
            assertTrue("the disc icon carries a tint", tint != null)
            val glyph = ColorUtils.calculateContrast(
                ColorUtils.compositeColors(tint!!, bg), bg
            )
            assertTrue(
                "Scan icon contrast $glyph over #${Integer.toHexString(bg)}",
                glyph >= UiInvariants.ICON_CONTRAST
            )
            // The whole screen still passes the reusable checks with the real colours.
            UiInvariants.check(
                activity = activity,
                root = root,
                variant = "scan-disc/font$fontScale",
                texts = listOf(R.id.uxL1ScanCaption),
                primary = listOf(face),
                contrast = true,
                touchTargets = true
            )
        } finally {
            RuntimeEnvironment.setFontScale(1f)
            controller.destroy()
        }
    }

    private fun firstIcon(view: View): ImageView? {
        if (view is ImageView) return view
        if (view is android.view.ViewGroup) {
            for (i in 0 until view.childCount) firstIcon(view.getChildAt(i))?.let { return it }
        }
        return null
    }

    /** The disc's visible face: the topmost opaque layer of its state-list layer-list. */
    private fun discFaceColor(activity: Activity, face: View): Int? {
        val drawable = face.background ?: return null
        val selectable = drawable as? android.graphics.drawable.StateListDrawable
        val layers = selectable?.current as? android.graphics.drawable.LayerDrawable ?: return null
        var colour: Int? = null
        for (i in 0 until layers.numberOfLayers) {
            val layer = layers.getDrawable(i) as? android.graphics.drawable.GradientDrawable
                ?: continue
            val solid = layer.color?.defaultColor ?: continue
            if (Color.alpha(solid) == 0) continue
            colour = colour?.let { ColorUtils.compositeColors(solid, it) } ?: solid
        }
        return colour
    }
}
