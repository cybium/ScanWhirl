package com.scanwhirl.app.store

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.util.Durable
import com.scanwhirl.app.util.PrivacySweep
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

/**
 * Harm tests for the one publish protocol:
 *  - a cancel or process death at ANY stage publishes nothing and leaves no private temp
 *    (the J2 "cancel says nothing happened while a copy was published" defect);
 *  - a failed size/verify gate never becomes visible (the W7b-7 "size check after the rename" defect);
 *  - a group publishes all or nothing (the J3/J4 "publish the copy before the burn-in" class);
 *  - a prefix-scoped start sweep reclaims what a real process death leaves.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class SafePublishTest {

    private lateinit var app: Application
    private lateinit var root: File

    private class SimulatedProcessDeath : Error("simulated process death")

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        root = File(app.cacheDir, "safe-publish-${System.nanoTime()}").apply { mkdirs() }
        SafePublish.resetForTests()
        Durable.resetForTests()
        Durable.dirSyncer = { true }
    }

    @After
    fun tearDown() {
        SafePublish.resetForTests()
        Durable.resetForTests()
        root.deleteRecursively()
    }

    private fun temps(): List<File> =
        root.listFiles().orEmpty().filter { it.name.startsWith(SafePublish.TEMP_PREFIX) }

    private suspend fun publishBytes(dest: File, bytes: ByteArray): Result<File> = runCatching {
        SafePublish.publishFile(dest) { temp -> temp.writeBytes(bytes) }
    }

    @Test
    fun `a verified file is published whole and leaves no private temp`() = runTest {
        val dest = File(root, "output.pdf")
        val bytes = "complete verified output".toByteArray()

        SafePublish.publishFile(dest, expectedBytes = bytes.size.toLong()) { temp ->
            temp.writeBytes(bytes)
        }

        assertArrayEquals("the destination is the staged bytes", bytes, dest.readBytes())
        assertTrue("no private temp survives a publish", temps().isEmpty())
    }

    @Test
    fun `a verifier refusal publishes nothing and leaves no private temp`() = runTest {
        val dest = File(root, "refused.pdf")

        val failure = runCatching {
            SafePublish.publishFile(
                dest,
                verify = { throw IOException("fictional verifier refusal") }
            ) { temp -> temp.writeText("not acceptable") }
        }.exceptionOrNull()

        assertTrue("the error is typed Verify", failure is SafePublish.Failure.Verify)
        assertFalse("nothing became visible", dest.exists())
        assertTrue("no private temp survives a verify failure", temps().isEmpty())
    }

    @Test
    fun `a disk error while staging is reported as a typed Stage failure`() = runTest {
        val dest = File(root, "disk-error.pdf")

        val failure = runCatching {
            SafePublish.publishFile(dest) { temp ->
                temp.writeText("partial")
                throw IOException("fictional full disk")
            }
        }.exceptionOrNull()

        assertTrue("the error names the stage", failure is SafePublish.Failure.Stage)
        assertFalse(dest.exists())
        assertTrue("the partial temp is gone", temps().isEmpty())
    }

    @Test
    fun `a short output is rejected by the size gate before the rename`() = runTest {
        val dest = File(root, "short.pdf")

        val failure = runCatching {
            SafePublish.publishFile(dest, expectedBytes = 10L) { temp ->
                temp.writeBytes(byteArrayOf(1, 2, 3))
            }
        }.exceptionOrNull()

        assertTrue("the error is typed Verify", failure is SafePublish.Failure.Verify)
        assertTrue("the message names the measured size", failure!!.message!!.contains("3 bytes"))
        assertFalse("a short file is never visible", dest.exists())
        assertTrue(temps().isEmpty())
    }

    @Test
    fun `an empty output is rejected when a minimum size is promised`() = runTest {
        val dest = File(root, "empty.pdf")

        val failure = runCatching {
            SafePublish.publishFile(dest, minBytes = 1L) { temp -> temp.writeBytes(ByteArray(0)) }
        }.exceptionOrNull()

        assertTrue(failure is SafePublish.Failure.Verify)
        assertFalse(dest.exists())
        assertTrue(temps().isEmpty())
    }

    @Test
    fun `an existing destination is refused without replace and stays byte identical`() = runTest {
        val dest = File(root, "existing.pdf").apply { writeText("old bytes") }

        val failure = publishBytes(dest, "new bytes".toByteArray()).exceptionOrNull()

        assertTrue("the error is typed Conflict", failure is SafePublish.Failure.Conflict)
        assertEquals("old bytes", dest.readText())
        assertTrue(temps().isEmpty())
    }

    @Test
    fun `a late cancel immediately before the rename publishes nothing`() = runTest {
        val dest = File(root, "cancelled.pdf")
        SafePublish.probe = { phase, _ ->
            if (phase == SafePublish.Phase.BEFORE_RENAME) {
                throw CancellationException("cancelled at the commit point")
            }
        }

        val failure = publishBytes(dest, "never visible".toByteArray()).exceptionOrNull()

        assertTrue(failure is CancellationException)
        assertFalse("a cancel at the commit point publishes nothing", dest.exists())
        assertTrue("the staged temp is gone", temps().isEmpty())
    }

    @Test
    fun `a cancel after staging and verification publishes nothing`() = runTest {
        val dest = File(root, "cancelled-after-verify.pdf")
        SafePublish.probe = { phase, _ ->
            if (phase == SafePublish.Phase.AFTER_FSYNC) {
                throw CancellationException("cancelled after the sync")
            }
        }

        val failure = publishBytes(dest, "never visible".toByteArray()).exceptionOrNull()

        assertTrue(failure is CancellationException)
        assertFalse(dest.exists())
        assertTrue(temps().isEmpty())
    }

    /**
     * An abort (OOM/Error/process-death seam) at every stage must leave no visible destination and
     * no prefixed temp. A REAL kernel kill after the rename leaves the complete destination
     * because the rename is the last step; this test covers the engine's own failure handling.
     */
    @Test
    fun `an abort at any publish stage leaves nothing visible and no private temp`() = runTest {
        val phases = listOf(
            SafePublish.Phase.BEFORE_WRITE,
            SafePublish.Phase.AFTER_WRITE,
            SafePublish.Phase.BEFORE_VERIFY,
            SafePublish.Phase.AFTER_VERIFY,
            SafePublish.Phase.BEFORE_FSYNC,
            SafePublish.Phase.AFTER_FSYNC,
            SafePublish.Phase.BEFORE_RENAME,
            SafePublish.Phase.AFTER_RENAME
        )
        for (phase in phases) {
            val dest = File(root, "abort-${phase.name}.pdf")
            SafePublish.probe = { at, _ -> if (at == phase) throw SimulatedProcessDeath() }

            val failure = publishBytes(dest, "complete bytes".toByteArray()).exceptionOrNull()

            assertTrue("$phase propagates the abort", failure is SimulatedProcessDeath)
            assertFalse("$phase must not leave a visible destination", dest.exists())
            assertTrue("$phase must not leave a private temp", temps().isEmpty())
        }
    }

    @Test
    fun `replace publishes the new bytes and removes the old copy only on success`() = runTest {
        val dest = File(root, "replace.pdf").apply { writeText("old") }

        SafePublish.publishFile(dest, replace = true) { temp -> temp.writeText("new") }

        assertEquals("new", dest.readText())
        assertTrue("no backup or temp survives", temps().isEmpty())
    }

    @Test
    fun `a cancelled replace restores the previous bytes exactly`() = runTest {
        val dest = File(root, "replace-cancelled.pdf").apply { writeText("keep me") }
        SafePublish.probe = { phase, _ ->
            if (phase == SafePublish.Phase.BEFORE_RENAME) throw CancellationException("stop")
        }

        val failure = runCatching {
            SafePublish.publishFile(dest, replace = true) { temp -> temp.writeText("replace me") }
        }.exceptionOrNull()

        assertTrue(failure is CancellationException)
        assertEquals("the previous copy is restored byte for byte", "keep me", dest.readText())
        assertTrue(temps().isEmpty())
    }

    @Test
    fun `a group publishes every item together`() = runTest {
        val first = File(root, "group-a.txt")
        val second = File(root, "group-b.txt")

        SafePublish.publishGroup(
            listOf(
                SafePublish.Item(first) { temp -> temp.writeText("A") },
                SafePublish.Item(second) { temp -> temp.writeText("B") }
            )
        )

        assertEquals("A", first.readText())
        assertEquals("B", second.readText())
        assertTrue(temps().isEmpty())
    }

    @Test
    fun `a group verification failure happens before any item is published`() = runTest {
        val first = File(root, "group-verify-a.txt")
        val second = File(root, "group-verify-b.txt")

        val failure = runCatching {
            SafePublish.publishGroup(
                listOf(
                    SafePublish.Item(first) { temp -> temp.writeText("A") },
                    SafePublish.Item(second, verify = { throw IOException("second is bad") }) {
                        temp -> temp.writeText("B")
                    }
                )
            )
        }.exceptionOrNull()

        assertTrue(failure is SafePublish.Failure.Verify)
        assertFalse("the first item was never renamed", first.exists())
        assertFalse(second.exists())
        assertTrue(temps().isEmpty())
    }

    @Test
    fun `a group rename failure rolls back the item already published`() = runTest {
        val first = File(root, "group-rollback-a.txt")
        val second = File(root, "group-rollback-b.txt")
        SafePublish.renameSeam = { from, to ->
            if (to.name == second.name) false else from.renameTo(to)
        }

        val failure = runCatching {
            SafePublish.publishGroup(
                listOf(
                    SafePublish.Item(first) { temp -> temp.writeText("A") },
                    SafePublish.Item(second) { temp -> temp.writeText("B") }
                )
            )
        }.exceptionOrNull()

        assertTrue(failure is SafePublish.Failure.Rename)
        assertFalse("the already published first item is removed again", first.exists())
        assertFalse(second.exists())
        assertTrue("both staged temps are gone", temps().isEmpty())
    }

    @Test
    fun `a group cancel after the first rename rolls the first item back`() = runTest {
        val first = File(root, "group-cancel-a.txt")
        val second = File(root, "group-cancel-b.txt")
        var renamed = 0
        SafePublish.probe = { phase, _ ->
            if (phase == SafePublish.Phase.BEFORE_RENAME && ++renamed == 2) {
                throw CancellationException("cancel between group items")
            }
        }

        val failure = runCatching {
            SafePublish.publishGroup(
                listOf(
                    SafePublish.Item(first) { temp -> temp.writeText("A") },
                    SafePublish.Item(second) { temp -> temp.writeText("B") }
                )
            )
        }.exceptionOrNull()

        assertTrue(failure is CancellationException)
        assertFalse("no half group stays visible", first.exists())
        assertFalse(second.exists())
        assertTrue(temps().isEmpty())
    }

    @Test
    fun `a blocking cancel immediately before the rename publishes nothing`() = runTest {
        val dest = File(root, "blocking-cancel.pdf")

        val failure = runCatching {
            SafePublish.publishFileBlocking(
                dest,
                isCancelled = { true }
            ) { temp -> temp.writeText("never visible") }
        }.exceptionOrNull()

        assertTrue(failure is CancellationException)
        assertFalse(dest.exists())
        assertTrue(temps().isEmpty())
    }

    @Test
    fun `a blocking verifier refusal publishes nothing`() = runTest {
        val dest = File(root, "blocking-refused.pdf")

        val failure = runCatching {
            SafePublish.publishFileBlocking(
                dest,
                verify = { throw IOException("fictional refusal") }
            ) { temp -> temp.writeText("not acceptable") }
        }.exceptionOrNull()

        assertTrue(failure is SafePublish.Failure.Verify)
        assertFalse(dest.exists())
        assertTrue(temps().isEmpty())
    }

    @Test
    fun `the start sweep removes only prefixed temps and keeps real files`() = runTest {
        val stale = File(root, "nested/${SafePublish.TEMP_PREFIX}dead.tmp").apply {
            parentFile!!.mkdirs()
            writeText("orphan")
        }
        val keep = File(root, "keep.txt").apply { writeText("published") }

        val removed = SafePublish.sweepStaleTemps(listOf(root))

        assertEquals(1, removed)
        assertFalse("an orphaned prefixed temp is reclaimed", stale.exists())
        assertTrue("an ordinary file is never touched", keep.exists())
    }

    @Test
    fun `a runtime sweep never removes the temp of a publish in flight`() = runTest {
        val dest = File(root, "in-flight.txt")

        SafePublish.publishFile(dest) { temp ->
            temp.writeText("being staged")
            assertEquals("the live temp is not swept", 0, SafePublish.sweepStaleTemps(listOf(root)))
            assertTrue("the live temp still exists", temp.exists())
        }

        assertTrue(dest.exists())
        assertTrue(temps().isEmpty())
    }

    @Test
    fun `the process start sweep finds a temp left inside the library tree`() {
        val orphan = File(app.filesDir, "documents/safeprim-orphan/${SafePublish.TEMP_PREFIX}x.tmp")
        orphan.parentFile!!.mkdirs()
        orphan.writeText("left by a killed publish")

        val removed = SafePublish.sweepForProcessStart(app)

        assertTrue("the start sweep removed at least the orphan", removed >= 1)
        assertFalse(orphan.exists())
    }

    @Test
    fun `the cold start privacy sweep reclaims an orphaned publish temp`() {
        PrivacySweep.resetForTests()
        val orphan = File(app.cacheDir, "${SafePublish.TEMP_PREFIX}orphan.tmp")
        orphan.writeText("left by a killed publish")

        PrivacySweep.run(app)

        assertFalse("PrivacySweep runs the prefix-scoped publish sweep", orphan.exists())
    }
}
