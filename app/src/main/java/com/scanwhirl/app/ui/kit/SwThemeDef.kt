package com.scanwhirl.app.ui.kit

import android.content.Context
import androidx.annotation.StringRes
import androidx.annotation.StyleRes
import com.scanwhirl.app.R
import com.scanwhirl.app.util.Prefs
import com.scanwhirl.app.util.ProGate

/**
 * Muse-P1: the theme slate (PHASE1 §2, final per §9.5) as one picker entry per def.
 *
 * A def is a *concept* with a light and a night member: the brightness pref
 * ([Prefs.themeMode]) and the system night flag choose the member, the def chooses
 * the palette. [AUTO] is the dynamic-colour entry: it starts from Signature and, on
 * API 31+ with Material's dynamic-color gate open, gets a per-activity
 * `DynamicColors` overlay on top (never a global apply - see SwThemeApplier).
 *
 * Every curated def ships its own light/night palette pair
 * (`colors_sw_<name>.xml` + `themes_sw_<name>.xml`) gated by the T1 token-pair
 * contrast gate (SwThemeContrastTest). The persisted Signature id stays the
 * default and Auto keeps the Signature pair as its dynamic base; Auto is never
 * statically contrast-gated (R3 §6 T5).
 */
enum class SwThemeDef(
    /** Stable persistence id ([Prefs.themeId]); never rename an existing one. */
    val id: String,
    /** English name (values/strings_sw_theme.xml). */
    @StringRes val nameRes: Int,
    /** Hindi name (the *_hi key, available in every locale for a bilingual label). */
    @StringRes val hindiNameRes: Int,
    @StyleRes val lightStyleRes: Int,
    @StyleRes val nightStyleRes: Int,
    /**
     * Three @ColorRes ids sampled from the def's own light palette entries
     * (accent, background, surface) for the B2 preview card.
     */
    val previewSeedColors: List<Int>,
    /** True only for Auto: dynamic colour is applied per activity, API 31+ only. */
    val isDynamic: Boolean = false,
    /**
     * True when the palette is a Pro extra (Gold Leaf). Free users see the card
     * locked in the picker and the applier falls back to Signature.
     */
    val proOnly: Boolean = false
) {
    SIGNATURE(
        "signature",
        R.string.theme_def_signature, R.string.theme_def_signature_hi,
        R.style.Theme_ScanWhirl_Signature, R.style.Theme_ScanWhirl_Signature_Night,
        SIGNATURE_PREVIEW_SEEDS
    ),
    FAULTLINE(
        "faultline",
        R.string.theme_def_faultline, R.string.theme_def_faultline_hi,
        R.style.Theme_ScanWhirl_Faultline, R.style.Theme_ScanWhirl_Faultline_Night,
        FAULTLINE_PREVIEW_SEEDS
    ),
    MIDNIGHT(
        "midnight",
        R.string.theme_def_midnight, R.string.theme_def_midnight_hi,
        R.style.Theme_ScanWhirl_Midnight, R.style.Theme_ScanWhirl_Midnight_Night,
        MIDNIGHT_PREVIEW_SEEDS
    ),
    GRAPHITE(
        "graphite",
        R.string.theme_def_graphite, R.string.theme_def_graphite_hi,
        R.style.Theme_ScanWhirl_Graphite, R.style.Theme_ScanWhirl_Graphite_Night,
        GRAPHITE_PREVIEW_SEEDS
    ),
    SEPIA(
        "sepia",
        R.string.theme_def_sepia, R.string.theme_def_sepia_hi,
        R.style.Theme_ScanWhirl_Sepia, R.style.Theme_ScanWhirl_Sepia_Night,
        SEPIA_PREVIEW_SEEDS
    ),
    FOREST(
        "forest",
        R.string.theme_def_forest, R.string.theme_def_forest_hi,
        R.style.Theme_ScanWhirl_Forest, R.style.Theme_ScanWhirl_Forest_Night,
        FOREST_PREVIEW_SEEDS
    ),
    // Gold Leaf (renamed from Amber Sunset): the enum and resource names keep the
    // original "amber" because that is the persisted id - never rename it.
    AMBER(
        "amber",
        R.string.theme_def_amber, R.string.theme_def_amber_hi,
        R.style.Theme_ScanWhirl_Amber, R.style.Theme_ScanWhirl_Amber_Night,
        AMBER_PREVIEW_SEEDS, proOnly = true
    ),
    ROSE(
        "rose",
        R.string.theme_def_rose, R.string.theme_def_rose_hi,
        R.style.Theme_ScanWhirl_Rose, R.style.Theme_ScanWhirl_Rose_Night,
        ROSE_PREVIEW_SEEDS
    ),
    ARCTIC(
        "arctic",
        R.string.theme_def_arctic, R.string.theme_def_arctic_hi,
        R.style.Theme_ScanWhirl_Arctic, R.style.Theme_ScanWhirl_Arctic_Night,
        ARCTIC_PREVIEW_SEEDS
    ),
    AMOLED(
        "amoled",
        R.string.theme_def_amoled, R.string.theme_def_amoled_hi,
        R.style.Theme_ScanWhirl_Amoled, R.style.Theme_ScanWhirl_Amoled_Night,
        AMOLED_PREVIEW_SEEDS
    ),
    AUTO(
        "auto",
        R.string.theme_def_auto, R.string.theme_def_auto_hi,
        R.style.Theme_ScanWhirl_Signature, R.style.Theme_ScanWhirl_Signature_Night,
        SIGNATURE_PREVIEW_SEEDS, isDynamic = true
    );

    /** True when [context] may use this def: the slate is free, Gold Leaf is Pro. */
    fun allowedFor(context: Context): Boolean = !proOnly || ProGate.isPro(context)

    companion object {
        /** The stored def, or Signature when the pref is unset or names a removed def. */
        fun byId(id: String?): SwThemeDef = entries.firstOrNull { it.id == id } ?: SIGNATURE

        /**
         * The def actually in effect on this device: the stored choice, or Signature
         * when it is unset/removed or names a Pro palette this user does not own.
         * The stored id is left untouched, so the choice re-applies after a purchase.
         */
        fun current(context: Context): SwThemeDef =
            byId(Prefs.themeId(context)).takeIf { it.allowedFor(context) } ?: SIGNATURE
    }
}

/** Signature's accent / background / surface (light palette). */
private val SIGNATURE_PREVIEW_SEEDS = listOf(
    R.color.signature_theme_light_tok_accent,
    R.color.signature_theme_light_tok_bg,
    R.color.signature_theme_light_tok_surface
)

/** Faultline preview seeds (light accent / background / surface). */
private val FAULTLINE_PREVIEW_SEEDS = listOf(
    R.color.faultline_theme_light_tok_accent,
    R.color.faultline_theme_light_tok_bg,
    R.color.faultline_theme_light_tok_surface
)

/** Midnight Ink preview seeds (light accent / background / surface). */
private val MIDNIGHT_PREVIEW_SEEDS = listOf(
    R.color.midnight_theme_light_tok_accent,
    R.color.midnight_theme_light_tok_bg,
    R.color.midnight_theme_light_tok_surface
)

/** Graphite Mono preview seeds (light accent / background / surface). */
private val GRAPHITE_PREVIEW_SEEDS = listOf(
    R.color.graphite_theme_light_tok_accent,
    R.color.graphite_theme_light_tok_bg,
    R.color.graphite_theme_light_tok_surface
)

/** Paper Sepia preview seeds (light accent / background / surface). */
private val SEPIA_PREVIEW_SEEDS = listOf(
    R.color.sepia_theme_light_tok_accent,
    R.color.sepia_theme_light_tok_bg,
    R.color.sepia_theme_light_tok_surface
)

/** Forest preview seeds (light accent / background / surface). */
private val FOREST_PREVIEW_SEEDS = listOf(
    R.color.forest_theme_light_tok_accent,
    R.color.forest_theme_light_tok_bg,
    R.color.forest_theme_light_tok_surface
)

/** Gold Leaf preview seeds (light accent / background / surface). */
private val AMBER_PREVIEW_SEEDS = listOf(
    R.color.amber_theme_light_tok_accent,
    R.color.amber_theme_light_tok_bg,
    R.color.amber_theme_light_tok_surface
)

/** Rose Desk preview seeds (light accent / background / surface). */
private val ROSE_PREVIEW_SEEDS = listOf(
    R.color.rose_theme_light_tok_accent,
    R.color.rose_theme_light_tok_bg,
    R.color.rose_theme_light_tok_surface
)

/** Arctic preview seeds (light accent / background / surface). */
private val ARCTIC_PREVIEW_SEEDS = listOf(
    R.color.arctic_theme_light_tok_accent,
    R.color.arctic_theme_light_tok_bg,
    R.color.arctic_theme_light_tok_surface
)

/** AMOLED Black preview seeds (light accent / background / surface). */
private val AMOLED_PREVIEW_SEEDS = listOf(
    R.color.amoled_theme_light_tok_accent,
    R.color.amoled_theme_light_tok_bg,
    R.color.amoled_theme_light_tok_surface
)
