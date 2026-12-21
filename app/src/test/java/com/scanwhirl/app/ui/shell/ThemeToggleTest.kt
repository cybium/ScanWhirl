package com.scanwhirl.app.ui.shell

import android.app.Application
import android.content.res.Configuration
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AppCompatDelegate
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.util.Prefs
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
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * I5 — the Library header carries a sun/moon quick theme toggle next to A/अ.
 * Both are 48x48dp targets with a 40dp visible circle, an 8dp gap and a 16dp end
 * gutter; a tap flips dark <-> light through the same Prefs path Settings reads.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi")
class ThemeToggleTest {

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        Prefs.setIndexBackfillDone(app, true)
        Prefs.setShowGreeting(app, false)
        Prefs.setThemeMode(app, Prefs.THEME_DARK)
        AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
        RuntimeEnvironment.setFontScale(1f)
        RuntimeEnvironment.setQualifiers("en-w360dp-h800dp-xhdpi")
    }

    @After
    fun tearDown() {
        RuntimeEnvironment.setQualifiers("en-w360dp-h800dp-xhdpi")
        AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
    }

    private fun dp(value: Float): Int = (value * app.resources.displayMetrics.density).toInt()

    private fun findToggle(root: ViewGroup): View? {
        var found: View? = null
        fun walk(v: View) {
            if (found != null) return
            if (v.tag == "swThemeToggle") {
                found = v
                return
            }
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(root)
        return found
    }

    @Test(timeout = 60_000)
    fun `the appearance toggle keeps a separate 48dp target gap and gutter next to language`() {
        RuntimeEnvironment.setQualifiers("en-w360dp-h800dp-night-xhdpi")
        val controller = Robolectric.buildActivity(ShellActivity::class.java).setup()
        try {
            val activity = controller.get()
            shadowOf(Looper.getMainLooper()).idle()
            val root = activity.findViewById<ViewGroup>(android.R.id.content)
                .getChildAt(0) as ViewGroup
            val dm = activity.resources.displayMetrics
            repeat(3) {
                root.measure(
                    View.MeasureSpec.makeMeasureSpec(dm.widthPixels, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(dm.heightPixels, View.MeasureSpec.EXACTLY)
                )
                root.layout(0, 0, dm.widthPixels, dm.heightPixels)
            }
            val language = activity.findViewById<android.widget.TextView>(R.id.swLanguageChip)
            val toggle = findToggle(root)
            assertNotNull("the header shows the theme toggle", toggle)
            assertEquals("Language", language.text.toString())
            assertEquals("the named language target has its own room and touch width",
                maxOf(dp(48f), kotlin.math.ceil(language.paint.measureText(language.text.toString())).toInt() +
                    dp(16f)), language.width)
            assertEquals("the language target is 48dp tall", dp(48f), language.height)
            assertEquals("the toggle is 48dp wide", dp(48f), toggle!!.width)
            assertEquals("the toggle is 48dp tall", dp(48f), toggle.height)
            // The existing 16dp appearance glyph is not stretched by the new label.
            assertEquals("16dp glyph inset (left)", dp(16f), toggle.paddingLeft)
            assertEquals("16dp glyph inset (top)", dp(16f), toggle.paddingTop)
            assertEquals("both are vertically centred",
                language.top + language.height / 2, toggle.top + toggle.height / 2)
            assertEquals("an 8dp gap between the separate controls",
                dp(8f), toggle.left - language.right)
            val column = toggle.parent.parent.parent as View
            assertEquals("a 16dp end gutter", dp(16f), column.paddingRight)
            // A 40dp visible circle: its 4dp inset outline remains in the 48dp target.
            assertNotNull("the appearance toggle keeps its own outlined circle", toggle.background)
            assertEquals(
                "the dark theme offers the way to light",
                activity.getString(R.string.theme_switch_to_light),
                toggle.contentDescription?.toString()
            )
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test(timeout = 60_000)
    fun `the flip saves an explicit opposite theme and applies its night mode`() {
        applyThemeMode(app, night = true)
        assertEquals(Prefs.THEME_LIGHT, Prefs.themeMode(app))
        assertEquals(AppCompatDelegate.MODE_NIGHT_NO, AppCompatDelegate.getDefaultNightMode())

        applyThemeMode(app, night = false)
        assertEquals(Prefs.THEME_DARK, Prefs.themeMode(app))
        assertEquals(AppCompatDelegate.MODE_NIGHT_YES, AppCompatDelegate.getDefaultNightMode())
        assertEquals(
            "the saved value is the one Settings shows",
            Prefs.THEME_DARK, Prefs.themeMode(app)
        )
    }

    @Test(timeout = 60_000)
    fun `follow system resolves the live night mode before choosing the flip`() {
        Prefs.setThemeMode(app, Prefs.THEME_SYSTEM)
        AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
        RuntimeEnvironment.setQualifiers("en-w360dp-h800dp-night-xhdpi")
        try {
            assertTrue("a system-dark phone reads as night", isNightMode(app))
            assertEquals(
                "a system-dark tap goes to Light, never to another system value",
                Prefs.THEME_LIGHT, nextThemeMode(isNightMode(app))
            )
            RuntimeEnvironment.setQualifiers("en-w360dp-h800dp-notnight-xhdpi")
            assertFalse("a system-light phone is not night", isNightMode(app))
            assertEquals(
                "a system-light tap goes to Dark",
                Prefs.THEME_DARK, nextThemeMode(isNightMode(app))
            )
        } finally {
            RuntimeEnvironment.setQualifiers("en-w360dp-h800dp-xhdpi")
        }
    }

    @Test(timeout = 60_000)
    fun `the light theme offers the dark-theme action`() {
        RuntimeEnvironment.setQualifiers("en-w360dp-h800dp-notnight-xhdpi")
        Prefs.setThemeMode(app, Prefs.THEME_LIGHT)
        val controller = Robolectric.buildActivity(ShellActivity::class.java).setup()
        try {
            val activity = controller.get()
            shadowOf(Looper.getMainLooper()).idle()
            val toggle = findToggle(
                activity.findViewById<ViewGroup>(android.R.id.content)
            )
            assertNotNull(toggle)
            assertEquals(
                "light shows the action that switches to dark",
                activity.getString(R.string.theme_switch_to_dark),
                toggle!!.contentDescription?.toString()
            )
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
