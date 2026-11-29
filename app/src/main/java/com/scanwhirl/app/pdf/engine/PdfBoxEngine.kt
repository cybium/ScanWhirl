package com.scanwhirl.app.pdf.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Looper
import android.os.Process
import com.scanwhirl.app.util.Durable
import com.scanwhirl.app.util.PdfDecryptor
import com.scanwhirl.app.util.PdfEncryptor
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.multipdf.PDFMergerUtility
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream.AppendMode
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.rendering.ImageType
import com.tom_roush.pdfbox.rendering.PDFRenderer
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.charset.Charset
import java.util.Collections
import java.util.concurrent.Callable
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * PDFBox page-object engine. One private worker thread; no PDFBox class is loaded
 * on cold start. Bouncy Castle is absent: every password operation is delegated to
 * the app's pure-JCA PdfEncryptor/PdfDecryptor. A conservative probe decides whether
 * a file may be plain; PDFBox also has to agree (no /Encrypt, not encrypted) after the
 * load, and any security-handler or missing-BC failure is mapped to a typed error.
 */
class PdfBoxEngine @JvmOverloads constructor(
    private val context: Context,
    workDir: File = File(context.applicationContext.filesDir, "pdf-engine-private"),
    private val budgets: PdfEngineBudgets = PdfEngineBudgets(),
    private val enforceWorkerThread: Boolean = true,
    private val memoryUsage: () -> MemoryUsageSetting = { MemoryUsageSetting.setupMainMemoryOnly() }
) : PdfEngine {

    private val executor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "scanwhirl-pdf-engine").apply { isDaemon = true }
    }
    private val cancelled = AtomicBoolean(false)
    private val sequence = AtomicLong(0)
    private val engineId = "${Process.myPid()}-${System.nanoTime()}"
    private val dir = workDir.apply { mkdirs() }
    private val opTemps = ThreadLocal<MutableList<File>>()
    private val retained = Collections.synchronizedList(mutableListOf<File>())
    private var ready = false

    /**
     * Test-only seam: forces the probe to say Absent, so the post-load checks and the
     * typed security-handler mapping can be proved to stand on their own.
     */
    internal var forceProbeAbsentForTests = false

    /** Set by [decryptToTemp] on this single-worker engine for the current open. */
    private var lastDecryptAccess: PdfPermissions? = null

    override val isCancelled: Boolean get() = cancelled.get()

    init {
        synchronized(activeEngines) { activeEngines.add(engineId) }
        sweep()
    }

    /**
     * Removes plaintext staging not owned by a live engine in this process. A second
     * engine can never delete the first engine's handle plaintext.
     */
    private fun sweep() {
        val owned = synchronized(activeEngines) { activeEngines.toSet() }
        context.filesDir.listFiles { f ->
            f.name.startsWith(TEMP_PREFIX) && owned.none { id -> f.name.contains("-$id-") }
        }?.forEach { it.delete() }
        dir.listFiles()?.forEach { it.delete() }
    }

    /** Test-only visibility for the encryption gate's three-state answer. */
    internal fun encryptionProbeName(raw: ByteArray): String = encryptionProbe(raw).name

    /** Test-only visibility for the structural protection evidence, including damaged trailers. */
    internal fun protectionEvidenceForTests(raw: ByteArray): Boolean = originalProtectionEvidence(raw)

    /** Test-only visibility for this engine's temp-hygiene assertions. */
    internal fun stagedTempPaths(): List<File> =
        (context.filesDir.listFiles { f ->
            f.name.startsWith(TEMP_PREFIX) && f.name.contains("-$engineId-")
        }?.toList().orEmpty() + (dir.listFiles()?.toList().orEmpty())).sortedBy { it.name }

    private fun temp(name: String): File {
        val fileName = "$TEMP_PREFIX$engineId-${sequence.incrementAndGet()}-$name.pdf"
        // MODE_PRIVATE creates 0600; never use writeBytes/default umask for plaintext.
        context.openFileOutput(fileName, Context.MODE_PRIVATE).use { }
        val file = File(context.filesDir, fileName)
        opTemps.get()?.add(file)
        return file
    }

    /** Keeps an intentionally long-lived (handle-owned) decrypt temp out of op cleanup. */
    private fun retain(file: File) {
        opTemps.get()?.remove(file)
        retained.add(file)
    }

    private fun <T> execute(block: () -> T): T {
        if (executor.isShutdown) throw PdfEngineError.Cancelled()
        if (enforceWorkerThread && Looper.myLooper() == Looper.getMainLooper()) {
            throw IllegalStateException("PdfEngine must not be called on the main thread")
        }
        return try {
            executor.submit(Callable {
                // The registry must live on the worker: temp() runs inside this Callable.
                val temps = mutableListOf<File>()
                opTemps.set(temps)
                try {
                    if (cancelled.get()) throw PdfEngineError.Cancelled()
                    block()
                } finally {
                    temps.forEach { it.delete() }
                    opTemps.remove()
                }
            }).get()
        } catch (e: CancellationException) {
            throw PdfEngineError.Cancelled()
        } catch (e: ExecutionException) {
            throw mapError(e.cause ?: e)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw PdfEngineError.Cancelled()
        }
    }

    private fun mapError(t: Throwable): PdfEngineError = when (t) {
        is PdfEngineError -> t
        is PdfDecryptor.WrongPassword -> PdfEngineError.InvalidPassword()
        is PdfDecryptor.UnsupportedScheme -> PdfEngineError.UnsupportedFeature(
            t.message ?: "a password format ScanWhirl cannot open"
        )
        is PdfDecryptor.Unsupported, is PdfDecryptor.CannotRewrite ->
            PdfEngineError.MalformedDocument(t.message ?: "unreadable password protection")
        is OutOfMemoryError -> PdfEngineError.LimitExceeded("memory")
        is StackOverflowError -> PdfEngineError.MalformedDocument("a recursive PDF structure")
        is Durable.SyncException -> PdfEngineError.Io(t)
        else -> {
            // No Bouncy Castle class on the classpath and any security-handler failure are
            // always typed: an encrypted file must never surface as an untyped crash.
            if (isSecurityHandlerFailure(t)) {
                if (isPublicKeySecurity(t)) {
                    PdfEngineError.UnsupportedFeature("a certificate-protected PDF")
                } else if (namesPasswordProblem(t)) {
                    PdfEngineError.InvalidPassword()
                } else {
                    PdfEngineError.UnsupportedFeature("a password protection this build cannot open")
                }
            } else when (t) {
                is IOException -> PdfEngineError.MalformedDocument(t.message ?: "unreadable PDF")
                is IllegalArgumentException, is IndexOutOfBoundsException ->
                    PdfEngineError.MalformedDocument(t.message ?: "invalid input")
                else -> PdfEngineError.Io(t)
            }
        }
    }

    /** Missing BC classes and PDFBox's encryption package: a typed refusal, never a crash. */
    private fun isSecurityHandlerFailure(t: Throwable): Boolean {
        var current: Throwable? = t
        while (current != null) {
            val name = current.javaClass.name
            if (name == INVALID_PASSWORD_EXCEPTION || name.startsWith("org.bouncycastle.") ||
                name.startsWith("com.tom_roush.pdfbox.pdmodel.encryption.")
            ) {
                return true
            }
            if (current is NoClassDefFoundError || current is ClassNotFoundException) return true
            if (current is LinkageError) {
                val message = current.message?.lowercase().orEmpty()
                if (message.contains("bouncycastle") || message.contains("encryption")) return true
            }
            if (current is IOException && current.stackTrace.any {
                    it.className.startsWith("com.tom_roush.pdfbox.pdmodel.encryption.") ||
                        (it.className.startsWith("com.tom_roush.pdfbox.pdfparser.") &&
                            it.methodName.contains("Decryption", ignoreCase = true))
                }
            ) {
                return true
            }
            current = current.cause
        }
        return false
    }

    private fun namesPasswordProblem(t: Throwable): Boolean {
        var current: Throwable? = t
        while (current != null) {
            if (current.javaClass.name == INVALID_PASSWORD_EXCEPTION) return true
            val message = current.message?.lowercase().orEmpty()
            if (message.contains("password") || message.contains("decrypt")) return true
            current = current.cause
        }
        return false
    }

    /** Streaming literal-byte search with a small carry window; no whole-file String. */
    private fun containsBytes(file: File, token: String, started: Long): Boolean {
        val needle = token.toByteArray(Charsets.ISO_8859_1)
        if (needle.isEmpty() || file.length() < needle.size) return false
        val buffer = ByteArray(64 * 1024)
        var carry = 0
        file.inputStream().use { input ->
            while (true) {
                checkCancelled()
                deadline(started)
                val read = input.read(buffer, carry, buffer.size - carry)
                if (read < 0) return false
                val total = carry + read
                var index = 0
                val last = total - needle.size
                while (index <= last) {
                    var match = true
                    for (offset in needle.indices) {
                        if (buffer[index + offset] != needle[offset]) {
                            match = false
                            break
                        }
                    }
                    if (match) return true
                    index++
                }
                carry = minOf(needle.size - 1, total)
                System.arraycopy(buffer, total - carry, buffer, 0, carry)
            }
        }
    }

    /**
     * Public-key (certificate) security needs Bouncy Castle and a certificate the app
     * does not have. It must stay `UnsupportedFeature` even when PDFBox phrases its
     * refusal as a password problem.
     */
    private fun isPublicKeySecurity(t: Throwable): Boolean {
        var current: Throwable? = t
        while (current != null) {
            if (current.javaClass.name.contains("PublicKeySecurityHandler")) return true
            if (current.stackTrace.any {
                    it.className.contains("PublicKeySecurityHandler") ||
                        it.className.contains("pkcs7", ignoreCase = true)
                }
            ) {
                return true
            }
            current = current.cause
        }
        return false
    }

    private fun ensureReady() {
        if (!ready) {
            PDFBoxResourceLoader.init(context.applicationContext)
            if (!PDFBoxResourceLoader.isReady()) {
                throw PdfEngineError.VerificationFailed("PDFBox resource loader")
            }
            sweep()
            ready = true
        }
    }

    private fun checkCancelled() {
        if (cancelled.get()) throw PdfEngineError.Cancelled()
    }

    private fun deadline(started: Long) {
        if ((System.nanoTime() - started) / 1_000_000L > budgets.wallTimeMs) {
            throw PdfEngineError.LimitExceeded("wall time")
        }
    }

    private fun checkedInput(file: File, started: Long = System.nanoTime()): File {
        checkCancelled()
        deadline(started)
        if (!file.isFile || file.length() <= 0L) {
            throw PdfEngineError.MalformedDocument("the source file is missing or empty")
        }
        if (file.length() > budgets.maxInputBytes) throw PdfEngineError.LimitExceeded("input bytes")
        return file
    }

    /**
     * Every PDFBox load goes through here, so a missing Bouncy Castle class or a security
     * handler failure is mapped to a typed error even when it is thrown by `load` itself.
     * Unless [allowEncrypted] is set, a document PDFBox reports as encrypted is closed and
     * refused before any page or text access.
     */
    private fun loadDocument(file: File, started: Long, allowEncrypted: Boolean = false): PDDocument {
        val doc = try {
            PDDocument.load(checkedInput(file, started), memoryUsage())
        } catch (t: Throwable) {
            throw mapError(t)
        }
        if (!allowEncrypted && isEncryptedDocument(doc)) {
            doc.close()
            throw PdfEngineError.UnsupportedFeature(
                "a password-protected PDF; open it with its password first"
            )
        }
        return doc
    }

    private fun isEncryptedDocument(doc: PDDocument): Boolean =
        doc.isEncrypted || doc.document.trailer?.containsKey(COSName.ENCRYPT) == true

    /**
     * Defense in depth for the plain fast path: if PDFBox still reports encryption after
     * the probe said Absent, close it and decrypt the ORIGINAL bytes through PdfDecryptor.
     * Returns the open document and the plain file it came from; the caller owns both.
     */
    private fun loadPlainGuarded(
        raw: ByteArray,
        file: File,
        password: String?,
        alreadyDecrypted: File?,
        started: Long,
        keepDecrypted: Boolean
    ): Pair<PDDocument, File> {
        val first = try {
            loadDocument(file, started, allowEncrypted = true)
        } catch (e: PdfEngineError) {
            // PDFBox may reject an encrypted document before it can be inspected. If the
            // probe said plain, that is still a probe bug: recover through the app decryptor.
            if (alreadyDecrypted == null &&
                (e is PdfEngineError.InvalidPassword || e is PdfEngineError.UnsupportedFeature)
            ) {
                return decryptAndLoad(raw, password, started, keepDecrypted)
            }
            throw e
        }
        if (alreadyDecrypted != null) {
            if (isEncryptedDocument(first)) {
                first.close()
                throw PdfEngineError.UnsupportedFeature("an /Encrypt dictionary ScanWhirl cannot read")
            }
            if (keepDecrypted) retain(alreadyDecrypted)
            return first to file
        }
        if (!isEncryptedDocument(first)) return first to file
        first.close()
        return decryptAndLoad(raw, password, started, keepDecrypted)
    }

    /** The post-load re-route: decrypt the ORIGINAL bytes, then load and re-check them. */
    private fun decryptAndLoad(
        raw: ByteArray,
        password: String?,
        started: Long,
        keepDecrypted: Boolean
    ): Pair<PDDocument, File> {
        val forced = decryptToTemp(raw, password.orEmpty(), force = true)
            ?: throw PdfEngineError.UnsupportedFeature("an /Encrypt dictionary ScanWhirl cannot read")
        val doc = loadDocument(forced, started, allowEncrypted = true)
        if (isEncryptedDocument(doc)) {
            doc.close()
            throw PdfEngineError.UnsupportedFeature("an /Encrypt dictionary ScanWhirl cannot read")
        }
        if (keepDecrypted) retain(forced)
        return doc to forced
    }

    private enum class EncryptionProbe { Absent, Present, Unknown }

    /**
     * Decides whether a file carries an /Encrypt key before any decryptor work.
     *
     * Section selection mirrors PDFBox 2.0.27's lenient COSParser: the last `%%EOF` in
     * its 2048-byte lookup window, then the last `startxref` before that marker. Bytes
     * after that `%%EOF` that are not whitespace make the result Unknown, as does any
     * section that is not a real xref table or a structurally valid `/Type /XRef`
     * stream. A string- and comment-aware lexical scan then flags any dictionary (classic
     * trailer or xref stream) carrying an /Encrypt key anywhere in the file, which is what
     * PDFBox's lenient `rebuildTrailer()` recovery can re-attach to the trailer.
     *
     * Absent therefore means: the PDFBox-selected section chain has no /Encrypt and no
     * dictionary in the file has one either. Present means the app decryptor must run.
     * Unknown means neither could be proved, and the caller runs PdfDecryptor, whose own
     * parser either types the refusal or confirms there is no encryption.
     */
    private fun encryptionProbe(raw: ByteArray): EncryptionProbe {
        if (forceProbeAbsentForTests) return EncryptionProbe.Absent
        var chain = EncryptionProbe.Unknown
        val eof = lastEofMarker(raw)
        if (eof != null) {
            var trailingClean = true
            for (i in eof + EOF_MARKER.length until raw.size) {
                if (!isPdfWhitespace(raw[i])) {
                    trailingClean = false
                    break
                }
            }
            val marker = if (trailingClean) lastStartxrefBefore(raw, eof) else null
            val first = marker?.let { trailerOffset(raw, it + STARTXREF.length) }
            if (first != null) chain = probeTrailerChain(raw, first)
        }
        if (chain == EncryptionProbe.Present) return EncryptionProbe.Present

        val dictionaries = scanEncryptDictionaries(raw)
        if (dictionaries == EncryptionProbe.Present) return EncryptionProbe.Present
        if (scanTolerantEncryptionDictionaries(raw)) return EncryptionProbe.Present
        val trailers = scanMalformedTrailers(raw)
        if (trailers == EncryptionProbe.Present) return EncryptionProbe.Present
        if (chain == EncryptionProbe.Unknown || dictionaries == EncryptionProbe.Unknown ||
            trailers == EncryptionProbe.Unknown
        ) {
            return EncryptionProbe.Unknown
        }
        return EncryptionProbe.Absent
    }

    /** Last `%%EOF` inside PDFBox's 2048-byte trailing lookup window. */
    private fun lastEofMarker(raw: ByteArray): Int? {
        val from = maxOf(0, raw.size - EOF_LOOKUP_BYTES)
        var i = raw.size - EOF_MARKER.length
        while (i >= from) {
            if (matchesAt(raw, i, EOF_MARKER)) return i
            i--
        }
        return null
    }

    /** Last `startxref` strictly before [limit] (the effective `%%EOF`). */
    private fun lastStartxrefBefore(raw: ByteArray, limit: Int): Int? {
        var i = limit - STARTXREF.length
        while (i >= 0) {
            if (matchesAt(raw, i, STARTXREF)) return i
            i--
        }
        return null
    }

    private fun matchesAt(raw: ByteArray, at: Int, text: String): Boolean {
        if (at < 0 || at + text.length > raw.size) return false
        for (i in text.indices) if (raw[at + i] != text[i].code.toByte()) return false
        return true
    }

    private fun isPdfWhitespace(byte: Byte): Boolean {
        val c = byte.toInt() and 0xFF
        return c == 0 || c == 9 || c == 10 || c == 12 || c == 13 || c == 32
    }

    private fun trailerOffset(raw: ByteArray, from: Int): Int? {
        val c = ProbeCursor(raw, from)
        c.skip()
        val value = c.readLong() ?: return null
        return if (value > 0 && value < raw.size) value.toInt() else null
    }

    private fun probeTrailerChain(raw: ByteArray, first: Int): EncryptionProbe {
        val pending = ArrayDeque<Int>()
        pending.addLast(first)
        val visited = HashSet<Int>()
        while (pending.isNotEmpty()) {
            if (visited.size >= MAX_PROBE_SECTIONS) return EncryptionProbe.Unknown
            val offset = pending.removeFirst()
            if (offset <= 0 || offset >= raw.size) return EncryptionProbe.Unknown
            if (!visited.add(offset)) continue
            val section = readTrailerSection(raw, offset) ?: return EncryptionProbe.Unknown
            if (section.hasEncrypt) return EncryptionProbe.Present
            section.links.forEach { pending.addLast(it) }
        }
        return EncryptionProbe.Absent
    }

    /**
     * Lexical scan for any dictionary with a top-level /Encrypt key, outside strings and
     * comments. PDFBox's lenient trailer rebuild scans the whole file for a `trailer`
     * dictionary and copies /Encrypt from it, so trusting only the startxref section
     * would leave that recovery route open.
     */
    private fun scanEncryptDictionaries(raw: ByteArray): EncryptionProbe {
        val c = ProbeCursor(raw, 0)
        var examined = 0
        while (true) {
            c.skip()
            if (c.pos >= c.size) return EncryptionProbe.Absent
            when {
                c.peek() == '('.code -> {
                    val at = c.pos
                    // A literal that never closes is binary data, not a PDF string.
                    if (!skipProbeLiteral(c)) c.pos = at + 1
                }
                c.peek() == '<'.code && c.peekNext() == '<'.code -> {
                    if (++examined > MAX_PROBE_DICTIONARIES) return EncryptionProbe.Unknown
                    val at = c.pos
                    val entries = readProbeDictionary(c, 0)
                    if (entries == null) {
                        if (tolerantEncryptionDictionary(raw, at)) return EncryptionProbe.Present
                        c.pos = at + 2
                    } else {
                        val type = entries["Type"]?.name
                        val filter = entries["Filter"]?.name
                        val encryptionDictionary = filter != null &&
                            entries.containsKey("O") && entries.containsKey("U") &&
                            entries.containsKey("P")
                        val publicKey = filter == "Adobe.PubSec" &&
                            (entries.containsKey("Recipients") || entries.containsKey("SubFilter"))
                        val xrefEncrypt = type == "XRef" && entries.containsKey("Encrypt")
                        if (encryptionDictionary || publicKey || xrefEncrypt ||
                            tolerantEncryptionDictionary(raw, at)
                        ) {
                            return EncryptionProbe.Present
                        }
                        val after = c.pos
                        c.skip()
                        if (c.word("stream")) {
                            if (!skipProbeStream(c)) c.pos = after
                        } else {
                            c.pos = after
                        }
                    }
                }
                c.peek() == '<'.code -> {
                    val at = c.pos
                    if (!skipProbeHex(c)) c.pos = at + 1
                }
                c.peek() == '/'.code -> {
                    if (c.readName() == null) c.pos++
                }
                else -> {
                    val before = c.pos
                    c.readToken()
                    if (c.pos == before) c.pos++
                }
            }
        }
    }

    /**
     * Tolerant structural check for one top-level object dictionary. Used only when the
     * strict probe cannot parse a binary `/O`/`/U` literal; it skips strings, comments and
     * hex strings, requires the dictionary to end its object, and requires a known handler
     * with the key material.
     */
    private fun tolerantEncryptionDictionary(raw: ByteArray, start: Int): Boolean {
        if (start + 1 >= raw.size || raw[start] != '<'.code.toByte() || raw[start + 1] != '<'.code.toByte()) {
            return false
        }
        var pos = start
        var depth = 0
        var filter: String? = null
        var expectFilter = false
        val keys = HashSet<String>()
        while (pos < raw.size) {
            val ch = raw[pos].toInt() and 0xFF
            when {
                ch == '('.code -> {
                    pos++
                    var escaped = false
                    while (pos < raw.size) {
                        val c = raw[pos].toInt() and 0xFF
                        pos++
                        if (escaped) {
                            escaped = false
                        } else if (c == '\\'.code) {
                            escaped = true
                        } else if (c == ')'.code) {
                            break
                        }
                    }
                    expectFilter = false
                }
                ch == '<'.code && pos + 1 < raw.size && raw[pos + 1] == '<'.code.toByte() -> {
                    depth++
                    pos += 2
                }
                ch == '>'.code && pos + 1 < raw.size && raw[pos + 1] == '>'.code.toByte() -> {
                    depth--
                    pos += 2
                    if (depth == 0) break
                }
                ch == '<'.code -> {
                    pos++
                    while (pos < raw.size && raw[pos] != '>'.code.toByte()) pos++
                    if (pos < raw.size) pos++
                    expectFilter = false
                }
                ch == '%'.code -> {
                    while (pos < raw.size && raw[pos] != '\n'.code.toByte() &&
                        raw[pos] != '\r'.code.toByte()
                    ) pos++
                }
                ch == '/'.code -> {
                    val cursor = ProbeCursor(raw, pos)
                    val name = cursor.readName()
                    if (name == null) {
                        pos++
                    } else {
                        pos = cursor.pos
                        if (expectFilter) {
                            filter = name
                            expectFilter = false
                        } else {
                            keys += name
                            expectFilter = name == "Filter"
                        }
                    }
                }
                else -> pos++
            }
        }
        if (depth != 0) return false
        return when (filter) {
            "Standard" -> keys.containsAll(setOf("O", "U", "P"))
            "Adobe.PubSec" -> keys.contains("Recipients") || keys.contains("SubFilter")
            else -> false
        }
    }

    /**
     * Last-resort structural scan when binary encrypted data desynchronises the lexical walk:
     * visit every `<<` that is not inside a comment, a literal/hex string or a stream body, and
     * test that dictionary with the tolerant parser. Strings, comments and stream data are
     * skipped exactly because a bare `/Encrypt` or `/Filter` token there is not evidence.
     */
    private fun scanTolerantEncryptionDictionaries(raw: ByteArray): Boolean {
        var index = 0
        var examined = 0
        while (index + 1 < raw.size) {
            val ch = raw[index].toInt() and 0xFF
            when {
                ch == '%'.code -> {
                    while (index < raw.size && raw[index] != 0x0A.toByte() &&
                        raw[index] != 0x0D.toByte()
                    ) index++
                }
                ch == '('.code -> {
                    index++
                    var depth = 1
                    while (index < raw.size && depth > 0) {
                        val c = raw[index].toInt() and 0xFF
                        index++
                        if (c == '\\'.code) {
                            if (index < raw.size) index++
                        } else if (c == '('.code) {
                            depth++
                        } else if (c == ')'.code) {
                            depth--
                        }
                    }
                }
                ch == '<'.code && raw[index + 1] == '<'.code.toByte() -> {
                    if (++examined > MAX_PROBE_DICTIONARIES) return false
                    if (tolerantEncryptionDictionary(raw, index)) return true
                    index += 2
                }
                ch == '<'.code -> {
                    index++
                    while (index < raw.size && raw[index] != '>'.code.toByte()) index++
                    if (index < raw.size) index++
                }
                ch == 's'.code && matchesAt(raw, index, "stream") &&
                    (index == 0 || isPdfWhitespace(raw[index - 1]) ||
                        raw[index - 1] == '>'.code.toByte()) -> {
                    val c = ProbeCursor(raw, index + "stream".length)
                    if (skipProbeStream(c)) {
                        index = c.pos
                    } else {
                        index += "stream".length
                    }
                }
                else -> index++
            }
        }
        return false
    }

    /** Skip raw stream data so binary bytes cannot be mistaken for PDF dictionaries. */
    private fun skipProbeStream(c: ProbeCursor): Boolean {
        if (c.pos < c.size && c.raw[c.pos] == '\r'.code.toByte()) {
            c.pos++
            if (c.pos < c.size && c.raw[c.pos] == '\n'.code.toByte()) c.pos++
        } else if (c.pos < c.size && c.raw[c.pos] == '\n'.code.toByte()) {
            c.pos++
        }
        var index = c.pos
        while (index + "endstream".length <= c.size) {
            if (matchesAt(c.raw, index, "endstream")) {
                c.pos = index + "endstream".length
                return true
            }
            index++
        }
        return false
    }

    /**
     * A `trailer` keyword followed by a dictionary that cannot be parsed leaves the
     * question open: PDFBox's repair may still read it. Parsed dictionaries are handled
     * by [scanEncryptDictionaries]; this pass only adds the fail-closed Unknown.
     */
    private fun scanMalformedTrailers(raw: ByteArray): EncryptionProbe {
        var before = raw.size
        var examined = 0
        while (true) {
            val at = lastTokenBefore(raw, TRAILER_MARKER, before)
            if (at < 0) return EncryptionProbe.Absent
            before = at
            val c = ProbeCursor(raw, at + TRAILER_MARKER.length)
            c.skip()
            if (c.pos >= c.size || c.peek() != '<'.code || c.peekNext() != '<'.code) continue
            if (++examined > MAX_PROBE_TRAILERS) return EncryptionProbe.Unknown
            val entries = readProbeDictionary(c, 0) ?: return EncryptionProbe.Unknown
            if (entries.containsKey("Encrypt")) return EncryptionProbe.Present
        }
    }

    private fun lastTokenBefore(raw: ByteArray, text: String, before: Int): Int {
        var i = minOf(before, raw.size) - text.length
        while (i >= 0) {
            if (matchesAt(raw, i, text)) return i
            i--
        }
        return -1
    }

    private class TrailerSection(val hasEncrypt: Boolean, val links: List<Int>)

    /** Parses one xref section: either a classic table plus trailer, or one xref stream object. */
    private fun readTrailerSection(raw: ByteArray, offset: Int): TrailerSection? {
        val c = ProbeCursor(raw, offset)
        c.skip()
        val entries: Map<String, ProbeValue>
        if (c.word("xref")) {
            if (!skipProbeXrefTable(c)) return null
            c.skip()
            entries = readProbeDictionary(c, 0) ?: return null
        } else {
            // startxref points at an xref stream object: `<number> <gen> obj << … >>`.
            if (c.readLong() == null) return null
            c.skip()
            if (c.readLong() == null) return null
            c.skip()
            if (!c.word("obj")) return null
            c.skip()
            entries = readProbeDictionary(c, 0) ?: return null
            if (!isGenuineXrefStream(c, entries)) return null
        }
        val links = ArrayList<Int>(2)
        for (name in listOf("Prev", "XRefStm")) {
            if (!entries.containsKey(name)) continue
            val link = entries[name]?.integer ?: return null
            if (link <= 0 || link >= raw.size) return null
            links += link.toInt()
        }
        return TrailerSection(entries.containsKey("Encrypt"), links)
    }

    /**
     * A non-classic startxref target must be a real xref stream, not any dictionary
     * object: `/Type /XRef`, a 3-number `/W`, a direct `/Length`, and a `stream` body
     * closed by `endstream`. Anything else is Unknown.
     */
    private fun isGenuineXrefStream(c: ProbeCursor, entries: Map<String, ProbeValue>): Boolean {
        if (entries["Type"]?.name != "XRef") return false
        val widths = entries["W"]?.array ?: return false
        if (widths.size != 3) return false
        var total = 0L
        for (width in widths) {
            val value = width.integer ?: return false
            if (value < 0 || value > 8) return false
            total += value
        }
        if (total <= 0) return false
        val length = entries["Length"]?.integer ?: return false
        if (length < 0 || length > c.size) return false
        c.skip()
        if (!c.word("stream")) return false
        if (c.pos >= c.size) return false
        if (c.peek() == '\r'.code) {
            c.pos++
            if (c.pos < c.size && c.peek() == '\n'.code) c.pos++
        } else if (c.peek() == '\n'.code) {
            c.pos++
        } else {
            return false
        }
        val bodyEnd = c.pos.toLong() + length
        if (bodyEnd > c.size) return false
        c.pos = bodyEnd.toInt()
        c.skip()
        return c.word("endstream")
    }

    private fun skipProbeXrefTable(c: ProbeCursor): Boolean {
        var rows = 0L
        while (true) {
            c.skip()
            if (c.pos >= c.size) return false
            if (c.atWord("trailer")) {
                c.pos += "trailer".length
                return true
            }
            val first = c.readLong() ?: return false
            c.skip()
            val count = c.readLong() ?: return false
            if (first < 0 || count < 0 || count > MAX_PROBE_XREF_ROWS) return false
            rows += count
            if (rows > MAX_PROBE_XREF_ROWS) return false
            var row = 0L
            while (row < count) {
                c.skip()
                if (c.readLong() == null) return false
                c.skip()
                if (c.readLong() == null) return false
                c.skip()
                val type = c.readToken()
                if (type != "n" && type != "f") return false
                row++
            }
        }
    }

    /** Top-level dictionary entries; a nested `/Encrypt` is a value, never a trailer key. */
    private fun readProbeDictionary(c: ProbeCursor, depth: Int): Map<String, ProbeValue>? {
        if (depth > MAX_PROBE_DEPTH) return null
        c.skip()
        if (c.peek() != '<'.code || c.peekNext() != '<'.code) return null
        c.pos += 2
        val entries = HashMap<String, ProbeValue>()
        while (true) {
            c.skip()
            if (c.pos >= c.size) return null
            if (c.peek() == '>'.code && c.peekNext() == '>'.code) {
                c.pos += 2
                return entries
            }
            if (c.peek() != '/'.code) return null
            val key = c.readName() ?: return null
            val value = skipProbeValue(c, depth + 1) ?: return null
            if (entries.size >= MAX_PROBE_KEYS) return null
            entries[key] = value
        }
    }

    private class ProbeValue(
        val integer: Long? = null,
        val name: String? = null,
        val array: List<ProbeValue>? = null
    )

    /**
     * Skips any PDF value, honouring lexical rules: a `%` inside a literal or hex
     * string is content, not a comment, so it can never hide the rest of the trailer.
     */
    private fun skipProbeValue(c: ProbeCursor, depth: Int): ProbeValue? {
        if (depth > MAX_PROBE_DEPTH) return null
        c.skip()
        if (c.pos >= c.size) return null
        when (c.peek()) {
            '('.code -> return if (skipProbeLiteral(c)) ProbeValue() else null
            '<'.code -> {
                if (c.peekNext() == '<'.code) {
                    return if (readProbeDictionary(c, depth + 1) != null) ProbeValue() else null
                }
                return if (skipProbeHex(c)) ProbeValue() else null
            }
            '['.code -> {
                c.pos++
                val items = ArrayList<ProbeValue>()
                while (true) {
                    c.skip()
                    if (c.pos >= c.size) return null
                    if (c.peek() == ']'.code) {
                        c.pos++
                        return ProbeValue(array = items)
                    }
                    if (items.size >= MAX_PROBE_ARRAY) return null
                    items += skipProbeValue(c, depth + 1) ?: return null
                }
            }
            '/'.code -> {
                val name = c.readName() ?: return null
                return ProbeValue(name = name)
            }
            else -> {
                val token = c.readToken()
                if (token.isEmpty()) return null
                if (token.length <= 10 && token.all { it in '0'..'9' }) {
                    val after = c.pos
                    c.skip()
                    if (c.readLong() != null) {
                        c.skip()
                        if (c.word("R")) return ProbeValue() // a reference, not a plain integer
                    }
                    c.pos = after
                    return ProbeValue(token.toLongOrNull())
                }
                return ProbeValue()
            }
        }
    }

    private fun skipProbeLiteral(c: ProbeCursor): Boolean {
        if (c.peek() != '('.code) return false
        val start = c.pos
        c.pos++
        var depth = 1
        while (c.pos < c.size) {
            if (c.pos - start > MAX_PROBE_LITERAL) return false
            val ch = c.raw[c.pos].toInt() and 0xFF
            c.pos++
            when {
                ch == '\\'.code -> {
                    if (c.pos >= c.size) return false
                    c.pos++
                }
                ch == '('.code -> depth++
                ch == ')'.code -> {
                    depth--
                    if (depth == 0) return true
                }
            }
        }
        return false
    }

    private fun skipProbeHex(c: ProbeCursor): Boolean {
        if (c.peek() != '<'.code) return false
        c.pos++
        while (c.pos < c.size) {
            val ch = c.raw[c.pos].toInt() and 0xFF
            c.pos++
            if (ch == '>'.code) return true
        }
        return false
    }

    /**
     * Plain files skip the decryptor entirely; encrypted and unparseable files go through
     * it, and a genuinely unsupported scheme is a typed refusal before PDFBox sees bytes.
     */
    /**
     * Verified standard-handler fallback for a structurally protected layout the app's JCA
     * rewriter still refuses (for example an encrypted attachment with a per-stream `/Crypt`
     * filter, or a filter/predictor outside the rewriter). The password is authenticated by
     * PDFBox's standard handler; a wrong password never reaches the save, and a repaired plain
     * document is refused rather than classified as unprotected.
     */
    private fun standardDecryptToTemp(source: File, password: String?, started: Long): File? {
        if (containsBytes(source, PUBLIC_KEY_FILTER, started)) {
            throw PdfEngineError.UnsupportedFeature("this PDF uses certificate protection")
        }
        val doc = try {
            PDDocument.load(source, password.orEmpty(), memoryUsage())
        } catch (t: Throwable) {
            throw mapError(t)
        }
        var temp: File? = null
        try {
            if (!doc.isEncrypted) {
                // The structural evidence said protected, but PDFBox did not authenticate a
                // handler. Never return these bytes as plain.
                throw PdfEngineError.UnsupportedFeature(
                    "the password protection could not be authenticated"
                )
            }
            val access = doc.currentAccessPermission
            lastDecryptAccess = PdfPermissions(
                owner = access.isOwnerPermission,
                canExtract = access.isOwnerPermission || access.canExtractContent(),
                canPrint = access.isOwnerPermission || access.canPrint(),
                canModify = access.isOwnerPermission || access.canModify()
            )
            doc.setAllSecurityToBeRemoved(true)
            val out = temp("standard")
            temp = out
            saveBounded(doc, out, started)
            val pages = doc.numberOfPages
            loadDocument(out, started).use { verified ->
                if (isEncryptedDocument(verified)) {
                    throw PdfEngineError.UnsupportedFeature(
                        "an /Encrypt dictionary ScanWhirl cannot read"
                    )
                }
                if (verified.numberOfPages != pages) {
                    throw PdfEngineError.VerificationFailed("protected page count changed")
                }
            }
            return out
        } catch (t: Throwable) {
            temp?.delete()
            throw mapError(t)
        } finally {
            doc.close()
        }
    }

    private fun decryptToTemp(
        raw: ByteArray,
        password: String,
        force: Boolean = false
    ): File? {
        lastDecryptAccess = null
        val probe = encryptionProbe(raw)
        if (probe == EncryptionProbe.Absent && !force) return null
        val access = try {
            PdfDecryptor.decryptWithAccess(raw, password)
        } catch (e: PdfDecryptor.WrongPassword) {
            throw PdfEngineError.InvalidPassword()
        } catch (e: PdfDecryptor.UnsupportedScheme) {
            if (e.message == NO_ENCRYPTION_MESSAGE) {
                // Only trust "no encryption" when our own probe could not parse the trailer.
                if (!force && probe == EncryptionProbe.Unknown) return null
                throw PdfEngineError.UnsupportedFeature("an /Encrypt dictionary ScanWhirl cannot read")
            }
            // Real encrypted-but-unsupported scheme: never hand those bytes to PDFBox.
            throw PdfEngineError.UnsupportedFeature(
                e.message ?: "a password format ScanWhirl cannot open"
            )
        } catch (e: PdfDecryptor.Unsupported) {
            if (force || probe == EncryptionProbe.Present || originalProtectionEvidence(raw)) {
                throw PdfEngineError.UnsupportedFeature("the password protection could not be read")
            }
            throw PdfEngineError.MalformedDocument(e.message ?: "unreadable password protection")
        }
        lastDecryptAccess = PdfPermissions.fromBits(access.permissions, access.owner)
        val out = temp("plain")
        try {
            checkCancelled()
            if (access.plain.size.toLong() > budgets.maxOutputBytes) {
                throw PdfEngineError.LimitExceeded("decrypted PDF bytes")
            }
            Durable.writeFile(out, access.plain)
            return out
        } catch (t: Throwable) {
            out.delete()
            throw t
        } finally {
            access.plain.fill(0)
        }
    }

    /**
     * Structural protection evidence only: a `/Encrypt` key in a trailer or xref-stream
     * dictionary, or a standalone object dictionary with an encryption `/Filter` and the
     * required `/O`, `/U`, `/P` entries. A bare `/Encrypt` name in content, a string, a
     * comment or a damaged trailer is not evidence.
     */
    private fun originalProtectionEvidence(raw: ByteArray): Boolean =
        encryptionProbe(raw) == EncryptionProbe.Present

    /** A usable trailer/xref chain that names an /Encrypt entry. */
    private fun trailerChainProtected(raw: ByteArray): Boolean {
        val eof = lastEofMarker(raw) ?: return false
        val marker = lastStartxrefBefore(raw, eof) ?: return false
        val first = trailerOffset(raw, marker + STARTXREF.length) ?: return false
        return probeTrailerChain(raw, first) == EncryptionProbe.Present
    }

    /**
     * The standard-handler fallback is allowed only when the protected structure has a
     * trailer/xref `/Encrypt` entry. A standalone encryption dictionary in a document
     * with no usable xref stays a hard refusal (the damaged-trailer regression).
     */
    private fun standardFallbackEligible(raw: ByteArray): Boolean {
        if (trailerChainProtected(raw)) return true
        if (scanMalformedTrailers(raw) == EncryptionProbe.Present) return true
        if (!hasXrefStreamDictionary(raw)) return false
        return encryptionProbe(raw) == EncryptionProbe.Present
    }

    private fun hasXrefStreamDictionary(raw: ByteArray): Boolean {
        var index = 0
        while (index + 6 < raw.size) {
            if (matchesAt(raw, index, "/Type")) {
                var cursor = index + 5
                while (cursor < raw.size && isPdfWhitespace(raw[cursor])) cursor++
                if (matchesAt(raw, cursor, "/XRef")) return true
            }
            index++
        }
        return false
    }

    /** Replace without deleting the old file first; sync file and both directory entries. */
    private fun atomicReplace(from: File, to: File) {
        checkOutput(from)
        Durable.syncFile(from)
        if (!Durable.renameSeam(from, to)) {
            throw PdfEngineError.Io(IOException("Could not replace ${to.name} atomically"))
        }
        Durable.syncDir(to.parentFile ?: to.absoluteFile.parentFile)
        Durable.syncDir(from.parentFile ?: from.absoluteFile.parentFile)
    }

    private fun checkOutput(file: File) {
        if (file.length() > budgets.maxOutputBytes) throw PdfEngineError.LimitExceeded("output bytes")
    }

    /** Fails in the middle of a write, not only at publish time. */
    private inner class BoundedOutputStream(
        private val delegate: OutputStream,
        private val started: Long
    ) : OutputStream() {
        private var written = 0L
        override fun write(byte: Int) {
            count(1)
            delegate.write(byte)
        }
        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            count(length.toLong())
            delegate.write(bytes, offset, length)
        }
        private fun count(n: Long) {
            written += n
            if (written > budgets.maxOutputBytes) throw PdfEngineError.LimitExceeded("output bytes")
            deadline(started)
        }
        override fun flush() = delegate.flush()
        override fun close() = delegate.close()
    }

    /** Every write path is bounded in-flight, not only checked at publish time. */
    private fun saveBounded(doc: PDDocument, file: File, started: Long) {
        try {
            FileOutputStream(file).use { stream ->
                doc.save(BoundedOutputStream(stream, started))
            }
        } catch (e: PdfEngineError) {
            throw e
        } catch (e: IOException) {
            throw PdfEngineError.Io(e)
        }
        deadline(started)
    }

    private fun textOf(file: File, password: String? = null, page: Int = 0): String {
        val started = System.nanoTime()
        val raw = checkedInput(file, started).readBytes()
        val decrypted = decryptToTemp(raw, password.orEmpty())
        if (decrypted != null && password.isNullOrEmpty()) throw PdfEngineError.InvalidPassword()
        val (doc, _) = loadPlainGuarded(
            raw, decrypted ?: file, password, decrypted, started, keepDecrypted = false
        )
        doc.use {
            val first = if (page > 0) page else 1
            val last = if (page > 0) page else it.numberOfPages
            val out = StringBuilder()
            var total = 0L
            for (current in first..last) {
                checkCancelled()
                deadline(started)
                if (pageContentBytes(it, current - 1, started) > budgets.maxTextContentBytes) {
                    throw PdfEngineError.LimitExceeded("text content bytes")
                }
                val stripper = BoundedTextStripper(started)
                stripper.startPage = current
                stripper.endPage = current
                val text = stripper.getText(it)
                if (text.length > budgets.maxTextCharsPage) {
                    throw PdfEngineError.LimitExceeded("text page characters")
                }
                val bytes = text.toByteArray(Charsets.UTF_8).size.toLong()
                if (bytes > budgets.maxTextPageBytes) {
                    throw PdfEngineError.LimitExceeded("text page bytes")
                }
                total += bytes
                if (total > budgets.maxTextBytes) {
                    throw PdfEngineError.LimitExceeded("text result bytes")
                }
                if (out.length + text.length > budgets.maxTextChars) {
                    throw PdfEngineError.LimitExceeded("text result characters")
                }
                out.append(text)
            }
            return out.toString()
        }
    }

    /** Decoded content-stream bytes for one page, bounded by the content budget. */
    private fun pageContentBytes(doc: PDDocument, pageIndex: Int, started: Long): Long {
        val page = doc.getPage(pageIndex)
        var total = 0L
        val streams = page.contentStreams
        while (streams.hasNext()) {
            streams.next().createInputStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    checkCancelled()
                    deadline(started)
                    val read = input.read(buffer)
                    if (read < 0) break
                    total += read
                    if (total > budgets.maxTextContentBytes) return total
                }
            }
        }
        return total
    }

    /** One page of text, refusing before PDFTextStripper retains an unbounded glyph list. */
    private inner class BoundedTextStripper(private val started: Long) : PDFTextStripper() {
        private var glyphs = 0L
        override fun processTextPosition(text: TextPosition) {
            glyphs += 1
            if (glyphs > budgets.maxTextGlyphs) {
                throw PdfEngineError.LimitExceeded("text glyphs")
            }
            if (glyphs % 1024L == 0L) deadline(started)
            super.processTextPosition(text)
        }
    }

    /** Drops carriers that could hide data on a page we otherwise keep digital. */
    private fun sanitizePage(page: PDPage) {
        val dict = page.cosObject
        for (name in listOf("Annots", "Names", "AA", "Metadata", "StructParents", "PieceInfo")) {
            dict.removeItem(COSName.getPDFName(name))
        }
    }

    // ------------------------------------------------------------------ operations

    override fun open(source: File, password: String?): PdfHandle = execute {
        ensureReady()
        try {
            strictOpen(source, password)
        } catch (e: PdfEngineError) {
            // Only plain structural repair is a fallback. A protection refusal is final.
            if (e is PdfEngineError.MalformedDocument &&
                !originalProtectionEvidence(source.readBytes())
            ) {
                lenientOpen(source)
            } else {
                throw e
            }
        }
    }

    override fun openLenient(source: File, password: String?): PdfHandle = execute {
        ensureReady()
        val started = System.nanoTime()
        val raw = checkedInput(source, started).readBytes()
        if (originalProtectionEvidence(raw)) strictOpen(source, password) else lenientOpen(source)
    }

    private fun strictOpen(source: File, password: String?): PdfHandle {
        val started = System.nanoTime()
        val input = checkedInput(source, started)
        val raw = input.readBytes()
        val sourceSawEncrypt = originalProtectionEvidence(raw)
        val decrypted = try {
            decryptToTemp(raw, password.orEmpty(), force = sourceSawEncrypt)
        } catch (e: PdfEngineError) {
            val handlerRefusal = e is PdfEngineError.UnsupportedFeature &&
                e.message.orEmpty().let {
                    it.contains("certificate", ignoreCase = true) ||
                        it.contains("security handler", ignoreCase = true) ||
                        it.contains("standard password format", ignoreCase = true)
                }
            if (sourceSawEncrypt && standardFallbackEligible(raw) && !handlerRefusal &&
                (e is PdfEngineError.UnsupportedFeature || e is PdfEngineError.MalformedDocument)
            ) {
                standardDecryptToTemp(input, password, started) ?: throw e
            } else {
                throw e
            }
        }
        val plain = decrypted ?: input
        val (doc, loaded) = loadPlainGuarded(
            raw, plain, password, decrypted, started, keepDecrypted = false
        )
        val sourceEncrypted = decrypted != null || loaded.canonicalFile != input.canonicalFile
        try {
            val handle = doc.use {
                if (it.numberOfPages > budgets.maxPages) {
                    throw PdfEngineError.LimitExceeded("page count")
                }
                deadline(started)
                val permissions = if (sourceEncrypted) {
                    lastDecryptAccess ?: throw PdfEngineError.UnsupportedFeature("unverified PDF permissions")
                } else PdfPermissions.ALL
                PdfHandle(loaded.canonicalFile, it.numberOfPages, sourceEncrypted, permissions)
            }
            if (sourceEncrypted) retain(loaded)
            return handle
        } catch (t: Throwable) {
            if (sourceEncrypted) loaded.delete()
            throw t
        }
    }

    /** Repair plain structure only; no password or PDFBox security rewrite. */
    private fun lenientOpen(source: File): PdfHandle {
        val started = System.nanoTime()
        val input = checkedInput(source, started)
        if (containsBytes(input, PUBLIC_KEY_FILTER, started)) {
            // Public-key security needs Bouncy Castle and a certificate this build does
            // not have; never let PDFBox reach its security handler with raw bytes.
            throw PdfEngineError.UnsupportedFeature("a certificate-protected PDF")
        }
        if (originalProtectionEvidence(input.readBytes())) {
            throw PdfEngineError.UnsupportedFeature(
                "the password protection could not be authenticated"
            )
        }
        var repairedBasis: File? = null
        val loaded: Pair<PDDocument, File?> = try {
            loadWithDelimiterRepairs(input, started)
        } catch (t: Throwable) {
            val mapped = mapError(t)
            val message = mapped.message.orEmpty()
            val basis = when {
                mapped is PdfEngineError.MalformedDocument &&
                    message.contains("Header", ignoreCase = true) &&
                    !hasPdfHeader(input) ->
                    prependPdfHeader(input, started)
                mapped is PdfEngineError.MalformedDocument &&
                    message.contains("Missing root object", ignoreCase = true) ->
                    repairMissingRoot(input, started) ?: throw mapped
                else -> throw mapped
            }
            repairedBasis = basis
            try {
                loadWithDelimiterRepairs(basis, started)
            } catch (t2: Throwable) {
                basis.delete()
                throw mapError(t2)
            }
        }
        val doc = loaded.first
        val headerRepair = loaded.second ?: repairedBasis
        if (loaded.second != null && repairedBasis != null && loaded.second != repairedBasis) {
            repairedBasis.delete()
        }
        try {
            if (isEncryptedDocument(doc)) {
                throw PdfEngineError.UnsupportedFeature("unverified PDF encryption")
            }
            if (doc.numberOfPages > budgets.maxPages) {
                throw PdfEngineError.LimitExceeded("page count")
            }
            val xref = doc.document.xrefTable
            if (xref != null && xref.size > MAX_LENIENT_OBJECTS) {
                throw PdfEngineError.LimitExceeded("xref rows")
            }
            if (doc.document.objects.size > MAX_LENIENT_OBJECTS) {
                throw PdfEngineError.LimitExceeded("object count")
            }
            deadline(started)
            val plain = headerRepair ?: input
            if (headerRepair != null) retain(headerRepair)
            return PdfHandle(plain.canonicalFile, doc.numberOfPages)
        } catch (t: Throwable) {
            headerRepair?.delete()
            throw mapError(t)
        } finally {
            doc.close()
        }
    }

    /**
     * PDFBox 2 sometimes reads one delimiter too many (`... /Type /Catalog >> >>`).
     * Replace only the reported `>` with a space, preserving every xref offset, and
     * retry a bounded number of times. Anything else is a typed refusal.
     */
    private fun loadWithDelimiterRepairs(
        file: File,
        started: Long
    ): Pair<PDDocument, File?> {
        var current = file
        var repaired: File? = null
        var attempts = 0
        while (true) {
            try {
                return loadDocument(current, started) to repaired
            } catch (t: Throwable) {
                val mapped = mapError(t)
                val message = mapped.message.orEmpty()
                if (attempts >= 4 || mapped !is PdfEngineError.MalformedDocument ||
                    !message.contains("Unknown dir object", ignoreCase = true) ||
                    containsBytes(current, "/Encrypt", started)
                ) {
                    repaired?.delete()
                    throw mapped
                }
                val offset = Regex("offset (\\d+)").find(message)
                    ?.groupValues?.get(1)?.toIntOrNull() ?: throw mapped
                if (offset !in 0 until current.length().toInt()) throw mapped
                if (readByteAt(current, offset, started) != '>'.code.toByte()) throw mapped
                val next = replaceByte(current, offset, ' '.code.toByte(), started)
                repaired?.delete()
                repaired = next
                current = next
                attempts++
            }
        }
    }

    private fun hasPdfHeader(file: File): Boolean {
        val length = minOf(file.length(), 1024L).toInt()
        if (length <= 0) return false
        val head = ByteArray(length)
        try {
            java.io.FileInputStream(file).use { input ->
                var read = 0
                while (read < length) {
                    val count = input.read(head, read, length - read)
                    if (count < 0) break
                    read += count
                }
            }
        } catch (e: IOException) {
            throw PdfEngineError.Io(e)
        }
        val marker = "%PDF-".toByteArray(Charsets.ISO_8859_1)
        outer@ for (index in 0..head.size - marker.size) {
            for (offset in marker.indices) {
                if (head[index + offset] != marker[offset]) continue@outer
            }
            return true
        }
        return false
    }

    /** A parser needs a header; prepend one without touching the original bytes. */
    private fun prependPdfHeader(file: File, started: Long): File {
        val repaired = temp("header")
        try {
            FileOutputStream(repaired).use { output ->
                output.write("%PDF-1.4\n".toByteArray(Charsets.ISO_8859_1))
                file.inputStream().use { input ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        checkCancelled()
                        deadline(started)
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                    }
                }
            }
        } catch (e: PdfEngineError) {
            repaired.delete()
            throw e
        } catch (e: IOException) {
            repaired.delete()
            throw PdfEngineError.Io(e)
        }
        return repaired
    }

    /**
     * A classic trailer can name a catalog without the generation (`/Root 5 R`) or omit
     * `/Root` entirely. Find a real `/Catalog` object and splice a valid `/Root` into
     * the trailer; the xref offsets are before the trailer and stay valid.
     */
    private fun repairMissingRoot(file: File, started: Long): File? {
        if (file.length() <= 0L || file.length() > 16L * 1024 * 1024) return null
        deadline(started)
        val raw = try {
            file.readBytes()
        } catch (e: IOException) {
            throw PdfEngineError.Io(e)
        }
        val catalog = findCatalogObject(raw)
        val trailer = findTrailerDictionary(raw) ?: return null
        val (open, close) = trailer
        val existing = indexOfAscii(raw, "/Root", open, close)
        val replacement = "/Root $catalog 0 R".toByteArray(Charsets.ISO_8859_1)
        val patched = if (existing >= 0) {
            var end = existing + 5
            while (end < close && raw[end].toInt().toChar().isWhitespace()) end++
            while (end < close && raw[end].toInt().toChar().isDigit()) end++
            while (end < close && raw[end].toInt().toChar().isWhitespace()) end++
            if (end >= close || raw[end] != 'R'.code.toByte()) return null
            splice(raw, existing, end + 1, replacement)
        } else {
            splice(raw, close, close, " $replacement ".toByteArray(Charsets.ISO_8859_1))
        }
        val repaired = temp("root")
        try {
            Durable.writeFile(repaired, patched)
        } catch (e: PdfEngineError) {
            repaired.delete()
            throw e
        }
        return repaired
    }

    private fun findCatalogObject(raw: ByteArray): Int? {
        var index = 0
        while (true) {
            index = indexOfAscii(raw, "/Catalog", index, raw.size)
            if (index < 0) return null
            val from = maxOf(0, index - 2048)
            val prefix = String(raw, from, index - from, Charsets.ISO_8859_1)
            val match = Regex("(\\d+)\\s+\\d+\\s+obj\\b").findAll(prefix).lastOrNull()
            if (match != null) {
                match.groupValues[1].toIntOrNull()?.let { return it }
            }
            index += "/Catalog".length
        }
    }

    private fun findTrailerDictionary(raw: ByteArray): Pair<Int, Int>? {
        val trailer = lastIndexOfAscii(raw, "trailer")
        if (trailer < 0) return null
        var open = trailer + "trailer".length
        while (open + 1 < raw.size && !(raw[open] == '<'.code.toByte() && raw[open + 1] == '<'.code.toByte())) {
            open++
        }
        if (open + 1 >= raw.size) return null
        var depth = 0
        var index = open
        while (index + 1 < raw.size) {
            if (raw[index] == '<'.code.toByte() && raw[index + 1] == '<'.code.toByte()) {
                depth++
                index += 2
            } else if (raw[index] == '>'.code.toByte() && raw[index + 1] == '>'.code.toByte()) {
                depth--
                if (depth == 0) return (open + 2) to index
                index += 2
            } else {
                index++
            }
        }
        return null
    }

    private fun indexOfAscii(raw: ByteArray, token: String, from: Int, to: Int): Int {
        val needle = token.toByteArray(Charsets.ISO_8859_1)
        val last = to - needle.size
        outer@ for (index in from..last) {
            for (offset in needle.indices) {
                if (raw[index + offset] != needle[offset]) continue@outer
            }
            return index
        }
        return -1
    }

    private fun lastIndexOfAscii(raw: ByteArray, token: String): Int {
        val needle = token.toByteArray(Charsets.ISO_8859_1)
        for (index in raw.size - needle.size downTo 0) {
            var match = true
            for (offset in needle.indices) {
                if (raw[index + offset] != needle[offset]) {
                    match = false
                    break
                }
            }
            if (match) return index
        }
        return -1
    }

    private fun splice(raw: ByteArray, start: Int, end: Int, replacement: ByteArray): ByteArray {
        val out = ByteArray(raw.size - (end - start) + replacement.size)
        System.arraycopy(raw, 0, out, 0, start)
        System.arraycopy(replacement, 0, out, start, replacement.size)
        System.arraycopy(raw, end, out, start + replacement.size, raw.size - end)
        return out
    }

    private fun readByteAt(file: File, offset: Int, started: Long): Byte {
        deadline(started)
        try {
            java.io.RandomAccessFile(file, "r").use { random ->
                random.seek(offset.toLong())
                return random.readByte()
            }
        } catch (e: IOException) {
            throw PdfEngineError.Io(e)
        }
    }

    /** Replace one bad delimiter in a temp copy; every xref offset stays the same. */
    private fun replaceByte(file: File, offset: Int, value: Byte, started: Long): File {
        val repaired = temp("repair")
        try {
            java.io.FileInputStream(file).use { input ->
                FileOutputStream(repaired).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var position = 0L
                    while (true) {
                        checkCancelled()
                        deadline(started)
                        val read = input.read(buffer)
                        if (read < 0) break
                        if (offset >= position && offset < position + read) {
                            buffer[(offset - position).toInt()] = value
                        }
                        output.write(buffer, 0, read)
                        position += read
                    }
                }
            }
        } catch (e: PdfEngineError) {
            repaired.delete()
            throw e
        } catch (e: IOException) {
            repaired.delete()
            throw PdfEngineError.Io(e)
        }
        return repaired
    }

    override fun copyPages(source: PdfHandle, indices: IntArray, destination: String): PdfHandle = execute {
        ensureReady()
        val started = System.nanoTime()
        if (indices.isEmpty()) throw PdfEngineError.MalformedDocument("no pages were selected")
        if (indices.size > budgets.maxPages) throw PdfEngineError.LimitExceeded("page count")
        val out = temp("copy")
        loadDocument(source.file, started).use { src ->
            if (indices.any { it !in 0 until src.numberOfPages }) {
                throw PdfEngineError.MalformedDocument("page index outside the document")
            }
            PDDocument().use { doc ->
                for (index in indices) {
                    checkCancelled()
                    deadline(started)
                    doc.importPage(src.getPage(index))
                }
                saveBounded(doc, out, started)
            }
        }
        deadline(started)
        verifyPages(out, indices.size, started)
        val target = File(destination)
        atomicReplace(out, target)
        PdfHandle(target.canonicalFile, indices.size)
    }

    override fun reorder(handle: PdfHandle, order: IntArray) = execute {
        ensureReady()
        val started = System.nanoTime()
        if (order.size != handle.pageCount || order.toSet() != (0 until handle.pageCount).toSet()) {
            throw PdfEngineError.MalformedDocument("reorder needs each page exactly once")
        }
        val out = temp("reorder")
        loadDocument(handle.file, started).use { src ->
            PDDocument().use { doc ->
                for (index in order) {
                    checkCancelled()
                    deadline(started)
                    doc.importPage(src.getPage(index))
                }
                saveBounded(doc, out, started)
            }
        }
        deadline(started)
        verifyPages(out, order.size, started)
        atomicReplace(out, handle.file)
        Unit
    }

    override fun rotate(handle: PdfHandle, pageIndex: Int, degrees: Int) = execute {
        ensureReady()
        val started = System.nanoTime()
        if (degrees % 90 != 0) throw PdfEngineError.MalformedDocument("rotation must be a multiple of 90")
        val out = temp("rotate")
        var expected = 0
        var actualPages = 0
        loadDocument(handle.file, started).use { doc ->
            actualPages = doc.numberOfPages
            if (pageIndex !in 0 until actualPages) {
                throw PdfEngineError.MalformedDocument("page index outside the document")
            }
            val page = doc.getPage(pageIndex)
            expected = ((page.rotation + degrees) % 360 + 360) % 360
            page.rotation = expected
            saveBounded(doc, out, started)
        }
        deadline(started)
        verifyPages(out, actualPages, started)
        loadDocument(out, started).use { doc ->
            if (doc.getPage(pageIndex).rotation != expected) {
                throw PdfEngineError.VerificationFailed("rotation was not preserved")
            }
        }
        atomicReplace(out, handle.file)
        Unit
    }

    override fun delete(handle: PdfHandle, indices: IntArray) = execute {
        ensureReady()
        val started = System.nanoTime()
        val unique = indices.toSet()
        if (unique.isEmpty() || unique.any { it !in 0 until handle.pageCount }) {
            throw PdfEngineError.MalformedDocument("page index outside the document")
        }
        val out = temp("delete")
        var actualPages = 0
        loadDocument(handle.file, started).use { doc ->
            actualPages = doc.numberOfPages
            for (index in unique.sortedDescending()) {
                checkCancelled()
                deadline(started)
                doc.removePage(index)
            }
            saveBounded(doc, out, started)
        }
        deadline(started)
        verifyPages(out, actualPages - unique.size, started)
        atomicReplace(out, handle.file)
        Unit
    }

    override fun merge(sources: List<File>, destination: String): PdfHandle = execute {
        ensureReady()
        val started = System.nanoTime()
        if (sources.size < 2) throw PdfEngineError.MalformedDocument("merge needs at least two files")
        var expected = 0
        for (source in sources) {
            loadDocument(source, started).use { doc ->
                expected += doc.numberOfPages
                if (expected > budgets.maxPages) throw PdfEngineError.LimitExceeded("page count")
            }
        }
        val out = temp("merge")
        val merger = PDFMergerUtility().apply {
            for (source in sources) addSource(checkedInput(source, started))
        }
        try {
            FileOutputStream(out).use { stream ->
                merger.setDestinationStream(BoundedOutputStream(stream, started))
                merger.mergeDocuments(memoryUsage())
            }
        } catch (e: PdfEngineError) {
            throw e
        } catch (e: IOException) {
            throw PdfEngineError.Io(e)
        }
        deadline(started)
        verifyPages(out, expected, started)
        val target = File(destination)
        atomicReplace(out, target)
        PdfHandle(target.canonicalFile, expected)
    }

    override fun split(source: PdfHandle, ranges: List<IntRange>): List<PdfHandle> = execute {
        ensureReady()
        val started = System.nanoTime()
        if (ranges.isEmpty()) throw PdfEngineError.MalformedDocument("no split ranges were given")
        val expectedTotal = ranges.sumOf { it.count() }
        if (expectedTotal > budgets.maxPages) throw PdfEngineError.LimitExceeded("page count")
        val handles = ArrayList<PdfHandle>(ranges.size)
        loadDocument(source.file, started).use { src ->
            ranges.forEachIndexed { part, range ->
                checkCancelled()
                deadline(started)
                if (range.isEmpty() || range.first < 0 || range.last >= src.numberOfPages) {
                    throw PdfEngineError.MalformedDocument("split range outside the document")
                }
                val out = temp("split-$part")
                PDDocument().use { doc ->
                    for (index in range) {
                        checkCancelled()
                        doc.importPage(src.getPage(index))
                    }
                    saveBounded(doc, out, started)
                }
                deadline(started)
                verifyPages(out, range.count(), started)
                val target = File(source.file.parentFile,
                    "${source.file.nameWithoutExtension}-part-$part.pdf")
                atomicReplace(out, target)
                handles += PdfHandle(target.canonicalFile, range.count())
            }
        }
        handles
    }

    override fun overlay(
        handle: PdfHandle,
        pageIndex: Int,
        signaturePng: ByteArray,
        rect: PdfRect,
        text: String,
        date: String
    ) = execute {
        ensureReady()
        val started = System.nanoTime()
        if (signaturePng.size > budgets.maxInputBytes) throw PdfEngineError.LimitExceeded("overlay image bytes")
        val out = temp("overlay")
        var actualPages = 0
        loadDocument(handle.file, started).use { doc ->
            actualPages = doc.numberOfPages
            if (pageIndex !in 0 until actualPages) {
                throw PdfEngineError.MalformedDocument("page index outside the document")
            }
            val page = doc.getPage(pageIndex)
            val resources = page.resources ?: PDResources().also { page.resources = it }
            val image = PDImageXObject.createFromByteArray(doc, signaturePng, "signature.png")
            resources.put(COSName.getPDFName("ScanWhirlSignature"), image)
            PDPageContentStream(doc, page, AppendMode.APPEND, true, true).use { cs ->
                cs.drawImage(image, rect.x, rect.y, rect.width, rect.height)
                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA_BOLD, 11f)
                cs.newLineAtOffset(rect.x, rect.y + rect.height + 12f)
                cs.showText(text)
                cs.newLineAtOffset(0f, -16f)
                cs.showText(date)
                cs.endText()
            }
            saveBounded(doc, out, started)
        }
        deadline(started)
        verifyPages(out, actualPages, started)
        val verified = textOf(out, page = pageIndex + 1)
        if (!verified.contains(text) || !verified.contains(date)) {
            throw PdfEngineError.VerificationFailed("overlay text is not selectable")
        }
        atomicReplace(out, handle.file)
        Unit
    }

    override fun redact(
        source: PdfHandle,
        pageIndex: Int,
        boxes: List<PdfRect>,
        destination: String
    ): PdfHandle = execute {
        ensureReady()
        val started = System.nanoTime()
        if (pageIndex !in 0 until source.pageCount) {
            throw PdfEngineError.MalformedDocument("page index outside the document")
        }
        val out = temp("redacted")
        val png = ByteArrayOutputStream()
        loadDocument(source.file, started).use { src ->
            checkCancelled()
            deadline(started)
            val page = src.getPage(pageIndex)
            val crop = page.cropBox
            val scale = 2f // 144 dpi
            val pixels = crop.width.toLong() * crop.height.toLong() * scale.toLong() * scale.toLong()
            if (pixels > budgets.maxRenderPixels) throw PdfEngineError.LimitExceeded("render pixels")
            val bitmap = PDFRenderer(src).renderImageWithDPI(pageIndex, 144f, ImageType.RGB)
            val canvas = Canvas(bitmap)
            val paint = Paint().apply { color = Color.BLACK; style = Paint.Style.FILL }
            for (box in boxes) {
                checkCancelled()
                deadline(started)
                canvas.drawRect(
                    box.x * scale, bitmap.height - (box.y + box.height) * scale,
                    (box.x + box.width) * scale, bitmap.height - box.y * scale, paint
                )
            }
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, png)
            bitmap.recycle()

            PDDocument().use { doc ->
                val box = PDRectangle(crop.cosArray)
                val imagePage = PDPage(box)
                doc.addPage(imagePage)
                val image = PDImageXObject.createFromByteArray(doc, png.toByteArray(), "redacted.png")
                PDPageContentStream(doc, imagePage).use { cs ->
                    cs.drawImage(image, 0f, 0f, box.width, box.height)
                }
                for (i in 0 until src.numberOfPages) {
                    if (i == pageIndex) continue
                    checkCancelled()
                    deadline(started)
                    val imported = doc.importPage(src.getPage(i))
                    sanitizePage(imported)
                }
                saveBounded(doc, out, started)
            }
        }
        deadline(started)
        verifyPages(out, source.pageCount, started)
        val hiddenText = textOf(out, page = pageIndex + 1)
        if (hiddenText.trim().isNotEmpty()) {
            throw PdfEngineError.VerificationFailed("a redacted page still has a text layer")
        }
        val raw = out.readBytes().toString(Charset.forName("ISO-8859-1"))
        if (raw.contains("/Annots") || raw.contains("/Names") || Regex("%%EOF").findAll(raw).count() != 1) {
            throw PdfEngineError.VerificationFailed("redacted output retained annotations or history")
        }
        val target = File(destination)
        atomicReplace(out, target)
        PdfHandle(target.canonicalFile, source.pageCount)
    }

    override fun saveEncrypted(handle: PdfHandle, destination: File, userPassword: String) = execute {
        ensureReady()
        val started = System.nanoTime()
        if (userPassword.isEmpty()) throw PdfEngineError.InvalidPassword()
        val out = temp("protected")
        // Encryption output is about the source size: bound it before the cipher runs.
        if (handle.file.length() > budgets.maxOutputBytes) throw PdfEngineError.LimitExceeded("output bytes")
        try {
            PdfEncryptor.encrypt(handle.file, out, userPassword)
        } catch (e: IOException) {
            throw mapError(e)
        }
        deadline(started)
        Durable.syncFile(out)
        val roundTrip = decryptToTemp(out.readBytes(), userPassword)
            ?: throw PdfEngineError.VerificationFailed("encrypted output is not encrypted")
        loadDocument(roundTrip, started).use { doc ->
            var sourcePages = 0
            loadDocument(handle.file, started).use { source ->
                sourcePages = source.numberOfPages
            }
            if (doc.numberOfPages != sourcePages) {
                throw PdfEngineError.VerificationFailed("protected page count changed")
            }
            val text = PDFTextStripper().getText(doc)
            val original = textOf(handle.file)
            if (text.replace(Regex("\\s+"), " ") != original.replace(Regex("\\s+"), " ")) {
                throw PdfEngineError.VerificationFailed("protected text changed")
            }
        }
        deadline(started)
        checkOutput(out)
        atomicReplace(out, destination)
        Unit
    }

    override fun verifyText(file: File, password: String?): String = execute {
        ensureReady()
        val started = System.nanoTime()
        checkedInput(file, started)
        textOf(file, password)
    }

    override fun cancel() {
        cancelled.set(true)
    }

    override fun resetCancellation() {
        cancelled.set(false)
    }

    override fun close() {
        cancelled.set(true)
        executor.shutdown()
        if (!executor.awaitTermination(5, TimeUnit.SECONDS)) {
            executor.shutdownNow()
            executor.awaitTermination(5, TimeUnit.SECONDS)
        }
        synchronized(retained) {
            retained.forEach { it.delete() }
            retained.clear()
        }
        synchronized(activeEngines) { activeEngines.remove(engineId) }
        sweep()
    }

    private fun verifyPages(file: File, expected: Int, started: Long) {
        checkCancelled()
        deadline(started)
        loadDocument(file, started).use { doc ->
            if (doc.numberOfPages != expected) {
                throw PdfEngineError.VerificationFailed("page count ${doc.numberOfPages} != $expected")
            }
        }
    }

    companion object {
        private const val TEMP_PREFIX = "swpdf-private-"
        private const val NO_ENCRYPTION_MESSAGE = "This PDF does not use the standard password format"
        private const val MAX_LENIENT_OBJECTS = 100_000
        private const val PUBLIC_KEY_FILTER = "/Adobe.PubSec"
        private val activeEngines = mutableSetOf<String>()
    }
}

private const val INVALID_PASSWORD_EXCEPTION =
    "com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException"
private const val STARTXREF = "startxref"
private const val EOF_MARKER = "%%EOF"
private const val EOF_LOOKUP_BYTES = 2048
private const val TRAILER_MARKER = "trailer"
private const val MAX_PROBE_SECTIONS = 64
private const val MAX_PROBE_XREF_ROWS = 2_000_000L
private const val MAX_PROBE_KEYS = 512
private const val MAX_PROBE_DEPTH = 32
private const val MAX_PROBE_ARRAY = 1024
private const val MAX_PROBE_LITERAL = 65_536
private const val MAX_PROBE_DICTIONARIES = 100_000
private const val MAX_PROBE_TRAILERS = 256

private fun isProbeDelimiter(c: Int): Boolean = c == 0 || c == 9 || c == 10 || c == 12 || c == 13 || c == 32 ||
    c == 0x28 || c == 0x29 || c == 0x3C || c == 0x3E || c == 0x5B || c == 0x5D ||
    c == 0x7B || c == 0x7D || c == 0x2F || c == 0x25

/** Byte cursor over one PDF file; public PDF lexical rules, no whole-file String copy. */
private class ProbeCursor(val raw: ByteArray, var pos: Int) {

    val size: Int get() = raw.size

    fun peek(): Int = raw[pos].toInt() and 0xFF

    fun peekNext(): Int = if (pos + 1 < raw.size) raw[pos + 1].toInt() and 0xFF else -1

    fun skip() {
        while (pos < raw.size) {
            val c = raw[pos].toInt() and 0xFF
            when {
                c == 0 || c == 9 || c == 10 || c == 12 || c == 13 || c == 32 -> pos++
                c == 0x25 -> while (pos < raw.size && raw[pos] != '\n'.code.toByte() &&
                    raw[pos] != '\r'.code.toByte()
                ) pos++
                else -> return
            }
        }
    }

    fun atWord(word: String): Boolean {
        if (pos + word.length > raw.size) return false
        for (i in word.indices) if (raw[pos + i] != word[i].code.toByte()) return false
        val after = pos + word.length
        return after >= raw.size || isProbeDelimiter(raw[after].toInt() and 0xFF)
    }

    fun word(word: String): Boolean {
        if (!atWord(word)) return false
        pos += word.length
        return true
    }

    fun readLong(): Long? {
        var value = 0L
        var digits = 0
        while (pos < raw.size) {
            val d = raw[pos].toInt() and 0xFF
            if (d < 0x30 || d > 0x39) break
            if (value > (Long.MAX_VALUE - 9) / 10) return null
            value = value * 10 + (d - 0x30)
            pos++
            digits++
            if (digits > 12) return null
        }
        return if (digits == 0) null else value
    }

    fun readToken(): String {
        val start = pos
        while (pos < raw.size && !isProbeDelimiter(raw[pos].toInt() and 0xFF)) pos++
        return String(raw, start, pos - start, Charsets.ISO_8859_1)
    }

    fun readName(): String? {
        if (pos >= raw.size || raw[pos] != '/'.code.toByte()) return null
        pos++
        val out = StringBuilder()
        while (pos < raw.size) {
            val ch = raw[pos].toInt() and 0xFF
            if (isProbeDelimiter(ch)) break
            if (ch == 0x23 && pos + 2 < raw.size) {
                val hex = String(raw, pos + 1, 2, Charsets.ISO_8859_1).toIntOrNull(16)
                if (hex != null) {
                    out.append(hex.toChar())
                    pos += 3
                    continue
                }
            }
            out.append(ch.toChar())
            pos++
        }
        return out.toString()
    }
}
