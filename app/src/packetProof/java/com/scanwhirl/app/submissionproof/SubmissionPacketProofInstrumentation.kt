package com.scanwhirl.app.submissionproof

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import com.scanwhirl.app.BuildConfig

/**
 * Optional same-app entry for authorized synthetic native review. Declared only in the
 * double-opt-in debug manifest, leaves no exported Activity
 * and never emits PDF bytes or filenames in instrumentation output.
 */
class SubmissionPacketProofInstrumentation : Instrumentation() {
    private var cameraTrial = false

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        // Omitted by the published synthetic probe. Explicitly select camera only in a private run.
        cameraTrial = arguments?.getString("camera_trial") == "true"
        start()
    }

    override fun onStart() {
        super.onStart()
        if (!BuildConfig.TEST_BUILD) {
            finish(Activity.RESULT_CANCELED, Bundle())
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
}
