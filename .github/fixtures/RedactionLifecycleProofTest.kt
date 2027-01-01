package com.scanwhirl.app.tools

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import com.scanwhirl.app.model.OcrLine
import com.scanwhirl.app.model.OcrPage
import com.scanwhirl.app.store.OcrStore
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.util.PageStamp
import com.scanwhirl.app.util.Prefs
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.security.MessageDigest

/** Disposable TEST handset/emulator only. No camera, accounts, network or user files. */
class RedactionLifecycleProofTest {
    private val hide = "SYNTHETIC-HIDE-4827"
    private val keep = "SYNTHETIC-KEEP-2718"
    private fun signature(file: File): String = MessageDigest.getInstance("SHA-256")
        .digest(file.readBytes()).joinToString("") { "%02x".format(it.toInt() and 255) }

    private fun makeImage(file: File, label: String, first: Boolean): File {
        val image = Bitmap.createBitmap(400, 600, Bitmap.Config.ARGB_8888)
        try {
            val c = Canvas(image)
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            c.drawColor(Color.WHITE)
            // Positive visual control *inside* the mask, not just an invisible OCR string.
            if (first) {
                for (x in 20..370 step 36) {
                    p.color = Color.rgb(210, 24, 15)
                    c.drawRect(x.toFloat(), 30f, (x + 18).toFloat(), 70f, p)
                }
            }
            p.color = Color.BLACK
            p.textSize = 22f
            c.drawText(label, 16f, if (first) 121f else 380f, p)
            // Location and distinct fill survive a correct burn as an outside-mask control.
            p.color = if (first) Color.rgb(15, 160, 40) else Color.rgb(20, 50, 210)
            c.drawRect(40f, 260f, 360f, 320f, p)
            file.outputStream().use { check(image.compress(Bitmap.CompressFormat.JPEG, 97, it)) }
        } finally { image.recycle() }
        return file
    }

    @Test fun redactedCopyPreservesOnlyRetainedContentAndSurvivesTrashRestore() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val repo = ScanRepository(app)
        val output = File(app.cacheDir, "redaction-proof").also { check(it.mkdirs() || it.isDirectory) }
        val inputs = File.createTempFile("swr-input-", ".tmp", app.cacheDir)
        check(inputs.delete() && inputs.mkdir())
        val beforePref = Prefs.makeSearchable(app)
        try {
            // Only touches newly created test-owned scans. Do not purge anyone else's Trash.
            Prefs.setMakeSearchable(app, true)
            val markers = listOf(hide, keep)
            val pages = markers.mapIndexed { i, s -> makeImage(File(inputs, "sample-$i.jpg"), s, i == 0) }
            val source = repo.saveScan(pages.map { Uri.fromFile(it) }, null, "Synthetic redaction positive control")
            assertEquals(2, source.pageFiles.size)
            val ocr = OcrStore(File(app.filesDir, "documents"), enforceLiveDocument = true)
            source.pageFiles.forEachIndexed { i, file ->
                val opt = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(file.path, opt)
                assertEquals(400, opt.outWidth); assertEquals(600, opt.outHeight)
                val t = if (i == 0) 100 else 356
                val line = OcrLine(markers[i], 16, t, 330, t + 27)
                assertTrue(ocr.putPage(source.id, file.name, markers[i], OcrPage(400, 600, listOf(line))))
            }
            assertTrue(repo.makeSearchable(source.id))
            val original = source.pdfFile.copyTo(File(output, "source.pdf"), overwrite = true)
            val beforeHash = signature(original)
            assertTrue(repo.ocrDoc(source.id).values.containsAll(markers))

            val copy = repo.stampDocument(source.id, listOf(PageStamp.PageEdits(
                0, listOf(PageStamp.Mark.Redact(PageStamp.Box(0f, 0f, 1f, 0.30f)))
            )), "Synthetic redacted copy")
            assertNotEquals(source.id, copy.id)
            val redacted = copy.pdfFile.copyTo(File(output, "redacted.pdf"), overwrite = true)
            assertEquals(beforeHash, signature(source.pdfFile))
            assertEquals(signature(source.pageFiles[1]), signature(copy.pageFiles[1]))
            assertNotEquals(signature(source.pageFiles[0]), signature(copy.pageFiles[0]))
            val redactedOcr = repo.ocrDoc(copy.id)
            assertFalse(redactedOcr.values.any { hide in it })
            assertEquals(keep, redactedOcr[copy.pageFiles[1].name])
            assertFalse(ocr.readGeo(copy.id).containsKey(copy.pageFiles[0].name))
            assertFalse(File(copy.pdfFile.parentFile, "text_layer.flag").exists())

            val copyHash = signature(redacted)
            val key = requireNotNull(repo.moveToTrash(copy.id))
            assertNull(repo.getDocument(copy.id))
            assertTrue(repo.listTrash().any { it.key == key && it.originalId == copy.id })
            assertEquals(beforeHash, signature(source.pdfFile))
            val restored = repo.restoreFromTrash(key)
            assertEquals(copy.id, restored.id)
            assertEquals(copyHash, signature(restored.pdfFile))
            assertEquals(redactedOcr, repo.ocrDoc(restored.id))
            assertFalse(repo.listTrash().any { it.key == key })
            val manifest = JSONObject().put("fixtureVersion", 1).put("kind", "invented two-page scan")
                .put("sourceSHA256", beforeHash).put("redactedSHA256", copyHash)
                .put("restoredSHA256", signature(restored.pdfFile)).put("trashRestoreVerified", true)
                .put("hidden", hide).put("retained", keep).put("normalizedHide", "page1 x=0..1 y=0..0.30")
                .put("sourcePage1SHA256", signature(source.pageFiles[0]))
                .put("sourcePage2SHA256", signature(source.pageFiles[1]))
                .put("redactedPage1SHA256", signature(restored.pageFiles[0]))
                .put("redactedPage2SHA256", signature(restored.pageFiles[1]))
                .put("inputScope", "synthetic only; no OCR engine test")
            File(output, "manifest.json").writeText(manifest.toString(2))
            Unit
        } finally {
            Prefs.setMakeSearchable(app, beforePref)
            inputs.deleteRecursively()
        }
    }
}
