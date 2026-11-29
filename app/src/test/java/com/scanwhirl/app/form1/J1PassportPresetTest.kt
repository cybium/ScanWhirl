package com.scanwhirl.app.form1

import android.app.Application
import android.os.Looper
import android.view.View
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.ui.tools.form.FormReadyActivity
import com.scanwhirl.app.util.FormPresets
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * J1 §passport: the separate Passport tool is merged into Form photo. The removed tile routes
 * here with `EXTRA_PRESET = passport`; the screen must preselect 35 x 45 mm (413 x 531 px at
 * 300 DPI) with the passport copy, and every preset must stay switchable.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "en-w360dp-h800dp-xhdpi")
class J1PassportPresetTest {

    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private val controllers = mutableListOf<ActivityController<FormReadyActivity>>()
    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    @After
    fun tearDown() {
        controllers.forEach { it.pause().stop().destroy() }
        controllers.clear()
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

    @Test(timeout = 30_000)
    fun `passport extra preselects 35 by 45 mm at 300 dpi and the passport chip`() {
        assertEquals("passport", FormReadyActivity.PRESET_PASSPORT)
        assertEquals("form1_preset", FormReadyActivity.EXTRA_PRESET)
        val a = launch(withPassport = true)
        assertEquals("passport", a.currentSpecIdForTest())
        assertEquals(413, a.currentWidthPxForTest())
        assertEquals(531, a.currentHeightPxForTest())
        assertEquals(300, a.currentDpiForTest())
        assertEquals(20, a.currentMinKbForTest())
        assertEquals(50, a.currentMaxKbForTest())
        val chip = a.findViewById<android.widget.TextView>(R.id.formReadyPresetPassport)
        assertEquals(app.getString(R.string.form1_preset_passport), chip.text.toString())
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
        assertEquals(230, a.currentHeightPxForTest())
        assertTrue(a.findViewById<android.widget.TextView>(R.id.formReadyPresetPhoto).isSelected)
        // And back to Passport without losing the rule set.
        a.findViewById<View>(R.id.formReadyPresetPassport).performClick()
        idle()
        assertEquals("passport", a.currentSpecIdForTest())
        assertEquals(413, a.currentWidthPxForTest())
    }

    @Test(timeout = 30_000)
    fun `without the extra the screen still opens on Photo`() {
        val a = launch(withPassport = false)
        assertEquals("photo", a.currentSpecIdForTest())
        assertTrue(a.findViewById<android.widget.TextView>(R.id.formReadyPresetPhoto).isSelected)
    }
}
