package com.scanwhirl.app.ui.tools

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.ui.shell.ShellActivity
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
 * Round-4 evidence: the Pro header/first screen at font 2.0 on 320 and 360 dp in both themes
 * (the review asked for a 2.0 Pro-header render; the atlas only carries 1.0).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class Polish1ProHeaderRenderTest {

    @get:Rule val resetDialogShadows = ResetDialogShadowsRule()

    private data class Leg(val name: String, val qualifiers: String, val widthDp: Int)

    private val legs = listOf(
        Leg("pro-320-light-font200", "en-rUS-w320dp-h800dp-notnight-xhdpi", 320),
        Leg("pro-320-dark-font200", "en-rUS-w320dp-h800dp-night-xhdpi", 320),
        Leg("pro-360-light-font200", "en-rUS-w360dp-h800dp-notnight-xhdpi", 360),
        Leg("pro-360-dark-font200", "en-rUS-w360dp-h800dp-night-xhdpi", 360)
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
            File(outDir, "pro-manifest.txt").writeText(names.joinToString("\n") + "\n")
        }
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    @Test(timeout = 120_000)
    fun `pro header renders at font 2 on 320 and 360 in both themes`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        // A Free build so the Pro screen (header + CTA) is the real one.
        ProGate.setTestOverride(app, false)
        RuntimeEnvironment.setFontScale(2f)

        for (leg in legs) {
            RuntimeEnvironment.setQualifiers(leg.qualifiers)
            ActivityScenario.launch(ShellActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    idle()
                    activity.showPro()
                    idle()
                    assertTrue(
                        "${leg.name}: the Pro screen is shown",
                        activity.findViewById<View>(R.id.swProScreen)?.isShown == true
                    )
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
                    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                    val canvas = Canvas(bmp)
                    canvas.drawColor(0xFF0A1016.toInt())
                    host.draw(canvas)
                    val name = "${leg.name}.png"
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
        assertTrue("4 Pro renders expected, got ${names.size}", names.size == 4)
    }
}
