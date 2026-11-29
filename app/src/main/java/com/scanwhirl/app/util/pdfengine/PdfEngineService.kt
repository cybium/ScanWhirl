package com.scanwhirl.app.util.pdfengine

import android.app.Service
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import android.os.RemoteException
import com.scanwhirl.app.BuildConfig
import com.scanwhirl.app.pdf.engine.PdfEngineError
import com.scanwhirl.app.pdf.engine.PdfRect
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The contained engine process (`android:process=":pdfengine"`). PDFBox parse, render,
 * text and write work runs only here. The service is not exported, shares the app uid
 * and uses absolute paths under the app's private roots. It never receives passwords
 * through an Intent and never logs them.
 */
class PdfEngineService : Service() {

    private lateinit var engine: PdfBoxDigitalEngine
    private lateinit var handlerThread: HandlerThread
    private lateinit var handler: Handler
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "scanwhirl-pdf-engine-service").apply { isDaemon = true }
    }
    private val handles = ConcurrentHashMap<String, DigitalPdfHandle>()
    private val active = AtomicBoolean(false)

    private val incoming = Messenger(Handler(Looper.getMainLooper()) { message ->
        if (message.what == PdfEngineProtocol.MSG_REQUEST) {
            handleRequest(message)
        }
        true
    })

    override fun onCreate() {
        super.onCreate()
        engine = PdfBoxDigitalEngine(
            applicationContext,
            DigitalPdfGate(),
            File(
                filesDir,
                "pdf-engine-adapter-svc-${Process.myPid()}-${android.os.SystemClock.elapsedRealtime()}-${System.nanoTime()}"
            ),
            role = "svc",
            enforceWorkerThread = false
        )
        handlerThread = HandlerThread("pdf-engine-service-incoming").apply { start() }
        handler = Handler(handlerThread.looper)
    }

    override fun onBind(intent: Intent?): IBinder = incoming.binder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_NOT_STICKY

    private fun handleRequest(message: Message) {
        val replyTo = message.replyTo
        val data = message.data ?: return
        val op = data.getInt(PdfEngineProtocol.K_OP)
        when (op) {
            PdfEngineProtocol.OP_RELEASE -> {
                val token = data.getString(PdfEngineProtocol.K_HANDLE)
                executor.execute {
                    if (token != null) handles.remove(token)?.close()
                    replyOk(replyTo, data)
                }
            }
            PdfEngineProtocol.OP_CANCEL -> {
                if (active.get()) {
                    engine.cancel()
                    scheduleKillIfActive()
                }
                replyOk(replyTo, data)
            }
            PdfEngineProtocol.OP_TEST_KILL -> {
                if (BuildConfig.PDF_ENGINE_TEST_HOOKS) {
                    Process.killProcess(Process.myPid())
                } else {
                    replyError(replyTo, data, "UnsupportedFeature", "test hooks are disabled")
                }
            }
            PdfEngineProtocol.OP_PID -> {
                val reply = Bundle().apply {
                    putBoolean(PdfEngineProtocol.K_OK, true)
                    putInt(PdfEngineProtocol.K_PID, Process.myPid())
                }
                send(replyTo, data, reply)
            }
            PdfEngineProtocol.OP_TEST_HANG -> {
                if (BuildConfig.PDF_ENGINE_TEST_HOOKS) {
                    executor.execute {
                        active.set(true)
                        try {
                            Thread.sleep(data.getInt(PdfEngineProtocol.K_HANG_MS, 5_000).toLong())
                            replyOk(replyTo, data)
                        } catch (_: InterruptedException) {
                            replyError(replyTo, data, "Cancelled", "cancelled")
                        } finally {
                            active.set(false)
                        }
                    }
                } else {
                    replyError(replyTo, data, "UnsupportedFeature", "test hooks are disabled")
                }
            }
            else -> executor.execute { runOperation(op, data, replyTo) }
        }
    }

    private fun scheduleKillIfActive() {
        if (!active.get()) return
        handler.postDelayed({
            if (active.get()) Process.killProcess(Process.myPid())
        }, CANCEL_GRACE_MS)
    }

    private fun runOperation(op: Int, data: Bundle, replyTo: Messenger?) {
        active.set(true)
        try {
            val password = data.getByteArray(PdfEngineProtocol.K_PASSWORD)
            try {
                when (op) {
                    PdfEngineProtocol.OP_INSPECT -> replyInspection(replyTo, data, password)
                    PdfEngineProtocol.OP_OPEN -> replyHandle(replyTo, data, openHandle(data, password))
                    PdfEngineProtocol.OP_BEGIN_EDIT -> replyHandle(replyTo, data, beginEdit(data))
                    PdfEngineProtocol.OP_CREATE_EMPTY -> replyPdf(replyTo, data) { engine.createEmpty(it) }
                    PdfEngineProtocol.OP_COPY -> replyPdf(replyTo, data) { copy(data, it) }
                    PdfEngineProtocol.OP_MERGE -> replyPdf(replyTo, data) { merge(data, it) }
                    PdfEngineProtocol.OP_REORDER -> {
                        val handle = resolve(data)
                        engine.reorder(handle, data.getIntArray(PdfEngineProtocol.K_ORDER) ?: IntArray(0))
                        replyOk(replyTo, data)
                    }
                    PdfEngineProtocol.OP_ROTATE -> {
                        val handle = resolve(data)
                        engine.rotate(
                            handle,
                            data.getInt(PdfEngineProtocol.K_PAGE),
                            data.getInt(PdfEngineProtocol.K_DEGREES)
                        )
                        replyOk(replyTo, data)
                    }
                    PdfEngineProtocol.OP_DELETE -> {
                        val handle = resolve(data)
                        engine.delete(handle, data.getIntArray(PdfEngineProtocol.K_INDICES) ?: IntArray(0))
                        val reply = Bundle().apply {
                            putBoolean(PdfEngineProtocol.K_OK, true)
                            putInt(PdfEngineProtocol.K_PAGE_COUNT, handle.pageCount)
                        }
                        send(replyTo, data, reply)
                    }
                    PdfEngineProtocol.OP_OVERLAY_FILE -> {
                        val handle = resolve(data)
                        val payload = PdfOverlayFile.read(
                            requireStage(data.getString(PdfEngineProtocol.K_OVERLAY_FILE)),
                            engine.caps
                        )
                        engine.overlay(
                            handle,
                            payload.pageIndex,
                            payload.png,
                            payload.rect,
                            payload.text,
                            payload.date
                        )
                        replyOk(replyTo, data)
                    }
                    PdfEngineProtocol.OP_OVERLAY_MARKS -> replyPdf(replyTo, data) { destination ->
                        engine.overlayMarks(
                            resolve(data),
                            requireStage(data.getString(PdfEngineProtocol.K_PAYLOAD)),
                            destination
                        )
                    }
                    PdfEngineProtocol.OP_REDACT_PAGES -> replyPdf(replyTo, data) { destination ->
                        engine.redactPages(
                            resolve(data),
                            requireStage(data.getString(PdfEngineProtocol.K_PAYLOAD)),
                            destination
                        )
                    }
                    PdfEngineProtocol.OP_REDACT -> replyPdf(replyTo, data) { redact(data, it) }
                    PdfEngineProtocol.OP_SAVE_FULL -> replyPdf(replyTo, data) { engine.saveFull(resolve(data), it) }
                    PdfEngineProtocol.OP_EXTRACT_TEXT -> replyText(replyTo, data)
                    PdfEngineProtocol.OP_INSPECT_PAGES -> replyPages(replyTo, data)
                    PdfEngineProtocol.OP_RENDER -> replyRender(replyTo, data)
                    else -> replyError(replyTo, data, "UnsupportedFeature", "unknown engine operation")
                }
            } finally {
                password?.fill(0)
                data.remove(PdfEngineProtocol.K_PASSWORD)
            }
        } catch (e: PdfEngineError) {
            // Parser and I/O details can contain service-private paths or source data.
            replyError(replyTo, data, e.javaClass.simpleName, "the PDF engine refused the operation")
        } catch (e: OutOfMemoryError) {
            replyError(replyTo, data, "LimitExceeded", "memory")
        } catch (_: Exception) {
            replyError(replyTo, data, "Io", "the PDF engine could not complete the operation")
        } finally {
            active.set(false)
            if (engine.isCancelled) engine.resetCancellation()
        }
    }

    private fun openHandle(data: Bundle, password: ByteArray?): DigitalPdfHandle {
        val path = File(requirePath(data.getString(PdfEngineProtocol.K_PATH)))
        return engine.openBytes(path, password)
    }

    private fun beginEdit(data: Bundle): DigitalPdfHandle = engine.beginEdit(resolve(data))

    private fun copy(data: Bundle, destination: File): DigitalPdfHandle = engine.copyPages(
        resolve(data),
        data.getIntArray(PdfEngineProtocol.K_INDICES) ?: IntArray(0),
        destination
    )

    private fun merge(data: Bundle, destination: File): DigitalPdfHandle {
        val tokens = data.getStringArray(PdfEngineProtocol.K_HANDLES) ?: emptyArray()
        val sources = tokens.map { token ->
            handles[token] ?: throw PdfEngineError.Crashed(IllegalStateException("a handle is gone"))
        }
        return engine.merge(sources, destination)
    }

    private fun redact(data: Bundle, destination: File): DigitalPdfHandle {
        val boxes = data.getFloatArray(PdfEngineProtocol.K_BOXES) ?: FloatArray(0)
        val list = (0 until boxes.size / 4).map { index ->
            PdfRect(
                boxes[index * 4],
                boxes[index * 4 + 1],
                boxes[index * 4 + 2],
                boxes[index * 4 + 3]
            )
        }
        return engine.redact(
            resolve(data),
            data.getInt(PdfEngineProtocol.K_PAGE),
            list,
            destination
        )
    }

    private fun replyPdf(replyTo: Messenger?, data: Bundle, operation: (File) -> DigitalPdfHandle) {
        val destination = requireStage(data.getString(PdfEngineProtocol.K_DEST))
        operation(destination).use {
            replyArtifact(replyTo, data, PdfArtifactReceipt.seal(destination, engine.caps.maxOutputBytes, it.pageCount))
        }
    }

    private fun replyArtifact(replyTo: Messenger?, data: Bundle, receipt: PdfArtifactReceipt) {
        send(replyTo, data, Bundle().apply {
            putBoolean(PdfEngineProtocol.K_OK, true)
            putLong(PdfEngineProtocol.K_ARTIFACT_BYTES, receipt.bytes)
            putString(PdfEngineProtocol.K_DIGEST, receipt.digest)
            putInt(PdfEngineProtocol.K_PAGE_COUNT, receipt.pageCount)
        })
    }

    private fun replyInspection(replyTo: Messenger?, data: Bundle, password: ByteArray?) {
        val inspection = engine.inspectBytes(
            File(requirePath(data.getString(PdfEngineProtocol.K_PATH))),
            password
        )
        val reply = Bundle().apply {
            putBoolean(PdfEngineProtocol.K_OK, true)
            putInt(PdfEngineProtocol.K_INSPECT_PAGES, inspection.pageCount)
            putLong(PdfEngineProtocol.K_INSPECT_BYTES, inspection.bytes)
            putString(PdfEngineProtocol.K_INSPECT_VERSION, inspection.version)
            putBoolean(PdfEngineProtocol.K_INSPECT_TEXT, inspection.hasText)
            putBoolean(PdfEngineProtocol.K_INSPECT_ACRO, inspection.hasAcroForm)
            putBoolean(PdfEngineProtocol.K_INSPECT_XFA, inspection.hasXfa)
            putBoolean(PdfEngineProtocol.K_INSPECT_EMBEDDED, inspection.hasEmbeddedFiles)
            putBoolean(PdfEngineProtocol.K_INSPECT_JS, inspection.hasJavaScript)
            putBoolean(PdfEngineProtocol.K_INSPECT_SIGNATURE, inspection.hasSignature)
            putBoolean(PdfEngineProtocol.K_INSPECT_OPEN_ACTION, inspection.hasOpenAction)
            putBoolean(PdfEngineProtocol.K_INSPECT_ENCRYPTED, inspection.sourceWasEncrypted)
            putBoolean(PdfEngineProtocol.K_PERM_OWNER, inspection.permissions.owner)
            putBoolean(PdfEngineProtocol.K_PERM_EXTRACT, inspection.permissions.canExtract)
            putBoolean(PdfEngineProtocol.K_PERM_PRINT, inspection.permissions.canPrint)
            putBoolean(PdfEngineProtocol.K_PERM_MODIFY, inspection.permissions.canModify)
        }
        send(replyTo, data, reply)
    }

    private fun replyHandle(replyTo: Messenger?, data: Bundle, handle: DigitalPdfHandle) {
        if (handles.size >= MAX_HANDLES) {
            handle.close()
            throw PdfEngineError.LimitExceeded("engine handles")
        }
        val token = UUID.randomUUID().toString()
        handles[token] = handle
        val reply = Bundle().apply {
            putBoolean(PdfEngineProtocol.K_OK, true)
            putString(PdfEngineProtocol.K_TOKEN, token)
            putInt(PdfEngineProtocol.K_PAGE_COUNT, handle.pageCount)
            putBoolean(PdfEngineProtocol.K_WRITABLE, handle.writable)
            putBoolean(PdfEngineProtocol.K_HANDLE_ENCRYPTED, handle.sourceWasEncrypted)
            putBoolean(PdfEngineProtocol.K_PERM_OWNER, handle.permissions.owner)
            putBoolean(PdfEngineProtocol.K_PERM_EXTRACT, handle.permissions.canExtract)
            putBoolean(PdfEngineProtocol.K_PERM_PRINT, handle.permissions.canPrint)
            putBoolean(PdfEngineProtocol.K_PERM_MODIFY, handle.permissions.canModify)
        }
        if (!send(replyTo, data, reply)) handles.remove(token)?.close()
    }

    private fun replyText(replyTo: Messenger?, data: Bundle) {
        val handle = resolve(data)
        val destination = requireStage(data.getString(PdfEngineProtocol.K_DEST))
        val pages = data.getIntArray(PdfEngineProtocol.K_PAGES)
        engine.writeText(handle, pages, destination)
        replyArtifact(replyTo, data, PdfArtifactReceipt.seal(destination, engine.caps.textFileLimit()))
    }

    private fun replyPages(replyTo: Messenger?, data: Bundle) {
        val pages = engine.inspectPages(resolve(data))
        val indices = IntArray(pages.size)
        val media = FloatArray(pages.size * 4)
        val crop = FloatArray(pages.size * 4)
        val rotation = IntArray(pages.size)
        pages.forEachIndexed { index, page ->
            indices[index] = page.index
            media[index * 4] = page.mediaBox.x
            media[index * 4 + 1] = page.mediaBox.y
            media[index * 4 + 2] = page.mediaBox.width
            media[index * 4 + 3] = page.mediaBox.height
            crop[index * 4] = page.cropBox.x
            crop[index * 4 + 1] = page.cropBox.y
            crop[index * 4 + 2] = page.cropBox.width
            crop[index * 4 + 3] = page.cropBox.height
            rotation[index] = page.rotation
        }
        val reply = Bundle().apply {
            putBoolean(PdfEngineProtocol.K_OK, true)
            putIntArray(PdfEngineProtocol.K_PAGE_INDICES, indices)
            putFloatArray(PdfEngineProtocol.K_PAGE_MEDIA, media)
            putFloatArray(PdfEngineProtocol.K_PAGE_CROP, crop)
            putIntArray(PdfEngineProtocol.K_PAGE_ROTATION, rotation)
        }
        send(replyTo, data, reply)
    }

    private fun replyRender(replyTo: Messenger?, data: Bundle) {
        val handle = resolve(data)
        val destination = requireStage(data.getString(PdfEngineProtocol.K_DEST))
        engine.renderPage(
            handle,
            data.getInt(PdfEngineProtocol.K_PAGE),
            data.getInt("maxWidth"),
            data.getInt("maxHeight")
        ).use { rendered ->
            writeRender(rendered, destination)
        }
        replyArtifact(replyTo, data, PdfArtifactReceipt.seal(destination, engine.caps.renderFileLimit()))
    }

    private fun resolve(data: Bundle): DigitalPdfHandle {
        val token = data.getString(PdfEngineProtocol.K_HANDLE)
            ?: throw PdfEngineError.MalformedDocument("no engine handle")
        return handles[token] ?: throw PdfEngineError.Crashed(IllegalStateException("the engine handle is gone"))
    }

    private fun replyOk(replyTo: Messenger?, data: Bundle) {
        send(replyTo, data, Bundle().apply { putBoolean(PdfEngineProtocol.K_OK, true) })
    }

    private fun replyError(replyTo: Messenger?, data: Bundle, kind: String, message: String) {
        send(replyTo, data, Bundle().apply {
            putBoolean(PdfEngineProtocol.K_OK, false)
            putString(PdfEngineProtocol.K_KIND, kind)
            putString(PdfEngineProtocol.K_MESSAGE, message.take(512))
        })
    }

    private fun send(replyTo: Messenger?, request: Bundle, reply: Bundle): Boolean {
        val target = replyTo ?: return false
        reply.putLong(PdfEngineProtocol.K_REQUEST, request.getLong(PdfEngineProtocol.K_REQUEST))
        try {
            target.send(Message.obtain(null, PdfEngineProtocol.MSG_REPLY).apply { data = reply })
            return true
        } catch (_: android.os.TransactionTooLargeException) {
            // The reply is capped; a platform binder failure must not escape the executor.
        } catch (_: RemoteException) {
            // The caller is gone; nothing to report.
        }
        return false
    }

    private fun requireStage(path: String?): File {
        val file = File(requirePath(path))
        val parent = file.parentFile
        if (file.path != path || parent == null || parent.parentFile != filesDir.canonicalFile ||
            !parent.name.startsWith(REMOTE_DIR_PREFIX) || !file.name.startsWith("stage-") ||
            !file.isFile
        ) {
            throw PdfEngineError.UnsupportedFeature("the engine can write only to caller staging")
        }
        return file
    }

    private fun requirePath(path: String?): String {
        if (path.isNullOrEmpty()) throw PdfEngineError.MalformedDocument("no path")
        val file = File(path).absoluteFile
        val canonical = try {
            file.canonicalPath
        } catch (e: Exception) {
            throw PdfEngineError.MalformedDocument("invalid path")
        }
        val roots = listOf(filesDir, cacheDir, noBackupFilesDir)
        val allowed = roots.any { root ->
            val rootPath = root.canonicalPath
            canonical == rootPath || canonical.startsWith(rootPath + File.separator)
        }
        if (!allowed) throw PdfEngineError.UnsupportedFeature("a path outside the app's private roots")
        return canonical
    }

    override fun onDestroy() {
        val wasActive = active.get()
        engine.cancel()
        if (wasActive) {
            // A stopped service must not leave a non-cooperative parser running in this process.
            Process.killProcess(Process.myPid())
        }
        runCatching { engine.close() }
        handles.values.forEach { runCatching { it.close() } }
        handles.clear()
        executor.shutdownNow()
        if (::handlerThread.isInitialized) handlerThread.quitSafely()
        super.onDestroy()
    }

    private companion object {
        const val CANCEL_GRACE_MS = 5_000L
        const val MAX_HANDLES = 256
    }
}
