package com.scanwhirl.app.ui.kit

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.view.View
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.model.ScanDocument
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.ui.shell.ShellActivity
import com.scanwhirl.app.util.PdfImport
import com.scanwhirl.app.util.ResetDialogShadowsRule
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowToast
import java.io.ByteArrayInputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * RCPICKER: the shared picker's import-progress Cancel must cancel the real Job and show a
 * cancelled state. Before this lane the button only set a UI Boolean, so the import kept
 * running and could still add the PDF to the ordinary Library - a silent lie after Cancel.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], shadows = [RcpickerPickerCancelTest.FlatRenderer::class, RcpickerPickerCancelTest.FlatPage::class])
class RcpickerPickerCancelTest {

    @get:Rule val resetDialogShadows = ResetDialogShadowsRule()

    private val app get() = ApplicationProvider.getApplicationContext<Application>()

    private val pdfBytes: ByteArray =
        "%PDF-1.4\n".toByteArray(Charsets.US_ASCII) + ByteArray(120_000) { 0x20.toByte() }

    @Before
    fun setUp() {
        PdfImport.pageCountSeam = { 1 }
        ShadowToast.reset()
        RenderGate.release()
    }

    @After
    fun tearDown() {
        RenderGate.release()
        PdfImport.resetForTests()
        ScanRepository.resetTestSeams()
        ShadowToast.reset()
    }

    @Test(timeout = 60_000)
    fun `progress cancel cancels the real job and shows a cancelled state`() {
        val repo = ScanRepository(app)
        val uri = Uri.parse("content://rcpicker.picker.test/${System.nanoTime()}.pdf")
        shadowOf(app.contentResolver).registerInputStreamSupplier(uri) {
            ByteArrayInputStream(pdfBytes)
        }
        var picked: ScanDocument? = null
        RenderGate.arm()
        val controller = Robolectric.buildActivity(ShellActivity::class.java).setup()
        try {
            val activity = controller.get()
            val picker = DocumentPicker.show(
                activity = activity,
                title = "Choose",
                docs = emptyList(),
                onPick = { picked = it }
            )
            picker.runDeviceImport(uri, "Cancel me", repo)

            val cancelButton = pollFor("the progress sheet opens") { progressCancel() }
            cancelButton.performClick()
            RenderGate.release()

            assertTrue(
                "the person sees a cancelled state, not a silent success",
                awaitTrue("the cancelled toast appears") {
                    ShadowToast.getTextOfLatestToast() ==
                        activity.getString(R.string.ck_picker_import_cancelled)
                }
            )
            assertNull("a cancelled import never picks a document", picked)
            assertTrue("no Library row", repo.listDocuments(includeVaulted = true).isEmpty())
            assertTrue(
                "no staging left behind",
                File(app.filesDir, "import_staging").listFiles().isNullOrEmpty()
            )
        } finally {
            RenderGate.release()
            ShadowDialog.getLatestDialog()?.dismiss()
            shadowOf(Looper.getMainLooper()).idle()
            controller.pause().stop().destroy()
        }
    }

    @Test(timeout = 60_000)
    fun `cancel after the rename says already added and never claims nothing was added`() {
        val repo = ScanRepository(app)
        val uri = Uri.parse("content://rcpicker.picker.test/${System.nanoTime()}.pdf")
        shadowOf(app.contentResolver).registerInputStreamSupplier(uri) {
            ByteArrayInputStream(pdfBytes)
        }
        var picked: ScanDocument? = null
        val controller = Robolectric.buildActivity(ShellActivity::class.java).setup()
        try {
            val activity = controller.get()
            val picker = DocumentPicker.show(
                activity = activity,
                title = "Choose",
                docs = emptyList(),
                onPick = { picked = it }
            )
            ScanRepository.importFault = { stage ->
                if (stage == ScanRepository.Companion.ImportStage.POST_RENAME) {
                    // The exact progress-Cancel path, landing after the rename won.
                    assertTrue(
                        "a real import job was running at POST_RENAME",
                        picker.cancelImportForTest()
                    )
                }
            }
            picker.runDeviceImport(uri, "Late cancel", repo)

            val doc = pollFor("the committed document reaches the Library") {
                repo.listDocuments(includeVaulted = true).singleOrNull()
            }
            val dialog = pollFor("the already-added sheet opens") {
                val d = ShadowDialog.getLatestDialog() ?: return@pollFor null
                val title = d.window?.decorView
                    ?.findViewById<TextView>(R.id.swSheetTitle)?.text?.toString()
                if (title == activity.getString(R.string.ck_picker_import_late_title)) d else null
            }
            val decor = requireNotNull(dialog.window).decorView
            assertEquals(
                "the title says the file was already added",
                activity.getString(R.string.ck_picker_import_late_title),
                decor.findViewById<TextView>(R.id.swSheetTitle)?.text?.toString()
            )
            assertEquals(
                "the message never claims nothing was added for a committed import",
                activity.getString(R.string.ck_picker_import_late_msg),
                decor.findViewById<TextView>(R.id.swSheetMessage)?.text?.toString()
            )
            assertTrue(
                "the cancelled toast is not shown after the commit point",
                ShadowToast.getTextOfLatestToast() !=
                    activity.getString(R.string.ck_picker_import_cancelled)
            )
            decor.findViewById<View>(R.id.swSheetPrimary).performClick()
            assertEquals(
                "Open hands the committed document to the picker",
                doc?.id,
                picked?.id
            )
            assertTrue(
                "no staging left behind",
                File(app.filesDir, "import_staging").listFiles().isNullOrEmpty()
            )
        } finally {
            ShadowDialog.getLatestDialog()?.dismiss()
            shadowOf(Looper.getMainLooper()).idle()
            controller.pause().stop().destroy()
        }
    }

    private fun progressCancel(): View? =
        ShadowDialog.getLatestDialog()?.window?.decorView
            ?.findViewById<View>(R.id.swSheetSecondary)
            ?.takeIf { it.isClickable }

    private fun <T : Any> pollFor(what: String, timeoutMs: Long = 20_000, block: () -> T?): T {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            block()?.let { return it }
            Thread.sleep(20)
        }
        shadowOf(Looper.getMainLooper()).idle()
        return requireNotNull(block()) { what }
    }

    /** Bounded wait for a Boolean end state; drives the main looper, never polls blind. */
    private fun awaitTrue(what: String, timeoutMs: Long = 20_000, condition: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return true
            Thread.sleep(20)
        }
        shadowOf(Looper.getMainLooper()).idle()
        return condition()
    }

    /** Test-only gate: the first rendered page waits until the test taps Cancel. */
    private object RenderGate {
        @Volatile private var latch = CountDownLatch(0)

        fun arm() {
            latch = CountDownLatch(1)
        }

        fun release() {
            latch.countDown()
        }

        fun await() {
            check(latch.await(10, TimeUnit.SECONDS)) { "the render gate was never released" }
        }
    }

    @Implements(PdfRenderer::class)
    class FlatRenderer {
        @Implementation fun __constructor__(fd: ParcelFileDescriptor) = Unit
        @Implementation fun getPageCount(): Int = 1
        @Implementation fun openPage(index: Int): PdfRenderer.Page =
            Shadow.newInstanceOf(PdfRenderer.Page::class.java)
        @Implementation fun close() = Unit
    }

    @Implements(PdfRenderer.Page::class)
    class FlatPage {
        @Implementation fun getWidth(): Int = 80
        @Implementation fun getHeight(): Int = 100
        @Implementation fun render(bitmap: Bitmap, clip: Rect?, matrix: Matrix?, mode: Int) {
            RenderGate.await()
            bitmap.eraseColor(Color.WHITE)
        }
        @Implementation fun close() = Unit
    }
}
