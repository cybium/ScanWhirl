package com.scanwhirl.app.ui.tools

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.graphics.Typeface
import android.text.SpannableString
import android.text.Spanned
import android.text.TextUtils
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.text.style.StyleSpan
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.scanwhirl.app.R
import com.scanwhirl.app.ScanWhirlApp
import com.scanwhirl.app.store.ExportAuthorization
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.store.V2tResultReceiptStore
import com.scanwhirl.app.tools.HomeHost
import com.scanwhirl.app.tools.LockFlow
import com.scanwhirl.app.util.Sha256
import com.scanwhirl.app.ui.BaseActivity
import com.scanwhirl.app.ui.DocumentViewerActivity
import com.scanwhirl.app.ui.applySystemBarsPadding
import com.scanwhirl.app.ui.kit.SwSheet
import com.scanwhirl.app.ui.kit.SwProgress
import com.scanwhirl.app.ui.kit.SwStyle
import com.scanwhirl.app.ui.kit.SwType
import com.scanwhirl.app.ui.result.ResultSpec
import com.scanwhirl.app.ui.kit.CompareModel
import com.scanwhirl.app.ui.kit.CompareMode
import com.scanwhirl.app.ui.kit.ComparePane
import com.scanwhirl.app.ui.kit.CompareView
import com.scanwhirl.app.ui.kit.ToolRegistry
import com.scanwhirl.app.ui.shell.ShellActivity
import com.scanwhirl.app.util.DownloadSaver
import com.scanwhirl.app.util.FormPresets
import com.scanwhirl.app.util.ImageTools
import com.scanwhirl.app.util.OfficeFileCounts
import com.scanwhirl.app.util.PptxWriter
import com.scanwhirl.app.util.SavedSnackbar
import com.scanwhirl.app.util.ShareUtils
import com.scanwhirl.app.util.ZipExporter
import com.scanwhirl.app.util.StatusLine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * v2 UI: 03_tools_hub — the result of every L4 tool.
 *
 * One screen for a new document copy and for an exported file: Open, "Also save in Documents"
 * (one tap into Documents/ScanWhirl), Share, Save as… (the system Save-as picker), Show in library
 * and Undo. Undo removes only the copy this run created — including the Documents copy it saved
 * (B2-H1) — and the source document is never touched.
 * Compress also says so when the produced size is still above the size the person asked for.
 * Built with the kit on the ink background.
 *
 * F1/W3: the ID card result is already saved the moment the layout is chosen, so that flow shows
 * Keep (done) and Discard instead of the save and undo actions, and Back asks "Discard this ID
 * card?" first.
 */
class ToolResultActivity : BaseActivity() {

    private lateinit var repo: ScanRepository
    private lateinit var resultSpec: ResultSpec
    private var phoneSaveBusy = false
    private var retrySave: (() -> Unit)? = null
    private var phonePrimary: TextView? = null
    private lateinit var rootView: View
    private lateinit var toolName: String
    private var docIds: MutableList<String> = mutableListOf()
    private var files: MutableList<File> = mutableListOf()
    private var mime = "application/pdf"
    private var undone = false
    private var undoChecking = false
    private var chainChecking = false
    private lateinit var summary: TextView
    private lateinit var nameView: TextView
    private lateinit var errorView: TextView
    private lateinit var previewHost: FrameLayout
    private lateinit var preview: ImageView
    private lateinit var previewHint: TextView
    private lateinit var visualHost: FrameLayout
    /** Design direction #6: the proof is compact at first paint and expands on tap. */
    private var expanded = false
    /** Lane C: the one Before | After surface on this result, GONE until bindCompare succeeds. */
    private var compareView: CompareView? = null
    private lateinit var saveAs: ActivityResultLauncher<String>
    private var toolId = ""
    private var note: String? = null

    /** Lane RS: the persisted outcome class, so a reopened Last result tells the truth. */
    private enum class OutcomeClass { SMALLER, NOT_SMALLER, TARGET_MISSED, BELOW_MIN, OUTPUT_UNAVAILABLE }
    private var outcomeClass: OutcomeClass? = null
    /** The form's minimum KB when the output could not reach it; null for every other result. */
    private var formMinKb: Int? = null
    private var alreadyCompact = false
    private var noStrongerPreset = false
    /** Lane RS: our own fresh output, captured before it is removed from the library. */
    private var grownOutputIds: List<String> = emptyList()
    private var grownOutputFiles: List<File> = emptyList()
    private lateinit var chipView: TextView
    private lateinit var savedLine: TextView
    /** The naming card's mutation surfaces, updated after an inline rename. */
    private var collisionNote: TextView? = null
    private lateinit var bottomBar: LinearLayout
    private var alsoSaveButton: TextView? = null
    private var saveAnotherCopy: View? = null
    private var moreLocation: TextView? = null
    private var moreNote: TextView? = null

    /**
     * H2-4: on Android 7-9 a Documents copy needs the runtime storage grant. The save this screen
     * asked for waits here while Android shows its prompt, so the answer continues the same tap.
     */
    private var pendingSave: (() -> Unit)? = null
    private val storagePermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            val action = pendingSave
            pendingSave = null
            if (granted) {
                clearFail()
                action?.invoke()
            } else {
                fail(getString(R.string.f7save_perm_denied_documents))
            }
        }

    /** T05: the size Compress was asked for, so the result can say it was not reached. */
    private var targetBytes: Long? = null

    /**
     * B2-M2: the size of the source document, when Compress started from a document's More row.
     * It keeps the "Before … → After …" line the old export screen showed for the same run.
     */
    private var beforeBytes: Long? = null

    /**
     * L3-02 P1: identity of the output, captured by [intent] at creation time.
     * Undo only removes a document that still has these exact bytes, so a stale
     * id that was later reused by another document is never deleted.
     */
    private var outputIdentity: String? = null

    /** F1: the ID card flow's own result actions (Keep / Discard). */
    private val idCardFlow: Boolean get() = toolId == "id_card"

    /** UI-B3: Compress leads with the measured size and an honest target status. */
    private val isCompressResult: Boolean get() = toolId == "compress"
    private val compressionUnavailable: Boolean get() =
        isCompressResult && outcomeClass == OutcomeClass.OUTPUT_UNAVAILABLE

    private enum class PhotoProof { STANDARD, RECEIPT, LARGE }
    private var photoProof = PhotoProof.STANDARD
    private var outputPreviewRevision = 0

    /**
     * W3: the result's own receipt lines: which copies exist and where. They are appended to the
     * summary and survive the save that created them, instead of living only in a 6 s snackbar.
     */
    private val locationLines = mutableListOf<String>()
    private var summaryBaseLine: String? = null
    private var measuredSummaryBytes: Long? = null

    /** W3: the name written through the system Save-as picker, after its bytes were verified. */
    private var chosenLocationName: String? = null

    /** W3: a Documents copy this run found already there (nothing was created, nothing to undo). */
    private var documentsExistingName: String? = null

    /**
     * L3-02 P2: the "original kept" receipt is derived from the library's ACTUAL
     * state at render time (is the source document still there?), not from a
     * producer's boolean. [sourceKept] is the derived value; the legacy boolean
     * extra is only a fallback for callers that supply no source id.
     */
    private var receiptSourceId: String? = null
    private var sourceKept = false

    /** V2T T1: durable result receipt and its accessible status line. */
    private lateinit var receiptStore: V2tResultReceiptStore
    private var v2tStatus: TextView? = null

    /** V2T T1: the result owns its progress/status a11y when chaining into a flow. */
    private val v2tHost = object : HomeHost {
        override fun refreshList() = Unit
        override fun showProgress(titleRes: Int): SwProgress {
            val progress = SwProgress.show(this@ToolResultActivity, getString(titleRes))
            progress.view.findViewById<View>(R.id.swProgressLabel)?.apply {
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            }
            return progress
        }
        override fun toast(res: Int, duration: Int) =
            Toast.makeText(this@ToolResultActivity, res, duration).show()
        override fun toast(message: CharSequence, duration: Int) =
            Toast.makeText(this@ToolResultActivity, message, duration).show()
    }

    /**
     * B2-H1 (phone, build 2 = 1485874c): the Documents/ScanWhirl copy this result created.
     * The confirmation bar's Undo removes it only while its six seconds are up; the screen's own
     * Undo must undo the whole run, so it removes this copy too however long the person takes.
     */
    private var savedCopy: DownloadSaver.SavedFile? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        repo = ScanWhirlApp.from(this).repository
        resultSpec = ResultSpec.fromIntent(intent)
        toolId = resultSpec.toolId
        toolName = ToolRegistry.byId(toolId)?.let { getString(it.title) }.orEmpty()
        docIds = resultSpec.docIds.toMutableList()
        files = resultSpec.files.toMutableList()
        mime = resultSpec.mime ?: defaultMime()
        note = resultSpec.note
        targetBytes = intent.getLongExtra(EXTRA_TARGET, 0L).takeIf { it > 0 }
        beforeBytes = intent.getLongExtra(EXTRA_BEFORE, 0L).takeIf { it > 0 }
        outputIdentity = intent.getStringExtra(EXTRA_OUTPUT_IDENTITY)
        receiptSourceId = intent.getStringExtra(EXTRA_RECEIPT_SOURCE_ID)
        // New producers reject inside staging; legacy receipts may still need guarded cleanup.
        outcomeClass = intent.getStringExtra(EXTRA_OUTCOME_CLASS)
            ?.let { runCatching { OutcomeClass.valueOf(it) }.getOrNull() }
        formMinKb = intent.getIntExtra(EXTRA_FORM_MIN_KB, 0).takeIf { it > 0 }
        noStrongerPreset = intent.getBooleanExtra(EXTRA_NO_STRONGER_PRESET, false)
        if (isCompressResult) {
            val grew = intent.getBooleanExtra(EXTRA_COMPRESS_GREW, false)
            val measured = completeCompressionOutputBytes()
            alreadyCompact = outcomeClass == OutcomeClass.NOT_SMALLER ||
                grew || (measured != null && beforeBytes?.let { measured >= it } == true)
            if (alreadyCompact) outcomeClass = OutcomeClass.NOT_SMALLER
            else if (measured == null) outcomeClass = OutcomeClass.OUTPUT_UNAVAILABLE
            else if (outcomeClass == null || compressionUnavailable) {
                outcomeClass = if (
                    intent.getBooleanExtra(EXTRA_COMPRESS_MISSED, false) ||
                    targetBytes?.let { measured > it } == true
                ) {
                    OutcomeClass.TARGET_MISSED
                } else {
                    OutcomeClass.SMALLER
                }
            }
        }
        if (alreadyCompact) {
            grownOutputIds = docIds.toList()
            grownOutputFiles = files.toList()
            docIds.clear()
            files.clear()
            discardGrownOutput()
        }
        // L3-02 P2: derive the original-kept receipt from the library right now.
        val legacyClaim = intent.getBooleanExtra(EXTRA_SOURCE_KEPT, false)
        sourceKept = receiptSourceId?.let { repo.getDocument(it) != null } ?: legacyClaim

        // V2T T1: a durable receipt survives process death. A "Last result"
        // reopen carries no output extras; everything comes from the store.
        receiptStore = V2tResultReceiptStore(this)
        if (intent.getBooleanExtra(EXTRA_USE_LAST_RECEIPT, false)) {
            receiptStore.load()?.let { saved ->
                toolId = saved.toolId
                toolName = ToolRegistry.byId(toolId)?.let { t -> getString(t.title) }.orEmpty()
                docIds = saved.docIds.toMutableList()
                files = saved.files.map { File(it) }.toMutableList()
                mime = saved.mime ?: defaultMime()
                note = saved.note
                targetBytes = saved.targetBytes
                beforeBytes = saved.beforeBytes
                outputIdentity = saved.outputIdentity
                receiptSourceId = saved.receiptSourceId
                chosenLocationName = saved.chosenLocationName
                documentsExistingName = saved.documentsExistingName
                undone = saved.undone
                sourceKept = receiptSourceId?.let { repo.getDocument(it) != null } ?: saved.sourceKept
                if (toolId == "resize" && saved.outcomeClass == "NOT_SMALLER") {
                    outcomeClass = OutcomeClass.NOT_SMALLER
                    alreadyCompact = true
                    noStrongerPreset = true
                }
                // Lane RS: an older receipt has no class. Derive it from real bytes so a grown
                // output can never reopen titled "Compressed".
                if (toolId == "compress") {
                    val recorded = saved.outcomeClass?.let { runCatching { OutcomeClass.valueOf(it) }.getOrNull() }
                    val measured = completeCompressionOutputBytes()
                    outcomeClass = when {
                        recorded == OutcomeClass.NOT_SMALLER -> recorded
                        measured == null -> OutcomeClass.OUTPUT_UNAVAILABLE
                        recorded != null && recorded != OutcomeClass.OUTPUT_UNAVAILABLE -> recorded
                        saved.beforeBytes?.let { measured >= it } == true -> OutcomeClass.NOT_SMALLER
                        targetBytes?.let { measured > it } == true -> OutcomeClass.TARGET_MISSED
                        else -> OutcomeClass.SMALLER
                    }
                    alreadyCompact = outcomeClass == OutcomeClass.NOT_SMALLER
                    if (alreadyCompact && (docIds.isNotEmpty() || files.isNotEmpty())) {
                        grownOutputIds = docIds.toList()
                        grownOutputFiles = files.toList()
                        docIds.clear()
                        files.clear()
                        discardGrownOutput()
                    }
                }
            }
        }
        if (docIds.isNotEmpty() || files.isNotEmpty() || alreadyCompact || compressionUnavailable) persistReceipt()
        // W3: a rotation must not lose what this run already learned. The saved Documents copy
        // stays undoable (it is still the same copy, still verified by its fingerprint), and an
        // already-undone result never offers the actions again as if nothing happened.
        savedInstanceState?.let { state ->
            undone = state.getBoolean(KEY_UNDONE)
            savedCopy = readSavedCopy(state)
            chosenLocationName = state.getString(KEY_CHOSEN_NAME)
            documentsExistingName = state.getString(KEY_EXISTING_NAME)
        }
        saveAs = registerForActivityResult(ActivityResultContracts.CreateDocument(pickerMime())) { uri ->
            uri ?: return@registerForActivityResult
            saveTo(uri)
        }
        if (idCardFlow) {
            // F1/W3: leaving an already-saved card asks first; Discard deletes exactly this card.
            onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
                override fun handleOnBackPressed() = confirmDiscardIdCard()
            })
        } else {
            onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
                override fun handleOnBackPressed() = showInLibrary()
            })
        } // PDF Done/Back returns to the Library; Adjust is explicit.
        resultSpec = resultSpec.copy(toolId = toolId, docIds = docIds.toList(), files = files.toList(), mime = mime)
        rootView = buildRoot()
        setContentView(rootView)
        if (savedCopy != null || documentsExistingName != null) markDocumentsSaved()
        if (chosenLocationName != null) phonePrimary?.isEnabled = false
        render()
        if (!undone && !alreadyCompact && !compressionUnavailable && savedInstanceState == null &&
            !intent.getBooleanExtra(EXTRA_USE_LAST_RECEIPT, false) &&
            docIds.size == 1 && com.scanwhirl.app.util.Prefs.autoCopyToDocuments(this) &&
            repo.getDocument(docIds.single())?.contentKind != com.scanwhirl.app.model.ContentKind.DIGITAL
        ) {
            if (DownloadSaver.needsLegacyStoragePermission(this)) {
                retrySave = { alsoSave() }
                fail(getString(R.string.f7save_autocopy_no_permission))
            } else alsoSave()
        }
        // W3: if this result was already undone before a rotation, do not offer its actions again.
        if (undone) showAlreadyUndone()
        // v2 UI: 74_motion — the one success moment call for every tool result.
        if (savedInstanceState == null && !intent.getBooleanExtra(EXTRA_USE_LAST_RECEIPT, false) &&
            !undone && !compressionUnavailable && docIds.any { repo.getDocument(it)?.pdfFile?.isFile == true })
            com.scanwhirl.app.ui.kit.SwMotion.success(this)
    }

    override fun onResume() {
        super.onResume()
        if (::rootView.isInitialized && isCompressResult && !alreadyCompact && !undone &&
            !compressionUnavailable && completeCompressionOutputBytes() == null) {
            renderMissingCompression()
        }
    }

    /** V2T T1: write the honest fact record after every verified state change. */
    private fun persistReceipt() {
        if (!::receiptStore.isInitialized) return
        receiptStore.save(V2tResultReceiptStore.Receipt(
            toolId = toolId,
            docIds = docIds.toList(),
            files = files.map { it.path },
            mime = mime,
            note = note,
            targetBytes = targetBytes,
            beforeBytes = beforeBytes,
            outputIdentity = outputIdentity,
            receiptSourceId = receiptSourceId,
            sourceKept = sourceKept,
            chosenLocationName = chosenLocationName,
            documentsExistingName = documentsExistingName,
            undone = undone,
            savedAt = System.currentTimeMillis(),
            outcomeClass = outcomeClass?.name
        ))
    }

    /** Stat-only size of this run's output; safe to read on Main, never a hash. */
    private fun measuredOutputBytes(): Long = when {
        docIds.isNotEmpty() -> docIds.mapNotNull { runCatching { repo.getDocument(it) }.getOrNull() }
            .sumOf { doc -> if (doc.pdfFile.isFile) doc.pdfFile.length() else 0L }
        files.isNotEmpty() -> files.sumOf { file -> if (file.isFile) file.length() else 0L }
        else -> 0L
    }

    /**
     * A partial set, absent PDF, or zero-length file is not a measurement of a successful
     * compressed output. Use the same document/file precedence as the producer receipt.
     */
    private fun completeCompressionOutputBytes(): Long? {
        val outputs = if (docIds.isNotEmpty()) {
            docIds.map { id -> runCatching { repo.getDocument(id) }.getOrNull()?.pdfFile ?: return null }
        } else files
        if (outputs.isEmpty()) return null
        var total = 0L
        for (output in outputs) {
            val bytes = output.takeIf { it.isFile }?.length() ?: return null
            if (bytes <= 0L || Long.MAX_VALUE - total < bytes) return null
            total += bytes
        }
        return total
    }

    /**
     * Lane RS: a size tool that produced a larger file must not leave our own fresh output in the
     * library. We re-check the SAME recorded identity Undo uses before deleting only those outputs;
     * the source document (never in [grownOutputIds]) is untouched.
     */
    private fun discardGrownOutput() {
        val ids = grownOutputIds
        val outs = grownOutputFiles
        if (ids.isEmpty() && outs.isEmpty()) return
        val expected = outputIdentity ?: return
        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                synchronized(ScanRepository.PDF_LOCK) {
                    com.scanwhirl.app.store.OcrStore.locked {
                        val removal = repo.removeResultOutputsIfUnchanged(ids, outs, expected, receiptSourceId)
                        if (removal.state != ScanRepository.ResultDeleteState.REMOVED) return@locked

                        // The repository already checked and removed the exact output.
                    }
                }
            }
        }
    }

    /**
     * W3: keep the run's receipt and its one undoable Documents copy across recreation. Only the
     * copy state is persisted — never a storage policy — so a recreated screen either keeps the
     * verified Undo or narrows its claim instead of silently forgetting it.
     */
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_UNDONE, undone)
        chosenLocationName?.let { outState.putString(KEY_CHOSEN_NAME, it) }
        documentsExistingName?.let { outState.putString(KEY_EXISTING_NAME, it) }
        savedCopy?.let { copy ->
            outState.putString(KEY_COPY_URI, copy.uri.toString())
            outState.putString(KEY_COPY_NAME, copy.name)
            outState.putString(KEY_COPY_REQUESTED, copy.requestedName)
            outState.putString(KEY_COPY_OUTCOME, copy.outcome.name)
            copy.fingerprint?.let { outState.putString(KEY_COPY_FINGERPRINT, it.encode()) }
        }
    }

    private fun readSavedCopy(state: Bundle): DownloadSaver.SavedFile? {
        val raw = state.getString(KEY_COPY_URI) ?: return null
        val name = state.getString(KEY_COPY_NAME) ?: return null
        val outcome = state.getString(KEY_COPY_OUTCOME)
            ?.let { runCatching { DownloadSaver.Outcome.valueOf(it) }.getOrNull() }
            ?: return null
        return DownloadSaver.SavedFile(
            uri = Uri.parse(raw),
            name = name,
            outcome = outcome,
            requestedName = state.getString(KEY_COPY_REQUESTED) ?: name,
            fingerprint = state.getString(KEY_COPY_FINGERPRINT)
                ?.let { DownloadSaver.Fingerprint.decode(it) }
        )
    }

    // Routine Library PDF receipts don't need a second filing card above the actual page.
    // Other outcomes retain their specialized warnings, comparisons, and destination receipts.
    private fun plainLibraryReceipt() = docIds.size == 1 && !isCompressResult && !alreadyCompact &&
        !idCardFlow && outcomeClass == null && note.isNullOrBlank() && resultSpec.kind != ResultSpec.Kind.IMAGE

    private fun buildRoot(): View {
        val plainReceipt = plainLibraryReceipt()
        val hi = SwStyle.color(this, R.color.text_hologram_hi)
        val mid = SwStyle.color(this, R.color.text_hologram_mid)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(
                0, SwStyle.dp(this@ToolResultActivity, 6f),
                0, SwStyle.dp(this@ToolResultActivity, 12f)
            )
            applySystemBarsPadding()
        }

        // 1. The standard header: round back button and the tool name. The back arrow already
        // returns to the Library for every non-ID result; there is no second top-right exit.
        val header = com.scanwhirl.app.ui.kit.SwHeader.build(
            this,
            // The header always names the tool. A target miss is stated in the body headline,
            // so the top bar never turns into a sentence.
            title = if (alreadyCompact) getString(R.string.rs_not_smaller_title) else toolName,
            subtitle = null,
            onBack = { handleBack() }
        )
        header.titleView.id = R.id.rsTitle
        header.findViewById<View>(R.id.swHeaderBack)?.id = R.id.rsBack
        root.addView(header, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        val scroll = ScrollView(this)
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val rail = SwStyle.dp(this@ToolResultActivity, com.scanwhirl.app.ui.kit.SwStyle.RAIL_DP)
            setPadding(rail, 0, rail, 0)
        }
        scroll.addView(column)
        root.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))

        column.addView(SwStyle.text(this, if (plainReceipt) SwType.LABEL_SP else SwType.RESULT_TITLE_SP, hi, bold = true).apply {
            tag = "result-headline"
            typeface = SwType.extraBold(this@ToolResultActivity)
            text = if (outcomeClass == OutcomeClass.BELOW_MIN) {
                formMinKb?.let { minimum ->
                    getString(R.string.form1_below_min_warning, minimum,
                        minimum * FormPresets.BYTES_PER_KB)
                } ?: getString(R.string.form1_min_miss, FormPresets.formatKb(measuredOutputBytes()))
            } else {
                getString(when {
                    alreadyCompact -> R.string.rs_already_compact_title
                    compressionUnavailable -> R.string.astra_compress_missing_file
                    outcomeClass == OutcomeClass.TARGET_MISSED -> R.string.cp1_compress_header_missed
                    resultSpec.kind == ResultSpec.Kind.IMAGE -> R.string.rs_photo_ready
                    docIds.isNotEmpty() -> R.string.rs_copy_ready
                    else -> R.string.rs_file_ready
                })
            }
            // D4: a below-minimum file is a warning, never a success headline.
            if (outcomeClass == OutcomeClass.BELOW_MIN) {
                setTextColor(SwStyle.color(this@ToolResultActivity, R.color.f2_danger))
            }
            // A target miss is still an outcome: it keeps a headline, just not the tool header.
            isVisible = !alreadyCompact
            androidx.core.view.ViewCompat.setAccessibilityHeading(this, true)
            setPadding(0, SwStyle.dp(context, SwStyle.SPACE_4_DP), 0, 0)
        })
        // Facts follow the real preview, not the producer's requested dimensions.
        val heroBlock = LinearLayout(this).apply {
            id = R.id.rsHeroBlock
            orientation = LinearLayout.VERTICAL
        }
        summary = SwStyle.text(this, SwType.HEADING_SP, SwStyle.color(this, R.color.sw_text_primary), bold = true).apply {
            id = R.id.toolResultSummary
        }
        heroBlock.addView(summary, LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
        ))
        chipView = SwStyle.text(this, 12f, SwStyle.color(this, R.color.tok_accent), bold = true).apply {
            id = R.id.rsChip
            visibility = View.GONE
            gravity = Gravity.CENTER
            setPadding(
                SwStyle.dp(this@ToolResultActivity, 10f), SwStyle.dp(this@ToolResultActivity, 4f),
                SwStyle.dp(this@ToolResultActivity, 10f), SwStyle.dp(this@ToolResultActivity, 4f)
            )
            background = SwStyle.rounded(
                this@ToolResultActivity, SwStyle.color(this@ToolResultActivity, R.color.tok_accent_soft),
                radiusDp = 999f
            )
        }
        heroBlock.addView(chipView, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = SwStyle.dp(this@ToolResultActivity, 8f) })
        heroBlock.orientation = LinearLayout.HORIZONTAL
        heroBlock.gravity = Gravity.CENTER_VERTICAL

        savedLine = SwStyle.text(this, if (plainReceipt) 21f else 15f, hi, bold = true).apply {
            id = R.id.toolResultName
            // Result naming card: the status is a quiet 12sp line, the name is the 15sp bold H2.
            letterSpacing = -0.02f
            hyphenationFrequency = android.text.Layout.HYPHENATION_FREQUENCY_NONE
            breakStrategy = android.graphics.text.LineBreaker.BREAK_STRATEGY_SIMPLE
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            minimumHeight = SwStyle.dp(this@ToolResultActivity, 48f)
            gravity = Gravity.CENTER_VERTICAL
        }

        // V2T T1: an a11y status node, deliberately not a visible line.
        v2tStatus = SwStyle.text(this, 13f, SwStyle.color(this, R.color.rv_accent)).apply {
            id = R.id.v2t_status
            visibility = View.GONE
            maxLines = Int.MAX_VALUE
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            contentDescription = getString(R.string.v2t_status_label)
        }
        column.addView(v2tStatus, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        // A Form photo is one rendered output the person must inspect before handing off.
        // Normal portrait gets a larger dedicated proof; a short window gives it space in
        // the receipt instead of hiding nearly all of the raster after the receipt.
        val screen = resources.configuration
        val isFormPhoto = toolId == "form_ready" && !alreadyCompact &&
            resultSpec.kind == ResultSpec.Kind.IMAGE && docIds.isEmpty() && files.size == 1 &&
            intent.getStringExtra(EXTRA_COMPARE_OUTCOME).isNullOrBlank()
        photoProof = when {
            !isFormPhoto -> PhotoProof.STANDARD
            screen.screenWidthDp in 1..359 || screen.screenHeightDp in 1..620 -> PhotoProof.RECEIPT
            else -> PhotoProof.LARGE
        }
        if (photoProof != PhotoProof.STANDARD) {
            com.scanwhirl.app.util.SecureView.applyForDocument(this, window, protected = false)
        }
        visualHost = FrameLayout(this).apply {
            id = R.id.rsVisualHost
            // Compact at first paint; tapping it expands the real preview in place.
            isClickable = !idCardFlow
            isFocusable = !idCardFlow
            contentDescription = if (idCardFlow) null else getString(R.string.rs_preview_expand)
            setOnClickListener { showPreviewSheet() }
            if (photoProof != PhotoProof.STANDARD) {
                background = SwStyle.rounded(this@ToolResultActivity,
                    SwStyle.color(this@ToolResultActivity, R.color.tok_surface_2), 12f)
                clipToOutline = true
                SwStyle.asButton(this)
                foreground = SwStyle.pressRipple(this@ToolResultActivity, 12f)
                setOnFocusChangeListener { v, focused ->
                    v.foreground = if (focused) SwStyle.focusOutline(this@ToolResultActivity, 12f)
                        else SwStyle.pressRipple(this@ToolResultActivity, 12f)
                }
            }
        }
        previewHost = FrameLayout(this).apply {
            id = R.id.toolResultPreviewHost
            visibility = if (idCardFlow) View.VISIBLE else View.GONE
            if (idCardFlow) {
                val pad = SwStyle.dp(this@ToolResultActivity, ID_PREVIEW_PADDING_DP)
                setPadding(pad, pad, pad, pad)
            }
            background = SwStyle.rounded(
                // A white paper card needs a dark backdrop in BOTH themes; the old
                // void_abyss alias is light in light mode and erased the edge line.
                this@ToolResultActivity, SwStyle.color(this@ToolResultActivity, R.color.tok_preview_backdrop),
                radiusDp = 16f, stroke = ID_PREVIEW_LINE
            )
            clipToOutline = true
        }
        preview = ImageView(this).apply {
            id = R.id.toolResultPreview
            scaleType = ImageView.ScaleType.FIT_CENTER
            visibility = View.GONE
            contentDescription = getString(R.string.tools_result_preview)
        }
        previewHost.addView(preview, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        if (photoProof == PhotoProof.STANDARD) {
            visualHost.addView(previewHost, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                if (idCardFlow) SwStyle.dp(this@ToolResultActivity, 200f)
                else ViewGroup.LayoutParams.MATCH_PARENT
            ))
        } else {
            // Present the image and its verb separately, with no caption drawn over pixels.
            preview.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        compareView = CompareView(this).apply {
            id = R.id.ccCompare
            visibility = View.GONE
        }
        previewHint = SwStyle.text(
            this, 12f, android.graphics.Color.WHITE, metadata = true
        ).apply {
            id = R.id.rsPreviewHint
            // R4: the compact proof is a real control; say so on screen, not only to TalkBack.
            text = getString(R.string.rs_preview_expand)
            isVisible = false
            gravity = Gravity.CENTER
            setPadding(
                SwStyle.dp(this@ToolResultActivity, 12f), SwStyle.dp(this@ToolResultActivity, 4f),
                SwStyle.dp(this@ToolResultActivity, 12f), SwStyle.dp(this@ToolResultActivity, 4f)
            )
            background = SwStyle.rounded(
                this@ToolResultActivity,
                SwStyle.color(this@ToolResultActivity, R.color.tok_scrim),
                radiusDp = 8f
            )
        }
        visualHost.addView(compareView, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        if (photoProof == PhotoProof.STANDARD) {
            visualHost.addView(previewHint, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            ))
        } else {
            val compact = photoProof == PhotoProof.RECEIPT
            previewHint.apply {
                text = getString(R.string.muse_form_photo_view)
                setTextColor(SwStyle.color(this@ToolResultActivity, R.color.tok_text))
                background = null
                includeFontPadding = com.scanwhirl.app.util.AppLanguage.showingHindi(context)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                val edge = SwStyle.dp(this@ToolResultActivity, if (compact) 4f else 8f)
                setPadding(edge, edge, edge, edge)
            }
            visualHost.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(previewHint, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ))
                addView(previewHost, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    SwStyle.dp(this@ToolResultActivity, if (compact) 66f else 264f)
                ))
            }, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ))
        }
        if (!plainReceipt) column.addView(heroBlock, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = SwStyle.dp(this@ToolResultActivity, SwStyle.SPACE_3_DP) })
        // Naming flow B: a real File name card (label, big name, visible Rename, caption and the
        // inline collision note when the save auto-numbered). The name is the same view id the
        // older receipt used, so tests and TalkBack keep their target.
        val nameCard = LinearLayout(this).apply {
            tag = "result-name-card"
            orientation = LinearLayout.VERTICAL
            if (!plainReceipt) background = SwStyle.card(this@ToolResultActivity, 16f)
            val pad = SwStyle.dp(this@ToolResultActivity, 16f)
            val compactCompress = isCompressResult && !alreadyCompact && screen.screenWidthDp in 1..359
            val top = when {
                compactCompress -> SwStyle.dp(this@ToolResultActivity, 6f)
                photoProof == PhotoProof.RECEIPT -> SwStyle.dp(this@ToolResultActivity, 12f)
                else -> pad
            }
            val bottom = if (compactCompress) top else pad
            if (!plainReceipt) setPadding(pad, top, pad, bottom)
        }
        val nameHead = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isVisible = docIds.isNotEmpty() || files.isNotEmpty()
        }
        // With real output and a producer note, use the receipt's existing label
        // slot for Details, not another row under the fold. Special outcomes stay as-is.
        val inlineDetails = !alreadyCompact && !idCardFlow && nameHead.isVisible && !note.isNullOrBlank()
        val nameLabel = SwStyle.text(this, 12f, SwStyle.color(this, R.color.tok_text_3), bold = true).apply {
            text = getString(R.string.kit_file_name).uppercase(java.util.Locale.ROOT)
            letterSpacing = 0.06f
        }
        if (inlineDetails) {
            nameLabel.id = R.id.rsMoreNote
            nameLabel.letterSpacing = 0f
            nameLabel.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 14f)
            nameLabel.setTextColor(SwStyle.color(this, R.color.tok_accent))
            nameLabel.isFocusable = true
            nameLabel.minimumWidth = SwStyle.dp(this, SwStyle.TOUCH_MIN_DP)
            nameLabel.foreground = SwStyle.pressRipple(this, 8f)
            nameLabel.setOnFocusChangeListener { v, focused ->
                v.foreground = if (focused) SwStyle.focusOutline(this, 8f)
                    else SwStyle.pressRipple(this, 8f)
            }
            moreNote = nameLabel
        }
        nameHead.addView(if (plainReceipt) savedLine else nameLabel, LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
        ))
        val suffix = ToolNaming.suffix(toolId)
            ?: files.firstOrNull()?.extension?.takeIf { it.isNotBlank() }?.let { ".$it" }
        if (!plainReceipt && !suffix.isNullOrBlank() && photoProof == PhotoProof.STANDARD) {
            val suffixBadge = SwStyle.text(this, 12f, SwStyle.color(this, R.color.tok_text_2), bold = true).apply {
                text = ToolNaming.extensionLabel(suffix)
                setPadding(
                    SwStyle.dp(this@ToolResultActivity, 8f), SwStyle.dp(this@ToolResultActivity, 2f),
                    SwStyle.dp(this@ToolResultActivity, 8f), SwStyle.dp(this@ToolResultActivity, 2f)
                )
                background = SwStyle.rounded(
                    this@ToolResultActivity, SwStyle.color(this@ToolResultActivity, R.color.tok_surface_2),
                    radiusDp = 8f, stroke = SwStyle.color(this@ToolResultActivity, R.color.tok_line)
                )
            }
            nameHead.addView(suffixBadge, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = SwStyle.dp(this@ToolResultActivity, 8f) })
        }
        val rename = SwStyle.text(this, 14f, SwStyle.color(this, R.color.tok_accent), bold = true).apply {
            id = R.id.toolResultRename
            tag = "result-rename"
            text = getString(R.string.rename)
            gravity = Gravity.CENTER
            minimumHeight = SwStyle.dp(this@ToolResultActivity, SwStyle.TOUCH_MIN_DP)
            minimumWidth = SwStyle.dp(this@ToolResultActivity, SwStyle.TOUCH_MIN_DP)
            val glyph = androidx.appcompat.content.res.AppCompatResources
                .getDrawable(context, R.drawable.ic_sym_drive_file_rename)?.mutate()
            val size = SwStyle.dp(context, 18f)
            glyph?.setBounds(0, 0, size, size)
            glyph?.setTint(currentTextColor)
            setCompoundDrawablesRelative(glyph, null, null, null)
            compoundDrawablePadding = SwStyle.dp(context, SwStyle.SPACE_2_DP)
            setPadding(
                SwStyle.dp(this@ToolResultActivity, 12f), 0,
                SwStyle.dp(this@ToolResultActivity, 12f), 0
            )
            background = SwStyle.rounded(
                this@ToolResultActivity, SwStyle.color(this@ToolResultActivity, R.color.tok_surface_2),
                radiusDp = 12f, stroke = SwStyle.color(this@ToolResultActivity, R.color.tok_hairline_functional)
            )
            isClickable = true
            isFocusable = true
            SwStyle.asButton(this)
            foreground = SwStyle.pressRipple(context, 12f)
            setOnFocusChangeListener { v, focused ->
                v.foreground = if (focused) SwStyle.focusOutline(context, 12f)
                    else SwStyle.pressRipple(context, 12f)
            }
            setOnClickListener { openRenameSheet() }
        }
        nameHead.addView(rename, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            // Only Details is an independent neighbor. A static File name label needs no gutter.
            if (inlineDetails) marginStart = SwStyle.dp(this@ToolResultActivity, SwStyle.INDEPENDENT_ACTION_GAP_DP)
        })
        nameCard.addView(nameHead, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        if (photoProof == PhotoProof.RECEIPT) {
            val fileReceipt = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.TOP
                addView(savedLine, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(visualHost, LinearLayout.LayoutParams(
                    SwStyle.dp(this@ToolResultActivity, 92f), ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = SwStyle.dp(this@ToolResultActivity, 8f) })
            }
            nameCard.addView(fileReceipt, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = SwStyle.dp(this@ToolResultActivity, 4f) })
        } else if (!plainReceipt) {
            nameCard.addView(savedLine, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = SwStyle.dp(this@ToolResultActivity, 6f) })
        }
        collisionNote = SwStyle.text(this, 12f, SwStyle.color(this, R.color.tok_warn)).apply {
            id = R.id.toolResultCollision
            text = getString(R.string.tl14_collision_note)
            visibility = View.GONE
            setLineSpacing(0f, 1.3f)
        }
        nameCard.addView(collisionNote, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = SwStyle.dp(this@ToolResultActivity, 8f) })
        column.addView(nameCard, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            topMargin = SwStyle.dp(this@ToolResultActivity,
                if (photoProof == PhotoProof.RECEIPT) 8f else SwStyle.SPACE_3_DP)
        })

        if (plainReceipt) column.addView(heroBlock)

        errorView = SwStyle.text(this, 14f, SwStyle.color(this, R.color.laser_danger), bold = true).apply {
            id = R.id.toolResultError
            isVisible = false
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        column.addView(errorView, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = SwStyle.dp(this@ToolResultActivity, 6f) })
        column.addView(textAction(getString(R.string.rs_retry)).apply {
            tag = "result-retry"
            visibility = View.GONE
            setOnClickListener { retrySave?.invoke() }
        })

        if (alreadyCompact) {
            // A compact result still shows the proof it has (an image/compare, if any).
            column.addView(visualHost, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = SwStyle.dp(this@ToolResultActivity, 12f) })
            bottomBar = LinearLayout(this).apply {
                id = R.id.rsBottomBar
                orientation = LinearLayout.HORIZONTAL
            }
            if (!noStrongerPreset && !receiptSourceId.isNullOrBlank()) {
                bottomBar.addView(
                    button(getString(R.string.rs_try_strong), R.id.rsTryStrong, primary = true) { tryStrong() },
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginEnd = SwStyle.dp(this@ToolResultActivity, 8f)
                    }
                )
            }
            bottomBar.addView(
                button(getString(R.string.tools_result_done), R.id.rsDone,
                     primary = noStrongerPreset || receiptSourceId.isNullOrBlank()) { showInLibrary() },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            )
            root.addView(bottomBar, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = SwStyle.dp(this@ToolResultActivity, 10f) })
            return root
        }

        if (idCardFlow) {
            // The ID-card result still shows its own preview card above the Keep/Discard dock.
            column.addView(visualHost, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = SwStyle.dp(this@ToolResultActivity, 12f) })
            bottomBar = LinearLayout(this).apply { id = R.id.rsBottomBar; orientation = LinearLayout.HORIZONTAL }
            bottomBar.addView(
                button(getString(R.string.fixflow_keep), tag = TAG_KEEP, primary = true) { finish() },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = SwStyle.dp(this@ToolResultActivity, 8f)
                }
            )
            bottomBar.addView(
                button(getString(R.string.discard), tag = TAG_DISCARD) { discardIdCard() },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            )
            root.addView(bottomBar, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = SwStyle.dp(this@ToolResultActivity, 10f) })
            return root
        }

        // Secondary locations stay honest text lines; the actions themselves live in one strip.
        moreLocation = SwStyle.text(this, 14f, SwStyle.color(this, R.color.tok_text_2)).apply {
            id = R.id.rsMoreLocation
            visibility = View.GONE
        }
        column.addView(moreLocation, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        if (!inlineDetails) {
            moreNote = SwStyle.text(this, 14f, SwStyle.color(this, R.color.tok_text_2)).apply {
                id = R.id.rsMoreNote
                visibility = View.GONE
                isFocusable = true
            }
            column.addView(moreNote, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ))
        }
        column.addView(
            SwStyle.text(this, 13f, mid).apply {
                id = R.id.rsRemoveNote
                text = getString(R.string.rs_remove_copy_note)
                visibility = View.GONE
            }
        )
        saveAnotherCopy = textAction(getString(R.string.rs_save_another_copy)).apply {
            id = R.id.rsSaveAnother
            visibility = View.GONE
            setOnClickListener {
                setChipState(
                    alsoSaveButton, getString(R.string.tl14_save_to_documents), enabled = true
                )
                visibility = View.GONE
                alsoSave()
            }
        }
        column.addView(saveAnotherCopy)

        // Unless a short Form photo receipt already owns the proof, it follows the filename.
        if (photoProof != PhotoProof.RECEIPT) {
            column.addView(visualHost, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                if (photoProof == PhotoProof.LARGE) ViewGroup.LayoutParams.WRAP_CONTENT
                else SwStyle.dp(this@ToolResultActivity, PREVIEW_COMPACT_DP)
            ).apply { topMargin = SwStyle.dp(this@ToolResultActivity,
                if (isCompressResult && screen.screenWidthDp in 1..359) 12f else 16f) })
        }

        // 4. Pinned: ONE primary "Share" + ONE scrolling chip strip. Every 1.3.1 action is here;
        // the "More options" disclosure is gone.
        bottomBar = LinearLayout(this).apply {
            id = R.id.rsBottomBar
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(SwStyle.color(this@ToolResultActivity, R.color.tok_surface))
        }
        val primary = com.scanwhirl.app.ui.kit.SwPrimaryBar(this).apply {
            setPrimary(getString(R.string.tools_result_share), R.drawable.ic_sym_share) { share() }
        }
        primary.primaryButton.id = R.id.toolResultShare
        primary.primaryButton.tag = "result-primary"
        bottomBar.addView(primary, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        val canChain = docIds.size == 1 && outputIdentity != null &&
            !outputIdentity!!.startsWith(CHEAP_IDENTITY_PREFIX)
        val chipItems = mutableListOf<com.scanwhirl.app.ui.kit.SwToolStrip.ChipItem>()
        val chipIds = mutableListOf<Int>()
        chipItems += com.scanwhirl.app.ui.kit.SwToolStrip.ChipItem(
            R.drawable.ic_sym_folder_open, getString(R.string.tools_result_open)
        ) { open() }
        chipIds += R.id.toolResultOpen
        chipItems += com.scanwhirl.app.ui.kit.SwToolStrip.ChipItem(
            R.drawable.ic_sym_download, getString(R.string.tl14_save_to_documents)
        ) { alsoSave() }
        chipIds += R.id.toolResultAlsoSave
        chipItems += com.scanwhirl.app.ui.kit.SwToolStrip.ChipItem(
            R.drawable.ic_sym_folder_filled, getString(if (plainReceipt) R.string.astra_save_as else R.string.tools_result_choose_location)
        ) { save() }
        chipIds += R.id.toolResultSave
        if (plainReceipt) {
            // Open and Save as… are the common handoffs; keep their cells adjacent.
            java.util.Collections.swap(chipItems, 1, 2)
            java.util.Collections.swap(chipIds, 1, 2)
        }
        if (!isExportOnlyResult()) {
            chipItems += com.scanwhirl.app.ui.kit.SwToolStrip.ChipItem(
                R.drawable.ic_sym_description, getString(R.string.tools_result_library)
            ) { showInLibrary() }
            chipIds += R.id.toolResultLibrary
        }
        if (docIds.size == 1 && toolId != "compress") {
            chipItems += com.scanwhirl.app.ui.kit.SwToolStrip.ChipItem(
                R.drawable.ic_library_quick_compress, getString(R.string.tl14_compress_this_copy),
                enabled = canChain
            ) { chainCompress() }
            chipIds += R.id.v2t_compress_copy
        }
        if (docIds.size == 1) {
            chipItems += com.scanwhirl.app.ui.kit.SwToolStrip.ChipItem(
                R.drawable.ic_sym_encrypted, getString(R.string.tl14_protect_this_copy),
                enabled = canChain
            ) { chainProtect() }
            chipIds += R.id.v2t_protect_copy
        }
        if (resultSpec.adjustIntent != null) {
            chipItems += com.scanwhirl.app.ui.kit.SwToolStrip.ChipItem(
                R.drawable.ic_sym_edit, getString(R.string.rs_adjust)
            ) { adjust() }
            chipIds += R.id.rsAdjust
        }
        chipItems += com.scanwhirl.app.ui.kit.SwToolStrip.ChipItem(
            R.drawable.ic_sym_delete, getString(R.string.tl14_remove_copy)
        ) { undo() }
        chipIds += R.id.toolResultUndo
        val strip = com.scanwhirl.app.ui.kit.SwToolStrip.chips(
            this, chipItems, SwStyle.color(this, R.color.tok_surface)
        ).apply {
            id = R.id.toolResultMore
            tag = "result-secondary"
            enableActionPaging(wholeActions = true, chooserTitleRes = R.string.astra_file_actions)
        }
        val content0 = strip.findViewById<ViewGroup>(R.id.swStripContent)
        chipIds.forEachIndexed { index, id ->
            val cell = content0.getChildAt(index)
            cell.id = id
            if (id == R.id.rsAdjust) cell.tag = "result-adjust"
        }
        // The last action is destructive: its word (and icon) carries tok_danger.
        content0.getChildAt(chipIds.indexOf(R.id.toolResultUndo))?.let { cell ->
            com.scanwhirl.app.ui.tools.ToolNaming.chipLabel(cell)?.setTextColor(
                SwStyle.color(this, R.color.tok_danger)
            )
            (cell as? ViewGroup)?.getChildAt(0)?.let { icon ->
                (icon as? android.widget.ImageView)?.imageTintList =
                    android.content.res.ColorStateList.valueOf(
                        SwStyle.color(this@ToolResultActivity, R.color.tok_danger)
                    )
            }
        }
        alsoSaveButton = content0.getChildAt(chipIds.indexOf(R.id.toolResultAlsoSave))
            ?.let { com.scanwhirl.app.ui.tools.ToolNaming.chipLabel(it) }
        bottomBar.addView(strip, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            topMargin = SwStyle.dp(this@ToolResultActivity, 4f)
            val inset = SwStyle.dp(this@ToolResultActivity, SwStyle.RAIL_DP)
            marginStart = inset
            marginEnd = inset
        })
        root.addView(bottomBar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        return root
    }

    /** H7: a result made of exported files only (no library document behind it). */
    private fun isExportOnlyResult(): Boolean = docIds.isEmpty() && files.isNotEmpty()

    /** A quiet tertiary control (the "More options" disclosure): text, 48dp tall, no box. */
    private fun textAction(text: String): TextView =
        SwStyle.text(this, SwType.BODY_SP, SwStyle.color(this, R.color.text_hologram_mid)).apply {
            this.text = text
            gravity = Gravity.CENTER
            minimumHeight = SwStyle.dp(this@ToolResultActivity, 50f)
            isClickable = true
            isFocusable = true
        }

    private fun button(
        text: String,
        id: Int = View.NO_ID,
        tag: String? = null,
        primary: Boolean = false,
        icon: Int? = null,
        onClick: () -> Unit
    ): TextView =
        SwStyle.text(this, SwType.BODY_SP, SwStyle.color(
            this, if (primary) R.color.sw_disc_ink else R.color.text_hologram_hi
        ), bold = true).apply {
            if (id != View.NO_ID) this.id = id
            if (tag != null) this.tag = tag
            this.text = text
            gravity = Gravity.CENTER
            // At 200% type a long action ("Also save in Documents") needs more than two lines.
            maxLines = Int.MAX_VALUE
            val horizontal = SwStyle.dp(this@ToolResultActivity, 16f)
            val vertical = SwStyle.dp(this@ToolResultActivity, 12f)
            setPadding(horizontal, vertical, horizontal, vertical)
            icon?.let {
                val glyph = requireNotNull(androidx.appcompat.content.res.AppCompatResources.getDrawable(context, it)).mutate()
                val size = SwStyle.dp(this@ToolResultActivity, 24f)
                glyph.setBounds(0, 0, size, size)
                glyph.setTint(currentTextColor)
                setCompoundDrawablesRelative(glyph, null, null, null)
                compoundDrawablePadding = SwStyle.dp(this@ToolResultActivity, 12f)
            }
            // L3-02: every primary/secondary action clears the 56dp decision target.
            minimumHeight = SwStyle.dp(this@ToolResultActivity, SwStyle.TOUCH_MIN_DP)
            background = if (primary) {
                SwStyle.rounded(this@ToolResultActivity, SwStyle.color(this@ToolResultActivity, R.color.cyan_primary), radiusDp = 16f)
            } else {
                SwStyle.rounded(
                    this@ToolResultActivity,
                    SwStyle.color(this@ToolResultActivity, R.color.glass_surface),
                    radiusDp = 16f,
                    stroke = SwStyle.color(this@ToolResultActivity, R.color.sw_cyan_hair)
                )
            }
            isClickable = true
            isFocusable = true
            accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.className = android.widget.Button::class.java.name
                }
            }
            setOnClickListener { onClick() }
        }

    /**
     * S3: a dimension pair never strands its unit. "1000 × 1414 px" is one word; the facts
     * line still wraps at its "\u00A0· " separators. (Page/size facts are left byte-stable so
     * existing copy pins keep their exact wording.)
     */
    private fun keepUnits(text: String): String = text
        .replace(" x ", " x\u00A0")
        .replace(" × ", " ×\u00A0")
        // N5: a locale-formatted number and its unit are one token ("45.8\u00A0KB"). The same
        // rule covers px/DPI and every size formatter (KB/MB/GB/bytes).
        .replace(
            Regex("(?i)\\b(\\d+(?:[.,]\\d+)?)\\s*(px|dpi|kb|mb|gb|b|bytes?|cm|mm|inch)\\b"),
            "$1\u00A0$2"
        )
        .replace(Regex("\\bDPI\\s+(\\d)"), "DPI\u00A0$1")

    // ---- V2T T2: verified-copy chaining ----------------------------------
    /** Only a single live library output can be chained; never a foreign or stale id. */
    private fun verifiedOutputDoc(): com.scanwhirl.app.model.ScanDocument? {
        val id = docIds.singleOrNull() ?: return null
        return runCatching { repo.getDocument(id) }.getOrNull()
    }

    /**
     * V2T review fix: the SAME recorded identity check Undo uses. Runs on IO;
     * never adopts the current identity at tap time, so a reopened receipt whose
     * id was reused cannot authorize an action on somebody else's document.
     */
    private suspend fun identityStillMatches(): Boolean = withContext(Dispatchers.IO) {
        val expected = outputIdentity
        when {
            expected == null -> docIds.isEmpty() && files.isEmpty()
            expected.startsWith(CHEAP_IDENTITY_PREFIX) -> false
            // No ledger write here: a verification re-check must never extend producer authority.
            else -> captureOutputIdentityBlocking(
                this@ToolResultActivity, docIds, files, recordLedger = false
            ) == expected
        }
    }

    /** Chaining re-checks identity first, with both actions held disabled. */
    private fun withVerifiedOutput(action: (com.scanwhirl.app.model.ScanDocument) -> Unit) {
        if (chainChecking) return
        chainChecking = true
        val buttons = listOf(
            findViewById<View>(R.id.v2t_compress_copy),
            findViewById<View>(R.id.v2t_protect_copy)
        )
        buttons.forEach { it?.isEnabled = false }
        lifecycleScope.launch {
            val matches = try {
                identityStillMatches()
            } finally {
                chainChecking = false
                buttons.forEach { it?.isEnabled = true }
            }
            if (!matches) {
                fail(getString(R.string.ux130_l3_copy_changed))
                return@launch
            }
            val doc = verifiedOutputDoc()
                ?: return@launch fail(getString(R.string.tools_result_nothing))
            action(doc)
        }
    }

    private fun chainCompress() = withVerifiedOutput { doc ->
        startActivity(ToolSetupActivity.intent(this, "compress", selectedDocId = doc.id))
    }

    private fun chainProtect() = withVerifiedOutput { doc ->
        LockFlow(this, repo, v2tHost, { listOf(doc) }, { _ -> }).protectDocument(doc)
    }

    // ---- content ----------------------------------------------------------

    private fun render() {
        if (alreadyCompact) {
            renderAlreadyCompact()
            return
        }
        val completeBytes = if (isCompressResult) completeCompressionOutputBytes() else null
        if (isCompressResult && (completeBytes == null || compressionUnavailable) && !undone) {
            renderMissingCompression()
            return
        }
        // R3: only a real image decode fills this line; a PDF/file/state result never inherits it.
        val docs = docIds.mapNotNull { runCatching { repo.getDocument(it) }.getOrNull() }
        val measured = completeBytes ?: when {
            docs.isNotEmpty() -> docs.sumOf { if (it.pdfFile.isFile) it.pdfFile.length() else 0L }
            files.isNotEmpty() -> files.sumOf { if (it.isFile) it.length() else 0L }
            else -> 0L
        }
        val pages = docs.sumOf { it.pageCount }
        resultSpec = resultSpec.copy(facts = ResultSpec.Facts(measured, pages = pages.takeIf { it > 0 }))
        if (isCompressResult) {
            val before = beforeBytes
            val limitBytes = targetBytes
            val exact = measured > 0 && limitBytes != null && measured != limitBytes &&
                StatusLine.formatBytes(measured) == StatusLine.formatBytes(limitBytes)
            val hero = summary.parent as LinearLayout
            hero.orientation = if (exact) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            summary.layoutParams = LinearLayout.LayoutParams(
                if (exact) ViewGroup.LayoutParams.MATCH_PARENT else 0,
                ViewGroup.LayoutParams.WRAP_CONTENT, if (exact) 0f else 1f
            )
            val outputSize = if (exact) getString(R.string.rs_bytes, measured) else StatusLine.formatBytes(measured)
            if (measured <= 0L) {
                summary.text = getString(R.string.compress_result_size_unknown)
                summary.contentDescription = summary.text
                chipView.visibility = View.GONE
            } else if (before != null && before > 0L) {
                val from = StatusLine.formatBytes(before)
                val to = outputSize
                summary.text = getString(R.string.rs_size_hero, from, to)
                summary.contentDescription = getString(
                    R.string.rs_hero_a11y_size, from, to, reductionA11y(before, measured)
                )
                val target = targetBytes
                chipView.text = target?.let { t ->
                    val limit = StatusLine.formatBytes(t)
                    when {
                        measured > t -> getString(R.string.rs_over_limit, limit)
                        measured == t -> getString(R.string.rs_at_limit, limit)
                        else -> getString(R.string.rs_under_limit, limit)
                    }
                } ?: reductionChip(before, measured)
                setStatusIcon(chipView, measured < before && (target == null || measured <= target))
                chipView.visibility = View.VISIBLE
            } else {
                summary.text = getString(R.string.compress_result_size, outputSize)
                summary.contentDescription = summary.text
                val target = targetBytes
                if (target != null) {
                    val limit = StatusLine.formatBytes(target)
                    chipView.text = when {
                        measured > target -> getString(R.string.rs_over_limit, limit)
                        measured == target -> getString(R.string.rs_at_limit, limit)
                        else -> getString(R.string.rs_under_limit, limit)
                    }
                    setStatusIcon(chipView, measured <= target)
                    chipView.visibility = View.VISIBLE
                } else {
                    chipView.visibility = View.GONE
                }
            }
            if (exact && limitBytes != null) {
                val excess = measured - limitBytes
                chipView.text = when {
                    excess < 0 -> getString(R.string.rs_exact_under, limitBytes)
                    excess == 1L -> getString(R.string.rs_exact_one_over, limitBytes)
                    else -> getString(R.string.rs_exact_over, limitBytes, excess)
                }
            }
        } else {
            // UX_RULES_SCANNER: the hero is numbers only. A producer note (Form photo's six-line
            // measurement paragraph) is detail: it lives in More, never on the face of the screen.
            val fact = measuredFactFromNote(note)
                ?: intent.getStringExtra(EXTRA_COMPARE_OUTCOME)?.takeIf { it.isNotBlank() }
                ?: (if (pages > 0) resources.getQuantityString(R.plurals.rs_fact_pages, pages, pages) +
                    "\u00A0· " + StatusLine.formatBytes(measured) else null)
                ?: (if (measured > 0L) getString(R.string.compress_result_size, StatusLine.formatBytes(measured)) else null)
                ?: getString(R.string.tools_result_nothing)
            summary.text = fact
            summary.contentDescription = fact
            chipView.visibility = View.GONE
        }
        // S3: no unit may strand on its own line ("413 x 531 px · JPG · 2.0" / "KB"). A number
        // and its unit are one word, and so is a dimension pair.
        summary.text = keepUnits(summary.text.toString())
        summary.contentDescription = keepUnits(summary.contentDescription?.toString().orEmpty())
        chipView.text = keepUnits(chipView.text.toString())
        chipView.contentDescription = chipView.text

        val name = when {
            docs.size == 1 -> docs.first().name
            docs.size > 1 -> getString(R.string.tools_result_name_more, docs.first().name, docs.size - 1)
            files.size == 1 -> files.first().name
            files.size > 1 -> getString(R.string.tools_result_name_more, files.first().name, files.size - 1)
            else -> ""
        }
        renderSavedLine(name)

        if (idCardFlow) {
            previewHost.visibility = View.VISIBLE
            preview.visibility = View.VISIBLE
            previewPreview(docs.firstOrNull()?.pageFiles?.firstOrNull())
        } else bindOutputPreview()
        renderMoreLocation()
        moreNote?.let { view ->
            // UX_RULES_SCANNER: never the full producer paragraph. At most a 2-line summary
            // (<= MORE_NOTE_WORDS words); the rest sits behind an info "Details" sheet.
            val full = note?.trim()?.takeIf { it.isNotBlank() }
            view.isVisible = full != null
            view.maxLines = 2
            view.ellipsize = android.text.TextUtils.TruncateAt.END
            if (full == null) {
                view.text = ""
                view.setCompoundDrawablesRelative(null, null, null, null)
                view.setOnClickListener(null)
                view.isClickable = false
            } else {
                view.text = getString(R.string.rs_details_title)
                val d = androidx.appcompat.content.res.AppCompatResources
                    .getDrawable(this, R.drawable.ic_sym_info)?.mutate()
                val size = SwStyle.dp(this, SwStyle.SPACE_6_DP)
                d?.setBounds(0, 0, size, size)
                d?.setTint(view.currentTextColor)
                // Keep the info mark next to Details. A trailing mark on a weighted view
                // reads as part of the separate Rename action on narrower screens.
                view.setCompoundDrawablesRelative(d, null, null, null)
                view.compoundDrawablePadding = SwStyle.dp(this, SwStyle.SPACE_2_DP)
                view.contentDescription = getString(R.string.rs_details_title)
                view.isClickable = true
                view.minimumHeight = SwStyle.dp(this, SwStyle.TOUCH_MIN_DP)
                view.gravity = Gravity.CENTER_VERTICAL
                SwStyle.asButton(view)
                view.setOnClickListener {
                    SwSheet.note(this, getString(R.string.rs_details_title), keepUnits(full)).show()
                }
            }
        }
        renderV2tStatus()
        bindCompare()
        // No proof surface for state-only tools: no empty band, no dead tap. This also sets
        // the compact/expanded proof height from the same decision.
        syncProofVisibility()
    }

    /** The compact proof opens the real output at full size in a sheet (design #6). */
    private fun showPreviewSheet() {
        if (isCompressResult && !alreadyCompact && completeCompressionOutputBytes() == null) {
            renderMissingCompression()
            return
        }
        val drawable = preview.drawable ?: return
        val image = ImageView(this).apply {
            setImageDrawable(drawable.constantState?.newDrawable(resources)?.mutate() ?: drawable)
            scaleType = ImageView.ScaleType.FIT_CENTER
            adjustViewBounds = photoProof == PhotoProof.STANDARD
            contentDescription = getString(R.string.tools_result_preview)
            if (photoProof != PhotoProof.STANDARD) {
                // The preview view is intentionally larger than either inline paper.
                // An intrinsic-size ImageView can otherwise shrink a low-resolution JPEG.
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    SwStyle.dp(this@ToolResultActivity, if (photoProof == PhotoProof.RECEIPT) 236f else 414f)
                )
                background = SwStyle.rounded(this@ToolResultActivity,
                    SwStyle.color(this@ToolResultActivity, R.color.tok_preview_backdrop), 12f)
                clipToOutline = true
            }
        }
        val sheet = SwSheet.builder(this)
            .setTitle(getString(if (photoProof == PhotoProof.STANDARD)
                R.string.rs_preview_expand else R.string.muse_form_photo_view))
            .setContent(image)
            .setSecondary(android.R.string.cancel)
            .build()
        if (com.scanwhirl.app.util.SecureView.isSecure(window) ||
            com.scanwhirl.app.util.Prefs.blockDocScreenshots(this)) sheet.secure()
        if (photoProof != PhotoProof.STANDARD) {
            sheet.setOnDismissListener {
                if (!isFinishing && !isDestroyed && visualHost.isShown) visualHost.requestFocus()
            }
        }
        sheet.show()
    }

    /**
     * S1 (round 5): the one place that decides whether the proof is shown. Called after every
     * producer path, including the asynchronous image/PDF first-page decode, so a real output
     * never stays hidden behind a stale GONE.
     */
    private fun syncProofVisibility() {
        if (!::visualHost.isInitialized) return
        if (compressionUnavailable) {
            visualHost.visibility = View.GONE
            return
        }
        val proofIsCompare = compareView?.isVisible == true
        val proofIsImage = previewHost.isVisible && preview.isVisible && preview.drawable != null
        visualHost.isVisible = proofIsCompare || proofIsImage
        // The expand affordance belongs to the compact single-image preview only; a compare
        // stack is already full and a hidden host is not a control (no dead button).
        val canExpand = !idCardFlow && !proofIsCompare && proofIsImage && !expanded
        visualHost.isClickable = canExpand
        visualHost.isFocusable = canExpand
        visualHost.contentDescription =
            if (!canExpand) null else getString(if (photoProof == PhotoProof.STANDARD)
                R.string.rs_preview_expand else R.string.muse_form_photo_view)
        // The ordinary Library result already has a visible Open action. Keep the sheet
        // itself tappable and named for screen readers without obscuring the bottom of the
        // actual page with a duplicate text overlay. Other result modes keep their own cues.
        previewHint.isVisible = canExpand && !plainLibraryReceipt()
        if (!idCardFlow && photoProof == PhotoProof.STANDARD &&
            visualHost.layoutParams is LinearLayout.LayoutParams) {
            visualHost.layoutParams = (visualHost.layoutParams as LinearLayout.LayoutParams).apply {
                height = if (proofIsCompare || expanded) ViewGroup.LayoutParams.WRAP_CONTENT
                // R14/R3: at 200% the whole-page image card gives 20 dp back to the fold; the
                // page stays whole (MATCH_PARENT), it is just drawn smaller.
                else SwStyle.dp(
                    this@ToolResultActivity,
                    when {
                        resources.configuration.fontScale >= 1.8f -> 130f
                        plainLibraryReceipt() && resources.configuration.fontScale <= 1.15f &&
                            resources.configuration.screenHeightDp >= 620 ->
                            (resources.configuration.screenHeightDp * 0.44f).coerceIn(248f, 328f)
                        plainLibraryReceipt() && resources.configuration.screenHeightDp >= 620 -> 248f
                        else -> PREVIEW_COMPACT_DP
                    }
                )
            }
        }
    }

    private fun renderMoreLocation() {
        if (compressionUnavailable) return
        val name = docIds.firstOrNull()?.let { repo.getDocument(it)?.name }
            ?: files.firstOrNull()?.name.orEmpty()
        renderSavedLine(name)
        moreLocation?.let { view ->
            // File-only results already show their saved location on the name card.
            val text = if (docIds.any { repo.getDocument(it) != null }) {
                chosenLocationName?.let { getString(R.string.rs_where_chosen) + "\u00A0· " + it }
                    ?: documentsExistingName?.let {
                        getString(R.string.rs_where_documents_existing) + "\u00A0· " + it
                    }
                    ?: savedCopy?.let { getString(R.string.rs_where_documents) + "\u00A0· " + it.name }
            } else {
                null
            }
            view.isVisible = text != null
            view.text = text.orEmpty()
        }
    }

    /**
     * Pull the two deciding numbers out of a producer's measurement note, so the screen shows
     * "140 × 60 px · 32 KB" instead of the whole paragraph. The note itself stays in More.
     */
    private fun measuredFactFromNote(note: String?): String? {
        if (note.isNullOrBlank()) return null
        val px = Regex("""(\d+)\s*[×xX]\s*(\d+)\s*px""").find(note)?.let {
            "${it.groupValues[1]} × ${it.groupValues[2]} px"
        }
        val size = Regex("""\b\d+(?:\.\d+)?\s*(?:KB|MB|GB|B)\b""").find(note)?.value
        return listOfNotNull(px, size).joinToString("\u00A0· ").takeIf { it.isNotBlank() }
    }

    /** UX_RULES_SCANNER: status by vector icon, never a glyph in shipped text. */
    internal fun setStatusIcon(view: TextView, ok: Boolean) {
        val d = androidx.appcompat.content.res.AppCompatResources.getDrawable(
            this, if (ok) R.drawable.ic_sym_check else R.drawable.ic_sym_error
        )?.mutate()
        val size = SwStyle.dp(this, 16f)
        d?.setBounds(0, 0, size, size)
        d?.setTint(SwStyle.color(this, if (ok) R.color.rv_accent else R.color.laser_danger))
        view.setCompoundDrawablesRelative(d, null, null, null)
        view.compoundDrawablePadding = SwStyle.dp(this, 6f)
    }

    /**
     * Never present vanished or incomplete compressed output as a zero-byte achievement,
     * even when Last result remembers a hit. Original pages are not deleted or exported here.
     */
    private fun renderMissingCompression() {
        if (outcomeClass != OutcomeClass.OUTPUT_UNAVAILABLE) {
            outcomeClass = OutcomeClass.OUTPUT_UNAVAILABLE
            persistReceipt()
        }
        resultSpec = resultSpec.copy(facts = null)
        rootView.findViewWithTag<TextView>("result-headline")?.apply {
            text = getString(R.string.astra_compress_missing_file)
            setTextColor(SwStyle.color(this@ToolResultActivity, R.color.f2_danger))
            isVisible = true
        }
        summary.text = getString(R.string.compress_result_size_unknown)
        summary.contentDescription = summary.text
        v2tStatus?.apply {
            text = summary.text
            contentDescription = text
            visibility = View.GONE
        }
        chipView.text = ""
        chipView.contentDescription = null
        chipView.visibility = View.GONE
        rootView.findViewWithTag<View>("result-name-card")?.visibility = View.GONE
        savedLine.visibility = View.GONE
        visualHost.visibility = View.GONE
        previewHost.visibility = View.GONE
        compareView?.visibility = View.GONE
        moreLocation?.visibility = View.GONE
        moreNote?.visibility = View.GONE
        saveAnotherCopy?.visibility = View.GONE
        if (!::bottomBar.isInitialized) return
        bottomBar.removeAllViews()
        bottomBar.orientation = LinearLayout.HORIZONTAL
        val sourceExists = receiptSourceId?.let { id ->
            runCatching { repo.getDocument(id) }.getOrNull()?.pdfFile?.let { it.isFile && it.length() > 0L }
        } == true
        if (sourceExists) {
            bottomBar.addView(button(getString(R.string.rs_retry), R.id.rsTryStrong, primary = true) { tryStrong() },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = SwStyle.dp(this@ToolResultActivity, 8f)
                })
        }
        bottomBar.addView(button(getString(R.string.tools_result_done), R.id.rsDone,
            primary = !sourceExists) { showInLibrary() },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    }

    private fun renderAlreadyCompact() {
        summary.text = getString(R.string.rs_already_compact_title)
        summary.contentDescription = summary.text
        chipView.visibility = View.GONE
        savedLine.text = getString(R.string.rs_already_compact_msg)
        savedLine.isVisible = true
        savedLine.contentDescription = savedLine.text
        previewHost.visibility = View.GONE
        compareView?.visibility = View.GONE
    }

    /** The one receipt: a quiet 14sp status line, then the 15sp bold output name on its own line. */
    private fun renderSavedLine(name: String) {
        if (name.isBlank()) {
            savedLine.isVisible = false
            return
        }
        savedLine.isVisible = true
        val libraryStatus = getString(R.string.w3_where_library, "")
            .trim().trimEnd(':', '：').trim()
        val status = when {
            docIds.any { repo.getDocument(it) != null } -> libraryStatus + when {
                receiptSourceId?.let { it in docIds } == true -> ""
                sourceKept -> getString(R.string.rs_saved_suffix_kept).removePrefix("”")
                receiptSourceId != null -> getString(R.string.rs_saved_suffix_missing).removePrefix("”")
                else -> ""
            }
            chosenLocationName != null -> getString(R.string.rs_where_chosen)
            savedCopy != null -> getString(R.string.rs_where_documents)
            documentsExistingName != null -> getString(R.string.rs_where_documents_existing)
            else -> getString(R.string.rs_not_saved_yet)
        }.replace(" · ", "\u00A0· ")
        val shownName = when {
            docIds.any { repo.getDocument(it) != null } -> name
            chosenLocationName != null -> chosenLocationName.orEmpty()
            savedCopy != null -> savedCopy!!.name
            documentsExistingName != null -> documentsExistingName.orEmpty()
            else -> name
        }
        val where = if (status.isBlank()) shownName else status + "\n" + shownName
        // 1.3.0 hierarchy: status 12sp secondary, name 15sp bold primary. No inline size jump.
        val styled = SpannableString(where)
        if (status.isNotBlank()) {
            styled.setSpan(
                android.text.style.ForegroundColorSpan(SwStyle.color(this, R.color.sw_text_secondary)),
                0, status.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
            styled.setSpan(
                android.text.style.RelativeSizeSpan(12f / if (plainLibraryReceipt()) 21f else 15f),
                0, status.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
            styled.setSpan(
                StyleSpan(Typeface.NORMAL), 0, status.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }
        savedLine.text = styled
        savedLine.contentDescription = where
        // The spec's collision note: only when the name itself carries the auto-number.
        collisionNote?.visibility = if (
            Regex("""\(\d+\)\s*$""").containsMatchIn(shownName)
        ) View.VISIBLE else View.GONE
    }

    /**
     * The visible Rename affordance on the result card. It edits the name the save actually used:
     * a Library document through [ScanRepository.renameDocument], a file-only result by renaming
     * the produced file in place. Collision handling is the shared [SwNameField].
     */
    private fun openRenameSheet() {
        val doc = docIds.singleOrNull()?.let { runCatching { repo.getDocument(it) }.getOrNull() }
        val file = if (doc == null) files.firstOrNull() else null
        if (doc == null && file == null) {
            fail(getString(R.string.tools_result_nothing))
            return
        }
        val suffix = doc?.let { ".pdf" } ?: file?.let { f ->
            val name = f.name
            val dot = name.lastIndexOf('.')
            if (dot > 0) name.substring(dot) else null
        }
        val current = doc?.name ?: file!!.name.removeSuffix(suffix.orEmpty())
        val existingSet: Set<String> = if (doc != null) {
            runCatching { repo.listDocuments(includeVaulted = true).map { it.name }.toSet() }
                .getOrDefault(emptySet())
        } else {
            file?.parentFile?.listFiles()?.map { it.nameWithoutExtension }.orEmpty().toSet()
        }
        val existing = { existingSet }
        val field = com.scanwhirl.app.ui.kit.SwNameField.create(
            this,
            initial = current,
            suffix = suffix,
            existingNames = existing,
            exceptName = current
        )
        val sheet = com.scanwhirl.app.ui.kit.SwSheet.builder(this)
            .setTitle(R.string.rename)
            .setContent(field)
            .setSecondary(android.R.string.cancel)
            .build()
        sheet.setPrimary(R.string.rename) {
            if (field.getName().isBlank()) {
                field.showMessage(getString(R.string.co_name_required))
                return@setPrimary
            }
            if (field.getName().any { it in "/\\:*?\"<>|" }) return@setPrimary
            val newName = field.finalName()
            sheet.dismiss()
            lifecycleScope.launch {
                try {
                    val refreshed = withContext(Dispatchers.IO) {
                        if (doc != null) {
                            repo.renameDocument(doc.id, newName)
                            captureOutputIdentityBlocking(
                                this@ToolResultActivity, listOf(doc.id), emptyList()
                            )
                        } else if (file != null) {
                            val originals = files.toList()
                            originals.forEachIndexed { index, source ->
                                val targetName = if (originals.size == 1) {
                                    newName + suffix.orEmpty()
                                } else {
                                    "$newName ${index + 1} of ${originals.size}${suffix.orEmpty()}"
                                }
                                val target = File(source.parentFile, targetName)
                                if (target != source) {
                                    if (target.exists() || !source.renameTo(target)) {
                                        throw java.io.IOException()
                                    }
                                    val listIndex = files.indexOf(source)
                                    if (listIndex >= 0) files[listIndex] = target
                                }
                            }
                            captureOutputIdentityBlocking(
                                this@ToolResultActivity, emptyList(), files.toList()
                            )
                        } else {
                            null
                        }
                    }
                    // A rename changes meta.txt, so the destructive identity is reissued on IO;
                    // otherwise "Remove copy" would correctly fail closed after a rename.
                    if (refreshed != null) outputIdentity = refreshed
                    resultSpec = resultSpec.copy(files = files.toList())
                    persistReceipt()
                    render()
                    Toast.makeText(this@ToolResultActivity, R.string.tl14_name_saved, Toast.LENGTH_SHORT).show()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    fail(getString(R.string.tl14_name_save_failed))
                }
            }
        }
        sheet.show()
    }

    /** Decode only actual output bytes, with library protection rechecked on IO. */
    private fun bindOutputPreview() {
        val revision = ++outputPreviewRevision
        // Form photo renders only the current output. A Rename/Remove can invalidate a
        // decode while it was off-main, so bind back to this exact recorded file.
        val expectedPhoto = if (photoProof == PhotoProof.STANDARD) null else files.singleOrNull()
        previewHost.isVisible = false
        preview.isVisible = false
        if (docIds.isEmpty() && files.size == 1 && isTypedFile(files.first())) {
            previewHost.isVisible = true
            showFileCard(files.first())
            if (mime == "application/pdf" && toolId !in setOf("protect", "unlock"))
                bindPdfFilePreview(files.first())
            return
        }
        if (toolId in noVisualTools || alreadyCompact) return
        if (isCompressResult || toolId in markTools) return
        lifecycleScope.launch {
            val measured = withContext(Dispatchers.IO) {
                val doc = docIds.firstOrNull()?.let { repo.getDocument(it) }
                val source = receiptSourceId?.let { repo.getDocument(it) }
                if (doc?.isLocked == true || doc?.isVaulted == true ||
                    source?.isLocked == true || source?.isVaulted == true) return@withContext null
                val file = doc?.pageFiles?.firstOrNull() ?: files.firstOrNull()?.takeIf {
                    mime.startsWith("image/") && it.canonicalPath.startsWith(cacheDir.canonicalPath + File.separator)
                } ?: return@withContext null
                val bitmap = runCatching { ImageTools.decodeSampledFile(file, 900) }.getOrNull()
                    ?: return@withContext null
                val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                android.graphics.BitmapFactory.decodeFile(file.path, bounds)
                Triple(bitmap, bounds.outWidth, bounds.outHeight)
            } ?: return@launch
            if (isFinishing || isDestroyed || undone ||
                (expectedPhoto != null && (outputPreviewRevision != revision || files.singleOrNull() != expectedPhoto))) {
                measured.first.recycle()
                return@launch
            }
            preview.setImageBitmap(measured.first)
            preview.isVisible = true
            previewHost.isVisible = true
            // S1 (round 5): the proof host visibility was decided before this decode finished,
            // so the image result published no preview at all. Recompute it now that the real
            // output bitmap exists (and after the PDF first-page path below).
            syncProofVisibility()
            if (docIds.isEmpty()) {
                val bytes = files.sumOf { it.length() }
                resultSpec = resultSpec.copy(facts = ResultSpec.Facts(bytes,
                    width = measured.second, height = measured.third))
                val size = if (toolId == "form_ready")
                    FormPresets.formatKb(bytes)
                else StatusLine.formatBytes(bytes)
                val full = getString(R.string.rs_image_facts, measured.second, measured.third,
                    files.firstOrNull()?.extension?.uppercase(java.util.Locale.ROOT).orEmpty(), size)
                // R3/R19: NBSP before every middle dot, so a wrapped facts line can only break
                // after the separator; the KB token never starts a line with "·".
                summary.text = keepUnits(full).replace(" · ", "\u00A0· ")
                summary.contentDescription = summary.text
            }
        }
    }

    /** A file-only PDF still gets its real first page; encrypted/unreadable files keep the type card. */
    private fun bindPdfFilePreview(file: File) {
        lifecycleScope.launch {
            val rendered = withContext(Dispatchers.IO) {
                synchronized(ScanRepository.PDF_LOCK) {
                    val source = receiptSourceId?.let { repo.getDocument(it) }
                    if (source?.isLocked == true || source?.isVaulted == true ||
                        !file.canonicalPath.startsWith(cacheDir.canonicalPath + File.separator)) return@synchronized null
                    runCatching {
                        android.os.ParcelFileDescriptor.open(file, android.os.ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
                            android.graphics.pdf.PdfRenderer(fd).use { renderer ->
                                renderer.openPage(0).use { page ->
                                    val scale = 900.0 / maxOf(page.width, page.height).coerceAtLeast(1)
                                    val bitmap = android.graphics.Bitmap.createBitmap(
                                        (page.width * scale).toInt().coerceAtLeast(1),
                                        (page.height * scale).toInt().coerceAtLeast(1),
                                        android.graphics.Bitmap.Config.ARGB_8888)
                                    try {
                                        // Page paper is a document pixel, not a theme surface.
                                        bitmap.eraseColor(android.graphics.Color.WHITE)
                                        page.render(bitmap, null, null, android.graphics.pdf.PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                        bitmap to renderer.pageCount
                                    } catch (e: Throwable) {
                                        bitmap.recycle()
                                        throw e
                                    }
                                }
                            }
                        }
                    }.getOrNull()
                }
            } ?: return@launch
            if (isFinishing || undone || compressionUnavailable) {
                rendered.first.recycle()
                return@launch
            }
            previewHost.removeViews(1, (previewHost.childCount - 1).coerceAtLeast(0))
            previewHost.layoutParams = previewHost.layoutParams.apply {
                height = SwStyle.dp(this@ToolResultActivity, SwStyle.SPACE_6_DP * 9)
            }
            preview.setImageBitmap(rendered.first)
            preview.isVisible = true
            syncProofVisibility()
            summary.text = resources.getQuantityString(R.plurals.rs_fact_pages, rendered.second, rendered.second) +
                "\u00A0· " + StatusLine.formatBytes(file.length())
            resultSpec = resultSpec.copy(facts = ResultSpec.Facts(file.length(), pages = rendered.second))
        }
    }

    /** Rounding can print "1.6 MB → 1.6 MB"; the chip then states the real signed delta. */
    private fun reductionChip(before: Long, after: Long): String = when {
        after >= before -> getString(R.string.rs_delta_larger, StatusLine.formatBytes(after - before))
        StatusLine.formatBytes(before) == StatusLine.formatBytes(after) ->
            getString(R.string.rs_delta_smaller, StatusLine.formatBytes(before - after))
        before / after.coerceAtLeast(1L) >= 2L ->
            getString(R.string.rs_chip_ratio, before / after.coerceAtLeast(1L))
        else -> getString(
            R.string.rs_chip_percent,
            ((before - after) * 100 / before).toInt().coerceIn(1, 99)
        )
    }

    private fun reductionA11y(before: Long, after: Long): String = when {
        after >= before -> getString(R.string.rs_delta_larger, StatusLine.formatBytes(after - before))
        before / after.coerceAtLeast(1L) >= 2L ->
            getString(R.string.rs_reduction_a11y_ratio, before / after.coerceAtLeast(1L))
        else -> getString(
            R.string.rs_reduction_a11y_percent,
            ((before - after) * 100 / before).toInt().coerceIn(1, 99)
        )
    }

    /** V2T T1: the status remains a live a11y node; the visible receipt is the one saved row. */
    private fun renderV2tStatus() {
        val view = v2tStatus ?: return
        val source = receiptSourceId
        when {
            source == null -> view.text = ""
            repo.getDocument(source) != null -> {
                view.text = getString(R.string.v2t_new_copy_original_kept)
                view.contentDescription = view.text
            }
            else -> {
                view.text = getString(R.string.v2t_original_missing)
                view.contentDescription = view.text
            }
        }
        view.isVisible = false
    }

    /** Receipt bookkeeping stays; the visible receipt is the single saved row above. */
    private fun refreshLocationLines() = Unit

    /** Lane RS: reopen a stronger compress setup for the untouched source document. */
    private fun tryStrong() {
        val source = receiptSourceId ?: return
        startActivity(ToolSetupActivity.intent(this, "compress", selectedDocId = source))
        finish()
    }
    // ---- Lane RS: the one proof surface -----------------------------------

    /** One After page, no Before: a mark was added and the rest of the page is unchanged. */
    private val markTools = setOf(
        "sign", "add_text", "draw", "highlight", "stamp", "watermark", "page_numbers"
    )

    /** State-only tools carry no page image at all (never decode a protected/vaulted source). */
    private val noVisualTools = setOf(
        "protect", "unlock", "ocr", "ocr_hindi", "clear_metadata", "redact", "pdf_a", "pdfa"
    )

    private fun bindCompare() {
        val view = compareView ?: return
        if (alreadyCompact) {
            view.visibility = View.GONE
            return
        }
        val explicit = intent.getStringExtra(EXTRA_COMPARE_OUTCOME)
        val model = when {
            explicit != null && toolId in noVisualTools ->
                CompareModel(explicit, ComparePane(caption = ""), ComparePane(caption = ""),
                    mode = CompareMode.NONE)
            isCompressResult -> compressCompareModel()
            toolId in markTools -> markCompareModel()
            !explicit.isNullOrBlank() -> explicitCompareModel(explicit)
            else -> null
        }
        if (model == null) {
            view.visibility = View.GONE
            return
        }
        view.visibility = View.VISIBLE
        view.bind(model, lifecycleScope, canDecode = { path ->
            // Compress binds each side to its specific owned first page and revision.
            if (model.mode == CompareMode.COMPRESS_FIRST_PAGE) {
                listOf(model.before, model.after).filter { it.imagePath == path }.let { matches ->
                    matches.size == 1 && matches.all { pane ->
                        pane.sourceId?.let { repo.getDocument(it) }?.let { doc ->
                            doc.revision == pane.sourceRevision && !doc.isLocked && !doc.isVaulted &&
                                doc.pageFiles.firstOrNull()?.canonicalPath == File(path).canonicalPath
                        } == true
                    }
                }
            } else (docIds + listOfNotNull(receiptSourceId)).any { id ->
                repo.getDocument(id)?.let { doc ->
                    !doc.isLocked && !doc.isVaulted &&
                        doc.pageFiles.any { it.canonicalPath == File(path).canonicalPath }
                } == true
            }
        })
    }

    private fun compareModeForTool(): CompareMode = when {
        toolId in noVisualTools || !intent.getBooleanExtra(EXTRA_COMPARE_SHOW_TOGGLE, true) ->
            CompareMode.NONE
        toolId in markTools -> CompareMode.AFTER_ONLY
        toolId == "compress" || toolId == "resize" -> CompareMode.ZOOM_STACKED
        else -> CompareMode.NONE
    }

    /** Measured proof supplied by a producer (OCR words, removed fields, page counts, ...). */
    private fun explicitCompareModel(outcome: String): CompareModel {
        fun pane(captionKey: String, imageKey: String, detailKey: String, missing: Int): ComparePane {
            // Explicit image extras are not authority to bypass a source/output's protection.
            val protected = (docIds + listOfNotNull(receiptSourceId)).any { id ->
                repo.getDocument(id)?.let { it.isLocked || it.isVaulted } != false
            }
            val path = intent.getStringExtra(imageKey)?.takeIf { it.isNotBlank() && !protected }
            return ComparePane(
                imagePath = path,
                caption = intent.getStringExtra(captionKey)?.takeIf { it.isNotBlank() }
                    ?: getString(R.string.cc_no_numbers),
                detail = intent.getStringArrayExtra(detailKey)?.toList().orEmpty(),
                emptyText = if (path == null) getString(missing) else null
            )
        }
        return CompareModel(
            outcome = outcome,
            before = pane(
                EXTRA_COMPARE_BEFORE_CAPTION, EXTRA_COMPARE_BEFORE_IMAGE,
                EXTRA_COMPARE_BEFORE_DETAIL, R.string.cc_no_before_image
            ),
            after = pane(
                EXTRA_COMPARE_AFTER_CAPTION, EXTRA_COMPARE_AFTER_IMAGE,
                EXTRA_COMPARE_AFTER_DETAIL, R.string.cc_no_after_image
            ),
            pageLabel = intent.getStringExtra(EXTRA_COMPARE_PAGE)?.takeIf { it.isNotBlank() },
            mode = compareModeForTool()
        )
    }

    /**
     * Compress uses the bytes we actually produced and the source document's first page as the
     * real before image. A locked/vaulted source is never decoded to plaintext here.
     */
    private fun compressCompareModel(): CompareModel {
        val after = measuredOutputBytes().takeIf { it > 0L }
        val before = beforeBytes?.takeIf { it > 0L }
        val source = receiptSourceId?.let { id -> runCatching { repo.getDocument(id) }.getOrNull() }
            ?.takeIf { !it.isLocked && !it.isVaulted }
        val output = docIds.firstOrNull()
            ?.let { id -> runCatching { repo.getDocument(id) }.getOrNull() }
            ?.takeIf { !it.isLocked && !it.isVaulted }
        val beforeImage = source?.pageFiles?.firstOrNull()?.takeIf { it.isFile }?.path
        val afterImage = output?.pageFiles?.firstOrNull()?.takeIf { it.isFile }?.path
        return CompareModel(
            outcome = summary.text.toString(),
            before = ComparePane(
                imagePath = beforeImage,
                sourceId = source?.id, sourceRevision = source?.revision,
                caption = before?.let { keepUnits(StatusLine.formatBytes(it)) } ?: getString(R.string.cc_no_numbers),
                emptyText = if (beforeImage == null) getString(R.string.cc_no_before_image) else null
            ),
            after = ComparePane(
                imagePath = afterImage,
                sourceId = output?.id, sourceRevision = output?.revision,
                caption = after?.let { keepUnits(StatusLine.formatBytes(it)) } ?: getString(R.string.cc_no_numbers),
                emptyText = if (afterImage == null) getString(R.string.cc_no_after_image) else null
            ),
            pageLabel = getString(R.string.cc_page, 1),
            mode = CompareMode.COMPRESS_FIRST_PAGE
        )
    }

    /** Page tools: one After page with an honest mark caption, never a duplicate Before page. */
    private fun markCompareModel(): CompareModel {
        val output = docIds.firstOrNull()
            ?.let { id -> runCatching { repo.getDocument(id) }.getOrNull() }
            ?.takeIf { !it.isLocked && !it.isVaulted }
        val afterImage = output?.pageFiles?.firstOrNull()?.takeIf { it.isFile }?.path
        return CompareModel(
            outcome = getString(R.string.cc_mark_added),
            before = ComparePane(caption = ""),
            after = ComparePane(
                imagePath = afterImage,
                caption = getString(R.string.rs_after_size_label, getString(R.string.cc_after_mark)),
                emptyText = if (afterImage == null) getString(R.string.cc_no_after_image) else null
            ),
            pageLabel = getString(R.string.cc_page, 1),
            mode = CompareMode.AFTER_ONLY
        )
    }

    /**
     * True for the results that have no page to render: the generated Office packages, a ZIP,
     * and a PDF the person produced (M6: a lone PDF result used to paint an empty white box;
     * it now gets the same type card as the other file results).
     */
    private fun isTypedFile(file: File): Boolean =
        file.name.endsWith(".docx") || file.name.endsWith(".xlsx") ||
            file.name.endsWith(".pptx") || file.name.endsWith(".zip") ||
            file.name.endsWith(".pdf", ignoreCase = true)

    /**
     * The file-type card (v2 UI run4a): the Office/ZIP/PDF results are real files with no page
     * image, so the preview area shows a big type badge, the file name, its size and
     * page/sheet/slide count instead of an empty white rectangle.
     */
    private fun showFileCard(file: File) {
        preview.isVisible = false
        previewHost.removeViews(1, (previewHost.childCount - 1).coerceAtLeast(0))
        val extension = file.extension.lowercase()
        val accent = when (extension) {
            "docx" -> R.color.file_docx
            "xlsx" -> R.color.file_xlsx
            "pptx" -> R.color.file_pptx
            "pdf" -> R.color.file_pdf
            else -> R.color.file_zip
        }
        val label = when (extension) {
            "docx" -> R.string.tools_result_type_docx
            "xlsx" -> R.string.tools_result_type_xlsx
            "pptx" -> R.string.tools_result_type_pptx
            "pdf" -> R.string.tools_result_type_pdf
            else -> R.string.tools_result_type_zip
        }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            val pad = SwStyle.dp(this@ToolResultActivity, 18f)
            setPadding(pad, pad, pad, pad)
        }
        val badge = SwStyle.text(
            this, 22f, SwStyle.color(this, R.color.sw_disc_ink), bold = true, letterSpacing = 0.08f
        ).apply {
            id = R.id.toolResultTypeBadge
            text = getString(label)
            gravity = Gravity.CENTER
            background = SwStyle.rounded(
                this@ToolResultActivity,
                SwStyle.color(this@ToolResultActivity, accent),
                radiusDp = 12f
            )
            val h = SwStyle.dp(this@ToolResultActivity, 18f)
            val v = SwStyle.dp(this@ToolResultActivity, 7f)
            setPadding(h, v, h, v)
        }
        card.addView(badge)
        card.addView(SwStyle.text(this, 15f, SwStyle.color(this, R.color.text_hologram_hi), bold = true).apply {
            id = R.id.toolResultFileName
            text = file.name
            isVisible = files.size == 1
            gravity = Gravity.CENTER
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = SwStyle.dp(this@ToolResultActivity, 12f) })
        val meta = SwStyle.text(this, 14f, SwStyle.color(this, R.color.sw_text_primary)).apply {
            id = R.id.toolResultFileMeta
            text = keepUnits(StatusLine.formatBytes(file.length()))
            gravity = Gravity.CENTER
        }
        card.addView(meta, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = SwStyle.dp(this@ToolResultActivity, 6f) })
        // T37 / O1-5: a PPTX is a picture deck. Say so on the result, but only claim speaker
        // notes when the file actually contains them; otherwise say there was no text to read.
        var pptxNoteView: TextView? = null
        if (extension == "pptx") {
            pptxNoteView = SwStyle.text(this, 13f, SwStyle.color(this, R.color.text_hologram_dim)).apply {
                id = R.id.toolResultRasterNote
                text = getString(R.string.tools_result_pptx_no_text_note)
                gravity = Gravity.CENTER
                setLineSpacing(0f, 1.2f)
            }
            card.addView(pptxNoteView, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = SwStyle.dp(this@ToolResultActivity, 8f) })
        }
        previewHost.addView(card, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        previewHost.layoutParams = previewHost.layoutParams.apply { height = ViewGroup.LayoutParams.WRAP_CONTENT }
        lifecycleScope.launch {
            val count = withContext(Dispatchers.IO) { OfficeFileCounts.count(file) }
            if (count != null && !isFinishing) {
                meta.text = getString(
                    R.string.tools_result_with_size, keepUnits(StatusLine.formatBytes(file.length())), countLabel(extension, count)
                )
            }
            if (extension == "pptx") {
                val withNotes = withContext(Dispatchers.IO) { PptxWriter.hasNotes(file) }
                if (!isFinishing) {
                    pptxNoteView?.text = getString(
                        if (withNotes) R.string.tools_result_pptx_note
                        else R.string.tools_result_pptx_no_text_note
                    )
                }
            }
        }
    }

    private fun countLabel(extension: String, count: Int): String = when (extension) {
        "docx" -> resources.getQuantityString(R.plurals.tools_result_pages, count, count)
        "xlsx" -> resources.getQuantityString(R.plurals.tools_result_sheets, count, count)
        "pptx" -> resources.getQuantityString(R.plurals.tools_result_slides, count, count)
        else -> resources.getQuantityString(R.plurals.tools_result_files_count, count, count)
    }

    private fun previewPreview(file: File?) {
        if (file == null) {
            preview.setImageResource(R.drawable.ic_sym_description)
            return
        }
        lifecycleScope.launch {
            val bitmap = withContext(Dispatchers.IO) { runCatching { ImageTools.decodeSampledFile(file, 900) }.getOrNull() }
            if (bitmap != null) preview.setImageBitmap(bitmap) else preview.setImageResource(iconFor(file))
        }
    }

    private fun iconFor(file: File): Int = when {
        file.name.endsWith(".zip") -> R.drawable.ic_sym_archive
        file.name.endsWith(".docx") -> R.drawable.ic_sym_description
        file.name.endsWith(".pptx") -> R.drawable.ic_sym_slideshow
        file.name.endsWith(".xlsx") -> R.drawable.ic_sym_table_chart
        else -> R.drawable.ic_sym_image
    }

    // ---- actions ----------------------------------------------------------

    /** Result bytes leave only when their current source authority allows this route. */
    private fun authorizeRoute(route: ExportAuthorization.Route): Boolean {
        if (isCompressResult && !alreadyCompact && completeCompressionOutputBytes() == null) {
            renderMissingCompression()
            return false
        }
        val docs = docIds.mapNotNull { runCatching { repo.getDocument(it) }.getOrNull() }
        if (docs.size != docIds.size) {
            fail(getString(R.string.sharegate_refused_unreadable))
            return false
        }
        for (doc in docs) {
            val refusal = ExportAuthorization.quickRefusal(doc, doc.revision, route)
            if (refusal != null) {
                fail(refusalText(route, refusal.reason))
                return false
            }
        }
        if (docs.isEmpty()) {
            for (file in files) {
                val refusal = ExportAuthorization.quickFileRefusal(file, route)
                if (refusal != null) {
                    fail(refusalText(route, refusal.reason))
                    return false
                }
            }
        }
        return true
    }

    /**
     * R2: a Documents refusal is named as a save failure, so it can never read as if the Library
     * copy above it also failed. Share/Open/Print keep their own uninterrupted wording.
     */
    private fun refusalText(route: ExportAuthorization.Route, reason: ExportAuthorization.Refusal): String {
        val message = ExportAuthorization.message(this, reason)
        return if (route == ExportAuthorization.Route.SAVE_COPY) {
            getString(R.string.tools_result_save_failed, message)
        } else {
            message
        }
    }

    /**
     * R2: the exact producer-bound output the checked Documents writer receives. The full gate
     * (not just the cheap state check) hashes these bytes against the doc's revision, so a
     * replaced output is refused instead of copied. Multi-entry results keep the already fully
     * authorized ZIP from [sourceForSave].
     */
    private fun verifiedSaveSource(fallback: File): File {
        val doc = docIds.singleOrNull()?.let { runCatching { repo.getDocument(it) }.getOrNull() }
        if (doc != null) {
            val proof = when (val decision = ExportAuthorization.authorize(
                doc, doc.revision, ExportAuthorization.Route.SAVE_COPY
            )) {
                is ExportAuthorization.Decision.Allowed -> decision.proof
                is ExportAuthorization.Decision.Refused ->
                    throw ExportAuthorization.RefusedException(
                        decision, ExportAuthorization.message(this, decision.reason)
                    )
            }
            return when (proof) {
                is ExportAuthorization.Proof.Pdf -> proof.file
                is ExportAuthorization.Proof.Bytes -> proof.file
                else -> throw ExportAuthorization.RefusedException(
                    ExportAuthorization.Decision.Refused(
                        ExportAuthorization.Refusal.UNVERIFIABLE,
                        ExportAuthorization.Route.SAVE_COPY,
                        doc.id
                    ),
                    getString(R.string.sharegate_refused_unverifiable)
                )
            }
        }
        if (docIds.isEmpty() && files.size == 1) {
            return when (val decision = ExportAuthorization.authorizeFile(
                files.single(), ExportAuthorization.Route.SAVE_COPY
            )) {
                is ExportAuthorization.Decision.Allowed ->
                    (decision.proof as ExportAuthorization.Proof.Bytes).file
                is ExportAuthorization.Decision.Refused ->
                    throw ExportAuthorization.RefusedException(
                        decision, ExportAuthorization.message(this, decision.reason)
                    )
            }
        }
        return fallback
    }

    private fun open() {
        if (!authorizeRoute(ExportAuthorization.Route.OPEN_WITH)) return
        val doc = docIds.firstOrNull()?.let { runCatching { repo.getDocument(it) }.getOrNull() }
        if (doc != null) {
            startActivity(DocumentViewerActivity.intent(this, doc.id))
            return
        }
        val file = files.firstOrNull()
        if (file == null || !file.isFile || file.length() == 0L) {
            return fail(getString(R.string.tools_result_nothing))
        }
        try {
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            val view = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mime)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(view)
        } catch (_: ActivityNotFoundException) {
            fail(getString(R.string.tools_result_open_failed))
        } catch (_: IllegalArgumentException) {
            fail(getString(R.string.tools_result_open_failed))
        }
    }

    private fun share() {
        if (!authorizeRoute(ExportAuthorization.Route.SHARE)) return
        val docs = docIds.mapNotNull { runCatching { repo.getDocument(it) }.getOrNull() }
        try {
            if (docs.size == 1) {
                ShareUtils.share(this, docs.first())
                return
            }
            if (docs.size > 1) {
                shareUris(
                    ExportAuthorization.documentItems(docs, ExportAuthorization.Route.MULTI_SHARE),
                    "application/pdf"
                )
                return
            }
            if (files.isEmpty()) return fail(getString(R.string.tools_result_nothing))
            if (files.size == 1) {
                ShareUtils.shareFile(this, files.first(), mime)
            } else {
                shareUris(ExportAuthorization.fileItems(files, ExportAuthorization.Route.SHARE), mime)
            }
        } catch (e: ExportAuthorization.RefusedException) {
            fail(ExportAuthorization.message(this, e.decision.reason))
        }
    }

    /** H2-1: [items] are authorized (stored file, outgoing name); names are numbered if equal. */
    private fun shareUris(items: List<ExportAuthorization.Item>, type: String) {
        // R09 F3: copy on IO in the activity scope; the chooser is posted back on main later.
        ShareUtils.launchShare(this) {
            val uris = ShareUtils.namedUris(this@ToolResultActivity, items)
            if (uris.isEmpty()) {
                fail(getString(R.string.tools_result_nothing))
                return@launchShare
            }
            // fixshare: every Uri must be in ClipData too — the Android 10+ grant model follows it,
            // so a ClipData with only the first file shared one file from a batch.
            val intent = ShareUtils.multiShareIntent(this@ToolResultActivity, uris, type, toolName)
            ShareUtils.startChooser(this@ToolResultActivity, intent, R.string.tools_result_share)
        }
    }

    private fun save() {
        if (isCompressResult && !alreadyCompact && completeCompressionOutputBytes() == null) {
            renderMissingCompression()
            return
        }
        retrySave = { save() }
        val name = suggestedName() ?: return fail(getString(R.string.tools_result_nothing))
        saveAs.launch(name)
    }

    /**
     * T05-RESULT-SLICE: "Also save in Documents" — the one-tap copy into Documents/ScanWhirl,
     * with the export transaction's rules (see [DownloadSaver]) and the same confirmation the
     * export result screen uses: Saved / Already saved / "a new copy, the earlier file was kept",
     * and an Undo that removes only the copy this save created.
     */
    private fun alsoSave() {
        if (!authorizeRoute(ExportAuthorization.Route.SAVE_COPY)) return
        if (phoneSaveBusy) return
        retrySave = { alsoSave() }
        // H2-4: before Android 10 this copy lands in the public Documents folder through a plain
        // file, which needs the runtime storage grant. Ask with a plain reason instead of letting
        // the write fail on EACCES and showing its raw system text.
        if (DownloadSaver.needsLegacyStoragePermission(this)) {
            pendingSave = { alsoSave() }
            fail(getString(R.string.f7save_perm_why_documents))
            storagePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            return
        }
        val source = sourceForSave() ?: return fail(getString(R.string.tools_result_nothing))
        if (!source.isFile || source.length() == 0L) {
            return fail(getString(R.string.tools_result_nothing))
        }
        val name = suggestedName() ?: source.name
        val type = saveMimeFor(name)
        // A single document result is that document's own PDF, so the copy is recorded against
        // it like any other export of it (delete-with-document then knows the copy).
        val docId = docIds.singleOrNull()
        phoneSaveBusy = true
        phonePrimary?.isEnabled = false
        clearFail()
        lifecycleScope.launch {
            try {
                val saved = withContext(Dispatchers.IO) {
                    val checked = verifiedSaveSource(source)
                    DownloadSaver.saveFile(this@ToolResultActivity, checked, name, type).also { copy ->
                        if (docId != null) {
                            try {
                                repo.addExport(docId, copy)
                            } catch (_: Exception) {
                                // A failure to record the copy must not turn a finished save into a failure.
                            }
                        }
                    }
                }
                // B2-H1: only a copy this save actually created may ever be undone here. An
                // identical file that was already in Documents stays out of reach, as always.
                if (saved.created) {
                    savedCopy = saved
                    documentsExistingName = null
                    com.scanwhirl.app.ui.kit.SwMotion.success(this@ToolResultActivity)
                } else {
                    documentsExistingName = saved.name
                }
                refreshLocationLines()
                persistReceipt()
                // Lead addition: the button itself becomes the durable receipt, not just a toast.
                markDocumentsSaved()
                SavedSnackbar.showExport(
                    this@ToolResultActivity, rootView, saved, R.string.result_saved_documents, docId
                ) { result ->
                    // W3: if the bar's Undo removed the copy, the screen's receipt must stop
                    // claiming it is there.
                    if (result == DownloadSaver.UndoResult.REMOVED) {
                        savedCopy = null
                        documentsExistingName = null
                        markDocumentsNotSaved()
                        refreshLocationLines()
                        persistReceipt()
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ExportAuthorization.RefusedException) {
                // R2: name the Documents refusal separately from the Library copy already shown.
                fail(getString(R.string.tools_result_save_failed, e.message ?: ""))
            } catch (e: Exception) {
                fail(getString(R.string.tools_result_save_failed, e.message ?: ""))
            } finally {
                phoneSaveBusy = false
                if (savedCopy == null && documentsExistingName == null && chosenLocationName == null)
                    phonePrimary?.isEnabled = true
            }
        }
    }

    /** Lead addition: a successful Documents save is a durable button state, not a passing toast. */
    private fun markDocumentsSaved() {
        setChipState(alsoSaveButton, getString(R.string.rs_saved_documents), enabled = false)
        saveAnotherCopy?.isVisible = true
        renderMoreLocation()
    }

    private fun markDocumentsNotSaved() {
        setChipState(alsoSaveButton, getString(R.string.tl14_save_to_documents), enabled = true)
        saveAnotherCopy?.isVisible = false
        renderMoreLocation()
    }

    /** The kit chip cell owns the tap; the label alone cannot disable it. */
    private fun setChipState(label: TextView?, text: String, enabled: Boolean) {
        label ?: return
        label.text = text
        val cell = label.parent as? View ?: return
        cell.contentDescription = text
        cell.isEnabled = enabled
        cell.isClickable = enabled
        cell.alpha = if (enabled) 1f else 0.4f
    }

    /** The type the Documents copy is indexed with: a document's PDF, a ZIP, or the result's own. */
    private fun saveMimeFor(name: String): String =
        if (name.endsWith(".zip", ignoreCase = true)) "application/zip" else pickerMime()

    /**
     * H2-2: the type the system Save-as picker is asked for must match the bytes it will receive.
     * Several results are one ZIP; a single document result is its PDF; a single exported file
     * keeps its own type. Before this, a multi-document result asked for application/pdf and the
     * picker saved ZIP bytes as "Split.zip.pdf".
     */
    private fun pickerMime(): String = when {
        docIds.size > 1 || files.size > 1 -> "application/zip"
        docIds.size == 1 -> "application/pdf"
        else -> mime
    }

    private fun suggestedName(): String? = when {
        docIds.size == 1 -> (docIds.firstOrNull()?.let { repo.getDocument(it)?.name } ?: toolName) + ".pdf"
        docIds.size > 1 -> "$toolName.zip"
        files.size == 1 -> files.first().name
        files.isNotEmpty() -> "$toolName.zip"
        else -> null
    }

    private fun sourceForSave(): File? {
        val doc = docIds.firstOrNull()
        if (doc != null) {
            val documents = docIds.mapNotNull { runCatching { repo.getDocument(it) }.getOrNull() }
            if (documents.size == 1) return documents.first().pdfFile
            return try {
                zipOf(ExportAuthorization.documentItems(documents, ExportAuthorization.Route.ZIP_EXPORT))
            } catch (e: ExportAuthorization.RefusedException) {
                fail(ExportAuthorization.message(this, e.decision.reason))
                null
            }
        }
        if (files.size == 1) return files.first()
        return try {
            zipOf(ExportAuthorization.fileItems(files, ExportAuthorization.Route.ZIP_EXPORT))
        } catch (e: ExportAuthorization.RefusedException) {
            fail(ExportAuthorization.message(this, e.decision.reason))
            null
        }
    }

    /** H2-1: entries carry the documents' own names (numbered when equal), not the stored scan.pdf. */
    private fun zipOf(entries: List<ExportAuthorization.Item>): File? {
        if (entries.none { it.file.isFile }) return null
        val out = File(cacheDir, "documents/save/${System.currentTimeMillis()}.zip").apply {
            parentFile?.mkdirs()
        }
        return try {
            ZipExporter.exportItems(entries, out)
            out.takeIf { it.length() > 0 }
        } catch (e: Exception) {
            out.delete()
            fail(getString(R.string.tools_result_save_failed, e.message ?: ""))
            null
        }
    }

    private fun saveTo(uri: Uri) {
        if (!authorizeRoute(ExportAuthorization.Route.SAVE_COPY)) return
        val source = sourceForSave() ?: return fail(getString(R.string.tools_result_nothing))
        val suggested = suggestedName() ?: source.name
        clearFail()
        lifecycleScope.launch {
            try {
                val verified = withContext(Dispatchers.IO) {
                    // H2-2: the picker has already created the document. If anything below fails,
                    // that empty or half-written file must be removed again (see the catch).
                    contentResolver.openOutputStream(uri)?.use { out ->
                        source.inputStream().use { it.copyTo(out) }
                        out.flush()
                    } ?: throw IOException("No access to the destination")
                    // W3: the location is named only after the written bytes were read back and
                    // match the produced file, not just because the picker returned a URI.
                    writtenBytesMatch(uri, source)
                }
                if (!verified) throw IOException("The copy could not be verified")
                // H2-2: the provider may have adjusted the extension or numbered the name, and the
                // person may have typed another name in the picker. The receipt names the file
                // that really exists, never the suggestion we asked for.
                val created = withContext(Dispatchers.IO) { createdName(uri, suggested) }
                chosenLocationName = created
                phonePrimary?.isEnabled = false
                com.scanwhirl.app.ui.kit.SwMotion.success(this@ToolResultActivity)
                refreshLocationLines()
                renderMoreLocation()
                persistReceipt()
                Toast.makeText(
                    this@ToolResultActivity,
                    getString(R.string.tools_result_saved, created),
                    Toast.LENGTH_LONG
                ).show()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // H2-2: no half-written document is left in the folder the person chose. The
                // failure is said in the app's own words, never as a raw system message.
                val removed = withContext(Dispatchers.IO) { removeCreatedDocument(uri) }
                fail(
                    when {
                        e is SecurityException -> getString(R.string.f7save_perm_denied_documents)
                        !removed -> getString(
                            R.string.tools_result_save_failed,
                            getString(R.string.f7save_picker_write_failed_left)
                        )
                        else -> getString(
                            R.string.tools_result_save_failed,
                            getString(R.string.f7save_picker_write_failed)
                        )
                    }
                )
            }
        }
    }

    /** H2-2: the name the created file really has; the suggestion is only the fallback. */
    private fun createdName(uri: Uri, fallback: String): String = try {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst() && cursor.columnCount > 0 && !cursor.isNull(0)) {
                    cursor.getString(0)
                } else {
                    null
                }
            }
            ?.takeIf { it.isNotBlank() }
            ?: fallback
    } catch (_: Exception) {
        fallback
    }

    /**
     * H2-2: removes the document the picker created for a copy that then failed, so no empty or
     * partial file stays in the folder the person chose. A Documents provider is asked through
     * [DocumentsContract]; any other provider through the resolver's own delete.
     */
    private fun removeCreatedDocument(uri: Uri): Boolean {
        val removedByProvider = try {
            DocumentsContract.deleteDocument(contentResolver, uri)
        } catch (_: Exception) {
            false
        }
        if (removedByProvider) return true
        return try {
            contentResolver.delete(uri, null, null) > 0
        } catch (_: Exception) {
            false
        }
    }

    /** W3: exact read-back comparison of the file just written through the system picker. */
    private fun writtenBytesMatch(uri: Uri, source: File): Boolean {
        val readBack = contentResolver.openInputStream(uri) ?: return false
        return readBack.use { input ->
            source.inputStream().use { expected ->
                val a = ByteArray(64 * 1024)
                val b = ByteArray(64 * 1024)
                var same = true
                while (true) {
                    val n = expected.read(a)
                    val m = input.read(b)
                    if (n != m) {
                        same = false
                        break
                    }
                    if (n < 0) break
                    for (i in 0 until n) {
                        if (a[i] != b[i]) {
                            same = false
                            break
                        }
                    }
                    if (!same) break
                }
                same
            }
        }
    }
    private fun showInLibrary() {
        val docId = if (compressionUnavailable) receiptSourceId else docIds.firstOrNull()
        startActivity(
            ShellActivity.intent(this, docId).addFlags(
                Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
        )
        finish()
    }

    private fun adjust() {
        val target = resultSpec.adjustIntent ?: return
        startActivity(Intent(target).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        finish()
    }

    private fun undo() {
        if (undone || undoChecking) return
        undoChecking = true
        val undoButton: View? = findViewById(R.id.toolResultUndo)
        undoButton?.isEnabled = false
        lifecycleScope.launch {
            try {
                val initialDocs = docIds.toList()
                val initialFiles = files.toList()
                // No Activity-level hash/check-then-purge gap: the repository verifies and
                // removes under one writer transaction, using producer-provided SHA bytes.
                val removal = withContext(Dispatchers.IO) {
                    repo.removeResultOutputsIfUnchanged(
                        initialDocs, initialFiles, outputIdentity, receiptSourceId
                    )
                }
                when (removal.state) {
                    ScanRepository.ResultDeleteState.REFUSED -> {
                        fail(getString(R.string.ux130_l3_copy_changed))
                        return@launch
                    }
                    ScanRepository.ResultDeleteState.PARTIAL -> {
                        // Keep only the real survivors, never claim that all were undone.
                        docIds = removal.remainingDocIds.toMutableList()
                        files = removal.remainingFiles.map(::File).toMutableList()
                        persistReceipt()
                        fail(getString(R.string.w3_undo_not_removed))
                        return@launch
                    }
                    ScanRepository.ResultDeleteState.REMOVED -> Unit
                }
                docIds.clear()
                files.clear()
                locationLines.clear()

                // External Documents copies have their own fingerprint/created-only guard.
                // A failed or altered copy is KEPT and must never be reported as removed.
                val copy = savedCopy
                val copyUndo = copy?.let { saved ->
                    withContext(Dispatchers.IO) {
                        try {
                            DownloadSaver.undoSave(this@ToolResultActivity, saved)
                        } catch (_: Exception) {
                            DownloadSaver.UndoResult.FAILED
                        }
                    }
                }
                if (copy != null && copyUndo != DownloadSaver.UndoResult.REMOVED) {
                    persistReceipt()
                    fail(
                        when (copyUndo) {
                            DownloadSaver.UndoResult.KEPT_CHANGED ->
                                getString(R.string.export_undo_kept_changed, copy.name)
                            else -> getString(R.string.export_undo_failed, copy.name)
                        }
                    )
                    return@launch
                }
                savedCopy = null
                documentsExistingName = null
                undone = true
                persistReceipt()
                Toast.makeText(
                    this@ToolResultActivity,
                    when {
                        isCompressResult && copy != null -> getString(R.string.compress_undo_removed_with_copy)
                        isCompressResult -> getString(R.string.compress_undo_removed)
                        else -> getString(R.string.tools_result_undone)
                    },
                    Toast.LENGTH_SHORT
                ).show()
                finish()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                fail(getString(R.string.w3_undo_not_removed))
            } finally {
                undoChecking = false
                if (!undone) undoButton?.isEnabled = true
            }
        }
    }

    /**
     * W3: a result that was already undone must not offer its actions again after recreation —
     * the files it names may be gone, and a repeated Undo would make an unverifiable claim.
     */
    private fun showAlreadyUndone() {
        listOf(
            R.id.toolResultOpen, R.id.toolResultShare, R.id.toolResultAlsoSave,
            R.id.toolResultMore, R.id.toolResultMorePanel, R.id.toolResultUndo,
            R.id.toolResultSave, R.id.toolResultLibrary, R.id.toolResultRename
        ).forEach { id -> findViewById<View>(id)?.visibility = View.GONE }
        if (::bottomBar.isInitialized) bottomBar.isVisible = false
        summary.text = getString(R.string.w3_result_undone_note)
    }

    // ---- ID card: Keep / Discard (F1/W3) ----------------------------------

    private fun handleBack() {
        if (idCardFlow) confirmDiscardIdCard() else showInLibrary()
    }

    /** Back on a saved ID card asks before anything is deleted. */
    private fun confirmDiscardIdCard() {
        if (undone) {
            finish()
            return
        }
        SwSheet.builder(this)
            .setTitle(R.string.fixflow_id_discard_title)
            .setMessage(R.string.fixflow_id_discard_msg)
            .setPrimary(R.string.fixflow_id_delete_copy) { discardIdCard() }
            .setSecondary(R.string.fixflow_keep)
            .build()
            .show()
    }

    /** Deletes exactly the card this run created (and its preview); nothing else is touched. */
    private fun discardIdCard() {
        if (undone || undoChecking) return
        undoChecking = true
        lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    repo.removeResultOutputsIfUnchanged(
                        docIds.toList(), files.toList(), outputIdentity, receiptSourceId
                    )
                }
                when (result.state) {
                    ScanRepository.ResultDeleteState.REMOVED -> {
                        undone = true
                        docIds.clear()
                        files.clear()
                        persistReceipt()
                        if (!isFinishing && !isDestroyed) finish()
                    }
                    ScanRepository.ResultDeleteState.REFUSED ->
                        fail(getString(R.string.ux130_l3_copy_changed))
                    ScanRepository.ResultDeleteState.PARTIAL ->
                        fail(getString(R.string.w3_undo_not_removed))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                fail(getString(R.string.w3_undo_not_removed))
            } finally {
                undoChecking = false
            }
        }
    }

    private fun fail(message: String) {
        errorView.text = message
        errorView.isVisible = true
        rootView.findViewWithTag<View>("result-retry")?.isVisible = retrySave != null
    }

    /** H2-4: a granted permission clears the reason line it was asked with. */
    private fun clearFail() {
        errorView.text = ""
        errorView.isVisible = false
        rootView.findViewWithTag<View>("result-retry")?.isVisible = false
    }

    private fun defaultMime(): String = when {
        docIds.isNotEmpty() -> "application/pdf"
        files.any { it.name.endsWith(".zip") } -> "application/zip"
        files.any { it.name.endsWith(".png") } -> "image/png"
        files.any { it.name.endsWith(".pdf", ignoreCase = true) } -> "application/pdf"
        files.any { it.name.endsWith(".docx") } ->
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        files.any { it.name.endsWith(".pptx") } ->
            "application/vnd.openxmlformats-officedocument.presentationml.presentation"
        files.any { it.name.endsWith(".xlsx") } ->
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        else -> "image/jpeg"
    }

    override fun onDestroy() {
        // SEC2 N3: after a handoff this screen owns the FORM1 output cache.
        // A real exit ends the flow; rotation keeps the file restorable.
        if (isFinishing && !isChangingConfigurations) {
            val form1Cache = File(cacheDir, "form1_out").canonicalFile
            files.forEach { file ->
                runCatching {
                    if (file.canonicalFile.parentFile == form1Cache) file.delete()
                }
            }
        }
        super.onDestroy()
    }

    companion object {
        /** Word cap of the More-panel note summary; the rest is in the Details sheet. */
        internal const val MORE_NOTE_WORDS = 10

        private const val EXTRA_TOOL_ID = "tool_id"
        private const val EXTRA_DOC_IDS = "doc_ids"
        private const val EXTRA_FILES = "files"
        private const val EXTRA_MIME = "mime"
        private const val EXTRA_NOTE = "note"

        /** T05: Compress's wanted size in bytes (absent or 0 = no target). */
        private const val EXTRA_TARGET = "target_bytes"

        /** B2-M2: the source size for Compress's "Before … → After …" line (absent or 0 = none). */
        private const val EXTRA_BEFORE = "before_bytes"

        /** UI-B3 (#9): the compressed source is a library document and was left in place. */
        private const val EXTRA_SOURCE_KEPT = "source_kept"

        /** V2T T1: reopen the durable last-result receipt after process death. */
        private const val EXTRA_USE_LAST_RECEIPT = "v2t_use_last_receipt"

        /** CP1: the result did not reach the typed size, or the copy grew. The header says so. */
        private const val EXTRA_COMPRESS_MISSED = "compress_missed"
        private const val EXTRA_COMPRESS_GREW = "compress_grew"

        /** L3-02 P1: output identity captured at result creation, checked before removal. */
        private const val EXTRA_OUTPUT_IDENTITY = "l3_output_identity"
        private const val CHEAP_IDENTITY_PREFIX = "C:"

        /** L3-02 P2: the library source used to derive the "original kept" receipt. */
        private const val EXTRA_RECEIPT_SOURCE_ID = "l3_receipt_source_id"

        // Lane C: optional, measured before/after proof for the compare surface.
        private const val EXTRA_COMPARE_OUTCOME = "cc_outcome"
        private const val EXTRA_COMPARE_BEFORE_CAPTION = "cc_before_caption"
        private const val EXTRA_COMPARE_AFTER_CAPTION = "cc_after_caption"
        private const val EXTRA_COMPARE_BEFORE_IMAGE = "cc_before_image"
        private const val EXTRA_COMPARE_AFTER_IMAGE = "cc_after_image"
        private const val EXTRA_COMPARE_BEFORE_DETAIL = "cc_before_detail"
        private const val EXTRA_COMPARE_AFTER_DETAIL = "cc_after_detail"
        private const val EXTRA_COMPARE_PAGE = "cc_page_label"
        private const val EXTRA_COMPARE_SHOW_TOGGLE = "cc_show_toggle"

        /** Lane RS: persisted outcome class and whether a stronger preset still exists. */
        private const val EXTRA_OUTCOME_CLASS = "rs_outcome_class"
        private const val EXTRA_FORM_MIN_KB = "rs_form_min_kb"
        private const val EXTRA_NO_STRONGER_PRESET = "rs_no_stronger_preset"

        /** W3: recreation-safe receipt/undo state (never a storage policy, only this run's own copy). */
        private const val KEY_UNDONE = "w3_undone"
        private const val KEY_COPY_URI = "w3_copy_uri"
        private const val KEY_COPY_NAME = "w3_copy_name"
        private const val KEY_COPY_REQUESTED = "w3_copy_requested"
        private const val KEY_COPY_OUTCOME = "w3_copy_outcome"
        private const val KEY_COPY_FINGERPRINT = "w3_copy_fingerprint"
        private const val KEY_CHOSEN_NAME = "w3_chosen_name"
        private const val KEY_EXISTING_NAME = "w3_existing_name"

        /** F1: view tags for the ID card's two actions (no new ids needed). */
        const val TAG_KEEP = "fixflow:id_card_keep"
        const val TAG_DISCARD = "fixflow:id_card_discard"

        /** fixidcrop: the card page's dark preview backdrop (ink fill, 1dp #33FFFFFF line). */
        private const val ID_PREVIEW_LINE = 0x33FFFFFF
        private const val ID_PREVIEW_PADDING_DP = 10f
        /** Compact proof height before the user expands it (design direction #6). */
        private const val PREVIEW_COMPACT_DP = 200f

        fun intent(
            context: Context,
            spec: ResultSpec
        ): Intent = Intent(context, ToolResultActivity::class.java).putExtras(spec.toBundle())

        fun intent(
            context: Context,
            toolId: String,
            docIds: List<String> = emptyList(),
            files: List<File> = emptyList(),
            mime: String? = null,
            note: String? = null,
            /** T05: what Compress was asked to reach, so a miss can be said out loud. */
            targetBytes: Long? = null,
            /** B2-M2: the size before Compress ran, for the "Before … → After …" line. */
            beforeBytes: Long? = null,
            /** UI-B3: the source was a library document and stays there untouched. */
            sourceKept: Boolean = false,
            /** CP1: the typed target was missed, so the header must not claim "Compressed". */
            compressTargetMissed: Boolean = false,
            /** CP1: after > before, so the result must admit the copy is larger. */
            compressGrew: Boolean = false,
            /** L3-02 P2: library source, used only to derive the receipt from actual state. */
            receiptSourceId: String? = null,
            /** L3-02 P1: identity captured by the producer OFF the main thread. */
            outputIdentity: String? = null,
            /** Lane C: explicit before/after proof; absent = derive for compress/page tools. */
            compareOutcome: String? = null,
            compareBeforeCaption: String? = null,
            compareAfterCaption: String? = null,
            compareBeforeImage: String? = null,
            compareAfterImage: String? = null,
            compareBeforeDetail: List<String>? = null,
            compareAfterDetail: List<String>? = null,
            comparePageLabel: String? = null,
            compareShowToggle: Boolean = true,
            /** Lane RS: SMALLER / NOT_SMALLER / TARGET_MISSED / BELOW_MIN, persisted for a truthful reopen. */
            outcomeClass: String? = null,
            /** Lane RS: hide "Try Strong" when the strongest preset was already used. */
            noStrongerPreset: Boolean = false,
            /** W5b: the producer's own setup intent, kept alive for Adjust on the result. */
            adjustIntent: Intent? = null,
            /** D4: the form's minimum KB when the encoded output could not reach it. */
            formMinKb: Int? = null
        ): Intent = Intent(context, ToolResultActivity::class.java)
            .putExtra(EXTRA_TOOL_ID, toolId)
            .putStringArrayListExtra(EXTRA_DOC_IDS, ArrayList(docIds))
            .putStringArrayListExtra(EXTRA_FILES, ArrayList(files.map { it.path }))
            .putExtra(EXTRA_MIME, mime)
            .putExtra(EXTRA_NOTE, note)
            .apply {
                // W5b r6: the Adjust hook J1's producer must keep (J1's setup intent).
                if (adjustIntent != null) putExtra("result_adjust", Intent(adjustIntent))
                if (targetBytes != null && targetBytes > 0L) putExtra(EXTRA_TARGET, targetBytes)
                if (beforeBytes != null && beforeBytes > 0L) putExtra(EXTRA_BEFORE, beforeBytes)
                if (sourceKept) putExtra(EXTRA_SOURCE_KEPT, true)
                if (compressTargetMissed) putExtra(EXTRA_COMPRESS_MISSED, true)
                if (compressGrew) putExtra(EXTRA_COMPRESS_GREW, true)
                if (receiptSourceId != null) putExtra(EXTRA_RECEIPT_SOURCE_ID, receiptSourceId)
                // Lane C: measured before/after proof, only when a producer supplies it.
                if (compareOutcome != null) putExtra(EXTRA_COMPARE_OUTCOME, compareOutcome)
                if (compareBeforeCaption != null) putExtra(EXTRA_COMPARE_BEFORE_CAPTION, compareBeforeCaption)
                if (compareAfterCaption != null) putExtra(EXTRA_COMPARE_AFTER_CAPTION, compareAfterCaption)
                if (compareBeforeImage != null) putExtra(EXTRA_COMPARE_BEFORE_IMAGE, compareBeforeImage)
                if (compareAfterImage != null) putExtra(EXTRA_COMPARE_AFTER_IMAGE, compareAfterImage)
                if (compareBeforeDetail != null) putExtra(EXTRA_COMPARE_BEFORE_DETAIL, compareBeforeDetail.toTypedArray())
                if (compareAfterDetail != null) putExtra(EXTRA_COMPARE_AFTER_DETAIL, compareAfterDetail.toTypedArray())
                if (comparePageLabel != null) putExtra(EXTRA_COMPARE_PAGE, comparePageLabel)
                if (!compareShowToggle) putExtra(EXTRA_COMPARE_SHOW_TOGGLE, false)
                if (outcomeClass != null) putExtra(EXTRA_OUTCOME_CLASS, outcomeClass)
                if (formMinKb != null && formMinKb > 0) putExtra(EXTRA_FORM_MIN_KB, formMinKb)
                if (noStrongerPreset) putExtra(EXTRA_NO_STRONGER_PRESET, true)
                // No hashing here: intent() runs on Main. Producers capture the
                // full identity in their own IO work; any caller that did not gets
                // a cheap stat-only identity (id + createdAt + size + mtime), so
                // the identity is always recorded BEFORE the user can reach Undo.
                val identity = outputIdentity ?: cheapIdentity(context, docIds, files)
                if (identity != null) putExtra(EXTRA_OUTPUT_IDENTITY, identity)
            }

        /** V2T T1: reopen the last durable result after process death. */
        fun intentLastResult(context: Context): Intent =
            Intent(context, ToolResultActivity::class.java)
                .putExtra(EXTRA_USE_LAST_RECEIPT, true)

        /**
         * Cheap identity: ordinary file stats only, no content hashing. Safe to
         * call on Main. Used for callers that did not supply a producer identity.
         */
        fun cheapIdentity(context: Context, docIds: List<String>, files: List<File>): String? {
            return try {
                if (files.isNotEmpty()) {
                    val parts = files.sortedBy { it.path }.map { f ->
                        "${f.path}|${f.length()}|${f.lastModified()}"
                    }
                    "C:F:" + parts.joinToString(";")
                } else if (docIds.isNotEmpty()) {
                    val repo = ScanWhirlApp.from(context).repository
                    val parts = docIds.sorted().map { id ->
                        val doc = repo.getDocument(id) ?: return null
                        val pdf = doc.pdfFile
                        val size = if (pdf.isFile) pdf.length() else -1L
                        val modified = if (pdf.isFile) pdf.lastModified() else -1L
                        "$id|${doc.createdAt}|$size|$modified"
                    }
                    "C:D:" + parts.joinToString(";")
                } else {
                    null
                }
            } catch (_: Exception) {
                null
            }
        }

        /** Test seam: observes the thread that performs identity hashing. */
        @Volatile
        internal var identityThreadProbe: ((Thread) -> Unit)? = null

        /**
         * L3-02 P1: hash the exact outputs. BLOCKING — callers must already be on
         * Dispatchers.IO. A later document that merely reuses an id has different
         * bytes and can never satisfy the same identity, so Undo cannot delete it.
         */
        fun captureOutputIdentityBlocking(
            context: Context,
            docIds: List<String>,
            files: List<File>,
            /** False only for a verification re-check, so a tap can never renew producer authority. */
            recordLedger: Boolean = true
        ): String? {
            identityThreadProbe?.invoke(Thread.currentThread())
            return try {
                if (files.isNotEmpty()) {
                    val parts = mutableListOf<String>()
                    var allRegular = true
                    for (file in files.sortedBy { it.path }) {
                        if (!file.exists()) return null
                        // A result may name a directory (a failed export folder);
                        // keep those removable so the honest "not every copy was
                        // removed" path still works on base behavior.
                        parts += if (file.isFile) {
                            "${file.path}|${file.length()}|${Sha256.of(file)}"
                        } else {
                            allRegular = false
                            "${file.path}|dir|${file.lastModified()}"
                        }
                    }
                    val identity = "F:" + parts.joinToString(";")
                    // Producer-only issuance: on IO, immediately after the bytes were written.
                    // A failed write is deliberately non-fatal; deletion then fails closed
                    // because matches() also requires a live ledger entry for this identity.
                    if (recordLedger && allRegular) {
                        com.scanwhirl.app.store.resultauthority.ResultOutputAuthority
                            .recordFileProducer(context, identity)
                    }
                    identity
                } else if (docIds.isNotEmpty()) {
                    // D2 records every output byte in the document directory, not just scan.pdf.
                    // Producer calls run on IO. Old D:/C: receipts cannot authorize deletion.
                    com.scanwhirl.app.store.resultauthority.ResultOutputAuthority.captureDocs(
                        ScanWhirlApp.from(context).repository, docIds, create = true
                    )
                } else {
                    null
                }
            } catch (_: Exception) {
                null
            }
        }
    }
}
