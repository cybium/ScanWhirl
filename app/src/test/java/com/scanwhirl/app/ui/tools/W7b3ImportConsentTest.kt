package com.scanwhirl.app.ui.tools

import android.app.Activity
import android.os.Looper
import android.view.View
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import com.scanwhirl.app.R
import com.scanwhirl.app.store.DigitalCapabilities
import com.scanwhirl.app.store.DigitalEngineProvider
import com.scanwhirl.app.store.DigitalOffer
import com.scanwhirl.app.store.DigitalRefusal
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.ui.ImportRasterNotice
import com.scanwhirl.app.ui.shell.ShellActivity
import com.scanwhirl.app.util.PdfImportBudget
import com.scanwhirl.app.util.ResetDialogShadowsRule
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDAcroForm
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException

/**
 * W7b-3: the D1 notice belongs to the raster path only.
 *
 * With digital import enabled, both doors state "Keep PDF text where possible" before the
 * picker and the blanket warning appears only when the engine has refused the PDF. The
 * image copy then needs one explicit tap; closing the sheet writes nothing.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class W7b3ImportConsentTest {

    @get:Rule
    val resetDialogShadows = ResetDialogShadowsRule()

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    @Before
    fun setUp() {
        DigitalCapabilities.forceWritesForTests = true
        DigitalEngineProvider.factory = { context ->
            com.scanwhirl.app.util.pdfengine.PdfBoxDigitalEngine(
                context,
                com.scanwhirl.app.util.pdfengine.DigitalPdfGate(),
                File(context.cacheDir, "w7b3-consent-engine-${System.nanoTime()}"),
                enforceWorkerThread = false
            )
        }
        ScanRepository.usableSpace = { Long.MAX_VALUE }
        val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()
        listOf(
            "documents", "digital_documents_v1", "digital_staging_v1",
            "digital_index_v1", "digital_import_discard_v1", "digital_trash_v1"
        ).forEach { File(app.filesDir, it).deleteRecursively() }
        File(app.cacheDir, "digital_import").deleteRecursively()
    }

    @After
    fun tearDown() {
        DigitalCapabilities.resetForTests()
        com.scanwhirl.app.store.DigitalEngineProvider.resetForTests()
        ScanRepository.resetTestSeams()
    }

    private fun plan(pages: Int = 3) =
        PdfImportBudget.plan(pages, freeBytes = 20L * 1024 * 1024 * 1024)

    private fun showingDialogText(): String {
        val dialog = ShadowDialog.getLatestDialog() ?: return ""
        if (!dialog.isShowing) return ""
        val out = StringBuilder()
        fun walk(v: View) {
            if (v is TextView) out.append(v.text).append(' ')
            if (v is android.view.ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(dialog.window!!.decorView)
        return out.toString()
    }

    @Test
    fun `library door names keep-text and never the blanket raster warning`() {
        ActivityScenario.launch(ShellActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.findViewById<View>(R.id.swEmptyImport).performClick()
                idle()
                val sheet = ShadowDialog.getLatestDialog()
                assertNotNull(sheet)
                val note = sheet.findViewById<TextView>(R.id.importPdfRasterNote).text.toString()
                assertEquals(activity.getString(R.string.import_pdf_keep_text), note)
                assertFalse(
                    "the eligible build does not warn that every PDF becomes images",
                    note.contains(ImportRasterNotice.text(activity))
                )
            }
        }
    }

    @Test
    fun `create door opens the picker without a blanket raster warning`() {
        ActivityScenario.launch(ShellActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.findViewById<View>(R.id.swNavScan).performClick()
                idle()
                val create = ShadowDialog.getLatestDialog()
                assertNotNull(create)
                create.findViewById<View>(R.id.swCreateImport).performClick()
                idle()
                assertFalse("Create sheet closes on the choice", create.isShowing)
                val request = shadowOf(activity).nextStartedActivityForResult
                assertNotNull("the PDF picker opens directly", request)
                assertFalse(
                    "no raster consent before the preflight",
                    showingDialogText().contains(ImportRasterNotice.text(activity))
                )
            }
        }
    }

    @Test
    fun `a refused PDF shows the D1 consent and cancel writes nothing`() {
        ActivityScenario.launch(ShellActivity::class.java).use { scenario ->
            val decisions = mutableListOf<ScanRepository.ImportDecision>()
            scenario.onActivity { activity ->
                PdfImportSheets.ask(
                    activity, plan(), DigitalOffer.ImageOnly(DigitalRefusal.SCRIPT)
                ) { decisions += it }.show()
                idle()
                val dialog = ShadowDialog.getLatestDialog()
                assertEquals(
                    activity.getString(R.string.tools_import_image_title),
                    dialog.findViewById<TextView>(R.id.swSheetTitle).text.toString()
                )
                val message = dialog.findViewById<TextView>(R.id.swSheetMessage).text.toString()
                assertTrue(
                    "the exact D1 sentence is on the refusal door",
                    message.contains(ImportRasterNotice.text(activity))
                )
                assertEquals(
                    activity.getString(R.string.tools_import_image_primary),
                    dialog.findViewById<TextView>(R.id.swSheetPrimary).text.toString()
                )
                dialog.findViewById<View>(R.id.swSheetSecondary).performClick()
                idle()
                assertEquals(listOf(ScanRepository.ImportDecision.ChooseAnother), decisions)
            }
        }
    }

    @Test
    fun `an eligible PDF plan has no raster warning and keeps the page range`() {
        ActivityScenario.launch(ShellActivity::class.java).use { scenario ->
            val decisions = mutableListOf<ScanRepository.ImportDecision>()
            scenario.onActivity { activity ->
                PdfImportSheets.ask(
                    activity,
                    plan(100),
                    DigitalOffer.KeepText(bytes = 1_000_000, pageCount = 100, hasText = true)
                ) { decisions += it }.show()
                idle()
                val dialog = ShadowDialog.getLatestDialog()
                val message = dialog.findViewById<TextView>(R.id.swSheetMessage).text.toString()
                assertFalse(message.contains(ImportRasterNotice.text(activity)))
                assertTrue(message.contains(activity.getString(R.string.tools_import_keep_msg)))
                dialog.findViewById<View>(R.id.toolImportChoosePages).performClick()
                idle()
                val range = ShadowDialog.getLatestDialog()
                assertEquals(
                    activity.getString(R.string.tools_import_keep_range_msg),
                    range.findViewById<TextView>(R.id.swSheetMessage).text.toString()
                )
                range.findViewById<View>(R.id.swSheetSecondary).performClick()
                idle()
                assertEquals(listOf(ScanRepository.ImportDecision.Cancel), decisions)
            }
        }
    }

    @Test
    fun `an eligible image-only PDF does not promise selectable text`() {
        ActivityScenario.launch(ShellActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                PdfImportSheets.ask(
                    activity,
                    plan(3),
                    DigitalOffer.KeepText(bytes = 100_000, pageCount = 3, hasText = false)
                ) { }.show()
                idle()
                val message = ShadowDialog.getLatestDialog()
                    .findViewById<TextView>(R.id.swSheetMessage).text.toString()
                assertEquals(activity.getString(R.string.tools_import_keep_no_text), message)
                assertFalse(message.contains("text stays selectable", ignoreCase = true))
            }
        }
    }

    /** A refused PDF must show the same consent from the Library and the Create doors. */
    @Test
    fun `a refused PDF asks for image consent on both doors`() {
        val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()
        val bytes = acroFormPdf()
        fun uri(): android.net.Uri {
            // A file URI can be opened twice (display name, then the preflight copy);
            // a registered stream would be consumed by the first read.
            val file = File(app.cacheDir, "refused-${System.nanoTime()}.pdf")
            file.writeBytes(bytes)
            return android.net.Uri.fromFile(file)
        }

        fun waitForConsent(activity: Activity): android.app.Dialog? {
            val deadline = System.currentTimeMillis() + 12_000
            while (System.currentTimeMillis() < deadline) {
                idle()
                val dialog = ShadowDialog.getLatestDialog()
                if (dialog != null && dialog.isShowing) {
                    val message = dialog.findViewById<TextView>(R.id.swSheetMessage)
                        ?.text?.toString().orEmpty()
                    if (message.contains(ImportRasterNotice.text(activity))) return dialog
                }
                Thread.sleep(25)
            }
            return null
        }

        ActivityScenario.launch(ShellActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.findViewById<View>(R.id.swEmptyImport).performClick()
                idle()
                ShadowDialog.getLatestDialog().findViewById<View>(R.id.importPdf).performClick()
                val request = requireNotNull(shadowOf(activity).nextStartedActivityForResult)
                shadowOf(activity).receiveResult(
                    request.intent, Activity.RESULT_OK, android.content.Intent().setData(uri())
                )
                val consent = requireNotNull(waitForConsent(activity)) { "Library door: no consent" }
                val text = consent.findViewById<TextView>(R.id.swSheetMessage).text.toString()
                assertTrue("reason is shown", text.contains(activity.getString(R.string.digital_refused_form)))
                assertNotNull("range is offered", consent.findViewById<View>(R.id.toolImportChoosePages))
                consent.cancel()
                idle()
                assertTrue(ScanRepository(activity).listDocuments().isEmpty())
            }
        }

        ActivityScenario.launch(ShellActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.findViewById<View>(R.id.swNavScan).performClick()
                idle()
                ShadowDialog.getLatestDialog().findViewById<View>(R.id.swCreateImport).performClick()
                val request = requireNotNull(shadowOf(activity).nextStartedActivityForResult)
                shadowOf(activity).receiveResult(
                    request.intent, Activity.RESULT_OK, android.content.Intent().setData(uri())
                )
                val consent = requireNotNull(waitForConsent(activity)) { "Create door: no consent" }
                assertNotNull(consent.findViewById<View>(R.id.toolImportChoosePages))
                consent.cancel()
                idle()
                assertTrue(ScanRepository(activity).listDocuments().isEmpty())
            }
        }
        assertTrue(
            "no probe copy survives a consent cancel",
            File(app.cacheDir, "digital_import").listFiles().orEmpty().isEmpty()
        )
    }

    private fun acroFormPdf(): ByteArray {
        val out = ByteArrayOutputStream()
        PDDocument().use { doc ->
            doc.addPage(PDPage(PDRectangle.A4))
            doc.documentCatalog.acroForm = PDAcroForm(doc)
            doc.save(out)
        }
        return out.toByteArray()
    }
}
