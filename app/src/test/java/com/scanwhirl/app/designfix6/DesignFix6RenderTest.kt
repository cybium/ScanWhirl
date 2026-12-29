package com.scanwhirl.app.designfix6

import android.app.Application
import android.app.Dialog
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.widget.EditText
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.store.DocFixtures
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.ui.kit.SwSegmentedControl
import com.scanwhirl.app.ui.protect.LockToolsActivity
import com.scanwhirl.app.ui.tools.ToolSetupActivity
import com.scanwhirl.app.util.LegacyAccessPrefs
import com.scanwhirl.app.util.ResetDialogShadowsRule
import org.junit.After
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
 * Design-fix 6 render evidence. The "before" frames are the atlas/polish frames cited in
 * GPT-DESIGN-REVIEW; these are the matching "after" frames from this tree, published as
 * gate-result/designfix6-renders/ so the pixels travel with the gate artifact.
 *
 * Legs: ET1 (ZIP with no Options heading, Long image with its fact and no heading),
 * ET2 (Pages empty state with a disabled Continue; Pages with a real range), the Merge
 * prospective note, Unlock's one-action empty state and a selected chip's ink.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class DesignFix6RenderTest {

    @get:Rule val resetDialogShadows = ResetDialogShadowsRule()

    private val app: Application get() = ApplicationProvider.getApplicationContext()
    private val repo get() = ScanRepository(app)

    private lateinit var outDir: File

    @Before
    fun setUp() {
        var root = File(System.getProperty("user.dir") ?: ".")
        for (i in 0 until 5) {
            if (File(root, "settings.gradle.kts").exists() || File(root, ".git").exists()) break
            root = root.parentFile ?: break
        }
        outDir = File(root, "gate-result/designfix6-renders").apply { mkdirs() }
        LegacyAccessPrefs.setTestOverride(app, true)
    }

    @After
    fun tearDown() {
        RuntimeEnvironment.setFontScale(1f)
        RuntimeEnvironment.setQualifiers("en-rUS-w360dp-h800dp-xhdpi")
        LegacyAccessPrefs.setTestOverride(app, null)
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun waitUntil(timeoutMs: Long = 10_000, condition: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            idle()
            if (condition()) return true
            Thread.sleep(25)
        }
        idle()
        return condition()
    }

    private fun leg(qualifiers: String, scale: Float) {
        RuntimeEnvironment.setQualifiers(qualifiers)
        RuntimeEnvironment.setFontScale(scale)
    }

    /** True once the real source rows (not the empty hint) are on screen. */
    private fun hasRows(activity: android.app.Activity): Boolean {
        val host = activity.findViewById<android.widget.LinearLayout>(R.id.toolSetupSource)
            ?: return false
        return (0 until host.childCount).any { host.getChildAt(it).id == R.id.toolSetupDocRow }
    }

    /** Draw one activity's window exactly as laid out, at [widthDp] x 800 dp. */
    private fun renderActivity(
        activity: android.app.Activity,
        name: String,
        widthDp: Int
    ) {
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
        save(host, name, w, h)
    }

    /** Draw one dialog sheet root on the app's dark canvas. */
    private fun renderDialog(dialog: Dialog, name: String, widthDp: Int) {
        val root = requireNotNull(dialog.findViewById<View>(R.id.docPickerSheetRoot))
        val density = root.resources.displayMetrics.density
        val w = (widthDp * density).toInt()
        val h = (800 * density).toInt()
        // The real sheet is full width in the dialog window. Measuring it narrower and then
        // drawing at the origin (parent translation is not applied here) made the harness's
        // frame look left-aligned with a gap on the right; it is a harness artefact, not the app.
        root.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.AT_MOST)
        )
        root.layout(0, 0, root.measuredWidth, root.measuredHeight)
        idle()
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(0xFF0A1016.toInt())
        root.draw(canvas)
        saveBitmap(bmp, name, w, h)
        bmp.recycle()
    }

    private fun save(host: View, name: String, w: Int, h: Int) {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(0xFF0A1016.toInt())
        host.draw(canvas)
        saveBitmap(bmp, name, w, h)
        bmp.recycle()
    }

    private fun saveBitmap(bmp: Bitmap, name: String, w: Int, h: Int) {
        FileOutputStream(File(outDir, name)).use {
            bmp.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        val colours = HashSet<Int>()
        for (y in 0 until h step 20) for (x in 0 until w step 20) colours += bmp.getPixel(x, y)
        check(colours.size > 4) { "$name rendered blank" }
    }

    @Test(timeout = 180_000)
    fun `design fix 6 after renders`() {
        // ---- empty library (must come before any fixture is saved) ----
        leg("en-rUS-w320dp-h800dp-night-xhdpi", 2f)
        ActivityScenario.launch<ToolSetupActivity>(
            ToolSetupActivity.intent(app, "pages_by_range")
        ).use { scenario ->
            scenario.onActivity { activity ->
                waitUntil {
                    activity.findViewById<View>(R.id.toolSetupSource)?.let { it as android.widget.LinearLayout }
                        ?.childCount == 1
                }
                idle()
                renderActivity(activity, "pages-empty-320-dark-font200.png", 320)
            }
        }

        leg("en-rUS-w360dp-h800dp-notnight-xhdpi", 1f)
        ActivityScenario.launch<LockToolsActivity>(
            LockToolsActivity.intent(app, LockToolsActivity.MODE_UNLOCK)
        ).use { scenario ->
            scenario.onActivity {
                val dialog = requireNotNull(ShadowDialog.getLatestDialog())
                renderDialog(dialog, "unlock-empty-360-light.png", 360)
                dialog.dismiss()
            }
        }

        // ---- a real library for the remaining legs ----
        DocFixtures.saved(repo, app, pages = 3, name = "Fictional range source")
        DocFixtures.saved(repo, app, pages = 2, name = "Fictional second source")

        leg("en-rUS-w360dp-h800dp-notnight-xhdpi", 1f)
        ActivityScenario.launch<ToolSetupActivity>(
            ToolSetupActivity.intent(app, "pages_by_range")
        ).use { scenario ->
            scenario.onActivity { activity ->
                waitUntil { hasRows(activity) }
                requireNotNull(activity.findViewById<SwSegmentedControl>(R.id.toolSetupRangeMode))
                activity.findViewById<EditText>(R.id.toolSetupRanges).setText("1-2")
                idle()
                renderActivity(activity, "pages-valid-range-360-light.png", 360)
            }
        }

        leg("en-rUS-w360dp-h800dp-notnight-xhdpi", 1f)
        ActivityScenario.launch<ToolSetupActivity>(ToolSetupActivity.intent(app, "merge")).use { scenario ->
            scenario.onActivity { activity ->
                val name = requireNotNull(activity.findViewById<EditText>(R.id.toolSetupName))
                waitUntil { name.text.toString().isNotBlank() }
                idle()
                renderActivity(activity, "merge-prospective-360-light.png", 360)
            }
        }

        leg("en-rUS-w360dp-h800dp-night-xhdpi", 1f)
        ActivityScenario.launch<ToolSetupActivity>(ToolSetupActivity.intent(app, "zip")).use { scenario ->
            scenario.onActivity { activity ->
                waitUntil { hasRows(activity) }
                idle()
                renderActivity(activity, "zip-no-options-360-dark.png", 360)
            }
        }

        leg("en-rUS-w360dp-h800dp-notnight-xhdpi", 1f)
        ActivityScenario.launch<ToolSetupActivity>(
            ToolSetupActivity.intent(app, "long_image")
        ).use { scenario ->
            scenario.onActivity { activity ->
                waitUntil { hasRows(activity) }
                idle()
                renderActivity(activity, "long-image-fact-360-light.png", 360)
            }
        }

        leg("en-rUS-w360dp-h800dp-notnight-xhdpi", 1f)
        ActivityScenario.launch<ToolSetupActivity>(
            ToolSetupActivity.intent(app, "pdf_to_images")
        ).use { scenario ->
            scenario.onActivity { activity ->
                waitUntil {
                    activity.findViewById<View>(R.id.toolSetupFormatPng) != null
                }
                activity.findViewById<View>(R.id.toolSetupFormatPng).performClick()
                idle()
                renderActivity(activity, "selected-chip-360-light.png", 360)
            }
        }
    }
}
