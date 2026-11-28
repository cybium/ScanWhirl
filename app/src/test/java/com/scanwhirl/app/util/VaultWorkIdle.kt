package com.scanwhirl.app.util

import android.os.Looper
import com.scanwhirl.app.ui.vault.VaultActivity
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import org.robolectric.Shadows.shadowOf

/**
 * Deterministic completion for the Vault screen's background work under Robolectric.
 *
 * [VaultActivity] derives keys (PBKDF2) on `Dispatchers.Default` and writes files on
 * `Dispatchers.IO`, then resumes its `lifecycleScope` on Main. Idling only the main looper is not
 * a completion signal: a pool thread can finish just after `idle()` returns and its Main
 * continuation then waits for the next main-loop turn. A wall-clock poll hides that for a while
 * and fails outright on a loaded, sharded runner (gate 46169225543: setup took 8-23 s on 2 forks).
 *
 * Installing this replaces those two pools, through the screen's [VaultActivity.workDispatcherOverride]
 * seam, with one test dispatcher on one [TestCoroutineScheduler]. [drain] then runs the whole
 * queued chain — derivation, the Main continuation, its render — on this thread, alternating with
 * the Robolectric main looper for anything posted there. Idle work is a *drained queue*, not
 * elapsed time: a slower machine runs the same passes, never more polls.
 *
 * Install in `@Before` and [reset] in `@After`; the seam is process-wide.
 */
@OptIn(ExperimentalCoroutinesApi::class)
object VaultWorkIdle {

    private val scheduler = TestCoroutineScheduler()
    private val dispatcher: CoroutineDispatcher = StandardTestDispatcher(scheduler, "vault-work")

    /**
     * Alternations, not a time budget. The queued chain is finite and each pass runs every task
     * that is ready; extra passes are no-ops. It is a safety cap so a product loop that keeps
     * reposting can never hang a test.
     */
    private const val PASSES = 8

    fun install() {
        VaultActivity.workDispatcherOverride = dispatcher
    }

    fun reset() {
        VaultActivity.workDispatcherOverride = null
    }

    /** Run the Vault's queued background work and the main looper to completion. */
    fun drain() {
        repeat(PASSES) {
            scheduler.advanceUntilIdle()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    /**
     * Drain, then report the condition. Call sites keep their strict assertion; this only
     * replaces "poll until it becomes true within 5 s" with "finish the work, then look".
     */
    fun await(condition: () -> Boolean): Boolean {
        drain()
        return condition()
    }
}
