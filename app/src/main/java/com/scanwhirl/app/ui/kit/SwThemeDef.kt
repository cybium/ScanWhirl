package com.scanwhirl.app.ui.kit

import android.content.Context
import androidx.annotation.StringRes
import androidx.annotation.StyleRes
import com.scanwhirl.app.R
import com.scanwhirl.app.util.Prefs

/**
 * Muse-P1: the theme slate (PHASE1 §2, final per §9.5) as one picker entry per def.
 *
 * A def is a *concept* with a light and a night member: the brightness pref
 * ([Prefs.themeMode]) and the system night flag choose the member, the def chooses
 * the palette. [AUTO] is the dynamic-colour entry: it starts from Signature and, on
 * API 31+ with Material's dynamic-color gate open, gets a per-activity
 * `DynamicColors` overlay on top (never a global apply - see SwThemeApplier).
 *
 * Right now only Signature ships real palette entries. Every other def points at
 * the Signature style pair and reuses its preview seeds so the contract (id, names,
 * style pair, seeds) is complete and testable; the palettes land in the next slot.
 *
 * TODO(Muse-P1): NEXT SLOT - author the nine curated palettes
 * (`colors_sw_<name>.xml` + `themes_sw_<name>.xml` light/night pairs, generated
 * from one seed per def with MCU SchemeTonalSpot or Theme Builder, then hand-tuned
 * and gated by the T1 contrast gate), then repoint each def's [lightStyleRes] /
 * [nightStyleRes] / [previewSeedColors] at its own entries. Signature stays the
 * frozen regression baseline; Auto keeps the Signature pair as its base.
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
     * Three @ColorRes ids sampled from the def's Signature-style palette entries
     * (accent, background, surface) for the B2 preview card. Today every def reuses
     * Signature's entries until its own palette lands (TODO above).
     */
    val previewSeedColors: List<Int>,
    /** True only for Auto: dynamic colour is applied per activity, API 31+ only. */
    val isDynamic: Boolean = false
) {
    SIGNATURE(
        "signature",
        R.string.theme_def_signature, R.string.theme_def_signature_hi,
        R.style.Theme_ScanWhirl_Signature, R.style.Theme_ScanWhirl_Signature_Night,
        SIGNATURE_PREVIEW_SEEDS
    ),
    MIDNIGHT(
        "midnight",
        R.string.theme_def_midnight, R.string.theme_def_midnight_hi,
        R.style.Theme_ScanWhirl_Signature, R.style.Theme_ScanWhirl_Signature_Night,
        SIGNATURE_PREVIEW_SEEDS
    ),
    GRAPHITE(
        "graphite",
        R.string.theme_def_graphite, R.string.theme_def_graphite_hi,
        R.style.Theme_ScanWhirl_Signature, R.style.Theme_ScanWhirl_Signature_Night,
        SIGNATURE_PREVIEW_SEEDS
    ),
    SEPIA(
        "sepia",
        R.string.theme_def_sepia, R.string.theme_def_sepia_hi,
        R.style.Theme_ScanWhirl_Signature, R.style.Theme_ScanWhirl_Signature_Night,
        SIGNATURE_PREVIEW_SEEDS
    ),
    FOREST(
        "forest",
        R.string.theme_def_forest, R.string.theme_def_forest_hi,
        R.style.Theme_ScanWhirl_Signature, R.style.Theme_ScanWhirl_Signature_Night,
        SIGNATURE_PREVIEW_SEEDS
    ),
    AMBER(
        "amber",
        R.string.theme_def_amber, R.string.theme_def_amber_hi,
        R.style.Theme_ScanWhirl_Signature, R.style.Theme_ScanWhirl_Signature_Night,
        SIGNATURE_PREVIEW_SEEDS
    ),
    ROSE(
        "rose",
        R.string.theme_def_rose, R.string.theme_def_rose_hi,
        R.style.Theme_ScanWhirl_Signature, R.style.Theme_ScanWhirl_Signature_Night,
        SIGNATURE_PREVIEW_SEEDS
    ),
    ARCTIC(
        "arctic",
        R.string.theme_def_arctic, R.string.theme_def_arctic_hi,
        R.style.Theme_ScanWhirl_Signature, R.style.Theme_ScanWhirl_Signature_Night,
        SIGNATURE_PREVIEW_SEEDS
    ),
    AMOLED(
        "amoled",
        R.string.theme_def_amoled, R.string.theme_def_amoled_hi,
        R.style.Theme_ScanWhirl_Signature, R.style.Theme_ScanWhirl_Signature_Night,
        SIGNATURE_PREVIEW_SEEDS
    ),
    AUTO(
        "auto",
        R.string.theme_def_auto, R.string.theme_def_auto_hi,
        R.style.Theme_ScanWhirl_Signature, R.style.Theme_ScanWhirl_Signature_Night,
        SIGNATURE_PREVIEW_SEEDS, isDynamic = true
    );

    companion object {
        /** The stored def, or Signature when the pref is unset or names a removed def. */
        fun byId(id: String?): SwThemeDef = entries.firstOrNull { it.id == id } ?: SIGNATURE

        /** The def currently chosen on this device. */
        fun current(context: Context): SwThemeDef = byId(Prefs.themeId(context))
    }
}

/**
 * Signature's accent / background / surface (light palette). The preview seeds of
 * every def until its own palette exists (TODO on [SwThemeDef]).
 */
private val SIGNATURE_PREVIEW_SEEDS = listOf(
    R.color.signature_theme_light_tok_accent,
    R.color.signature_theme_light_tok_bg,
    R.color.signature_theme_light_tok_surface
)
