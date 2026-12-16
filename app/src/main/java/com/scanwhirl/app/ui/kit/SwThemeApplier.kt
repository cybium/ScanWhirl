package com.scanwhirl.app.ui.kit

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.view.ContextThemeWrapper
import androidx.annotation.StyleRes
import com.google.android.material.color.DynamicColors

/**
 * Muse-P1: applies the persisted [SwThemeDef] to an activity before content inflation
 * (PHASE1 §3 step 5, R3 §4b/§5).
 *
 * Called once from the shared base activity's `onCreate` (BaseActivity), which every
 * app screen extends - so the whole app follows the stored choice without touching
 * individual screens. Dialogs/sheets/popups that build their own context can use
 * [themed] to inherit the same overlay.
 *
 * Dynamic colour (Auto) is applied ONLY here, per activity, and only when the device
 * can do it: API 31+ and `DynamicColors.isDynamicColorAvailable()`. There is
 * deliberately no `DynamicColors.applyToActivitiesIfAvailable` anywhere - a global
 * apply would repaint every curated theme through the M3 attrs (R3 §5, risk 4).
 */
object SwThemeApplier {

    /** True when the current configuration is night mode (the brightness axis). */
    internal fun isNight(context: Context): Boolean =
        (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

    /**
     * The def in effect for this context: the stored one, or Signature when it is
     * unset/unknown or a Pro-only palette (Gold Leaf) the user does not own.
     */
    internal fun currentDef(context: Context): SwThemeDef = SwThemeDef.current(context)

    /** The def's light or night style member - the one brightness switch. */
    @StyleRes
    internal fun styleFor(def: SwThemeDef, night: Boolean): Int =
        if (night) def.nightStyleRes else def.lightStyleRes

    /**
     * True when Auto should also get the dynamic overlay: API 31+ AND Material's
     * availability gate. Below 31 (or when wallpaper extraction is unsupported) Auto
     * keeps the Signature base style, like every curated def.
     */
    internal fun dynamicApplies(def: SwThemeDef): Boolean =
        def.isDynamic && Build.VERSION.SDK_INT >= 31 && DynamicColors.isDynamicColorAvailable()

    /**
     * Applies the stored theme to [activity]. Must run in `onCreate` before
     * `super.onCreate` / `setContentView` so every inflated view resolves it.
     */
    fun apply(activity: Activity) {
        val def = currentDef(activity)
        activity.setTheme(styleFor(def, isNight(activity)))
        if (dynamicApplies(def)) {
            DynamicColors.applyToActivityIfAvailable(activity)
        }
    }

    /**
     * A context wrapper for windows that are not the activity itself (dialogs, sheets,
     * popups, adapters): same def, same light/night member, so the window reads the same
     * `swTok*` attrs as the screen beneath it.
     */
    fun themed(context: Context): ContextThemeWrapper = themed(context, currentDef(context))

    /**
     * The same wrapper for an explicit [def] - used by the theme gallery to inflate
     * each preview card under ITS OWN overlay, never the currently selected one.
     * The brightness member still follows the device (light/night of [context]).
     */
    fun themed(context: Context, def: SwThemeDef): ContextThemeWrapper =
        ContextThemeWrapper(context, styleFor(def, isNight(context)))
}
