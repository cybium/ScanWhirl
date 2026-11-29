package com.scanwhirl.app.store

import android.app.Activity
import android.app.Application
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.model.ScanDocument
import com.scanwhirl.app.util.Prefs
import com.scanwhirl.app.util.ShareUtils
import com.scanwhirl.app.util.WorkIdle
import com.scanwhirl.app.util.ZipExporter
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Each non-whole-PDF route that could hand a document out is exercised with a Vault
 * document. Nothing may be started, written, zipped or copied. A source check pins
 * the routes whose UI is too heavy to drive here; it proves the hook is still called.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class ExportRoutesFailClosedTest {

    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private val repo get() = ScanRepository(app)

    @Before fun resetProvider() {
        WorkIdle.install()
        val cache = androidx.core.content.FileProvider::class.java.getDeclaredField("sCache")
        cache.isAccessible = true
        (cache.get(null) as MutableMap<*, *>).clear()
        File(app.cacheDir, "documents/share").deleteRecursively()
    }

    @After fun resetSeams() {
        WorkIdle.reset()
        Faults.resetAll()
    }

    private fun vaulted(): ScanDocument {
        val id = DocFixtures.saved(repo, app, pages = 2, name = "Fail closed")
        repo.setVaulted(id, true)
        return requireNotNull(repo.getDocument(id))
    }

    private fun locked(): ScanDocument =
        requireNotNull(repo.getDocument(DocFixtures.locked(repo, app, password = "1234", pages = 2)))

    private fun noSharePayload() {
        val root = File(app.cacheDir, "documents/share")
        assertTrue(
            "a refused route left a share payload: ${root.walkTopDown().filter { it.isFile }.toList()}",
            root.walkTopDown().none { it.isFile }
        )
    }

    @Test
    fun `single multi and selected share refuse a vault document`() {
        val doc = vaulted()
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            ShareUtils.share(controller.get(), doc)
            WorkIdle.drain()
            assertNull(shadowOf(controller.get()).nextStartedActivity)

            ShareUtils.shareDocuments(controller.get(), listOf(doc))
            WorkIdle.drain()
            assertNull(shadowOf(controller.get()).nextStartedActivity)

            ShareUtils.shareImages(controller.get(), doc.pageFiles, doc.name, doc, doc.revision)
            WorkIdle.drain()
            assertNull(shadowOf(controller.get()).nextStartedActivity)
            noSharePayload()
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun `generic share refuses a library pdf path`() {
        val doc = locked()
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            ShareUtils.shareFile(controller.get(), doc.pdfFile, "application/pdf")
            WorkIdle.drain()
            assertNull("a Library PDF must go through its document authority",
                shadowOf(controller.get()).nextStartedActivity)
            noSharePayload()
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun `a library page from another locked document is refused by file authority`() {
        val locked = locked()
        val page = locked.pageFiles.first()
        val decision = ExportAuthorization.authorizeFile(page, ExportAuthorization.Route.SHARE)
        assertTrue("a raw Library page has no document revision proof",
            decision is ExportAuthorization.Decision.Refused)
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            ShareUtils.shareFile(controller.get(), page, "image/jpeg")
            WorkIdle.drain()
            assertNull(
                "no chooser for a plaintext page of a locked document",
                shadowOf(controller.get()).nextStartedActivity
            )
            noSharePayload()
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun `zip documents and office exports refuse before writing`() {
        val doc = vaulted()
        val zip = File(app.cacheDir, "refused-${System.nanoTime()}.zip")
        val word = File(app.cacheDir, "refused-${System.nanoTime()}.docx")
        val images = File(app.cacheDir, "refused-${System.nanoTime()}.jpg")
        try {
            runCatching { ZipExporter.export(listOf(doc), zip) }
            assertFalse("no ZIP may be published", zip.exists())

            runCatching { runBlocking { repo.exportWord(doc.id, word) } }
            assertFalse("no Word file may be published", word.exists())

            runCatching {
                runBlocking {
                    repo.pdfToImages(doc.id, ScanRepository.ImageExportFormat.JPG, zip = false, outFile = images)
                }
            }
            assertFalse("no page image may be published", images.exists())
        } finally {
            zip.delete()
            word.delete()
            images.delete()
        }
    }

    @Test
    fun `auto export refuses a vault document`() {
        Prefs.setAutoCopyToDocuments(app, true)
        val doc = vaulted()
        assertNull(AutoExport.afterSave(app, repo, doc))
    }

    @Test
    fun `text clipboard and print routes are classified by the same gate`() {
        val locked = locked()
        for (route in listOf(
            ExportAuthorization.Route.OCR_TEXT,
            ExportAuthorization.Route.CLIPBOARD,
            ExportAuthorization.Route.SELECTED_PAGES
        )) {
            val decision = ExportAuthorization.authorize(
                locked, locked.revision, route, locked.pageFiles
            )
            assertEquals(
                "$route must refuse plaintext from a locked document",
                ExportAuthorization.Refusal.LOCKED,
                (decision as ExportAuthorization.Decision.Refused).reason
            )
        }
        val print = ExportAuthorization.authorize(
            locked, locked.revision, ExportAuthorization.Route.PRINT
        )
        val proof = (print as ExportAuthorization.Decision.Allowed).proof
            as ExportAuthorization.Proof.Pdf
        assertTrue("print may only carry verified ciphertext", proof.encrypted)
        assertTrue(PdfEncryptionProof.verify(proof.file))
    }

    @Test
    fun `the live lane hooks still call the gate`() {
        fun text(path: String) = File("src/main/java/com/scanwhirl/app/$path").readText()
        assertTrue(text("ui/OcrEditorActivity.kt").contains("ExportAuthorization.Route.OCR_TEXT"))
        assertTrue(text("ui/OcrEditorActivity.kt").contains("ExportAuthorization.Route.CLIPBOARD"))
        assertTrue(text("ui/tools/BatchActivity.kt").contains("ExportAuthorization.Route.BATCH_SHARE"))
        assertTrue(text("ui/DocumentViewerActivity.kt").contains("ExportAuthorization.Route.SELECTED_PAGES"))
        assertTrue(text("ui/DocumentViewerActivity.kt").contains("ExportAuthorization.Route.SAVE_COPY"))
        assertTrue(text("ui/PdfViewerActivity.kt").contains("ExportAuthorization.guard"))
        assertTrue(text("ui/shell/ShellActivity.kt").contains("ExportAuthorization.Route.MULTI_SHARE"))
        assertTrue(text("ui/tools/ToolResultActivity.kt").contains("ExportAuthorization.Route.SAVE_COPY"))
        assertTrue(text("tools/LockFlow.kt").contains("ExportAuthorization.guard"))
    }
}
