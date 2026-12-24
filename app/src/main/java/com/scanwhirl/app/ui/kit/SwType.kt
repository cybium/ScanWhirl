package com.scanwhirl.app.ui.kit

import android.content.Context
import android.graphics.Typeface
import androidx.core.content.res.ResourcesCompat
import com.scanwhirl.app.R
import java.util.WeakHashMap

/**
 * v2 UI: 01_home_A — Manrope (SIL OFL, `docs/licenses/manrope-OFL.txt`).
 *
 * The kit asks for a weight, never for a platform family, so dropping the
 * bundle in one place changes every screen. If the font ever fails to load the
 * platform sans family keeps the text readable.
 */
object SwType {

    /**
     * The one type scale (DESIGN_DIRECTION §C). Screens ask for a role, never an ad-hoc
     * sp literal. Values are sp at font scale 1.0 and are exposed as `sw_text_*` dimens
     * for XML that cannot call Kotlin.
     *
     * The design spec's role sizes are 22/16/14 (not the old 20/15/13): a task header is
     * 22sp/700, body and command rows 16sp, labels 14sp, and only nonessential Latin
     * metadata may sit at 12sp. Hindi metadata is floored at 14sp by the resource override.
     */
    const val RESULT_TITLE_SP = 24f
    const val TITLE_SP = 22f
    const val HEADING_SP = 18f
    const val BODY_SP = 16f
    const val LABEL_SP = 14f
    const val SMALL_SP = 14f
    const val CAPTION_SP = 12f

    /** 1.4.0 R1: the absolute floor. No kit role may ever render below 12sp. */
    const val CAPTION_MIN_SP = CAPTION_SP

    const val REGULAR = 400
    const val MEDIUM = 500
    const val SEMIBOLD = 600
    const val BOLD = 700
    const val EXTRABOLD = 800

    private val cache = WeakHashMap<Context, MutableMap<Int, Typeface>>()

    private fun fontRes(weight: Int): Int = when {
        weight >= EXTRABOLD -> R.font.manrope_extrabold
        weight >= BOLD -> R.font.manrope_bold
        weight >= SEMIBOLD -> R.font.manrope_semibold
        weight >= MEDIUM -> R.font.manrope_medium
        else -> R.font.manrope_regular
    }

    fun of(context: Context, weight: Int): Typeface {
        // Hindi: Manrope has no Devanagari glyphs. Android's tested sans-serif fallback
        // (Roboto + Noto Sans Devanagari on device) keeps every matra attached and the
        // baseline stable; mixing the two faces inside one label is what broke Sign/Hide.
        if (com.scanwhirl.app.util.AppLanguage.showingHindi(context)) {
            val style = when {
                weight >= BOLD -> Typeface.BOLD
                weight >= SEMIBOLD -> Typeface.BOLD
                weight >= MEDIUM -> Typeface.NORMAL
                else -> Typeface.NORMAL
            }
            return Typeface.create("sans-serif", style)
        }
        val perContext = cache.getOrPut(context) { mutableMapOf() }
        perContext[weight]?.let { return it }
        val loaded = runCatching {
            ResourcesCompat.getFont(context, fontRes(weight))
        }.getOrNull() ?: Typeface.create("sans-serif", if (weight >= BOLD) Typeface.BOLD else Typeface.NORMAL)
        perContext[weight] = loaded
        return loaded
    }

    fun regular(context: Context): Typeface = of(context, REGULAR)
    fun medium(context: Context): Typeface = of(context, MEDIUM)
    fun semibold(context: Context): Typeface = of(context, SEMIBOLD)
    fun bold(context: Context): Typeface = of(context, BOLD)
    fun extraBold(context: Context): Typeface = of(context, EXTRABOLD)

    /**
     * Editorial serif face for Paper & Ink Studio display titles and document headings.
     * Hindi falls back to platform Devanagari sans so matras never detach.
     */
    fun editorial(context: Context, weight: Int = BOLD): Typeface {
        if (com.scanwhirl.app.util.AppLanguage.showingHindi(context)) {
            return of(context, weight)
        }
        val style = if (weight >= SEMIBOLD) Typeface.BOLD else Typeface.NORMAL
        return Typeface.create(Typeface.SERIF, style)
    }
}
