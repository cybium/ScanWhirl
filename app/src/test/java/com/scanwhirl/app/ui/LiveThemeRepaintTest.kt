package com.scanwhirl.app.ui

import android.app.Application
import android.content.res.Resources
import android.os.Bundle
import android.os.Looper
import android.util.TypedValue
import android.view.ContextThemeWrapper
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.ui.kit.SwThemeApplier
import com.scanwhirl.app.ui.kit.SwThemeDef
import com.scanwhirl.app.ui.shell.ShellActivity
import com.scanwhirl.app.util.Prefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A BaseActivity whose recreate is counted instead of performed (the gallery's guard). */
class CountingHostActivity : BaseActivity() {
    var recreates = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(TextView(this).apply { text = "theme host" })
    }

    override fun recreate() {
        recreates++
    }

    fun requestThemeRecreate() = recreateForThemeChange()
}

/**
 * U1: the LIVE theme repaint. The owner changed the theme in the gallery and saw
 * only the menus change - every activity already alive kept the palette applied
 * in onCreate. BaseActivity.onResume now compares the stored def with the one
 * this instance applied and recreates into it, at most once per instance.
 *
 *  - aThemeChangedWhileStoppedRepaintsTheShellOnResume: launch the shell, change
 *    the pref while it is stopped, resume -> it is recreated and resolves the
 *    new def's tokens (the old instance keeps the old palette).
 *  - noThemeChangeMeansNoRecreateOnResume: a plain pause/resume keeps the one
 *    instance - the staleness check only fires on a real change.
 *  - aScreenThatRecreatedForItsOwnChangeIsNotRecreatedAgain: the gallery applies
 *    a theme and recreates itself; a resume before that recreate runs must not
 *    queue a second one (the guard).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi")
class LiveThemeRepaintTest {

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        Prefs.setIndexBackfillDone(app, true)
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun surfaceOf(theme: Resources.Theme): Int {
        val value = TypedValue()
        assertTrue("swTokSurface resolves", theme.resolveAttribute(R.attr.swTokSurface, value, true))
        return value.data
    }

    /** The surface the def's own overlay resolves for this brightness. */
    private fun expectedSurface(def: SwThemeDef, night: Boolean): Int =
        surfaceOf(ContextThemeWrapper(app, SwThemeApplier.styleFor(def, night)).theme)

    @Test(timeout = 120_000)
    fun `a theme changed while the shell is stopped repaints it on resume`() {
        val controller = Robolectric.buildActivity(ShellActivity::class.java).setup()
        try {
            idle()
            val first = controller.get()
            assertEquals(
                "fresh shell wears the stored def",
                SwThemeDef.SIGNATURE, SwThemeDef.current(first)
            )
            val night = SwThemeApplier.isNight(first)
            assertEquals(
                "fresh shell resolves Signature's surface",
                expectedSurface(SwThemeDef.SIGNATURE, night), surfaceOf(first.theme)
            )

            // The gallery writes the choice while the shell sits in the back stack.
            controller.pause().stop()
            Prefs.setThemeId(app, SwThemeDef.MIDNIGHT.id)
            controller.start().resume()
            idle() // the recreate the resume requested runs here

            val second = controller.get()
            assertNotSame("the stale shell recreated itself", first, second)
            assertEquals(
                "the stored def is the new one",
                SwThemeDef.MIDNIGHT, SwThemeDef.current(second)
            )
            assertEquals(
                "the recreated shell wears the new def's surface",
                expectedSurface(SwThemeDef.MIDNIGHT, SwThemeApplier.isNight(second)),
                surfaceOf(second.theme)
            )
            assertEquals(
                "the old instance kept the old palette (the bug this fixes)",
                expectedSurface(SwThemeDef.SIGNATURE, night), surfaceOf(first.theme)
            )
        } finally {
            runCatching { controller.pause().stop().destroy() }
        }
    }

    @Test(timeout = 120_000)
    fun `no theme change means no recreate on resume`() {
        val controller = Robolectric.buildActivity(ShellActivity::class.java).setup()
        try {
            idle()
            val first = controller.get()
            controller.pause().resume()
            idle()
            assertSame(
                "an unchanged pref must not recreate the screen",
                first, controller.get()
            )
        } finally {
            runCatching { controller.pause().stop().destroy() }
        }
    }

    @Test(timeout = 60_000)
    fun `a screen that recreated for its own change is not recreated again on resume`() {
        val controller = Robolectric.buildActivity(CountingHostActivity::class.java).setup()
        try {
            val activity = controller.get()
            // The gallery path: the pref changes, then the screen recreates itself.
            Prefs.setThemeId(app, SwThemeDef.MIDNIGHT.id)
            activity.requestThemeRecreate()
            assertEquals("the screen's own recreate", 1, activity.recreates)

            // Android can defer that recreate while the screen is not resumed; the
            // resume that follows must not queue a second one for the same change.
            controller.pause().resume()
            assertEquals(
                "the onResume staleness check must not repeat the screen's recreate",
                1, activity.recreates
            )
        } finally {
            runCatching { controller.pause().stop().destroy() }
        }
    }
}
