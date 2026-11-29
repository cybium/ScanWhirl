package com.scanwhirl.app.ui

import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.widget.ImageView
import com.scanwhirl.app.model.ContentKind
import com.scanwhirl.app.model.ScanDocument
import com.scanwhirl.app.store.DigitalEngineProvider
import com.scanwhirl.app.store.DigitalPreviews
import com.scanwhirl.app.util.pdfengine.DigitalPdfEngine
import java.util.concurrent.Executors

/**
 * W7b-3: one page of a digital document for a Library / picker row.
 *
 * The render goes through the contained engine and the bounded preview cache, never
 * the UI thread. A later bind for a different revision replaces [ImageView.getTag],
 * so a slow render can never paint the wrong document; a missing page falls back to
 * the neutral row placeholder. The document PDF and its page count are untouched.
 */
object DigitalPreviewLoader {
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "digital-thumb").apply { isDaemon = true }
    }

    @Volatile
    private var engine: DigitalPdfEngine? = null

    fun load(
        context: Context,
        doc: ScanDocument,
        maxDim: Int,
        view: ImageView,
        onLoaded: (Bitmap) -> Unit,
        onFailed: () -> Unit
    ) {
        if (doc.contentKind != ContentKind.DIGITAL || doc.pageRefs.isEmpty()) {
            onFailed()
            return
        }
        val token = "${doc.id}:${doc.contentGeneration}:$maxDim"
        view.tag = token
        val app = context.applicationContext
        worker.execute {
            val bitmap = try {
                val use = engine ?: DigitalEngineProvider.create(app).also { engine = it }
                DigitalPreviews.render(app, doc, 0, maxDim, use)
            } catch (_: Exception) {
                null
            }
            main.post {
                if (view.tag != token) return@post
                if (bitmap != null) onLoaded(bitmap) else onFailed()
            }
        }
    }

    /** Test seam: drop the shared engine between unit tests. */
    internal fun resetForTests() {
        try { engine?.close() } catch (_: Exception) {}
        engine = null
    }
}
