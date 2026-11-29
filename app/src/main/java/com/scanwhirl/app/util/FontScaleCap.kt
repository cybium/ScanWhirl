package com.scanwhirl.app.util

/**
 * Release 1.3.1 fallback: one app-wide ceiling for the *effective* font scale.
 *
 * The 200 % system setting exposes a family of layout defects that could not be fixed in
 * time for this release. When this branch is merged, no ScanWhirl window may render above
 * 130 %: the phone scale (or the phone scale multiplied by the in-app Largest choice) is
 * clamped here and never allowed to grow past this value. Screens that read
 * `configuration.fontScale` therefore keep working with their existing 1.3 breakpoints,
 * and every >= 1.5/1.6/1.8 branch stays dormant until the cap is raised again.
 *
 * Only `fontScale` changes. Density, screen size, locale and every other configuration
 * field are untouched, so this does not reflow the app at 100-130 % or impersonate a
 * different device.
 *
 * Reverting the fallback is a one-line change: raise [MAX_FONT_SCALE] back to 2.0f (or
 * remove the call in [TextSizePrefs.effectiveFontScale]) once the 200 % screens pass.
 */
object FontScaleCap {

    /** The highest font scale any ScanWhirl screen may render at in 1.3.1. */
    const val MAX_FONT_SCALE = 1.3f

    /** Keeps [scale] at or below the release cap. Values below the cap pass through. */
    fun apply(scale: Float): Float =
        if (scale.isFinite() && scale > MAX_FONT_SCALE) MAX_FONT_SCALE else scale
}
