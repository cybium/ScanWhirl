package com.scanwhirl.app.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import android.widget.TextView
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
 * saving, Storage, Privacy & security, Support), the Appearance/Language/Scanning band
 * (including the Auto enhance subtitle at 1.0 AND 2.0) and the About sheet, in light and
 * dark. Published under gate-result/w5d-renders/ with the Backup renders.
 *
 * POLISH1 adds the dark legs and the Appearance band: the previous run proved the 1.0
 * auto-enhance line but had no pixels for it at 2.0, and every About/round-3 fix was
 * light-only.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xxhdpi")
class W5dSettingsRenderTest {

    @get:Rule val resetDialogShadows = ResetDialogShadowsRule()

    private data class Leg(val name: String, val qualifiers: String, val scale: Float)

    private val legs = listOf(
        Leg("light-font100", "en-rUS-w360dp-h800dp-notnight-xxhdpi", 1f),
        Leg("light-font200", "en-rUS-w360dp-h800dp-notnight-xxhdpi", 2f),
        Leg("dark-font100", "en-rUS-w360dp-h800dp-night-xxhdpi", 1f),
        Leg("dark-font200", "en-rUS-w360dp-h800dp-night-xxhdpi", 2f)
    )

    private lateinit var app: Application
    private lateinit var outDir: File
    private lateinit var outDirs: List<File>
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
        // Write to every candidate so the repo-root copy is the one the gate uploads.
        outDirs = listOf(here, here.parentFile ?: here, root)
            .distinctBy { it.absolutePath }
            .map { File(it, "gate-result/w5d-renders").apply { mkdirs() } }
        outDir = outDirs.first()
        names.clear()
    }

    @After
    fun tearDown() {
        RuntimeEnvironment.setFontScale(1f)
        RuntimeEnvironment.setQualifiers("en-rUS-w360dp-h800dp-xxhdpi")
        val manifest = names.joinToString("\n") + "\n"
        // Separate index so the Backup render manifest is never clobbered.
        for (dir in outDirs) runCatching { File(dir, "settings-renders.txt").writeText(manifest) }
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun exactly(px: Int) = View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY)

    private fun save(activity: android.app.Activity, name: String, scrollTo: Int?) {
        val w = 1080
        val h = 2400
        val host = activity.window.decorView
        repeat(2) {
            host.measure(exactly(w), exactly(h))
            host.layout(0, 0, w, h)
        }
        idle()
        if (scrollTo != null) {
            val scroll = findViewById(host, ScrollView::class.java)
            assertNotNull("Settings has a ScrollView", scroll)
            val max = maxOf(0, scroll!!.getChildAt(0).height - scroll.height)
            scroll.scrollTo(0, scrollTo.coerceIn(0, max))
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
        for (dir in outDirs) {
            FileOutputStream(File(dir, "$name.png")).use {
                bmp.compress(Bitmap.CompressFormat.PNG, 100, it)
            }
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

    /** y of [id] inside the ScrollView's content, so the render can start at that row. */
    private fun scrollOffsetFor(activity: android.app.Activity, id: Int): Int {
        val host = activity.window.decorView
        val target = host.findViewById<View>(id)
        assertNotNull("settings row $id exists", target)
        val scroll = findViewById(host, ScrollView::class.java)
        assertNotNull("Settings has a ScrollView", scroll)
        // The previous render scrolled to the bottom; content coordinates must be measured
        // from an unscrolled viewport.
        scroll!!.scrollTo(0, 0)
        val rect = android.graphics.Rect()
        target!!.getDrawingRect(rect)
        scroll.offsetDescendantRectToMyCoords(target, rect)
        return maxOf(0, rect.top - 24)
    }

    private fun textViews(root: View): List<TextView> {
        val out = mutableListOf<TextView>()
        fun walk(v: View) {
            if (v is TextView) out += v
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(root)
        return out
    }

    @Test(timeout = 180_000)
    fun rendersSettingsBandsAndAboutSheetInLightDarkAtFont100And200() {
        for (leg in legs) {
            RuntimeEnvironment.setQualifiers(leg.qualifiers)
            RuntimeEnvironment.setFontScale(leg.scale)

            ActivityScenario.launch(SettingsActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    idle()
                    val host = activity.window.decorView
                    save(activity, "settings-top-${leg.name}", scrollTo = 0)
                    save(activity, "settings-lower-${leg.name}", scrollTo = Int.MAX_VALUE)

                    // The Appearance/Language/Scanning band: the only 2.0 pixels of the
                    // Auto enhance row, whose subtitle once broke into "as taken." alone.
                    val autoEnhance = scrollOffsetFor(activity, R.id.rowAutoEnhance)
                    save(activity, "settings-appearance-${leg.name}", scrollTo = autoEnhance)

                    val summary = activity.getString(R.string.settings_auto_enhance_summary)
                    val label = textViews(host).firstOrNull { it.text?.toString() == summary }
                    assertNotNull("the Auto enhance subtitle is on the screen", label)
                    val lines = checkNotNull(label!!.layout) {
                        "the Auto enhance subtitle has no laid-out text"
                    }
                    for (line in 0 until lines.lineCount) {
                        assertEquals(
                            "the Auto enhance subtitle is clipped on line $line at ${leg.name}",
                            0, lines.getEllipsisCount(line)
                        )
                    }
                    assertTrue(
                        "the Auto enhance subtitle is cut off at ${leg.name}",
                        label.height >= label.paddingTop + label.paddingBottom + lines.height
                    )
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
                    save(activity, "about-sheet-${leg.name}", scrollTo = null)
                }
                shell.onActivity {
                    val content = ShadowDialog.getLatestDialog()!!
                        .findViewById<ViewGroup>(R.id.swSheetContent)
                    assertNotNull("About has destination rows", content)
                    // POLISH1: the old >= 1 on the wrapper let a dropped Privacy policy
                    // row pass; the About sheet must always show both destinations.
                    assertEquals("About shows one destination container", 1, content!!.childCount)
                    val rows = content.getChildAt(0) as ViewGroup
                    assertEquals(
                        "About must show exactly two destination rows",
                        2, rows.childCount
                    )
                }
            }
            ShadowDialog.reset()
        }
        assertEquals("16 renders expected, got ${names.size}", 16, names.size)
        for (name in names) assertTrue("$name is present", File(outDir, name).length() > 0L)
    }
}
