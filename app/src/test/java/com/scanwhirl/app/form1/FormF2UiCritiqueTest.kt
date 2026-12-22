package com.scanwhirl.app.form1

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.ViewParent
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.ui.kit.SwToolStrip
import com.scanwhirl.app.ui.tools.form.FormReadyActivity
import com.scanwhirl.app.util.FormPresets
import com.scanwhirl.app.util.FormUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.android.controller.ActivityController
import java.io.ByteArrayOutputStream
import kotlin.math.abs

/**
 * F2 UI-critique fixes for the Form photo screen (shots B1_19 to B1_22). Every lifecycle test
 * owns its ActivityController and destroys it in a finally block; every async wait is bounded.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class FormF2UiCritiqueTest {

    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private val async = FormAsyncIdle()
    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    @Before
    fun setUp() {
        async.install()
        app.getSharedPreferences(FormPresets.PREFS_SAVED_PRESET, 0).edit().clear().commit()
        RuntimeEnvironment.setFontScale(1f)
        RuntimeEnvironment.setQualifiers("en-w360dp-h800dp-xhdpi")
    }

    @After
    fun tearDown() {
        RuntimeEnvironment.setFontScale(1f)
        RuntimeEnvironment.setQualifiers("en-w360dp-h800dp-xhdpi")
        app.getSharedPreferences(FormPresets.PREFS_SAVED_PRESET, 0).edit().clear().commit()
        async.reset()
    }

    private fun waitUntil(timeoutMs: Long = 8_000, condition: () -> Boolean): Boolean =
        async.waitUntil(timeoutMs, condition)

    private fun controller(): ActivityController<FormReadyActivity> =
        Robolectric.buildActivity(FormReadyActivity::class.java).setup()

    private fun textOf(a: FormReadyActivity, id: Int): String = a.findViewById<TextView>(id).text.toString()

    private fun jpeg(): ByteArray {
        val bmp = Bitmap.createBitmap(600, 500, Bitmap.Config.ARGB_8888)
        try {
            Canvas(bmp).drawColor(Color.WHITE)
            return ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }.toByteArray()
        } finally {
            bmp.recycle()
        }
    }

    private fun setBand(a: FormReadyActivity, min: String, max: String) {
        a.findViewById<EditText>(R.id.formReadyMinKb).setText(min)
        a.findViewById<EditText>(R.id.formReadyMaxKb).setText(max)
        idle()
    }

    private fun sizeSp(a: FormReadyActivity, view: TextView): Float =
        view.textSize / a.resources.displayMetrics.scaledDensity

    private fun assertRole(
        a: FormReadyActivity, view: TextView, size: Float, colorRes: Int, label: String
    ) {
        assertEquals("$label size", size, sizeSp(a, view), 0.5f)
        assertEquals("$label colour", ContextCompat.getColor(app, colorRes), view.textColors.defaultColor)
    }

    @Test(timeout = 30_000)
    fun `rules come first and the whole-photo preview replaces the hidden crop canvas`() {
        val c = controller()
        try {
            val a = c.get()
            idle()
            val column = a.findViewById<View>(R.id.swToolStrip).parent as ViewGroup
            val pick = a.findViewById<View>(R.id.formReadyPick)
            val dock = a.findViewById<View>(R.id.formReadyApplyBar)
            // F1: 1.3.0 pattern — the setup primary is one in-flow Choose photo; the dock is
            // only for the picked/crop states. The ordering lives in the scroll column.
            assertTrue("Choose photo must live in the setup column", pick.parent === column)
            assertTrue(
                "the rules stay in the scroll column before the preview",
                column.indexOfChild(a.findViewById(R.id.formReadyKbInfo)) >= 0 &&
                    column.indexOfChild(a.findViewById(R.id.formReadyFitPreview)) >
                    column.indexOfChild(a.findViewById(R.id.formReadyKbInfo))
            )
            assertEquals("no dock before a source", View.GONE, dock.visibility)
            assertEquals(View.VISIBLE, pick.visibility)
            assertEquals("Make file only after a photo", View.GONE,
                a.findViewById<View>(R.id.formReadyApply).visibility)
            assertEquals("empty preview must not take up space", View.GONE, a.findViewById<View>(R.id.formReadyCrop).visibility)
            assertEquals(View.GONE, a.findViewById<View>(R.id.formReadyFitPreview).visibility)

            a.acceptPickedBytes(jpeg())
            assertTrue("photo never loaded", waitUntil { a.hasImageForTest() })
            // Whole photo is the default; the crop canvas appears only on an explicit tap.
            assertEquals("fit preview appears once a photo exists", View.VISIBLE, a.findViewById<View>(R.id.formReadyFitPreview).visibility)
            assertEquals(View.GONE, a.findViewById<View>(R.id.formReadyCrop).visibility)
            assertEquals("the dock hands over to Make file", View.GONE, pick.visibility)
            assertEquals(View.VISIBLE, a.findViewById<View>(R.id.formReadyApply).visibility)
        } finally {
            c.pause().stop().destroy()
        }
    }

    @Test(timeout = 30_000)
    fun `short warning is two lines and the rest hides behind an expandable about control`() {
        for (lang in listOf("en", "hi")) {
            RuntimeEnvironment.setQualifiers("$lang-w360dp-h800dp-xhdpi")
            val c = controller()
            try {
                val a = c.get()
                idle()
                assertEquals(app.getString(R.string.form1_notice), textOf(a, R.id.formReadyNotice))
                assertTrue("warning must stay short", textOf(a, R.id.formReadyNotice).length <= 90)
                val details = a.findViewById<View>(R.id.formReadyAboutDetails)
                assertEquals(View.GONE, details.visibility)
                assertTrue("rest of the warning must be present", textOf(a, R.id.formReadyAboutDetails).isNotBlank())

                val toggle = a.findViewById<View>(R.id.formReadyAboutToggle)
                toggle.performClick()
                idle()
                assertEquals("About must expand", View.VISIBLE, details.visibility)
                toggle.performClick()
                idle()
                assertEquals("About must collapse again", View.GONE, details.visibility)
            } finally {
                c.pause().stop().destroy()
            }
        }
    }

    @Test(timeout = 30_000)
    fun `preset saved feedback is neutral beside the preset buttons and never clipped`() {
        val c = controller()
        try {
            val a = c.get()
            idle()
            val actions = a.findViewById<View>(R.id.formReadySavePreset).parent as ViewGroup
            val status = a.findViewById<TextView>(R.id.formReadyPresetStatus)
            assertEquals(
                "feedback must sit next to the preset controls",
                status,
                (status.parent as ViewGroup).getChildAt((status.parent as ViewGroup).indexOfChild(actions) + 1)
            )
            assertNull("feedback must never clip", status.ellipsize)
            assertEquals(Int.MAX_VALUE, status.maxLines)
            assertFalse("feedback must be hidden until an action", status.isShown)

            a.findViewById<View>(R.id.formReadySavePreset).performClick()
            idle()
            assertEquals(app.getString(R.string.form1_preset_saved), textOf(a, R.id.formReadyPresetStatus))
            assertEquals(View.VISIBLE, status.visibility)
            assertTrue(
                "preset feedback must not use the red error colour",
                status.textColors.defaultColor != a.findViewById<TextView>(R.id.formReadyError).textColors.defaultColor
            )
        } finally {
            c.pause().stop().destroy()
        }
    }

    @Test(timeout = 30_000)
    fun `every settled preset group preserves eight dp gaps and whole ordered choices`() {
        val c = controller()
        try {
            val a = c.get()
            val root = a.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
            val strip = a.findViewById<SwToolStrip>(R.id.swToolStrip)
            val rail = strip.findViewById<HorizontalScrollView>(R.id.swStripScroll)
            val row = rail.findViewById<ViewGroup>(R.id.swStripContent)
            val pager = strip.findViewById<View>(R.id.museResultRailPager)
            val density = a.resources.displayMetrics.density
            val gapPx = 8f * density
            val orderedIds = listOf(
                R.id.formReadyPresetPhoto, R.id.formReadyPresetSignature, R.id.formReadyPresetThumb,
                R.id.formReadyPresetDeclaration, R.id.formReadyPresetPassport, R.id.formReadyPresetCustom
            )
            for ((widthDp, paged) in listOf(1280 to false, 360 to true)) {
                val width = (widthDp * density).toInt()
                val height = (800f * density).toInt()
                repeat(4) {
                    idle()
                    root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
                    root.layout(0, 0, width, height)
                    strip.refresh()
                }
                assertEquals("all six physical controls, no duplicates or replacements", orderedIds,
                    (0 until row.childCount).map { row.getChildAt(it).id })
                assertEquals("paging mode at $widthDp dp", paged, pager.isShown)
                assertEquals("initial group starts at the first choice", 0, rail.scrollX)
                val seen = mutableListOf<Int>()
                var checkedGaps = 0
                var examinedGroups = 0
                for (step in orderedIds.indices) {
                    val left = rail.scrollX
                    val right = left + rail.width
                    val intersecting = (0 until row.childCount).map(row::getChildAt)
                        .filter { it.left < right && it.right > left }
                    assertTrue("no empty settled group", intersecting.isNotEmpty())
                    assertEquals("the first choice aligns to the group start, not arbitrary whitespace",
                        left, intersecting.first().left)
                    for (chip in intersecting) {
                        assertTrue("whole preset ${chip.id} within the settled group",
                            chip.left >= left && chip.right <= right && chip.width > 0)
                    }
                    for ((previous, next) in intersecting.zipWithNext()) {
                        val gap = next.left - previous.right
                        assertTrue("preset ${next.id} gap $gap px, expected $gapPx",
                            abs(gap - gapPx) <= 1f)
                        checkedGaps++
                    }
                    seen.addAll(intersecting.map { it.id })
                    examinedGroups++
                    if (!rail.canScrollHorizontally(1)) break
                    assertTrue("the real pager advances", pager.performClick())
                    assertEquals("page groups advance by exactly one viewport", right, rail.scrollX)
                }
                assertFalse("must check the terminal settled group", rail.canScrollHorizontally(1))
                assertEquals("each preset appears whole once, in order", orderedIds, seen)
                if (paged) {
                    assertTrue("checks actual group boundaries", examinedGroups > 1)
                    assertTrue("non-vacuous exact within-page spacing", checkedGaps > 0)
                } else {
                    assertEquals("the original five adjacent gaps when all presets fit", 5, checkedGaps)
                }
            }
        } finally {
            c.pause().stop().destroy()
        }
    }

    @Test(timeout = 30_000)
    fun `each failing KB rule gets its own specific message`() {
        val c = controller()
        try {
            val a = c.get()
            idle()
            val error = a.findViewById<TextView>(R.id.formReadyBandError)

            setBand(a, "", "50")
            assertEquals(app.getString(R.string.form1_kb_blank), textOf(a, R.id.formReadyBandError))
            assertFalse(a.findViewById<View>(R.id.formReadyApply).isEnabled)

            setBand(a, "12.5", "50")
            assertEquals(app.getString(R.string.form1_kb_decimal), textOf(a, R.id.formReadyBandError))
            assertFalse(a.findViewById<View>(R.id.formReadyApply).isEnabled)

            setBand(a, "0", "50")
            assertEquals(app.getString(R.string.form1_kb_min_nonpositive), textOf(a, R.id.formReadyBandError))
            assertFalse(a.findViewById<View>(R.id.formReadyApply).isEnabled)

            setBand(a, "20", "0")
            assertEquals(app.getString(R.string.form1_kb_max_below_min, 20), textOf(a, R.id.formReadyBandError))
            assertFalse(a.findViewById<View>(R.id.formReadyApply).isEnabled)

            setBand(a, "90", "50")
            assertEquals(app.getString(R.string.form1_kb_max_below_min, 90), textOf(a, R.id.formReadyBandError))
            assertFalse(a.findViewById<View>(R.id.formReadyApply).isEnabled)

            setBand(a, "20", "50")
            assertEquals(View.GONE, error.visibility)
        } finally {
            c.pause().stop().destroy()
        }
    }

    @Test(timeout = 30_000)
    fun `cleanup control exists only in signature mode and never applies elsewhere`() {
        val c = controller()
        try {
            val a = c.get()
            idle()
            val box = a.findViewById<View>(R.id.formReadyCleanup)
            assertEquals("photo mode must not show signature cleanup", View.GONE, box.visibility)

            a.findViewById<View>(R.id.formReadyPresetSignature).performClick()
            idle()
            assertEquals(View.VISIBLE, box.visibility)
            // FX2 old->new: the toggle is visible in Signature mode but starts OFF.
            assertFalse(a.currentCleanupForTest())

            a.findViewById<View>(R.id.formReadySavePreset).performClick()
            idle()
            a.findViewById<View>(R.id.formReadyPresetPhoto).performClick()
            idle()
            assertEquals(View.GONE, box.visibility)
            assertFalse(a.currentCleanupForTest())

            a.findViewById<View>(R.id.formReadyUsePreset).performClick()
            idle()
            assertEquals("a saved cleanup flag must not leak into photo mode", View.GONE, box.visibility)
            assertFalse(a.currentCleanupForTest())

            a.setCustomValuesForTest(140f, 60f, FormUnit.PX, 200, 10, 20)
            idle()
        } finally {
            c.pause().stop().destroy()
        }
    }

    @Test(timeout = 30_000)
    fun `copy diet roles promote deciding values without brightening every line`() {
        val c = controller()
        try {
            val a = c.get()
            idle()
            assertRole(a, a.findViewById(R.id.formReadyTitle), 22f, R.color.f2_text_primary, "title")
            assertRole(a, a.findViewById(R.id.formReadyNotice), 14f, R.color.f2_text_secondary, "summary")
            assertRole(a, a.findViewById(R.id.formReadyAboutToggle), 14f, R.color.f2_action_accent, "More")
            assertRole(a, a.findViewById(R.id.formReadyExample), 14f, R.color.f2_text_primary, "preset facts")
            assertRole(a, a.findViewById(R.id.formReadyReadout), 16f, R.color.f2_text_primary, "readout")
            assertRole(a, a.findViewById(R.id.formReadyWidthLabel), 14f, R.color.f2_text_primary, "field label")
            assertRole(a, a.findViewById<EditText>(R.id.formReadyWidth), 16f, R.color.f2_text_primary, "value")
            assertRole(a, a.findViewById(R.id.formReadyBandError), 14f, R.color.f2_danger, "field error")
            assertRole(a, a.findViewById(R.id.formReadyError), 14f, R.color.f2_danger, "blocking error")
            assertRole(
                a, a.findViewById(R.id.formReadyPresetStatus), 14f,
                R.color.f2_text_secondary, "neutral feedback"
            )
        } finally {
            c.pause().stop().destroy()
        }
    }

    @Test(timeout = 30_000)
    fun `one dock carries the primary in both states and never scrolls away`() {
        val c = controller()
        try {
            val a = c.get()
            idle()
            val bar = a.findViewById<View>(R.id.formReadyApplyBar)
            assertEquals("F1: no dock before a source exists", View.GONE, bar.visibility)
            assertEquals("before a photo the setup column offers Choose photo", View.VISIBLE,
                a.findViewById<View>(R.id.formReadyPick).visibility)
            assertEquals(View.GONE, a.findViewById<View>(R.id.formReadyApply).visibility)

            setBand(a, "", "50")
            assertEquals(View.VISIBLE, a.findViewById<View>(R.id.formReadyPick).visibility)

            setBand(a, "20", "50")
            a.acceptPickedBytes(jpeg())
            assertTrue("photo never loaded", waitUntil { a.hasImageForTest() })
            assertEquals("F1: the picked dock returns", View.VISIBLE, bar.visibility)
            assertEquals("picked photo hands the dock to Make file", View.VISIBLE,
                a.findViewById<View>(R.id.formReadyApply).visibility)
            assertTrue("a valid form enables Make file", a.findViewById<View>(R.id.formReadyApply).isEnabled)

            setBand(a, "90", "50")
            assertEquals("the dock still names the action", View.VISIBLE,
                a.findViewById<View>(R.id.formReadyApply).visibility)
            assertFalse("a broken rule disables Make file", a.findViewById<View>(R.id.formReadyApply).isEnabled)

            var parent: ViewParent? = a.findViewById<View>(R.id.formReadyApply).parent
            while (parent != null) {
                assertFalse("Make file must not scroll away with the form", parent is ScrollView)
                parent = parent.parent
            }
        } finally {
            c.pause().stop().destroy()
        }
    }
}
