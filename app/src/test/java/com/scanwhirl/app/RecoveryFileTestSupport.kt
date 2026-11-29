package com.scanwhirl.app

import android.app.Activity
import android.app.Dialog
import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.view.View
import com.scanwhirl.app.util.WorkIdle
import org.junit.Assert.assertTrue
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import java.io.ByteArrayOutputStream

/**
 * Drive the real SAF result before confirming, with a disposable in-memory destination.
 *
 * [settle] must finish the screen's queued save work before the proof is read. The default
 * drains the Vault's test dispatcher ([WorkIdle]); a test that deliberately runs the write
 * on a real pool thread passes its own wait.
 */
internal fun saveRecoveryFileForTest(
    activity: Activity,
    recovery: Dialog,
    settle: () -> Unit = WorkIdle::drain,
) {
    val provider = Robolectric.setupContentProvider(FixCopyTest.RecordingDocumentsProvider::class.java,
        "com.scanwhirl.app.test")
    val uri = Uri.parse("content://com.scanwhirl.app.test/recovery-confirm.txt")
    val output = ByteArrayOutputStream()
    shadowOf(activity.contentResolver).registerOutputStream(uri, output)
    // W7b-7: the screen reads the chosen file back before enabling Finish; the fake provider
    // must therefore serve exactly the bytes it accepted.
    shadowOf(activity.contentResolver).registerInputStream(uri, object : java.io.InputStream() {
        private var index = 0
        override fun read(): Int {
            val bytes = output.toByteArray()
            return if (index < bytes.size) bytes[index++].toInt() and 0xFF else -1
        }
    })
    val main = shadowOf(Looper.getMainLooper())
    recovery.findViewById<View>(R.id.vaultRecoveryCopy).performClick()
    main.idle()
    val started = requireNotNull(shadowOf(activity).nextStartedActivityForResult)
    assertTrue("the recovery Save opens the system create-document picker",
        started.intent.action == Intent.ACTION_CREATE_DOCUMENT)
    // startActivityForResult records the same intent in the plain started-activities queue too;
    // consume it so later assertions about what the app starts never read this picker intent.
    val plain = shadowOf(activity).nextStartedActivity
    assertTrue("the consumed plain entry is this same picker intent",
        plain != null && plain.action == Intent.ACTION_CREATE_DOCUMENT)
    shadowOf(activity).callOnActivityResult(started.requestCode, Activity.RESULT_OK, Intent().setData(uri))
    val primary = recovery.findViewById<View>(R.id.swSheetPrimary)
    settle()
    assertTrue("a completed recovery file enables confirmation", primary.isEnabled)
    assertTrue("recovery file has bytes", output.size() > 0)
}
