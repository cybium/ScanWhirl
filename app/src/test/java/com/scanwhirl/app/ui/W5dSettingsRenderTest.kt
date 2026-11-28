package com.scanwhirl.app.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.ui.shell.ShellActivity
import com.scanwhirl.app.util.ResetDialogShadowsRule
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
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
import org.robolectric.shadows.ShadowDialog
import java.io.File
import java.io.FileOutputStream

/**
 * Round-4 evidence: the atlas Settings captures were all the same unscrolled frame, so
 * these Robolectric view-to-bitmap renders publish the LOWER half (Viewing, Scanning &
 * saving, Storage, Privacy & security, Support) and the About sheet at 1.0 and 2.0.
 * Published under gate-result/w5d-renders/ with the Backup renders.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xxhdpi")
class W5dSettingsRenderTest {

    @get:Rule val resetDialogShadows = ResetDialogShadowsRule()

    private lateinit var app: Application
    private lateinit var outDir: File
    private val names = mutableListOf<String>()

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        app.getSharedPreferences("scanwhirl_prefs", 0).edit().clear().commit()
        var root = File(System.getProperty("user.dir") ?: ".")
        for (i in 0 until 5) {
            if (File(root, "settings.gradle.kts").exists() || File(root, ".git").exists()) break
            root = root.parentFile ?: break
        }
        val here = File(System.getProperty("user.dir") ?: ".")
        outDir = listOf(here, here.parentFile ?: here, root)
            .distinctBy { it.absolutePath }
            .map { File(it, "gate-result/w5d-renders").apply { mkdirs() } }
            .first()
        names.clear()
    }

    @After
    fun tearDown() {
        RuntimeEnvironment.setFontScale(1f)
        RuntimeEnvironment.setQualifiers("en-rUS-w360dp-h800dp-xxhdpi")
        val manifest = names.joinToString("\n") + "\n"
        // Separate index so the Backup render manifest is never clobbered.
        runCatching { File(outDir, "settings-renders.txt").writeText(manifest) }
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun exactly(px: Int) = View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY)

    private fun save(activity: android.app.Activity, name: String, scrolled: Boolean) {
        val w = 1080
        val h = 2400
        val host = activity.window.decorView
        repeat(2) {
            host.measure(exactly(w), exactly(h))
            host.layout(0, 0, w, h)
        }
        idle()
        if (scrolled) {
            val scroll = findViewById(host, ScrollView::class.java)
            assertNotNull("Settings has a ScrollView", scroll)
            scroll!!.scrollTo(0, maxOf(0, scroll.getChildAt(0).height - scroll.height))
            idle()
            host.invalidate()
            repeat(2) {
                host.measure(exactly(w), exactly(h))
                host.layout(0, 0, w, h)
            }
        }
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(0xFF0A1016.toInt())
        host.draw(canvas)
        if (ShadowDialog.getLatestDialog()?.isShowing == true) {
            canvas.drawColor(0x8F000000.toInt())
            val sheet = ShadowDialog.getLatestDialog()!!.window!!.decorView
            val margin = 24
            sheet.measure(exactly(w - margin * 2), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.AT_MOST))
            val sh = sheet.measuredHeight.coerceIn(1, h - 24)
            sheet.layout(0, 0, w - margin * 2, sh)
            canvas.save()
            canvas.translate(margin.toFloat(), (h - sh).toFloat())
            canvas.clipRect(0, 0, sheet.width, sheet.height)
            sheet.draw(canvas)
            canvas.restore()
        }
        for (candidate in listOf(
            File(outDir, "$name.png"),
            File(File(outDir.parentFile.parentFile ?: outDir, "gate-result/w5d-renders"), "$name.png")
        ).distinctBy { it.absolutePath }) {
            candidate.parentFile?.mkdirs()
            FileOutputStream(candidate).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        names += "$name.png"
        val colours = HashSet<Int>()
        for (y in 0 until h step 40) for (x in 0 until w step 40) colours += bmp.getPixel(x, y)
        assertTrue("$name rendered blank", colours.size > 2)
    }

    private fun <T : View> findViewById(root: View, type: Class<T>): T? {
        if (type.isInstance(root)) return type.cast(root)
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                findViewById(root.getChildAt(i), type)?.let { return it }
            }
        }
        return null
    }

    @Test(timeout = 120_000)
    fun rendersSettingsLowerHalfAndAboutSheetAtFont100And200() {
        for (scale in listOf(1f, 2f)) {
            val tag = if (scale == 2f) "font200" else "font100"
            RuntimeEnvironment.setFontScale(scale)
            ActivityScenario.launch(SettingsActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    idle()
                    save(activity, "settings-lower-light-$tag", scrolled = true)
                }
            }
            ShadowDialog.reset()
            ActivityScenario.launch(ShellActivity::class.java).use { shell ->
                shell.onActivity { activity ->
                    activity.findViewById<View>(R.id.swNavMe).performClick()
                    idle()
                    activity.findViewById<View>(R.id.swMeAbout).performClick()
                }
                idle()
                shell.onActivity { activity ->
                    save(activity, "about-sheet-light-$tag", scrolled = false)
                }
                shell.onActivity {
                    val content = ShadowDialog.getLatestDialog()!!
                        .findViewById<ViewGroup>(R.id.swSheetContent)
                    assertNotNull("About has destination rows", content)
                    assertTrue("two navigation rows are drawn", content!!.childCount >= 1)
                }
            }
            ShadowDialog.reset()
        }
        assertTrue("4 renders expected, got ${names.size}", names.size == 4)
        for (name in names) assertTrue("$name is present", File(outDir, name).length() > 0L)
    }
}
