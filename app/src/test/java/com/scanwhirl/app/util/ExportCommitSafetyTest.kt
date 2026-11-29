package com.scanwhirl.app.util

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.store.SafePublish
import kotlinx.coroutines.CancellationException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.zip.ZipFile

/**
 * Release audit #12 / #9: an Office file or a ZIP is a user-visible output. A cancel at the
 * commit must publish nothing, and a ZIP must contain every requested member or fail as a group.
 * These tests drive the real writers through their `isCancelled` seam and through SafePublish's
 * stage probe (a simulated process death at the rename).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class ExportCommitSafetyTest {

    private lateinit var app: Application
    private lateinit var dir: File

    private class SimulatedProcessDeath : Error("simulated process death")

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        dir = File(app.cacheDir, "export-commit-${System.nanoTime()}").apply { mkdirs() }
        SafePublish.resetForTests()
    }

    @After
    fun tearDown() {
        SafePublish.resetForTests()
        dir.deleteRecursively()
    }

    private fun assertClean(out: File) {
        assertFalse("nothing was published at ${out.path}", out.exists())
        val residue = dir.listFiles().orEmpty().filter {
            it.name.startsWith(SafePublish.TEMP_PREFIX) || it.name.endsWith(".part")
        }
        assertTrue("no temp or .part residue: $residue", residue.isEmpty())
    }

    @Test
    fun `a cancelled Word export publishes nothing`() {
        val out = File(dir, "report.docx")

        val failure = runCatching {
            DocxWriter.write(out, listOf(listOf("Fictional line")), isCancelled = { true })
        }.exceptionOrNull()

        assertTrue(failure is CancellationException)
        assertClean(out)
    }

    @Test
    fun `a cancelled Excel export publishes nothing`() {
        val out = File(dir, "report.xlsx")

        val failure = runCatching {
            XlsxWriter.write(
                out,
                listOf(XlsxWriter.Sheet("Page 1", listOf(listOf("Fictional line")))),
                isCancelled = { true }
            )
        }.exceptionOrNull()

        assertTrue(failure is CancellationException)
        assertClean(out)
    }

    @Test
    fun `a cancelled PowerPoint export publishes nothing`() {
        val out = File(dir, "deck.pptx")

        val failure = runCatching {
            PptxWriter.write(
                out,
                pageCount = 1,
                portrait = true,
                pageJpeg = { ImportFixtures.image(width = 40, height = 30) },
                isCancelled = { true }
            )
        }.exceptionOrNull()

        assertTrue(failure is CancellationException)
        assertClean(out)
    }

    @Test
    fun `a killed Word export at the rename leaves no file and no temp`() {
        val out = File(dir, "killed.docx")
        SafePublish.probe = { phase, _ ->
            if (phase == SafePublish.Phase.BEFORE_RENAME) throw SimulatedProcessDeath()
        }

        val failure = runCatching {
            DocxWriter.write(out, listOf(listOf("Fictional line")))
        }.exceptionOrNull()

        assertTrue(failure is SimulatedProcessDeath)
        assertClean(out)
    }

    @Test
    fun `a cancelled ZIP publishes nothing`() {
        val source = File(dir, "source.pdf").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val out = File(dir, "out.zip")

        val failure = runCatching {
            ZipExporter.exportFiles(listOf(source to "Report.pdf"), out, isCancelled = { true })
        }.exceptionOrNull()

        assertTrue(failure is CancellationException)
        assertClean(out)
    }

    @Test
    fun `a ZIP with a missing member fails instead of publishing a partial archive`() {
        val present = File(dir, "present.pdf").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val missing = File(dir, "missing.pdf")
        val out = File(dir, "partial.zip")

        val failure = runCatching {
            ZipExporter.exportFiles(
                listOf(present to "Present.pdf", missing to "Missing.pdf"),
                out
            )
        }.exceptionOrNull()

        assertTrue(failure is SafePublish.Failure.Verify)
        assertClean(out)
    }

    @Test
    fun `a complete ZIP publishes every requested member`() {
        val first = File(dir, "first.pdf").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val second = File(dir, "second.pdf").apply { writeBytes(byteArrayOf(4, 5)) }
        val out = File(dir, "complete.zip")

        ZipExporter.exportFiles(
            listOf(first to "First.pdf", second to "Second.pdf"),
            out
        )

        ZipFile(out).use { zip ->
            val names = zip.entries().toList().map { it.name }.toSet()
            assertEquals(setOf("First.pdf", "Second.pdf"), names)
        }
        assertTrue("no temp survives success", dir.listFiles().orEmpty().none {
            it.name.startsWith(SafePublish.TEMP_PREFIX)
        })
    }
}
