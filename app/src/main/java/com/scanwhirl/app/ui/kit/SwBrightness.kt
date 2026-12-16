package com.scanwhirl.app.ui.kit

import android.content.Context
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatDelegate
import com.scanwhirl.app.R
import com.scanwhirl.app.util.Prefs

/**
 * Muse-P1 B2: the one brightness axis (System / Light / Dark), shared by the
 * Settings chooser and the theme gallery's segmented row.
 *
 * The def picks the palette ([SwThemeDef]); this picks which member of it a
 * screen resolves ([SwThemeApplier]). The behaviour is the one Settings has
 * always had: persist [Prefs.THEME_SYSTEM] / [Prefs.THEME_LIGHT] /
 * [Prefs.THEME_DARK], then hand the value to [AppCompatDelegate], which
 * recreates live activities when the uiMode actually changes.
 */
object SwBrightness {

    /** The one canonical order: System / Light / Dark (matches the old sheet). */
    val values: List<String> = listOf(Prefs.THEME_SYSTEM, Prefs.THEME_LIGHT, Prefs.THEME_DARK)

    fun current(context: Context): String = Prefs.themeMode(context)

    /** Index of the stored value in [values] (0 when unset or unknown). */
    fun checked(context: Context): Int = values.indexOf(current(context)).coerceAtLeast(0)

    @StringRes
    fun labelRes(value: String): Int = when (value) {
        Prefs.THEME_LIGHT -> R.string.theme_light
        Prefs.THEME_SYSTEM -> R.string.theme_system
        else -> R.string.theme_dark
    }

    /** Persist the choice and let AppCompat apply it (recreate happens there, not here). */
    fun apply(context: Context, value: String) {
        Prefs.setThemeMode(context, value)
        AppCompatDelegate.setDefaultNightMode(Prefs.nightMode(value))
    }
}
