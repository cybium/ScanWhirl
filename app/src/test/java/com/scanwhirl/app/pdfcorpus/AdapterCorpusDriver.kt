package com.scanwhirl.app.pdfcorpus

import android.content.Context
import com.scanwhirl.app.pdf.engine.PdfEngineError
import com.scanwhirl.app.util.pdfengine.DigitalPdfGate
import com.scanwhirl.app.util.pdfengine.DigitalPdfHandle
import com.scanwhirl.app.util.pdfengine.InProcessTransport
import com.scanwhirl.app.util.pdfengine.PdfBoxDigitalEngine
import com.scanwhirl.app.util.pdfengine.RemoteDigitalPdfEngine
import java.io.File

/**
 * Drives the W7b-1 adapter instead of the raw W7a engine.
 *
 * The production surface is [RemoteDigitalPdfEngine] talking to a [PdfEngineTransport];
 * this driver substitutes the adapter's own [InProcessTransport] around a real
 * [PdfBoxDigitalEngine], exactly as `RemoteDigitalPdfEngineTest` does. That keeps the
 * main-process facade, the gate, typed errors and the transport contract in the path
 * without starting the `:pdfengine` process. The real binder/service path is covered by
 * the adapter's own instrumentation smoke.
 *
 * Loaded by name from [PdfCorpusCase] so the W7a-only tooling branch has no adapter
 * import and stays compilable before W7b-1 merges.
 */
class AdapterCorpusDriver(context: Context, workDir: File) : CorpusDriver {

    private val core = PdfBoxDigitalEngine(
        context,
        DigitalPdfGate(),
        File(workDir, "core"),
        enforceWorkerThread = false
    )
    private val remote = RemoteDigitalPdfEngine(
        context,
        DigitalPdfGate(),
        InProcessTransport(core),
        File(workDir, "remote"),
        enforceWorkerThread = false
    )

    private var handle: DigitalPdfHandle? = null

    override fun open(file: File, password: String?): Int {
        handle?.close()
        handle = null
        val opened = remote.open(file, password)
        handle = opened
        return opened.pageCount
    }

    override fun text(file: File, password: String?): String {
        val opened = handle
            ?: throw PdfEngineError.MalformedDocument("corpus: no open handle")
        // Round 5 delivers text lazily: use each page, do not accumulate the strings
        // inside the cursor, and close it on every path (the adapter admits one cursor
        // at a time). The harness keeps one String for the "text present" decision.
        val cursor = remote.extractText(opened, null)
        try {
            val text = StringBuilder()
            while (true) {
                val page = cursor.next() ?: break
                if (text.isNotEmpty()) text.append('\n')
                text.append(page.text)
            }
            return text.toString()
        } finally {
            cursor.close()
        }
    }

    override fun cancel() {
        remote.cancel()
    }

    override fun close() {
        handle?.close()
        handle = null
        remote.close()
        core.close()
    }
}
