package com.scanwhirl.app.form1

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.ui.tools.form.FormReadyActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
import java.io.ByteArrayOutputStream

/**
 * J1 S1: with a photo loaded and Range selected, clearing or reversing any Min/Max field used to
 * reach FormCrop.fitInside through the TextWatcher and throw IllegalArgumentException on the main
 * thread. The screen must name the broken rule inline, never call fitInside with invalid bounds,
 * and keep Make file disabled.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "en-w360dp-h800dp-xhdpi")
class J1RangeValidationTest {

    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private val async = FormAsyncIdle()
    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private val controllers = mutableListOf<ActivityController<FormReadyActivity>>()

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

    private fun waitUntil(condition: () -> Boolean): Boolean = async.waitUntil(10_000, condition)

    private fun photo(): ByteArray {
        val bmp = Bitmap.createBitmap(600, 500, Bitmap.Config.ARGB_8888)
        try {
            Canvas(bmp).drawColor(Color.WHITE)
            return ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }.toByteArray()
        } finally {
            bmp.recycle()
        }
    }

    /** A loaded photo in Range mode with the four fields past their valid starting values. */
    private fun rangeWithPhoto(): FormReadyActivity {
        val a = Robolectric.buildActivity(FormReadyActivity::class.java).setup().also { controllers += it }.get()
        idle()
        a.acceptPickedBytes(photo())
        assertTrue("photo never loaded", waitUntil { a.hasImageForTest() })
        a.findViewById<View>(R.id.formReadyModeRange).performClick()
        idle()
        assertTrue("Range must be selected", a.rangeModeForTest())
        return a
    }

    private fun errorOf(a: FormReadyActivity): String =
        a.findViewById<TextView>(R.id.formReadyRangeError).text.toString()

    @Test(timeout = 30_000)
    fun `clearing any range field shows one inline error and never calls fitInside with zero`() {
        val a = rangeWithPhoto()
        val fields = listOf(
            R.id.formReadyMinWidth, R.id.formReadyMaxWidth,
            R.id.formReadyMinHeight, R.id.formReadyMaxHeight
        )
        for (id in fields) {
            a.findViewById<EditText>(id).setText("")
            idle()
            assertEquals(
                "empty $id must name the blank rule",
                app.getString(R.string.form1_range_blank), errorOf(a)
            )
            assertNull("no fitInside output for empty $id", a.outputPixelsForTest())
            assertFalse("Save must stay disabled for empty $id", a.applyEnabledForTest())
            // Restore the field for the next iteration.
            a.setRangeForTest(350, 600, 450, 800)
            idle()
        }
    }

    @Test(timeout = 30_000)
    fun `reversing a maximum shows one inline error and never calls fitInside with bad order`() {
        val a = rangeWithPhoto()
        for ((minId, maxId) in listOf(
            R.id.formReadyMinWidth to R.id.formReadyMaxWidth,
            R.id.formReadyMinHeight to R.id.formReadyMaxHeight
        )) {
            a.findViewById<EditText>(maxId).setText("100")
            idle()
            assertEquals(
                "reversed $maxId must name the order rule",
                app.getString(R.string.form1_range_reversed), errorOf(a)
            )
            assertNull("no fitInside output for reversed $maxId", a.outputPixelsForTest())
            assertFalse("Save must stay disabled for reversed $maxId", a.applyEnabledForTest())
            a.setRangeForTest(350, 600, 450, 800)
            idle()
        }
    }

    @Test(timeout = 30_000)
    fun `zero and huge range values are refused before any encode`() {
        val a = rangeWithPhoto()
        a.findViewById<EditText>(R.id.formReadyMinWidth).setText("0")
        idle()
        assertEquals(app.getString(R.string.form1_range_positive), errorOf(a))
        assertFalse(a.applyEnabledForTest())

        a.setRangeForTest(350, 600, 450, 800)
        idle()
        a.findViewById<EditText>(R.id.formReadyMaxHeight).setText("99999")
        idle()
        assertEquals(
            app.getString(R.string.form1_range_too_big, com.scanwhirl.app.util.FormPresets.MAX_FORM_LONG_SIDE),
            errorOf(a)
        )
        assertNull(a.outputPixelsForTest())
        assertFalse(a.applyEnabledForTest())
        a.findViewById<View>(R.id.formReadyApply).performClick()
        idle()
        assertNull("an invalid range must create no file", a.lastOutputForTest())
    }

    @Test(timeout = 30_000)
    fun `a valid range shows the real output pixels and enables Save`() {
        val a = rangeWithPhoto()
        a.setRangeForTest(350, 600, 450, 800)
        idle()
        assertEquals("", errorOf(a))
        val out = a.outputPixelsForTest()
        assertNotNull("a 600x500 source must fit 350-600 x 450-800", out)
        assertEquals(600, out!!.first)
        assertEquals(500, out.second)
        // The visible readout is the output, not the unused Exact fields.
        val readout = a.findViewById<TextView>(R.id.formReadyReadout).text.toString()
        assertTrue("readout must show the real output: $readout", readout.contains("600") && readout.contains("500"))
        assertTrue("Save must be enabled for a valid range", a.applyEnabledForTest())
    }
}
