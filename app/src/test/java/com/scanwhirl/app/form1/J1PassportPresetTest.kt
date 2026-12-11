package com.scanwhirl.app.form1

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.ui.tools.ToolLaunch
import com.scanwhirl.app.ui.tools.form.FormReadyActivity
import com.scanwhirl.app.util.ExactKbEncoder
import com.scanwhirl.app.util.FormPresets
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
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * J1 passport: the Passport tool is merged into Form photo and polish1 routes the registry entry
 * with EXTRA_PRESET=passport. ToolLaunch.start("passport") must reach the same screen, and the
 * saved output must be the legacy 35 x 45 mm rule: 413 x 531 px at 300 DPI, 20-50 KB.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "en-w360dp-h800dp-xhdpi")
class J1PassportPresetTest {

    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private val async = FormAsyncIdle()
    private val controllers = mutableListOf<ActivityController<FormReadyActivity>>()
    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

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

    private fun launch(withPassport: Boolean): FormReadyActivity {
        val intent = FormReadyActivity.intent(app).apply {
            if (withPassport) putExtra(FormReadyActivity.EXTRA_PRESET, FormReadyActivity.PRESET_PASSPORT)
        }
        val c = Robolectric.buildActivity(FormReadyActivity::class.java, intent).setup()
        controllers += c
        idle()
        return c.get()
    }

    /** A detailed fictional photo, so the encoder can reach the 20 KB floor at 413 x 531. */
    private fun photo(): ByteArray {
        val w = 600
        val h = 500
        val px = IntArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            px[y * w + x] = Color.rgb(x * 255 / w, y * 255 / h, (x + y) % 256)
        }
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bmp.setPixels(px, 0, w, 0, 0, w, h)
        try {
            return ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.JPEG, 95, it) }.toByteArray()
        } finally {
            bmp.recycle()
        }
    }

    private fun layout(a: FormReadyActivity) {
        val root = a.findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as ViewGroup
        val dm = a.resources.displayMetrics
        root.measure(
            View.MeasureSpec.makeMeasureSpec(dm.widthPixels, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(dm.heightPixels, View.MeasureSpec.EXACTLY)
        )
        root.layout(0, 0, dm.widthPixels, dm.heightPixels)
        idle()
    }

    @Test(timeout = 30_000)
    fun `passport extra preselects 35 by 45 mm at 300 dpi and the passport chip`() {
        assertEquals("passport", FormReadyActivity.PRESET_PASSPORT)
        assertEquals("EXTRA_PRESET", FormReadyActivity.EXTRA_PRESET)
        val a = launch(withPassport = true)
        assertEquals("passport", a.currentSpecIdForTest())
        assertEquals(413, a.currentWidthPxForTest())
        assertEquals(531, a.currentHeightPxForTest())
        assertEquals(300, a.currentDpiForTest())
        assertEquals(20, a.currentMinKbForTest())
        assertEquals(50, a.currentMaxKbForTest())
        val chip = a.findViewById<View>(R.id.formReadyPresetPassport)
        assertEquals(app.getString(R.string.form1_preset_passport),
            chip.findViewById<TextView>(R.id.swStripLabel).text.toString())
        assertTrue("the passport preset must be shown as chosen", chip.isSelected)
        assertEquals(FormPresets.PASSPORT, FormPresets.byId(FormReadyActivity.PRESET_PASSPORT))
    }

    @Test(timeout = 30_000)
    fun `a passport arrival can still switch to another preset`() {
        val a = launch(withPassport = true)
        a.findViewById<View>(R.id.formReadyPresetPhoto).performClick()
        idle()
        assertEquals("photo", a.currentSpecIdForTest())
        assertEquals(200, a.currentWidthPxForTest())
        a.findViewById<View>(R.id.formReadyPresetPassport).performClick()
        idle()
        assertEquals("passport", a.currentSpecIdForTest())
        assertEquals(413, a.currentWidthPxForTest())
    }

    @Test(timeout = 30_000)
    fun `without the extra the screen still opens on Photo`() {
        val a = launch(withPassport = false)
        assertEquals("photo", a.currentSpecIdForTest())
    }

    @Test(timeout = 30_000)
    fun `ToolLaunch passport opens Form photo and saves 413 by 531 at 300 dpi in band`() {
        ToolLaunch.start(app, "passport")
        val started: Intent? = shadowOf(app).nextStartedActivity
        assertNotNull("ToolLaunch passport started nothing", started)
        assertEquals(FormReadyActivity::class.java.name, started!!.component!!.className)
        assertEquals("passport", started.getStringExtra(FormReadyActivity.EXTRA_PRESET))

        val c = Robolectric.buildActivity(FormReadyActivity::class.java, started).setup()
        controllers += c
        val a = c.get()
        idle()
        assertEquals("passport", a.currentSpecIdForTest())
        a.acceptPickedBytes(photo(), "fictional-passport.png")
        assertTrue("photo never loaded", async.waitUntil(12_000) {
            a.hasImageForTest() && a.cropReadyForTest()
        })
        layout(a)
        a.findViewById<View>(R.id.formReadyApply).performClick()
        assertTrue("no file made", async.waitUntil(20_000) { a.lastOutputForTest() != null })
        val file = a.lastOutputForTest()!!
        val bmp = BitmapFactory.decodeFile(file.path)
        try {
            assertEquals(413, bmp.width)
            assertEquals(531, bmp.height)
        } finally {
            bmp.recycle()
        }
        assertEquals(300, ExactKbEncoder.readJfifDpi(file.readBytes()))
        assertTrue(
            "saved ${file.length()} bytes is outside 20,480..50,000",
            file.length() in 20_480L..50_000L
        )
    }
}
