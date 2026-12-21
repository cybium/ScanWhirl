package com.scanwhirl.app.store

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.util.ImportFixtures
import com.scanwhirl.app.util.PdfVerifier
import com.scanwhirl.app.util.Sha256
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.FileNotFoundException
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PageRepairHistoryTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val repo = ScanRepository(app)

    private fun clearerPhoto() = RepairPhotoFixture(app, width = 393, height = 302)

    @Test(timeout = 30_000)
    fun oneReplacementCanBeUndoneRedoneAndResumedBeforeASeparateExactCopy() = runBlocking {
        val id = DocFixtures.saved(repo, app, pages = 6, name = "Fictional assignment")
        val original = requireNotNull(repo.getDocument(id))
        val beforePages = original.pageFiles.map { Sha256.of(it) }
        val beforePdf = Sha256.of(original.authoritativePdf)
        val beforeIds = repo.listDocuments().map { it.id }.toSet()
        val photo = clearerPhoto()
        val token = photo.uri
        try {
            val plan = requireNotNull(repo.pageRepairTarget(id, 3))
            val replaced = repo.replaceDraftPage(plan, token)
            val after = repo.draftPages(id).map { Sha256.of(it) }
            assertEquals(3, replaced.index)
            assertEquals(plan.pageKey, replaced.pageKey)
            assertTrue(replaced.applied)
            assertNotEquals(beforePages[3], after[3])
            beforePages.indices.filter { it != 3 }.forEach { assertEquals(beforePages[it], after[it]) }
            assertEquals(replaced, repo.recentPageRepair())
            val restarted = ScanRepository(app)
            assertEquals(replaced, restarted.pageRepairStatus(id))
            val undone = restarted.setPageRepairApplied(id, plan.pageKey, applied = false, expectedOperationId = replaced.operationId)
            assertFalse(undone.applied)
            assertEquals(beforePages, restarted.draftPages(id).map { Sha256.of(it) })
            assertEquals(undone, ScanRepository(app).recentPageRepair())

            val fresh = ScanRepository(app)
            val redone = fresh.setPageRepairApplied(id, plan.pageKey, applied = true, expectedOperationId = undone.operationId)
            assertTrue(redone.applied)
            assertEquals(after, fresh.draftPages(id).map { Sha256.of(it) })
            val exact = requireNotNull(fresh.draftOf(id))
            val output = fresh.saveDraftAsNew(id, "Fictional assignment corrected",
                repairPin = PageRepairSavePin(requireNotNull(exact.generation), exact.revision))
            assertEquals(6, output.pageCount)
            assertEquals(after, output.pageFiles.map { Sha256.of(it) })
            PdfVerifier.verify(output.authoritativePdf, expectedPages = 6, expectedImages = output.pageFiles)
            assertEquals(beforePdf, Sha256.of(original.authoritativePdf))
            assertEquals(beforePages, original.pageFiles.map { Sha256.of(it) })
            assertEquals(beforeIds + output.id, fresh.listDocuments().map { it.id }.toSet())
            assertNull(fresh.pageRepairStatus(id))
        } finally {
            photo.close()
        }
    }

    @Test(timeout = 30_000)
    fun pickerReturnCannotReplaceAReorderedPageAndAnotherEditClosesOldRedo() = runBlocking {
        val id = DocFixtures.saved(repo, app, pages = 4, name = "Fictional worksheet")
        val before = requireNotNull(repo.getDocument(id)).pageFiles.map { Sha256.of(it) }
        val photo = clearerPhoto()
        val token = photo.uri
        try {
            val oldPicker = requireNotNull(repo.pageRepairTarget(id, 1))
            repo.draftMove(id, 0, 2)
            val moved = repo.draftPages(id).map { Sha256.of(it) }
            try {
                repo.replaceDraftPage(oldPicker, token)
                fail("A stale picker result must never remap to another index")
            } catch (_: DraftStore.DraftStale) { }
            assertEquals(moved, repo.draftPages(id).map { Sha256.of(it) })
            assertNull(repo.pageRepairStatus(id))
            val target = requireNotNull(repo.pageRepairTarget(id, 1))
            val replacement = repo.replaceDraftPage(target, token)
            val legacyUndo = requireNotNull(DraftStore(app.filesDir).undoOrganize(requireNotNull(repo.getDocument(id))))
            assertFalse(requireNotNull(legacyUndo.repair).applied)
            assertEquals(replacement.operationId, legacyUndo.repair?.operationId)
            val refreshed = requireNotNull(repo.pageRepairTarget(id, 1))
            val next = repo.replaceDraftPage(refreshed, token)
            assertNotEquals(replacement.operationId, next.operationId)
            try {
                repo.setPageRepairApplied(id, target.pageKey, false, replacement.operationId)
                fail("Undo must refer to the displayed replacement operation")
            } catch (_: DraftStore.DraftStale) { }
            assertTrue(requireNotNull(repo.pageRepairStatus(id)).applied)
            repo.draftMove(id, 0, 1)
            assertNull("A later edit is not the old repair action", ScanRepository(app).pageRepairStatus(id))
            assertTrue(requireNotNull(repo.draftOf(id)).copyOnly)
            try {
                repo.replaceWithDraft(id)
                fail("A later edit cannot restore the replace-original route")
            } catch (_: java.io.IOException) { }
            assertEquals(before, requireNotNull(repo.getDocument(id)).pageFiles.map { Sha256.of(it) })
        } finally {
            photo.close()
        }
    }

    @Test(timeout = 30_000)
    fun protectedAndUnprovenSourcesAreNotOfferedByTheNewRoute() = runBlocking {
        val locked = DocFixtures.locked(repo, app, pages = 2)
        val unproven = repo.createDocument("Generated fixture", listOf(ImportFixtures.image()))
        assertNull(repo.pageRepairTarget(locked, 0))
        assertNull(repo.pageRepairStatus(locked))
        assertNull(repo.pageRepairTarget(unproven.id, 0))
        assertNull(repo.recentPageRepair())
    }
}

/** Fictional gallery source that exercises ContentResolver and the actual JPEG decoder. */
internal class RepairPhotoFixture(context: Context, width: Int, height: Int) : AutoCloseable {
    val uri: Uri = Uri.parse("content://scanwhirl.test.repair/${UUID.randomUUID()}.jpg")
    private val resolver = shadowOf(context.contentResolver)

    init {
        val jpeg = ImportFixtures.image(width = width, height = height)
        // History can reopen the same URI after a rejected edit. Each provider open gets a fresh stream.
        resolver.registerInputStreamSupplier(uri) { jpeg.inputStream() }
    }

    override fun close() {
        // The shadow has no per-URI unregister. Replace only this fixture's supplier and release its bytes.
        resolver.registerInputStreamSupplier(uri) { throw FileNotFoundException("Fictional repair fixture is closed") }
    }
}
