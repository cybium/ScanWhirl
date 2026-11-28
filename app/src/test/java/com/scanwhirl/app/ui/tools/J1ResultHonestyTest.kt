package com.scanwhirl.app.ui.tools

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.view.View
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.form1.FormAsyncIdle
import com.scanwhirl.app.ui.result.ResultSpec
import com.scanwhirl.app.ui.tools.form.FormReadyActivity
import com.scanwhirl.app.util.FormUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.io.ByteArrayOutputStream

/**
 * J1 harms prevented: a result that claims "saved" before any write, and an Adjust that returns a
 * fresh setup instead of the exact source and rules the person was working with.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi")
class J1ResultHonestyTest {
    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private val async = FormAsyncIdle()
    private val controllers = mutableListOf<ActivityController<out android.app.Activity>>()

    @Before
    fun setUp() {
        async.install()
        org.robolectric.shadows.ShadowDialog.reset()
    }

    @After
    fun tearDown() {
        controllers.forEach { it.pause().stop().destroy() }
        controllers.clear()
        org.robolectric.shadows.ShadowDialog.reset()
        async.reset()
    }

    private fun waitUntil(timeoutMs: Long = 12_000, condition: () -> Boolean): Boolean =
        async.waitUntil(timeoutMs, condition)

    private fun jpeg(): ByteArray {
        val bmp = Bitmap.createBitmap(600, 500, Bitmap.Config.ARGB_8888)
        try {
            Canvas(bmp).drawColor(Color.WHITE)
            return ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }.toByteArray()
        } finally {
            bmp.recycle()
        }
    }

    private fun j1ResultIntent(): Intent {
        val file = RsFixtures.jpeg("j1-portrait", 413, 531, app)
        return ToolResultActivity.intent(app, ResultSpec(
            "form_ready", files = listOf(file), mime = "image/jpeg",
            note = "413 × 531 px · 32 KB\nOK 32 KB · 200 DPI",
            sourceKept = true,
            facts = ResultSpec.Facts(bytes = file.length(), width = 413, height = 531),
            adjustIntent = Intent(app, FormReadyActivity::class.java)
        ))
    }

    @Test(timeout = 30_000)
    fun `never says saved before the write`() {
        val controller = Robolectric.buildActivity(ToolResultActivity::class.java, j1ResultIntent()).setup()
        controllers += controller
        val activity = controller.get()
        shadowOf(Looper.getMainLooper()).idle()
        val where = activity.findViewById<TextView>(R.id.toolResultName).text.toString()
        assertTrue("unsaved photo must say so: $where",
            where.startsWith(app.getString(R.string.rs_not_saved_yet)))
        val summary = activity.findViewById<TextView>(R.id.toolResultSummary).text.toString()
        assertTrue("measured pixels must be shown: $summary", summary.contains("413 × 531"))
        assertTrue("measured size must be shown: $summary", summary.contains("KB"))
        val primary = activity.window.decorView.findViewWithTag<TextView>("result-primary")
        assertNotNull("one filled primary is required", primary)
        assertEquals(app.getString(R.string.rs_save_to_phone), primary.text.toString())
        assertTrue("save must be actionable before it succeeds", primary.isEnabled)
    }

    @Test(timeout = 30_000)
    fun `result faces the ask in J1 words and never the compress headline for a form photo`() {
        val over = app.getString(R.string.form1_result_title_over)
        val file = RsFixtures.jpeg("j1-over", 413, 531, app)
        val intent = ToolResultActivity.intent(app, ResultSpec(
            "form_ready", files = listOf(file), mime = "image/jpeg",
            note = "413 × 531 px · 62 KB\nX 62 KB (needs 20 to 50 KB) · 200 DPI",
            outcomeClass = "TARGET_MISSED",
            headline = over,
            statusLine = "62 KB · 20 to 50 KB asked",
            facts = ResultSpec.Facts(bytes = file.length(), width = 413, height = 531)
        ))
        val controller = Robolectric.buildActivity(ToolResultActivity::class.java, intent).setup()
        controllers += controller
        val activity = controller.get()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(over, activity.findViewById<TextView>(R.id.rsTitle).text.toString())
        val headline = activity.window.decorView.findViewWithTag<TextView>("result-headline")
        assertEquals("a form photo names its own outcome", over, headline.text.toString())
        assertTrue(
            "the compress copy must not describe a form photo",
            headline.text.toString() != app.getString(R.string.cp1_compress_header_missed)
        )
        assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.rsStatusLine).visibility)
        assertTrue(
            "the requested band and DPI are on the result face",
            activity.findViewById<TextView>(R.id.rsStatusLine).text.contains("20 to 50 KB")
        )
    }

    @Test(timeout = 30_000)
    fun `an under minimum form photo is a success with the asked band on the result face`() {
        val controller = Robolectric.buildActivity(FormReadyActivity::class.java).setup()
        controllers += controller
        val activity = controller.get()
        shadowOf(Looper.getMainLooper()).idle()
        // The researched first-run rule: 200 x 230 px at 20 to 50 KB. Its measured JPEG lands
        // under the minimum; that is a success for a form photo, not a target miss.
        activity.acceptPickedBytes(jpeg(), "fictional-portrait.png")
        assertTrue("photo never loaded", waitUntil { activity.hasImageForTest() })
        activity.findViewById<View>(R.id.formReadyApply).performClick()
        assertTrue("no file made", waitUntil { activity.lastOutputForTest() != null })
        shadowOf(Looper.getMainLooper()).idle()
        val started = shadowOf(activity).nextStartedActivity
        assertNotNull("result never started", started)
        val extras = started!!.extras!!
        assertTrue(
            "an under-minimum photo must not be a TARGET_MISSED",
            extras.getString("rs_outcome_class") == null
        )
        assertTrue("the result must not invent a wrong headline", extras.getString("rs_headline") == null)
        val status = extras.getString("rs_status_line").orEmpty()
        assertTrue("the under-limit line must be reachable: $status", status.startsWith("Only "))
        assertTrue("the asked band must be named: $status", status.contains("20 to 50 KB"))
        val note = extras.getString("note").orEmpty()
        assertTrue("Details must carry the asked band: $note", note.contains("20 to 50 KB"))
        assertTrue("Details must carry the DPI: $note", note.contains("200 DPI"))
    }

    @Test(timeout = 30_000)
    fun `KB info control actually shows its sheet`() {
        val controller = Robolectric.buildActivity(FormReadyActivity::class.java).setup()
        controllers += controller
        val activity = controller.get()
        shadowOf(Looper.getMainLooper()).idle()
        activity.findViewById<View>(R.id.formReadyKbInfo).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        val dialog = ShadowDialog.getLatestDialog()
        assertNotNull("the 1 KB info control must open a sheet", dialog)
        assertTrue("the KB sheet must be visible", dialog!!.isShowing)
        assertTrue(
            "the sheet must explain the 1024-byte rule",
            textsIn(dialog.window!!.decorView).any { it.contains("1024") }
        )
        dialog.dismiss()
    }

    @Test(timeout = 30_000)
    fun `result Details actually shows the measured limits`() {
        val file = RsFixtures.jpeg("j1-details", 200, 230, app)
        val controller = Robolectric.buildActivity(ToolResultActivity::class.java,
            ToolResultActivity.intent(app, ResultSpec(
                "form_ready", files = listOf(file), mime = "image/jpeg",
                note = "200 × 230 px · 18.6 KB\nX 18.6 KB (needs 20 to 50 KB) · 200 DPI\n" +
                    "Only 18.6 KB. Some forms still accept it; check your notice.",
                facts = ResultSpec.Facts(bytes = file.length(), width = 200, height = 230)
            ))).setup()
        controllers += controller
        val activity = controller.get()
        shadowOf(Looper.getMainLooper()).idle()
        activity.findViewById<View>(R.id.toolResultMore).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        val details = activity.findViewById<View>(R.id.rsMoreNote)
        assertEquals("Details must be offered when a note exists", View.VISIBLE, details.visibility)
        details.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        val dialog = ShadowDialog.getLatestDialog()
        assertNotNull("Details must open its sheet", dialog)
        assertTrue("the Details sheet must be visible", dialog!!.isShowing)
        val body = textsIn(dialog.window!!.decorView).joinToString("\n")
        assertTrue("the band must be in Details: $body", body.contains("20 to 50 KB"))
        assertTrue("the DPI must be in Details: $body", body.contains("200 DPI"))
        assertTrue("the under-limit line must be in Details: $body", body.contains("Only 18.6 KB"))
        dialog.dismiss()
    }

    private fun textsIn(view: View): List<String> {
        val out = mutableListOf<String>()
        if (view is TextView) out += view.text.toString()
        if (view is android.view.ViewGroup) {
            for (i in 0 until view.childCount) out += textsIn(view.getChildAt(i))
        }
        return out
    }

    @Test(timeout = 30_000)
    fun `Adjust restores the exact source and rules`() {
        val controller = Robolectric.buildActivity(FormReadyActivity::class.java).setup()
        controllers += controller
        val activity = controller.get()
        shadowOf(Looper.getMainLooper()).idle()
        activity.setCustomValuesForTest(413f, 531f, FormUnit.PX, 200, 20, 50)
        activity.acceptPickedBytes(jpeg(), "fictional-portrait.png")
        assertTrue("photo never loaded", waitUntil { activity.hasImageForTest() })
        activity.findViewById<View>(R.id.formReadyApply).performClick()
        assertTrue("no file made", waitUntil { activity.lastOutputForTest() != null })
        shadowOf(Looper.getMainLooper()).idle()

        val adjust = activity.lastAdjustIntentForTest
        assertNotNull("the result must be able to return to the exact inputs", adjust)
        assertEquals(FormReadyActivity::class.java.name, adjust!!.component!!.className)
        assertEquals(413f, adjust.getFloatExtra("form1_width", 0f), 0f)
        assertEquals(531f, adjust.getFloatExtra("form1_height", 0f), 0f)
        assertEquals(20, adjust.getIntExtra("form1_min", 0))
        assertEquals(50, adjust.getIntExtra("form1_max", 0))
        assertTrue(adjust.hasExtra("form1_image"))

        // A fresh process replaying that same Adjust snapshot sees the same inputs.
        val resumed = Robolectric.buildActivity(FormReadyActivity::class.java, adjust).setup()
        controllers += resumed
        val restored = resumed.get()
        assertTrue("source did not come back", waitUntil { restored.hasImageForTest() })
        assertEquals(413, restored.currentWidthPxForTest())
        assertEquals(531, restored.currentHeightPxForTest())
        assertEquals(20, restored.currentMinKbForTest())
        assertEquals(50, restored.currentMaxKbForTest())
        assertEquals(200, restored.currentDpiForTest())
    }
}
