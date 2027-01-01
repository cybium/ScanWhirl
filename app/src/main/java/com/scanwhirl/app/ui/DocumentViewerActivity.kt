package com.scanwhirl.app.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.SpannableString
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Toast
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.IntentSenderRequest
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.google.android.material.snackbar.Snackbar
import com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions
import com.google.mlkit.vision.documentscanner.GmsDocumentScanning
import com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult
import com.scanwhirl.app.R
import com.scanwhirl.app.ScanWhirlApp
import com.scanwhirl.app.databinding.ActivityDocumentViewerBinding
import com.scanwhirl.app.model.ContentKind
import com.scanwhirl.app.model.ScanDocument
import com.scanwhirl.app.store.DerivedData
import com.scanwhirl.app.store.DraftStore
import com.scanwhirl.app.store.ExportAuthorization
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.tools.CompressFlow
import com.scanwhirl.app.tools.FlowUtil
import com.scanwhirl.app.tools.HomeHost
import com.scanwhirl.app.tools.OcrFlow
import com.scanwhirl.app.tools.ScanLauncher
import com.scanwhirl.app.ui.kit.SwDock
import com.scanwhirl.app.ui.kit.SwHeader
import com.scanwhirl.app.ui.kit.SwSheet
import com.scanwhirl.app.ui.kit.SwStyle
import com.scanwhirl.app.ui.kit.SwType
import com.scanwhirl.app.ui.kit.SwMotion
import com.scanwhirl.app.ui.tools.ToolResultActivity
import com.scanwhirl.app.ui.stamp.StampEditorActivity
import com.scanwhirl.app.ui.pagegrid.PageThumbLoader
import com.scanwhirl.app.ui.tools.PhotoCropFlowActivity
import com.scanwhirl.app.util.DownloadSaver
import com.scanwhirl.app.util.Durable
import com.scanwhirl.app.util.ImageTools
import com.scanwhirl.app.util.PdfProtection
import com.scanwhirl.app.util.Prefs
import com.scanwhirl.app.util.SavedSnackbar
import com.scanwhirl.app.util.ShareUtils
import com.scanwhirl.app.util.StatusLine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.RandomAccessFile
import java.util.Locale
import java.util.UUID

class DocumentViewerActivity : BaseActivity(), HomeHost {

    private lateinit var binding: ActivityDocumentViewerBinding
    private val repo by lazy { (application as ScanWhirlApp).repository }

    // test26 T5.2 (§4.5): the shared tool flows, hosted here (HomeHost).
    private val ocrFlow: OcrFlow by lazy { OcrFlow(activity = this, repo = repo, host = this) }
    private val compressFlow: CompressFlow by lazy {
        CompressFlow(
            activity = this, repo = repo, host = this,
            // Unreachable from startWith(): this screen already shows the scan.
            pickPdf = {},
            docs = { listOfNotNull(document) }
        )
    }
    private var document: ScanDocument? = null
    private var docId: String? = null

    /** Display affordance only. All PDF access still belongs to the saved document and reader. */
    private data class ReviewPdf(val id: String, val revision: Long)
    private sealed interface ReviewPdfProbe {
        data class Ready(val document: ScanDocument) : ReviewPdfProbe
        data object Stale : ReviewPdfProbe
        data object WaitingForIndex : ReviewPdfProbe
        data object Unavailable : ReviewPdfProbe
    }
    private data class ReviewPdfLoad(val state: ScanRepository.DraftState, val pdf: ReviewPdfProbe?)
    private var reviewIndexWait: Job? = null
    private var reviewIndexGraceExpired = false
    private var reviewLoadGeneration = 0L
    private var reviewHandoffId: String? = null
    private var readyReviewPdf: ReviewPdf? = null
    private var reviewHandoffEpoch = 0L
    private var openingReviewPdf = false
    private var reviewPdfLaunched = false

    /** The draft's page list (a replacement file where an edit wrote one, else the base page). */
    private var pages: List<java.io.File> = emptyList()

    /** v2 UI: 07_reader_dock — bytes of the document as stored, for the meta line. */
    private var docBytes = 0L

    /** The open page draft, or null. The first page edit creates it; opening writes nothing. */
    private var draft: DraftStore.Draft? = null
    private val draftStore by lazy { DraftStore(filesDir) }
    private var organize = false
    /** Result Adjust re-enters this workspace on the source doc with the kept arrangement. */
    private var adjustEntry = false
    private var discardPublishedOnLoad = false
    private var editBusy = false
    private var resultShown = false
    private var dragDockWasVisible = true
    /** A page to select when Organize is opened from a reader long-press. */
    private var pendingOrganizePage: String? = null
    private var organizeName: String? = null

    /** 1.4.0: the kit chrome. The header carries the round back and the labelled Undo; the
     *  dock carries the workspace or the selection actions. */
    private var header: SwHeader? = null
    private var dock: SwDock? = null
    private var selDock: SwDock? = null

    /** Pages shown in the grid (document pages minus any pending Undo deletes). */
    private var visiblePages: List<java.io.File> = emptyList()

    /** Checked page paths; page actions in the toolbar menu act on these. */
    private val selected = linkedSetOf<String>()

    /**
     * Paths whose Undo snackbar is showing. They are hidden from the grid and
     * only deleted once the snackbar times out, is replaced, or this screen
     * closes (leaving = permanent).
     */
    private val pendingDeletes = linkedSetOf<String>()
    private var pendingDeleteDeadline = 0L
    private var pendingDeleteBar: Snackbar? = null
    private val deleteUndoHandler = Handler(Looper.getMainLooper())
    private val expirePageDelete = Runnable { commitPendingDelete() }

    /** Pages whose delete has been triggered but not landed yet (no flash-back). */
    private val committingDeletes = mutableSetOf<String>()

    /** True once onCreate has finished its async first load. */
    private var firstLoad = false

    /** F5/W2: this viewer is the first look at a just-imported document. */
    private var freshImport = false

    /** F5/W2: the import question was already shown. A failed discard allows a retry. */
    private var freshImportAsked = false
    private var importDiscardInProgress = false
    /** UX-007: the live question sheet. Its visibility is the honest "is it on screen" state. */
    private var importQuestionSheet: SwSheet? = null

    /**
     * T44: the user has acted on this import (saved a copy to Documents, shared it, or changed the
     * document). It is theirs now: Back never offers to delete it, in line with the library rule
     * that a document the user worked with is never silently thrown away.
     */
    private var importKept = false
    private val checkedPageLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        // Opening or cancelling a private review must not retain a fresh import.
        if (it.resultCode == RESULT_OK) noteImportUsed()
    }

    /** Not lifecycle-bound: a pending delete must land even during onDestroy. */
    private val deleteScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    private var pendingDownload: (() -> Unit)? = null
    private var pendingSaveKind: String? = null
    private var pendingSaveTarget: String? = null
    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            // B2: clear before invoking so a replayed result cannot save twice.
            val action = pendingDownload
            pendingDownload = null
            pendingSaveKind = null
            pendingSaveTarget = null
            if (granted) action?.invoke()
            else Toast.makeText(this, R.string.storage_perm_needed, Toast.LENGTH_LONG).show()
        }

    // Insert pages (Free, Organize): camera pages, photos or another library document.
    private val insertScanner =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
            if (result.resultCode != RESULT_OK || result.data == null) return@registerForActivityResult
            val uris = GmsDocumentScanningResult.fromActivityResultIntent(result.data)
                ?.pages.orEmpty().mapNotNull { it.imageUri }
            onInsertScanUris(uris)
        }

    /**
     * B2 F2: the camera insert owns its temp copies from the moment they exist on disk. A failed
     * copy or a position sheet the person never confirms must delete them immediately, not wait
     * for the cold-start PrivacySweep. Also a test seam: GMS need not be running to drive it.
     */
    internal fun onInsertScanUris(uris: List<android.net.Uri>) {
        if (uris.isEmpty()) {
            toast(R.string.insert_none, Toast.LENGTH_SHORT)
            return
        }
        val dir = File(cacheDir, "insert_${UUID.randomUUID().toString().take(8)}").apply { mkdirs() }
        lifecycleScope.launch {
            var failure: Throwable? = null
            val files = withContext(Dispatchers.IO) {
                runCatching { copyInsertUris(uris, dir) }
                    .onFailure { failure = it }
                    .getOrNull()
            }
            if (files.isNullOrEmpty()) {
                // Empty/failed result: nothing handed off, so no plaintext copy may survive.
                dir.deleteRecursively()
                toast(getString(R.string.s1_insert_photo_failed, insertReason(failure)), Toast.LENGTH_LONG)
            } else {
                askInsertPosition(
                    files,
                    onReady = { ready, position -> insertFiles(ready, position) },
                    onAbandon = { deleteBatch(dir) }
                )
            }
        }
    }

    private val insertPhotos =
        registerForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
            if (uris.isEmpty()) return@registerForActivityResult
            // R1: the batch folder is owned from the moment it exists on disk, not after the
            // copy returns; a failed or abandoned copy must not leave the picked photos behind.
            val batch = InsertPhotoBatch(
                File(cacheDir, "insert_${UUID.randomUUID().toString().take(8)}").apply { mkdirs() }
            )
            pendingPhotoBatch = batch
            lifecycleScope.launch {
                var failure: Throwable? = null
                val files = try {
                    withContext(Dispatchers.IO) {
                        try {
                            copyInsertUris(uris, batch.dir)
                        } catch (e: Exception) {
                            failure = e
                            null
                        } catch (e: OutOfMemoryError) {
                            failure = e
                            null
                        } finally {
                            // The screen may have gone away (Back/rotation/finish) while this
                            // blocking copy was still running: the worker itself guarantees the
                            // folder is gone once it has finished writing.
                            if (batch.abandoned) batch.dir.deleteRecursively()
                        }
                    }
                } catch (e: CancellationException) {
                    // Cancelled with the screen; the worker's finally did the cleanup.
                    throw e
                }
                if (files.isNullOrEmpty()) {
                    batch.dir.deleteRecursively()
                    if (pendingPhotoBatch === batch) pendingPhotoBatch = null
                    if (!batch.abandoned) {
                        toast(getString(R.string.s1_insert_photo_failed, insertReason(failure)), Toast.LENGTH_LONG)
                    }
                    return@launch
                }
                if (batch.abandoned || pendingPhotoBatch !== batch) {
                    // The screen went away before the copy finished: keep nothing.
                    batch.dir.deleteRecursively()
                    return@launch
                }
                // A8: a picked gallery photo is not a scan. The position is asked here (as
                // for camera/PDF inserts) but the pages are cropped and confirmed per photo
                // first; only then does the draft change.
                askInsertPosition(files, ::startPhotoCrop, photoBatch = true, onAbandon = {
                    deleteBatch(batch.dir)
                    if (pendingPhotoBatch === batch) pendingPhotoBatch = null
                })
            }
        }

    /**
     * R1: one picked-photo batch. [handedOff] means the corner crop flow owns it (the viewer
     * must never delete it then); [abandoned] means the screen went away while the copies were
     * still being written, so the copy worker deletes the folder when it finishes.
     */
    private class InsertPhotoBatch(val dir: File) {
        @Volatile var handedOff = false
        @Volatile var abandoned = false
    }

    /** Position chosen for the photo batch currently on the corner crop screen. */
    private var pendingPhotoPosition: Int? = null

    /** How many photos that batch has; every one must come back confirmed. */
    private var pendingPhotoCount: Int? = null

    /** The picked-photo batch of the flow, from the copy until the draft has it. */
    private var pendingPhotoBatch: InsertPhotoBatch? = null

    /** Tests: hold the picked-photo copy so a finish/rotation can race it. Null in production. */
    @Volatile
    internal var photoCopyGateForTest: ((Int) -> Unit)? = null

    /** Back from the corner screen returns RESULT_CANCELED: the batch inserts nothing (A8). */
    private val insertPhotoCrop =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val batch = pendingPhotoBatch
            val position = pendingPhotoPosition
            val count = pendingPhotoCount
            pendingPhotoBatch = null
            pendingPhotoPosition = null
            pendingPhotoCount = null
            val cropped = if (result.resultCode == RESULT_OK) {
                result.data?.getStringArrayListExtra(PhotoCropFlowActivity.EXTRA_CROPPED)
                    .orEmpty().map(::File).filter { it.isFile }
            } else {
                emptyList()
            }
            // D1: a batch is inserted only when every picked photo came back confirmed, in one
            // piece; a short result (an abandoned or failed crop) inserts nothing.
            if (position == null || count == null || cropped.size != count) {
                batch?.dir?.deleteRecursively()
                return@registerForActivityResult
            }
            insertFiles(cropped, position, revealPhotoBatch = true)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityDocumentViewerBinding.inflate(layoutInflater)
        binding.btnSavePdf.isEnabled = false
        setContentView(binding.root)
        binding.root.background = SwStyle.workspace(this)
        binding.root.applySystemBarsPadding()

        // 1.4.0 chrome: the shared kit header (round back + a labelled Undo while a draft
        // history exists). The document's own name is the H1 below, with its pencil.
        val head = SwHeader.build(
            this,
            title = "",
            onBack = { handleEditorBack() },
            actions = listOf(
                SwHeader.Action(R.drawable.ic_sym_undo, getString(R.string.undo)) {
                    undoOrganize()
                }
            )
        )
        binding.headerHost.addView(
            head,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        header = head
        head.setActionEnabled(0, false)
        head.findViewById<View>(R.id.swHeaderAction)?.apply {
            // The labelled Undo is the one action whose enabled state mirrors the draft
            // history; keep the established screen tag so state can be observed and restored.
            tag = "j5-undo"
            visibility = View.GONE
        }
        binding.docName.typeface = SwType.extraBold(this)

        docId = intent.getStringExtra(EXTRA_DOC_ID)
        bindReviewHandoffEntry(intent)
        binding.museViewSavedPdf.setOnClickListener { openSavedReviewPdf() }
        organize = intent.getBooleanExtra(EXTRA_ORGANIZE, false)
        pendingOrganizePage = intent.getStringExtra(EXTRA_ORGANIZE_PAGE)
        // A fresh Organize entry on a source whose arrangement was already published discards
        // the kept draft; Result Adjust (EXTRA_ADJUST) keeps it as the exact inputs.
        adjustEntry = intent.getBooleanExtra(EXTRA_ADJUST, false)
        // A published arrangement is only re-applied by Result Adjust. Any other entry
        // (normal viewer, Organize from the hub, a deep link) shows the saved source state.
        discardPublishedOnLoad = savedInstanceState == null && !adjustEntry
        organizeName = savedInstanceState?.getString("j5-name")
        // B2: a storage-permission answer may be re-delivered here after a rotation. The token
        // carries only the action kind and document id, never the document's bytes or text.
        PendingSaveAction.restore(savedInstanceState, ACTION_SAVE_PDF)?.let { (kind, target) ->
            if (target == docId) {
                pendingSaveKind = kind
                pendingSaveTarget = target
                pendingDownload = {
                    val bound = repo.getDocument(target)
                    if (bound == null || !bound.pdfFile.exists() || bound.pdfFile.length() == 0L) {
                        Toast.makeText(this, R.string.pdf_missing, Toast.LENGTH_LONG).show()
                    } else {
                        savePdfCopy(bound)
                    }
                }
            }
        }
        freshImport = intent.getBooleanExtra(EXTRA_FRESH_IMPORT, false)
        // T44: a rotation must not resurrect the delete question after Keep/Discard, nor undo the
        // fact that the user already acted on this import.
        freshImportAsked = savedInstanceState?.getBoolean(KEY_IMPORT_ASKED) ?: false
        importKept = savedInstanceState?.getBoolean(KEY_IMPORT_KEPT) ?: false
        pendingDeletes.addAll(savedInstanceState?.getStringArrayList(KEY_PENDING_DELETES).orEmpty())
        pendingDeleteDeadline = savedInstanceState?.getLong(KEY_DELETE_DEADLINE) ?: 0L
        // DV: ticked pages and the selection mode that owns them are screen state, not edits.
        // A rotation must not silently untick the pages the person is working on.
        savedInstanceState?.getStringArrayList(KEY_SELECTED_PAGES)?.let { selected.addAll(it) }
        selectMode = selected.isNotEmpty()
        // A8: a viewer recreated while the corner crop screen was on top still knows where the
        // confirmed photos go when they come back. A batch whose position was never chosen dies
        // with the old screen (the question is gone), so its picked copies are not kept.
        val restoredPosition = savedInstanceState
            ?.takeIf { it.containsKey(KEY_PHOTO_INSERT_AT) }
            ?.getInt(KEY_PHOTO_INSERT_AT)
        val restoredCount = savedInstanceState
            ?.takeIf { it.containsKey(KEY_PHOTO_COUNT) }
            ?.getInt(KEY_PHOTO_COUNT)
        pendingPhotoPosition = restoredPosition
        pendingPhotoCount = restoredCount
        pendingPhotoBatch = savedInstanceState?.getString(KEY_PHOTO_DIR)?.let { path ->
            // Restored means the corner crop flow owns it: this screen must not delete it.
            InsertPhotoBatch(File(path)).apply { handedOff = true }
        }
        if (restoredPosition == null || restoredCount == null) {
            pendingPhotoBatch?.dir?.deleteRecursively()
            pendingPhotoBatch = null
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = handleEditorBack()
        })

        binding.pageList.onTap = { index ->
            if (selectMode || organize) {
                toggleSelected(index)
            } else {
                docId?.let { id ->
                    startActivity(PageViewerActivity.intent(this, id, index))
                }
            }
        }
        binding.pageList.onCheckToggle = { index -> toggleSelected(index) }
        binding.pageList.onLongPress = { index -> enterSelection(index) }
        // A press inside a different selection moves only that page; say so instead of
        // silently replacing the selection.
        binding.pageList.onSelectionKept = {
            Toast.makeText(this, R.string.j5_single_move_hint, Toast.LENGTH_SHORT).show()
        }
        // UX-L4-01: a visible, TalkBack-reachable entry into the same selection mode.
        // The long-press shortcut stays; this control is the discoverable alternative.
        findViewById<View>(R.id.ux130_l4_select_pages).setOnClickListener { enterSelectionMode() }
        binding.pageList.checkedAt = { i ->
            selected.contains(visiblePages.getOrNull(i)?.path)
        }
        binding.pageList.onDropped = { from, to -> reorderPages(from, to) }
        // S3 (device/acceptance): the 108 % preview is never clipped and never covers Save
        // copy — the dock is hidden for the duration of the lift and restored on drop/cancel.
        binding.pageList.onDragActive = { active ->
            if (active) {
                dragDockWasVisible = binding.draftBar.isShown
                if (organize) binding.draftBar.visibility = View.INVISIBLE
            } else if (dragDockWasVisible && organize) {
                binding.draftBar.visibility = View.VISIBLE
            }
        }
        if (organize) {
            binding.pageList.onOrderDropped = { order, moved -> commitOrganizedOrder(order, moved) }
        }
        binding.pageList.onMoveSelected = { promptGroupMove() }
        binding.pageList.onRotate = { index ->
            selectOnly(index)
            rotateSelected(true)
        }
        binding.pageList.onDelete = { index ->
            selectOnly(index)
            deleteSelectedPages()
        }
        binding.pageList.identityFor = { file ->
            draft?.entries?.getOrNull(pages.indexOf(file))?.pageId ?: file.name
        }
        binding.pageList.provenanceFor = { file, position ->
            val entry = draft?.entries?.getOrNull(pages.indexOf(file))
            val original = document?.pageFiles?.indexOfFirst { it.name == entry?.source } ?: -1
            if (entry != null && entry.pageId in draft!!.moved && original >= 0 && original != position)
                original + 1 else null
        }

        // V3: the dock is one compact row — Edit & crop, OCR, Share and Actions — each bound to
        // the document this screen shows. Compress, Sign and Save-copy now live in the Actions
        // sheet; their ids and guarded handlers stay in a GONE layout container so the existing
        // behaviour tests still drive exactly the same flows by id.
        //  - Edit / crop, OCR and Share keep their pre-V3 handlers and ids;
        //  - Actions opens the one named Actions sheet (rename/move/copy/protect/Trash/export);
        //  - a locked or Vault document keeps OCR (and the hidden Compress/Sign) disabled with
        //    the sheet's own reason (applyActionAvailability): no handler is reachable.
        binding.btnShare.setOnClickListener {
            document?.let { doc ->
                traceAction("share", doc)
                ProtectionDialogs.guardExport(this, repo, doc, onResolved = { lifecycleScope.launch { reloadDocument() } }) {
                    // W1: the id decides, not the screen's transient handle; a draft asks first and
                    // "Use saved version" hands over the saved document's own bytes.
                    // A/066: Share binds the same fresh revision/authority Save copy uses.
                    val shareRun: (ScanDocument) -> Unit = { bound ->
                        lifecycleScope.launch {
                            val fresh = withContext(Dispatchers.IO) {
                                runCatching { repo.getDocument(bound.id) }.getOrNull()
                            } ?: bound
                            ShareUtils.share(this@DocumentViewerActivity, fresh)
                        }
                    }
                    DocumentActionDispatcher.dispatch(
                        activity = this,
                        repo = repo,
                        docId = doc.id,
                        action = DocumentActionDispatcher.Action.SHARE,
                        onUsed = { _ -> noteImportUsed() },
                        onFinishEditing = { finishEditingThen(shareRun) },
                        run = shareRun
                    )
                }
            }
        }
        binding.btnEdit.setOnClickListener {
            document?.let { doc -> traceAction("edit", doc) }
            docId?.let { id -> startActivity(PageViewerActivity.intent(this, id, 0)) }
        }
        binding.btnText.setOnClickListener { runTextFlow() }
        binding.btnCompress.setOnClickListener { compressFromPanel() }
        binding.btnSign.setOnClickListener { signFromPanel() }
        binding.btnSavePdf.setOnClickListener { savePdfToDocuments() }
        // The named Actions sheet, bound to this document by id. The sheet owns every
        // secondary action (rename/move/duplicate/protect, Trash) and reloads this screen on
        // a change, or closes it when the document leaves.
        binding.btnMore.setOnClickListener {
            val id = docId ?: return@setOnClickListener
            document?.let { doc -> traceAction("more", doc) }
            DocumentActionsSheet.show(
                this,
                id,
                onChange = { lifecycleScope.launch { reloadDocument() } },
                onGone = { if (!isFinishing) finish() },
                // W1: a sheet action the user started on a fresh import counts as acting on it,
                // and "Finish editing first" must not stack a second document screen here.
                onUsed = { noteImportUsed() },
                // The More sheet's output is chosen after this answer, so finishing here means
                // offering the save choices; the chosen action can then be tapped again.
                onFinishEditing = { finishEditingThen { _ -> Unit } },
                // V3: "Save copy to Documents" is now a sheet row; it runs the same guarded
                // save-to-Documents handler the old dock button ran. OCR and Share stay in the
                // dock, so the viewer's sheet does not repeat them.
                onExport = { savePdfToDocuments() },
                includeDockActions = false,
                onCheckedPageCopy = {
                    val shown = document
                    when {
                        shown == null || shown.id != id || shown.isLocked || shown.isVaulted ->
                            Toast.makeText(this, R.string.pc_unavailable, Toast.LENGTH_LONG).show()
                        draft != null || pendingDeletes.isNotEmpty() || committingDeletes.isNotEmpty() ->
                            Toast.makeText(this, R.string.pc_finish_edits, Toast.LENGTH_LONG).show()
                        else -> checkedPageLauncher.launch(PictureCapActivity.intent(this, id, shown.revision))
                    }
                }
            )
        }
        buildWorkspaceDock()
        buildSelectionDock()
        applyActionPanel()
        // 1.4.0: the name + pencil is ONE 48dp tap row into the rename sheet; the folder chip
        // opens the existing Move-to-folder sheet. The legacy category pill is retired.
        binding.docNameRow.setOnClickListener { openRenameSheet() }
        binding.docRenamePencil.setOnClickListener { openRenameSheet() }
        binding.docFolderChip.setOnClickListener { showMoveToFolder() }
        binding.docCategoryTouch.setOnClickListener(null)
        binding.docCategoryTouch.isClickable = false
        binding.docCategoryTouch.isFocusable = false
        // Selection mode: long-press or Select pages enters it; the header counts and selects
        // all; the flat selection dock acts on the ticked pages.
        binding.btnSelClose.setOnClickListener { exitSelectMode() }
        binding.btnSelAll.setOnClickListener { selectAllPages() }
        binding.btnSelRotate.setOnClickListener { rotateSelected(clockwise = true) }
        binding.btnSelDelete.setOnClickListener { confirmDeleteSelected() }
        binding.btnSelExtract.setOnClickListener { extractSelected() }
        binding.btnSelShare.setOnClickListener { shareSelectedPages() }
        binding.btnSelMore.setOnClickListener { showSelectionMore() }
        binding.btnEmptyAddPages.setOnClickListener { startInsertPages() }
        styleSelectionHeader()
        // PM-2.2c: the draft bar appears after the first edit; every action is explicit.
        styleDraftBar()
        binding.btnDraftDiscard.setOnClickListener { discardFlow() }
        binding.btnDraftReplace.setOnClickListener { replaceFlow() }
        binding.btnDraftSave.setOnClickListener { saveDraftFlow() }
        binding.pageList.checkboxesVisible = selectMode
        if (organize) buildOrganizeWorkspace()

        // First load (off the main thread). Opening a document writes no draft (G14).
        lifecycleScope.launch {
            if (discardPublishedOnLoad) {
                val id = docId
                if (id != null) discardPublishedForLiveDocument(id)
                discardPublishedOnLoad = false
            }
            if (!reloadDocument()) return@launch
            firstLoad = true
            showPendingDeleteUndo()
            if (savedInstanceState == null && intent.getBooleanExtra(EXTRA_INSERT_PAGES, false)) {
                startInsertPages()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingIntent(intent)
    }

    /**
     * Result Adjust re-enters this exact workspace on the SOURCE document. The arrangement the
     * user just saved is kept as a valid, marked draft, so the organizer reloads it (exact
     * inputs) and Save can publish another copy. A different document id resets the workspace
     * instead of showing stale pages.
     */
    internal fun handleIncomingIntent(intent: Intent) {
        setIntent(intent)
        bindReviewHandoffEntry(intent)
        val incoming = intent.getStringExtra(EXTRA_DOC_ID)
        val adjust = intent.getBooleanExtra(EXTRA_ADJUST, false)
        if (incoming != null && incoming != docId) {
            docId = incoming
            resetWorkspace()
            if (!adjust) lifecycleScope.launch {
                discardPublishedForLiveDocument(incoming)
                reloadWorkspace()
            } else reloadWorkspace()
            return
        }
        resultShown = false
        when {
            adjust -> {
                adjustEntry = true
                reloadWorkspace()
            }
            else -> lifecycleScope.launch {
                // Any non-Adjust entry drops a published arrangement.
                docId?.let { discardPublishedForLiveDocument(it) }
                reloadWorkspace()
            }
        }
    }

    private suspend fun discardPublishedForLiveDocument(id: String) = withContext(Dispatchers.IO) {
        repo.withImportDiscardLock<Unit> {
            // Non-Adjust entry may clear a saved arrangement, but not if its base is hidden,
            // in Trash or unreadable. Share the repository's move/restore lock for the check.
            if (repo.getDocument(id) != null) draftStore.discardPublished(id)
        }
    }

    private fun resetWorkspace() {
        binding.pageList.cancelDrag()
        selected.clear()
        selectMode = false
        editBusy = false
        pendingDeletes.clear()
        pendingDeleteDeadline = 0L
        clearPageDeleteBar()
        organizeName = null
    }

    private fun reloadWorkspace() {
        lifecycleScope.launch {
            if (reloadDocument()) {
                resultShown = false
                updateSelectionUi()
                updateDraftBar()
            }
        }
    }

    /**
     * #13 (audit): a sheet over a protected/Vault document must never be capturable before
     * it shows. The activity window is already secured on load; this is the explicit check.
     */
    private fun secureBeforePrivateSheet() {
        val protected = document?.let { it.isLocked || it.isVaulted } == true
        com.scanwhirl.app.util.SecureView.applyForDocument(this, window, protected)
    }

    private fun buildWorkspaceDock() {
        val bar = SwDock.build(this, listOf(
            SwDock.Item(
                R.drawable.ic_sym_edit,
                getString(R.string.doc_action_edit_crop),
                primary = true
            ) { binding.btnEdit.performClick() },
            SwDock.Item(R.drawable.ic_sym_ocr, getString(R.string.vw14_read_text)) {
                binding.btnText.performClick()
            },
            SwDock.Item(R.drawable.ic_sym_share, getString(R.string.share_pdf)) {
                binding.btnShare.performClick()
            },
            SwDock.Item(R.drawable.ic_sym_more_horiz, getString(R.string.more)) {
                binding.btnMore.performClick()
            }
        ))
        binding.bottomDock.addView(
            bar,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        dock = bar
    }

    /**
     * One flat kit dock for the selection state: Rotate, Delete (danger), Extract, Share, More.
     * Organize replaces Share/More with a pinned Save copy primary and keeps the real drag as
     * the reorder path, exactly as the spec's organize dock names it.
     */
    private fun buildSelectionDock() {
        val items = if (organize) {
            listOf(
                SwDock.Item(R.drawable.ic_sw_rotate, getString(R.string.action_rotate)) {
                    binding.btnSelRotate.performClick()
                },
                SwDock.Item(
                    R.drawable.ic_sym_content_cut, getString(R.string.extract)
                ) { binding.btnSelExtract.performClick() },
                SwDock.Item(
                    R.drawable.ic_sw_delete, getString(R.string.delete), danger = true
                ) { binding.btnSelDelete.performClick() }
            )
        } else {
            listOf(
                SwDock.Item(R.drawable.ic_sw_rotate, getString(R.string.action_rotate)) {
                    binding.btnSelRotate.performClick()
                },
                SwDock.Item(
                    R.drawable.ic_sw_delete, getString(R.string.delete), danger = true
                ) { binding.btnSelDelete.performClick() },
                SwDock.Item(
                    R.drawable.ic_sym_content_cut, getString(R.string.extract)
                ) { binding.btnSelExtract.performClick() },
                SwDock.Item(R.drawable.ic_sym_share, getString(R.string.share_pdf)) {
                    binding.btnSelShare.performClick()
                },
                SwDock.Item(R.drawable.ic_sym_more_horiz, getString(R.string.more)) {
                    binding.btnSelMore.performClick()
                }
            )
        }
        val bar = SwDock.build(this, items)
        binding.selectionActionBar.addView(
            bar,
            0,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        selDock = bar
    }

    /** One 16dp-rail, 60dp selection header: round close, "N selected" 22sp/800, Select all. */
    private fun styleSelectionHeader() {
        binding.selectionTopBar.setPadding(dp(SwStyle.RAIL_DP), 0, dp(SwStyle.RAIL_DP), 0)
        binding.selectionTopBar.minimumHeight = dp(SwStyle.HEADER_HEIGHT_DP)
        val narrowLargeText = resources.configuration.screenWidthDp <= 320 &&
            resources.configuration.fontScale > 1f
        val countSize = if (narrowLargeText) SwType.BODY_SP else SwType.TITLE_SP
        binding.selCount.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, countSize)
        binding.selCount.typeface = SwType.extraBold(this)
        binding.selCount.setTextColor(SwStyle.color(this, R.color.tok_text))
        binding.btnSelAll.typeface = SwType.bold(this)
        binding.btnSelAll.setTextColor(SwStyle.color(this, R.color.tok_accent))
        binding.btnSelClose.background = SwStyle.rounded(
            this, SwStyle.color(this, R.color.tok_surface), 999f,
            stroke = SwStyle.color(this, R.color.tok_hairline_functional)
        )
        binding.btnSelClose.setPadding(dp(8f), dp(8f), dp(8f), dp(8f))
        binding.btnSelClose.imageTintList =
            android.content.res.ColorStateList.valueOf(SwStyle.color(this, R.color.tok_text))
    }

    private fun buildOrganizeWorkspace() {
        binding.docName.textSize = SwType.TITLE_SP
        binding.docName.typeface = SwType.extraBold(this)
        header?.contentDescription = getString(R.string.j5_title)
        val hint = SwStyle.text(this, SwType.BODY_SP,
            SwStyle.color(this, R.color.tok_text_2)).apply {
            setText(R.string.vw14_reorder_hint)
            tag = "j5-hold-hint"
        }
        binding.docHeader.addView(hint)
        binding.btnDraftDiscard.isVisible = false
        binding.btnDraftReplace.isVisible = false
        binding.draftHeader.isVisible = false
        // kit2 C1: the one Save copy action is the shared primary bar. The legacy TextView
        // gives up its id so the tests and state code resolve the kit's primary button.
        val oldSave = binding.btnDraftSave
        oldSave.id = View.NO_ID
        (oldSave.parent as? View)?.isVisible = false
        val saveBar = com.scanwhirl.app.ui.kit.SwPrimaryBar(this).apply {
            setPrimary(getString(R.string.draft_bar_save), R.drawable.ic_sym_download) {
                saveDraftFlow()
            }
            primaryButton.id = R.id.btnDraftSave
        }
        // The shared Save bar supplies its own padding and full-height target.
        // The retired draft-card frame was charging another 24dp to the page viewport.
        binding.draftBar.setPadding(0, 0, 0, 0)
        binding.draftBar.setBackgroundColor(android.graphics.Color.TRANSPARENT)
        saveBar.setBackgroundColor(android.graphics.Color.TRANSPARENT)
        saveBar.setTopSeparatorVisible(false)
        binding.draftBar.addView(saveBar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        binding.btnSelAll.isVisible = true
        // The real order control: a drag handle on every tile (SwDragReorder), never the
        // retired Earlier/Later buttons.
        binding.pageList.handleReorder = true
        syncOrganizeGridBottomInset()
    }

    /**
     * The action rail and Save footer are vertical siblings, not overlays. The
     * weighted pagesHost ends above them. Charging their heights a second time
     * consumed the available content space on the small24 selection screen.
     */
    private fun syncOrganizeGridBottomInset() {
        if (!organize) return
        val grid = binding.pageList
        val bottom = dp(16f)
        if (grid.paddingBottom != bottom) {
            grid.setPadding(grid.paddingLeft, grid.paddingTop, grid.paddingRight, bottom)
        }
    }

    private fun selectOnly(index: Int) {
        val path = visiblePages.getOrNull(index)?.path ?: return
        selected.clear()
        selected.add(path)
        selectMode = true
        updateSelectionUi()
        binding.pageList.refresh()
    }

    private fun updateUndoAvailability() {
        if (!::binding.isInitialized) return
        val available = draft?.history?.isNotEmpty() == true
        // The labelled Undo lives in the standard header and only while draft history exists.
        val showUndo = available
        header?.setActionEnabled(0, available && !editBusy)
        header?.findViewById<View>(R.id.swHeaderAction)?.isVisible = showUndo
        binding.pageList.dragEnabled = !editBusy && document?.let(::protectedReason) == null
        if (organize) {
            findViewById<View>(R.id.btnDraftSave)?.let { save ->
                save.isEnabled = (draft?.changes ?: 0) > 0 && !editBusy && !resultShown
                save.alpha = if (save.isEnabled) 1f else 0.45f
            }
        }
    }

    /** Rename from the H1 row: the one shared sheet, with the File name field and .pdf suffix. */
    private fun openRenameSheet() {
        val id = docId ?: return
        DocumentActionsSheet.showRename(this, id) {
            lifecycleScope.launch { reloadDocument() }
        }
    }

    /** The folder chip: the existing Move to folder sheet (folders only, no new category). */
    private fun showMoveToFolder() {
        val doc = document ?: return
        val folders = runCatching { repo.listFolders() }.getOrDefault(emptyList())
        val labels = listOf(getString(R.string.folder_all_documents)) + folders
        val checked = if (doc.folder == null) 0
        else folders.indexOfFirst { it.equals(doc.folder, ignoreCase = true) } + 1
        SwSheet.builder(this)
            .setTitle(R.string.folder_move_title)
            .setOptions(labels, checked.coerceAtLeast(0)) { which, _ ->
                val target = if (which == 0) null else folders.getOrNull(which - 1)
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) { repo.setFolder(listOf(doc.id), target) }
                    reloadDocument()
                }
            }
            .setSecondary(R.string.sheet_cancel)
            .build()
            .show()
    }

    private fun restoreSelection(identities: Set<String>) {
        val doc = document ?: return
        selected.clear()
        draft?.entries?.filter { it.pageId in identities }?.forEach {
            selected.add(draftStore.fileFor(doc, it).path)
        }
        selectMode = selected.isNotEmpty()
        updateSelectionUi()
        binding.pageList.refresh()
    }

    private fun commitOrganizedOrder(
        order: List<File>, moved: List<File>, message: CharSequence? = null
    ) {
        if (editBusy || order == visiblePages) return
        val doc = docId?.let(repo::getDocument) ?: return
        val before = visiblePages.toList()
        val selection = selected.toSet()
        editBusy = true
        resultShown = false
        updateSelectionUi()
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    draftStore.organizeOrder(doc, before, order, moved, selection)
                }
                noteImportUsed()
                reloadDocument()
                showEditUndo(message ?: movedMessage(moved.size))
                moved.firstOrNull()?.let { file ->
                    val position = order.indexOf(file)
                    binding.pageList.scrollToPage(position)
                    binding.pageList.post {
                        binding.pageList.findViewHolderForAdapterPosition(position)?.itemView?.let {
                            it.requestFocus()
                            it.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
                        }
                    }
                    binding.pageList.announceForAccessibility(
                        getString(R.string.a11y_moved_to, position + 1, order.size))
                }
            } catch (e: Exception) {
                showDraftError(e)
                reloadDocument()
            } finally {
                editBusy = false
                updateSelectionUi()
                updateDraftBar()
            }
        }
    }

    internal fun undoOrganize() {
        if (editBusy) return
        val doc = docId?.let(repo::getDocument) ?: return
        editBusy = true
        updateSelectionUi()
        lifecycleScope.launch {
            try {
                val restored = withContext(Dispatchers.IO) { draftStore.undoOrganize(doc) }
                reloadDocument()
                restoreSelection(restored?.selection.orEmpty())
            } catch (e: Exception) {
                showDraftError(e)
            } finally {
                editBusy = false
                updateSelectionUi()
                updateDraftBar()
            }
        }
    }

    private fun showEditUndo(message: CharSequence) {
        val manager = getSystemService(android.view.accessibility.AccessibilityManager::class.java)
        val duration = if (Build.VERSION.SDK_INT >= 29) manager.getRecommendedTimeoutMillis(
            6_000, android.view.accessibility.AccessibilityManager.FLAG_CONTENT_TEXT or
                android.view.accessibility.AccessibilityManager.FLAG_CONTENT_CONTROLS) else 6_000
        Snackbar.make(binding.root, message, duration)
            .setAnchorView(if (binding.draftBar.isShown) binding.draftBar else binding.selectionActionBar)
            .setAction(R.string.undo) { undoOrganize() }.show()
    }

    private fun showEditUndo(message: Int) = showEditUndo(getString(message))

    /** One page reads as "Page moved", several as "Pages moved" (S3 acceptance). */
    private fun movedMessage(count: Int): String = getString(
        if (count == 1) R.string.j5_moved_one else R.string.j5_moved)

    /** Destination by document position, not visual row; preview keeps selected order. */
    private fun promptGroupMove() {
        if (selected.isEmpty() || editBusy) return
        secureBeforePrivateSheet()
        val moving = visiblePages.filter { it.path in selected }
        val before = visiblePages.toList()
        val sheet = SwSheet.builder(this)
            .setTitle(R.string.j5_move_selected)
            .setInput(initial = "1", hint = getString(R.string.draft_move_to_hint),
                inputType = android.text.InputType.TYPE_CLASS_NUMBER)
            .setPrimary(R.string.j5_move)
            .setSecondary(R.string.draft_keep_editing)
            .build()
        val input = sheet.inputView!!
        (input.parent as ViewGroup).removeView(input)
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val choices = android.widget.RadioGroup(this)
        val beforeChoice = android.widget.RadioButton(this).apply {
            id = View.generateViewId()
            setText(R.string.j5_before)
            minHeight = dp(SwStyle.TOUCH_MIN_DP)
        }
        val afterChoice = android.widget.RadioButton(this).apply {
            id = View.generateViewId()
            setText(R.string.j5_after)
            minHeight = dp(SwStyle.TOUCH_MIN_DP)
        }
        choices.addView(beforeChoice)
        choices.addView(afterChoice)
        choices.check(beforeChoice.id)
        val preview = SwStyle.text(this, SwType.BODY_SP,
            SwStyle.color(this, R.color.text_hologram_mid)).apply { tag = "j5-move-preview" }
        column.addView(choices)
        column.addView(input)
        column.addView(preview)
        sheet.setContent(column)
        fun proposed(): List<File>? {
            val number = input.text.toString().toIntOrNull() ?: return null
            val target = before.getOrNull(number - 1) ?: return null
            if (target in moving) return null
            val rest = before.filterNot { it in moving }.toMutableList()
            val at = rest.indexOf(target) + if (afterChoice.isChecked) 1 else 0
            rest.addAll(at, moving)
            return rest
        }
        fun updatePreview() {
            val order = proposed()
            preview.text = if (order == null) getString(R.string.j5_choose_other_page)
                else getString(R.string.j5_order_preview,
                    order.joinToString(", ") { (before.indexOf(it) + 1).toString() })
            sheet.primaryButton.isEnabled = order != null
        }
        input.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = updatePreview()
            override fun afterTextChanged(s: android.text.Editable?) = Unit
        })
        choices.setOnCheckedChangeListener { _, _ -> updatePreview() }
        sheet.keepOpenOnPrimary()
        sheet.primaryButton.setOnClickListener {
            proposed()?.let { order ->
                sheet.dismiss()
                commitOrganizedOrder(order, moving)
            }
        }
        sheet.show()
        updatePreview()
    }

    private fun changeSummary(): String {
        val doc = document ?: return ""
        val d = draft ?: return ""
        val original = doc.pageFiles.map { it.name }
        val moved = d.entries.withIndex().count { (index, entry) ->
            // Explicitly moved pages only; an inserted page (source == null) is not "moved".
            entry.source != null && entry.pageId in d.moved &&
                original.indexOf(entry.source) >= 0 && original.indexOf(entry.source) != index
        }
        val edited = d.entries.count { it.source != null && it.replacement != null }
        val deleted = original.count { base -> d.entries.none { it.source == base } }
        val parts = mutableListOf(resources.getQuantityString(
            R.plurals.j5_summary_pages, pages.size, pages.size))
        if (moved > 0) parts += resources.getQuantityString(
            R.plurals.j5_summary_moved, moved, moved)
        if (edited > 0) parts += resources.getQuantityString(
            R.plurals.j5_summary_edited, edited, edited)
        if (deleted > 0) parts += resources.getQuantityString(
            R.plurals.j5_summary_deleted, deleted, deleted)
        return parts.joinToString(" · ")
    }

    private fun showOrganizeResult(copy: ScanDocument, summary: String) {
        resultShown = true
        updateDraftBar()
        // Clean base (no W5b ResultSpec): the shared result screen's own contract. Adjust is a
        // W5b-result feature and is exercised on the W5b merge, not on this base.
        startActivity(ToolResultActivity.intent(
            this, "organize_pages", docIds = listOf(copy.id), mime = "application/pdf",
            note = summary, sourceKept = true
        ))
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_IMPORT_ASKED, freshImportAsked)
        outState.putBoolean(KEY_IMPORT_KEPT, importKept)
        outState.putStringArrayList(KEY_PENDING_DELETES, ArrayList(pendingDeletes))
        outState.putLong(KEY_DELETE_DEADLINE, pendingDeleteDeadline)
        outState.putStringArrayList(KEY_SELECTED_PAGES, ArrayList(selected))
        outState.putString("j5-name", organizeName)
        pendingPhotoPosition?.let { outState.putInt(KEY_PHOTO_INSERT_AT, it) }
        pendingPhotoCount?.let { outState.putInt(KEY_PHOTO_COUNT, it) }
        // R1: only a batch the crop flow already owns is worth restoring; a copy in flight is
        // cancelled by the recreation and cleaned up by its worker.
        pendingPhotoBatch?.takeIf { it.handedOff }?.dir
            ?.let { outState.putString(KEY_PHOTO_DIR, it.path) }
        // B2: persist the pending save as a token; its lambda belongs to the old screen.
        PendingSaveAction.save(outState, pendingSaveKind, pendingSaveTarget)
    }

    override fun onDestroy() {
        // Detach the OLD bar before dismissing it. Its delayed callbacks must not commit a
        // delete whose state now belongs to the recreated activity.
        clearPageDeleteBar()
        // Leaving the screen makes any pending delete permanent (rule: Undo
        // only lives as long as this screen).
        if (!isChangingConfigurations) {
            commitPendingDelete()
        }
        // R1: a picked batch is never left behind. A copy still in flight marks the batch
        // abandoned (its worker deletes the folder when it has finished writing); a batch the
        // corner crop flow owns is not this screen's to delete.
        pendingPhotoBatch?.let { batch ->
            if (!batch.handedOff) {
                batch.abandoned = true
                batch.dir.deleteRecursively()
            }
        }
        pendingPhotoBatch = null
        pendingPhotoPosition = null
        pendingPhotoCount = null
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        if (reviewPdfLaunched) {
            reviewPdfLaunched = false
            openingReviewPdf = false
        }
        updateSavedReviewPdfAction()
        document?.let { doc ->
            binding.docName.text = doc.name
            applySignLabel()
            applyActionAvailability(doc)
        }
        // Returning from the full-screen page view: a draft edit may have been committed.
        if (document != null && firstLoad) {
            showPendingDeleteUndo()
            lifecycleScope.launch { reloadDocument() }
        }
    }

    private fun bindReviewHandoffEntry(entry: Intent) {
        val id = entry.getStringExtra(EXTRA_DOC_ID)
        reviewHandoffId = entry.getStringExtra(EXTRA_SAVED_REVIEW_ID)?.takeIf { it == id }
        reviewHandoffEpoch++
        reviewIndexWait?.cancel()
        reviewIndexWait = null
        reviewIndexGraceExpired = false
        readyReviewPdf = null
        openingReviewPdf = false
        reviewPdfLaunched = false
        updateSavedReviewPdfAction()
    }

    /** A fresh Review return is not an import, an Organize result, or a draft preview. */
    private fun reviewHandoffActive(id: String): Boolean =
        reviewHandoffId == id && docId == id && !freshImport && !organize && !adjustEntry &&
            !resultShown && !selectMode && !editBusy && !importDiscardInProgress &&
            draft == null && pendingDeletes.isEmpty() && committingDeletes.isEmpty() &&
            pendingDownload == null

    private fun updateSavedReviewPdfAction() {
        val proof = readyReviewPdf
        val ready = proof != null && reviewHandoffActive(proof.id) && displayedRevisionIs(proof)
        binding.museViewSavedPdf.isVisible = ready
        binding.museViewSavedPdf.isEnabled = ready && !openingReviewPdf
    }

    /**
     * Cheap, fail-closed display guard. No renderer, byte digest, draft write, export or fallback
     * to page images. Inspect only this owned published raster PDF on the caller's I/O worker.
     */
    private fun probeSavedReviewPdf(actual: ScanRepository.DraftState, id: String): ReviewPdfProbe {
        val doc = actual.document ?: return ReviewPdfProbe.Unavailable
        if (doc.id != id || doc.contentKind != ContentKind.RASTER || doc.isLocked || doc.isVaulted ||
            actual.draft != null || actual.damage != null) return ReviewPdfProbe.Unavailable
        return try {
            val file = doc.authoritativePdf
            if (!file.isFile || RandomAccessFile(file, "r").use { it.length() } <= 0L ||
                repo.protectionState(id) != PdfProtection.State.NONE
            ) return ReviewPdfProbe.Unavailable
            when (ExportAuthorization.quickRefusal(doc, doc.revision, ExportAuthorization.Route.PREVIEW)?.reason) {
                null -> ReviewPdfProbe.Ready(doc)
                ExportAuthorization.Refusal.STALE_REVISION -> ReviewPdfProbe.Stale
                else -> ReviewPdfProbe.Unavailable
            }
        } catch (_: Exception) {
            ReviewPdfProbe.Unavailable
        }
    }

    private suspend fun loadSavedReview(id: String, allowWhileIndexing: Boolean): ReviewPdfLoad {
        val indexer = ScanWhirlApp.from(this).indexer
        // Snapshot after observing the queue. A snapshot read while the background rewrite
        // could run is never used to turn on the shortcut during this short grace window.
        repeat(REVIEW_SNAPSHOT_ATTEMPTS) { attempt ->
            val waiting = !allowWhileIndexing && indexer.isBackgroundIndexQueued(id)
            val snapshot = repo.draftState(id)
            val probed = if (waiting || (!allowWhileIndexing && indexer.isBackgroundIndexQueued(id))) {
                ReviewPdfProbe.WaitingForIndex
            } else {
                probeSavedReviewPdf(snapshot, id)
            }
            if (probed !== ReviewPdfProbe.Stale || attempt == REVIEW_SNAPSHOT_ATTEMPTS - 1) {
                return ReviewPdfLoad(snapshot, probed)
            }
        }
        error("A Review snapshot attempt is required")
    }

    /**
     * Let a just-queued, short searchable PDF update settle before showing View PDF.
     * Large scans/queues must not withhold this existing action indefinitely: after the
     * grace period we recheck normally, and still rebind when the known work finishes.
     */
    private fun watchSavedReviewIndex(id: String, epoch: Long) {
        if (reviewIndexWait?.isActive == true || isFinishing || isDestroyed) return
        val indexer = ScanWhirlApp.from(this).indexer
        reviewIndexWait = lifecycleScope.launch(start = CoroutineStart.LAZY) {
            fun sameWorkspace() = epoch == reviewHandoffEpoch && docId == id && !isFinishing && !isDestroyed
            val settled = withTimeoutOrNull(REVIEW_INDEX_GRACE_MS) {
                indexer.awaitBackgroundIndexSettled(id)
                true
            } == true
            if (!sameWorkspace()) return@launch
            if (!settled) {
                reviewIndexGraceExpired = true
                reloadDocument()
                indexer.awaitBackgroundIndexSettled(id)
            }
            if (!sameWorkspace()) return@launch
            reviewIndexGraceExpired = false
            // Clear the current job before rebinding. If a new job arrives during the
            // new read, that distinct queued rewrite must be observed as well.
            reviewIndexWait = null
            reloadDocument()
        }
        reviewIndexWait?.start()
    }

    private fun displayedRevisionIs(proof: ReviewPdf): Boolean =
        document?.let { it.id == proof.id && it.revision == proof.revision } == true

    private fun openSavedReviewPdf() {
        val proof = readyReviewPdf ?: return
        val id = proof.id
        if (openingReviewPdf || !reviewHandoffActive(id) || !displayedRevisionIs(proof)) return
        val epoch = reviewHandoffEpoch
        openingReviewPdf = true
        updateSavedReviewPdfAction()
        lifecycleScope.launch {
            val current = try {
                withContext(Dispatchers.IO) { probeSavedReviewPdf(repo.draftState(id), id) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                ReviewPdfProbe.Unavailable
            }
            if (epoch != reviewHandoffEpoch || isFinishing || isDestroyed) return@launch
            if (!reviewHandoffActive(id) || !displayedRevisionIs(proof) ||
                !lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
            ) {
                openingReviewPdf = false
                updateSavedReviewPdfAction()
                return@launch
            }
            val ready = (current as? ReviewPdfProbe.Ready)?.document
            if (ready == null || ready.revision != proof.revision) {
                readyReviewPdf = null
                openingReviewPdf = false
                updateSavedReviewPdfAction()
                if (current === ReviewPdfProbe.Unavailable) toast(R.string.pdf_viewer_failed, Toast.LENGTH_SHORT)
                else {
                    // OCR or another edit may have changed the published revision.
                    // Refresh the visible facts instead of opening a stale receipt.
                    toast(R.string.muse_saved_review_updated, Toast.LENGTH_SHORT)
                    reloadDocument()
                }
                return@launch
            }
            // The reader verifies this same published revision again. Existing Reader routes
            // continue to have their own behavior; this one cannot fall back to page images.
            reviewPdfLaunched = true
            startActivity(PdfViewerActivity.reviewSavedPdfIntent(
                this@DocumentViewerActivity, ready.id, ready.name, proof.revision
            ))
        }
    }

    /** Re-reads the document from disk and refreshes all UI. Returns false if it vanished. */
    internal suspend fun reloadDocument(): Boolean {
        val id = docId ?: return false
        val handoffEpoch = reviewHandoffEpoch
        val inspectNewlySavedPdf = reviewHandoffId == id && !freshImport && !organize &&
            !adjustEntry && !resultShown
        // One pass: the document, its pages and its draft share one manifest read (L5-2).
        val loadGeneration = if (inspectNewlySavedPdf) ++reviewLoadGeneration else null
        val allowWhileIndexing = reviewIndexGraceExpired
        fun sameReviewLoad() = loadGeneration == null || (handoffEpoch == reviewHandoffEpoch &&
            docId == id && loadGeneration == reviewLoadGeneration && !isFinishing && !isDestroyed)
        val loaded = withContext(Dispatchers.IO) {
            if (inspectNewlySavedPdf) loadSavedReview(id, allowWhileIndexing)
            else ReviewPdfLoad(repo.draftState(id), null)
        }
        if (!sameReviewLoad()) return false
        val state = loaded.state
        val doc = state.document
        if (doc == null) {
            // A failed Library lookup does not authorize deletion: the document may be in Trash
            // or in the middle of a recoverable move. Leave its draft and saved OCR alone.
            Toast.makeText(this, R.string.doc_not_found, Toast.LENGTH_SHORT).show()
            finish()
            return false
        }
        document = doc
        binding.btnSavePdf.isEnabled = true
        updateSavedReviewPdfAction()
        // #7 (audit): protecting/vaulting a document revokes its drafts and thumbnails.
        if (doc.isLocked || doc.isVaulted) {
            // #7: a protect/Vault transition invalidates CACHES only. The user's saved OCR
            // text and geometry (including corrections) are never deleted here; only a
            // permanent delete or purge removes them.
            withContext(Dispatchers.IO) {
                draftStore.discard(doc.id)
                DerivedData(this@DocumentViewerActivity).dropDigitalDerivedCaches(doc.id)
            }
            PageThumbLoader.clear()
        }
        // SECURITY_AUDIT 2026-11-15: protected/Vault documents never appear in a
        // screenshot or the recents card; ordinary scans follow the user's setting.
        com.scanwhirl.app.util.SecureView.applyForDocument(
            this, window, doc.isVaulted || doc.isLocked
        )
        pages = state.pages
        draft = state.draft
        binding.pageList.dragEnabled = protectedReason(doc) == null && !editBusy
        val damage = state.damage
        // T44: the record, not only this screen's flag, decides whether the import is the user's.
        // A saved copy in Documents/ScanWhirl or any page change means the import was acted on.
        if (freshImport && !importKept) {
            val recorded = runCatching { repo.exportRecordsOf(doc.id) }.getOrDefault(emptyList())
            if (recorded.isNotEmpty() || (draft?.changes ?: 0) > 0) importKept = true
        }
        if (damage != null) {
            // Never invent pages from a damaged manifest: show the base and offer Discard only.
            showDraftUnusable(V2vFailureCopy.message(this@DocumentViewerActivity, damage))
        }
        binding.docName.text = doc.name
        // v2 UI: 07_reader_dock — the meta line carries the size as well as the page count.
        val size = withContext(Dispatchers.IO) { docSizeBytes(doc) }
        if (!sameReviewLoad()) return false
        docBytes = size
        val watchQueuedIndex = inspectNewlySavedPdf &&
            (loaded.pdf === ReviewPdfProbe.WaitingForIndex ||
                ScanWhirlApp.from(this).indexer.isBackgroundIndexQueued(id))
        if (handoffEpoch == reviewHandoffEpoch && docId == id) {
            val ready = (loaded.pdf as? ReviewPdfProbe.Ready)?.document
            readyReviewPdf = if (watchQueuedIndex && !allowWhileIndexing) null
            else ready?.let { ReviewPdf(it.id, it.revision) }
        }
        binding.docLockBadge.isVisible = doc.isLocked
        // V2V: the library copy of a protected document is readable on purpose;
        // protection belongs to the exported/shared PDF. Be explicit about it.
        findViewById<View>(R.id.v2v_protected_banner).isVisible = doc.isLocked
        binding.docVaultBadge.isVisible = doc.isVaulted
        // 1.4.0: the meta row carries the folder (tappable -> Move to folder). The legacy
        // category pill is retired app-wide (folders are the one organisation system).
        val folderLabel = doc.folder?.takeIf { it.isNotBlank() }?.let { doc.folder }
            ?: getString(R.string.vw14_no_folder)
        binding.docFolderChip.text = folderLabel
        binding.docFolderChip.contentDescription =
            getString(R.string.folder_move_title) + ": " + folderLabel
        binding.docCategoryTouch.isVisible = false
        binding.docCategoryChip.isVisible = false
        refreshGrid()
        updateDraftBar()
        applyActionAvailability(doc)
        binding.btnShare.isVisible = doc.pdfFile.exists() || doc.pageFiles.isNotEmpty()
        updateUndoAvailability()
        if (watchQueuedIndex) watchSavedReviewIndex(id, handoffEpoch)
        return true
    }

    /** Pushes the visible page list (minus pending deletes) to the grid. */
    private fun refreshGrid() {
        visiblePages = pages.filter {
            it.path !in pendingDeletes && it.path !in committingDeletes
        }
        // Pages that vanished (deleted/screen closed) must not stay checked.
        selected.retainAll(visiblePages.map { it.path }.toSet())
        binding.pageList.spanCount = if (visiblePages.size == 1 && !organize &&
            resources.configuration.screenWidthDp in 360..599 &&
            resources.configuration.screenHeightDp >= 740) 1 else 2
        binding.pageList.submit(visiblePages)
        pendingOrganizePage?.let { key ->
            pendingOrganizePage = null
            val index = visiblePages.indexOfFirst { it.name == key }
            if (index >= 0) binding.pageList.post {
                enterSelection(index)
                binding.pageList.scrollToPage(index)
            }
        }
        binding.gridEmpty.isVisible = visiblePages.isEmpty()
        binding.pageList.isVisible = visiblePages.isNotEmpty()
        // v2 UI: 07_reader_dock — "3 pages · 544 KB", the same shape as a library row.
        binding.pageCount.text = resources.getQuantityString(
            R.plurals.viewer_meta,
            visiblePages.size,
            visiblePages.size,
            StatusLine.formatBytes(docBytes)
        )
        updateSelectionUi()
    }

    /**
     * V3 (screenshot critique runs 5-6): the dock is ONE compact row of four named actions:
     * Edit &amp; crop · OCR · Share · Actions. Everything else lives in the Actions sheet.
     *
     *  - one row of four at normal type (the labels are short enough even at 320 dp);
     *  - from 160 % type the panel moves into the scroll flow ABOVE the pages as two growing
     *    columns, inside the one scroll owner;
     *  - labels wrap but are never ellipsized, and no label is ever shrunk below 12 sp.
     *  - Compress, Sign and Save keep their handlers (and their test seams) in the layout's
     *    GONE container; the person opens them from the Actions sheet.
     */
    private fun applyActionPanel() {
        applyActionLabels()
        val fontScale = resources.displayMetrics.scaledDensity / resources.displayMetrics.density
        val stacked = fontScale >= 1.6f
        // At 200 % the meta line stacks (pages/size above the folder chip).
        binding.docMetaRow.orientation =
            if (stacked) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        binding.pageCount.layoutParams = if (stacked) {
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        } else {
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        (binding.docFolderChip.layoutParams as? LinearLayout.LayoutParams)?.let { chip ->
            chip.topMargin = if (stacked) dp(4f) else 0
            binding.docFolderChip.layoutParams = chip
        }
    }

    private fun applyActionLabels() {
        binding.btnEdit.text = getString(R.string.doc_action_edit_crop)
        binding.btnEdit.contentDescription = getString(R.string.doc_action_edit_crop)
        binding.btnText.text = getString(R.string.v3_ocr)
        binding.btnText.contentDescription = getString(R.string.v3_ocr_a11y)
        binding.btnShare.text = getString(R.string.share_pdf)
        binding.btnShare.contentDescription = getString(R.string.share_pdf)
        binding.btnCompress.text = getString(R.string.tool_compress)
        binding.btnCompress.contentDescription = getString(R.string.tool_compress)
        binding.btnSavePdf.text = getString(R.string.v3_save_copy)
        // Spoken: the visible label also says where the copy goes.
        binding.btnSavePdf.contentDescription = getString(R.string.save_pdf_device)
        // V3: the fourth dock cell is the named Actions sheet, not a generic "More".
        binding.btnMore.text = getString(R.string.doc_actions)
        binding.btnMore.contentDescription = getString(R.string.v3_actions_title)
        applySignLabel()
    }

    private fun applySignLabel() {
        val sign = getString(R.string.tool_sign)
        binding.btnSign.text = sign
        binding.btnSign.contentDescription = signSpokenLabel()
    }

    private fun signSpokenLabel(): String {
        val sign = getString(R.string.tool_sign)
        return sign
    }

    /** The sheet's own reason for a document no tool may read (null when it is usable). */
    private fun protectedReason(doc: ScanDocument): String? = when {
        doc.isLocked -> getString(R.string.locked_source_refused, doc.name)
        doc.isVaulted -> getString(R.string.doc_actions_vault_reason)
        else -> null
    }

    /**
     * Compress, Sign and Read text are disabled for a locked or Vault document with the same
     * words the Actions sheet prints under those rows; the handlers also refuse defensively,
     * so no route is reachable from a disabled button.
     */
    private fun applyActionAvailability(doc: ScanDocument) {
        val reason = protectedReason(doc)
        val blocked = reason != null
        val items = listOf(
            binding.btnCompress to getString(R.string.tool_compress),
            binding.btnSign to getString(R.string.tool_sign),
            binding.btnText to getString(R.string.v3_ocr)
        )
        for ((button, label) in items) {
            button.isEnabled = !blocked
            button.alpha = if (blocked) 0.45f else 1f
            button.contentDescription = when {
                blocked -> "$label. $reason"
                button.id == R.id.btnSign -> signSpokenLabel()
                else -> label
            }
        }
        binding.actionPanelReason.isVisible = blocked
        binding.actionPanelReason.text = reason
        // The visible kit dock mirrors the same availability (word still readable at 0.4).
        // Share stays available for a password-locked document: the protection guard owns
        // whether it can really leave, exactly like the legacy Share button. A Vault copy has
        // no export path at all, so its Share cell stays disabled.
        dock?.setEnabled(1, !blocked)
        dock?.setEnabled(
            2,
            !doc.isVaulted && (doc.pdfFile.exists() || doc.pageFiles.isNotEmpty())
        )
    }

    /** 1.4.0 keeps ONE pinned dock at every font scale; the 160 % relocation is retired. */

    /** Bytes the document occupies: its PDF, or its pages while no PDF exists. */
    private fun docSizeBytes(doc: ScanDocument): Long =
        if (doc.pdfFile.isFile && doc.pdfFile.length() > 0L) doc.pdfFile.length()
        else doc.pageFiles.sumOf { it.length() }

    private fun dp(value: Float): Int = (value * resources.displayMetrics.density).toInt()

    private fun updateSelectionUi() {
        val count = selected.size
        // UX-L4-01: clicking "Select pages" enters selection with nothing ticked yet,
        // so the bars must stay up. Only a genuinely empty document leaves the mode.
        // Gate on `pages`, not `visiblePages`: the grid list is filled later in the
        // load (refreshGrid), and a user tapping the control while the reader is
        // still loading must not have the mode silently cancelled (CI 49748243453).
        if (selectMode && count == 0 && pages.isEmpty()) selectMode = false
        binding.selectionTopBar.isVisible = selectMode
        binding.selectionActionBar.isVisible = selectMode
        binding.bottomDock.isVisible = !selectMode && !organize
        updateSavedReviewPdfAction()
        binding.draftBar.isVisible = organize || (!selectMode && (draft?.changes ?: 0) > 0)
        binding.selCount.text = resources.getQuantityString(R.plurals.selected_count, count, count)
        binding.btnSelAll.isEnabled = visiblePages.isNotEmpty() && !editBusy
        binding.btnSelAll.alpha = if (binding.btnSelAll.isEnabled) 1f else 0.45f
        binding.btnSelAll.setText(if (count == visiblePages.size && count > 0)
            R.string.j5_deselect_all else R.string.draft_select_all)
        val reason = document?.let(::protectedReason)
        if (organize) {
            // During selection in a short/narrow ordinary document the filename
            // moves to the toolbar. Exit selection to rename or move the document.
            // Keep the original document header for protected states.
            val cfg = resources.configuration
            val compact = selectMode && document != null && reason == null &&
                (cfg.screenWidthDp in 1..360 || cfg.screenHeightDp in 1..640)
            binding.docHeader.isVisible = !compact
            // The native 320dp selection viewport ends before the usual page footer.
            binding.pageList.leadWithPageContext = compact && cfg.screenWidthDp in 1..320
            val title = if (compact) binding.docName.text else ""
            if (header?.titleView?.text?.toString() != title.toString()) header?.updateTitle(title)
        }
        if (reason != null) binding.selCount.append("\n" + reason)
        val actionIds = listOf(R.id.btnSelRotate, R.id.btnSelDelete,
            R.id.btnSelShare, R.id.btnSelExtract, R.id.btnSelMore)
        for (id in actionIds) {
            val button = findViewById<View>(id) ?: continue
            button.isEnabled = count > 0 && !editBusy && document != null &&
                (reason == null || id == R.id.btnSelMore) &&
                (id != R.id.btnSelDelete || count < visiblePages.size) &&
                (!organize || id != R.id.btnSelShare || count < visiblePages.size)
            button.alpha = if (button.isEnabled) 1f else 0.45f
            if (button is TextView) {
                button.contentDescription = listOfNotNull(button.text.toString(),
                    reason.takeIf { !button.isEnabled }).joinToString(". ")
                button.compoundDrawableTintList = android.content.res.ColorStateList.valueOf(
                    SwStyle.color(this, R.color.tok_text_2))
            }
        }
        // The flat kit dock mirrors the same availability in slot order.
        val enabled = count > 0 && !editBusy && document != null && reason == null
        if (organize) {
            selDock?.setEnabled(0, enabled)
            selDock?.setEnabled(1, enabled)
            selDock?.setEnabled(2, enabled && count < visiblePages.size)
        } else {
            selDock?.setEnabled(0, enabled)
            selDock?.setEnabled(1, enabled && count < visiblePages.size)
            selDock?.setEnabled(2, enabled)
            selDock?.setEnabled(3, enabled)
            selDock?.setEnabled(4, count > 0 && !editBusy && document != null)
        }
        binding.pageList.checkboxesVisible = selectMode
        // The entry control is redundant (and costs height) once selection is open.
        findViewById<View>(R.id.ux130_l4_select_pages).isVisible = !selectMode && !organize
        binding.docHeader.findViewWithTag<View>("j5-hold-hint")?.isVisible =
            !selectMode && (draft?.changes ?: 0) == 0
        updateUndoAvailability()
        syncOrganizeGridBottomInset()
    }

    /** Maps a grid (visible) index to the draft page index, or -1. */
    private fun diskIndex(visibleIndex: Int): Int {
        val file = visiblePages.getOrNull(visibleIndex) ?: return -1
        return pages.indexOfFirst { it.path == file.path }
    }

    // ------------------------------------------------------------------
    // Selection mode (owner revision): long-press, top bar, action bar
    // ------------------------------------------------------------------

    /** True while pages are selected: round checks + top bar + action bar. */
    private var selectMode = false

    /** UX-L4-01: enter selection mode from the visible control (no page ticked yet). */
    private fun enterSelectionMode() {
        if (selectMode) return
        selectMode = true
        binding.pageList.checkboxesVisible = true
        binding.pageList.refresh()
        updateSelectionUi()
    }

    /** Long-press: enter selection mode with this page selected (idempotent). */
    private fun enterSelection(index: Int) {
        val path = visiblePages.getOrNull(index)?.path ?: return
        if (!selectMode) {
            selectMode = true
            binding.pageList.checkboxesVisible = true
        }
        selected.add(path)
        binding.pageList.refresh()
        updateSelectionUi()
    }

    private fun exitSelectMode() {
        selectMode = false
        selected.clear()
        binding.pageList.checkboxesVisible = false
        binding.pageList.refresh()
        updateSelectionUi()
    }

    /** Test seam: renders start the selection leg from the rest state after the drag leg. */
    internal fun clearSelectionForTest() = exitSelectMode()

    /** Ticks/untick a page. A tap on a tile behaves the same while selecting. */
    internal fun toggleSelected(index: Int) {
        val path = visiblePages.getOrNull(index)?.path ?: return
        if (!selected.remove(path)) selected.add(path)
        // Organize stays in selection after a tick. The normal viewer does NOT:
        // its draft bar (Save/Discard) must stay visible (updateDraftBar), which
        // is why forcing selectMode here broke OrganizeDraftUiTest (CI 49766609081).
        if (organize && selected.isNotEmpty()) selectMode = true
        if (selected.isEmpty()) exitSelectMode() else updateSelectionUi()
        binding.pageList.refresh()
    }

    private fun selectAllPages() {
        if (selected.size == visiblePages.size) {
            exitSelectMode()
            return
        }
        visiblePages.mapTo(selected) { it.path }
        if (selected.isNotEmpty() && !selectMode) {
            selectMode = true
            binding.pageList.checkboxesVisible = true
        }
        binding.pageList.refresh()
        updateSelectionUi()
    }

    /** Delete asks first (owner revision): an SwSheet, then the draft delete with Undo. */
    private fun confirmDeleteSelected() {
        if (organize) {
            deleteSelectedPages()
            return
        }
        val count = selected.size
        if (count == 0) return
        SwSheet.builder(this)
            .setTitle(resources.getQuantityString(R.plurals.draft_delete_title, count, count))
            .setMessage(R.string.draft_delete_msg)
            .setPrimary(R.string.delete) { deleteSelectedPages() }
            .setSecondary(R.string.draft_keep_editing)
            .build()
            .show()
    }

    /** Share the ticked draft pages as images. */
    private fun selectionExportSource(): ScanDocument? {
        val shown = document ?: return null
        val fresh = repo.getDocument(shown.id) ?: return null
        val reason = protectedReason(shown) ?: protectedReason(fresh)
        if (reason != null) {
            Toast.makeText(this, reason, Toast.LENGTH_LONG).show()
            return null
        }
        return fresh
    }

    private fun shareSelectedPages() {
        val doc = selectionExportSource() ?: return
        val files = pages.filter { it.path in selected }
        if (files.isEmpty()) {
            Toast.makeText(this, R.string.select_pages_first, Toast.LENGTH_SHORT).show()
            return
        }
        if (!ExportAuthorization.guard(
                this, doc, ExportAuthorization.Route.SELECTED_PAGES, files
            )
        ) return
        ShareUtils.shareImages(this, files, doc.name, doc, doc.revision)
        noteImportUsed()
    }

    /** ⋯ for selection: Rotate left/right, Duplicate, Move to… (10+), Insert pages here, Extract. */
    private fun showSelectionMore() {
        secureBeforePrivateSheet()
        data class Action(val icon: Int, val label: Int, val run: () -> Unit)

        val actions = mutableListOf(
            Action(R.drawable.ic_sw_rotate, R.string.draft_rotate_left) { rotateSelected(false) },
            Action(R.drawable.ic_sym_redo, R.string.draft_rotate_right) { rotateSelected(true) },
            Action(R.drawable.ic_sym_content_copy, R.string.draft_duplicate) {
                duplicateSelectedPages()
            },
            Action(R.drawable.ic_sym_note_add, R.string.draft_insert_here) {
                startInsertPagesHere()
            },
            Action(R.drawable.ic_sym_content_cut, R.string.draft_extract_new) {
                extractSelected()
            }
        )
        if (document?.let(::protectedReason) != null) {
            actions.removeAll { it.label == R.string.draft_extract_new }
        }
        if (organize || (visiblePages.size >= 10 && selected.size == 1)) {
            actions.add(
                3,
                Action(R.drawable.ic_sw_move_page, R.string.draft_move_to) {
                    if (organize) promptGroupMove() else promptMoveTo()
                }
            )
        }
        // #14: with the compact rail, Select all and Delete live here.
        if (!binding.btnSelAll.isVisible) {
            actions.add(0, Action(R.drawable.ic_sw_check, R.string.draft_select_all) {
                selectAllPages()
            })
        }
        if (document?.let(::protectedReason) == null) {
            actions.add(Action(R.drawable.ic_sw_delete, R.string.j5_delete_page) {
                if (selected.isNotEmpty()) confirmDeleteSelected()
            })
        }
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            id = R.id.draftMoreRows
        }
        lateinit var sheet: com.scanwhirl.app.ui.kit.SwSheet
        actions.forEach { action ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12f), 0, dp(12f), 0)
                minimumHeight = dp(52f)
                isClickable = true
                isFocusable = true
                background = SwStyle.rounded(
                    this@DocumentViewerActivity,
                    SwStyle.color(this@DocumentViewerActivity, R.color.glass_surface_raised),
                    radiusDp = 14f
                )
            }
            row.addView(
                ImageView(this).apply {
                    setImageResource(action.icon)
                    imageTintList = android.content.res.ColorStateList.valueOf(
                        SwStyle.color(this@DocumentViewerActivity, R.color.cyan_primary)
                    )
                },
                LinearLayout.LayoutParams(dp(24f), dp(24f)).apply { marginEnd = dp(12f) }
            )
            row.addView(
                SwStyle.text(
                    this,
                    15f,
                    SwStyle.color(this@DocumentViewerActivity, R.color.text_hologram_hi)
                ).apply { setText(action.label) },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            )
            row.setOnClickListener {
                sheet.dismiss()
                action.run()
            }
            list.addView(
                row,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(6f) }
            )
        }
        sheet = SwSheet.builder(this)
            .setTitle(R.string.more)
            .setContent(list)
            .setSecondary(R.string.draft_keep_editing)
            .build()
        sheet.show()
    }

    /** Duplicate the ticked draft pages right after the last one. */
    private fun duplicateSelectedPages() {
        if (organize && editBusy) return
        val id = docId ?: return
        val files = pages.filter { it.path in selected }
        if (files.isEmpty()) return
        val insertAt = (pages.indexOfLast { it.path in selected } + 1).coerceAtLeast(files.size)
        val chosen = selected.toSet()
        if (organize) {
            editBusy = true
            updateSelectionUi()
        }
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val doc = repo.getDocument(id)
                    val before = if (organize && doc != null) draftStore.prepareOrganize(doc, chosen) else null
                    repo.draftInsertPages(id, files, insertAt)
                    if (doc != null && before != null) draftStore.finishOrganizeBatch(doc, before)
                }
                reloadDocument()
                if (organize) showEditUndo(R.string.j5_added)
            } catch (e: Exception) {
                Toast.makeText(
                    this@DocumentViewerActivity,
                    getString(R.string.page_op_failed, V2vFailureCopy.message(this@DocumentViewerActivity, e)),
                    Toast.LENGTH_LONG
                ).show()
            } finally {
                editBusy = false
                updateSelectionUi()
                updateDraftBar()
            }
        }
    }

    /** Move exactly one selected page to a typed page number (long documents only). */
    private fun promptMoveTo() {
        val max = visiblePages.size
        val sheet = SwSheet.builder(this)
            .setTitle(R.string.draft_move_to)
            .setInput(
                hint = getString(R.string.draft_move_to_hint),
                inputType = android.text.InputType.TYPE_CLASS_NUMBER
            )
            .setPrimary(R.string.draft_move_to)
            .build()
        sheet.keepOpenOnPrimary()
        sheet.primaryButton.setOnClickListener {
            val target = sheet.inputView?.text?.toString()?.toIntOrNull()
            if (target == null || target !in 1..max) {
                Toast.makeText(this, R.string.draft_move_invalid, Toast.LENGTH_SHORT).show()
            } else {
                sheet.dismiss()
                moveSelectedPage(target - 1)
            }
        }
        sheet.show()
    }

    internal fun moveSelectedPage(to: Int) {
        if (organize) {
            val moving = visiblePages.filter { it.path in selected }
            val rest = visiblePages.filterNot { it.path in selected }.toMutableList()
            rest.addAll(to.coerceIn(0, rest.size), moving)
            commitOrganizedOrder(rest, moving)
            return
        }
        val id = docId ?: return
        val path = selected.singleOrNull() ?: return
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    commitPendingDeletesNow()
                    val now = repo.draftPages(id)
                    val from = now.indexOfFirst { it.path == path }
                    if (from >= 0 && from != to) repo.draftMove(id, from, to)
                }
                reloadDocument()
                selected.clear()
                updateSelectionUi()
            } catch (e: Exception) {
                Toast.makeText(
                    this@DocumentViewerActivity,
                    getString(R.string.page_op_failed, V2vFailureCopy.message(this@DocumentViewerActivity, e)),
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    /** Where a "Insert pages here" action puts the picked pages (null = ask). */
    private var insertHere: Int? = null

    // ------------------------------------------------------------------
    // Insert pages (Free, Organize): into the draft, never the base
    // ------------------------------------------------------------------

    /** "Add pages from": camera, photos or another library document. */
    internal fun startInsertPages() {
        insertHere = null
        showInsertSources()
    }

    /** Insert at the position after the current selection (the ⋯ action). */
    private fun startInsertPagesHere() {
        val maxIndex = visiblePages.indices
            .filter { visiblePages[it].path in selected }
            .maxOrNull()
        insertHere = (maxIndex ?: -1) + 1
        showInsertSources()
    }

    private fun showInsertSources() {
        val options = listOf(
            getString(R.string.insert_from_camera),
            getString(R.string.insert_from_photos),
            getString(R.string.insert_from_document)
        )
        SwSheet.builder(this)
            .setTitle(R.string.insert_pages_title)
            .setOptions(options) { which, _ ->
                when (which) {
                    0 -> scanForInsert()
                    1 -> insertPhotos.launch("image/*")
                    else -> pickDocumentForInsert()
                }
            }
            .setSecondary(android.R.string.cancel)
            .build()
            .show()
    }

    private fun scanForInsert() {
        val options = GmsDocumentScannerOptions.Builder()
            .setGalleryImportAllowed(false)
            .setScannerMode(
                if (Prefs.autoEnhanceScan(this)) {
                    GmsDocumentScannerOptions.SCANNER_MODE_FULL
                } else {
                    GmsDocumentScannerOptions.SCANNER_MODE_BASE
                }
            )
            .setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_JPEG)
            .setPageLimit(ScanLauncher.CAMERA_PAGE_LIMIT)
            .build()
        GmsDocumentScanning.getClient(options).getStartScanIntent(this)
            // The Task can finish after a rotation. An activity-scoped listener is removed on
            // destroy; the guard also covers a callback already queued on the main thread,
            // whose launcher would otherwise be unregistered and throw on launch.
            .addOnSuccessListener(this) { sender ->
                if (isFinishing || isDestroyed) return@addOnSuccessListener
                insertScanner.launch(IntentSenderRequest.Builder(sender).build())
            }
            .addOnFailureListener { e ->
                Toast.makeText(
                    this,
                    getString(R.string.scanner_failed, getString(R.string.s1_reason_scanner_failed)),
                    Toast.LENGTH_LONG
                ).show()
            }
    }

    private fun pickDocumentForInsert() {
        val all = runCatching { repo.listDocuments() }.getOrDefault(emptyList())
        val docs = all.filter { it.id != docId && !it.isLocked && !it.isVaulted }
        val noEligible = R.string.r3fit_no_insert_source.takeIf { all.isNotEmpty() && docs.isEmpty() }
        FlowUtil.pickScan(this, R.string.insert_pages_title, docs, noEligibleTitle = noEligible) { source ->
            // Copies, never moves: the source document keeps every page.
            askInsertPosition(source.pageFiles)
        }
    }

    /** S1 defect 6: a localized reason, never the decoder's raw English/JVM text. */
    private fun insertReason(failure: Throwable?): String = getString(
        if (failure != null && ImageTools.isTooLargePhoto(failure)) R.string.s1_reason_too_large
        else R.string.s1_reason_unreadable
    )

    /** Copies picked camera/photo URIs into a new temp folder of normalised JPEG pages. */
    private fun copyInsertUris(uris: List<android.net.Uri>): List<File> =
        copyInsertUris(
            uris,
            File(cacheDir, "insert_${UUID.randomUUID().toString().take(8)}").apply { mkdirs() }
        )

    /**
     * Copies [uris] into [dir] as normalised JPEG pages. The caller owns [dir]: the camera path
     * creates it here and deletes it after `insertFiles`, the photos path (R1) owns and cleans it
     * from before the first read.
     */
    private fun copyInsertUris(uris: List<android.net.Uri>, dir: File): List<File> {
        val files = ArrayList<File>(uris.size)
        uris.forEachIndexed { index, uri ->
            photoCopyGateForTest?.invoke(index)
            val bytes = contentResolver.openInputStream(uri)?.use(ImageTools::readPageBytes)
                ?: throw IllegalArgumentException("Page ${index + 1} could not be read")
            val file = File(dir, String.format(Locale.ROOT, "page_%03d.jpg", index))
            // S1 defect 4: gallery photos can be HEIC/HEIF or another container. The shared
            // normalizer keeps the JPEG fast path and re-encodes the others with EXIF respected.
            Durable.writeFile(file, ImageTools.normalizeGalleryPhoto(bytes))
            files += file
        }
        return files
    }

    /**
     * Position picker: at the start, after page N, or at the end. [onReady] receives the chosen
     * position and the pages to put there; photos hand it to the corner crop flow first (A8),
     * camera and PDF inserts keep going straight to [insertFiles]. [onAbandon] runs when the
     * position is never chosen, so a photo batch's picked copies do not stay in the cache.
     */
    private fun askInsertPosition(
        files: List<File>,
        onReady: (List<File>, Int) -> Unit = { ready, position -> insertFiles(ready, position) },
        photoBatch: Boolean = false,
        onAbandon: (() -> Unit)? = null
    ) {
        if (files.isEmpty()) {
            toast(R.string.insert_none, Toast.LENGTH_SHORT)
            return
        }
        val here = insertHere
        if (here != null) {
            insertHere = null
            onReady(files, here)
            return
        }
        val options = listOf(
            getString(R.string.insert_at_start),
            getString(R.string.insert_after_page),
            getString(R.string.insert_at_end)
        )
        var movedOn = false
        val sheet = SwSheet.builder(this)
            .setTitle(R.string.insert_position_title)
            .apply {
                if (photoBatch) setMessage(resources.getQuantityString(
                    R.plurals.muse_add_photos_placement, files.size, files.size
                ))
            }
            .setOptions(options) { which, _ ->
                movedOn = true
                when (which) {
                    0 -> onReady(files, 0)
                    1 -> promptInsertAfterPage(files, onReady, onAbandon, photoBatch)
                    else -> onReady(files, visiblePages.size)
                }
            }
            .setSecondary(android.R.string.cancel)
            .build()
        sheet.setOnDismissListener { if (!movedOn) onAbandon?.invoke() }
        sheet.show()
    }

    private fun promptInsertAfterPage(
        files: List<File>,
        onReady: (List<File>, Int) -> Unit,
        onAbandon: (() -> Unit)? = null,
        photoBatch: Boolean = false
    ) {
        val max = visiblePages.size
        val sheet = SwSheet.builder(this)
            .setTitle(R.string.insert_after_page)
            .apply {
                if (photoBatch) {
                    setMessage(getString(R.string.muse_add_photos_pick_page, max))
                    setSecondary(android.R.string.cancel)
                }
            }
            .setInput(
                hint = getString(R.string.insert_page_hint),
                inputType = android.text.InputType.TYPE_CLASS_NUMBER
            )
            .setPrimary(R.string.insert_after_page)
            .build()
        var movedOn = false
        sheet.keepOpenOnPrimary()
        sheet.primaryButton.setOnClickListener {
            val number = sheet.inputView?.text?.toString()?.toIntOrNull()
            if (number == null || number !in 1..max) {
                Toast.makeText(this, R.string.insert_page_invalid, Toast.LENGTH_SHORT).show()
            } else {
                movedOn = true
                sheet.dismiss()
                onReady(files, number)
            }
        }
        sheet.setOnDismissListener { if (!movedOn) onAbandon?.invoke() }
        sheet.show()
    }

    /**
     * A8: a picked gallery photo is not a scan, so it is auto-cropped and its corners confirmed
     * on the corner crop screen, one photo after another, before the draft is touched. The batch
     * folder is the picked copies; the crop flow deletes everything if any photo is cancelled.
     */
    private fun startPhotoCrop(files: List<File>, position: Int) {
        val batch = pendingPhotoBatch ?: return
        batch.handedOff = true
        pendingPhotoPosition = position
        pendingPhotoCount = files.size
        insertPhotoCrop.launch(PhotoCropFlowActivity.intent(this, files))
    }

    /** A photo batch's cache folder holds plaintext picked photos; it never outlives the flow. */
    private fun deleteBatch(dir: File) {
        dir.takeIf { it.name.startsWith("insert_") }?.deleteRecursively()
    }

    /** Test seam and the one writer: copied pages enter the draft at [position]. */
    internal fun insertFiles(files: List<File>, position: Int, revealPhotoBatch: Boolean = false) {
        if (organize && editBusy) {
            files.firstOrNull()?.parentFile?.takeIf { it.name.startsWith("insert_") }
                ?.deleteRecursively()
            return
        }
        val id = docId ?: return
        insertHere = null
        val chosen = selected.toSet()
        if (organize) {
            editBusy = true
            updateSelectionUi()
        }
        // Picked camera/gallery pages live in `cacheDir/insert_<id>`: once the draft has copied
        // them they are plaintext copies of user pages, so the folder goes with them (B9).
        val tempDir = files.firstOrNull()?.parentFile?.takeIf { it.name.startsWith("insert_") }
        lifecycleScope.launch {
            try {
                val firstInserted = withContext(Dispatchers.IO) {
                    val doc = repo.getDocument(id)
                    val before = if (organize && doc != null) draftStore.prepareOrganize(doc, chosen) else null
                    val updated = repo.draftInsertPages(id, files, position)
                    if (doc != null && before != null) draftStore.finishOrganizeBatch(doc, before)
                    if (revealPhotoBatch) {
                        val slot = position.coerceIn(0, (updated.entries.size - files.size).coerceAtLeast(0))
                        updated.entries.getOrNull(slot)?.replacement
                    } else null
                }
                val shown = reloadDocument()
                if (revealPhotoBatch && !shown) return@launch
                firstInserted?.let { name ->
                    val index = visiblePages.indexOfFirst { it.name == name }
                    if (index >= 0) binding.pageList.scrollToPage(index)
                }
                val receipt = if (revealPhotoBatch) R.plurals.muse_add_photos_draft_receipt else R.plurals.insert_done
                val message = resources.getQuantityString(receipt, files.size, files.size)
                if (organize) showEditUndo(if (revealPhotoBatch) message else getString(R.string.j5_added))
                // Organize already shows the photo count with Undo; announce the receipt once.
                if (!organize || !revealPhotoBatch) {
                    Toast.makeText(this@DocumentViewerActivity, message, Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                Toast.makeText(
                    this@DocumentViewerActivity,
                    getString(R.string.page_op_failed, V2vFailureCopy.message(this@DocumentViewerActivity, e)),
                    Toast.LENGTH_LONG
                ).show()
            } finally {
                tempDir?.deleteRecursively()
                editBusy = false
                updateSelectionUi()
                updateDraftBar()
            }
        }
    }

    private fun requireSelection(): List<String>? {
        if (selected.isEmpty()) {
            Toast.makeText(this, R.string.select_pages_first, Toast.LENGTH_SHORT).show()
            return null
        }
        return selected.toList()
    }

    /** Rotates every ticked page (a single selection rotates just that page), in the draft. */
    internal fun rotateSelected(clockwise: Boolean) {
        val paths = requireSelection() ?: return
        val id = docId ?: return
        if (organize) {
            if (editBusy) return
            val doc = repo.getDocument(id) ?: return
            binding.pageList.animatePageTurns(pages.indices.filter { pages[it].path in paths }, clockwise)
            editBusy = true
            updateSelectionUi()
            lifecycleScope.launch {
                try {
                    val result = withContext(Dispatchers.IO) {
                        val before = draftStore.prepareOrganize(doc, selected.toSet())
                        val indices = pages.indices.filter { pages[it].path in paths }
                        indices.forEach { repo.draftRotate(id, it, clockwise) }
                        draftStore.finishOrganizeBatch(doc, before)
                    }
                    reloadDocument()
                    restoreSelection(result.selection)
                    showEditUndo(if (paths.size == 1) R.string.j5_rotated_one
                        else R.string.j5_rotated)
                } catch (e: Exception) {
                    showDraftError(e)
                    reloadDocument()
                } finally {
                    editBusy = false
                    updateSelectionUi()
                }
            }
            return
        }
        lifecycleScope.launch {
            try {
                val rotated = withContext(Dispatchers.IO) {
                    // Land pending deletes first so draft indices are stable.
                    commitPendingDeletesNow()
                    val now = repo.draftPages(id)
                    val indices = paths.mapNotNull { path ->
                        now.indexOfFirst { it.path == path }.takeIf { it >= 0 }
                    }
                    indices.forEach { repo.draftRotate(id, it, clockwise) }
                    indices
                }
                reloadDocument()
                // A rotated page gets a new file: re-select by index.
                selected.clear()
                rotated.mapNotNull { pages.getOrNull(it)?.path }.forEach { selected.add(it) }
                binding.pageList.refresh()
                updateSelectionUi()
            } catch (e: Exception) {
                Toast.makeText(
                    this@DocumentViewerActivity,
                    getString(R.string.page_op_failed, V2vFailureCopy.message(this@DocumentViewerActivity, e)),
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    /**
     * Deletes every ticked page with one Undo snackbar. Pages stay on disk (and
     * are only hidden) until the snackbar times out, is replaced, or the screen
     * closes.
     */
    internal fun deleteSelectedPages() {
        val paths = requireSelection() ?: return
        document ?: return
        if (paths.size >= visiblePages.size) {
            Toast.makeText(this, R.string.last_page_guard, Toast.LENGTH_LONG).show()
            return
        }
        if (organize) {
            commitOrganizedOrder(visiblePages.filterNot { it.path in paths }, emptyList(),
                resources.getQuantityString(R.plurals.page_deleted_count, paths.size, paths.size))
            return
        }
        // This snackbar replaces any previous one: the old Undo window is over.
        commitPendingDelete()

        noteImportUsed()
        pendingDeletes.addAll(paths)
        pendingDeleteDeadline = SystemClock.elapsedRealtime() + TrashActions.undoDurationMs(this)
        selected.clear()
        refreshGrid()
        showPendingDeleteUndo()
    }

    private fun showPendingDeleteUndo() {
        if (pendingDeletes.isEmpty()) return
        val remaining = pendingDeleteDeadline - SystemClock.elapsedRealtime()
        if (remaining <= 0) {
            commitPendingDelete()
            return
        }
        deleteUndoHandler.removeCallbacks(expirePageDelete)
        deleteUndoHandler.postDelayed(expirePageDelete, remaining)
        if (pendingDeleteBar != null) return
        val batch = pendingDeletes.toList()
        // An absolute monotonic deadline controls expiry, not a fresh Snackbar timeout on
        // every rotation (nor a second accessibility extension of the remaining duration).
        val bar = Snackbar.make(binding.root,
            resources.getQuantityString(R.plurals.page_deleted_count, batch.size, batch.size),
            Snackbar.LENGTH_INDEFINITE)
        pendingDeleteBar = bar
        bar
            .setAction(R.string.undo) {
                clearPageDeleteBar()
                pendingDeletes.removeAll(batch.toSet())
                pendingDeleteDeadline = 0L
                refreshGrid()
            }
            .addCallback(object : Snackbar.Callback() {
                override fun onDismissed(transientBottomBar: Snackbar?, event: Int) {
                    if (pendingDeleteBar !== transientBottomBar || isChangingConfigurations || isDestroyed) return
                    if (event != DISMISS_EVENT_ACTION) commitPendingDeletes(batch)
                }
            })
            .show()
    }

    private fun clearPageDeleteBar() {
        deleteUndoHandler.removeCallbacks(expirePageDelete)
        val old = pendingDeleteBar
        pendingDeleteBar = null
        old?.dismiss()
    }

    /**
     * Extract (§4.5 contextual bar): the ticked pages become a NEW document —
     * this one keeps every page, its exports and its category.
     */
    private fun extractSelected() {
        selectionExportSource() ?: return
        val paths = requireSelection() ?: return
        val id = docId ?: return
        lifecycleScope.launch {
            try {
                val indices = withContext(Dispatchers.IO) {
                    // Land pending deletes first so draft indices are stable.
                    commitPendingDeletesNow()
                    val now = repo.draftPages(id)
                    val wanted = paths.toSet()
                    now.indices.filter { now[it].path in wanted }
                }
                if (indices.isEmpty()) return@launch
                val doc = selectionExportSource() ?: return@launch
                withContext(Dispatchers.IO) {
                    if (repo.draftOf(id) == null) {
                        repo.extractPages(id, indices)
                    } else {
                        // Extracting from a draft extracts its edited pages and leaves the draft.
                        repo.saveDraftAsNew(id, repo.extractedName(doc.name, indices), indices)
                    }
                }
                exitSelectMode()
                Toast.makeText(
                    this@DocumentViewerActivity,
                    getString(R.string.extracted, indices.size),
                    Toast.LENGTH_SHORT
                ).show()
            } catch (e: Exception) {
                Toast.makeText(
                    this@DocumentViewerActivity,
                    getString(R.string.page_op_failed, V2vFailureCopy.message(this@DocumentViewerActivity, e)),
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    /** Deletes all Undo-pending pages for good. No-op when nothing is pending. */
    internal fun commitPendingDelete() = commitPendingDeletes(pendingDeletes.toList())

    /** Deletes the given Undo-pending paths from the draft (idempotent; recomputes each index). */
    internal fun commitPendingDeletes(paths: Collection<String>) {
        val id = docId ?: return
        val toDelete = paths.filter { pendingDeletes.contains(it) }
        if (toDelete.isEmpty()) return
        pendingDeletes.removeAll(toDelete.toSet())
        if (pendingDeletes.isEmpty()) {
            pendingDeleteDeadline = 0L
            clearPageDeleteBar()
        }
        committingDeletes.addAll(toDelete)
        deleteScope.launch {
            try {
                for (path in toDelete) {
                    val now = repo.draftPages(id)
                    val idx = now.indexOfFirst { it.path == path }
                    if (idx >= 0 && now.size > 1) repo.draftDelete(id, idx)
                }
            } catch (_: Exception) {
                // Best effort; a failed delete leaves the page in place.
            }
            committingDeletes.removeAll(toDelete.toSet())
            // Refresh only now: the pages are gone from the draft, so they can't flash back.
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    lifecycleScope.launch { reloadDocument() }
                }
            }
        }
    }

    /** Blocking variant used before index-sensitive work; clears all pending deletes. */
    private suspend fun commitPendingDeletesNow() {
        val id = docId ?: return
        val toDelete = pendingDeletes.toList()
        if (toDelete.isEmpty()) return
        pendingDeletes.removeAll(toDelete.toSet())
        pendingDeleteDeadline = 0L
        runOnUiThread { clearPageDeleteBar() }
        for (path in toDelete) {
            val now = repo.draftPages(id)
            val idx = now.indexOfFirst { it.path == path }
            if (idx >= 0 && now.size > 1) repo.draftDelete(id, idx)
        }
    }

    // ------------------------------------------------------------------
    // Reorder
    // ------------------------------------------------------------------

    /** Persists a finished drag: the grid's new order becomes the draft order. */
    internal fun reorderPages(from: Int, to: Int) {
        if (organize) {
            val order = visiblePages.toMutableList()
            val moved = order.getOrNull(from) ?: return
            order.add(to.coerceIn(0, order.lastIndex), order.removeAt(from))
            commitOrganizedOrder(order, listOf(moved))
            return
        }
        val id = docId ?: return
        // The grid's pre-drag base order is exactly `visiblePages` (snapshot).
        val baseFile = visiblePages.getOrNull(from) ?: return
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    // Any pending delete must land first so grid indices == draft indices.
                    commitPendingDeletesNow()
                    val now = repo.draftPages(id)
                    val draftFrom = now.indexOfFirst { it.path == baseFile.path }
                    if (draftFrom >= 0 && draftFrom != to) repo.draftMove(id, draftFrom, to)
                }
                reloadDocument()
            } catch (e: Exception) {
                Toast.makeText(
                    this@DocumentViewerActivity,
                    getString(R.string.page_op_failed, V2vFailureCopy.message(this@DocumentViewerActivity, e)),
                    Toast.LENGTH_LONG
                ).show()
                reloadDocument()
            }
        }
    }

    // ------------------------------------------------------------------
    // Document-level actions
    // ------------------------------------------------------------------

    /**
     * Saves a copy of the document PDF into Documents/ScanWhirl (T4.7) with the
     * M06 export transaction. The PDF is streamed, never loaded whole, and an
     * earlier copy is never overwritten. Undo only ever removes a copy this save
     * created.
     */
    private fun savePdfToDocuments() {
        val doc = document ?: return
        traceAction("save_pdf", doc)
        // PM-3.1c: a document whose lock and PDF disagree is repaired first, never saved silently.
        ProtectionDialogs.guardExport(this, repo, doc, onResolved = { lifecycleScope.launch { reloadDocument() } }) {
            // W1: with an unsaved draft the user chooses "Finish editing first" or "Use saved
            // version"; the copy written below is always the saved PDF's own bytes.
            val savePdfRun: (ScanDocument) -> Unit = { bound ->
                if (!bound.pdfFile.exists() || bound.pdfFile.length() == 0L) {
                    Toast.makeText(this, R.string.pdf_missing, Toast.LENGTH_SHORT).show()
                } else {
                    withStoragePermission(ACTION_SAVE_PDF, bound.id) { savePdfCopy(bound) }
                }
            }
            DocumentActionDispatcher.dispatch(
                activity = this,
                repo = repo,
                docId = doc.id,
                action = DocumentActionDispatcher.Action.SAVE_PDF,
                onUsed = { _ -> noteImportUsed() },
                onFinishEditing = { finishEditingThen(savePdfRun) },
                run = savePdfRun
            )
        }
    }

    /** B2: the PDF copy itself, separate from the permission gate so a recreated screen can re-run it. */
    private fun savePdfCopy(bound: ScanDocument) {
        if (!ExportAuthorization.guard(this, bound, ExportAuthorization.Route.SAVE_COPY)) return
        lifecycleScope.launch {
            try {
                val saved = withContext(Dispatchers.IO) {
                    DownloadSaver.savePdfFile(
                        this@DocumentViewerActivity,
                        bound.pdfFile,
                        DownloadSaver.pdfNameFor(bound.name),
                        bound
                    ).also {
                        // T4.8: remember the copy so delete can remove it. A failure to
                        // record it must not turn a finished export into a failed one.
                        try {
                            repo.addExport(bound.id, it)
                        } catch (_: Exception) {
                        }
                    }
                }
                // T44: a copy the user saved makes this import theirs; Back keeps it.
                noteImportUsed()
                SavedSnackbar.showExport(
                    this@DocumentViewerActivity,
                    binding.root,
                    saved,
                    R.string.pdf_saved_docs,
                    bound.id
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Toast.makeText(
                    this@DocumentViewerActivity,
                    getString(R.string.pdf_save_failed, V2vFailureCopy.message(this@DocumentViewerActivity, e)),
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun runTextFlow() {
        val doc = document ?: return
        if (protectedReason(doc) != null) return
        traceAction("read_text", doc)
        ocrFlow.runOcrForScan(doc)
    }

    /** Compress from the panel: exactly the guarded handler the Actions sheet runs. */
    private fun compressFromPanel() {
        val doc = document ?: return
        if (protectedReason(doc) != null) return
        traceAction("compress", doc)
        // W1: a draft asks first; the level sheet is estimated from the saved pages.
        val compressRun: (ScanDocument) -> Unit = { bound -> compressFlow.startWith(bound) }
        DocumentActionDispatcher.dispatch(
            activity = this,
            repo = repo,
            docId = doc.id,
            action = DocumentActionDispatcher.Action.COMPRESS,
            onUsed = { _ -> noteImportUsed() },
            onFinishEditing = { finishEditingThen(compressRun) },
            run = compressRun
        )
    }

    private fun signFromPanel() {
        val doc = document ?: return
        if (protectedReason(doc) != null) return
        traceAction("sign", doc)
        // W1: a draft asks first; Sign then opens the editor for the saved version's pages.
        val signRun: (ScanDocument) -> Unit = { bound ->
                startActivity(
                    StampEditorActivity.intent(this, bound.id, StampEditorActivity.TOOL_SIGN)
                )
        }
        DocumentActionDispatcher.dispatch(
            activity = this,
            repo = repo,
            docId = doc.id,
            action = DocumentActionDispatcher.Action.SIGN,
            onUsed = { _ -> noteImportUsed() },
            onFinishEditing = { finishEditingThen(signRun) },
            run = signRun
        )
    }

    /**
     * V111 (lead decision, round 5): categories are retired app-wide. Folders are the one
     * organisation system, so this hook no longer opens the picker or writes a category; the
     * header chip stays as a READ-ONLY label of any legacy value. J5 owns this file — the
     * change is deliberately this one method so it can be rebased or reverted in isolation.
     */
    private fun promptCategorize() {
        // Read-only by design: no picker, no repo.setCategory, no write.
    }

    private fun withStoragePermission(kind: String, target: String, action: () -> Unit) {
        val granted = Build.VERSION.SDK_INT >= 29 ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
            PackageManager.PERMISSION_GRANTED
        if (granted) {
            action()
        } else {
            pendingDownload = action
            pendingSaveKind = kind
            pendingSaveTarget = target
            permissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
    }

    // ------------------------------------------------------------------
    // Leaving the editor: the draft (PM-2.2c)
    // ------------------------------------------------------------------

    private fun handleEditorBack() {
        if (binding.pageList.cancelDrag()) return
        if (editBusy) return
        if (resultShown) { finish(); return }
        if (importDiscardInProgress) return
        // T44: the question only exists for an import the user has not touched. Once acted on
        // (a saved copy, a share, an edit) the import is kept, never offered for Discard here.
        if (freshImport && !importKept) {
            // A dismissed/cancelled/rotated-away question is NOT an answer. Re-ask from disk
            // truth rather than trusting a dialog OnDismissListener (a BottomSheet hides with
            // an animation, so that listener may fire late or not at all in a test/recreate).
            importQuestionSheet?.dismiss()
            importQuestionSheet = null
            freshImportAsked = false
            askKeepImported()
            return
        }
        if ((draft?.changes ?: 0) == 0) {
            finish()
            return
        }
        SwSheet.builder(this)
            .setTitle(R.string.draft_back_title)
            .setMessage(R.string.draft_back_msg)
            .setPrimary(R.string.draft_save_new) { saveDraftFlow() }
            .setSecondary(R.string.draft_discard) { discardNow() }
            .setOptions(listOf(getString(R.string.draft_keep_editing))) { _, _ -> }
            .build()
            .show()
    }

    /**
     * F5/W2: an imported PDF is in the library the moment it arrives, so leaving the first look
     * asks first. Keep leaves it like any other document; Discard has its own finite Undo.
     * T44: it is never asked once the user has acted on the import.
     */
    private fun askKeepImported() {
        val id = docId
        if (id == null) {
            finish()
            return
        }
        if (importKept) {
            // Defensive: a saved copy or an edit happened between the Back and this call.
            finish()
            return
        }
        freshImportAsked = true
        val choices = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        // UXG G7: a failed tap inside this modal must be reported INSIDE it. A Snackbar attached
        // to the activity root is painted behind the sheet, so the person never sees the reason.
        val discardStatus = SwStyle.text(this, 13f,
            SwStyle.color(this, R.color.laser_danger), bold = true, metadata = true).apply {
            setId(R.id.ux_uxg_discard_status)
            text = getString(R.string.ux130_l4_discard_unavailable)
            visibility = View.GONE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            androidx.core.view.ViewCompat.setAccessibilityLiveRegion(
                this, androidx.core.view.ViewCompat.ACCESSIBILITY_LIVE_REGION_POLITE
            )
        }
        choices.addView(discardStatus, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = SwStyle.dp(this@DocumentViewerActivity, 8f) })
        fun choice(label: Int, icon: Int, safe: Boolean): TextView =
            SwStyle.text(this, 16f, SwStyle.color(this,
                if (safe) R.color.sw_disc_ink else R.color.laser_danger), bold = true).apply {
                text = getString(label)
                this.id = if (safe) R.id.swSheetPrimary else R.id.swSheetSecondary
                gravity = if (safe) Gravity.CENTER else Gravity.START or Gravity.CENTER_VERTICAL
                minHeight = SwStyle.dp(this@DocumentViewerActivity, if (safe) 54f else 48f)
                minimumWidth = SwStyle.dp(this@DocumentViewerActivity, 48f)
                val p = SwStyle.dp(this@DocumentViewerActivity, 8f)
                setPadding(p, p, p, p)
                compoundDrawablePadding = p
                if (icon != 0) {
                    val glyph = ContextCompat.getDrawable(context, icon)?.mutate()
                    glyph?.setTint(currentTextColor)
                    val size = SwStyle.dp(this@DocumentViewerActivity, 24f)
                    glyph?.setBounds(0, 0, size, size)
                    setCompoundDrawablesRelative(glyph, null, null, null)
                }
                if (safe) background = SwStyle.rounded(context,
                    SwStyle.color(context, R.color.cyan_primary), radiusDp = 16f)
                isFocusable = true
                accessibilityDelegate = object : View.AccessibilityDelegate() {
                    override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                        super.onInitializeAccessibilityNodeInfo(host, info)
                        info.className = Button::class.java.name
                    }
                }
            }
        val discard = choice(R.string.u1_import_discard, R.drawable.ic_sym_delete, false)
        // S2-13: the compound check sat at the far left while the label was centred, so it
        // read as a stranded icon. Keep is a centred label; the row gap is one 12 dp token.
        val keep = choice(R.string.fixflow_keep, 0, true)
        choices.addView(discard, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = SwStyle.dp(this@DocumentViewerActivity, 8f) })
        choices.addView(keep, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            topMargin = SwStyle.dp(this@DocumentViewerActivity, 12f)
        })
        // The sheet's own bottom nav clearance, not a 96 dp void between the two actions:
        // it keeps Discard above the Create/Scan zone while Keep stays next to it.
        choices.setPadding(0, 0, 0, SwStyle.dp(this@DocumentViewerActivity, 96f))
        val scroll = androidx.core.widget.NestedScrollView(this).apply {
            isVerticalScrollBarEnabled = true
            addView(choices)
        }
        val sheet = SwSheet.builder(this)
            .setTitle(R.string.fixflow_import_keep_title)
            .setMessage(R.string.u1_import_source_unchanged)
            .setScrollableContent(scroll)
            .build()
        // Local icon+label content, not the shared kit footers (owned by another lane).
        (sheet.primaryButton.parent as ViewGroup).removeView(sheet.primaryButton)
        (sheet.secondaryButton.parent as ViewGroup).removeView(sheet.secondaryButton)
        // Safety is enforced at click time, in one coordinate space, for every viewport/font.
        // The row is never disabled/dimmed on a speculative layout pass: a BottomSheet lays
        // itself out in stages, and a transient small height must not silently kill the action.
        fun safelyPlaced(): Boolean {
            val decor = sheet.window?.decorView ?: return false
            val actionAt = IntArray(2)
            val decorAt = IntArray(2)
            discard.getLocationOnScreen(actionAt)
            decor.getLocationOnScreen(decorAt)
            val bottom = actionAt[1] + discard.height - decorAt[1]
            // nav ~100dp + 24dp clearance + 24dp for bars/insets.
            return bottom <= decor.height - SwStyle.dp(this, 148f)
        }
        discard.setOnClickListener {
            if (safelyPlaced()) {
                importQuestionSheet = null
                sheet.dismiss()
                discardImportedCopy(id)
            } else {
                // UX-L4-01 / UX-007: never silently ignore the tap. Keep stays reachable;
                // the reason appears inline in this sheet and is announced, not behind it.
                discardStatus.visibility = View.VISIBLE
                discardStatus.announceForAccessibility(
                    getString(R.string.ux130_l4_discard_unavailable)
                )
            }
        }
        keep.setOnClickListener {
            importQuestionSheet = null
            sheet.dismiss()
            finish()
        }
        importQuestionSheet = sheet
        // Back/X/outside and rotation leave the copy intact; the next Back re-asks from scratch.
        sheet.setOnDismissListener {
            if (importQuestionSheet === sheet) importQuestionSheet = null
            if (!isFinishing && !importDiscardInProgress) freshImportAsked = false
        }
        sheet.show()
    }

    private fun discardImportedCopy(id: String) {
        if (importDiscardInProgress) return
        // T44: never discard an import the user has acted on, whatever asked.
        if (importKept) {
            finish()
            return
        }
        importDiscardInProgress = true
        lifecycleScope.launch {
            val duration = TrashActions.undoDurationMs(this@DocumentViewerActivity)
            val token = withContext(NonCancellable + Dispatchers.IO) {
                runCatching {
                    com.scanwhirl.app.store.ImportDiscardStore(applicationContext, repo).discard(id, duration)
                }.getOrNull()
            }
            importDiscardInProgress = false
            if (token == null) {
                freshImportAsked = false
                Snackbar.make(binding.root, R.string.u1_import_discard_failed, Snackbar.LENGTH_LONG).show()
                return@launch
            }
            DiscardActions.scheduleExpiry(applicationContext, token)
            finish()
        }
    }

    /** T44: this import is the user's now; Back must never offer to move it to Trash. */
    private fun noteImportUsed() {
        if (freshImport) importKept = true
    }

    /** `Draft · N pages · K changes`, visible only while K > 0. */
    private fun updateDraftBar() {
        val changes = draft?.changes ?: 0
        binding.draftBar.isVisible = organize || (!selectMode && changes > 0)
        if (organize) {
            findViewById<View>(R.id.btnDraftSave)?.let { save ->
                save.isEnabled = changes > 0 && !editBusy && !resultShown
                save.alpha = if (save.isEnabled) 1f else 0.45f
            }
        }
        updateUndoAvailability()
        val pagesText = resources.getQuantityString(R.plurals.draft_pages, pages.size, pages.size)
        val changesText = resources.getQuantityString(R.plurals.draft_changes, changes, changes)
        binding.draftHeader.text = getString(R.string.draft_header, pagesText, changesText)
    }

    /** Kit paint for the bar: glass card, cyan Save, quiet Discard/Replace. */
    private fun styleDraftBar() {
        val density = resources.displayMetrics.density
        fun dp(value: Float) = (value * density).toInt()
        if (organize) {
            val column = binding.draftBar.parent as LinearLayout
            column.removeView(binding.draftBar)
            column.addView(binding.draftBar, column.indexOfChild(binding.selectionActionBar) + 1)
        }
        binding.draftBar.background = SwStyle.card(this, 18f)
        binding.draftHeader.setTextColor(SwStyle.color(this, R.color.text_hologram_hi))
        binding.draftHeader.typeface = Typeface.create("sans-serif", Typeface.BOLD)
        if (!organize && resources.configuration.fontScale > 1.5f) {
            // Keep the draft and dock reachable even when the name and metadata
            // occupy several lines. The heading and document commands scroll together.
            val controls = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            for (child in listOf(binding.headerHost, binding.docHeader)) {
                binding.contentRoot.removeView(child)
                controls.addView(child)
            }
            val viewport = android.widget.ScrollView(this).apply {
                isScrollbarFadingEnabled = false
                addView(controls)
            }
            binding.contentRoot.addView(viewport, 0, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(112f)
            ))
            (binding.draftBar.layoutParams as LinearLayout.LayoutParams).apply {
                leftMargin = dp(4f)
                rightMargin = dp(4f)
            }
            binding.draftBar.setPadding(dp(4f), dp(4f), dp(4f), dp(4f))
        }

        fun paint(view: android.widget.TextView, fill: Int, ink: Int) {
            view.background = SwStyle.rounded(this, fill, radiusDp = 14f)
            view.setTextColor(ink)
            view.typeface = Typeface.create("sans-serif", Typeface.BOLD)
            view.gravity = Gravity.CENTER
            // UX-L4-01: the layout declares 48dp; the runtime paint must not shrink it.
            view.minHeight = dp(48f)
            view.minimumWidth = dp(48f)
            view.setPadding(dp(10f), 0, dp(10f), 0)
            if (resources.configuration.run { screenWidthDp <= 340 || fontScale > 1.1f || locales[0].language == "hi" }) {
                // Keep the full action names on narrow screens, especially the longer
                // Hindi replacement warning. Keep the three controls in their original order.
                view.setCompoundDrawablesRelative(null, null, null, null)
                view.setPadding(dp(4f), dp(4f), dp(4f), dp(4f))
                view.maxLines = Int.MAX_VALUE
                if (view === binding.btnDraftReplace && resources.configuration.locales[0].language == "hi") {
                    (view.layoutParams as LinearLayout.LayoutParams).weight = 1.45f
                }
            }
        }
        paint(
            binding.btnDraftDiscard,
            SwStyle.color(this, R.color.glass_surface_raised),
            SwStyle.color(this, R.color.text_hologram_hi)
        )
        paint(
            binding.btnDraftReplace,
            SwStyle.color(this, R.color.glass_surface_raised),
            SwStyle.color(this, R.color.text_hologram_hi)
        )
        paint(
            binding.btnDraftSave,
            SwStyle.color(this, R.color.cyan_primary),
            SwStyle.color(this, R.color.sw_disc_ink)
        )
    }

    /**
     * DV: the W1 answer "Finish editing first" used to be an empty lambda, so the answer was
     * silently dropped. Offer the same save choices the draft bar offers. Once a save succeeds
     * the original action runs on the saved document, so neither the edits nor the person's
     * intent are lost. "Keep editing" is the explicit way to stop without saving.
     */
    private fun finishEditingThen(continueOn: (ScanDocument) -> Unit) {
        if (document == null) return
        SwSheet.builder(this)
            .setTitle(R.string.draft_back_title)
            .setMessage(R.string.dv_finish_editing_msg)
            .setOptions(
                listOf(
                    getString(R.string.draft_save_new),
                    getString(R.string.draft_replace),
                    getString(R.string.draft_keep_editing)
                )
            ) { index, _ ->
                when (index) {
                    0 -> saveDraftFlow(onSaved = continueOn)
                    1 -> replaceFlow(onSaved = continueOn)
                    // 2 (Keep editing): close the sheet, change nothing.
                }
            }
            .build()
            .show()
    }

    /** A continued action still gets the dispatcher's "could not start" safety net. */
    private fun continueAfterSave(continueOn: (ScanDocument) -> Unit, saved: ScanDocument) {
        try {
            continueOn(saved)
        } catch (e: Exception) {
            Toast.makeText(
                this,
                getString(R.string.page_op_failed, V2vFailureCopy.message(this@DocumentViewerActivity, e)),
                Toast.LENGTH_LONG
            ).show()
        }
    }

    /**
     * Save as new copy: commit pending deletes, ask for a name (prefilled), publish.
     * [onSaved] is set only by "Finish editing first": the caller continues its action on the
     * new copy instead of closing this screen. The draft bar still just saves and finishes.
     */
    private fun saveDraftFlow(onSaved: ((ScanDocument) -> Unit)? = null) {
        if (organize && editBusy) return
        val id = docId ?: return
        val doc = document ?: return
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) { commitPendingDeletesNow() }
                val initial = if (organize) organizeName ?: getString(R.string.j5_organized_name, doc.name)
                    else getString(R.string.draft_edited_name, doc.name)
                promptDraftName(initial) { name ->
                    if (organize) {
                        organizeName = name
                        editBusy = true
                        updateSelectionUi()
                    }
                    val summary = if (organize) changeSummary() else ""
                    lifecycleScope.launch {
                        try {
                            val copy = withContext(Dispatchers.IO) {
                                // Keep the saved arrangement as a valid draft so Result Adjust can
                                // return to the exact inputs on the SOURCE document; the draft is
                                // marked published, and a fresh Organize entry discards it.
                                val published = repo.saveDraftAsNew(id, name,
                                    if (organize) pages.indices.toList() else null)
                                if (organize) draftStore.markPublished(id)
                                published
                            }
                            // Organize's Result already shows the exact saved copy. A long toast
                            // from this Activity would cover its pinned Share on compact screens.
                            if (!organize || onSaved != null) {
                                Toast.makeText(
                                    this@DocumentViewerActivity,
                                    getString(R.string.draft_saved_new, copy.name),
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                            if (onSaved == null) {
                                if (organize) showOrganizeResult(copy, summary) else finish()
                            } else {
                                reloadDocument()
                                continueAfterSave(onSaved, copy)
                            }
                        } catch (e: Exception) {
                            if (organize && e !is DraftStore.DraftStale && e !is DraftStore.DraftDamaged) {
                                SwSheet.builder(this@DocumentViewerActivity)
                                    .setTitle(R.string.j5_save_failed_title)
                                    .setMessage(getString(R.string.j5_save_failed,
                                        V2vFailureCopy.message(this@DocumentViewerActivity, e)))
                                    .setPrimary(R.string.j5_retry) { saveDraftFlow(onSaved) }
                                    .setSecondary(R.string.draft_keep_editing)
                                    .build().show()
                            } else showDraftError(e)
                        } finally {
                            editBusy = false
                            updateSelectionUi()
                            updateDraftBar()
                        }
                    }
                }
            } catch (e: Exception) {
                showDraftError(e)
            }
        }
    }

    /**
     * Replace original: confirm, then the two-rename publish (previous version goes to Trash).
     * [onSaved] continues the original output on the published document after the draft is gone.
     */
    private fun replaceFlow(onSaved: ((ScanDocument) -> Unit)? = null) {
        val id = docId ?: return
        val doc = document ?: return
        SwSheet.builder(this)
            .setTitle(getString(R.string.draft_replace_title, doc.name))
            .setMessage(getString(R.string.draft_replace_msg, doc.name))
            .setPrimary(R.string.draft_replace) {
                lifecycleScope.launch {
                    try {
                        val published = withContext(Dispatchers.IO) {
                            commitPendingDeletesNow()
                            repo.replaceWithDraft(id).document
                        }
                        Toast.makeText(
                            this@DocumentViewerActivity,
                            R.string.draft_replaced,
                            Toast.LENGTH_LONG
                        ).show()
                        reloadDocument()
                        if (onSaved != null) continueAfterSave(onSaved, published)
                    } catch (e: Exception) {
                        showDraftError(e)
                    }
                }
            }
            .setSecondary(R.string.draft_keep_editing)
            .build()
            .show()
    }

    /** Discard from the bar: confirm first, then drop only the draft. */
    private fun discardFlow() {
        val changes = draft?.changes ?: 0
        if (changes == 0) return
        SwSheet.builder(this)
            .setTitle(R.string.draft_discard)
            .setMessage(getString(R.string.draft_discard_msg, changes))
            .setPrimary(R.string.draft_discard) {
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) { repo.discardDraft(docId ?: return@withContext) }
                    pendingDeletes.clear()
                    pendingDeleteDeadline = 0L
                    clearPageDeleteBar()
                    reloadDocument()
                }
            }
            .setSecondary(R.string.draft_keep_editing)
            .build()
            .show()
    }

    /** Discard with no further question (the Back prompt already explained it). */
    private fun discardNow() {
        val id = docId ?: return
        lifecycleScope.launch {
            withContext(Dispatchers.IO) { repo.discardDraft(id) }
            pendingDeletes.clear()
            pendingDeleteDeadline = 0L
            clearPageDeleteBar()
            finish()
        }
    }

    /** A damaged/stale draft can only be discarded (PM-2.2b §5.2). */
    private fun showDraftUnusable(message: String) {
        SwSheet.builder(this)
            .setTitle(R.string.draft_back_title)
            .setMessage(message)
            .setPrimary(R.string.draft_discard) { discardNowAndReload() }
            .build()
            .show()
    }

    private fun discardNowAndReload() {
        val id = docId ?: return
        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                runCatching { repo.discardDraft(id) }
            }
            pendingDeletes.clear()
            pendingDeleteDeadline = 0L
            clearPageDeleteBar()
            reloadDocument()
        }
    }

    private fun showDraftError(e: Exception) {
        if (e is DraftStore.DraftStale || e is DraftStore.DraftDamaged) {
            showDraftUnusable(V2vFailureCopy.message(this@DocumentViewerActivity, e))
        } else {
            Toast.makeText(
                this,
                getString(R.string.page_op_failed, V2vFailureCopy.message(this@DocumentViewerActivity, e)),
                Toast.LENGTH_LONG
            ).show()
        }
    }

    /** Kit name sheet (SwSheet.setInput): one field, prefilled, with Save. */
    private fun promptDraftName(initial: String, onOk: (String) -> Unit) {
        secureBeforePrivateSheet()
        val sheet = SwSheet.builder(this)
            .setTitle(R.string.draft_save_new)
            .setInput(initial = initial, hint = getString(R.string.review_name_hint))
            .setPrimary(R.string.save)
            .build()
        if (organize) sheet.setMessage(changeSummary())
        sheet.keepOpenOnPrimary()
        var submitted = false
        sheet.primaryButton.setOnClickListener {
            if (submitted) return@setOnClickListener
            val name = sheet.inputView?.text?.toString().orEmpty().trim()
            if (organize && name.isBlank()) {
                sheet.inputView?.error = getString(R.string.j5_name_required)
                return@setOnClickListener
            }
            submitted = true
            sheet.dismiss()
            onOk(name)
        }
        sheet.show()
        sheet.inputView?.requestFocus()
    }

    // ------------------------------------------------------------------
    // HomeHost (§4.5): the tool flows (OCR, Compress) ask the host for
    // progress/toasts — DocumentViewer answers for itself.
    // ------------------------------------------------------------------

    override fun refreshList() {
        lifecycleScope.launch { reloadDocument() }
    }

    override fun showProgress(titleRes: Int): com.scanwhirl.app.ui.kit.SwProgress =
        com.scanwhirl.app.ui.kit.SwProgress.show(this, getString(titleRes))

    override fun toast(res: Int, duration: Int) {
        Toast.makeText(this, res, duration).show()
    }

    override fun toast(message: CharSequence, duration: Int) {
        Toast.makeText(this, message, duration).show()
    }

    /** Test seam: records (action, document) just before the real handler runs. */
    private fun traceAction(action: String, doc: ScanDocument) {
        actionTraceForTests?.invoke(action, doc)
    }

    companion object {
        private const val ACTION_SAVE_PDF = "viewer_save_pdf"
        private const val REVIEW_INDEX_GRACE_MS = 4_000L
        private const val REVIEW_SNAPSHOT_ATTEMPTS = 3
        internal const val EXTRA_DOC_ID = "doc_id"
        private const val EXTRA_SAVED_REVIEW_ID = "saved_review_doc_id"
        private const val EXTRA_INSERT_PAGES = "insert_pages"
        private const val EXTRA_ORGANIZE = "organize"
    private const val EXTRA_ORGANIZE_PAGE = "organize_page"
    private const val EXTRA_ADJUST = "adjust"

        /**
         * Test seam: proves which document each panel action is about to act on. Null in
         * production, where every action runs its real handler.
         */
        @androidx.annotation.VisibleForTesting
        internal var actionTraceForTests: ((String, ScanDocument) -> Unit)? = null

        /** A8: the insert position and cache folder of a photo batch on the corner crop screen. */
        private const val KEY_PHOTO_INSERT_AT = "insert_photo_position"
        private const val KEY_PHOTO_COUNT = "insert_photo_count"
        private const val KEY_PHOTO_DIR = "insert_photo_dir"

        /** F5/W2: this viewer was opened right after an import; the first Back asks first. */
        private const val EXTRA_FRESH_IMPORT = "fresh_import"

        /** T44: the keep question and the "user acted on the import" state survive rotation. */
        private const val KEY_IMPORT_ASKED = "import_asked"
        private const val KEY_IMPORT_KEPT = "import_kept"
        private const val KEY_PENDING_DELETES = "pending_page_deletes"
        private const val KEY_DELETE_DEADLINE = "page_delete_deadline"
        /** DV: ticked page paths and selection mode survive configuration changes. */
        private const val KEY_SELECTED_PAGES = "selected_pages"

        fun intent(context: Context, docId: String): Intent =
            Intent(context, DocumentViewerActivity::class.java).putExtra(EXTRA_DOC_ID, docId)

        /** Use only after the ordinary Review transaction returned its committed document. */
        fun afterReviewSaveIntent(context: Context, docId: String): Intent =
            intent(context, docId).putExtra(EXTRA_SAVED_REVIEW_ID, docId)

        fun organizeIntent(
            context: Context,
            docId: String,
            adjust: Boolean = false,
            pageKey: String? = null
        ): Intent =
            intent(context, docId)
                .putExtra(EXTRA_ORGANIZE, true)
                .putExtra(EXTRA_ADJUST, adjust)
                .apply { if (pageKey != null) putExtra(EXTRA_ORGANIZE_PAGE, pageKey) }

        /** An import that just landed: Back offers Keep / Discard before anything is deleted. */
        fun intent(context: Context, docId: String, freshImport: Boolean): Intent =
            intent(context, docId).putExtra(EXTRA_FRESH_IMPORT, freshImport)

        /** Open Organize and immediately offer "Add pages from" (Insert pages tool). */
        fun insertIntent(context: Context, docId: String): Intent =
            intent(context, docId).putExtra(EXTRA_INSERT_PAGES, true)

        /** Insert pages tool: pick the target document first, then the source. */
        fun openInsertPicker(activity: android.app.Activity) {
            openPicker(activity, insert = true)
        }

        /** Organize pages tool: pick a document, then open its grid. */
        fun openOrganizePicker(activity: android.app.Activity) {
            openPicker(activity, insert = false)
        }

        private fun openPicker(activity: android.app.Activity, insert: Boolean) {
            if (activity !is androidx.appcompat.app.AppCompatActivity) return
            val all = runCatching { ScanRepository(activity).listDocuments() }.getOrDefault(emptyList())
            val docs = all.filter { !it.isLocked && !it.isVaulted }
            if (docs.isEmpty()) {
                val message = if (all.isEmpty()) R.string.empty_title else R.string.r3fit_no_page_tool_target
                Toast.makeText(activity, message, Toast.LENGTH_SHORT).show()
                return
            }
            FlowUtil.pickScan(activity, R.string.tool_pick_document, docs) { doc ->
                activity.startActivity(
                    if (insert) insertIntent(activity, doc.id) else organizeIntent(activity, doc.id)
                )
            }
        }
    }
}
