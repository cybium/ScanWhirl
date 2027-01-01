package com.scanwhirl.app.fontcap

import android.app.Application
import android.os.Looper
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.ui.shell.ShellActivity
import com.scanwhirl.app.util.FontScaleCap
import com.scanwhirl.app.util.Prefs
import com.scanwhirl.app.util.TextSizePrefs
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Run on the release AND the diagnostic APK configuration with a 2.0 ceiling.
 * A release execution verifies the stable 1.3 layout only, never the true 200% branch.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "hi-w320dp-h568dp-xhdpi")
class ShellNavigationScaleContractTest {
    @Test(timeout = 60_000)
    fun adaptiveNavUsesRealEffectiveScaleAndKeepsEveryDestination() {
        val app: Application = ApplicationProvider.getApplicationContext()
        Prefs.setIndexBackfillDone(app, true)
        Prefs.setLocaleTag(app, "hi")
        TextSizePrefs.setMode(app, TextSizePrefs.MODE_DEFAULT)
        RuntimeEnvironment.setFontScale(2f)
        val ctl = Robolectric.buildActivity(ShellActivity::class.java).setup()
        try {
            val a = ctl.get()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("hi", a.resources.configuration.locales[0].language)
            val effective = a.resources.configuration.fontScale
            assertEquals(FontScaleCap.apply(2f), effective, 0.001f)
            val d = a.resources.displayMetrics.density
            val root = a.window.decorView
            repeat(3) {
                root.measure(View.MeasureSpec.makeMeasureSpec((320*d).toInt(), View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec((568*d).toInt(), View.MeasureSpec.EXACTLY))
                root.layout(0, 0, root.measuredWidth, root.measuredHeight)
                shadowOf(Looper.getMainLooper()).idle()
            }
            val nav = a.findViewById<LinearLayout>(R.id.swShellNav)
            if (effective >= 1.6f) {
                assertEquals(LinearLayout.VERTICAL, nav.orientation)
                assertEquals(2, nav.childCount)
            } else {
                assertEquals(LinearLayout.HORIZONTAL, nav.orientation)
                assertEquals(5, nav.childCount)
            }
            for (id in listOf(R.id.swNavLibrary, R.id.swNavTools, R.id.swNavScan, R.id.swNavVault, R.id.swNavMe)) {
                val cell = requireNotNull(a.findViewById<View>(id))
                val label = requireNotNull(cell.findViewWithTag<TextView>("label"))
                assertTrue(cell.isShown && cell.isClickable && cell.isFocusable)
                assertTrue(cell.width >= (48*d).toInt() && cell.height >= (48*d).toInt())
                assertFalse(cell.contentDescription.isNullOrBlank())
                if (id != R.id.swNavScan) assertEquals(cell.contentDescription, label.text)
                if (effective >= 1.6f) {
                    val layout = requireNotNull(label.layout)
                    assertEquals("the diagnosed words fit without mid-word wrap: " + label.text,
                        1, layout.lineCount)
                    assertEquals(label.text.length, layout.getLineEnd(0))
                    assertEquals(0, layout.getEllipsisCount(0))
                }
            }
        } finally {
            ctl.pause().stop().destroy()
            Prefs.setLocaleTag(app, "")
            RuntimeEnvironment.setFontScale(1f)
        }
    }
}
