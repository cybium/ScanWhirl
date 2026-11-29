package com.scanwhirl.app.ui.stamp

import android.app.Application
import android.graphics.BitmapFactory
import android.graphics.Color
import com.scanwhirl.app.model.OcrLine
import com.scanwhirl.app.model.OcrPage
import com.scanwhirl.app.store.DocFixtures
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.util.PageReplace
import com.scanwhirl.app.util.PageStamp
import androidx.test.core.app.ApplicationProvider
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The J4 result is the user's confirmation that the hidden areas are gone. Its preview must be
 * the published copy's first page (the flattened pixels the PDF embeds), never the editor canvas
 * or a cache, and the secret must be gone from the copy by the existing text/OCR oracle.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class J34ResultPreviewTest {
    private val app: Application get() = ApplicationProvider.getApplicationContext()
    private val repo get() = ScanRepository(app)
    private val number = "98765 43210"
    private val line = "Phone $number"

    @Test
    fun `result preview is the published page and the secret is gone`() = runBlocking {
        val id = DocFixtures.saved(repo, app, pages = 1, name = "Preview oracle")
        val source = repo.getDocument(id)!!
        val page = source.pageFiles.single()
        val (w, h) = requireNotNull(PageReplace.bounds(page))
        repo.ocrStore.putPage(id, page.name, line, OcrPage(w, h, listOf(OcrLine(line, 5, 5, 195, 30))))
        assertTrue("the fixture gets a real text layer", repo.makeSearchable(id))

        val out = repo.stampDocument(
            id,
            listOf(
                PageStamp.PageEdits(
                    0,
                    listOf(PageStamp.Mark.Redact(PageStamp.Box(0f, 0f, 1f, 0.2f)))
                )
            ),
            "Published preview"
        )

        // What a published-page preview can use: the written copy's own page file.
        val copy = repo.getDocument(out.id)!!
        val published = copy.pageFiles.first()
        assertNotEquals(
            "the preview is not the source page",
            source.pageFiles.first().canonicalPath, published.canonicalPath
        )
        assertTrue(
            "the preview lives in the published copy",
            published.canonicalPath.startsWith(
                File(repo.docsDir, out.id).canonicalPath + File.separator
            )
        )
        val bytes = published.readBytes()
        val preview = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
        assertTrue(
            "the bitmap is exactly the published bytes",
            preview.sameAs(requireNotNull(BitmapFactory.decodeFile(published.path)))
        )

        // The hidden line sits in the top strip that the mark covers; it must be opaque black.
        val top = (h * 0.05f).toInt()
        val bottom = (h * 0.15f).toInt()
        for (y in top until bottom step 8) {
            for (x in 0 until w step 8) {
                val pixel = preview.getPixel(x, y)
                assertTrue(
                    "hidden pixel at $x,$y is opaque black",
                    Color.alpha(pixel) == 255 && Color.red(pixel) < 20 &&
                        Color.green(pixel) < 20 && Color.blue(pixel) < 20
                )
            }
        }
        preview.recycle()

        // Existing oracle: the copy's PDF text layer and OCR store no longer hold the secret.
        val copyPdf = out.pdfFile.readBytes().toString(Charsets.ISO_8859_1)
        assertFalse("the hidden number must not survive in the PDF", copyPdf.contains(number))
        assertFalse("the redacted page has no text layer", copyPdf.contains("/ActualText"))
        assertTrue("the copy has no OCR text", repo.ocrStore.readGeo(out.id).isEmpty())
    }
}
