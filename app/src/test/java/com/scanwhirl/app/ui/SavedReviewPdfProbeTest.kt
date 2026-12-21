package com.scanwhirl.app.ui

import com.scanwhirl.app.model.ScanDocument
import com.scanwhirl.app.store.ScanRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class SavedReviewPdfProbeTest {
    private fun snapshot(revision: Long): ScanRepository.DraftState {
        val doc = ScanDocument("same-committed-scan", "Synthetic paper", 1, 2, File("scan.pdf"),
            listOf(File("a.jpg"), File("b.jpg")), revision = revision)
        return ScanRepository.DraftState(doc, doc.pageFiles, null)
    }

    @Test fun staleSnapshotRebindsTheWholeSameIdAndARefusalDoesNotRetry() = runBlocking {
        var reads = 0
        val earlier = snapshot(20)
        val afterOcr = snapshot(21)
        val visible = resolveSavedReviewSnapshot(
            { reads++; if (reads == 1) earlier else afterOcr }
        ) {
            if (it === earlier) SavedReviewPdfProbe.Stale
            else SavedReviewPdfProbe.Ready(requireNotNull(it.document))
        }
        assertEquals(2, reads)
        assertSame(afterOcr, visible.state)
        assertSame(afterOcr.document, visible.authorized)
        reads = 0
        val refused = resolveSavedReviewSnapshot({ reads++; afterOcr }) { SavedReviewPdfProbe.Unavailable }
        assertEquals(1, reads)
        assertNull(refused.authorized)
    }

    @Test fun continuousRevisionChangeFailsClosedWithoutPollingForever() = runBlocking {
        var reads = 0
        val bound = resolveSavedReviewSnapshot({ snapshot((++reads).toLong()) }) { SavedReviewPdfProbe.Stale }
        assertEquals(3, reads)
        assertEquals(3L, bound.state.document?.revision)
        assertNull(bound.authorized)
    }
}
