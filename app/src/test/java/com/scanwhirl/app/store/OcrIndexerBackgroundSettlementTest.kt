package com.scanwhirl.app.store

import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.model.OcrPage
import com.scanwhirl.app.util.OcrEngine
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class OcrIndexerBackgroundSettlementTest {
    private val repo = ScanRepository(ApplicationProvider.getApplicationContext())

    private fun fixture(id: String): String {
        File(repo.docsDir, id).apply {
            mkdirs()
            File(this, "meta.txt").writeText("Fictional scan\n1\nOther\n")
            File(this, "scan.pdf").writeBytes(byteArrayOf(1))
            File(this, "page_000.jpg").writeBytes(byteArrayOf(1, 2, 3))
        }
        return id
    }

    @Test(timeout = 20_000)
    fun waitsForAfterIndexedAndDoesNotReleaseBetweenQueuedPasses() = runBlocking {
        val id = fixture("settle-reviewed")
        val unrelated = fixture("settle-unrelated")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val callbacks = AtomicInteger()
        val firstEntered = CompletableDeferred<Unit>()
        val firstRelease = CompletableDeferred<Unit>()
        val followupEntered = CompletableDeferred<Unit>()
        val followupRelease = CompletableDeferred<Unit>()
        try {
            val indexer = OcrIndexer(repo, scope,
                recognize = { OcrEngine.OcrResult("fictional", OcrPage(0, 0, emptyList())) },
                afterIndexed = { completed ->
                    assertEquals(id, completed)
                    when (callbacks.incrementAndGet()) {
                        1 -> {
                            firstEntered.complete(Unit)
                            firstRelease.await()
                        }
                        2 -> {
                            followupEntered.complete(Unit)
                            followupRelease.await()
                        }
                        else -> error("Unexpected extra OCR pass")
                    }
                }
            )
            indexer.enqueue(id)
            withTimeout(5_000) { firstEntered.await() }
            assertNull("the public progress UI is already idle", indexer.state.value.docId)
            assertTrue("callback work remains in flight", indexer.isBackgroundIndexQueued(id))
            assertFalse(indexer.isBackgroundIndexQueued(unrelated))
            withTimeout(2_000) { indexer.awaitBackgroundIndexSettled(unrelated) }

            val wait = async(start = CoroutineStart.UNDISPATCHED) {
                indexer.awaitBackgroundIndexSettled(id)
            }
            try {
                assertFalse(wait.isCompleted)
                indexer.enqueue(id)
                firstRelease.complete(Unit)
                withTimeout(5_000) { followupEntered.await() }
                yield()
                assertTrue("the queued callback still owns this handoff", indexer.isBackgroundIndexQueued(id))
                assertFalse("a requeue cannot expose an idle gap", wait.isCompleted)

                followupRelease.complete(Unit)
                withTimeout(5_000) { wait.await() }
                assertEquals(2, callbacks.get())
                assertFalse(indexer.isBackgroundIndexQueued(id))
            } finally {
                wait.cancel()
            }
        } finally {
            scope.cancel()
        }
    }

    @Test(timeout = 8_000)
    fun pendingMarkerWithoutARunningBackgroundQueueDoesNotBlock() = runBlocking {
        val id = fixture("settle-manual")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val indexer = OcrIndexer(repo, scope, autoRun = false)
            indexer.enqueue(id)
            assertTrue("durable marker is not a worker", repo.ocrStore.isPending(id))
            assertFalse(indexer.isBackgroundIndexQueued(id))
            withTimeout(2_000) { indexer.awaitBackgroundIndexSettled(id) }
            assertTrue("settlement observation cannot consume retry bookkeeping", repo.ocrStore.isPending(id))
        } finally {
            scope.cancel()
        }
    }
}
