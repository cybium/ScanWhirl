package com.scanwhirl.app.ui

import android.app.Application
import android.graphics.Rect
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AppCompatDelegate
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.ui.kit.SwBrightness
import com.scanwhirl.app.util.AppLanguage
import com.scanwhirl.app.util.OcrLanguage
import com.scanwhirl.app.util.OcrLanguageSettings
import com.scanwhirl.app.util.Prefs
import com.scanwhirl.app.util.ResetDialogShadowsRule
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "en-w320dp-h568dp-xhdpi")
class MuseSettingsEntryTest {
    @get:Rule val dialogs = ResetDialogShadowsRule()
    private val app: Application = ApplicationProvider.getApplicationContext()

    private fun layOut(a: SettingsActivity) {
        val view = a.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
        val d = a.resources.displayMetrics.density
        val w = (320 * d).toInt()
        val h = (568 * d).toInt()
        repeat(3) {
            view.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
            view.layout(0, 0, w, h)
        }
    }

    private fun assertPrimaryRows() {
        ActivityScenario.launch(SettingsActivity::class.java).use { scenario ->
            scenario.onActivity { a ->
                layOut(a)
                val density = a.resources.displayMetrics.density
                val assertions = listOf(
                    R.id.rowLanguage to R.string.settings_language,
                    R.id.rowOcrLanguage to R.string.cdf1_ocr_language,
                    R.id.rowTheme to R.string.muse_settings_appearance_mode
                )
                val bounds = assertions.map { (id, title) ->
                    val row = a.findViewById<View>(id)
                    assertTrue(row.isFocusable && row.isClickable)
                    assertEquals(Button::class.java.name, row.createAccessibilityNodeInfo().className)
                    assertTrue(row.contentDescription.toString().startsWith(a.getString(title) + ", "))
                    val visible = Rect()
                    assertTrue("the complete primary row is present before swiping", row.getGlobalVisibleRect(visible))
                    assertEquals(row.height, visible.height())
                    assertTrue(row.height >= 48 * density && row.width >= 48 * density)
                    visible
                }
                for ((previous, next) in bounds.zipWithNext()) assertTrue(previous.bottom <= next.top)
            }
        }
    }

    @Test fun mainPreferencesAreNamedAndFullyVisibleAt320dp() = assertPrimaryRows()

    @Test
    @Config(qualifiers = "hi-rIN-w320dp-h568dp-xhdpi")
    fun primaryRowsStayVisibleInHindiAtTheExistingFontCap() {
        RuntimeEnvironment.setFontScale(2f)
        val old = AppLanguage.currentTag(app)
        try {
            AppLanguage.apply(app, AppLanguage.HINDI)
            assertPrimaryRows()
        } finally {
            AppLanguage.apply(app, old)
            RuntimeEnvironment.setFontScale(1f)
        }
    }

    @Test(timeout = 60_000)
    fun appearanceModeOffersAndPersistsAllThreeExistingChoices() {
        val old = Prefs.themeMode(app)
        val delegate = AppCompatDelegate.getDefaultNightMode()
        try {
            ActivityScenario.launch(SettingsActivity::class.java).use { scenario ->
                for (mode in listOf(Prefs.THEME_LIGHT, Prefs.THEME_DARK, Prefs.THEME_SYSTEM)) {
                    scenario.onActivity { a ->
                        assertTrue(a.findViewById<View>(R.id.rowTheme).performClick())
                        val dialog = requireNotNull(ShadowDialog.getLatestDialog())
                        assertEquals(a.getString(R.string.muse_settings_appearance_mode),
                            dialog.findViewById<TextView>(R.id.swSheetTitle).text.toString())
                        val items = dialog.findViewById<ViewGroup>(R.id.swSheetItems)
                        assertEquals(3, items.childCount)
                        assertEquals(SwBrightness.checked(a),
                            (0 until items.childCount).single { items.getChildAt(it).isSelected })
                        items.getChildAt(SwBrightness.values.indexOf(mode)).performClick()
                        assertEquals(mode, Prefs.themeMode(app))
                        assertEquals(Prefs.nightMode(mode), AppCompatDelegate.getDefaultNightMode())
                    }
                    shadowOf(Looper.getMainLooper()).idle()
                }
                scenario.recreate()
                scenario.onActivity { a ->
                    assertEquals(a.getString(R.string.theme_system),
                        a.findViewById<TextView>(R.id.subTheme).text.toString())
                }
            }
        } finally {
            Prefs.setThemeMode(app, old)
            AppCompatDelegate.setDefaultNightMode(delegate)
        }
    }

    @Test(timeout = 60_000)
    fun choosingDisplayLanguageDoesNotChangeOcrAndChoosingOcrDoesNotChangeDisplay() {
        val originalTag = AppLanguage.currentTag(app)
        val originalOcr = OcrLanguageSettings.get(app)
        try {
            AppLanguage.apply(app, AppLanguage.ENGLISH)
            OcrLanguageSettings.set(app, OcrLanguage.ENGLISH)
            ActivityScenario.launch(SettingsActivity::class.java).use { scenario ->
                scenario.onActivity { a ->
                    a.findViewById<View>(R.id.rowLanguage).performClick()
                    val menu = requireNotNull(ShadowDialog.getLatestDialog())
                        .findViewById<ViewGroup>(R.id.swSheetItems)
                    menu.getChildAt(2).performClick() // Phone, English, Hindi
                }
                shadowOf(Looper.getMainLooper()).idle()
                assertEquals(AppLanguage.HINDI, AppLanguage.currentTag(app))
                assertEquals(OcrLanguage.ENGLISH, OcrLanguageSettings.get(app))
                scenario.onActivity { a ->
                    a.findViewById<View>(R.id.rowOcrLanguage).performClick()
                    val menu = requireNotNull(ShadowDialog.getLatestDialog())
                        .findViewById<ViewGroup>(R.id.swSheetItems)
                    menu.getChildAt(OcrLanguage.entries.indexOf(OcrLanguage.ENGLISH_HINDI)).performClick()
                }
                assertEquals(AppLanguage.HINDI, AppLanguage.currentTag(app))
                assertEquals(OcrLanguage.ENGLISH_HINDI, OcrLanguageSettings.get(app))
            }
        } finally {
            AppLanguage.apply(app, originalTag)
            OcrLanguageSettings.set(app, originalOcr)
        }
    }
}
