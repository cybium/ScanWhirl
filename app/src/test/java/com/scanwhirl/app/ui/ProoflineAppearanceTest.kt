package com.scanwhirl.app.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.app.AppCompatDelegate
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.ui.kit.SwBrightness
import com.scanwhirl.app.ui.kit.SwStyle
import com.scanwhirl.app.ui.kit.SwThemeDef
import com.scanwhirl.app.ui.kit.SwThemeProofView
import com.scanwhirl.app.util.Prefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.roundToInt

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "en-rUS-w411dp-h914dp-xhdpi")
class ProoflineAppearanceTest {
    private val app: Application = ApplicationProvider.getApplicationContext()

    @Test
    fun modeAndOneSampleLeadTheModernGalleryAndPaletteCardsHaveNoFauxActions() {
        ActivityScenario.launch(ThemeGalleryActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val decor = layout(activity.findViewById(android.R.id.content))
                val row = decor.findViewById<View>(R.id.themeBrightnessRow)
                val sample = decor.findViewById<SwThemeProofView>(R.id.themeProofPreview)
                val grid = decor.findViewById<ViewGroup>(R.id.themeGalleryGrid)
                val d = activity.resources.displayMetrics.density
                assertTrue(fullBounds(row).bottom <= fullBounds(sample).top)
                assertTrue(fullBounds(sample).bottom < fullBounds(grid.getChildAt(0)).top)
                assertEquals(1, subviews(decor).count { it is SwThemeProofView })
                assertFalse(sample.isClickable)
                assertFalse(sample.isFocusable)
                for (id in listOf(
                    R.id.themeBrightnessSystem, R.id.themeBrightnessLight, R.id.themeBrightnessDark
                )) {
                    val mode = decor.findViewById<TextView>(id)
                    assertTrue(mode.isClickable && mode.isFocusable)
                    assertTrue(fullBounds(mode).height() >= 48f * d)
                    assertTrue(fullBounds(mode).width() >= 48f * d)
                }
                val cards = subviews(grid).filter { it.id == R.id.themeCardRoot }
                assertEquals(SwThemeDef.entries.map { it.id }, cards.map { it.tag })
                for (card in cards) {
                    assertTrue(card.height >= 48f * d && card.isClickable)
                    assertTrue(subviews(card).drop(1).none { it.isClickable || it.isFocusable })
                }
            }
        }
    }

    @Test
    fun galleryModeWritesCanonicalPreferenceWithoutChangingThePalette() {
        val oldMode = Prefs.themeMode(app)
        val oldPalette = Prefs.themeId(app)
        val oldDelegate = AppCompatDelegate.getDefaultNightMode()
        try {
            Prefs.setThemeId(app, SwThemeDef.FOREST.id)
            ActivityScenario.launch(ThemeGalleryActivity::class.java).use { scenario ->
                val ids = listOf(
                    R.id.themeBrightnessLight to Prefs.THEME_LIGHT,
                    R.id.themeBrightnessDark to Prefs.THEME_DARK,
                    R.id.themeBrightnessSystem to Prefs.THEME_SYSTEM
                )
                for ((id, mode) in ids) {
                    scenario.onActivity { activity ->
                        assertTrue(activity.findViewById<View>(id).performClick())
                        assertEquals(mode, SwBrightness.current(activity))
                        assertEquals(Prefs.nightMode(mode), AppCompatDelegate.getDefaultNightMode())
                        assertEquals(SwThemeDef.FOREST.id, Prefs.themeId(activity))
                    }
                    shadowOf(Looper.getMainLooper()).idle()
                }
                scenario.recreate()
                scenario.onActivity { activity ->
                    assertTrue(activity.findViewById<View>(R.id.themeBrightnessSystem).isSelected)
                    assertFalse(activity.findViewById<View>(R.id.themeBrightnessLight).isSelected)
                    assertFalse(activity.findViewById<View>(R.id.themeBrightnessDark).isSelected)
                    assertEquals(SwThemeDef.FOREST, SwThemeDef.current(activity))
                }
            }
        } finally {
            Prefs.setThemeMode(app, oldMode)
            Prefs.setThemeId(app, oldPalette)
            AppCompatDelegate.setDefaultNightMode(oldDelegate)
        }
    }

    @Test
    fun signatureChangesPlatenButKeepsSamplePaperAndInkIdentical() {
        val light = ContextThemeWrapper(app, SwThemeDef.SIGNATURE.lightStyleRes)
        val dark = ContextThemeWrapper(app, SwThemeDef.SIGNATURE.nightStyleRes)
        val lightPixels = samplePixels(light)
        val darkPixels = samplePixels(dark)
        assertEquals(SwStyle.color(light, R.color.tok_canvas), lightPixels[0])
        assertEquals(SwStyle.color(dark, R.color.tok_canvas), darkPixels[0])
        assertNotEquals(lightPixels[0], darkPixels[0])
        assertNotEquals(lightPixels[1], lightPixels[2])
        assertEquals(lightPixels.drop(1), darkPixels.drop(1))
    }

    @Test
    fun settingsPaletteLeadsTypographyOnTheMainPhoneAndDoesNotDuplicateLanguages() {
        ActivityScenario.launch(SettingsActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val decor = layout(activity.findViewById(android.R.id.content))
                val language = decor.findViewById<View>(R.id.rowLanguage)
                val reading = decor.findViewById<View>(R.id.rowOcrLanguage)
                val palette = decor.findViewById<View>(R.id.rowThemeGallery)
                val mode = decor.findViewById<View>(R.id.rowTheme)
                assertTrue(fullBounds(language).bottom <= fullBounds(reading).top)
                assertTrue(fullBounds(reading).bottom <= fullBounds(palette).top)
                assertTrue(fullBounds(palette).bottom <= fullBounds(mode).top)
                assertNotEquals(language.contentDescription, reading.contentDescription)
                assertTrue(palette.contentDescription.toString().startsWith(
                    activity.getString(R.string.proofline_settings_palette)
                ))
            }
        }
    }

    private fun samplePixels(context: ContextThemeWrapper): List<Int> {
        val d = context.resources.displayMetrics.density
        val w = (379f * d).roundToInt()
        val h = (156f * d).roundToInt()
        val art = SwThemeProofView(context)
        art.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        art.layout(0, 0, w, h)
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        return try {
            art.draw(Canvas(bitmap))
            listOf(
                bitmap.getPixel((w * .12f).toInt(), (h * .24f).toInt()),
                bitmap.getPixel((w * .51f).toInt(), (h * .20f).toInt()),
                bitmap.getPixel((w * .44f).toInt(), (h * .26f).toInt())
            )
        } finally {
            bitmap.recycle()
        }
    }

    private fun layout(content: ViewGroup): View {
        val root = content.getChildAt(0)
        val d = root.resources.displayMetrics.density
        val w = (411f * d).roundToInt()
        val h = (866f * d).roundToInt()
        repeat(3) {
            root.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
            root.layout(0, 0, w, h)
        }
        return root
    }

    private fun fullBounds(view: View): Rect {
        val rect = Rect()
        assertTrue("missing visible bounds for resource " + view.id, view.getGlobalVisibleRect(rect))
        assertEquals("clipped width for resource " + view.id, view.width, rect.width())
        assertEquals("clipped height for resource " + view.id, view.height, rect.height())
        return rect
    }

    private fun subviews(view: View): List<View> =
        listOf(view) + if (view is ViewGroup) {
            (0 until view.childCount).flatMap { subviews(view.getChildAt(it)) }
        } else {
            emptyList()
        }
}
