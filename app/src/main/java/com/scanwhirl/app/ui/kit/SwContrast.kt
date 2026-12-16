package com.scanwhirl.app.ui.kit

import android.content.Context
import android.view.ContextThemeWrapper
import androidx.annotation.StringRes
import com.scanwhirl.app.R
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Muse-P1 B2: the honest contrast badge the theme gallery shows on a palette card.
 *
 * The T1 gate (SwThemeContrastTest, the test-time authority for the token pairs)
 * already proves every curated def clears AA in both members. This helper exists
 * so the GALLERY can show that verdict next to each palette: it is the same WCAG
 * 2.x relative-luminance math over the same audited text pairs, resolved from a
 * def's own overlay at runtime instead of a hand-kept table. A hand-kept table
 * (or a generated resource file) would drift the moment a palette is retuned and
 * the badge would then lie; resolving the real overlay cannot drift from the
 * real overlay.
 *
 * Cost: 9 curated defs x 2 members x 25 pairs = 450 pair measurements when the
 * gallery opens - each a handful of theme lookups, so a few milliseconds once.
 *
 * AUTO is never badged: its dynamic wallpaper overlay cannot be statically gated
 * (PHASE1 §7 T5, R3 §6), so [badge] returns null for it and the card says
 * "Uses your wallpaper" instead.
 */
object SwContrast {

    /** AA body-text floor (WCAG 1.4.3). */
    const val AA_BODY = 4.5

    /** AA large-text floor (WCAG 1.4.3), also the non-text floor (1.4.11). */
    const val AA_LARGE = 3.0

    /** The badge level for one def, lowest passing level first in the ladder. */
    enum class Badge(@StringRes val labelRes: Int) {
        AA(R.string.theme_gallery_badge_aa),
        AA_LARGE(R.string.theme_gallery_badge_aa_large),
        LOW(R.string.theme_gallery_badge_low)
    }

    /**
     * The audited TEXT pairs (ink to fill), resource ids only, mirroring T1's
     * 4.5:1 set in SwThemeContrastTest: text/text2/text3 on the three surfaces,
     * accent and the semantic inks on their page/container fills, the five
     * category hues on bg, and on-scrim over the scrim (composited over the
     * surface, exactly like T1). The 3:1 non-text pairs are deliberately
     * excluded - AA / AA Large are text conformance levels. If T1's pair list
     * changes, change this one too: SwThemeGalleryTest pins the count.
     */
    internal val TEXT_PAIRS: List<Pair<Int, Int>> = buildList {
        val inks = listOf(R.color.tok_text, R.color.tok_text_2, R.color.tok_text_3)
        val fills = listOf(R.color.tok_surface, R.color.tok_surface_2, R.color.tok_surface_3)
        for (ink in inks) for (fill in fills) add(ink to fill)
        addAll(
            listOf(
                R.color.tok_accent to R.color.tok_bg,
                R.color.tok_on_accent to R.color.tok_accent,
                R.color.tok_ok to R.color.tok_bg,
                R.color.tok_ok to R.color.tok_ok_soft,
                R.color.tok_warn to R.color.tok_bg,
                R.color.tok_warn to R.color.tok_warn_soft,
                R.color.tok_danger to R.color.tok_bg,
                R.color.tok_danger to R.color.tok_danger_soft,
                R.color.tok_pro to R.color.tok_bg,
                R.color.tok_pro to R.color.tok_pro_soft,
                R.color.tok_cat_study to R.color.tok_bg,
                R.color.tok_cat_receipts to R.color.tok_bg,
                R.color.tok_cat_ids to R.color.tok_bg,
                R.color.tok_cat_forms to R.color.tok_bg,
                R.color.tok_cat_other to R.color.tok_bg,
                // The scrim pair: a translucent fill, so pairRatio composites it
                // over the surface and the ink over that - T1's measureScrim.
                R.color.tok_on_scrim to R.color.tok_scrim
            )
        )
    }

    /**
     * The smallest text-pair ratio of [def] across BOTH members (light and night):
     * a def is one concept, so its badge must not change with the brightness
     * switch. Mirrors T1's compositing: a translucent fill shows the surface
     * through it, and a translucent ink is composited over its effective fill.
     */
    fun minimumRatio(context: Context, def: SwThemeDef): Double {
        var lowest = Double.MAX_VALUE
        for (night in listOf(false, true)) {
            val themed = ContextThemeWrapper(context, SwThemeApplier.styleFor(def, night))
            for ((ink, fill) in TEXT_PAIRS) {
                lowest = min(lowest, pairRatio(themed, ink, fill))
            }
        }
        return lowest
    }

    /**
     * The badge for [def], or null for the dynamic Auto def (wallpaper colours
     * cannot be statically gated). The ladder is the brief's: AA at 4.5+,
     * AA Large at 3.0+, else Low contrast - which is never hidden.
     */
    fun badge(context: Context, def: SwThemeDef): Badge? {
        if (def.isDynamic) return null
        val lowest = minimumRatio(context, def)
        return when {
            lowest >= AA_BODY -> Badge.AA
            lowest >= AA_LARGE -> Badge.AA_LARGE
            else -> Badge.LOW
        }
    }

    private fun pairRatio(context: Context, ink: Int, fill: Int): Double {
        val fillColor = SwStyle.color(context, fill)
        // A translucent fill shows the surface through it; soft fills sit on cards.
        val effectiveFill =
            if (isOpaque(fillColor)) fillColor
            else over(fillColor, SwStyle.color(context, R.color.tok_surface))
        val inkColor = over(SwStyle.color(context, ink), effectiveFill)
        return ratio(inkColor, effectiveFill)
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

    /** WCAG 2.x contrast ratio between two opaque colours. */
    fun ratio(a: Int, b: Int): Double {
        val x = luminance(a)
        val y = luminance(b)
        return (max(x, y) + 0.05) / (min(x, y) + 0.05)
    }

    /** WCAG 2.x relative luminance. */
    private fun luminance(c: Int): Double {
        fun ch(shift: Int): Double {
            val v = (c shr shift and 0xFF) / 255.0
            return if (v <= 0.04045) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * ch(16) + 0.7152 * ch(8) + 0.0722 * ch(0)
    }
}
