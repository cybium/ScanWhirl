package com.scanwhirl.app.ui.render

import android.app.Activity
import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Negative controls for [UiInvariants]: every invariant is proven red against a deliberately
 * broken layout, and one clean layout is proven green. Without this the harness could be
 * vacuous — a green gate would only mean "nothing was checked".
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w320dp-h640dp-xhdpi")
class UiInvariantsControlTest {

    private val app: Application = ApplicationProvider.getApplicationContext()

    private class Host(val activity: Activity, val root: View, val bitmap: Bitmap, val content: ViewGroup)

    private fun host(content: ViewGroup.() -> Unit): Host {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        val page = FrameLayout(activity).apply {
            setBackgroundColor(Color.WHITE)
            id = View.generateViewId()
        }
        val column = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        column.content()
        page.addView(column)
        activity.setContentView(page)
        shadowOf(Looper.getMainLooper()).idle()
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
        val bitmap = Bitmap.createBitmap(dm.widthPixels, dm.heightPixels, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).apply {
            drawColor(Color.WHITE)
            root.draw(this)
        }
        return Host(activity, root, bitmap, column)
    }

    private fun Context.dp(value: Float): Int = (value * resources.displayMetrics.density).toInt()

    private fun filledButton(context: Context, label: String, fill: Int): Button =
        Button(context).apply {
            text = label
            setTextColor(Color.WHITE)
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(fill)
                cornerRadius = context.dp(12f).toFloat()
            }
            minimumHeight = context.dp(48f)
            isClickable = true
            layoutParams = ViewGroup.LayoutParams(context.dp(200f), context.dp(48f))
        }

    private fun plainText(
        context: Context,
        value: String,
        sizeSp: Float,
        widthDp: Float = 220f
    ): TextView =
        TextView(context).apply {
            text = value
            setTextColor(Color.BLACK)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
            layoutParams = ViewGroup.LayoutParams(context.dp(widthDp), ViewGroup.LayoutParams.WRAP_CONTENT)
        }

    private fun expectFail(marker: String, block: () -> Unit) {
        try {
            block()
            fail("the invariant did not fail; expected a message containing '$marker'")
        } catch (error: AssertionError) {
            val message = error.message.orEmpty()
            if (!message.contains(marker)) throw error
        }
    }

    @Test(timeout = 120_000)
    fun `a clean layout passes`() {
        val h = host {
            addView(plainText(context, "Ready", 18f))
            addView(filledButton(context, "Share", 0xFF007884.toInt()))
        }
        val primary = h.content.getChildAt(1)
        UiInvariants.check(
            h.activity, h.root, h.bitmap, "control-clean",
            UiInvariants.Options(primary = listOf(primary), minFilledPrimaries = 1)
        )
    }

    @Test(timeout = 120_000)
    fun `a mid-word break fails`() {
        val h = host {
            addView(plainText(context, "Watermark", 30f, widthDp = 80f))
            addView(filledButton(context, "Share", 0xFF007884.toInt()))
        }
        val primary = h.content.getChildAt(1)
        expectFail("breaks inside a word") {
            UiInvariants.check(
                h.activity, h.root, h.bitmap, "control-midword",
                UiInvariants.Options(primary = listOf(primary))
            )
        }
    }

    @Test(timeout = 120_000)
    fun `text clipped by an ancestor fails`() {
        val h = host {
            addView(
                FrameLayout(context).apply {
                    layoutParams = ViewGroup.LayoutParams(context.dp(240f), context.dp(20f))
                    addView(
                        plainText(context, "Cut in half", 20f).apply {
                            layoutParams = ViewGroup.LayoutParams(
                                context.dp(220f), context.dp(60f)
                            )
                        }
                    )
                }
            )
            addView(filledButton(context, "Share", 0xFF007884.toInt()))
        }
        val primary = h.content.getChildAt(1)
        expectFail("cut by an ancestor") {
            UiInvariants.check(
                h.activity, h.root, h.bitmap, "control-clip",
                UiInvariants.Options(primary = listOf(primary))
            )
        }
    }

    @Test(timeout = 120_000)
    fun `an action sliver at the fold fails`() {
        val h = host {
            addView(filledButton(context, "Share", 0xFF007884.toInt()))
            val scroll = ScrollView(context).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, context.dp(100f)
                )
            }
            val body = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            body.addView(View(context), ViewGroup.LayoutParams(1, context.dp(90f)))
            val sliver = filledButton(context, "More", 0xFF444444.toInt()).apply {
                text = "More"
            }
            body.addView(sliver)
            body.addView(View(context), ViewGroup.LayoutParams(1, context.dp(200f)))
            scroll.addView(body)
            addView(scroll)
        }
        val primary = h.content.getChildAt(0)
        val sliver = ((h.content.getChildAt(1) as ScrollView).getChildAt(0) as ViewGroup)
            .getChildAt(1)
        expectFail("sliver at the fold") {
            UiInvariants.check(
                h.activity, h.root, h.bitmap, "control-sliver",
                UiInvariants.Options(primary = listOf(primary), actions = listOf(sliver))
            )
        }
    }

    @Test(timeout = 120_000)
    fun `two filled primaries fail`() {
        val h = host {
            addView(filledButton(context, "Share", 0xFF007884.toInt()))
            addView(filledButton(context, "Save", 0xFFB03A2E.toInt()))
        }
        val primary = h.content.getChildAt(0)
        expectFail("filled primary buttons") {
            UiInvariants.check(
                h.activity, h.root, h.bitmap, "control-two-filled",
                UiInvariants.Options(primary = listOf(primary), maxFilledPrimaries = 1)
            )
        }
    }

    @Test(timeout = 120_000)
    fun `low contrast text fails from the pixels`() {
        val h = host {
            addView(
                TextView(context).apply {
                    text = "Almost invisible"
                    setTextColor(0xFFAAB2B5.toInt())
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
                    setBackgroundColor(0xFFB9C0C2.toInt())
                    gravity = Gravity.CENTER
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, context.dp(56f)
                    )
                }
            )
            addView(filledButton(context, "Share", 0xFF007884.toInt()))
        }
        val primary = h.content.getChildAt(1)
        expectFail("text contrast") {
            UiInvariants.check(
                h.activity, h.root, h.bitmap, "control-contrast",
                UiInvariants.Options(primary = listOf(primary))
            )
        }
    }

    @Test(timeout = 120_000)
    fun `a screen that declares nothing fails`() {
        val h = host {
            addView(plainText(context, "Ready", 18f))
        }
        expectFail("must name its primary") {
            UiInvariants.check(
                h.activity, h.root, h.bitmap, "control-no-primary",
                UiInvariants.Options(primary = emptyList())
            )
        }
    }
}
