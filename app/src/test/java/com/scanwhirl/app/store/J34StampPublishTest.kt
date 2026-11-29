package com.scanwhirl.app.store

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.util.PageStamp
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
}
