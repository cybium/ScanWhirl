package com.scanwhirl.app.ui.backup
import com.scanwhirl.app.util.ResetDialogShadowsRule
import com.scanwhirl.app.util.WorkIdle
import org.junit.Rule

import android.app.Activity
import android.app.Application
import android.app.Dialog
import android.content.Intent
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.store.backup.FullBackup
import com.scanwhirl.app.store.vault.VaultSession
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowToast
import java.io.File
import java.io.OutputStream

/**
 * UI-W8 (lane 8, recovery surfaces): Backup & restore must be honest about what it has
 * actually done, and must be usable without a system Back gesture.
 *
 *  - A visible, labelled Back control closes the screen (it has only the system gesture
 *    today, and the screen is FLAG_SECURE so nobody can discover a hidden gesture on a
 *    screenshot either).
 *  - "Backup ready" describes the encrypted file in ScanWhirl's cache. Only after the
 *    bytes really reached the chosen destination may the screen say "Saved to <name>".
 *  - Sharing hands the file to another app; ScanWhirl cannot see whether that app wrote
 *    it, so sharing never claims "last backup: today".
 *  - A failed write changes nothing and keeps the claim honest.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi")
class BackupHonestyTest {


    @get:Rule val resetDialogShadows = ResetDialogShadowsRule()
    private lateinit var app: Application
    private var controller: ActivityController<BackupActivity>? = null

    private val password = "correct horse battery"

    @Before
    fun setUp() {
        WorkIdle.install()
        VaultSession.close()
        app = ApplicationProvider.getApplicationContext()
        cleanFiles()
        app.getSharedPreferences("scanwhirl_prefs", 0).edit().clear().commit()
        BackupActivity.vaultOverride = null
        // androidx FileProvider caches its path roots per authority in a static map; under
        // Robolectric every test gets a fresh cacheDir, so a stale entry from an earlier test
        // makes getUriForFile fail with "Failed to find configured root". Reset it.
        val cache = androidx.core.content.FileProvider::class.java.getDeclaredField("sCache")
        cache.isAccessible = true
        (cache.get(null) as MutableMap<*, *>).clear()
    }

    @After
    fun tearDown() {
        controller?.close()
        controller = null
        BackupActivity.vaultOverride = null
        WorkIdle.reset()
        VaultSession.close()
        cleanFiles()
        app.getSharedPreferences("scanwhirl_prefs", 0).edit().clear().commit()
    }

    private fun cleanFiles() {
        listOf("documents", "vault2", "signatures", "stamps", "drafts").forEach {
            File(app.filesDir, it).deleteRecursively()
        }
        File(app.cacheDir, "fullbackup").deleteRecursively()
        File(app.cacheDir, "vault_open").deleteRecursively()
    }

    private fun idle() = WorkIdle.drain()

    /** Archive/copy work is queued on the worker: drain it, then read the sheet or toast. */
    private fun await(condition: () -> Boolean): Boolean = WorkIdle.await(condition)

    private fun launch(): BackupActivity {
        controller = Robolectric.buildActivity(BackupActivity::class.java).setup()
        idle()
        return controller!!.get()
    }

    private fun awaitSheet(title: String): Dialog {
        var found: Dialog? = null
        val ok = await {
            found = ShadowDialog.getShownDialogs().lastOrNull {
                it.isShowing && it.findViewById<TextView>(R.id.swSheetTitle)?.text?.toString() == title
            }
            found != null
        }
        assertTrue("the '$title' sheet should be showing", ok)
        return found!!
    }

    /** A ready archive, then the "Backup ready" sheet. */
    private fun createBackup(): Dialog {
        val activity = launch()
        activity.findViewById<TextView>(R.id.backupNow).performClick()
        awaitSheet(app.getString(R.string.backup_choose))
            .findViewById<TextView>(R.id.swSheetPrimary).performClick()
        val passwordSheet = awaitSheet(app.getString(R.string.backup_password_title))
        passwordSheet.findViewById<EditText>(R.id.backupPassword).setText(password)
        passwordSheet.findViewById<EditText>(R.id.backupPasswordConfirm).setText(password)
        passwordSheet.findViewById<TextView>(R.id.swSheetPrimary).performClick()
        return awaitSheet(app.getString(R.string.backup_ready))
    }

    private fun lastBackupPref(): Long =
        app.getSharedPreferences("scanwhirl_prefs", 0)
            .getLong(FullBackup.PREF_LAST_BACKUP, 0L)

    private fun awaitToast(): String? {
        var text: String? = null
        await {
            text = ShadowToast.getTextOfLatestToast()
            text != null
        }
        return text
    }

    @Test
    fun `backup and restore shows a visible Back control that closes it`() {
        val activity = launch()
        val back = findBack(activity)
        assertNotNull(
            "the screen needs a visible Back control; it has only the system gesture " +
                "(views: ${labels(activity)})",
            back
        )
        val minTarget = (48 * activity.resources.displayMetrics.density).toInt()
        assertTrue(
            "Back keeps a 48dp touch target (${back!!.height}px)",
            back.height >= minTarget
        )
        assertTrue("Back is visible", back.isShown)
        back.performClick()
        idle()
        assertTrue("Back closes Backup & restore", activity.isFinishing)
    }

    @Test
    fun `a saved backup names where it went, and only then records today`() {
        val ready = createBackup()
        val uri = Uri.parse("content://scanwhirl-test/chosen-backup.swbackup")
        val sink = java.io.ByteArrayOutputStream()
        // The destination starts empty; after the write the same provider serves the stored
        // bytes back for SafeDestination's hash check.
        shadowOf(app.contentResolver).registerInputStream(uri, object : java.io.InputStream() {
            private var index = 0
            override fun read(): Int {
                val bytes = sink.toByteArray()
                return if (index < bytes.size) bytes[index++].toInt() and 0xFF else -1
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                val bytes = sink.toByteArray()
                if (index >= bytes.size || len <= 0) return -1
                val count = minOf(len, bytes.size - index)
                System.arraycopy(bytes, index, b, off, count)
                index += count
                return count
            }
        })
        shadowOf(app.contentResolver).registerOutputStream(uri, sink)
        assertEquals("nothing is recorded before the save", 0L, lastBackupPref())

        ready.findViewById<TextView>(R.id.swSheetPrimary).performClick()
        idle()
        val activity = controller!!.get()
        val request = shadowOf(activity).nextStartedActivityForResult
        assertNotNull("Save to device opens the phone's save dialog", request)
        ShadowToast.reset()
        shadowOf(activity).receiveResult(
            request.intent,
            Activity.RESULT_OK,
            Intent().setData(uri)
        )

        val toast = awaitToast()
        assertNotNull("the save reports a result", toast)
        assertTrue(
            "the result names where the file went — got: [$toast]",
            toast!!.startsWith(app.getString(R.string.backup_saved_to, "").trim())
        )
        assertTrue(
            "the result names the destination or says it was unknown — got: [$toast]",
            toast.contains("chosen-backup.swbackup") ||
                toast.contains(app.getString(R.string.backup_saved_name_unknown))
        )
        assertTrue("the bytes reached the destination", sink.size() > 0)
        assertEquals(
            "the whole archive arrived",
            "SWFULLB1",
            String(sink.toByteArray().copyOfRange(0, 8), Charsets.UTF_8)
        )
        assertTrue("today is recorded only after the write", lastBackupPref() > 0L)
    }

    @Test
    fun `sharing never claims a backup was saved`() {
        val ready = createBackup()
        assertEquals("nothing is recorded before sharing", 0L, lastBackupPref())
        ready.findViewById<TextView>(R.id.swSheetSecondary).performClick()
        idle()
        assertEquals(
            "the share sheet may be cancelled, so sharing cannot record a saved backup",
            0L,
            lastBackupPref()
        )
    }

    @Test
    fun `a failed write keeps the screen honest`() {
        val ready = createBackup()
        val uri = Uri.parse("content://scanwhirl-test/full-disk.swbackup")
        shadowOf(app.contentResolver).registerInputStream(uri, java.io.ByteArrayInputStream(byteArrayOf()))
        shadowOf(app.contentResolver).registerOutputStream(uri, object : OutputStream() {
            override fun write(b: Int) = throw java.io.IOException("simulated full disk")
            override fun write(b: ByteArray, off: Int, len: Int): Unit =
                throw java.io.IOException("simulated full disk")
        })

        ready.findViewById<TextView>(R.id.swSheetPrimary).performClick()
        idle()
        val activity = controller!!.get()
        val request = shadowOf(activity).nextStartedActivityForResult
        assertNotNull("Save to device opens the phone's save dialog", request)
        ShadowToast.reset()
        shadowOf(activity).receiveResult(
            request.intent,
            Activity.RESULT_OK,
            Intent().setData(uri)
        )

        val toast = awaitToast()
        assertEquals(
            "a refused write is reported as a failure",
            app.getString(R.string.backup_failed),
            toast
        )
        assertEquals("no saved backup is recorded", 0L, lastBackupPref())
    }

    @Test
    fun `restoring a backup never claims a backup was made today`() {
        // An archive from another phone, written without going through this screen.
        doc("doc_old", "Old phone doc")
        val archive = File(app.cacheDir, "source-for-restore.swbackup")
        FullBackup(app).write(archive, password, FullBackup.Wrap.PASSWORD)
        cleanFiles()
        assertEquals("this phone has never saved a backup", 0L, lastBackupPref())

        val uri = Uri.parse("content://scanwhirl-test/restore.swbackup")
        shadowOf(app.contentResolver)
            .registerInputStream(uri, java.io.ByteArrayInputStream(archive.readBytes()))

        val activity = launch()
        activity.findViewById<TextView>(R.id.backupRestore).performClick()
        idle()
        val request = shadowOf(activity).nextStartedActivityForResult
        assertNotNull("Restore opens the file picker", request)
        shadowOf(activity).receiveResult(request.intent, Activity.RESULT_OK, Intent().setData(uri))

        val secretSheet = awaitSheet(app.getString(R.string.backup_restore))
        secretSheet.findViewById<EditText>(R.id.backupPassword).setText(password)
        secretSheet.findViewById<TextView>(R.id.swSheetPrimary).performClick()
        awaitSheet(app.getString(R.string.backup_restored))

        assertEquals(
            "a restore is not a backup: the freshness line must not say 'today'",
            0L,
            lastBackupPref()
        )
        archive.delete()
    }

    @Test
    fun `the backup screen stays protected from screenshots`() {
        val activity = launch()
        assertTrue(
            "FLAG_SECURE on Backup & restore must stay unchanged",
            com.scanwhirl.app.util.SecureView.isSecure(activity.window)
        )
    }

    // ------------------------------------------------------------------ helpers

    /** A fictional library document in the shape the app writes (no real user media). */
    private fun doc(id: String, name: String) {
        val dir = File(File(app.filesDir, "documents"), id).apply { mkdirs() }
        File(dir, "meta.txt").writeText("$name\n${System.currentTimeMillis()}\nOther\n")
        File(dir, "scan.pdf").writeBytes(byteArrayOf(37, 80, 68, 70))
        File(dir, "page_000.jpg").writeBytes(ByteArray(256) { it.toByte() })
    }

    private fun findBack(activity: Activity): View? {
        val expected = activity.getString(R.string.backup_back)
        val match = mutableListOf<View>()
        fun walk(v: View) {
            if (v.isClickable && (v.contentDescription?.toString() == expected ||
                    (v is TextView && v.text?.toString() == expected))
            ) {
                match += v
            }
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(activity.window!!.decorView)
        return match.firstOrNull()
    }

    private fun labels(activity: Activity): String {
        val out = mutableListOf<String>()
        fun walk(v: View) {
            if (v is TextView && v.text?.isNotBlank() == true) out += v.text.toString()
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(activity.window!!.decorView)
        return out.joinToString(" | ")
    }
}
