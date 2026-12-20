package com.scanwhirl.app.submissionproof

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.view.WindowManager
import com.scanwhirl.app.BuildConfig
import com.scanwhirl.app.R

/**
 * Optional same-app entry for authorized synthetic native review. Declared only in the
 * double-opt-in debug manifest, leaves no exported Activity
 * and never emits PDF bytes or filenames in instrumentation output.
 */
class SubmissionPacketProofInstrumentation : Instrumentation() {
    private var cameraTrial = false
    private var volatileNativeProbe = false
    private var volatileSizeProbe = false

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        // Omitted by the published synthetic probe. Explicitly select camera only in a private run.
        cameraTrial = arguments?.getString("camera_trial") == "true"
        volatileNativeProbe = arguments?.getString("volatile_native_probe") == "true"
        volatileSizeProbe = arguments?.getString("volatile_size_probe") == "true"
        start()
    }

    override fun onStart() {
        super.onStart()
        if (!BuildConfig.TEST_BUILD) {
            finish(Activity.RESULT_CANCELED, Bundle())
            return
        }
        if (volatileSizeProbe) {
            if (cameraTrial || volatileNativeProbe || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
                finish(Activity.RESULT_CANCELED, Bundle().apply { putString("state", "select one supported debug mode") })
            } else {
                runVolatileSizeProbe()
            }
            return
        }
        if (volatileNativeProbe) {
            if (cameraTrial) {
                finish(Activity.RESULT_CANCELED, Bundle().apply { putString("state", "select one debug mode") })
            } else {
                runVolatileNativeProbe()
            }
            return
        }
        val result = Bundle()
        val activity = try {
            startActivitySync(Intent(targetContext, SubmissionPacketProofActivity::class.java)
                .putExtra(SubmissionPacketProofActivity.EXTRA_CAMERA_TRIAL, cameraTrial)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as SubmissionPacketProofActivity
        } catch (_: Exception) {
            result.putString("state", "private proof could not open")
            finish(Activity.RESULT_CANCELED, result)
            return
        }
        val deadline = SystemClock.elapsedRealtime() + 10 * 60_000L
        var closed = false
        var instanceChanged = false
        while (!closed && !instanceChanged && SystemClock.elapsedRealtime() < deadline) {
            runOnMainSync {
                closed = activity.isFinishing
                instanceChanged = !closed && activity.isDestroyed
            }
            if (!closed && !instanceChanged) SystemClock.sleep(400)
        }
        if (!closed && !instanceChanged) runOnMainSync { activity.finish() }
        waitForIdleSync()
        val cleaned = activity.awaitWorkspaceRemoval()
        result.putString("state", when {
            instanceChanged -> "proof instance changed; current session cleanup not verified"
            !cleaned -> "private workspace cleanup not confirmed"
            closed -> "private proof closed and workspace removed"
            else -> "private proof timed out and workspace removed"
        })
        finish(if (closed && cleaned && !instanceChanged) Activity.RESULT_OK
            else Activity.RESULT_CANCELED, result)
    }

    @androidx.annotation.RequiresApi(30)
    private fun runVolatileSizeProbe() {
        val result = Bundle()
        var stage = "protected fixture start"
        try {
            val screen = startActivitySync(Intent(targetContext, SubmissionPacketProofActivity::class.java)
                .putExtra(SubmissionPacketProofActivity.EXTRA_CAMERA_TRIAL, true)
                .putExtra(SubmissionPacketProofActivity.EXTRA_SIZE_FLOW_FIXTURE, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as SubmissionPacketProofActivity
            val probe = VolatileFolioSizeUiProbe(this, screen)
            try { probe.run() }
            catch (e: Exception) { stage = probe.stage; throw e }
            finally {
                runOnMainSync { screen.finish() }
                waitForIdleSync()
                check(screen.awaitWorkspaceRemoval())
            }
            result.putString("state", "volatile Folio size flow passed")
            result.putBoolean("first_limit_accessible", true)
            result.putBoolean("cancel_preserved_draft", true)
            result.putBoolean("fractional_byte_rejected", true)
            result.putInt("entered_limit_bytes", 2_000_000)
            finish(Activity.RESULT_OK, result)
        } catch (e: Exception) {
            result.putString("state", "volatile Folio size flow failed")
            result.putString("stage", stage)
            result.putString("failure_class", e.javaClass.simpleName)
            finish(Activity.RESULT_CANCELED, result)
        }
    }

    private fun runVolatileNativeProbe() {
        val probe = VolatileFolioNativeProbe(targetContext.applicationContext)
        val result = Bundle()
        var currentCheck = "volatile worker"
        try {
            val verified = probe.run()
            currentCheck = "secure empty camera window"
            val activity = startActivitySync(Intent(targetContext, SubmissionPacketProofActivity::class.java)
                .putExtra(SubmissionPacketProofActivity.EXTRA_CAMERA_TRIAL, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as SubmissionPacketProofActivity
            try {
                val deadline = SystemClock.elapsedRealtime() + 8_000L
                var ready = false
                while (!ready && SystemClock.elapsedRealtime() < deadline) {
                    runOnMainSync {
                        check(!activity.isFinishing &&
                            activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
                        val entry = activity.findViewById<View>(R.id.packetFolioCameraCapture)
                        val target = (48f * activity.resources.displayMetrics.density + 0.5f).toInt()
                        val visible = Rect()
                        ready = entry != null && entry.isShown && entry.isEnabled &&
                            entry.width >= target && entry.height >= target &&
                            entry.getGlobalVisibleRect(visible) &&
                            visible.width() == entry.width && visible.height() == entry.height
                    }
                    if (!ready) SystemClock.sleep(100L)
                }
                check(ready)
            } finally {
                runOnMainSync { activity.finish() }
                waitForIdleSync()
                check(activity.awaitWorkspaceRemoval())
            }
            result.putString("state", "volatile Folio native synthetic checks passed")
            result.putInt("real_output_renderings", verified.realOutputPagesChecked)
            result.putLong("anonymous_links", verified.openAnonymousLinks)
            result.putLong("actual_pdf_bytes", verified.outputBytes)
            result.putBoolean("secure_window", true)
            result.putBoolean("camera_entry_ready", true)
            finish(Activity.RESULT_OK, result)
        } catch (e: Exception) {
            result.putString("state", "volatile Folio native synthetic checks failed")
            result.putString("stage", if (currentCheck == "volatile worker") probe.stage else currentCheck)
            result.putString("failure_class", e.javaClass.simpleName)
            finish(Activity.RESULT_CANCELED, result)
        }
    }
}
