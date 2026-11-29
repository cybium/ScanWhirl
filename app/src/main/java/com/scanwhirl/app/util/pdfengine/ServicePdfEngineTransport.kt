package com.scanwhirl.app.util.pdfengine

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.DeadObjectException
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.RemoteException
import com.scanwhirl.app.pdf.engine.PdfRect
import java.io.File
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** Wire protocol shared by [RemoteDigitalPdfEngine] and the `:pdfengine` service. */
internal object PdfEngineProtocol {
    const val MSG_REQUEST = 1
    const val MSG_REPLY = 2

    const val OP_INSPECT = 1
    const val OP_OPEN = 2
    const val OP_BEGIN_EDIT = 3
    const val OP_CREATE_EMPTY = 4
    const val OP_COPY = 5
    const val OP_MERGE = 6
    const val OP_REORDER = 7
    const val OP_ROTATE = 8
    const val OP_DELETE = 9
    const val OP_OVERLAY = 10
    const val OP_REDACT = 11
    const val OP_SAVE_FULL = 12
    const val OP_EXTRACT_TEXT = 13
    const val OP_INSPECT_PAGES = 14
    const val OP_RENDER = 15
    const val OP_RELEASE = 16
    const val OP_CANCEL = 17
    const val OP_TEST_KILL = 18
    const val OP_PID = 19
    const val OP_TEST_HANG = 20
    const val OP_OVERLAY_FILE = 21
    const val OP_SPLIT = 22

    const val K_REQUEST = "request"
    const val K_OP = "op"
    const val K_PATH = "path"
    const val K_DEST = "dest"
    const val K_PASSWORD = "password"
    const val K_HANDLE = "handle"
    const val K_HANDLES = "handles"
    const val K_INDICES = "indices"
    const val K_ORDER = "order"
    const val K_PAGE = "page"
    const val K_DEGREES = "degrees"
    const val K_BOXES = "boxes"
    const val K_PNG_FILE = "pngFile"
    const val K_TEXT_FILE = "textFile"
    const val K_OVERLAY_FILE = "overlayFile"
    const val K_PAGES = "pages"
    const val K_PID = "pid"
    const val K_HANG_MS = "hangMs"
    const val K_RANGES = "ranges"
    const val K_TOKENS = "tokens"
    const val K_FILES = "files"
    const val K_PAGE_COUNTS = "pageCounts"
    const val K_DIGESTS = "digests"

    const val K_OK = "ok"
    const val K_KIND = "kind"
    const val K_MESSAGE = "message"
    const val K_FILE = "file"
    const val K_TOKEN = "token"
    const val K_PAGE_COUNT = "pageCount"
    const val K_WRITABLE = "writable"
    const val K_DIGEST = "digest"

    const val K_INSPECT_PAGES = "inspect.pages"
    const val K_INSPECT_BYTES = "inspect.bytes"
    const val K_INSPECT_VERSION = "inspect.version"
    const val K_INSPECT_TEXT = "inspect.hasText"
    const val K_INSPECT_ACRO = "inspect.acroForm"
    const val K_INSPECT_XFA = "inspect.xfa"
    const val K_INSPECT_EMBEDDED = "inspect.embedded"
    const val K_INSPECT_JS = "inspect.js"
    const val K_INSPECT_SIGNATURE = "inspect.signature"
    const val K_INSPECT_OPEN_ACTION = "inspect.openAction"
    const val K_INSPECT_ENCRYPTED = "inspect.encrypted"

    const val K_PAGE_INDICES = "page.indices"
    const val K_PAGE_MEDIA = "page.media"
    const val K_PAGE_CROP = "page.crop"
    const val K_PAGE_ROTATION = "page.rotation"
}

/**
 * Messenger client for the `:pdfengine` process. A binder call is synchronous with a
 * bounded wait; a real binder death is observed through `linkToDeath` and surfaced as
 * a typed transport crash, the service is unbound and the next call rebinds. No bind
 * callback is invoked while the bind lock is held.
 */
internal class ServicePdfEngineTransport(private val context: Context) : PdfEngineTransport {

    private val replies = ConcurrentHashMap<Long, ArrayBlockingQueue<Bundle>>()
    private val requestSeq = AtomicLong(0)
    private val lock = Any()
    private var messenger: Messenger? = null
    private var connection: ServiceConnection? = null
    private var binderRef: IBinder? = null
    private var bindingLatch: CountDownLatch? = null
    private var bindingFailed = false
    private var currentDeathLatch = CountDownLatch(1)
    private val pendingDeath = AtomicBoolean(false)
    private val closing = AtomicBoolean(false)
    private val intentionalUnbind = AtomicBoolean(false)
    private val replyMessenger = Messenger(Handler(Looper.getMainLooper()) { message ->
        if (message.what == PdfEngineProtocol.MSG_REPLY) {
            val data = message.data ?: return@Handler true
            val id = data.getLong(PdfEngineProtocol.K_REQUEST, -1L)
            replies[id]?.offer(data)
        }
        true
    })

    private fun ensureBound(timeoutMs: Long = BIND_TIMEOUT_MS) {
        val latch: CountDownLatch
        synchronized(lock) {
            if (pendingDeath.compareAndSet(true, false)) {
                throw TransportException.Crashed(IllegalStateException("the PDF engine binder died"))
            }
            if (messenger != null) return
            val existing = bindingLatch
            if (existing != null) {
                latch = existing
            } else {
                bindingFailed = false
                latch = CountDownLatch(1)
                bindingLatch = latch
                currentDeathLatch = CountDownLatch(1)
                val conn = object : ServiceConnection {
                    override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                        if (binder == null) {
                            onNullBinding(name)
                            return
                        }
                        synchronized(lock) {
                            binderRef = binder
                            messenger = Messenger(binder)
                            intentionalUnbind.set(false)
                            runCatching { binder.linkToDeath(deathRecipient, 0) }
                            bindingLatch?.countDown()
                            bindingLatch = null
                        }
                    }

                    override fun onServiceDisconnected(name: ComponentName?) {
                        onBinderDeath()
                    }

                    override fun onBindingDied(name: ComponentName?) {
                        onBinderDeath()
                    }

                    override fun onNullBinding(name: ComponentName?) {
                        synchronized(lock) {
                            bindingFailed = true
                            bindingLatch?.countDown()
                            bindingLatch = null
                            messenger = null
                            binderRef = null
                            connection = null
                        }
                    }
                }
                connection = conn
                val intent = Intent(context, PdfEngineService::class.java)
                val bound = try {
                    bindForTests?.invoke(intent, conn) ?: context.bindService(intent, conn, Context.BIND_AUTO_CREATE)
                } catch (e: SecurityException) {
                    bindingLatch = null
                    throw TransportException.Crashed(e)
                }
                if (!bound) {
                    bindingLatch = null
                    throw TransportException.Crashed(IllegalStateException("could not bind the PDF engine"))
                }
            }
        }
        if (!latch.await(timeoutMs, TimeUnit.MILLISECONDS)) {
            synchronized(lock) {
                if (bindingLatch === latch) bindingLatch = null
                messenger = null
                binderRef = null
                intentionalUnbind.set(true)
                connection?.let { runCatching { context.unbindService(it) } }
                connection = null
            }
            throw TransportException.Timeout("the PDF engine did not start")
        }
        val ready = synchronized(lock) { messenger != null && !bindingFailed }
        if (!ready) throw TransportException.Crashed(IllegalStateException("the PDF engine did not bind"))
    }

    /** Test seam: a null-binding callback runs without the bind lock being held by the waiter. */
    internal var bindForTests: ((Intent, ServiceConnection) -> Boolean)? = null

    private val deathRecipient = IBinder.DeathRecipient { onBinderDeath() }

    private fun onBinderDeath() {
        if (closing.get()) return
        if (intentionalUnbind.compareAndSet(true, false)) return
        pendingDeath.set(true)
        currentDeathLatch.countDown()
        synchronized(lock) {
            messenger = null
            binderRef = null
            bindingLatch?.countDown()
            bindingLatch = null
            connection?.let { runCatching { context.unbindService(it) } }
            connection = null
        }
        failPending()
    }

    private fun failPending() {
        val crashed = Bundle().apply {
            putBoolean(PdfEngineProtocol.K_OK, false)
            putString(PdfEngineProtocol.K_KIND, "Crashed")
            putString(PdfEngineProtocol.K_MESSAGE, "the PDF engine process stopped")
        }
        replies.values.forEach { it.offer(crashed) }
    }

    private fun markDead(observedDeath: Boolean) {
        if (observedDeath) {
            pendingDeath.set(true)
            currentDeathLatch.countDown()
        } else {
            intentionalUnbind.set(true)
        }
        synchronized(lock) {
            messenger = null
            binderRef = null
            bindingLatch = null
            connection?.let { runCatching { context.unbindService(it) } }
            connection = null
        }
        if (observedDeath) failPending()
    }

    private fun call(op: Int, data: Bundle, timeoutMs: Long = OP_TIMEOUT_MS): Bundle {
        ensureBound()
        val id = requestSeq.incrementAndGet()
        data.putLong(PdfEngineProtocol.K_REQUEST, id)
        data.putInt(PdfEngineProtocol.K_OP, op)
        val queue = ArrayBlockingQueue<Bundle>(1)
        replies[id] = queue
        try {
            val target = synchronized(lock) { messenger }
                ?: throw TransportException.Crashed(IllegalStateException("the PDF engine is not bound"))
            val message = Message.obtain(null, PdfEngineProtocol.MSG_REQUEST).apply {
                this.data = data
                replyTo = replyMessenger
            }
            try {
                target.send(message)
            } catch (e: DeadObjectException) {
                markDead(observedDeath = true)
                throw TransportException.Crashed(e)
            } catch (e: RemoteException) {
                markDead(observedDeath = true)
                throw TransportException.Crashed(e)
            } finally {
                data.getByteArray(PdfEngineProtocol.K_PASSWORD)?.fill(0)
                data.remove(PdfEngineProtocol.K_PASSWORD)
            }
            val reply = try {
                queue.poll(timeoutMs, TimeUnit.MILLISECONDS)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw TransportException.Cancelled()
            }
            if (reply == null) {
                markDead(observedDeath = false)
                runCatching { context.stopService(Intent(context, PdfEngineService::class.java)) }
                throw TransportException.Timeout("the PDF engine did not answer")
            }
            if (!reply.getBoolean(PdfEngineProtocol.K_OK, false)) {
                val kind = reply.getString(PdfEngineProtocol.K_KIND) ?: "Io"
                val messageText = reply.getString(PdfEngineProtocol.K_MESSAGE) ?: "the PDF engine refused"
                if (kind == "Crashed") {
                    throw TransportException.Crashed(IllegalStateException(messageText))
                }
                throw TransportException.Refused(kind, messageText)
            }
            return reply
        } finally {
            replies.remove(id)
            queue.clear()
        }
    }

    private fun oneWay(op: Int, data: Bundle = Bundle()) {
        data.putInt(PdfEngineProtocol.K_OP, op)
        data.putLong(PdfEngineProtocol.K_REQUEST, requestSeq.incrementAndGet())
        val target = synchronized(lock) { messenger } ?: return
        val message = Message.obtain(null, PdfEngineProtocol.MSG_REQUEST).apply {
            this.data = data
        }
        try {
            target.send(message)
        } catch (_: DeadObjectException) {
            markDead(observedDeath = true)
        } catch (_: RemoteException) {
            markDead(observedDeath = true)
        }
    }

    private fun handleOf(handle: TransportHandle): Bundle = Bundle().apply {
        putString(PdfEngineProtocol.K_HANDLE, handle.token)
    }

    override fun inspect(source: File, password: ByteArray?): PdfInspection {
        val data = Bundle().apply {
            putString(PdfEngineProtocol.K_PATH, source.absolutePath)
            if (password != null) putByteArray(PdfEngineProtocol.K_PASSWORD, password)
        }
        val reply = call(PdfEngineProtocol.OP_INSPECT, data)
        return PdfInspection(
            pageCount = reply.getInt(PdfEngineProtocol.K_INSPECT_PAGES),
            bytes = reply.getLong(PdfEngineProtocol.K_INSPECT_BYTES),
            version = reply.getString(PdfEngineProtocol.K_INSPECT_VERSION) ?: "",
            hasText = reply.getBoolean(PdfEngineProtocol.K_INSPECT_TEXT),
            hasAcroForm = reply.getBoolean(PdfEngineProtocol.K_INSPECT_ACRO),
            hasXfa = reply.getBoolean(PdfEngineProtocol.K_INSPECT_XFA),
            hasEmbeddedFiles = reply.getBoolean(PdfEngineProtocol.K_INSPECT_EMBEDDED),
            hasJavaScript = reply.getBoolean(PdfEngineProtocol.K_INSPECT_JS),
            hasSignature = reply.getBoolean(PdfEngineProtocol.K_INSPECT_SIGNATURE),
            hasOpenAction = reply.getBoolean(PdfEngineProtocol.K_INSPECT_OPEN_ACTION),
            sourceWasEncrypted = reply.getBoolean(PdfEngineProtocol.K_INSPECT_ENCRYPTED)
        )
    }

    override fun open(source: File, password: ByteArray?): TransportHandle {
        val data = Bundle().apply {
            putString(PdfEngineProtocol.K_PATH, source.absolutePath)
            if (password != null) putByteArray(PdfEngineProtocol.K_PASSWORD, password)
        }
        return handleFrom(call(PdfEngineProtocol.OP_OPEN, data))
    }

    override fun beginEdit(handle: TransportHandle): TransportHandle =
        handleFrom(call(PdfEngineProtocol.OP_BEGIN_EDIT, handleOf(handle)))

    override fun createEmpty(destination: File): TransportHandle =
        handleFrom(call(PdfEngineProtocol.OP_CREATE_EMPTY, Bundle().apply {
            putString(PdfEngineProtocol.K_DEST, destination.absolutePath)
        }))

    override fun copyPages(handle: TransportHandle, indices: IntArray, destination: File): TransportHandle =
        handleFrom(call(PdfEngineProtocol.OP_COPY, handleOf(handle).apply {
            putIntArray(PdfEngineProtocol.K_INDICES, indices)
            putString(PdfEngineProtocol.K_DEST, destination.absolutePath)
        }))

    override fun merge(handles: List<TransportHandle>, destination: File): TransportHandle =
        handleFrom(call(PdfEngineProtocol.OP_MERGE, Bundle().apply {
            putStringArray(PdfEngineProtocol.K_HANDLES, handles.map { it.token ?: "" }.toTypedArray())
            putString(PdfEngineProtocol.K_DEST, destination.absolutePath)
        }))

    override fun reorder(handle: TransportHandle, order: IntArray) {
        call(PdfEngineProtocol.OP_REORDER, handleOf(handle).apply {
            putIntArray(PdfEngineProtocol.K_ORDER, order)
        })
    }

    override fun rotate(handle: TransportHandle, pageIndex: Int, degrees: Int) {
        call(PdfEngineProtocol.OP_ROTATE, handleOf(handle).apply {
            putInt(PdfEngineProtocol.K_PAGE, pageIndex)
            putInt(PdfEngineProtocol.K_DEGREES, degrees)
        })
    }

    override fun delete(handle: TransportHandle, indices: IntArray): Int =
        call(PdfEngineProtocol.OP_DELETE, handleOf(handle).apply {
            putIntArray(PdfEngineProtocol.K_INDICES, indices)
        }).getInt(PdfEngineProtocol.K_PAGE_COUNT)

    override fun overlay(handle: TransportHandle, payload: File) {
        call(PdfEngineProtocol.OP_OVERLAY_FILE, handleOf(handle).apply {
            putString(PdfEngineProtocol.K_OVERLAY_FILE, payload.absolutePath)
        })
    }

    override fun redact(
        source: TransportHandle,
        pageIndex: Int,
        boxes: List<PdfRect>,
        destination: File
    ): TransportHandle = handleFrom(call(PdfEngineProtocol.OP_REDACT, handleOf(source).apply {
        putInt(PdfEngineProtocol.K_PAGE, pageIndex)
        val values = FloatArray(boxes.size * 4)
        boxes.forEachIndexed { index, box ->
            values[index * 4] = box.x
            values[index * 4 + 1] = box.y
            values[index * 4 + 2] = box.width
            values[index * 4 + 3] = box.height
        }
        putFloatArray(PdfEngineProtocol.K_BOXES, values)
        putString(PdfEngineProtocol.K_DEST, destination.absolutePath)
    }))

    override fun saveFull(handle: TransportHandle, destination: File): TransportHandle =
        handleFrom(call(PdfEngineProtocol.OP_SAVE_FULL, handleOf(handle).apply {
            putString(PdfEngineProtocol.K_DEST, destination.absolutePath)
        }))

    override fun split(
        handle: TransportHandle,
        ranges: List<IntRange>,
        destinationDir: File
    ): List<TransportHandle> {
        val flat = IntArray(ranges.size * 2)
        ranges.forEachIndexed { index, range ->
            flat[index * 2] = range.first
            flat[index * 2 + 1] = range.last
        }
        val reply = call(PdfEngineProtocol.OP_SPLIT, handleOf(handle).apply {
            putIntArray(PdfEngineProtocol.K_RANGES, flat)
            putString(PdfEngineProtocol.K_DEST, destinationDir.absolutePath)
        })
        val tokens = reply.getStringArray(PdfEngineProtocol.K_TOKENS) ?: emptyArray()
        val files = reply.getStringArray(PdfEngineProtocol.K_FILES) ?: emptyArray()
        val counts = reply.getIntArray(PdfEngineProtocol.K_PAGE_COUNTS) ?: IntArray(0)
        val digests = reply.getStringArray(PdfEngineProtocol.K_DIGESTS) ?: emptyArray()
        if (tokens.size != ranges.size || files.size != ranges.size ||
            counts.size != ranges.size || digests.size != ranges.size) {
            throw TransportException.Refused("VerificationFailed", "the engine returned an incomplete split")
        }
        return ranges.indices.map { index ->
            TransportHandle(tokens[index], File(files[index]), counts[index], writable = false, digest = digests[index])
        }
    }

    override fun extractText(handle: TransportHandle, pages: IntArray?, destination: File) {
        call(PdfEngineProtocol.OP_EXTRACT_TEXT, handleOf(handle).apply {
            if (pages != null) putIntArray(PdfEngineProtocol.K_PAGES, pages)
            putString(PdfEngineProtocol.K_DEST, destination.absolutePath)
        })
    }

    override fun inspectPages(handle: TransportHandle): List<PdfPageInfo> {
        val reply = call(PdfEngineProtocol.OP_INSPECT_PAGES, handleOf(handle))
        val indices = reply.getIntArray(PdfEngineProtocol.K_PAGE_INDICES) ?: IntArray(0)
        val media = reply.getFloatArray(PdfEngineProtocol.K_PAGE_MEDIA) ?: FloatArray(0)
        val crop = reply.getFloatArray(PdfEngineProtocol.K_PAGE_CROP) ?: FloatArray(0)
        val rotation = reply.getIntArray(PdfEngineProtocol.K_PAGE_ROTATION) ?: IntArray(0)
        return indices.indices.map { i ->
            PdfPageInfo(
                indices[i],
                PdfRect(media[i * 4], media[i * 4 + 1], media[i * 4 + 2], media[i * 4 + 3]),
                PdfRect(crop[i * 4], crop[i * 4 + 1], crop[i * 4 + 2], crop[i * 4 + 3]),
                rotation[i]
            )
        }
    }

    override fun renderPage(
        handle: TransportHandle,
        pageIndex: Int,
        maxWidthPx: Int,
        maxHeightPx: Int,
        destination: File
    ) {
        call(PdfEngineProtocol.OP_RENDER, handleOf(handle).apply {
            putInt(PdfEngineProtocol.K_PAGE, pageIndex)
            putInt("maxWidth", maxWidthPx)
            putInt("maxHeight", maxHeightPx)
            putString(PdfEngineProtocol.K_DEST, destination.absolutePath)
        })
    }

    override fun release(handle: TransportHandle) {
        val token = handle.token ?: return
        oneWay(PdfEngineProtocol.OP_RELEASE, Bundle().apply {
            putString(PdfEngineProtocol.K_HANDLE, token)
        })
    }

    override fun cancel() {
        oneWay(PdfEngineProtocol.OP_CANCEL)
    }

    internal fun servicePidForTests(): Int =
        call(PdfEngineProtocol.OP_PID, Bundle()).getInt(PdfEngineProtocol.K_PID)

    /**
     * Sends the test kill and waits for a real binder death. Returns the pre-kill PID.
     * It never throws a locally fabricated Crashed; if the kill is lost it throws a
     * timeout, which the test must treat as a failure.
     */
    internal fun forceDeathForTests(): Int {
        ensureBound()
        val before = servicePidForTests()
        val latch = synchronized(lock) { currentDeathLatch }
        oneWay(PdfEngineProtocol.OP_TEST_KILL)
        if (!latch.await(DEATH_TIMEOUT_MS, TimeUnit.MILLISECONDS) || !pendingDeath.get()) {
            throw TransportException.Timeout("the test service did not die")
        }
        return before
    }

    internal fun testTimeoutForTests() {
        val data = Bundle().apply { putInt(PdfEngineProtocol.K_HANG_MS, 5_000) }
        call(PdfEngineProtocol.OP_TEST_HANG, data, timeoutMs = 1_000)
    }

    private fun handleFrom(reply: Bundle): TransportHandle = TransportHandle(
        reply.getString(PdfEngineProtocol.K_TOKEN),
        File(reply.getString(PdfEngineProtocol.K_FILE) ?: ""),
        reply.getInt(PdfEngineProtocol.K_PAGE_COUNT),
        reply.getBoolean(PdfEngineProtocol.K_WRITABLE),
        reply.getString(PdfEngineProtocol.K_DIGEST) ?: ""
    )

    override fun close() {
        closing.set(true)
        synchronized(lock) {
            connection?.let { runCatching { context.unbindService(it) } }
            binderRef?.let { runCatching { it.unlinkToDeath(deathRecipient, 0) } }
            connection = null
            binderRef = null
            messenger = null
        }
        runCatching { context.stopService(Intent(context, PdfEngineService::class.java)) }
        replies.clear()
    }

    private companion object {
        const val BIND_TIMEOUT_MS = 10_000L
        const val OP_TIMEOUT_MS = 120_000L
        const val DEATH_TIMEOUT_MS = 15_000L
    }
}
