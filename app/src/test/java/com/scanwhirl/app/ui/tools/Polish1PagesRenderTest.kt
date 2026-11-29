package com.scanwhirl.app.ui.tools

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.util.ProGate
import com.scanwhirl.app.util.ResetDialogShadowsRule
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream

/**
 * R2 evidence (POLISH1 acceptance): the merged Pages screen's DEFAULT state (One new PDF
 * selected, both outcomes named) at 320 and 360 dp, font 1.0 and 2.0, light and dark.
 * Published under gate-result/polish1-renders/ so the pixels travel with the gate.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class Polish1PagesRenderTest {

    @get:Rule val resetDialogShadows = ResetDialogShadowsRule()

    private data class Leg(val name: String, val qualifiers: String, val scale: Float, val widthDp: Int)

    private val legs = listOf(
        Leg("320-light-font100", "en-rUS-w320dp-h800dp-notnight-xhdpi", 1f, 320),
        Leg("320-light-font200", "en-rUS-w320dp-h800dp-notnight-xhdpi", 2f, 320),
        Leg("320-dark-font100", "en-rUS-w320dp-h800dp-night-xhdpi", 1f, 320),
        Leg("320-dark-font200", "en-rUS-w320dp-h800dp-night-xhdpi", 2f, 320),
        Leg("360-light-font100", "en-rUS-w360dp-h800dp-notnight-xhdpi", 1f, 360),
        Leg("360-light-font200", "en-rUS-w360dp-h800dp-notnight-xhdpi", 2f, 360),
        Leg("360-dark-font100", "en-rUS-w360dp-h800dp-night-xhdpi", 1f, 360),
        Leg("360-dark-font200", "en-rUS-w360dp-h800dp-night-xhdpi", 2f, 360)
    )

    private lateinit var outDir: File
    private val names = mutableListOf<String>()

    @Before
    fun setUp() {
        var root = File(System.getProperty("user.dir") ?: ".")
        for (i in 0 until 5) {
            if (File(root, "settings.gradle.kts").exists() || File(root, ".git").exists()) break
            root = root.parentFile ?: break
        }
        outDir = File(root, "gate-result/polish1-renders").apply { mkdirs() }
        names.clear()
    }

    @After
    fun tearDown() {
        RuntimeEnvironment.setFontScale(1f)
        RuntimeEnvironment.setQualifiers("en-rUS-w360dp-h800dp-xhdpi")
        ProGate.setTestOverride(ApplicationProvider.getApplicationContext(), null)
        if (::outDir.isInitialized) {
            File(outDir, "pages-manifest.txt").writeText(names.joinToString("\n") + "\n")
        }
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    @Test
    fun `merged pages default state renders at 320 and 360 in both fonts and themes`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        ProGate.setTestOverride(app, true)

        for (leg in legs) {
            RuntimeEnvironment.setQualifiers(leg.qualifiers)
            RuntimeEnvironment.setFontScale(leg.scale)
            ActivityScenario.launch<ToolSetupActivity>(
                ToolSetupActivity.intent(app, "pages_by_range")
            ).use { scenario ->
                scenario.onActivity { activity ->
                    idle()
                    val density = activity.resources.displayMetrics.density
                    val w = (leg.widthDp * density).toInt()
                    val h = (800 * density).toInt()
                    val host = activity.window.decorView
                    repeat(2) {
                        host.measure(
                            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)
                        )
                        host.layout(0, 0, w, h)
                    }
                    idle()
                    // The default is the one-PDF outcome; both names are visible.
                    assertTrue(
                        "${leg.name}: One new PDF is the default",
                        activity.findViewById<View>(R.id.toolSetupRangeOne).isSelected
                    )
                    assertTrue(
                        "${leg.name}: Separate files is offered",
                        activity.findViewById<View>(R.id.toolSetupRangeSeparate) != null
                    )
                    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                    val canvas = Canvas(bmp)
                    canvas.drawColor(0xFF0A1016.toInt())
                    host.draw(canvas)
                    val name = "pages_by_range-${leg.name}.png"
                    FileOutputStream(File(outDir, name)).use {
                        bmp.compress(Bitmap.CompressFormat.PNG, 100, it)
                    }
                    val colours = HashSet<Int>()
                    for (y in 0 until h step 20) for (x in 0 until w step 20) colours += bmp.getPixel(x, y)
                    assertTrue("$name rendered blank", colours.size > 4)
                    bmp.recycle()
                    names += name
                }
            }
        }
        assertTrue("8 renders expected, got ${names.size}", names.size == 8)
    }
}
