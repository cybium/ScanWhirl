package com.scanwhirl.app.ui.shell

import android.graphics.Rect
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import androidx.test.core.app.ActivityScenario
import com.scanwhirl.app.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Regresses the actual API24 320dp Atlas case: both intent words must precede the decorative fade. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [24], qualifiers = "en-rIN-w320dp-h568dp-xhdpi")
class MuseCompactToolsFoldTest {
    @Test
    fun `split and extract are readable together before the compact dock`() {
        ActivityScenario.launch(ShellActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val root = activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as ViewGroup
                val dm = activity.resources.displayMetrics
                // Keep the native 24dp status and 48dp system navigation reservation even when
                // this synthetic window did not supply insets. No extra test-only search space.
                val w = (320f * dm.density).toInt()
                val h = (496f * dm.density).toInt()
                val width = View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY)
                val height = View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)
                fun layOut() {
                    repeat(2) {
                        root.measure(width, height)
                        root.layout(0, 0, w, h)
                    }
                }
                layOut()
                activity.findViewById<View>(R.id.swNavTools).performClick()
                shadowOf(Looper.getMainLooper()).idle()
                layOut()
                val body = activity.findViewById<ViewGroup>(R.id.swToolsBody)
                val item = ToolsHubScreen.tiles(body).single { it.tool?.id == "pages_by_range" }
                val label = item.labelView
                assertEquals("Split or extract", label.text.toString())
                assertEquals("Split or extract", item.contentDescription.toString())
                assertTrue("the named action remains live", item.isClickable && item.isEnabled)
                val minimum = (48f * dm.density).toInt()
                assertTrue("the whole tile still owns a 48dp target",
                    item.width >= minimum && item.height >= minimum)
                val labelLayout = requireNotNull(label.layout)
                assertTrue("both whole words were laid out",
                    labelLayout.lineCount > 0 &&
                        labelLayout.getLineEnd(labelLayout.lineCount - 1) == label.text.length)
                assertTrue("the action label never ellipsizes",
                    (0 until labelLayout.lineCount).all { labelLayout.getEllipsisCount(it) == 0 })

                val tab = activity.findViewById<ViewGroup>(R.id.swTabContent)
                val scroll = tab.getChildAt(0) as ScrollView
                val fade = (0 until tab.childCount)
                    .map { tab.getChildAt(it) }.first { it.tag == ShellActivity.DOCK_FADE }
                assertEquals(0, scroll.scrollY)
                assertTrue("viewport must model the short API 24 screen",
                    scroll.height <= (430f * dm.density).toInt())
                assertTrue("the remaining catalogue still scrolls", scroll.canScrollVertically(1))
                assertFalse("the decorative cue cannot consume a tap", fade.isClickable)
                fun inRoot(view: View): Rect = Rect(0, 0, view.width, view.height).also {
                    root.offsetDescendantRectToMyCoords(view, it)
                }
                val visibleStart = inRoot(scroll).top
                val fadeTop = inRoot(fade).top
                val action = inRoot(item)
                val wholeLabel = inRoot(label)
                assertTrue("the whole first-paint action is visible",
                    action.top >= visibleStart && action.bottom <= inRoot(scroll).bottom)
                assertTrue("neither command word sits behind the fade: $wholeLabel, $fadeTop",
                    wholeLabel.bottom <= fadeTop)
            }
        }
    }
}
