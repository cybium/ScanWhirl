package com.scanwhirl.app.ui.kit

import android.app.Application
import android.content.res.Resources
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.util.TypedValue
import android.view.ContextThemeWrapper
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.test.core.app.ApplicationProvider
import com.google.android.material.color.DynamicColors
import com.scanwhirl.app.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Kind: PROBE | Screen: kit/theme | Round: Muse-P1-SPIKE
 * SPIKE S1/S2 (Phase 1 §3): proves or disproves runtime themes via custom
 * swTok* attrs + ContextThemeWrapper in this Views codebase, including
 * ?attr colours in a shape fill (T2), a colour selector (T3) and a
 * dialog-theme wrapper chain (T4). The spike resources (attrs_sw,
 * colors_sw_spike, themes_sw_spike, bg_sw_spike, sel_sw_spike) are inert:
 * nothing in app code or layouts references them.
 *
 * S3 report: no androidx.core DynamicColors is on this classpath
 * (androidx.core:core-1.16.0's classes.jar contains no Dynamic* class, and
 * app/src/main has no DynamicColors usage). The DynamicColors present is
 * Material 1.12.0's com.google.android.material.color.DynamicColors, whose
 * isDynamicColorAvailable() is SDK_INT >= 31 plus (BuildCompat.isAtLeastT()
 * or a supported-manufacturer check), verified in its bytecode. At this
 * sandbox's sdk 35 the isAtLeastT branch makes the gate TRUE, so the spec's
 * assumed false-in-tests path does not hold at sdk 35; T5 pins that
 * documented precondition instead of asserting a false fallback.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi")
class SwThemeSpikeTest {

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
    }

    private fun resolvedColor(theme: Resources.Theme, attrId: Int): Int {
        val value = TypedValue()
        assertTrue("attr resolves", theme.resolveAttribute(attrId, value, true))
        return value.data
    }

    @Test
    fun wrapperResolvesAttr() {
        val themed = ContextThemeWrapper(app, R.style.Theme_ScanWhirl_Spike)
        assertEquals(
            ContextCompat.getColor(app, R.color.sw_spike_surface),
            resolvedColor(themed.theme, R.attr.swTokSurface)
        )
        assertEquals(
            ContextCompat.getColor(app, R.color.sw_spike_text),
            resolvedColor(themed.theme, R.attr.swTokText)
        )
    }

    @Test
    fun shapeFillUsesAttr() {
        val themed = ContextThemeWrapper(app, R.style.Theme_ScanWhirl_Spike)
        val drawable = AppCompatResources.getDrawable(themed, R.drawable.bg_sw_spike)
            as GradientDrawable
        assertNotNull("shape has a solid fill colour", drawable.color)
        assertEquals(
            ContextCompat.getColor(app, R.color.sw_spike_surface),
            drawable.color!!.defaultColor
        )
    }

    @Test
    fun selectorUsesAttr() {
        val themed = ContextThemeWrapper(app, R.style.Theme_ScanWhirl_Spike)
        val surface = ContextCompat.getColor(app, R.color.sw_spike_surface)
        val text = ContextCompat.getColor(app, R.color.sw_spike_text)
        val selector = ResourcesCompat.getColorStateList(
            themed.resources, R.color.sel_sw_spike, themed.theme
        )
        assertNotNull("selector inflates with the themed context", selector)
        assertEquals(
            text,
            selector!!.getColorForState(intArrayOf(android.R.attr.state_checked), surface)
        )
        assertEquals(surface, selector.getColorForState(intArrayOf(), text))
    }

    @Test
    fun dialogChainResolves() {
        // SPIKE S2 dialog chain: the platform Material dialog theme defines no
        // swTok* attrs, so resolution must fall through the wrapper chain to
        // the spike theme wrapped underneath. If Robolectric breaks that
        // fall-through this probe fails as-is: that is a genuine spike result
        // for the dialog-wrapping approach, not something to weaken.
        val themed = ContextThemeWrapper(app, R.style.Theme_ScanWhirl_Spike)
        val dialogThemed = ContextThemeWrapper(themed, android.R.style.Theme_Material_Dialog)
        assertEquals(
            ContextCompat.getColor(app, R.color.sw_spike_surface),
            resolvedColor(dialogThemed.theme, R.attr.swTokSurface)
        )
    }

    @Test
    fun dynamicGateMatchesDocumentedPrecondition() {
        // Named for what the code reading supports (see class KDoc S3 note):
        // at sdk 35, Material's gate is true via the isAtLeastT branch, so
        // asserting a false fallback here would fail for the wrong reason.
        // The false path needs an sdk < 31 sandbox or a device (Phase 1 T5).
        assertTrue(Build.VERSION.SDK_INT >= 33)
        assertTrue(DynamicColors.isDynamicColorAvailable())
    }
}
