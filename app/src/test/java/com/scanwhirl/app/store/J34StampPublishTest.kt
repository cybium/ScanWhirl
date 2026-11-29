package com.scanwhirl.app.store

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.util.PageStamp
import com.scanwhirl.app.util.PdfEncryptor
import com.scanwhirl.app.util.PdfProtection
import com.scanwhirl.app.util.ResetDialogShadowsRule
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * S1: the redacted copy must never become visible before its burn-in, PDF regeneration and
 * verification finish. A failure (or process death) at ANY staged step leaves no library copy;
 * only the verified, sealed folder is renamed into the library.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class J34StampPublishTest {
    @get:Rule val dialogs = ResetDialogShadowsRule()
    private val app: Application get() = ApplicationProvider.getApplicationContext()
    private val repo get() = ScanRepository(app)

    private fun edits() = listOf(
        PageStamp.PageEdits(0, listOf(PageStamp.Mark.Redact(PageStamp.Box(0f, 0f, 1f, 0.2f))))
    )

    @After fun resetFaults() = OpFaults.reset()

    @Test
    fun `a failure at any staged step publishes nothing and leaves no residue`() = runBlocking {
        val steps = listOf(
            "op:staged", "stamp:page:0", "stamp:burn:0", "stamp:prepared",
            "op:pdf", "op:meta", "op:verified", "op:before_rename"
        )
        for (step in steps) {
            val id = DocFixtures.saved(repo, app, pages = 1, name = "Source $step")
            val before = repo.listDocuments().map { it.name }.toSet()
            OpFaults.hook = { at -> if (at == step) throw IllegalStateException("injected $step") }
            val failed = runCatching {
                repo.stampDocument(id, edits(), "Hidden $step")
            }.isFailure
            OpFaults.reset()
            assertTrue("$step must fail the write", failed)
            assertEquals(
                "$step must not publish a copy",
                before, repo.listDocuments().map { it.name }.toSet()
            )
            OpStaging.sweep(app.filesDir)
            assertEquals(
                "$step must leave no staging residue",
                0, OpStaging.root(app.filesDir).listFiles()?.size ?: 0
            )
        }
    }

    @Test
    fun `a death during the burn leaves no source pixels in staging`() = runBlocking {
        val id = DocFixtures.saved(repo, app, pages = 2, name = "Kill during burn")
        val source = repo.getDocument(id)!!
        val affected = source.pageFiles.first().readBytes()
        val edits = listOf(
            PageStamp.PageEdits(0, listOf(PageStamp.Mark.Redact(PageStamp.Box(0f, 0f, 1f, 0.2f))))
        )
        OpFaults.hook = { at ->
            if (at == "stamp:burn:0") throw SimulatedProcessDeath("killed during burn")
        }
        val cacheBefore = app.cacheDir.walkTopDown().filter { it.isFile }.toSet()
        assertTrue(runCatching { repo.stampDocument(id, edits, "Never published") }.isFailure)
        OpFaults.reset()
        fun leaks(root: java.io.File): Int = root.walkTopDown().filter { it.isFile }
            .count { runCatching { it.readBytes().contentEquals(affected) }.getOrDefault(false) }
        assertEquals("no affected source bytes in staging before recovery",
            0, leaks(OpStaging.root(app.filesDir)))
        val newCacheLeaks = app.cacheDir.walkTopDown()
            .filter { it.isFile && it !in cacheBefore }
            .count { runCatching { it.readBytes().contentEquals(affected) }.getOrDefault(false) }
        assertEquals("no affected source bytes newly cached", 0, newCacheLeaks)
        // The next start removes the staging residue; the library still has only the source.
        val live = OpStaging::class.java.getDeclaredField("live").apply { isAccessible = true }
        (live.get(OpStaging) as MutableSet<*>).clear()
        OpStaging.sweep(app.filesDir)
        assertEquals(0, OpStaging.root(app.filesDir).listFiles()?.size ?: 0)
        assertEquals(1, repo.listDocuments().size)
    }

    @Test
    fun `a process death before publish leaves no visible copy and is swept`() = runBlocking {
        val id = DocFixtures.saved(repo, app, pages = 1, name = "Killed source")
        val before = repo.listDocuments().map { it.name }.toSet()
        OpFaults.hook = { at ->
            if (at == "op:verified") throw SimulatedProcessDeath("killed before publish")
        }
        val failed = runCatching {
            repo.stampDocument(id, edits(), "Never published")
        }.isFailure
        OpFaults.reset()
        assertTrue(failed)
        assertEquals(before, repo.listDocuments().map { it.name }.toSet())
        // A real process death loses the in-memory live set; emulate the next start, then sweep.
        val live = OpStaging::class.java.getDeclaredField("live").apply { isAccessible = true }
        (live.get(OpStaging) as MutableSet<*>).clear()
        OpStaging.sweep(app.filesDir)
        assertEquals(0, OpStaging.root(app.filesDir).listFiles()?.size ?: 0)
    }

    @Test
    fun `the published copy is verified before it appears and hides the strip`() = runBlocking {
        val id = DocFixtures.saved(repo, app, pages = 1, name = "Verified source")
        val name = "Verified hidden copy"
        val copy = repo.stampDocument(id, edits(), name)
        assertTrue("the verified copy is visible", repo.listDocuments().any { it.id == copy.id })
        assertFalse(
            "the published PDF carries no readable text layer",
            copy.pdfFile.readBytes().toString(Charsets.ISO_8859_1).contains("/ActualText")
        )
        assertTrue("no staging residue after a successful publish",
            OpStaging.root(app.filesDir).listFiles().orEmpty().isEmpty())
    }

    @Test
    fun `an encrypted PDF without its lock record is refused and publishes nothing`() = runBlocking {
        val id = DocFixtures.saved(repo, app, pages = 1, name = "Encrypted, no lock")
        val source = repo.getDocument(id)!!
        val dir = source.pdfFile.parentFile!!
        val plain = source.pdfFile
        val enc = java.io.File(dir, "encrypted.tmp")
        PdfEncryptor.encrypt(plain, enc, "delta1234")
        java.nio.file.Files.move(
            enc.toPath(), plain.toPath(),
            java.nio.file.StandardCopyOption.REPLACE_EXISTING
        )
        java.io.File(dir, PdfProtection.LOCK_FILE).delete()
        assertEquals("the source bytes are encrypted but have no lock record",
            PdfProtection.State.UNKNOWN_PASSWORD, PdfProtection.state(dir))
        val before = repo.listDocuments(includeVaulted = true).map { it.name }.toSet()
        val refused = runCatching {
            repo.stampDocument(
                id,
                listOf(PageStamp.PageEdits(0,
                    listOf(PageStamp.Mark.Redact(PageStamp.Box(0f, 0f, 1f, 0.2f))))),
                "Plaintext derivative"
            )
        }
        assertTrue("an encrypted source without locked.meta is refused", refused.isFailure)
        assertEquals("nothing is published", before,
            repo.listDocuments(includeVaulted = true).map { it.name }.toSet())
    }
}
