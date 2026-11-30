package com.scanwhirl.app.ui.kit

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.LayerDrawable
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.View
import android.widget.FrameLayout
import android.widget.ScrollView
import androidx.core.graphics.ColorUtils
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "en-w360dp-h800dp-night-xhdpi")
class VfxKitPaintTest {
    private val context
        get() = ContextThemeWrapper(ApplicationProvider.getApplicationContext(), R.style.Theme_ScanWhirl)

    @Test
    fun `idle card edge is quiet but its focus outline stays functional`() {
        val ctx = context
        val card = SwStyle.card(ctx)
        val quiet = Bitmap.createBitmap(120, 120, Bitmap.Config.ARGB_8888)
        card.setBounds(0, 0, 120, 120)
        card.draw(Canvas(quiet))
        assertEquals(Color.rgb(44, 56, 63), quiet.getPixel(60, 1))

        val focus = SwStyle.focusForeground(ctx)
        focus.state = intArrayOf(android.R.attr.state_focused)
        focus.setBounds(0, 0, 120, 120)
        focus.draw(Canvas(quiet))
        assertTrue(ColorUtils.calculateContrast(quiet.getPixel(60, 1), quiet.getPixel(60, 20)) >= 3.0)
    }

    @Test
    fun `a compact switch centers its 44 by 24dp track and 16dp thumb in a 48dp target`() {
        val ctx = context
        val switch = SwCompactSwitch(ctx)
        val target = SwStyle.dp(ctx, 48f)
        layout(switch, target, target)
        val image = snapshot(switch)
        val track = switch.trackDrawable.bounds
        val thumb = (switch.thumbDrawable as LayerDrawable).getDrawable(0).bounds
        assertEquals(SwStyle.dp(ctx, 44f), track.width())
        assertEquals(SwStyle.dp(ctx, 24f), track.height())
        assertEquals(target / 2, track.centerX())
        assertEquals(target / 2, track.centerY())
        assertEquals(SwStyle.dp(ctx, 16f), thumb.width())
        assertEquals(SwStyle.dp(ctx, 16f), thumb.height())
        assertEquals(track.centerY(), thumb.centerY())
        val off = image.getPixel(track.centerX(), track.centerY())
        assertEquals(Color.rgb(102, 119, 127), off)
        assertTrue(ColorUtils.calculateContrast(off, SwStyle.color(ctx, R.color.tok_surface_2)) >= 3.0)
        assertFalse(switch.isChecked)
        switch.performClick()
        assertTrue("the control still checks through SwitchCompat", switch.isChecked)
    }

    @Test
    fun `scrolling alone paints a 2dp thumb inset 4dp which clears when idle`() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val activity = controller.get()
            val host = FrameLayout(activity)
            val scroll = ScrollView(activity).apply {
                addView(View(activity), FrameLayout.LayoutParams(-1, 600))
            }
            host.addView(scroll, FrameLayout.LayoutParams(-1, -1))
            activity.setContentView(host)
            val thumb = SwStyle.ScrollThumb(host, scroll)
            layout(host, 200, 200)
            assertFalse("the stock indicator is disabled", scroll.isVerticalScrollBarEnabled)
            val before = snapshot(host)
            scroll.scrollTo(0, 100)
            // ViewRootImpl dispatches this before drawing a scrolled frame on device.
            ReflectionHelpers.callInstanceMethod<Unit>(host.viewTreeObserver, "dispatchOnScrollChanged")
            val after = snapshot(host)
            val right = host.width - SwStyle.dp(activity, 4f)
            val left = right - SwStyle.dp(activity, 2f)
            val color = Color.argb(179, 86, 100, 108)
            for (x in left until right) {
                val pixel = after.getPixel(x, 50)
                for (channel in listOf(Color::alpha, Color::red, Color::green, Color::blue)) {
                    assertTrue(kotlin.math.abs(channel(color) - channel(pixel)) <= 1)
                }
            }
            assertEquals(0, before.getPixel(left, 50))
            assertEquals(0, after.getPixel(left - 1, 50))
            assertEquals(0, after.getPixel(right, 50))
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(301))
            assertEquals(0, snapshot(host).getPixel(left, 50))
            thumb.dispose()
        } finally {
            controller.pause().stop().destroy()
        }
    }

    private fun layout(view: View, width: Int, height: Int) {
        view.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY)
        )
        view.layout(0, 0, width, height)
    }

    private fun snapshot(view: View): Bitmap =
        Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also {
            view.draw(Canvas(it))
        }
}
