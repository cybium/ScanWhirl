package com.scanwhirl.app.pdfcorpus

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.pdf.engine.PdfBoxEngine
import com.scanwhirl.app.pdf.engine.PdfEngineBudgets
import com.scanwhirl.app.pdf.engine.PdfEngineError
import com.scanwhirl.app.pdf.engine.PdfHandle
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Harm prevented: a hostile or unusual public PDF must never crash the engine
 * untyped, exhaust memory, hang past the wall budget, or leak plaintext for an
 * encrypted file.
 *
 * One generated subclass runs exactly one manifest row in its own forked test
 * JVM (`-PpdfCorpus=<dir>` configures `forkEvery = 1` and a 900 MiB heap in
 * app/build.gradle.kts). Each row appends `corpus-result.tsv` before asserting,
 * so a JVM that dies still leaves the evidence for every earlier file.
 */
abstract class PdfCorpusCase {

    protected fun runCase(index: Int) {
        val rootPath = System.getProperty("scanwhirl.pdfcorpus")
        assumeTrue("pdfcorpus: -PpdfCorpus=<dir> not set", !rootPath.isNullOrBlank())
        val root = File(rootPath!!).canonicalFile
        val rows = CorpusIndex.load(File(root, "corpus-index.tsv"))
        val row = rows.firstOrNull { it.index == index }
            ?: throw IllegalStateException("pdfcorpus: index $index is not in corpus-index.tsv")

        val source = File(root, row.relPath).canonicalFile
        check(source.toPath().startsWith(root.toPath())) {
            "pdfcorpus: fixture escapes the cache directory: ${row.relPath}"
        }

        val outDir = File(System.getProperty("scanwhirl.pdfcorpus.out")
            ?: File(root, "out").path).apply { mkdirs() }
        val results = File(outDir, "corpus-result.tsv")

        val outcome = execute(row, source, outDir)

        append(results, outcome.line(index, row))
        if (outcome.verdict == "fail") {
            fail("pdfcorpus: #$index ${row.expected} -> ${outcome.result} " +
                "(${row.relPath}): ${outcome.detail}")
        }
    }

    private data class Outcome(
        val result: String,
        val pages: Int,
        val text: String,
        val wallMs: Long,
        val peakMb: Long,
        val verdict: String,
        val detail: String
    ) {
        fun line(index: Int, row: CorpusIndex.Row): String = listOf(
            index.toString(), row.source, row.relPath, row.expected, result,
            pages.toString(), text, wallMs.toString(), peakMb.toString(), verdict,
            detail.replace('\t', ' ').replace('\n', ' ')
        ).joinToString("\t")
    }

    private fun execute(row: CorpusIndex.Row, source: File, outDir: File): Outcome {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val engine = PdfBoxEngine(
            context,
            File(outDir, "engine-${System.nanoTime()}"),
            // 64 MiB input / 500 pages / 30 s are the DIGITAL_PDF_INTEGRATION §4
            // bounds for a digital import. The harness records a wall-time refusal
            // as a timeout finding rather than a typed refusal.
            budgets = PdfEngineBudgets(
                maxInputBytes = 64L * 1024 * 1024,
                maxPages = 500,
                wallTimeMs = 30_000L
            ),
            enforceWorkerThread = false
        )

        val result = AtomicReference<Outcome>()
        val work = Thread {
            result.set(runOne(engine, row, source))
        }.apply { isDaemon = true; name = "pdfcorpus-case-${source.name}" }

        val started = System.nanoTime()
        val sampler = HeapSampler().start()
        work.start()
        work.join(WATCHDOG_MS)
        if (work.isAlive) {
            engine.cancel()
            val wall = (System.nanoTime() - started) / 1_000_000
            val heap = sampler.stop()
            // The daemon worker may stay blocked inside a non-cooperative parser;
            // the fork exits with this JVM, so do not wait for it or close().
            return Outcome("timeout", -1, "n/a", wall, heap, "fail",
                "still running after ${WATCHDOG_MS} ms; cancel() requested")
        }
        val heap = sampler.stop()
        val outcome = result.get() ?: return Outcome(
            "crash", -1, "n/a", (System.nanoTime() - started) / 1_000_000, heap, "fail",
            "worker produced no outcome"
        )

        var verdict = outcome.verdict
        var detail = outcome.detail
        if (heap > HEAP_LIMIT_MB) {
            verdict = "fail"
            detail = "$detail; peak heap $heap MiB > $HEAP_LIMIT_MB MiB"
        }
        if (outcome.wallMs > TIMEOUT_MS && outcome.result != "timeout") {
            verdict = "fail"
            detail = "$detail; wall ${outcome.wallMs} ms > $TIMEOUT_MS ms"
        }
        if (outcome.result in setOf("crash", "oom", "timeout")) verdict = "fail"
        try {
            engine.close()
        } catch (t: Throwable) {
            verdict = "fail"
            detail = "$detail; engine.close failed: ${t.javaClass.simpleName}"
        }
        return outcome.copy(verdict = verdict, detail = detail, peakMb = heap)
    }

    private fun runOne(engine: PdfBoxEngine, row: CorpusIndex.Row, source: File): Outcome {
        val started = System.nanoTime()
        var detail = StringBuilder()
        var pages = -1
        var text = "n/a"

        // Encrypted fixture: the empty password must never produce plaintext.
        if (row.expected == "encrypted-needs-password") {
            var emptyPasswordRefused = false
            val noPassword = try {
                engine.open(source, null)
            } catch (e: PdfEngineError.InvalidPassword) {
                emptyPasswordRefused = true
                null
            } catch (e: PdfEngineError) {
                detail.append("no-password-check=typed:${kind(e)} ")
                null
            } catch (e: OutOfMemoryError) {
                return Outcome("oom", -1, "n/a", millis(started), 0L, "fail",
                    "OOM on the empty-password check: ${e.javaClass.simpleName}")
            } catch (t: Throwable) {
                return Outcome("crash", -1, "n/a", millis(started), 0L, "fail",
                    "untyped ${t.javaClass.name} on the empty-password check: ${t.message}")
            }
            if (noPassword != null) {
                return Outcome("open", noPassword.pageCount, "n/a", millis(started), 0L, "fail",
                    "plaintext-leak: encrypted file opened with no password")
            }
            if (emptyPasswordRefused) detail.append("no-password-check=passed ")
        }

        val password = row.password.ifEmpty { null }
        val handle: PdfHandle = try {
            engine.open(source, password)
        } catch (e: PdfEngineError.InvalidPassword) {
            return Outcome("invalid-password", -1, "n/a", millis(started), 0L, "pass",
                detail.append("open: InvalidPassword").toString().trim())
        } catch (e: PdfEngineError) {
            return Outcome(refusalClass(e), -1, "n/a", millis(started), 0L, "pass",
                detail.append("open: ${e.javaClass.simpleName}: ${e.message}").toString().trim())
        } catch (e: OutOfMemoryError) {
            return Outcome("oom", -1, "n/a", millis(started), 0L, "fail",
                "OOM in open: ${e.message}")
        } catch (e: StackOverflowError) {
            return Outcome("crash", -1, "n/a", millis(started), 0L, "fail",
                "StackOverflowError in open (untyped crash class)")
        } catch (t: Throwable) {
            return Outcome("crash", -1, "n/a", millis(started), 0L, "fail",
                "untyped ${t.javaClass.name} in open: ${t.message}")
        }

        pages = handle.pageCount
        if (pages < 0) {
            return Outcome("crash", -1, "n/a", millis(started), 0L, "fail",
                "engine returned a negative page count")
        }
        text = try {
            if (engine.verifyText(source, password).isNotBlank()) "yes" else "no"
        } catch (e: PdfEngineError) {
            "error:${kind(e)}"
        } catch (e: OutOfMemoryError) {
            return Outcome("oom", pages, "error", millis(started), 0L, "fail",
                "OOM in text extraction: ${e.message}")
        } catch (t: Throwable) {
            return Outcome("crash", pages, "error", millis(started), 0L, "fail",
                "untyped ${t.javaClass.name} in text extraction: ${t.message}")
        }
        return Outcome("open", pages, text, millis(started), 0L, "pass", detail.toString().trim())
    }

    private fun refusalClass(e: PdfEngineError): String = when (e) {
        is PdfEngineError.MalformedDocument -> "typed-refusal-malformed"
        is PdfEngineError.UnsupportedFeature -> "typed-refusal-unsupported"
        is PdfEngineError.LimitExceeded ->
            if (e.message?.contains("wall time") == true) "timeout" else "typed-refusal-limit"
        is PdfEngineError.VerificationFailed -> "typed-refusal-verification"
        is PdfEngineError.Cancelled -> "typed-refusal-cancelled"
        is PdfEngineError.Io -> "typed-refusal-io"
        is PdfEngineError.InvalidPassword -> "invalid-password"
    }

    private fun kind(e: PdfEngineError): String = refusalClass(e).removePrefix("typed-refusal-")

    private fun millis(started: Long): Long = (System.nanoTime() - started) / 1_000_000

    private fun append(results: File, line: String) {
        RandomAccessFile(results, "rw").use { raf ->
            val lock = raf.channel.lock()
            try {
                if (raf.length() == 0L) {
                    raf.write(
                        ("index\tsource\tfile\texpected\tresult\tpages\ttext\t" +
                            "wall_ms\tpeak_heap_mb\tverdict\tdetail\n").toByteArray()
                    )
                }
                raf.seek(raf.length())
                raf.write((line + "\n").toByteArray(Charsets.UTF_8))
                raf.fd.sync()
            } finally {
                lock.release()
            }
        }
    }

    /**
     * Samples Java heap use every few milliseconds; returns peak-minus-baseline MiB.
     * `java.lang.management` is not on the Android unit-test boot classpath, so this
     * uses Runtime counters (used = total - free), which are enough for a delta.
     */
    private class HeapSampler {
        private val peak = AtomicLong(0)
        private val stop = AtomicLong(0)
        private var baseline = 0L
        private var thread: Thread? = null

        private fun usedHeap(): Long {
            val runtime = Runtime.getRuntime()
            return runtime.totalMemory() - runtime.freeMemory()
        }

        fun start(): HeapSampler {
            System.gc()
            Thread.sleep(20)
            baseline = usedHeap()
            peak.set(baseline)
            thread = Thread {
                while (stop.get() == 0L) {
                    peak.accumulateAndGet(usedHeap()) { a, b -> maxOf(a, b) }
                    try {
                        Thread.sleep(5)
                    } catch (_: InterruptedException) {
                        return@Thread
                    }
                }
            }.apply { isDaemon = true; name = "pdfcorpus-heap" }
            thread!!.start()
            return this
        }

        fun stop(): Long {
            stop.set(1)
            thread?.join(500)
            return ((peak.get() - baseline) / (1024 * 1024)).coerceAtLeast(0)
        }
    }

    private companion object {
        const val WATCHDOG_MS = 35_000L
        const val TIMEOUT_MS = 30_000L
        const val HEAP_LIMIT_MB = 256L
    }
}

/** Parser for the cache index written by tools/pdfcorpus/fetch.py (never edited by hand). */
object CorpusIndex {
    data class Row(
        val index: Int,
        val relPath: String,
        val expected: String,
        val password: String,
        val source: String
    )

    fun load(file: File): List<Row> {
        val lines = file.readLines(Charsets.UTF_8)
        require(lines.isNotEmpty() && lines[0].startsWith("index\t")) {
            "pdfcorpus: bad corpus-index header in $file"
        }
        return lines.drop(1).filter { it.isNotBlank() }.map { line ->
            val c = line.split('\t')
            require(c.size >= 8) { "pdfcorpus: short corpus-index row" }
            Row(
                index = c[0].toInt(),
                relPath = c[1],
                expected = c[2],
                password = c[3],
                source = c[6]
            )
        }
    }
}
