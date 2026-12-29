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
import com.scanwhirl.app.util.LegacyAccessPrefs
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
 * Round-3 evidence: Hindi renders for the grown tool labels ("लिखा हुआ पढ़ें",
 * "शब्द खोजने वाली PDF बनाएँ") on the hub and in search at 320/360 dp and font 1.0/2.0.
 * The atlas has no Hindi leg, so these travel with the gate.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class Polish1HindiToolsRenderTest {

    @get:Rule val resetDialogShadows = ResetDialogShadowsRule()

    private data class Leg(val name: String, val qualifiers: String, val scale: Float, val widthDp: Int)

    private val legs = listOf(
        Leg("hi-320-font100", "hi-rIN-w320dp-h800dp-notnight-xhdpi", 1f, 320),
        Leg("hi-320-font200", "hi-rIN-w320dp-h800dp-notnight-xhdpi", 2f, 320),
        Leg("hi-360-font100", "hi-rIN-w360dp-h800dp-notnight-xhdpi", 1f, 360),
        Leg("hi-360-font200", "hi-rIN-w360dp-h800dp-notnight-xhdpi", 2f, 360)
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
        LegacyAccessPrefs.setTestOverride(ApplicationProvider.getApplicationContext(), null)
        if (::outDir.isInitialized) {
            File(outDir, "hindi-manifest.txt").writeText(names.joinToString("\n") + "\n")
        }
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun save(activity: android.app.Activity, name: String, widthDp: Int) {
        val density = activity.resources.displayMetrics.density
        val w = (widthDp * density).toInt()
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
        FileOutputStream(File(outDir, "$name.png")).use {
            bmp.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        val colours = HashSet<Int>()
        for (y in 0 until h step 20) for (x in 0 until w step 20) colours += bmp.getPixel(x, y)
        assertTrue("$name rendered blank", colours.size > 4)
        bmp.recycle()
        names += "$name.png"
    }

    @Test(timeout = 180_000)
    fun `hindi hub and search render whole labels at 320 and 360 in both fonts`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        LegacyAccessPrefs.setTestOverride(app, true)
        for (leg in legs) {
            RuntimeEnvironment.setQualifiers(leg.qualifiers)
            RuntimeEnvironment.setFontScale(leg.scale)
            ActivityScenario.launch(ShellActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    activity.findViewById<View>(R.id.swNavTools).performClick()
                    idle()
                    save(activity, "tools-hub-${leg.name}", leg.widthDp)
                    // The old acronym lands on the reading tools.
                    val search = activity.findViewById<android.widget.EditText>(R.id.swToolsSearch)
                    search.setText("ocr")
                    idle()
                    save(activity, "tools-search-ocr-${leg.name}", leg.widthDp)
                }
            }
        }
        assertTrue("8 Hindi renders expected, got ${names.size}", names.size == 8)
    }
}
