package com.scanwhirl.app.store

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.util.PrivacySweep
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID

/**
 * Harm tests for the derived-data registry:
 *  - a delete/Trash/Vault/protect path that calls [DerivedData.purge] leaves NO copy of the
 *    document's words anywhere under filesDir or cacheDir (the W7b-3 "index never purged",
 *    the W7b-7 "derived plaintext" and the J34 "ink/preview survives" class of leak);
 *  - the W7b-3/W7b-7 alias [DerivedData.dropDigitalDerivedCaches] removes the index and previews
 *    but never the authoritative digital document;
 *  - the cold-start sweep removes only orphans and keeps live/trashed/draft/escrowed data.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class DerivedDataTest {

    private lateinit var app: Application
    private lateinit var data: DerivedData

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        data = DerivedData(app)
        PrivacySweep.resetForTests()
    }

    @After
    fun tearDown() {
        PrivacySweep.resetForTests()
        File(app.filesDir, "ocr_pending_queue.txt").delete()
    }

    private fun marker(): String = "SAFEPRIM-MARKER-${UUID.randomUUID()}"

    private fun seed(path: File, marker: String) {
        val looksLikeFile = path.name.contains('.') || path.name == "ocr_pending"
        if (looksLikeFile) {
            path.parentFile?.mkdirs()
            path.writeText(marker)
        } else {
            path.mkdirs()
            File(path, "payload.txt").writeText(marker)
        }
    }

    private fun containsMarker(file: File, needle: ByteArray): Boolean {
        if (!file.isFile || file.length() > 32L * 1024 * 1024) return false
        val bytes = file.readBytes()
        if (bytes.size < needle.size) return false
        outer@ for (i in 0..bytes.size - needle.size) {
            for (j in needle.indices) {
                if (bytes[i + j] != needle[j]) continue@outer
            }
            return true
        }
        return false
    }

    private fun assertNoMarkerUnder(roots: List<File>, marker: String) {
        val needle = marker.toByteArray(Charsets.UTF_8)
        roots.forEach { root ->
            root.walkTopDown().filter { it.isFile }.forEach { file ->
                assertFalse(
                    "a derived copy still contains the document's words at ${file.absolutePath}",
                    containsMarker(file, needle)
                )
            }
        }
    }

    @Test
    fun `after purge no file under filesDir or cache contains the document marker`() {
        val id = "dd_${System.nanoTime()}"
        val marker = marker()
        val roots = data.rootsFor(id)
        assertTrue("the registry covers every category", roots.size >= 18)
        roots.forEach { seed(it, marker) }
        // The queue and the document's own page are not derived roots; they prove purge is scoped.
        val queue = File(app.filesDir, "ocr_pending_queue.txt").apply {
            writeText("$id\nsomeone-else\n")
        }
        val page = File(app.filesDir, "documents/$id/page_000.jpg").apply {
            parentFile!!.mkdirs()
            writeText("fictional page pixels, not the marker")
        }

        val result = data.purge(id)

        assertTrue("every registry root was removed: ${result.failed}", result.complete)
        roots.forEach { assertFalse("still present: ${it.absolutePath}", it.exists()) }
        assertTrue("the authoritative page is not derived data", page.exists())
        assertFalse("a purged id is removed from the OCR queue", queue.readText().contains(id))
        assertNoMarkerUnder(listOf(app.filesDir, app.cacheDir), marker)
    }

    @Test
    fun `purge keeps another document's derived roots`() {
        val keptId = "dd_keep_${System.nanoTime()}"
        val purgedId = "dd_gone_${System.nanoTime()}"
        val kept = data.rootsFor(keptId)
        val purged = data.rootsFor(purgedId)
        kept.forEach { seed(it, "KEEP") }
        purged.forEach { seed(it, "GONE") }

        data.purge(purgedId)

        kept.forEach { assertTrue("another document's cache survives: ${it.absolutePath}", it.exists()) }
        purged.forEach { assertFalse(it.exists()) }
    }

    @Test
    fun `dropDigitalDerivedCaches removes the index and previews but not the document`() {
        val id = "dd_digital_${System.nanoTime()}"
        val doc = File(app.filesDir, "digital_documents_v1/$id").apply { mkdirs() }
        val pdf = File(doc, "scan.pdf").apply { writeText("authoritative encrypted-or-plain PDF") }
        val index = File(app.filesDir, "digital_index_v1/$id").apply { mkdirs() }
        File(index, "page_000.txt").writeText("PRIVATE-WORDS")
        val preview = File(app.cacheDir, "digital_previews/$id").apply { mkdirs() }
        File(preview, "page.png").writeText("preview pixels")
        val unlocked = File(app.cacheDir, "preview_$id.pdf").apply { writeText("unlocked copy") }

        val result = data.dropDigitalDerivedCaches(id)

        assertTrue(result.complete)
        assertFalse("the plaintext index is gone", index.exists())
        assertFalse("the preview cache is gone", preview.exists())
        assertFalse("the unlocked preview PDF is gone", unlocked.exists())
        assertTrue("the digital document is authoritative and survives", doc.isDirectory)
        assertTrue("its PDF is untouched", pdf.exists())
    }

    @Test
    fun `the orphan sweep keeps live trashed drafted and escrowed authorities`() {
        val live = "dd_live_${System.nanoTime()}"
        val trashed = "dd_trash_${System.nanoTime()}"
        val drafted = "dd_draft_${System.nanoTime()}"
        val gone = "dd_gone_${System.nanoTime()}"
        val indexRoot = File(app.filesDir, "digital_index_v1")
        listOf(live, trashed, drafted, gone).forEach {
            File(indexRoot, it).mkdirs()
            File(File(indexRoot, it), "page.txt").writeText("words")
        }
        File(app.filesDir, "digital_documents_v1/$live").mkdirs()
        File(app.filesDir, "trash/$trashed~1").mkdirs()
        File(app.filesDir, "drafts/$drafted").mkdirs()
        File(app.cacheDir, "digital_previews/$gone").mkdirs()
        File(app.cacheDir, "digital_previews/$live").mkdirs()

        val removed = data.sweepOrphans()

        assertTrue(removed >= 2)
        listOf(live, trashed, drafted).forEach {
            assertTrue("authority $it keeps its index", File(indexRoot, it).exists())
        }
        assertFalse("an orphaned index is deleted", File(indexRoot, gone).exists())
        assertFalse("an orphaned preview is deleted", File(app.cacheDir, "digital_previews/$gone").exists())
        assertTrue("a live preview is kept", File(app.cacheDir, "digital_previews/$live").exists())
    }

    @Test
    fun `the cold start sweep removes an orphan digital index through the registry`() {
        val orphan = "dd_orphan_${System.nanoTime()}"
        val index = File(app.filesDir, "digital_index_v1/$orphan").apply { mkdirs() }
        File(index, "page.txt").writeText("SAFEPRIM-ORPHAN-WORDS")
        val preview = File(app.cacheDir, "digital_previews/$orphan").apply { mkdirs() }
        File(preview, "page.png").writeText("orphan preview")

        PrivacySweep.run(app)

        assertFalse("a cold start removes an index whose document is gone", index.exists())
        assertFalse("a cold start removes its preview", preview.exists())
    }

    @Test
    fun `an unsafe id is refused and nothing outside the app roots is touched`() {
        val failure = runCatching { data.purge("../../elsewhere") }.exceptionOrNull()

        assertTrue(failure is IllegalArgumentException)
    }
}
