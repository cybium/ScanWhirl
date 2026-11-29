package com.scanwhirl.app.store

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.model.ContentKind
import com.scanwhirl.app.model.ScanDocument
import com.scanwhirl.app.util.Durable
import com.scanwhirl.app.util.PdfProtection
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * The export gate is one matrix: every route refuses every unsafe document state.
 * The success control exists so a refactor that refuses everything cannot pass.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class ExportAuthorizationMatrixTest {

    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private val repo get() = ScanRepository(app)

    @Before fun cleanStaging() {
        File(app.filesDir, OpStaging.DIR).deleteRecursively()
        Faults.resetAll()
    }

    @After fun tearDown() {
        File(app.filesDir, OpStaging.DIR).deleteRecursively()
        Faults.resetAll()
    }

    private fun saved(name: String = "Export matrix"): ScanDocument =
        requireNotNull(repo.getDocument(DocFixtures.saved(repo, app, pages = 2, name = name)))

    private fun locked(): ScanDocument =
        requireNotNull(repo.getDocument(DocFixtures.locked(repo, app, password = "1234", pages = 2)))

    private fun vaulted(): ScanDocument {
        val doc = saved("Vault matrix")
        repo.setVaulted(doc.id, true)
        return requireNotNull(repo.getDocument(doc.id))
    }

    private fun pending(): ScanDocument {
        val doc = saved("Pending matrix")
        val work = File(app.filesDir, "${OpStaging.DIR}/pending-matrix").apply { mkdirs() }
        File(work, ".unlock").writeText(
            "scanwhirl-unlock-v1\nid=${doc.id}\nold=x\npdf=${"a".repeat(64)}\nnewPdf=${"b".repeat(64)}\n"
        )
        return doc
    }

    private fun needsRepair(): ScanDocument {
        val doc = saved("Repair matrix")
        Durable.atomicWriteText(File(doc.pdfFile.parentFile, PdfProtection.LOCK_FILE), "record")
        return requireNotNull(repo.getDocument(doc.id))
    }

    private fun unknownPassword(): ScanDocument {
        val doc = locked()
        assertTrue(File(doc.pdfFile.parentFile, PdfProtection.LOCK_FILE).delete())
        return requireNotNull(repo.getDocument(doc.id))
    }

    private fun unreadable(): ScanDocument {
        val doc = saved("Unreadable matrix")
        assertTrue(doc.pdfFile.delete())
        doc.pageFiles.forEach { it.delete() }
        // The snapshot still names the now-missing members; the gate must not trust it.
        return doc
    }

    private fun unverifiable(): ScanDocument {
        val doc = saved("Unverifiable matrix")
        return doc.copy(
            contentKind = ContentKind.DIGITAL,
            contentGeneration = null,
            contentSha256 = null
        )
    }

    private fun stale(): Pair<ScanDocument, ScanDocument> {
        val doc = saved("Stale matrix")
        val meta = File(doc.pdfFile.parentFile, "meta.txt")
        meta.appendText("\n")
        meta.setLastModified(doc.revision + 10_000L)
        return doc to requireNotNull(repo.getDocument(doc.id))
    }

    @Test
    fun `every route refuses every unsafe state`() {
        val unsafe = linkedMapOf(
            "vaulted" to vaulted(),
            "pending" to pending(),
            "needs repair" to needsRepair(),
            "unknown password" to unknownPassword(),
            "unreadable" to unreadable(),
            "unverifiable" to unverifiable()
        )
        for ((label, doc) in unsafe) {
            for (route in ExportAuthorization.Route.values()) {
                val decision = ExportAuthorization.authorize(
                    doc, doc.revision, route, doc.pageFiles
                )
                assertTrue(
                    "$label must refuse $route, was $decision",
                    decision is ExportAuthorization.Decision.Refused
                )
            }
        }
        val (old, _) = stale()
        for (route in ExportAuthorization.Route.values()) {
            val decision = ExportAuthorization.authorize(old, old.revision, route, old.pageFiles)
            assertTrue("a stale revision must refuse $route", decision is ExportAuthorization.Decision.Refused)
            assertEquals(
                ExportAuthorization.Refusal.STALE_REVISION,
                (decision as ExportAuthorization.Decision.Refused).reason
            )
        }
    }

    @Test
    fun `a protected pdf is allowed only as whole verified encrypted bytes`() {
        val doc = locked()
        for (route in ExportAuthorization.Route.values()) {
            val decision = ExportAuthorization.authorize(doc, doc.revision, route, doc.pageFiles)
            if (route.wholePdf) {
                val proof = (decision as ExportAuthorization.Decision.Allowed).proof
                    as ExportAuthorization.Proof.Pdf
                assertTrue("$route must be marked encrypted", proof.encrypted)
                assertTrue("$route must carry a complete AESV3 envelope", PdfEncryptionProof.verify(proof.file))
                assertEquals(doc.pdfFile.length(), proof.size)
                assertTrue(proof.sha256.matches(Regex("[0-9a-f]{64}")))
            } else {
                val refused = decision as ExportAuthorization.Decision.Refused
                assertEquals("$route must refuse plaintext from a locked document",
                    ExportAuthorization.Refusal.LOCKED, refused.reason)
            }
        }
    }

    @Test
    fun `an ordinary document allows every route`() {
        val doc = saved("Ordinary matrix")
        for (route in ExportAuthorization.Route.values()) {
            val decision = ExportAuthorization.authorize(doc, doc.revision, route, doc.pageFiles)
            assertTrue("$route must allow an ordinary document, was $decision",
                decision is ExportAuthorization.Decision.Allowed)
            val allowed = decision as ExportAuthorization.Decision.Allowed
            when (route) {
                ExportAuthorization.Route.SELECTED_PAGES,
                ExportAuthorization.Route.EXPORT_DERIVED ->
                    assertTrue(allowed.proof is ExportAuthorization.Proof.Images)
                ExportAuthorization.Route.OCR_TEXT,
                ExportAuthorization.Route.CLIPBOARD ->
                    assertTrue(allowed.proof is ExportAuthorization.Proof.Text)
                else -> {
                    val proof = allowed.proof as ExportAuthorization.Proof.Pdf
                    assertFalse("a plain document is not encrypted", proof.encrypted)
                }
            }
        }
    }

    @Test
    fun `a stale snapshot refuses after the document changes`() {
        val (old, fresh) = stale()
        assertTrue(fresh.revision > old.revision)
        val decision = ExportAuthorization.authorize(
            old, old.revision, ExportAuthorization.Route.SHARE, old.pageFiles
        )
        assertEquals(
            ExportAuthorization.Refusal.STALE_REVISION,
            (decision as ExportAuthorization.Decision.Refused).reason
        )
        val current = ExportAuthorization.authorize(
            fresh, fresh.revision, ExportAuthorization.Route.SHARE
        )
        assertTrue(current is ExportAuthorization.Decision.Allowed)
    }
}
