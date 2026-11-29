package com.scanwhirl.app.ui

import android.app.Application
import android.content.ContentUris
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ProviderInfo
import android.content.pm.ResolveInfo
import android.net.Uri
import android.os.Looper
import android.provider.MediaStore
import android.view.View
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.util.FakeMediaStore
import com.scanwhirl.app.util.Prefs
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowContentResolver
import org.robolectric.shadows.ShadowToast
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * H1 / H2 (BUGS_HUNT, found on the phone with 1.2.2): after "Save to Documents" the snackbar's
 * Open did nothing (no ACTION_VIEW reached the log, no app was ever asked) and its Undo left the
 * exported file on the device. Both actions re-ran the save instead ("Already saved, unchanged"),
 * which is what a tap that lands on the Save button underneath the bar does.
 *
 * These tests pin the two promises of the confirmation:
 *  - Open hands the exported file's own content URI to a viewer, with read permission, or says
 *    that no app on this phone can open it;
 *  - Undo deletes exactly the copy this save created and says "Removed from Documents".
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class ExportActionsFixResultTest {

    private lateinit var app: Application
    private lateinit var repo: ScanRepository
    private lateinit var media: FakeMediaStore

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        repo = ScanRepository(app)
        media = FakeMediaStore().also { provider ->
            provider.attachInfo(
                app,
                ProviderInfo().apply { authority = "media"; exported = true }
            )
            ShadowContentResolver.registerProviderInternal("media", provider)
        }
    }

    @After
    fun tearDown() {
        Prefs.setAutoCopyToDocuments(app, false)
        media.close()
    }

    @Test
    fun `open hands the exported file to a viewer`() {
        launchViewerAndSave("Open me") { activity, rowUri ->
            registerViewer(rowUri)
            drainStarted(activity)
            activity.findViewById<View>(R.id.snackOpen).performClick()
            idle()

            val started = shadowOf(activity).peekNextStartedActivity()
            assertNotNull("H1: Open must start a viewer, it started nothing", started)
            assertEquals("H1: Open must be an ACTION_VIEW", Intent.ACTION_VIEW, started!!.action)
            assertEquals("H1: the viewer must get the exported file", rowUri, started.data)
            assertEquals(
                "H1: the viewer needs read permission on the file",
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
                started.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
            assertEquals("H1: Open must not run the save again", 1, media.totalWrites())
        }
    }

    /**
     * fixopen (judge C1 #15): Open must not ask the package manager first. Since Android 11
     * (API 30) package visibility filtering hides installed viewers (this app declares no
     * `<queries>`), so an empty query meant "no app can open this" while a viewer existed.
     * With no viewer, Open still hands the ACTION_VIEW to the platform; the "no app" toast now
     * comes from the platform refusing it, pinned in SavedSnackbarFixOpenTest.
     */
    @Test
    fun `open asks the platform even when no viewer resolves`() {
        launchViewerAndSave("Nothing opens this") { activity, rowUri ->
            drainStarted(activity)
            activity.findViewById<View>(R.id.snackOpen).performClick()
            idle()

            val started = shadowOf(activity).peekNextStartedActivity()
            assertNotNull(
                "fixopen: Open must hand the file to the platform instead of stopping at a " +
                    "package-visibility-filtered query",
                started
            )
            assertEquals("fixopen: Open must be an ACTION_VIEW", Intent.ACTION_VIEW, started!!.action)
            assertEquals(
                "fixopen: the platform must be asked for the exported file itself",
                rowUri,
                started.data
            )
            assertEquals("fixopen: no precheck may hide the real request", 1, media.totalWrites())
        }
    }

    @Test
    fun `undo deletes exactly the exported file and says so`() {
        // Another file the user put in Documents themselves: Undo must never touch it.
        val other = media.addRow(
            "Earlier.pdf", "earlier".toByteArray(), owner = null,
            relPath = android.os.Environment.DIRECTORY_DOCUMENTS
        )
        launchViewerAndSave("Undo me") { activity, rowUri ->
            assertEquals("both files must exist before Undo", 2, media.rows.size)
            activity.findViewById<View>(R.id.snackUndo).performClick()
            idle()

            val gone = pollUntil { media.rows[rowUri.lastPathSegment!!.toLong()] == null }
            assertTrue("H2: Undo must delete the exported row ($rowUri)", gone)
            assertNotNull("H2: Undo must not touch any other file", media.rows[other.id])
            val confirmed = pollUntil {
                ShadowToast.getTextOfLatestToast().orEmpty().contains("Removed from Documents")
            }
            assertTrue(
                "H2: Undo must confirm the removal, got '${ShadowToast.getTextOfLatestToast()}'",
                confirmed
            )
        }
    }

    /**
     * The bar is drawn at the very bottom of an edge-to-edge screen, where the app's own bottom
     * buttons and the system's gesture area are. Its actions must therefore keep clear of the
     * system navigation inset, and the hidden stock row must not add 48 dp of dead space that
     * pushes the actions into the corner (H1/H2 on the phone).
     */
    @Test
    fun `the snackbar actions keep clear of the navigation bar`() {
        launchViewerAndSave("Inset me") { activity, _ ->
            val row = activity.findViewById<View>(R.id.snackOpen).parent as View
            val stock = activity.findViewById<View>(com.google.android.material.R.id.snackbar_text)
                ?.parent as? View
            if (stock != null && stock !== row.parent) {
                assertEquals(
                    "H1/H2: the empty stock row must not take space above the actions",
                    View.GONE,
                    stock.visibility
                )
            }
            ViewCompat.dispatchApplyWindowInsets(
                row.parent as View,
                WindowInsetsCompat.Builder()
                    .setInsets(WindowInsetsCompat.Type.systemBars(), androidx.core.graphics.Insets.of(0, 0, 0, 96))
                    .build()
            )
            idle()
            assertTrue(
                "H1/H2: the actions must stay above the 96 px navigation inset, padding=${row.paddingBottom}",
                row.paddingBottom >= 96
            )
        }
    }

    /**
     * The screen the phone report started from (screen map 013/014): the Compress/Protect result's
     * own "Save to Documents" bar. Undo must remove that export, and Open must hand it to a
     * viewer instead of running the save again.
     */
    @Test
    fun `the export result screen undoes and opens the file it saved`() {
        val out = File(app.cacheDir, "rush_${System.nanoTime()}.pdf").apply {
            writeBytes("%PDF-1.4\n% fixresult\n".toByteArray())
        }
        val intent = ExportResultActivity.intent(
            app,
            outputPath = out.path,
            previewPath = null,
            mime = "application/pdf",
            displayName = "Compressed",
            beforeBytes = 0L,
            afterBytes = out.length(),
            width = 0,
            height = 0,
            title = null,
            warning = null
        )
        ActivityScenario.launch<ExportResultActivity>(intent).use { scenario ->
            scenario.onActivity { activity -> activity.findViewById<View>(R.id.btnSaveResult).performClick() }
            assertTrue("the result screen must save one row", pollUntil { media.scanwhirlPdfs().size == 1 })
            val firstRow = media.scanwhirlPdfs().single()

            var undo: View? = null
            assertTrue(
                "the save confirmation must appear on the result screen",
                pollUntil {
                    scenario.onActivity { activity -> undo = activity.findViewById(R.id.snackUndo) }
                    undo != null
                }
            )
            scenario.onActivity { activity -> undo!!.performClick() }
            assertTrue("H2: Undo must delete the export", pollUntil { media.rows[firstRow.id] == null })
            assertTrue("the save itself is reported", out.isFile)

            // Saving again creates a fresh row; its Open must reach a viewer, not the save.
            scenario.onActivity { activity -> activity.findViewById<View>(R.id.btnSaveResult).performClick() }
            assertTrue("the second save must create a row", pollUntil { media.scanwhirlPdfs().size == 1 })
            val secondRow = media.scanwhirlPdfs().single()
            val secondUri = ContentUris.withAppendedId(MediaStore.Files.getContentUri("external"), secondRow.id)
            registerViewer(secondUri)
            var open: View? = null
            assertTrue(
                "the second confirmation must appear",
                pollUntil {
                    scenario.onActivity { activity -> open = activity.findViewById(R.id.snackOpen) }
                    open != null
                }
            )
            scenario.onActivity { activity ->
                drainStarted(activity)
                open!!.performClick()
                idle()
                val started = shadowOf(activity).peekNextStartedActivity()
                assertNotNull("H1: Open must start a viewer", started)
                assertEquals(Intent.ACTION_VIEW, started!!.action)
                assertEquals(secondUri, started.data)
            }
            assertEquals("H1: Open must not save again", 1, media.scanwhirlPdfs().size)
            assertEquals(
                "H1: Open must not write the file again",
                1,
                media.rows[secondRow.id]?.writes
            )
        }
    }

    // ---- helpers ---------------------------------------------------------

    /**
     * Opens a document, saves it to Documents/ScanWhirl through the viewer's Save PDF action and hands the
     * save confirmation's exported row URI to [check].
     */
    private fun launchViewerAndSave(name: String, check: (android.app.Activity, Uri) -> Unit) {
        val id = seedDoc(name)
        val loadedName = repo.getDocument(id)?.name ?: name
        ActivityScenario.launch<DocumentViewerActivity>(DocumentViewerActivity.intent(app, id)).use { scenario ->
            // `savePdfToDocuments()` starts with `document ?: return`, and `document` is set by the
            // off-main load: a click before it lands saves nothing at all and this helper's 8 s row
            // poll then fails (the flake W5b saw). The name is painted right after `document` is
            // set, so it is the screen's loaded signal.
            assertTrue(
                "the reader loads the document before Save",
                pollUntil { documentLoaded(scenario, loadedName) }
            )
            scenario.onActivity { activity -> activity.findViewById<android.view.View>(R.id.btnSavePdf).performClick() }
            assertTrue(
                "the save must create exactly one Documents/ScanWhirl row",
                pollUntil { media.scanwhirlPdfs().size == 1 }
            )
            val row = media.scanwhirlPdfs().single()
            val rowUri = ContentUris.withAppendedId(MediaStore.Files.getContentUri("external"), row.id)
            var open: View? = null
            assertTrue(
                "the save confirmation must appear",
                pollUntil {
                    scenario.onActivity { activity -> open = activity.findViewById(R.id.snackOpen) }
                    open != null
                }
            )
            scenario.onActivity { activity -> check(activity, rowUri) }
        }
    }

    /** Pretends a PDF viewer is installed for exactly [uri]. */
    private fun registerViewer(uri: Uri) {
        val view = Intent(Intent.ACTION_VIEW).apply { setDataAndType(uri, "application/pdf") }
        shadowOf(app.packageManager).addResolveInfoForIntent(
            view,
            ResolveInfo().apply {
                activityInfo = ActivityInfo().apply {
                    packageName = "com.example.viewer"
                    name = "com.example.viewer.PdfViewer"
                }
            }
        )
    }

    private fun drainStarted(activity: android.app.Activity) {
        val shadow = shadowOf(activity)
        while (shadow.peekNextStartedActivity() != null) shadow.getNextStartedActivity()
    }

    /** The screen has really loaded the document (the name is painted after `document` is set). */
    private fun documentLoaded(scenario: ActivityScenario<DocumentViewerActivity>, name: String): Boolean {
        var loaded = false
        scenario.onActivity {
            loaded = it.findViewById<TextView>(R.id.docName)?.text?.toString() == name
        }
        return loaded
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun contentUri(bytes: ByteArray): Uri {
        val uri = Uri.parse("content://test/fixresult_${System.nanoTime()}.jpg")
        shadowOf(app.contentResolver).registerInputStream(uri, bytes.inputStream())
        return uri
    }

    private fun seedDoc(name: String, pages: Int = 1): String = runBlocking {
        val uris = (0 until pages).map { contentUri(jpegBytes()) }
        repo.saveScan(uris, null, name).id
    }

    private fun jpegBytes(): ByteArray {
        val bmp = android.graphics.Bitmap.createBitmap(
            310, 444, android.graphics.Bitmap.Config.ARGB_8888
        )
        android.graphics.Canvas(bmp).drawColor(android.graphics.Color.WHITE)
        val out = ByteArrayOutputStream()
        bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, out)
        bmp.recycle()
        return out.toByteArray()
    }

    private fun pollUntil(timeoutMs: Long = 8000, condition: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            idle()
            if (condition()) return true
            Thread.sleep(50)
        }
        idle()
        return condition()
    }
}
