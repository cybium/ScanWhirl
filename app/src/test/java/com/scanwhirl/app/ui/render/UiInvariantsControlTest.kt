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
import org.robolectric.RuntimeEnvironment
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

    @Test(timeout = 120_000)
    fun `a primary under the chrome fails`() {
        lateinit var primary: View
        val h = host {
            addView(
                FrameLayout(context).apply {
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, context.dp(96f)
                    )
                    addView(
                        filledButton(context, "Share", 0xFF007884.toInt()).also { primary = it },
                        FrameLayout.LayoutParams(context.dp(200f), context.dp(48f))
                    )
                    // A floating bar drawn over the primary, like the shell dock.
                    addView(
                        View(context).apply {
                            setBackgroundColor(Color.BLACK)
                            tag = "fake-chrome"
                        },
                        FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, context.dp(60f)
                        )
                    )
                }
            )
            addView(plainText(context, "Ready", 18f))
        }
        val chrome = h.content.findViewById<View>(View.generateViewId()) ?: run {
            val frame = h.content.getChildAt(0) as ViewGroup
            frame.getChildAt(1)
        }
        expectFail("overlapped by") {
            UiInvariants.check(
                h.activity, h.root, h.bitmap, "control-covered-primary",
                UiInvariants.Options(primary = listOf(primary), chrome = listOf(chrome))
            )
        }
    }

    @Test(timeout = 120_000)
    fun `text clipped inside a scroll with no range fails`() {
        val h = host {
            addView(filledButton(context, "Share", 0xFF007884.toInt()))
            val scroll = ScrollView(context).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, context.dp(100f)
                )
            }
            val body = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            body.addView(
                FrameLayout(context).apply {
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, context.dp(20f)
                    )
                    addView(
                        plainText(context, "Cut in a scroll", 20f).apply {
                            layoutParams = ViewGroup.LayoutParams(
                                context.dp(220f), context.dp(60f)
                            )
                        }
                    )
                }
            )
            scroll.addView(body)
            addView(scroll)
        }
        val primary = h.content.getChildAt(0)
        expectFail("cut by an ancestor") {
            UiInvariants.check(
                h.activity, h.root, h.bitmap, "control-scroll-clip",
                UiInvariants.Options(primary = listOf(primary))
            )
        }
    }

    @Test(timeout = 120_000)
    fun `an action sliver at 2 point 0 still fails`() {
        RuntimeEnvironment.setFontScale(2f)
        try {
            val h = host {
                addView(filledButton(context, "Share", 0xFF007884.toInt()))
                val scroll = ScrollView(context).apply {
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, context.dp(100f)
                    )
                }
                val body = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
                body.addView(View(context), ViewGroup.LayoutParams(1, context.dp(90f)))
                val sliver = filledButton(context, "More", 0xFF444444.toInt())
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
                    h.activity, h.root, h.bitmap, "control-sliver-200",
                    UiInvariants.Options(primary = listOf(primary), actions = listOf(sliver))
                )
            }
        } finally {
            RuntimeEnvironment.setFontScale(1f)
        }
    }

    /** A striped backdrop: the per-tile sampler must measure the local stripes, not skip. */
    private class Stripes(context: Context) : View(context) {
        override fun onDraw(canvas: Canvas) {
            for (x in 0 until width step 8) {
                canvas.drawColor(if ((x / 8) % 2 == 0) Color.BLACK else Color.WHITE)
                canvas.drawRect(
                    x.toFloat(), 0f, (x + 8).toFloat(), height.toFloat(),
                    android.graphics.Paint().apply {
                        color = if ((x / 8) % 2 == 0) Color.BLACK else Color.WHITE
                    }
                )
            }
        }
    }

    @Test(timeout = 120_000)
    fun `low contrast over a busy background fails locally`() {
        val h = host {
            addView(
                FrameLayout(context).apply {
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, context.dp(64f)
                    )
                    addView(
                        Stripes(context),
                        FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
                        )
                    )
                    addView(
                        TextView(context).apply {
                            text = "Grey on stripes"
                            setTextColor(0xFF8A8A8A.toInt())
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
                            layoutParams = FrameLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
                            )
                        }
                    )
                }
            )
            addView(filledButton(context, "Share", 0xFF007884.toInt()))
        }
        val primary = h.content.getChildAt(1)
        expectFail("text contrast") {
            UiInvariants.check(
                h.activity, h.root, h.bitmap, "control-busy-contrast",
                UiInvariants.Options(primary = listOf(primary))
            )
        }
    }

    @Test(timeout = 120_000)
    fun `text fully under an occluder is skipped, not failed`() {
        lateinit var occluder: View
        val h = host {
            addView(filledButton(context, "Share", 0xFF007884.toInt()))
            addView(
                FrameLayout(context).apply {
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, context.dp(64f)
                    )
                    addView(plainText(context, "Hidden line", 18f))
                    occluder = View(context).apply {
                        setBackgroundColor(Color.BLACK)
                    }
                    addView(
                        occluder,
                        FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
                        )
                    )
                }
            )
        }
        val primary = h.content.getChildAt(0)
        val report = UiInvariants.check(
            h.activity, h.root, h.bitmap, "control-occluded",
            UiInvariants.Options(
                primary = listOf(primary),
                occluders = listOf(occluder),
                checkTouchTargets = false
            )
        )
        assertTrue(
            "the occluded text is recorded as skipped: ${report.notes}",
            report.notes.any { it.contains("under") }
        )
    }


    @Test(timeout = 120_000)
    fun `a filled secondary that is not the declared primary fails`() {
        lateinit var declared: View
        val h = host {
            addView(plainText(context, "Ready", 18f).also { declared = it })
            addView(filledButton(context, "Share", 0xFF007884.toInt()))
        }
        expectFail("is not the declared primary") {
            UiInvariants.check(
                h.activity, h.root, h.bitmap, "control-filled-secondary",
                UiInvariants.Options(primary = listOf(declared))
            )
        }
    }


    @Test(timeout = 120_000)
    fun `a nav label under the scan disc fails`() {
        lateinit var label: View
        lateinit var disc: View
        val h = host {
            addView(filledButton(context, "Share", 0xFF007884.toInt()))
            addView(
                FrameLayout(context).apply {
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, context.dp(80f)
                    )
                    addView(plainText(context, "Vault", 14f).also { label = it })
                    disc = View(context).apply { setBackgroundColor(Color.BLACK) }
                    addView(disc, FrameLayout.LayoutParams(context.dp(56f), context.dp(56f)))
                }
            )
        }
        val primary = h.content.getChildAt(0)
        expectFail("overlapped by the scan disc") {
            UiInvariants.check(
                h.activity, h.root, h.bitmap, "control-nav-under-disc",
                UiInvariants.Options(
                    primary = listOf(primary),
                    navLabels = listOf(label),
                    disc = disc
                )
            )
        }
    }


    @Test(timeout = 120_000)
    fun `two text runs that touch in one row fail`() {
        val h = host {
            addView(filledButton(context, "Share", 0xFF007884.toInt()))
            addView(
                LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    addView(plainText(context, "Compress", 18f))
                    addView(plainText(context, "Done", 18f))
                }
            )
        }
        val primary = h.content.getChildAt(0)
        expectFail("touches") {
            UiInvariants.check(
                h.activity, h.root, h.bitmap, "control-text-touch",
                UiInvariants.Options(primary = listOf(primary))
            )
        }
    }

}
