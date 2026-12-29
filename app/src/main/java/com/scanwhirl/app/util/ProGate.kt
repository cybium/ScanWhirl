package com.scanwhirl.app.util

import android.content.Context

/** Compatibility for legacy UI callers during the free edition migration. */
@Suppress("UNUSED_PARAMETER")
object ProGate {
    fun isPro(context: Context): Boolean = true
    internal fun isPro(context: Context, testBuild: Boolean): Boolean = true
    fun resolveProState(testBuild: Boolean, override: Int, purchased: Boolean): Boolean = true
}
