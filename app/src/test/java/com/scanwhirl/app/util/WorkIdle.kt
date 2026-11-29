package com.scanwhirl.app.util

import android.os.Looper
import com.scanwhirl.app.tools.ScanLauncher
import com.scanwhirl.app.ui.ScanReviewActivity
import com.scanwhirl.app.ui.backup.BackupActivity
import com.scanwhirl.app.ui.vault.VaultActivity
import com.scanwhirl.app.util.ShareUtils
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.withContext
import org.robolectric.Shadows.shadowOf
import java.util.concurrent.Executors

/**
 * Deterministic completion for the Vault and Backup screens' background work under Robolectric.
 *
 * `VaultActivity` derives keys (PBKDF2) on `Dispatchers.Default` and does file/provider work on
 * `Dispatchers.IO`; `BackupActivity` writes/restores archives on `Dispatchers.IO`; `BoundedCopy`
 * copies a picked file on its own `Dispatchers.IO`. All of them resume on Main. Idling only the
 * main looper is not a completion signal: a pool thread can finish just after `idle()` returns,
 * and its Main continuation then waits for the next main-loop turn. A wall-clock poll hides that
 * for a while and fails on a loaded, sharded runner (gates 46169225543, 46176605263).
 *
 * Install in `@Before` and [reset] in `@After`; the seams are process-wide.
 *
 * Two backgrounds, because the product has two and they differ:
 * - the Vault's key/file work runs on a [StandardTestDispatcher]: it is CPU work with no
 *   off-main requirement, so it can run on this thread, driven by the scheduler;
 * - the archive and copy work runs on ONE real worker thread
 *   (`Executors.newSingleThreadExecutor`, daemon). That is what `BoundedCopy`'s
 *   "must run off main" check demands, and a single thread gives [drain] an ordering to join:
 *   a barrier task submitted after the queued work has finished when it returns.
 *
 * [drain] alternates those three queues (worker, scheduler, main looper). It joins work; it does
 * not sleep, so a slower machine runs the same passes.
 */
@OptIn(ExperimentalCoroutinesApi::class)
object WorkIdle {

    private val scheduler = TestCoroutineScheduler()
    private val vaultWork: CoroutineDispatcher = StandardTestDispatcher(scheduler, "sw-test-vault-work")

    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "sw-test-background-work").apply { isDaemon = true }
    }
    private val backgroundWork: CoroutineDispatcher = executor.asCoroutineDispatcher()

    /**
     * Alternations, not a time budget. Each pass joins the worker, runs everything the test
     * scheduler has queued, and drains the main looper. The chains these tests drive finish in
     * two or three passes; the cap only stops a product loop that keeps reposting from hanging
     * the suite. It is a safety cap, not a completion guarantee for an arbitrary chain.
     */
    private const val PASSES = 8

    fun install() {
        VaultActivity.workDispatcherOverride = vaultWork
        BackupActivity.workDispatcherOverride = backgroundWork
        BoundedCopy.dispatcherOverride = backgroundWork
        // R09 F3's share copies already had this seam; pointing it at the same worker lets a share
        // test join the copy instead of polling for the chooser it posts.
        ShareUtils.shareCopyDispatcher = backgroundWork
        // The review screen's disk work (and its Focus decode executor) and ScanLauncher's
        // unfinished-scan lookup: the same idea, a worker drain() joins, so a test reads the state
        // after the work finished instead of polling for it (or for the sheet it raises).
        ScanReviewActivity.workDispatcherOverride = backgroundWork
        ScanReviewActivity.focusDecodeExecutorOverride = executor
        ScanLauncher.workDispatcherForTest = backgroundWork
    }

    fun reset() {
        VaultActivity.workDispatcherOverride = null
        BackupActivity.workDispatcherOverride = null
        BoundedCopy.dispatcherOverride = null
        ShareUtils.shareCopyDispatcher = kotlinx.coroutines.Dispatchers.IO
        ScanReviewActivity.workDispatcherOverride = null
        ScanReviewActivity.focusDecodeExecutorOverride = null
        ScanLauncher.workDispatcherForTest = null
    }

    /** Run the queued Vault, archive and copy work and the main looper to completion. */
    fun drain() {
        repeat(PASSES) {
            joinBackground()
            scheduler.advanceUntilIdle()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    /**
     * Waits for the single worker's queue to reach this point. An empty task is submitted behind
     * the archive write / copy / restore and we wait for it: a join on real work, not a sleep.
     */
    private fun joinBackground() {
        runBlocking { withContext(backgroundWork) { } }
    }

    /**
     * Drain, then report the condition. Call sites keep their strict assertion; this only
     * replaces "poll until it becomes true within 5-60 s" with "finish the work, then look".
     */
    fun await(condition: () -> Boolean): Boolean {
        drain()
        return condition()
    }
}
