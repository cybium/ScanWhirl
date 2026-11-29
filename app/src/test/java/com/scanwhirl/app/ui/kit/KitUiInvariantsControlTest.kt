package com.scanwhirl.app.ui.kit

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.scanwhirl.app.R
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Negative controls for [KitUiInvariants]: each broken view must FAIL the same check that a real
 * component passes. Without these, a green kit render would not prove anything.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class KitUiInvariantsControlTest {

    @After
    fun tearDown() {
        RuntimeEnvironment.setFontScale(1f)
        RuntimeEnvironment.setQualifiers("en-rUS-w360dp-h800dp-notnight-xhdpi")
    }

    private fun activity(): Activity {
        RuntimeEnvironment.setQualifiers("en-rUS-w320dp-h800dp-notnight-xhdpi")
        return Robolectric.buildActivity(Activity::class.java).setup().get()
    }

    private fun layout(root: View, widthDp: Int = 320, heightDp: Int = 600) {
        val d = root.resources.displayMetrics.density
        root.measure(
            View.MeasureSpec.makeMeasureSpec((widthDp * d).toInt(), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec((heightDp * d).toInt(), View.MeasureSpec.EXACTLY)
        )
        root.layout(0, 0, root.measuredWidth, root.measuredHeight)
    }

    /** Invariants use isShown(); a bare view tree is not attached and would be skipped. */
    private fun attach(activity: Activity, root: View): View {
        activity.setContentView(root)
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        return root
    }

    private fun bitmap(root: View): Bitmap =
        Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888).also {
            root.draw(Canvas(it))
        }

    @Test
    fun a32dpTargetFailsTheTouchFloor() {
        val activity = activity()
        val tap = TextView(activity).apply {
            text = "Tap"
            isClickable = true
            setBackgroundColor(android.graphics.Color.LTGRAY)
        }
        val box = FrameLayout(activity).apply {
            addView(tap, FrameLayout.LayoutParams(
                SwStyle.dp(activity, 32f), SwStyle.dp(activity, 32f)
            ))
        }
        layout(box, 32, 32)
        assertTrue("the helper sees the small target", KitUiInvariants.targetTooSmall(tap))
        val root = FrameLayout(activity).apply { addView(box) }
        attach(activity, root)
        layout(root, 320, 200)
        val error = assertThrows(AssertionError::class.java) {
            KitUiInvariants.check(
                root, bitmap(root), "control-32dp",
                KitUiInvariants.Options(primary = listOf(tap))
            )
        }
        assertTrue(error.message!!.contains("under 48dp"))
    }

    @Test
    fun aMidWordBreakIsNotAccepted() {
        val activity = activity()
        val label = TextView(activity).apply {
            text = "Compress"
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 16f)
            isSingleLine = false
            layoutParams = ViewGroup.LayoutParams(
                SwStyle.dp(activity, 42f), ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        val root = FrameLayout(activity).apply {
            setPadding(SwStyle.dp(activity, 16f), 0, SwStyle.dp(activity, 16f), 0)
            addView(label)
        }
        attach(activity, root)
        layout(root, 320, 200)
        assertNotNull("the narrow label wraps", label.layout)
        val harm = KitUiInvariants.midWordBreak(label, label.layout!!)
        assertNotNull("a mid-word break must be detected: ${label.layout!!.lineCount}", harm)
        assertTrue(harm!!.contains("breaks inside a word"))
    }

    @Test
    fun anOverWideComponentFailsItsBound() {
        val activity = activity()
        val wide = View(activity).apply {
            setBackgroundColor(android.graphics.Color.GRAY)
        }
        val root = FrameLayout(activity).apply { addView(wide) }
        attach(activity, root)
        layout(root, 320, 200)
        assertEquals(SwStyle.dp(activity, 320f), wide.width)
        val error = assertThrows(AssertionError::class.java) {
            KitUiInvariants.check(
                root, bitmap(root), "control-wide",
                KitUiInvariants.Options(
                    primary = listOf(wide),
                    texts = listOf(wide),
                    maxWidths = listOf(wide to 244f),
                    checkTouchTargets = false,
                    checkContrast = false
                )
            )
        }
        assertTrue(error.message!!.contains("max 244.0dp"))
    }

    @Test
    fun twoFilledActionsFailTheSinglePrimaryRule() {
        val activity = activity()
        val root = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        repeat(2) { index ->
            root.addView(SwPrimaryBar(activity).apply {
                setPrimary("Save $index")
            })
        }
        attach(activity, root)
        layout(root, 320, 300)
        assertEquals(2, KitUiInvariants.filledActions(root).size)
        val error = assertThrows(AssertionError::class.java) {
            KitUiInvariants.check(
                root, bitmap(root), "control-two-primaries",
                KitUiInvariants.Options(
                    primary = listOf(root.findViewById(R.id.swPrimaryAction)),
                    checkTouchTargets = false
                )
            )
        }
        assertTrue(error.message!!.contains("filled actions"))
    }

    @Test
    fun anOverlappingBarFailsTheNoCoverRule() {
        val activity = activity()
        val root = FrameLayout(activity)
        val content = View(activity).apply { setBackgroundColor(android.graphics.Color.WHITE) }
        val bar = SwPrimaryBar(activity).apply { setPrimary("Save") }
        root.addView(content, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ))
        root.addView(bar, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT,
            android.view.Gravity.BOTTOM
        ))
        attach(activity, root)
        layout(root, 320, 500)
        val error = assertThrows(AssertionError::class.java) {
            KitUiInvariants.check(
                root, bitmap(root), "control-overlap",
                KitUiInvariants.Options(
                    primary = listOf(root.findViewById(R.id.swPrimaryAction)),
                    noOverlap = listOf(content to bar)
                )
            )
        }
        assertTrue(error.message!!.contains("overlaps"))
    }
}
