package com.scanwhirl.app.util

import android.app.Activity
import android.content.ClipData
import android.content.ClipDescription
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.scanwhirl.app.R
import com.scanwhirl.app.model.ScanDocument
import com.scanwhirl.app.store.ExportAuthorization
import com.scanwhirl.app.store.ExportAuthorization.Decision
import com.scanwhirl.app.store.ExportAuthorization.Proof
import com.scanwhirl.app.store.ExportAuthorization.Route
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/** Shares a scan's PDF (or its pages) under the document's own name. */
object ShareUtils {

    /**
     * How long a share copy must stay readable. A recipient app reads its content:// URI
     * lazily, and Android can restart our process to serve it, so a copy is never deleted
     * while a recent share may still be in flight. The cold-start sweep follows the same rule.
     */
    internal const val SHARE_KEEP_MS = 24L * 60 * 60 * 1000

    /** FileProvider cache tree for outgoing files (registered as "cache_docs"). */
    private const val SHARE_ROOT = "documents/share"

    /** Per-share folder names start with this marker, then the creation time. */
    private const val TOKEN_PREFIX = "x3-"

    /**
     * R09 F3: the disk work of a multi-file share never runs on the main thread. Callers launch
     * the copy in the activity's lifecycle scope and only post the chooser back on main; names,
     * URI order and the G1 guard (before the launch) are unchanged. A test can point this seam at
     * a named single-thread dispatcher to prove the copy is off main and does not block it.
     */
    @Volatile internal var shareCopyDispatcher: CoroutineDispatcher = Dispatchers.IO

    /** The copy itself; a seam so a test can observe which thread really performed it. */
    @Volatile internal var namedShareCopy: (File, File) -> Unit = { src, out ->
        src.copyTo(out, overwrite = false)
    }

    fun share(context: Context, doc: ScanDocument) {
        ExportAuthorization.quickRefusal(doc, doc.revision, Route.SHARE)?.let {
            toastRefusal(context, it)
            return
        }
        launchShare(context) {
            val decision = withContext(shareCopyDispatcher) {
                ExportAuthorization.authorize(doc, doc.revision, Route.SHARE)
            }
            when (decision) {
                is Decision.Allowed -> when (val proof = decision.proof) {
                    is Proof.Pdf -> shareCopyNow(
                        context, proof.file, "application/pdf", documentFileName(doc), proof.sha256
                    )
                    is Proof.Bytes -> shareCopyNow(
                        context, proof.file, "application/pdf", documentFileName(doc), proof.sha256
                    )
                    is Proof.Images -> shareImageProofNow(context, doc.name, proof)
                    else -> Toast.makeText(context, R.string.nothing_to_share, Toast.LENGTH_SHORT).show()
                }
                is Decision.Refused -> toastRefusal(context, decision)
            }
        }
    }

    /** The one refusal wording shared by every route. */
    fun toastRefusal(context: Context, decision: Decision.Refused) {
        Toast.makeText(context, ExportAuthorization.message(context, decision.reason), Toast.LENGTH_LONG).show()
    }

    /** The name a document's PDF carries when it leaves the app: its own name, never `scan.pdf`. */
    private fun documentFileName(doc: ScanDocument): String =
        ExportNames.fileName(doc.name, "pdf", "scan")

    /**
     * H2-1: copies every item into ONE fresh share folder under its own display name and returns
     * the FileProvider URIs in the same order. Names that collide (ignoring case) are numbered
     * ("Rent.pdf", "Rent (2).pdf"). The stored library files are never exposed or renamed. An
     * item that cannot be copied is skipped, like an unreadable one always was.
     */
    suspend fun namedUris(context: Context, items: List<ExportAuthorization.Item>): List<Uri> =
        withContext(shareCopyDispatcher) {
            val usable = items.filter { it.file.isFile }
            if (usable.isEmpty()) return@withContext emptyList()
            val dir = newShareDirectory(context)
            val names = ExportNames.Allocator()
            val uris = ArrayList<Uri>(usable.size)
            try {
                for (item in usable) {
                    val out = File(dir, names.file(shareFileName(item.displayName)))
                    val uri = try {
                        namedShareCopy(item.file, out)
                        // The recipient must receive exactly the bytes the gate proved.
                        check(out.length() == item.size) { "Incomplete share copy" }
                        check(Sha256.of(out).equals(item.sha256, ignoreCase = true)) {
                            "Share copy does not match its authorization"
                        }
                        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", out)
                    } catch (cancelled: CancellationException) {
                        out.delete()
                        throw cancelled
                    } catch (_: Exception) {
                        out.delete()
                        null
                    }
                    if (uri != null) uris += uri else out.delete()
                }
            } catch (cancelled: CancellationException) {
                // A cancelled share is never issued: remove the whole unissued folder now.
                dir.deleteRecursively()
                throw cancelled
            }
            if (uris.isEmpty()) dir.deleteRecursively()
            uris
        }

    /** Library multi-select Share: every document's PDF under its own name in one chooser. */
    fun shareDocuments(context: Context, docs: List<ScanDocument>) {
        val scope = (context as? LifecycleOwner)?.lifecycleScope ?: CoroutineScope(shareCopyDispatcher)
        scope.launch(shareCopyDispatcher) {
            val items = try {
                withContext(shareCopyDispatcher) {
                    val allCache = docs.all { doc ->
                        !doc.isLocked && !doc.isVaulted && doc.pdfFile.isFile &&
                            doc.pdfFile.parentFile?.parentFile?.name == "cache"
                    }
                    if (allCache) {
                        val proofs = ExportAuthorization.fileItems(
                            docs.map { it.pdfFile }, Route.MULTI_SHARE
                        )
                        docs.zip(proofs).map { (doc, item) ->
                            item.copy(displayName = documentFileName(doc))
                        }
                    } else {
                        ExportAuthorization.documentItems(docs, Route.MULTI_SHARE)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: ExportAuthorization.RefusedException) {
                onMain { toastRefusal(context, e.decision) }
                return@launch
            } catch (e: Exception) {
                onMain {
                    Toast.makeText(context, shareFailureMessage(context, e), Toast.LENGTH_LONG).show()
                }
                return@launch
            }
            if (items.isEmpty()) {
                onMain {
                    Toast.makeText(context, R.string.nothing_to_share, Toast.LENGTH_SHORT).show()
                }
                return@launch
            }
            val uris = namedUris(context, items)
            onMain {
                if (context is Activity && (context.isFinishing || context.isDestroyed)) {
                    uris.forEach { uri -> File(uri.path.orEmpty()).parentFile?.deleteRecursively() }
                    return@onMain
                }
                if (uris.isEmpty()) {
                    Toast.makeText(context, R.string.nothing_to_share, Toast.LENGTH_SHORT).show()
                } else {
                    startChooser(
                        context, multiShareIntent(context, uris, "application/pdf"), R.string.share_pdf
                    )
                }
            }
        }
    }

    /** Post UI work to the real main looper, independent of a replaced test dispatcher. */
    private fun onMain(block: () -> Unit) {
        Handler(Looper.getMainLooper()).post(block)
    }

    /**
     * The share counterpart of [shareCopy]'s launch: start on the activity's main lifecycle
     * scope, resume on main after the IO copies, and never touch UI for a dead activity.
     * [block] is always entered on main; it suspends only inside the named copy helpers.
     */
    internal fun launchShare(context: Context, block: suspend () -> Unit) {
        val scope = (context as? LifecycleOwner)?.lifecycleScope
            ?: CoroutineScope(Dispatchers.Main.immediate)
        // UNDISPATCHED lets the block reach its first withContext(copy dispatcher)
        // before returning, so the disk work starts even when the caller is not the
        // main thread; the chooser still resumes on Main.
        scope.launch(Dispatchers.Main.immediate, start = CoroutineStart.UNDISPATCHED) {
            try {
                block()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                if (context is Activity && (context.isFinishing || context.isDestroyed)) return@launch
                // No misleading "shared" state after a failed copy; reuse the honest error.
                Toast.makeText(context, shareFailureMessage(context, e), Toast.LENGTH_LONG).show()
            }
        }
    }

    /** The one chooser hop: on main only, and never for a finishing/destroyed activity. */
    fun startChooser(context: Context, intent: Intent, titleRes: Int) {
        if (context is Activity && (context.isFinishing || context.isDestroyed)) return
        context.startActivity(Intent.createChooser(intent, context.getString(titleRes)))
    }

    /** Shares any file with an explicit MIME type (ZIP, PDF, image, …). */
    fun shareFile(context: Context, file: File, mime: String) {
        ExportAuthorization.quickFileRefusal(file, Route.SHARE)?.let {
            // Scratch-file routes keep their long-standing neutral wording; the gate
            // still records the typed refusal for the caller/tests.
            Toast.makeText(context, R.string.nothing_to_share, Toast.LENGTH_SHORT).show()
            return
        }
        launchShare(context) {
            when (val decision = withContext(shareCopyDispatcher) {
                ExportAuthorization.authorizeFile(file, Route.SHARE)
            }) {
                is Decision.Allowed -> {
                    val proof = decision.proof as Proof.Bytes
                    shareCopyNow(context, proof.file, mime, proof.displayName, proof.sha256)
                }
                is Decision.Refused -> toastRefusal(context, decision)
            }
        }
    }

    /**
     * A tool result may be removed by Undo or the next cold start. Never grant that scratch
     * path. Publish only a complete, independent copy, with all disk work on IO.
     *
     * Vault-open plaintext is deliberately excluded by FileProvider's configured roots.
     * Do not bypass that boundary by making a 24-hour plaintext copy.
     */
    private suspend fun shareCopyNow(
        context: Context,
        source: File,
        mime: String,
        displayName: String,
        expectedSha256: String? = null
    ) {
        val vaultOpen = runCatching {
            source.canonicalFile.startsWith(File(context.cacheDir, "vault_open").canonicalFile)
        }.getOrElse {
            Toast.makeText(context, R.string.nothing_to_share, Toast.LENGTH_SHORT).show()
            return
        }
        if (vaultOpen) {
            Toast.makeText(context, R.string.nothing_to_share, Toast.LENGTH_SHORT).show()
            return
        }
        var target: File? = null
        var issued = false
        try {
            withContext(shareCopyDispatcher) {
                val out = newShareTarget(context, displayName)
                target = out
                val staging = File(out.parentFile, ".copying")
                try {
                    val size = source.length()
                    check(source.isFile && size > 0) { "No shareable file" }
                    BoundedCopy.requireOk(
                        BoundedCopy.copy(staging, size, open = { source.inputStream() }), context
                    )
                    check(staging.length() == size) { "Incomplete share copy" }
                    if (expectedSha256 != null) {
                        check(Sha256.of(staging).equals(expectedSha256, ignoreCase = true)) {
                            "Share copy does not match its authorization"
                        }
                    }
                    check(staging.renameTo(out)) { "Incomplete share copy" }
                } finally {
                    BoundedCopy.release(staging)
                }
            }
            if (context is Activity && (context.isFinishing || context.isDestroyed)) return
            shareSingle(context, checkNotNull(target), mime)
            issued = true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            // No chooser, URI grant or misleading success after a failed/partial copy.
            // A bounded-copy refusal carries the real reason (no space / too large), so say
            // that instead of pretending there was simply nothing to share.
            Toast.makeText(context, shareFailureMessage(context, e), Toast.LENGTH_LONG).show()
        } finally {
            if (!issued) withContext(kotlinx.coroutines.NonCancellable + shareCopyDispatcher) {
                target?.parentFile?.deleteRecursively()
            }
        }
    }

    /**
     * C1: when [BoundedCopy] refuses with a specific, localised reason, surface it. Every other
     * failure of the copy/chooser path keeps the honest, generic "nothing to share".
     */
    internal fun shareFailureMessage(context: Context, error: Exception): String {
        val refused = error as? BoundedCopy.Refused
        return if (refused?.result == BoundedCopy.Result.NO_SPACE ||
            refused?.result == BoundedCopy.Result.TOO_LARGE
        ) {
            refused.message?.takeIf { it.isNotBlank() }
                ?: context.getString(R.string.nothing_to_share)
        } else {
            context.getString(R.string.nothing_to_share)
        }
    }

    /**
     * Shares a chosen set of page images (Organize selection). The document snapshot
     * and its revision are part of the gate: a locked, Vaulted, changed or unreadable
     * document exports no plaintext page.
     */
    fun shareImages(
        context: Context,
        files: List<File>,
        docName: String,
        doc: ScanDocument? = null,
        revision: Long = 0L
    ) {
        if (files.isEmpty()) {
            Toast.makeText(context, R.string.nothing_to_share, Toast.LENGTH_SHORT).show()
            return
        }
        val quick = if (doc != null) {
            ExportAuthorization.quickRefusal(doc, revision, Route.SELECTED_PAGES, files)
        } else {
            files.firstNotNullOfOrNull { ExportAuthorization.quickFileRefusal(it, Route.SELECTED_PAGES) }
        }
        if (quick != null) {
            toastRefusal(context, quick)
            return
        }
        launchShare(context) {
            val decision = withContext(shareCopyDispatcher) {
                if (doc != null) {
                    ExportAuthorization.authorize(doc, revision, Route.SELECTED_PAGES, files)
                } else {
                    val items = ExportAuthorization.fileItems(files, Route.SELECTED_PAGES)
                    Decision.Allowed(
                        Proof.Images(null, 0L, items.map { Proof.Page(it.file, it.sha256, it.size) })
                    )
                }
            }
            when (decision) {
                is Decision.Allowed -> {
                    val proof = decision.proof as? Proof.Images
                    if (proof == null) {
                        Toast.makeText(context, R.string.nothing_to_share, Toast.LENGTH_SHORT).show()
                    } else {
                        shareImageProofNow(context, docName, proof)
                    }
                }
                is Decision.Refused -> toastRefusal(context, decision)
            }
        }
    }

    private suspend fun shareImageProofNow(context: Context, docName: String, proof: Proof.Images) {
        val uris = ArrayList<Uri>(proof.pages.size)
        for ((i, page) in proof.pages.withIndex()) {
            val named = copyVerifiedPage(context, page, "${sanitize(docName)} - page ${i + 1}.jpg")
                ?: return
            uris.add(FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", named))
        }
        if (uris.isEmpty()) {
            Toast.makeText(context, R.string.nothing_to_share, Toast.LENGTH_SHORT).show()
        } else {
            // Page files are JPEGs; advertise the exact type unless a mixed set is ever seen.
            val mime = if (proof.pages.all {
                    it.file.extension.equals("jpg", true) || it.file.extension.equals("jpeg", true)
                }
            ) "image/jpeg" else "image/*"
            startChooser(context, multiShareIntent(context, uris, mime), R.string.share_pdf)
        }
    }

    /** Copies one authorized page and refuses bytes that no longer match the proof. */
    private suspend fun copyVerifiedPage(
        context: Context,
        page: Proof.Page,
        displayName: String
    ): File? = withContext(shareCopyDispatcher) {
        val out = newShareTarget(context, displayName)
        try {
            namedShareCopy(page.file, out)
            check(out.length() == page.size) { "Incomplete page share copy" }
            check(Sha256.of(out).equals(page.sha256, ignoreCase = true)) {
                "Page share copy does not match its authorization"
            }
            out
        } catch (_: Exception) {
            out.delete()
            null
        }
    }

    /**
     * The one multi-file share intent. The Android 10+ URI-grant model — and the sharesheet —
     * follows the intent's ClipData, so ClipData must carry EVERY URI: with only the first one
     * in it (the old ToolResultActivity bug) most receivers could read the first file and the
     * rest failed silently (a batch of PDFs shared to WhatsApp arrived as one file). EXTRA_STREAM
     * keeps the same list, the flag is the read grant only (sharing never needs write).
     */
    fun multiShareIntent(
        context: Context,
        uris: List<Uri>,
        type: String,
        label: CharSequence = "pages"
    ): Intent {
        require(uris.isNotEmpty()) { "a multi share needs at least one Uri" }
        // Advertise the exact outgoing MIME on every item, not a provider-dependent guess.
        val clip = ClipData(ClipDescription(label, arrayOf(type)), ClipData.Item(uris.first()))
        for (i in 1 until uris.size) clip.addItem(ClipData.Item(uris[i]))
        return Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            this.type = type
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
            clipData = clip
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    /** Public alias of the private sanitizer for reuse by export jobs. */
    fun sanitizeName(name: String): String = sanitize(name)

    private fun shareSingle(context: Context, file: File, mime: String) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            // G2: EXTRA_STREAM alone is not enough for the Android 12+ sharesheet — it
            // reads the grant from ClipData to preview the file, and without it logs
            // "Permission Denial ... call Intent#setClipData()". The ClipData carries the
            // same URI and MIME as EXTRA_STREAM so the chooser (which migrates both the
            // ClipData and the read-grant flag onto its own intent) keeps read access.
            clipData = ClipData(
                ClipDescription(file.name, arrayOf(mime)),
                ClipData.Item(uri)
            )
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, context.getString(R.string.share_pdf)))
    }

    /**
     * A fresh folder for one outgoing share, inside the FileProvider cache tree. Every share
     * gets its own folder, so two documents with the same display name never touch the same
     * file: the recipient still sees the human file name, and a slow recipient keeps reading
     * its own bytes even after another document with the same name is shared.
     */
    fun newShareDirectory(context: Context): File {
        pruneShareCopies(context)
        val root = File(context.cacheDir, SHARE_ROOT).apply { mkdirs() }
        val token = "$TOKEN_PREFIX${System.currentTimeMillis()}-${UUID.randomUUID().toString().take(8)}"
        return File(root, token).apply { mkdirs() }
    }

    /** A unique outgoing file path under its display name; long names keep their extension. */
    fun newShareTarget(context: Context, displayName: String): File =
        File(newShareDirectory(context), shareFileName(displayName))

    /**
     * Sanitises the stem (60 characters, as [sanitize] always did) but keeps a short, plain
     * extension, so a long document name still reaches the recipient as a `.pdf`/`.jpg`.
     */
    internal fun shareFileName(displayName: String): String =
        ExportNames.sanitizeFileName(displayName, "scan")

    /**
     * Age-based cleanup of old share copies. Never deletes a copy younger than
     * [SHARE_KEEP_MS], because a recipient (or Android restarting our provider) may still
     * read a recent URI. Returns how many entries were removed.
     */
    internal fun pruneShareCopies(
        context: Context,
        now: Long = System.currentTimeMillis()
    ): Int {
        val root = File(context.cacheDir, SHARE_ROOT)
        if (!root.isDirectory) return 0
        val entries = root.listFiles() ?: return 0
        var removed = 0
        entries.forEach { entry ->
            val age = now - createdOf(entry)
            if (age < SHARE_KEEP_MS) return@forEach
            val gone = if (entry.isDirectory) entry.deleteRecursively() else entry.delete()
            if (gone) removed++
        }
        return removed
    }

    /** A per-share folder carries its creation time as a token prefix; legacy files use mtime. */
    private fun createdOf(entry: File): Long {
        if (entry.name.startsWith(TOKEN_PREFIX)) {
            entry.name.removePrefix(TOKEN_PREFIX).substringBefore('-').toLongOrNull()
                ?.let { return it }
        }
        return entry.lastModified()
    }

    /** A name without an extension: illegal characters replaced, 60 code points at most (H2-3). */
    private fun sanitize(name: String): String = ExportNames.sanitizeBase(name, "scan")
}
