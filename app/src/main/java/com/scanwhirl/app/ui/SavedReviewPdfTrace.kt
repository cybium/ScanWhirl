package com.scanwhirl.app.ui

import android.util.Log
import com.scanwhirl.app.BuildConfig
import java.util.Locale

/** Temporary QA-only markers. Never logs document identity, paths, values or exceptions. */
internal object SavedReviewPdfTrace {
    private const val TAG = "SwSavedReviewPdf"
    val enabled = BuildConfig.DEBUG && BuildConfig.TEST_BUILD &&
        BuildConfig.APPLICATION_ID == "com.scanwhirl.app.test"

    enum class Event {
        WINDOW_DOWN, WINDOW_UP, WINDOW_CANCEL, TOUCH_DOWN, TOUCH_UP, TOUCH_CANCEL,
        CLICK, CLICK_NO_PROOF, CLICK_BUSY, CLICK_INACTIVE, CLICK_DISPLAY_CHANGED, CLICK_CHECKING,
        CLICK_MISSING, CLICK_INELIGIBLE, CLICK_FILE_UNAVAILABLE, CLICK_PROTECTED,
        CLICK_AUTH_STALE, CLICK_AUTH_REFUSED, CLICK_READ_FAILED, CLICK_AUTH_READY,
        CLICK_HOST_CHANGED, CLICK_INACTIVE_AFTER_CHECK, CLICK_DISPLAY_CHANGED_AFTER_CHECK,
        CLICK_NOT_RESUMED, CLICK_CHECK_REFUSED, CLICK_REVISION_MOVED, LAUNCH,
        READER_ENTRY, READER_INITIAL_REFUSED, READER_INITIAL_READY,
        READER_FINAL_REFUSED, READER_DESCRIPTOR_OPEN, READER_RENDERER_OPEN, READER_OPEN_REFUSED, READER_OPEN_FAILED
    }

    fun emit(event: Event) {
        if (enabled) Log.i(TAG, event.name.lowercase(Locale.ROOT))
    }
}
