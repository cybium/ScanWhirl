package com.scanwhirl.app.store

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.util.ImageTools
import com.scanwhirl.app.util.ImportFixtures
import com.scanwhirl.app.util.PageReplace
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * S2 item 8: a Replace dies between its two renames; a transient failure in the next startup's
 * roll-forward step must NOT let the staging sweep delete the sealed `.publish` replacement (the
 * user's only copy of the new version). It is preserved, reported incomplete, and published on the
 * next start.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class S2ReplaceStagingPreserveTest {

    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private val repo get() = ScanRepository(app)

    @After
    fun tearDown() = Faults.resetAll()

    private fun interruptReplace(): Pair<String, ByteArray> {
        val id = DocFixtures.saved(repo, app, pages = 2, name = "Interrupted Replace")
        val retainedPage = requireNotNull(repo.getDocument(id)).pageFiles.last().readBytes()
        runBlocking { repo.draftDelete(id, 0) }
        val death = Faults.dieAtOp("replace:base_trashed")
        runCatching { runBlocking { repo.replaceWithDraft(id) } }
        assertTrue("the Replace must have been interrupted after the base went to Trash", death.fired)
        Faults.resetAll()
        assertFalse(File(repo.docsDir, id).exists())
        return id to retainedPage
    }

    private fun onlyStagingDir(): File =
        File(app.filesDir, OpStaging.DIR).listFiles { it -> it.isDirectory }.orEmpty().single()

    @Test
    fun `a failed roll forward keeps the sealed replacement and publishes it on the next start`() {
        val (id, retainedPage) = interruptReplace()
        val staged = onlyStagingDir()
        assertTrue("the sealed replacement is staged", File(staged, OpStaging.SEAL).isFile)

        // First startup: a transient failure in the replace step (hash/read failure equivalent).
        ScanRepository.recoveryStepFault = { step ->
            if (step == "replace") throw IOException("transient hash failure")
        }
        ScanRepository.recoveryIncomplete = false
        repo.recoverOperations()

        assertTrue("the failed step must be exposed as incomplete", ScanRepository.recoveryIncomplete)
        assertTrue(
            "the sealed replacement must survive a failed roll-forward, not be swept",
            staged.exists()
        )
        assertFalse("the replacement is not published yet", File(repo.docsDir, id).exists())

        // Second startup: the step runs cleanly and rolls the preserved payload forward.
        ScanRepository.recoveryStepFault = null
        repo.recoverOperations()

        val restored = requireNotNull(repo.getDocument(id)) { "the document is back in the Library" }
        assertArrayEquals("the replacement's retained page is intact", retainedPage, restored.pageFiles.single().readBytes())
        assertTrue("op_staging is empty after a successful publish", File(app.filesDir, OpStaging.DIR).listFiles().isNullOrEmpty())
    }

    // ---------------- SW-4: a header alone never authorizes a page replacement ----------------

    private fun scratchTarget(): File =
        File(app.cacheDir, "pr_${UUID.randomUUID()}.jpg").apply {
            writeBytes(ImportFixtures.image(width = 200, height = 300))
        }

    @Test
    fun `a truncated jpeg is refused and the existing page stays byte-identical`() {
        val target = scratchTarget()
        val before = target.readBytes()
        val full = ImportFixtures.image(width = 120, height = 160)
        val truncated = full.copyOf(full.size / 2)

        val result = runCatching { PageReplace.stageBytes(target, truncated) }

        assertTrue("a truncated page must not be staged", result.isFailure)
        assertArrayEquals("the target is untouched", before, target.readBytes())
        assertTrue(
            "no staging sidecar is left behind",
            target.parentFile!!.listFiles()!!.none { it.name.contains(target.name) && it.name.startsWith(".") }
        )
    }

    @Test
    fun `a valid replacement still commits exactly the new bytes`() {
        val target = scratchTarget()
        val replacement = ImportFixtures.image(width = 100, height = 140)

        PageReplace.commit(PageReplace.stageBytes(target, replacement))

        assertArrayEquals(replacement, target.readBytes())
    }

    @Test
    fun `a copy of a truncated source is refused and keeps the target`() {
        val target = scratchTarget()
        val before = target.readBytes()
        val full = ImportFixtures.image(width = 90, height = 130)
        val truncatedSource = File(app.cacheDir, "pr_src_${UUID.randomUUID()}.jpg")
            .apply { writeBytes(full.copyOf(full.size / 2)) }

        val result = runCatching { PageReplace.stageCopy(target, truncatedSource) }

        assertTrue(result.isFailure)
        assertArrayEquals(before, target.readBytes())
        truncatedSource.delete()
    }

    // ------- SW-4 follow-up: the page ends at the primary EOI, not at the file's tail -------

    /** [jpeg] followed by motion-photo-style data that itself contains EOI/SOI lookalikes. */
    private fun withTrailer(jpeg: ByteArray): ByteArray {
        val trailer = ByteArray(128 * 1024)
        byteArrayOf(0x00, 0xFF.toByte(), 0xD9.toByte(), 0x00, 0xFF.toByte(), 0xD8.toByte())
            .copyInto(trailer)
        "MotionPhoto_Data".toByteArray().copyInto(trailer, 16)
        return jpeg + trailer
    }

    /** [jpeg] with an APP1 segment whose payload embeds a complete thumbnail JPEG. */
    private fun withEmbeddedThumbnail(jpeg: ByteArray): ByteArray {
        val thumbnail = ImportFixtures.image(width = 16, height = 12)
        val payload = "Exif\u0000\u0000".toByteArray(Charsets.ISO_8859_1) + thumbnail + ByteArray(32) { 0x5A.toByte() }
        val out = ByteArrayOutputStream()
        out.write(jpeg, 0, 2) // SOI
        out.write(0xFF)
        out.write(0xE1) // APP1
        out.write((payload.size + 2) shr 8)
        out.write((payload.size + 2) and 0xFF)
        out.write(payload)
        out.write(jpeg, 2, jpeg.size - 2)
        return out.toByteArray()
    }

    @Test
    fun `a page kept with trailing metadata still stages and copies byte for byte`() {
        val target = scratchTarget()
        val kept = withTrailer(ImportFixtures.image(width = 140, height = 100))
        assertArrayEquals("the import fast path keeps the page bytes", kept, ImageTools.normalizePage(kept))
        val source = File(app.cacheDir, "pr_mp_${UUID.randomUUID()}.jpg").apply { writeBytes(kept) }

        PageReplace.commit(PageReplace.stageCopy(target, source))

        assertArrayEquals("the trailer is part of the page, not dropped", kept, target.readBytes())
        source.delete()
    }

    @Test
    fun `an embedded thumbnail EOI does not authorize a truncated page`() {
        val target = scratchTarget()
        val full = withEmbeddedThumbnail(ImportFixtures.image(width = 120, height = 160))

        // A complete page that happens to embed a thumbnail JPEG is still valid...
        PageReplace.commit(PageReplace.stageBytes(target, full))
        assertArrayEquals(full, target.readBytes())

        // ...but the thumbnail's EOI must not mask a truncated main image.
        val truncated = full.copyOf(full.size - 32)
        val result = runCatching { PageReplace.stageBytes(target, truncated) }

        assertTrue("a truncated main image must not be staged", result.isFailure)
        assertArrayEquals("the committed page is untouched", full, target.readBytes())
        assertTrue(
            "no staging sidecar is left behind",
            target.parentFile!!.listFiles()!!.none { it.name.contains(target.name) && it.name.startsWith(".") }
        )
    }

    @Test
    fun `a jpeg missing only its EOI is refused`() {
        val target = scratchTarget()
        val before = target.readBytes()
        val full = ImportFixtures.image(width = 100, height = 120)

        val result = runCatching { PageReplace.stageBytes(target, full.copyOf(full.size - 2)) }

        assertTrue(result.isFailure)
        assertArrayEquals(before, target.readBytes())
    }

    @Test
    fun `a progressive jpeg with several scans is accepted`() {
        val target = scratchTarget()

        PageReplace.commit(PageReplace.stageBytes(target, PROGRESSIVE_JPEG))

        assertArrayEquals(PROGRESSIVE_JPEG, target.readBytes())
    }

    private companion object {
        // Pillow-generated solid blue 120x80 RGB, JPEG quality=95, progressive=True:
        // the same embedded fixture PageNormalizationTest uses (no Python runtime).
        val PROGRESSIVE_JPEG: ByteArray = android.util.Base64.decode(
            "/9j/4AAQSkZJRgABAQAAAQABAAD/2wBDAAIBAQEBAQIBAQECAgICAgQDAgICAgUEBAMEBgUGBgYFBgYGBwkIBgcJBwYGCAsI" +
                "CQoKCgoKBggLDAsKDAkKCgr/2wBDAQICAgICAgUDAwUKBwYHCgoKCgoKCgoKCgoKCgoKCgoKCgoKCgoKCgoKCgoKCgoKCgoK" +
                "CgoKCgoKCgoKCgoKCgr/wgARCABQAHgDASIAAhEBAxEB/8QAFQABAQAAAAAAAAAAAAAAAAAAAAj/xAAWAQEBAQAAAAAAAAAA" +
                "AAAAAAAABgj/2gAMAwEAAhADEAAAAY5G/pUAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAD//xAAUEAEAAAAAAAAAAAAA" +
                "AAAAAABw/9oACAEBAAEFAhb/xAAUEQEAAAAAAAAAAAAAAAAAAABQ/9oACAEDAQE/ASP/xAAUEQEAAAAAAAAAAAAAAAAAAABQ" +
                "/9oACAECAQE/ASP/xAAUEAEAAAAAAAAAAAAAAAAAAABw/9oACAEBAAY/Ahb/xAAUEAEAAAAAAAAAAAAAAAAAAABw/9oACAEB" +
                "AAE/IRb/2gAMAwEAAgADAAAAEAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAP/EABQRAQAAAAAAAAAAAAAAAAAAAFD/" +
                "2gAIAQMBAT8QI//EABQRAQAAAAAAAAAAAAAAAAAAAFD/2gAIAQIBAT8QI//EABQQAQAAAAAAAAAAAAAAAAAAAHD/2gAIAQEA" +
                "AT8QFv/Z",
            android.util.Base64.DEFAULT
        )
    }
}
