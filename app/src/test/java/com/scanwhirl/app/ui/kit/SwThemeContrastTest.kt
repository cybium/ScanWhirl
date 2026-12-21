package com.scanwhirl.app.ui.kit

import android.app.Application
import android.content.Context
import android.view.ContextThemeWrapper
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Kind: VISUAL-GATE | Screen: kit/theme | Round: Muse-P1-T1
 *
 * Muse-P1 T1 token-pair contrast gate (PHASE1 §7, SLOT-step1c brief): every
 * curated def x {light, night} resolves its own 35-token overlay through a
 * ContextThemeWrapper (the SwThemeResolverTest pattern) and measures the
 * audited pairs with WCAG relative luminance:
 *  - body ink: text / text2 / text3 on surface, surface2 and surface3 (4.5:1);
 *  - accent on bg (4.5:1) and on-accent on accent (4.5:1);
 *  - ok / warn / danger on bg and on their soft fills (4.5:1 each);
 *  - pro on bg and pro on pro-soft (4.5:1);
 *  - the five category hues on bg (4.5:1);
 *  - non-text: boundary and hairline-functional on bg (3:1);
 *  - the OFF switch track vs thumb (3:1);
 *  - tok_scrim composited over tok_surface vs tok_on_scrim (4.5:1).
 *
 * AUTO is excluded on purpose: it is the dynamic-colour def and its wallpaper
 * overlay cannot be statically gated (R3 §6 T5) - it carries no AA badge and is
 * verified by emulator-seed sampling (PHASE1 §7 T5) instead.
 *
 * Translucent fills/inks are composited over what shows through before
 * measuring (a raw ratio against a translucent scrim lies - W5aFoundations
 * precedent). Signature is included and must keep passing; this class adds no
 * hex literal, it reads the resolved resource graph only.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi")
class SwThemeContrastTest {

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
    }

    @Test
    fun textInkClearsAaOnEverySurface() = assertPairs(TEXT_SURFACE_PAIRS)

    @Test
    fun accentAndStatusInksClearAa() = assertPairs(ACCENT_STATUS_PAIRS)

    @Test
    fun categoryAndNonTextPairsClearTheirFloors() = assertPairs(CATEGORY_NON_TEXT_PAIRS)

    @Test
    fun scrimCompositeKeepsOnScrimReadable() {
        val failures = mutableListOf<String>()
        for (def in gatedDefs()) {
            for ((mode, style) in modes(def)) {
                val context = ContextThemeWrapper(app, style)
                val measured = measureScrim(context)
                if (measured < AA_BODY) {
                    failures += failure(def, mode, "on_scrim over scrim/surface", measured, AA_BODY)
                }
            }
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun autoIsExcludedBecauseDynamicCannotBeStaticallyGated() {
        assertEquals(
            "Auto is the only dynamic def",
            listOf(SwThemeDef.AUTO), SwThemeDef.entries.filter { it.isDynamic }
        )
        // Auto starts from Signature; the dynamic overlay on top is wallpaper-
        // dependent, so there is no static palette to gate (R3 §6 T5).
        assertEquals(R.style.Theme_ScanWhirl_Signature, SwThemeDef.AUTO.lightStyleRes)
        assertEquals(
            "the gated slate is every curated def (Signature included)",
            10, gatedDefs().size
        )
    }

    /**
     * Gold Leaf separation (R7 §gold, SLOT-G2): the gold accent must not be
     * mistakable for the warn signal or the Pro badge. A pair is separable when
     * it differs in HUE or in luminance CONTRAST; the old amber def failed both
     * legs for every pair (accent #F9A25D vs warn #FFBA41: 11.7 deg / 1.19:1;
     * accent vs pro #E7C350: 19.2 deg / 1.19:1; warn vs pro: 7.5 deg / 1.00:1).
     * Keeping Pro amber inside Gold Leaf fails today (Pro #E7C350 vs gold
     * #D4AF37: 0.2 deg / 1.23:1), so Pro is deep teal in this def only - the
     * crown shape still carries "Pro" where an icon exists.
     */
    @Test
    fun goldAccentWarnAndProStaySeparable() {
        val failures = mutableListOf<String>()
        for ((mode, style) in modes(SwThemeDef.AMBER)) {
            val context = ContextThemeWrapper(app, style)
            val signals = listOf(
                "accent" to R.color.tok_accent,
                "warn" to R.color.tok_warn,
                "pro" to R.color.tok_pro
            )
            for (i in signals.indices) {
                for (j in i + 1 until signals.size) {
                    val (aName, aRes) = signals[i]
                    val (bName, bRes) = signals[j]
                    val a = SwStyle.color(context, aRes)
                    val b = SwStyle.color(context, bRes)
                    val hue = hueDistance(a, b)
                    val contrast = ratio(a, b)
                    if (hue < MIN_SIGNAL_HUE && contrast < MIN_SIGNAL_CONTRAST) {
                        failures += "${SwThemeDef.AMBER.id} $mode $aName vs $bName: " +
                            "hue ${fmt(hue)} deg, contrast ${fmt(contrast)}:1 " +
                            "(need >= ${fmt(MIN_SIGNAL_HUE)} deg or " +
                            "${fmt(MIN_SIGNAL_CONTRAST)}:1)"
                    }
                }
            }
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    // ---- measurement ------------------------------------------------------

    /** Every def with a static palette; Auto's dynamic overlay is not gated. */
    private fun gatedDefs(): List<SwThemeDef> = SwThemeDef.entries.filterNot { it.isDynamic }

    private fun modes(def: SwThemeDef): List<Pair<String, Int>> =
        listOf("light" to def.lightStyleRes, "night" to def.nightStyleRes)

    private fun assertPairs(pairs: List<ContrastPair>) {
        val failures = mutableListOf<String>()
        for (def in gatedDefs()) {
            for ((mode, style) in modes(def)) {
                val context = ContextThemeWrapper(app, style)
                for (pair in pairs) {
                    val measured = measure(context, pair)
                    if (measured < pair.required) {
                        failures += failure(def, mode, pair.name, measured, pair.required)
                    }
                }
            }
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    private fun failure(def: SwThemeDef, mode: String, pair: String, measured: Double, required: Double) =
        "${def.id} $mode $pair = ${fmt(measured)} (required ${fmt(required)})"

    private fun fmt(value: Double): String = String.format(Locale.US, "%.2f", value)

    private fun measure(context: Context, pair: ContrastPair): Double {
        val fill = SwStyle.color(context, pair.fill)
        // A translucent fill shows the surface through it; soft fills sit on cards.
        val effectiveFill =
            if (isOpaque(fill)) fill else over(fill, SwStyle.color(context, R.color.tok_surface))
        val ink = over(SwStyle.color(context, pair.ink), effectiveFill)
        return ratio(ink, effectiveFill)
    }

    private fun measureScrim(context: Context): Double {
        val surface = SwStyle.color(context, R.color.tok_surface)
        val composite = over(SwStyle.color(context, R.color.tok_scrim), surface)
        // tok_on_scrim is pinned: the overlay never sets it, it resolves from the
        // raw resource (white in both modes).
        val ink = over(SwStyle.color(context, R.color.tok_on_scrim), composite)
        return ratio(ink, composite)
    }

    private fun isOpaque(argb: Int): Boolean = (argb ushr 24) == 0xFF

    /** [fg] (possibly translucent) drawn over [bg]; both ARGB. */
    private fun over(fg: Int, bg: Int): Int {
        val a = (fg ushr 24 and 0xFF) / 255.0
        fun ch(shift: Int): Int {
            val f = fg shr shift and 0xFF
            val b = bg shr shift and 0xFF
            return (f * a + b * (1 - a)).toInt().coerceIn(0, 255)
        }
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    /** WCAG 2.x relative luminance (the W5aFoundations helper). */
    private fun luminance(c: Int): Double {
        fun ch(shift: Int): Double {
            val v = (c shr shift and 0xFF) / 255.0
            return if (v <= 0.04045) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * ch(16) + 0.7152 * ch(8) + 0.0722 * ch(0)
    }

    private fun ratio(a: Int, b: Int): Double {
        val x = luminance(a)
        val y = luminance(b)
        return (max(x, y) + 0.05) / (min(x, y) + 0.05)
    }

    /** HSV hue of [c] in degrees (0..360). */
    private fun hue(c: Int): Double {
        val hsv = FloatArray(3)
        android.graphics.Color.colorToHSV(c, hsv)
        return hsv[0].toDouble()
    }

    /** Shortest circular distance between two hues, in degrees (0..180). */
    private fun hueDistance(a: Int, b: Int): Double {
        val d = kotlin.math.abs(hue(a) - hue(b))
        return min(d, 360.0 - d)
    }

    // ---- the audited pairs ------------------------------------------------

    private data class ContrastPair(val name: String, val ink: Int, val fill: Int, val required: Double)

    private companion object {
        const val AA_BODY = 4.5
        const val AA_NON_TEXT = 3.0

        /** Gold Leaf signal separation: differ by hue OR by luminance contrast. */
        const val MIN_SIGNAL_HUE = 20.0
        const val MIN_SIGNAL_CONTRAST = 1.25

        /** text / text2 / text3 over surface / surface2 / surface3. */
        val TEXT_SURFACE_PAIRS: List<ContrastPair> = run {
            val inks = listOf(
                "text" to R.color.tok_text,
                "text2" to R.color.tok_text_2,
                "text3" to R.color.tok_text_3
            )
            val fills = listOf(
                "surface" to R.color.tok_surface,
                "surface2" to R.color.tok_surface_2,
                "surface3" to R.color.tok_surface_3
            )
            inks.flatMap { (inkName, ink) ->
                fills.map { (fillName, fill) ->
                    ContrastPair("$inkName on $fillName", ink, fill, AA_BODY)
                }
            }
        }

        /** Accent, semantic and Pro inks on their page and container fills. */
        val ACCENT_STATUS_PAIRS: List<ContrastPair> = listOf(
            ContrastPair("accent on bg", R.color.tok_accent, R.color.tok_bg, AA_BODY),
            ContrastPair("onAccent on accent", R.color.tok_on_accent, R.color.tok_accent, AA_BODY),
            ContrastPair("ok on bg", R.color.tok_ok, R.color.tok_bg, AA_BODY),
            ContrastPair("ok on okSoft", R.color.tok_ok, R.color.tok_ok_soft, AA_BODY),
            ContrastPair("warn on bg", R.color.tok_warn, R.color.tok_bg, AA_BODY),
            ContrastPair("warn on warnSoft", R.color.tok_warn, R.color.tok_warn_soft, AA_BODY),
            ContrastPair("danger on bg", R.color.tok_danger, R.color.tok_bg, AA_BODY),
            ContrastPair("danger on dangerSoft", R.color.tok_danger, R.color.tok_danger_soft, AA_BODY),
            ContrastPair("pro on bg", R.color.tok_pro, R.color.tok_bg, AA_BODY),
            ContrastPair("pro on proSoft", R.color.tok_pro, R.color.tok_pro_soft, AA_BODY)
        )

        /** Category hues on bg plus the non-text floors (boundary, hairline, switch). */
        val CATEGORY_NON_TEXT_PAIRS: List<ContrastPair> = run {
            val categories = listOf(
                "catStudy" to R.color.tok_cat_study,
                "catReceipts" to R.color.tok_cat_receipts,
                "catIds" to R.color.tok_cat_ids,
                "catForms" to R.color.tok_cat_forms,
                "catOther" to R.color.tok_cat_other
            ).map { (name, ink) -> ContrastPair("$name on bg", ink, R.color.tok_bg, AA_BODY) }
            categories + listOf(
                ContrastPair(
                    "boundary on bg", R.color.tok_boundary, R.color.tok_bg, AA_NON_TEXT
                ),
                ContrastPair(
                    "hairlineFunctional on bg",
                    R.color.tok_hairline_functional, R.color.tok_bg, AA_NON_TEXT
                ),
                ContrastPair(
                    "switchTrackOff vs switchThumbOff",
                    R.color.tok_switch_track_off, R.color.tok_switch_thumb_off, AA_NON_TEXT
                )
            )
        }
    }
}
