package com.scanwhirl.app.ui.kit

import android.app.Application
import android.os.Build
import android.os.Bundle
import android.util.TypedValue
import android.view.ContextThemeWrapper
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.test.core.app.ApplicationProvider
import com.google.android.material.color.DynamicColors
import com.scanwhirl.app.R
import com.scanwhirl.app.ui.BaseActivity
import com.scanwhirl.app.util.Prefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** A real BaseActivity screen: proves the hookup, not just the helper. */
class SwThemeHostActivity : BaseActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(TextView(this).apply { text = "theme host" })
    }
}

/**
 * Kind: VISUAL-GATE | Screen: kit/theme | Round: Muse-P1-APPLIER
 *
 * Phase 1 step 1b gate (SLOT-step1-resolver-brief §Slot 1b): the theme applier,
 * the activity hookup and the persisted theme choice.
 *  - defaultThemeIsSignature: fresh Prefs stores "signature", it resolves to
 *    Theme.ScanWhirl.Signature for notnight, and a real BaseActivity screen
 *    actually gets that overlay (the hookup runs before content inflation).
 *  - nightDefResolvesNightStyle: two defs pick their night member via
 *    styleFor(def, night) and the Night overlay resolves night hexes even under
 *    notnight qualifiers (the overlays are qualifier-invariant by design).
 *  - everyDefHasBothStyles: the 10-entry slate, unique ids, non-zero light and
 *    night style ids, Auto pinned to the Signature pair and the only dynamic
 *    def, three real preview seed colours, and every def's overlay resolves
 *    swTokAccent (a def without its palette still resolves through Signature).
 *  - autoFallsBackBelow31: on SDK 28 (the oldest below-31 jar CI prefetches;
 *    tools/ci/robolectric-sdks.txt) Auto applies no dynamic overlay
 *    (isDynamicColorAvailable is false) and keeps the Signature style and the
 *    base M3 colorPrimary.
 *  - noGlobalDynamicApplication: source scan - applyToActivitiesIfAvailable is
 *    never called anywhere, and the per-activity call lives only in
 *    SwThemeApplier (R3 §5, risk 4: one global apply would repaint every def).
 *
 * Existing exact-hex pins (W5aFoundationsTest) remain the Signature
 * pixel-identity proof and are not touched by this class.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi")
class SwThemeApplierTest {

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
    }

    private fun resolvedColor(theme: android.content.res.Resources.Theme, attrId: Int): Int {
        val value = TypedValue()
        assertTrue("attr $attrId resolves", theme.resolveAttribute(attrId, value, true))
        return value.data
    }

    @Test
    fun defaultThemeIsSignature() {
        // Fresh app per test: no theme_id written yet.
        assertEquals("default theme def", SwThemeDef.SIGNATURE.id, Prefs.themeId(app))
        val def = SwThemeDef.byId(Prefs.themeId(app))
        assertEquals(SwThemeDef.SIGNATURE, def)
        val style = SwThemeApplier.styleFor(def, night = false)
        assertEquals(R.style.Theme_ScanWhirl_Signature, style)
        assertEquals("Theme.ScanWhirl.Signature", app.resources.getResourceEntryName(style))

        // The hookup, not just the helper: a real screen is themed before inflation.
        val host = Robolectric.buildActivity(SwThemeHostActivity::class.java).setup().get()
        assertEquals(
            ContextCompat.getColor(app, R.color.signature_theme_light_tok_surface),
            resolvedColor(host.theme, R.attr.swTokSurface)
        )
        assertEquals(
            "SwStyle reads the same overlay",
            ContextCompat.getColor(app, R.color.signature_theme_light_tok_surface),
            SwStyle.color(host, R.color.tok_surface)
        )
    }

    @Test
    fun proOnlyThemeFallsBackToSignatureForFree() {
        Prefs.setThemeId(app, SwThemeDef.AMBER.id)
        // The test build is Pro by default; force Free for this check.
        com.scanwhirl.app.util.LegacyAccessPrefs.setTestOverride(app, false)
        try {
            assertEquals(
                "a Pro-only palette is refused for a Free user",
                SwThemeDef.SIGNATURE, SwThemeApplier.currentDef(app)
            )
            assertEquals(
                "and the applier resolves Signature's style",
                R.style.Theme_ScanWhirl_Signature,
                SwThemeApplier.styleFor(SwThemeApplier.currentDef(app), night = false)
            )
            assertEquals(
                "the stored id is left untouched so a purchase re-applies it",
                SwThemeDef.AMBER.id, Prefs.themeId(app)
            )
        } finally {
            com.scanwhirl.app.util.LegacyAccessPrefs.setTestOverride(app, null)
        }
        // Pro in both configurations: the test-build default, or a recorded purchase.
        com.scanwhirl.app.util.LegacyAccessPrefs.setPro(app, true)
        assertEquals(
            "a Pro user gets the stored Gold Leaf def",
            SwThemeDef.AMBER, SwThemeApplier.currentDef(app)
        )
    }

    @Test
    fun nightDefResolvesNightStyle() {
        // Signature (real palette) and Auto (contractually Signature-based).
        for (def in listOf(SwThemeDef.SIGNATURE, SwThemeDef.AUTO)) {
            assertEquals(
                "${def.id} night member",
                def.nightStyleRes, SwThemeApplier.styleFor(def, night = true)
            )
            assertNotEquals(
                "${def.id} ships a light+night pair",
                def.lightStyleRes, def.nightStyleRes
            )
            val night = ContextThemeWrapper(app, SwThemeApplier.styleFor(def, night = true))
            val light = ContextThemeWrapper(app, SwThemeApplier.styleFor(def, night = false))
            assertEquals(
                "${def.id} night surface",
                ContextCompat.getColor(app, R.color.signature_theme_night_tok_surface),
                resolvedColor(night.theme, R.attr.swTokSurface)
            )
            assertEquals(
                "${def.id} light surface",
                ContextCompat.getColor(app, R.color.signature_theme_light_tok_surface),
                resolvedColor(light.theme, R.attr.swTokSurface)
            )
        }
    }

    @Test
    fun everyDefHasBothStyles() {
        assertEquals(
            listOf(
                "signature", "midnight", "graphite", "sepia", "forest",
                "amber", "rose", "arctic", "amoled", "auto"
            ),
            SwThemeDef.entries.map { it.id }
        )
        assertEquals("ids are unique", 10, SwThemeDef.entries.map { it.id }.toSet().size)
        for (def in SwThemeDef.entries) {
            assertNotEquals("${def.id} light style", 0, def.lightStyleRes)
            assertNotEquals("${def.id} night style", 0, def.nightStyleRes)
            assertEquals("${def.id} preview seeds", 3, def.previewSeedColors.size)
            for (seed in def.previewSeedColors) {
                // Throws if the id is not a real colour resource.
                ContextCompat.getColor(app, seed)
            }
            assertTrue("${def.id} has an English name", app.getString(def.nameRes).isNotEmpty())
            assertTrue("${def.id} has a Hindi name", app.getString(def.hindiNameRes).isNotEmpty())
            // Every def's overlay resolves the token contract (a def without its own
            // palette still resolves through Signature until the palette slot lands).
            val accent = resolvedColor(
                ContextThemeWrapper(app, def.lightStyleRes).theme, R.attr.swTokAccent
            )
            assertNotEquals("${def.id} resolves a real swTokAccent", 0, accent)
        }
        // Signature is the frozen baseline and Auto starts from it, so their accent
        // is pinned exactly; the other defs get their own hexes in the palette slot.
        for (def in listOf(SwThemeDef.SIGNATURE, SwThemeDef.AUTO)) {
            assertEquals(
                "${def.id} uses the Signature accent",
                ContextCompat.getColor(app, R.color.signature_theme_light_tok_accent),
                resolvedColor(
                    ContextThemeWrapper(app, def.lightStyleRes).theme, R.attr.swTokAccent
                )
            )
        }
        assertEquals(R.style.Theme_ScanWhirl_Signature, SwThemeDef.AUTO.lightStyleRes)
        assertEquals(R.style.Theme_ScanWhirl_Signature_Night, SwThemeDef.AUTO.nightStyleRes)
        assertTrue(SwThemeDef.AUTO.isDynamic)
        assertEquals(
            "Auto is the only dynamic def",
            listOf(SwThemeDef.AUTO), SwThemeDef.entries.filter { it.isDynamic }
        )
        assertEquals("unknown ids fall back", SwThemeDef.SIGNATURE, SwThemeDef.byId("no-such-def"))
        assertEquals(SwThemeDef.FOREST, SwThemeDef.byId("forest"))
    }

    @Test
    @Config(sdk = [28], qualifiers = "w360dp-h800dp-xhdpi")
    fun autoFallsBackBelow31() {
        assertTrue(Build.VERSION.SDK_INT < 31)
        assertFalse(DynamicColors.isDynamicColorAvailable())
        Prefs.setThemeId(app, SwThemeDef.AUTO.id)
        assertEquals(SwThemeDef.AUTO, SwThemeDef.current(app))
        assertFalse(SwThemeApplier.dynamicApplies(SwThemeDef.AUTO))
        assertEquals(
            R.style.Theme_ScanWhirl_Signature,
            SwThemeApplier.styleFor(SwThemeDef.current(app), night = false)
        )

        val host = Robolectric.buildActivity(SwThemeHostActivity::class.java).setup().get()
        assertEquals(
            "Auto below 31 keeps the Signature overlay",
            ContextCompat.getColor(app, R.color.signature_theme_light_tok_surface),
            resolvedColor(host.theme, R.attr.swTokSurface)
        )
        // No dynamic overlay was applied: M3 colorPrimary is still the base token.
        assertEquals(
            ContextCompat.getColor(app, R.color.sf_primary),
            resolvedColor(host.theme, androidx.appcompat.R.attr.colorPrimary)
        )
    }

    @Test
    fun noGlobalDynamicApplication() {
        val root = File("src/main")
        assertTrue("app sources at ${root.absolutePath}", root.isDirectory)
        val sources: Map<String, String> = root.walkTopDown()
            .filter { it.isFile && (it.extension == "kt" || it.extension == "java") }
            .associate { it.relativeTo(root).invariantSeparatorsPath to it.readText(Charsets.UTF_8) }
        assertTrue("sources scanned", sources.size > 100)

        val global = sources.filterValues { it.contains("applyToActivitiesIfAvailable(") }.keys.toList()
        assertEquals(
            "global dynamic color apply is forbidden (R3 §5, risk 4)",
            emptyList<String>(), global
        )

        val perActivity = sources.filterValues { it.contains("applyToActivityIfAvailable(") }.keys.toList()
        assertEquals(
            "the per-activity dynamic apply lives only in the applier",
            listOf("java/com/scanwhirl/app/ui/kit/SwThemeApplier.kt"), perActivity
        )
    }
}
