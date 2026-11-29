package com.scanwhirl.app.pdfcorpus

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.pdf.engine.PdfBoxEngine
import com.scanwhirl.app.pdf.engine.PdfEngineBudgets
import com.scanwhirl.app.pdf.engine.PdfEngineError
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * The engine surface the corpus needs: open a file and read its text. Implemented by
 * [W7aCorpusDriver] (merged `PdfBoxEngine`) and, on the W7b-1 branch, by
 * `AdapterCorpusDriver` (`RemoteDigitalPdfEngine` over `InProcessTransport`, i.e. the
 * `:pdfengine` transport faked in-JVM the way the adapter's own tests do).
 *
 * Typed refusals propagate as [PdfEngineError] so the harness classifies both engines
 * with the same rules.
 */
interface CorpusDriver : Closeable {
    /** Opens and returns the page count; the driver keeps the handle for [text]. */
    fun open(file: File, password: String?): Int

    /** Production text of the open handle. Throws [PdfEngineError] for a typed failure. */
    fun text(file: File, password: String?): String

    fun cancel()
}

/** The merged W7a API: `open` for the page count, `verifyText` for the text. */
class W7aCorpusDriver(context: Context, workDir: File) : CorpusDriver {
    private val engine = PdfBoxEngine(
        context,
        workDir,
        // 64 MiB input / 500 pages / 30 s are the DIGITAL_PDF_INTEGRATION section 4
        // bounds for a digital import. The harness records a wall-time refusal as a
        // timeout finding rather than a typed refusal.
        budgets = PdfEngineBudgets(
            maxInputBytes = 64L * 1024 * 1024,
            maxPages = 500,
            wallTimeMs = 30_000L
        ),
        enforceWorkerThread = false
    )

    override fun open(file: File, password: String?): Int =
        engine.open(file, password).pageCount

    override fun text(file: File, password: String?): String =
        engine.verifyText(file, password)

    override fun cancel() = engine.cancel()

    override fun close() = engine.close()
}

/**
 * Harm prevented: a hostile or unusual public PDF must never crash the engine
 * untyped, exhaust memory, hang past the wall budget, or leak plaintext for an
 * encrypted file.
 *
 * One generated subclass runs exactly one manifest row in its own forked test JVM
 * (`-PpdfCorpus=<dir>` configures `forkEvery = 1` and a 900 MiB heap in
 * app/build.gradle.kts). Each row appends `corpus-result.tsv` before asserting, so a
 * JVM that dies still leaves the evidence for every earlier file.
 *
 * `-PpdfCorpusEngine=adapter` selects the W7b-1 adapter driver. It lives in its own
 * file on the W7b-1 branch, so this runner and the tooling stay compilable against
 * W7a alone; the class is loaded by name so the W7a branch has no adapter import.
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
        val driver = newDriver(context, File(outDir, "engine-${System.nanoTime()}"))

        val result = AtomicReference<Outcome>()
        val work = Thread {
            result.set(runOne(driver, row, source))
        }.apply { isDaemon = true; name = "pdfcorpus-case-${source.name}" }

        val started = System.nanoTime()
        val sampler = HeapSampler().start()
        work.start()
        work.join(WATCHDOG_MS)
        if (work.isAlive) {
            driver.cancel()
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
            driver.close()
        } catch (t: Throwable) {
            verdict = "fail"
            detail = "$detail; engine.close failed: ${t.javaClass.simpleName}"
        }
        return outcome.copy(verdict = verdict, detail = detail, peakMb = heap)
    }

    private fun newDriver(context: Context, workDir: File): CorpusDriver {
        val mode = System.getProperty("scanwhirl.pdfcorpus.engine") ?: "w7a"
        return when (mode) {
            "w7a" -> W7aCorpusDriver(context, workDir)
            "adapter" -> {
                // Present only on the branch that contains W7b-1; no adapter import here.
                val type = Class.forName("com.scanwhirl.app.pdfcorpus.AdapterCorpusDriver")
                type.getConstructor(Context::class.java, File::class.java)
                    .newInstance(context, workDir) as CorpusDriver
            }
            else -> throw IllegalArgumentException("pdfcorpus: unknown engine mode '$mode'")
        }
    }

    private fun runOne(driver: CorpusDriver, row: CorpusIndex.Row, source: File): Outcome {
        val started = System.nanoTime()
        var detail = StringBuilder()
        var pages = -1
        var text = "n/a"

        // Encrypted fixture: the empty password must never produce plaintext.
        if (row.expected == "encrypted-needs-password") {
            var emptyPasswordRefused = false
            val leakedPages = try {
                driver.open(source, null)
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
            if (leakedPages != null) {
                return Outcome("open", leakedPages, "n/a", millis(started), 0L, "fail",
                    "plaintext-leak: encrypted file opened with no password")
            }
            if (emptyPasswordRefused) detail.append("no-password-check=passed ")
        }

        val password = row.password.ifEmpty { null }
        pages = try {
            driver.open(source, password)
        } catch (e: PdfEngineError.InvalidPassword) {
            return Outcome("invalid-password", -1, "n/a", millis(started), 0L, "pass",
                detail.append("open: InvalidPassword").toString().trim())
        } catch (e: PdfEngineError) {
            val cls = refusalClass(e)
            return Outcome(cls, -1, "n/a", millis(started), 0L,
                if (cls == "crash") "fail" else "pass",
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

        if (pages < 0) {
            return Outcome("crash", -1, "n/a", millis(started), 0L, "fail",
                "engine returned a negative page count")
        }
        text = try {
            if (driver.text(source, password).isNotBlank()) "yes" else "no"
        } catch (e: PdfEngineError) {
            // Keep the message: a permission-bit refusal is an expected outcome for a
            // restricted user-password file, not a crash, and must stay distinguishable.
            detail.append("text-refusal: ${e.javaClass.simpleName}: ${e.message} ")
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
        // The W7b-1 branch adds PdfEngineError.Crashed (the contained process died).
        // It is not a typed refusal: a dead engine is an untyped crash finding, and the
        // run must fail on it. Branch-neutral here so this file compiles on both.
        else -> if (e.javaClass.simpleName == "Crashed") "crash" else "typed-refusal-io"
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
