package com.scanwhirl.app.ui.tools

import android.os.Looper
import android.view.View
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import com.scanwhirl.app.R
import com.scanwhirl.app.store.DigitalCapabilities
import com.scanwhirl.app.store.DigitalOffer
import com.scanwhirl.app.store.DigitalRefusal
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.ui.ImportRasterNotice
import com.scanwhirl.app.ui.shell.ShellActivity
import com.scanwhirl.app.util.PdfImportBudget
import com.scanwhirl.app.util.ResetDialogShadowsRule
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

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
    }

    @After
    fun tearDown() {
        DigitalCapabilities.resetForTests()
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
                assertEquals(listOf(ScanRepository.ImportDecision.Cancel), decisions)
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
}
