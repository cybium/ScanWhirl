package com.scanwhirl.app.store

import com.scanwhirl.app.util.Durable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.IOException
import java.util.Collections
import java.util.UUID

/**
 * The one protocol for creating a user-visible file (or folder).
 *
 * Why this exists: every lane used to hand-roll "write it, then rename it", and the independent
 * reviews kept finding the same defects — cancel observed too early (so a cancelled job still
 * published), verification after the rename (so a bad file was already visible), a temp left
 * behind on failure, a group half-published, and stale temps surviving a process death.
 *
 * The protocol, in order:
 *  1. stage into a private sibling temp (`[TEMP_PREFIX]…` next to the destination);
 *  2. size-check the staged bytes and run the caller's verifier — BEFORE anything is visible;
 *  3. fsync the staged file/s (and its folders when it is a directory);
 *  4. `ensureActive()` immediately before the rename;
 *  5. atomic same-directory rename;
 *  6. fsync the destination's directory.
 *
 * The temp is removed on success, failure, cancellation and Error (try/finally). A process death
 * between 1 and 5 leaves only a prefixed temp, which [sweepForProcessStart] removes at the next
 * cold start. Because the rename is the last step, a crash can leave either no destination or the
 * complete verified destination — never a partial one.
 *
 * A group stages and verifies EVERY item before it renames the first one; if a later rename fails,
 * every destination already published by this call is removed again (when [Item.replace] is set,
 * the previous file is put back). Nothing is left published.
 *
 * Callers that create a user-visible file MUST use this object instead of `FileOutputStream` +
 * `renameTo`. `Durable.writeFile`/`Durable.atomicWrite` remain low-level writers for files that
 * are already inside a private staging folder (their `.tmp` naming and `beforeFileSync` seam are
 * pinned by existing safety tests); they are not a substitute for this publish protocol.
 */
object SafePublish {

    /** Every private temp this object creates starts with this marker (swept at process start). */
    const val TEMP_PREFIX = ".safepublish-"

    private const val TEMP_SUFFIX = ".tmp"
    private const val MAX_SWEEP_DEPTH = 8
    private const val MAX_SWEEP_ENTRIES = 20_000

    /** Typed failures: a caller can tell a bad output from a disk error or a conflict. */
    sealed class Failure(message: String, cause: Throwable? = null) : IOException(message, cause) {
        /** The destination already exists and this publish was not allowed to replace it. */
        class Conflict(message: String) : Failure(message)

        /** Writing, fsyncing or deleting the private temp failed. */
        class Stage(message: String, cause: Throwable? = null) : Failure(message, cause)

        /** The staged output did not match the promised size or the caller's verifier refused it. */
        class Verify(message: String, cause: Throwable? = null) : Failure(message, cause)

        /** The atomic rename (or the move-aside for a replace) failed. */
        class Rename(message: String, cause: Throwable? = null) : Failure(message, cause)

        /** A group could not be fully undone; published paths and backup paths are in the message. */
        class Rollback(message: String, cause: Throwable? = null) : Failure(message, cause)
    }

    /** One output in a [publishGroup] call. */
    class Item(
        val destination: File,
        /** Exact byte count of the staged output (file length, or total file bytes for a folder). */
        val expectedBytes: Long? = null,
        /** Lower bound when [expectedBytes] is null; 0 allows a legitimately empty file. */
        val minBytes: Long = 1L,
        /** Replace an existing destination, restoring it if the group rolls back. */
        val replace: Boolean = false,
        /** Runs on the staged temp before it becomes visible. Throw to refuse the publish. */
        val verify: (File) -> Unit = {},
        /** Writes the complete output at the given private temp path. */
        val write: suspend (File) -> Unit
    )

    /**
     * The blocking form, for an old synchronous producer (Office/ZIP writers) that cannot become
     * suspend without changing every caller. The commit check is [isCancelled] at exactly the
     * same boundary as the suspend form's `ensureActive()`.
     */
    class BlockingItem(
        val destination: File,
        val expectedBytes: Long? = null,
        val minBytes: Long = 1L,
        val replace: Boolean = false,
        val verify: (File) -> Unit = {},
        val write: (File) -> Unit
    )

    private class StageSpec(
        val destination: File,
        val expectedBytes: Long?,
        val minBytes: Long,
        val replace: Boolean,
        val verify: (File) -> Unit
    )

    private class Prepared(val spec: StageSpec, val temp: File)

    private class Swap(val destination: File, val backup: File?)

    internal enum class Phase {
        BEFORE_WRITE, AFTER_WRITE, BEFORE_VERIFY, AFTER_VERIFY,
        BEFORE_FSYNC, AFTER_FSYNC, BEFORE_RENAME, AFTER_RENAME
    }

    /** Test seam: runs at each stage. Production leaves it null. */
    @Volatile
    internal var probe: ((Phase, File) -> Unit)? = null

    /** Test seam: the rename primitive (a false return simulates a filesystem refusal). */
    @Volatile
    internal var renameSeam: (File, File) -> Boolean = { from, to -> from.renameTo(to) }

    /** Temps of publishes in flight in THIS process; a runtime sweep must not remove them. */
    private val liveTemps: MutableSet<String> = Collections.synchronizedSet(HashSet())

    internal fun resetForTests() {
        probe = null
        renameSeam = { from, to -> from.renameTo(to) }
        liveTemps.clear()
    }

    /**
     * Publishes one file or folder.
     *
     * @return [destination], now complete and visible.
     */
    suspend fun publishFile(
        destination: File,
        expectedBytes: Long? = null,
        minBytes: Long = 1L,
        replace: Boolean = false,
        verify: (File) -> Unit = {},
        write: suspend (File) -> Unit
    ): File {
        publishGroup(
            listOf(Item(destination, expectedBytes, minBytes, replace, verify, write))
        )
        return destination
    }

    /**
     * Publishes every item as one unit: all are staged and verified first; if any later step
     * fails or is cancelled, no destination from this call stays published.
     *
     * @return the destinations, in input order.
     */
    suspend fun publishGroup(items: List<Item>): List<File> {
        require(items.isNotEmpty()) { "Nothing to publish" }
        validateDestinations(items.map { it.destination })
        // ensureActive() is not suspend on a captured context, so the same commit loop can be
        // shared with the blocking form without re-reading the coroutine context in it.
        val context = currentCoroutineContext()
        return stageAndPublishSuspend(
            specs = items.map { StageSpec(it.destination, it.expectedBytes, it.minBytes, it.replace, it.verify) },
            writes = items.map { it.write },
            checkActive = { context.ensureActive() }
        )
    }

    /**
     * Publishes one file or folder from a synchronous producer.
     *
     * [isCancelled] is asked immediately before the rename, exactly where the suspend form calls
     * `ensureActive()`. The default observes thread interruption; a UI producer should pass its
     * own generation/lifecycle predicate.
     *
     * @return [destination], now complete and visible.
     */
    fun publishFileBlocking(
        destination: File,
        expectedBytes: Long? = null,
        minBytes: Long = 1L,
        replace: Boolean = false,
        isCancelled: () -> Boolean = { Thread.currentThread().isInterrupted },
        verify: (File) -> Unit = {},
        write: (File) -> Unit
    ): File {
        publishGroupBlocking(
            listOf(BlockingItem(destination, expectedBytes, minBytes, replace, verify, write)),
            isCancelled
        )
        return destination
    }

    /** The blocking form of [publishGroup], with the same all-or-nothing rollback. */
    fun publishGroupBlocking(
        items: List<BlockingItem>,
        isCancelled: () -> Boolean = { Thread.currentThread().isInterrupted }
    ): List<File> {
        require(items.isNotEmpty()) { "Nothing to publish" }
        validateDestinations(items.map { it.destination })
        val prepared = ArrayList<Prepared>(items.size)
        var primary: Throwable? = null
        val cancelled: () -> Unit = {
            if (isCancelled()) throw CancellationException("cancelled immediately before publish")
        }
        try {
            for (item in items) {
                cancelled()
                if (item.destination.exists() && (!item.replace || item.destination.isDirectory)) {
                    throw Failure.Conflict("${item.destination.name} already exists")
                }
                val spec = StageSpec(
                    item.destination, item.expectedBytes, item.minBytes, item.replace, item.verify
                )
                val temp = newTemp(item.destination)
                prepared += Prepared(spec, temp)
                liveTemps.add(canonical(temp))
                probe?.invoke(Phase.BEFORE_WRITE, temp)
                try {
                    item.write(temp)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Failure) {
                    throw e
                } catch (e: Exception) {
                    throw Failure.Stage("Could not stage ${item.destination.name}", e)
                }
                probe?.invoke(Phase.AFTER_WRITE, temp)
                finishStage(spec, temp)
            }
            cancelled()
            return publishPrepared(prepared, cancelled)
        } catch (t: Throwable) {
            primary = t
            throw t
        } finally {
            prepared.forEach { p ->
                liveTemps.remove(canonical(p.temp))
                try {
                    if (p.temp.exists() && !p.temp.deleteRecursively()) {
                        primary?.addSuppressed(
                            Failure.Stage("Could not remove the private temp ${p.temp.name}")
                        )
                    }
                } catch (t: Throwable) {
                    primary?.addSuppressed(t)
                }
            }
        }
    }

    private fun validateDestinations(destinations: List<File>) {
        destinations.forEach { destination ->
            require(destination.absoluteFile.parentFile != null) {
                "A publish destination needs a parent folder"
            }
        }
    }

    private suspend fun stageAndPublishSuspend(
        specs: List<StageSpec>,
        writes: List<suspend (File) -> Unit>,
        checkActive: () -> Unit
    ): List<File> {
        val prepared = ArrayList<Prepared>(specs.size)
        var primary: Throwable? = null
        try {
            for (index in specs.indices) {
                val spec = specs[index]
                checkActive()
                if (spec.destination.exists() && (!spec.replace || spec.destination.isDirectory)) {
                    throw Failure.Conflict("${spec.destination.name} already exists")
                }
                val temp = newTemp(spec.destination)
                prepared += Prepared(spec, temp)
                liveTemps.add(canonical(temp))
                stage(spec, writes[index], temp)
            }
            checkActive()
            return publishPrepared(prepared, checkActive)
        } catch (t: Throwable) {
            primary = t
            throw t
        } finally {
            prepared.forEach { p ->
                liveTemps.remove(canonical(p.temp))
                try {
                    if (p.temp.exists() && !p.temp.deleteRecursively()) {
                        primary?.addSuppressed(
                            Failure.Stage("Could not remove the private temp ${p.temp.name}")
                        )
                    }
                } catch (t: Throwable) {
                    primary?.addSuppressed(t)
                }
            }
        }
    }

    /**
     * Blocking producers pass a non-suspend write through this adapter. [stageAndPublish] only
     * needs a suspend lambda; invoking a plain lambda inside one is the bridge.
     */
    private suspend fun stage(spec: StageSpec, write: suspend (File) -> Unit, temp: File) {
        probe?.invoke(Phase.BEFORE_WRITE, temp)
        try {
            write(temp)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Failure) {
            throw e
        } catch (e: Exception) {
            throw Failure.Stage("Could not stage ${spec.destination.name}", e)
        }
        probe?.invoke(Phase.AFTER_WRITE, temp)
        finishStage(spec, temp)
    }

    private fun finishStage(spec: StageSpec, temp: File) {
        // The size/verify gate is here, while the bytes are still private. It is never run after
        // the rename: a file that fails verification must not become visible even for an instant.
        if (!temp.exists()) throw Failure.Verify("Nothing was staged for ${spec.destination.name}")
        val size = sizeOf(temp)
        spec.expectedBytes?.let { expected ->
            if (size != expected) {
                throw Failure.Verify(
                    "${spec.destination.name} is $size bytes, expected $expected"
                )
            }
        }
        if (size < spec.minBytes) {
            throw Failure.Verify("${spec.destination.name} is only $size bytes")
        }
        probe?.invoke(Phase.BEFORE_VERIFY, temp)
        try {
            spec.verify(temp)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Failure) {
            throw e
        } catch (e: Exception) {
            throw Failure.Verify("Verification failed for ${spec.destination.name}", e)
        }
        probe?.invoke(Phase.AFTER_VERIFY, temp)

        probe?.invoke(Phase.BEFORE_FSYNC, temp)
        try {
            syncStaged(temp)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Failure) {
            throw e
        } catch (e: Exception) {
            throw Failure.Stage("Could not sync ${spec.destination.name}", e)
        }
        probe?.invoke(Phase.AFTER_FSYNC, temp)
    }

    private fun publishPrepared(prepared: List<Prepared>, checkActive: () -> Unit): List<File> {
        val swapped = ArrayList<Swap>(prepared.size)
        try {
            for (p in prepared) {
                // The last cancellation observation before the irreversible step. This is the
                // check the J2 review found missing: verification/meta work must never run
                // between it and the rename.
                checkActive()
                probe?.invoke(Phase.BEFORE_RENAME, p.temp)
                val destination = p.spec.destination
                if (destination.isDirectory) {
                    throw Failure.Conflict("${destination.name} already exists")
                }
                val backup = if (p.spec.replace && destination.exists()) {
                    moveAside(destination)
                } else {
                    null
                }
                if (!renameSeam(p.temp, p.spec.destination)) {
                    if (backup != null && !backup.renameTo(p.spec.destination)) {
                        throw Failure.Rollback(
                            "Could not restore ${p.spec.destination.name}; its previous copy is " +
                                "at ${backup.absolutePath}"
                        )
                    }
                    throw Failure.Rename("Could not publish ${p.spec.destination.name}")
                }
                swapped += Swap(p.spec.destination, backup)
                probe?.invoke(Phase.AFTER_RENAME, p.spec.destination)
                p.spec.destination.parentFile?.let { Durable.syncDir(it) }
            }
        } catch (t: Throwable) {
            val problems = rollback(swapped)
            if (problems.isNotEmpty()) {
                val failure = Failure.Rollback(
                    "Could not fully undo the publish; check " +
                        swapped.joinToString(", ") { it.destination.name },
                    t
                )
                problems.forEach { failure.addSuppressed(it) }
                throw failure
            }
            throw t
        }
        // Success: the old copies of replaced destinations are no longer needed.
        swapped.forEach { swap ->
            swap.backup?.let { runCatching { it.deleteRecursively() } }
            swap.destination.parentFile?.let { Durable.syncDir(it) }
        }
        return prepared.map { it.spec.destination }
    }

    private fun moveAside(destination: File): File {
        val backup = File(
            destination.absoluteFile.parentFile,
            "$TEMP_PREFIX${token()}$TEMP_SUFFIX"
        )
        if (!renameSeam(destination, backup)) {
            throw Failure.Rename("Could not move ${destination.name} aside")
        }
        return backup
    }

    private fun rollback(swapped: List<Swap>): List<Throwable> {
        val problems = ArrayList<Throwable>()
        for (swap in swapped.asReversed()) {
            try {
                if (swap.destination.exists() && !swap.destination.deleteRecursively()) {
                    problems += IOException("Could not remove ${swap.destination.absolutePath}")
                    continue // never replace a file we could not remove
                }
                if (swap.backup != null && !swap.backup.renameTo(swap.destination)) {
                    problems += IOException(
                        "Could not restore ${swap.destination.absolutePath} from " +
                            swap.backup.absolutePath
                    )
                }
                swap.destination.parentFile?.let { Durable.syncDir(it) }
            } catch (t: Throwable) {
                problems += t
            }
        }
        return problems
    }

    private fun newTemp(destination: File): File {
        val parent = destination.absoluteFile.parentFile
            ?: throw Failure.Stage("No folder for ${destination.name}")
        if (!parent.isDirectory && !parent.mkdirs() && !parent.isDirectory) {
            throw Failure.Stage("Could not create the folder for ${destination.name}")
        }
        repeat(8) {
            val candidate = File(parent, "$TEMP_PREFIX${token()}$TEMP_SUFFIX")
            if (!candidate.exists()) return candidate
        }
        throw Failure.Stage("Could not reserve a private temp for ${destination.name}")
    }

    private fun token(): String = UUID.randomUUID().toString().replace("-", "").take(16)

    private fun canonical(file: File): String =
        runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)

    private fun sizeOf(tree: File): Long {
        if (tree.isFile) return tree.length()
        if (!tree.isDirectory) throw Failure.Verify("Nothing was staged at ${tree.name}")
        var total = 0L
        var seen = 0
        tree.walkTopDown().forEach { node ->
            if (++seen > MAX_SWEEP_ENTRIES) {
                throw Failure.Verify("Too many files staged for ${tree.name}")
            }
            if (node.isFile) total += node.length()
        }
        return total
    }

    private fun syncStaged(tree: File) {
        if (tree.isFile) {
            Durable.syncFile(tree)
            return
        }
        if (!tree.isDirectory) throw Failure.Verify("Nothing was staged at ${tree.name}")
        val files = ArrayList<File>()
        val dirs = ArrayList<File>()
        var seen = 0
        tree.walkTopDown().forEach { node ->
            if (++seen > MAX_SWEEP_ENTRIES) {
                throw Failure.Stage("Too many files to sync for ${tree.name}")
            }
            if (node.isFile) files += node else if (node.isDirectory) dirs += node
        }
        files.forEach { Durable.syncFile(it) }
        dirs.asReversed().forEach { Durable.syncDir(it) }
    }

    /**
     * Removes private temps left by a process that died before its `finally` could run.
     * Scans the app's own roots only (bounded depth and entry count, no symlinks followed),
     * and never removes a temp an operation in this process is still using.
     *
     * @return how many temp entries were removed.
     */
    fun sweepForProcessStart(context: android.content.Context): Int {
        val app = context.applicationContext
        val files = app.filesDir
        // The app cache plus every app-private tree a user-visible file can be published into.
        // Skipping the page-heavy engine/vault/trash trees keeps the cold start bounded; those
        // trees are only ever written through their own staging folders, not by this protocol.
        val roots = mutableListOf(app.cacheDir)
        listOf(
            "documents", "stamps", "signatures", "exports", "op_staging",
            "digital_staging_v1", "digital_documents_v1", "digital_drafts_v1",
            "drafts", "import_discard"
        ).forEach { roots += File(files, it) }
        return sweepStaleTemps(roots)
    }

    /** [sweepForProcessStart] for an explicit set of roots (tests and non-Android callers). */
    fun sweepStaleTemps(roots: Collection<File>): Int {
        var removed = 0
        val visited = intArrayOf(0)
        roots.forEach { root ->
            if (!root.exists()) return@forEach
            removed += sweepTree(root, 0, visited)
        }
        return removed
    }

    private fun sweepTree(node: File, depth: Int, visited: IntArray): Int {
        if (depth > MAX_SWEEP_DEPTH || visited[0] >= MAX_SWEEP_ENTRIES) return 0
        val canonicalNode = runCatching { node.canonicalFile }.getOrNull() ?: return 0
        val children = node.listFiles() ?: return 0
        var removed = 0
        for (child in children) {
            if (++visited[0] > MAX_SWEEP_ENTRIES) break
            val canonicalChild = runCatching { child.canonicalFile }.getOrNull() ?: continue
            // Never follow a link: a temp must be a direct child of the folder we are scanning.
            if (canonicalChild.parentFile != canonicalNode) continue
            if (child.name.startsWith(TEMP_PREFIX)) {
                if (canonicalChild.path !in liveTemps) {
                    val gone = try {
                        child.deleteRecursively()
                    } catch (_: Exception) {
                        false
                    }
                    if (gone) removed++
                }
                continue
            }
            if (child.isDirectory) removed += sweepTree(child, depth + 1, visited)
        }
        return removed
    }
}
