package com.scanwhirl.app.store

import android.content.Context

/**
 * W7b-3: the one read for the digital write flags.
 *
 * The flags gate WRITES only (never recognition, reading or export): a build with the
 * flags off still lists, opens and shares an already committed digital document. Both
 * flags default off in this slice because DigitalStorageTest pins that safety rule; the
 * release build flips them after the W7b-8 gate (DIGITAL_PDF_INTEGRATION §5/§7).
 *
 * Tests that exercise the import path set [forceWritesForTests] instead of writing a
 * shared preference, so a stray preference can never enable real writes in a test run.
 */
object DigitalCapabilities {
    internal const val PREFS = "digital_capabilities"
    internal const val READ = "digital_store_read"
    internal const val IMPORT = "digital_import"

    @Volatile
    internal var forceWritesForTests: Boolean? = null

    /** True when a new digital document may be written. */
    fun writesEnabled(context: Context): Boolean = forceWritesForTests ?: run {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.getBoolean(READ, false) && prefs.getBoolean(IMPORT, false)
    }

    /** UI read: may this build keep PDF text on import? Same gate as [writesEnabled]. */
    fun importEnabled(context: Context): Boolean = writesEnabled(context)

    /**
     * Atlas evidence only: a -PtestBuild APK on a device shows the import plan even for a
     * small fixture, so the journey plugin can capture the real consent sheet. Unit tests
     * (Robolectric) and release builds never take this path.
     */
    fun importDecisionForced(context: Context): Boolean =
        com.scanwhirl.app.BuildConfig.TEST_BUILD &&
            android.os.Build.FINGERPRINT != "robolectric" &&
            writesEnabled(context)

    internal fun resetForTests() {
        forceWritesForTests = null
    }
}
