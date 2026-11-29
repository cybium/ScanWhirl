package com.scanwhirl.app.ui

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import com.scanwhirl.app.R
import com.scanwhirl.app.store.DocFixtures
import com.scanwhirl.app.store.ScanRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
import org.robolectric.shadows.ShadowToast

/**
 * SHAREGATE: the OCR text/clipboard/TXT routes re-authorize the document at the tap, not at
 * screen load. A document that is protected while the editor is open must refuse with the
 * visible locked message and must not put its text on the clipboard or in a file.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class OcrExportGateTest {

    private lateinit var app: Application
    private lateinit var repo: ScanRepository

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        repo = ScanRepository(app)
        val clipboard = app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("sentinel", "unchanged"))
    }

    private fun openEditor(): Pair<ActivityController<OcrEditorActivity>, String> {
        val id = DocFixtures.saved(repo, app, pages = 1, name = "Export gate")
        DocFixtures.withOcr(repo, id)
        val intent = Intent(app, OcrEditorActivity::class.java)
            .putExtra(OcrEditorActivity.EXTRA_DOC_ID, id)
        val controller = Robolectric.buildActivity(OcrEditorActivity::class.java, intent).setup()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        return controller to id
    }

    /** A real protect: an encrypted PDF plus its lock record, so the gate sees LOCKED, not a repair. */
    private fun lock(id: String) {
        runBlocking { repo.protectPdf(id, "1234") }
    }

    private fun clipboardText(): String? {
        val clipboard = app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = clipboard.primaryClip ?: return null
        return clip.getItemAt(0).coerceToText(app).toString()
    }

    @Test
    fun `copy is refused with a visible message once the document is locked`() {
        val (controller, id) = openEditor()
        try {
            val activity = controller.get()
            lock(id)
            ShadowToast.reset()

            activity.findViewById<android.view.View>(R.id.btnCopy).performClick()
            shadowOf(android.os.Looper.getMainLooper()).idle()

            assertEquals(
                "the locked refusal is shown",
                app.getString(R.string.sharegate_refused_locked),
                ShadowToast.getTextOfLatestToast()
            )
            assertEquals(
                "nothing replaces the existing clipboard",
                "unchanged",
                clipboardText()
            )
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun `save all as txt is refused before the picker once the document is locked`() {
        val (controller, id) = openEditor()
        try {
            val activity = controller.get()
            lock(id)
            ShadowToast.reset()

            activity.saveAllAsTxtForTest()
            shadowOf(android.os.Looper.getMainLooper()).idle()

            assertEquals(
                "the locked refusal is shown",
                app.getString(R.string.sharegate_refused_locked),
                ShadowToast.getTextOfLatestToast()
            )
            assertNull(
                "no text picker opens for a refused document",
                shadowOf(activity).nextStartedActivity
            )
            assertTrue(
                "the document's text is still there for when it is unlocked",
                repo.ocrDoc(id).isNotEmpty()
            )
        } finally {
            controller.destroy()
        }
    }
}
