package com.scanwhirl.app.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.text.InputType
import android.text.method.TextKeyListener
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.scanwhirl.app.R
import com.scanwhirl.app.ScanWhirlApp
import com.scanwhirl.app.databinding.ActivityOcrEditorBinding
import com.scanwhirl.app.store.OcrIndexer
import com.scanwhirl.app.store.OcrReindex
import com.scanwhirl.app.store.ExportAuthorization
import com.scanwhirl.app.store.OcrTextEvents
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.ui.kit.SwHeader
import com.scanwhirl.app.ui.kit.SwNameField
import com.scanwhirl.app.ui.kit.SwSheet
import com.scanwhirl.app.ui.kit.SwStyle
import com.scanwhirl.app.ui.kit.SwToolStrip
import com.scanwhirl.app.util.ClipboardPrivacy
import com.scanwhirl.app.util.DownloadSaver
import com.scanwhirl.app.util.ExportNames
import com.scanwhirl.app.util.OcrCleanup
import com.scanwhirl.app.util.OcrEngine
import com.scanwhirl.app.util.OcrLanguage
import com.scanwhirl.app.util.OcrLanguageSettings
import com.scanwhirl.app.util.OutputNames
import com.scanwhirl.app.util.PageOrder
import com.scanwhirl.app.util.TextHistory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * P6 OCR Editor (§4.7). Edits OCR text page-by-page before copying, sharing
 * or saving. Replaces the old read-only `showOcrTextDialog` in `OcrFlow`.
 *
 * Inputs (one required):
 * - `EXTRA_DOC_ID` — doc-backed mode: reads/writes `repo.ocrDoc(id)`, per-page.
 * - `EXTRA_TEXT_PATH` — temp mode: reads a cache file, single page, saves via
 *   `DownloadSaver` as a `.txt` file.
 * - `EXTRA_TITLE` — temp mode: document title used for the exported `.txt` name.
 *
 * Dirty-state: any edit to the current page's text marks the activity dirty.
 * Back while dirty shows a Save/Discard/Cancel SwSheet.
 *
 * Rotation reuses immutable edits in a ViewModel. Android receives a token for
 * an encrypted checkpoint. A cold recreation queues its read behind any write;
 * an interrupted write is reported as unavailable and cannot trigger an export.
 */
class OcrEditorActivity : BaseActivity() {

    private lateinit var binding: ActivityOcrEditorBinding
    private lateinit var repo: ScanRepository

    /** Doc-backed mode: the document id. Null in temp mode. */
    private var docId: String? = null
    /** Temp mode: the document title for export file names. */
    private var docTitle: String? = null
    /** pageKey → current (possibly edited) text. */
    private val pageTexts = mutableMapOf<String, String>()
    /** pageKey → original text (for dirty detection). */
    private var originalTexts = mapOf<String, String>()

    private val draftRoot get() = File(noBackupFilesDir, "ocr-editor-drafts")
    private var checkpoint: Bundle? = null
    // Same-process rotations can reuse immutable strings without waiting for disk.
    class DraftRotation : androidx.lifecycle.ViewModel() {
        var id: String? = null
        var owner: String? = null
        var changes = emptyMap<String, Pair<String, String>>()
    }
    private val rotation by lazy { androidx.lifecycle.ViewModelProvider(this)[DraftRotation::class.java] }
    private var restoringState: Bundle? = null
    private var deferredGrant: Boolean? = null

    private fun discardDraft(token: Bundle?) {
        if (token == null) return
        val root = draftRoot
        DRAFT_IO.execute { OcrEditCheckpoint.discard(root, token) }
    }
    private data class PreparedDraft(val base: Map<String, String>, val edits: Map<String, String>, val token: Bundle)
    private var preparedDraft: PreparedDraft? = null
    private var draftWorkerBusy = false
    private var disposedDrafts = false
    private val draftHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val prepareDraft = Runnable {
        if (!draftWorkerBusy && !disposedDrafts && !rereading && !isFinishing) {
            val hasLargeEdit = pageTexts.entries.asSequence()
                .filter { it.value != originalTexts[it.key].orEmpty() }
                .sumOf { it.value.length.toLong() + originalTexts[it.key].orEmpty().length } > 4096L
            if (hasLargeEdit && preparedDraft?.let { it.base == originalTexts && it.edits == pageTexts } != true) {
                val base = originalTexts
                val edits = pageTexts.toMap()
                val owner = draftOwner()
                val root = draftRoot
                draftWorkerBusy = true
                DRAFT_IO.execute {
                    val token = try { OcrEditCheckpoint.save(root, owner, base, edits) } catch (_: Exception) { null }
                    draftHandler.post {
                        draftWorkerBusy = false
                        if (!disposedDrafts && !isFinishing && !rereading && base == originalTexts && edits == pageTexts && token != null) {
                            discardDraft(preparedDraft?.token)
                            preparedDraft = PreparedDraft(base, edits, token)
                        } else {
                            discardDraft(token)
                            if (!disposedDrafts && (base != originalTexts || edits != pageTexts)) queueDraft()
                        }
                    }
                }
            }
        }
    }

    private fun queueDraft() {
        draftHandler.removeCallbacks(prepareDraft)
        if (!isDirty) {
            // Prepared scratch is ours. A previously handed-off state token remains valid
            // until superseded by onSaveInstanceState (or the Activity actually finishes).
            discardDraft(preparedDraft?.token)
            preparedDraft = null
        } else if (!disposedDrafts) draftHandler.postDelayed(prepareDraft, 450L)
    }

    private fun draftOwner() = docId?.let { "document:$it" }
        ?: "temporary:" + intent.getStringExtra(EXTRA_TEXT_PATH).orEmpty()

    private var currentPageKey: String = ""
    private var isDirty: Boolean = false
    private var cacheFileToDelete: File? = null
    /**
     * D9-1: pages whose stored text changed under this session while the person had edited
     * them. Held until the person chooses (never replaced silently) — key -> new stored text.
     */
    private val pendingNewText = linkedMapOf<String, String>()
    private var newTextSheet: com.scanwhirl.app.ui.kit.SwSheet? = null
    /** M06: pages with no stored text entry ("not read"), as opposed to read-but-empty. */
    private val unreadKeys = linkedSetOf<String>()
    /** Why pages are unread, from the last indexing pass: [PROBLEM_UNAVAILABLE] / [PROBLEM_FAILED]. */
    private var readProblem: String? = null
    private var retrying = false
    private var rereading = false
    /** Per-page undo/redo history. */
    private val pageHistories = mutableMapOf<String, TextHistory>()
    /** Suppresses recording while the activity sets text programmatically. */
    private var applyingHistory = false
    private var saving = false
    /** Test seam: temp-text writes started on this instance (a count, never user text). */
    internal var textWriteStartsForTest: Int = 0
        private set
    /**
     * The file name of the last confirmed Save .txt. A failed write leaves the Retry banner on
     * screen; Retry must retry that same file, not open the name sheet again.
     */
    private var retryTextExport: (() -> Unit)? = null
    /** v2 UI: 08_text_ocr — Text is the default pane; Page shows the scan. */
    private var pageMode = false
    /**
     * W5: the screen opens read-first. [editing] is the explicit edit mode; read mode
     * keeps the text selectable but not typeable, so recognised text is never changed
     * by an accidental tap or cursor.
     */
    private var editing = false
    /** R1: the standard header (Read text + doc-name subtitle + labelled More). */
    private var header: SwHeader? = null

    private lateinit var editText: EditText
    private lateinit var wordCount: TextView
    private lateinit var chipGroup: ChipGroup
    private lateinit var btnUndo: MaterialButton
    private lateinit var btnRedo: MaterialButton

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityOcrEditorBinding.inflate(layoutInflater)
        setContentView(binding.root)
        // EditText normally freezes its full contents independently of our state bundle.
        binding.editText.isSaveEnabled = false

        // Edge-to-edge: let the system insets (nav bar, IME) be applied to the
        // root view so content never lands under the gesture bar or keyboard.
        binding.root.applySystemBarsPadding()
        // UX-L4-02: one short footer line at 100 %, real reflow when text grows.
        binding.ocrFootNote.maxLines = if (resources.configuration.fontScale > 1.05f) 3 else 1
        // R1 chrome: the text card, the segment track and the two status strips use kit paint.
        binding.ocrCard.background = SwStyle.card(this)
        binding.ocrModeSegment.background = SwStyle.rounded(
            this,
            SwStyle.color(this, R.color.tok_surface_2),
            SwStyle.RADIUS_CONTROL_DP,
            stroke = SwStyle.color(this, R.color.tok_line)
        )
        binding.ocrStatus.background = SwStyle.rounded(
            this, SwStyle.color(this, R.color.tok_surface_2), SwStyle.RADIUS_CONTROL_DP
        )
        binding.ocrTxtFailure.background = SwStyle.rounded(
            this, SwStyle.color(this, R.color.tok_surface_2), SwStyle.RADIUS_CONTROL_DP
        )
        // R1: ONE full-width primary "Save .txt".
        binding.btnSave.background = SwStyle.commitBackground(this)
        binding.btnSave.setTextColor(
            ContextCompat.getColorStateList(this, R.color.sel_kit_primary_text)
        )
        binding.btnSave.typeface = com.scanwhirl.app.ui.kit.SwType.bold(this)
        binding.btnSave.isFocusable = true
        SwStyle.asButton(binding.btnSave)
        // N1: opening the text screen is reading, not typing: no keyboard, top of the page.
        window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN)

        repo = ScanRepository(this)

        val intent = intent
        docId = intent.getStringExtra(EXTRA_DOC_ID)
        // #13 (audit): decide capture policy from the record before any text renders.
        com.scanwhirl.app.util.SecureView.applyForDocumentId(this, window, docId)
        // M06 (found on device): doc mode never received a title, so every
        // document's text export was named "Document.txt".
        docTitle = intent.getStringExtra(EXTRA_TITLE)
            ?: docId?.let { id -> repo.getDocument(id)?.name }
        val textPath = intent.getStringExtra(EXTRA_TEXT_PATH)

        readProblem = savedInstanceState?.getString(STATE_PROBLEM, null)
            ?: intent.getStringExtra(EXTRA_READ_PROBLEM)

        // Originals are always (re)loaded from the repo/file so dirty detection
        // works against the true baseline and every page is present. On
        // recreation, the bundle's dirty pages and current page key go on top.
        if (docId != null) {
            // C2 item 2: a direct launch with a locked or Vaulted document id must refuse
            // before any page text or image is loaded. The viewer's own preview is not a
            // reason to expose the stored OCR of a private document here.
            val doc = runCatching { repo.getDocument(docId!!) }.getOrNull()
            if (doc != null && (doc.isLocked || doc.isVaulted)) {
                Toast.makeText(this, R.string.locked_edit_refused, Toast.LENGTH_LONG).show()
                finish()
                return
            }
            // A missing/unloadable document keeps the old behaviour: loadDocOcr still shows
            // whatever stored text exists (an OCR-only folder is a valid legacy case), and
            // save reports the honest failure. There is no private page image or text to hide.
            loadDocOcr(docId!!)
        } else if (textPath != null) {
            loadTempOcr(textPath)
        } else {
            finish()
            return
        }
        checkpoint = savedInstanceState?.getBundle(OcrEditCheckpoint.STATE)
        val token = checkpoint
        if (token != null && savedInstanceState != null) {
            val owner = draftOwner()
            if (rotation.id != null && rotation.id == token.getString("id") && rotation.owner == owner) {
                finishLoading(savedInstanceState, rotation.changes)
                return
            }
            restoringState = savedInstanceState
            if (savedInstanceState.containsKey(STATE_GRANT)) deferredGrant = savedInstanceState.getBoolean(STATE_GRANT)
            binding.root.visibility = View.INVISIBLE
            val loading = android.widget.ProgressBar(this).apply {
                contentDescription = getString(R.string.review_page_loading)
            }
            val content = findViewById<android.widget.FrameLayout>(android.R.id.content)
            content.addView(loading, android.widget.FrameLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                android.view.Gravity.CENTER
            ))
            val backWhileLoading = object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    // Resolve dirty state first so Back cannot silently discard a correction.
                    goBackAfterLoad = true
                }
            }
            onBackPressedDispatcher.addCallback(this, backWhileLoading)
            val root = draftRoot
            DRAFT_IO.execute {
                val changes = try { OcrEditCheckpoint.restore(root, owner, token) } catch (_: Exception) { null }
                draftHandler.post {
                    if (!disposedDrafts && !isFinishing) {
                        restoringState = null
                        backWhileLoading.remove()
                        content.removeView(loading)
                        finishLoading(savedInstanceState, changes)
                        if (isFinishing) return@post
                        binding.root.visibility = View.VISIBLE
                        deferredGrant?.let { handleGrant(it) }
                        deferredGrant = null
                        if (goBackAfterLoad && !isFinishing) back()
                    }
                }
            }
            return
        }
        finishLoading(savedInstanceState, null)
    }

    private var goBackAfterLoad = false

    private fun finishLoading(savedInstanceState: Bundle?, restored: Map<String, Pair<String, String>>?) {
        var lostDraft = savedInstanceState?.getBoolean(STATE_DRAFT_MISSING) == true
        savedInstanceState?.let { state ->
            checkpoint?.let {
                try {
                    // A moved or deleted document must not reappear from a previous edit checkpoint.
                    val visible = docId?.let { repo.getDocument(it) }
                    if (docId != null && (visible == null || visible.isLocked || visible.isVaulted)) {
                        finish()
                        return
                    }
                    val changes = requireNotNull(restored)
                    originalTexts = originalTexts + changes.mapValues { it.value.first }
                    changes.forEach { (key, change) -> pageTexts[key] = change.second }
                } catch (_: Exception) {
                    lostDraft = true
                }
            } ?: run {
                // Accept state saved by the previous app version, but never write it again.
                val legacy = state.getBundle("dirtyPages")
                val baseline = state.getBundle(STATE_BASELINE)
                legacy?.keySet()?.forEach { key ->
                    baseline?.getString(key)?.let { originalTexts = originalTexts + (key to it) }
                    pageTexts[key] = legacy.getString(key).orEmpty()
                }
            }
            state.getString("currentPageKey")?.takeIf { it in pageTexts }?.let { currentPageKey = it }
        }

        // Recompute dirty from restored state.
        isDirty = pageTexts.any { (k, v) -> v != (originalTexts[k] ?: "") }

        // B2: a storage answer may be re-delivered after a rotation. Rebuild the export from
        // the token (kind + file name only); the text itself comes from the restored pageTexts,
        // never from the Bundle. This keeps secrets out of saved state.
        if (lostDraft) Toast.makeText(this, R.string.ocr_draft_unavailable, Toast.LENGTH_LONG).show()
        PendingSaveAction.restore(
            savedInstanceState.takeUnless { lostDraft },
            ACTION_TEMP_TXT, ACTION_TEMP_TXT_FINISH, ACTION_TEMP_TXT_ALL,
            ACTION_DOC_TXT_RETRY, ACTION_DOC_TXT_RETRY_FINISH
        )?.let { (kind, fileName) ->
            pendingKind = kind
            pendingTarget = fileName
            when (kind) {
                ACTION_TEMP_TXT, ACTION_TEMP_TXT_FINISH, ACTION_TEMP_TXT_ALL -> {
                    // The answer is already in hand: go straight to the write, never through
                    // exportText's gate again (the OS grant need not be visible to this instance).
                    val finishAfterSave = kind == ACTION_TEMP_TXT_FINISH
                    pendingExport = {
                        val text = if (kind == ACTION_TEMP_TXT_ALL) {
                            renderAllPages()
                        } else {
                            pageTexts[currentPageKey] ?: ""
                        }
                        performTextExport(text, fileName) {
                            originalTexts = pageTexts.toMap()
                            isDirty = false
                            updateWordCount()
                            if (finishAfterSave) finish()
                        }
                    }
                }
                else -> {
                    // The document text was already stored before the permission was asked.
                    saving = true
                    pendingExport = {
                        writeDocumentTxt(fileName, kind == ACTION_DOC_TXT_RETRY_FINISH, retried = true)
                    }
                    pendingDenied = {
                        showTxtFailure()
                        finishSaveAttempt()
                    }
                }
            }
        }

        setupToolbar()
        binding.pageTabsScroll.addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
            if (right - left != oldRight - oldLeft) fitShortPageRail()
        }
        setupPageTabs()
        setupEditText()
        setupActionBar()
        // W5: opening the text screen is reading, not typing.
        setEditing(false)
        // One short line normally; at large text a second line is better than clipping.
        if (resources.configuration.fontScale > 1.5f) binding.ocrFootNote.maxLines = 2
        binding.btnOcrRetry.setOnClickListener { retryReading() }
        showPage(currentPageKey)
        // D9-1: agree with the store before the screen is used (a re-read may have finished
        // while this screen was in the back stack or across a rotation).
        syncWithStore()
        // D9-1: from now on the screen follows the stored text (a re-read, a tool or a retry
        // may finish while this screen is open).
        watchStoreChanges()

        // Dirty-state back handling. In read mode with no edits, Back leaves the screen.
        onBackPressedDispatcher.addCallback(
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    back()
                }
            }
        )
    }

    override fun onResume() {
        super.onResume()
        rotation.changes = emptyMap()
        rotation.id = null
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        restoringState?.let { state ->
            outState.putBundle(OcrEditCheckpoint.STATE, checkpoint)
            outState.putString("currentPageKey", state.getString("currentPageKey"))
            outState.putString(STATE_PROBLEM, readProblem)
            PendingSaveAction.restore(state, ACTION_TEMP_TXT, ACTION_TEMP_TXT_FINISH, ACTION_TEMP_TXT_ALL,
                ACTION_DOC_TXT_RETRY, ACTION_DOC_TXT_RETRY_FINISH)?.let { (kind, file) ->
                PendingSaveAction.save(outState, kind, file)
            }
            deferredGrant?.let { outState.putBoolean(STATE_GRANT, it) }
            return
        }
        // B2: persist only the operation token, before the rereading early return below.
        PendingSaveAction.save(outState, pendingKind, pendingTarget)
        outState.putString("currentPageKey", currentPageKey)
        // The person explicitly confirmed replacing OCR corrections. During our own
        // re-read/recreate, NEVER persist the old text baseline into the new screen:
        // it would be restored on top of the Devanagari result just written to disk.
        // For ordinary rotations (rereading == false), preserve unsaved user edits.
        if (rereading) {
            outState.putString(STATE_PROBLEM, readProblem)
            return
        }
        try {
            draftHandler.removeCallbacks(prepareDraft)
            val staged = preparedDraft
            val matches = staged != null && staged.base == originalTexts && staged.edits == pageTexts
            val base = originalTexts
            val edits = pageTexts.filter { (k, v) -> v != base[k].orEmpty() }
            val owner = draftOwner()
            val fresh = when {
                matches -> staged?.token
                edits.isEmpty() -> null
                else -> OcrEditCheckpoint.reserve().also { token ->
                    val root = draftRoot
                    DRAFT_IO.execute {
                        // An unpublished sidecar is treated as an unavailable draft on cold restore.
                        try { OcrEditCheckpoint.save(root, owner, base, edits, token) }
                        catch (_: Exception) { OcrEditCheckpoint.discard(root, token) }
                    }
                }
            }
            rotation.id = fresh?.getString("id")
            rotation.owner = owner
            rotation.changes = edits.mapValues { (key, value) -> base[key].orEmpty() to value }
            if (!matches) discardDraft(staged?.token)
            preparedDraft = null
            fresh?.let { outState.putBundle(OcrEditCheckpoint.STATE, it) }
            discardDraft(checkpoint)
            checkpoint = fresh
        } catch (_: Exception) {
            // Never replay a stale export or pretend edits survived a full disk.
            outState.putBoolean(STATE_DRAFT_MISSING, true)
        }
        outState.putString(STATE_PROBLEM, readProblem)
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.menu_ocr_editor, menu)
        // UX-L4-02: one all-pages scope, and only where there is more than one page.
        menu.findItem(R.id.ux130_l4_all_pages)?.isVisible = pageTexts.size > 1
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean = when (item.itemId) {
        R.id.ocr_copy_all -> { copyAllPages(); true }
        R.id.ocr_share_all -> { shareAllPages(); true }
        R.id.ocr_save_txt -> { saveAllAsTxt(); true }
        // VQA V107: the plain-language distinction lives behind overflow. Nothing is added
        // to the visible 62-word screen, so the word-budget and 320 dp text-fit gates hold.
        R.id.ocrAboutReading -> { showAboutReading(); true }
        else -> super.onOptionsItemSelected(item)
    }

    private fun showAboutReading() {
        SwSheet.builder(this)
            .setTitle(R.string.w5e_ocr_about_title)
            .setMessage(
                listOf(
                    R.string.w5e_ocr_about_p1,
                    R.string.w5e_ocr_about_p2,
                    R.string.w5e_ocr_about_p3
                ).joinToString("\n\n") { getString(it) }
            )
            .setPrimary(R.string.sheet_got_it)
            .build()
            .show()
    }

    // ------------------------------------------------------------------
    // Loading
    // ------------------------------------------------------------------

    /**
     * M06: every page of the document gets a tab. A page with stored text
     * (possibly empty: read, nothing recognised) shows it. A page with no stored
     * entry was *not read* (failed, unavailable or not yet). It is shown as such,
     * never as an ordinary empty page, and it is never written back as "" unless the
     * person types into it.
     */
    private fun loadDocOcr(id: String) {
        val texts = repo.ocrDoc(id)
        val pageKeys = repo.getDocument(id)?.pageFiles?.map { it.name } ?: emptyList()
        val keys = (pageKeys + texts.keys).distinct().sortedWith(PageOrder.keyComparator)
            .ifEmpty { listOf("page_000.jpg") }
        unreadKeys.clear()
        unreadKeys.addAll(keys.filter { it !in texts })
        originalTexts = keys.associateWith { texts[it] ?: "" }
        pageTexts.clear()
        pageTexts.putAll(originalTexts)
        currentPageKey = keys.first()
    }

    private fun loadTempOcr(path: String) {
        val file = File(path)
        val text = if (file.exists()) file.readText() else ""
        cacheFileToDelete = file
        pageTexts["temp"] = text
        originalTexts = mapOf("temp" to text)
        currentPageKey = "temp"
    }

    // ------------------------------------------------------------------
    // D9-1: follow the stored text
    // ------------------------------------------------------------------

    /** Reloads the stored text when a re-read, a tool or a retry changes it while open. */
    private fun watchStoreChanges() {
        if (docId == null) return
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                OcrTextEvents.revision.collect { syncWithStore() }
            }
        }
    }

    /**
     * D9-1: makes the screen agree with the store.
     *
     * Pages the person has not edited in this session take the stored text (a re-read that
     * finished elsewhere must show up here, never the old text). Pages they DID edit are never
     * replaced silently: the new text is held in [pendingNewText] and they are asked.
     */
    private fun syncWithStore() {
        val id = docId ?: return
        if (saving || rereading || retrying || isFinishing) return
        val stored = runCatching { repo.ocrDoc(id) }.getOrNull() ?: return
        val doc = runCatching { repo.getDocument(id) }.getOrNull()
        val keys = (
            (doc?.pageFiles?.map { it.name } ?: emptyList()) + stored.keys + pageTexts.keys
            ).distinct().sortedWith(PageOrder.keyComparator).ifEmpty { listOf("page_000.jpg") }

        var currentPageChanged = false
        for (key in keys) {
            val fresh = stored[key] ?: continue
            val loaded = originalTexts[key] ?: ""
            val current = pageTexts[key] ?: ""
            when {
                // The store did not change for this page.
                fresh == loaded -> Unit
                // Already showing the new text (e.g. after a rotation): just re-baseline it.
                current == fresh -> originalTexts = originalTexts + (key to fresh)
                // Not edited here: take the newly stored text.
                current == loaded -> {
                    originalTexts = originalTexts + (key to fresh)
                    pageTexts[key] = fresh
                    unreadKeys.remove(key)
                    if (key == currentPageKey) currentPageChanged = true
                }
                // Edited here: never replace without asking.
                else -> pendingNewText[key] = fresh
            }
        }
        // A page the store now has is readable again, whatever the last pass said.
        unreadKeys.retainAll { it !in stored }
        if (currentPageChanged) {
            pageHistories.remove(currentPageKey)
            applyingHistory = true
            editText.setText(pageTexts[currentPageKey] ?: "")
            editText.setSelection(0)
            applyingHistory = false
        }
        setupPageTabs()
        recomputeDirty()
        updateWordCount()
        updateStatus()
        updateSubtitle()
        askAboutNewText()
    }

    /** D9-1: the person edited pages that were read again. Ask before replacing anything. */
    private fun askAboutNewText() {
        if (pendingNewText.isEmpty() || isFinishing) return
        if (newTextSheet?.isShowing == true) return
        val keys = pendingNewText.keys.sortedWith(PageOrder.keyComparator)
        val pages = keys.joinToString(", ") { pageNumberOf(it).toString() }
        val sheet = com.scanwhirl.app.ui.kit.SwSheet.builder(this)
            .setTitle(R.string.ocr_g1text_new_text_title)
            .setMessage(getString(R.string.ocr_g1text_new_text_msg, pages))
            .setPrimary(R.string.ocr_g1text_use_new) { adoptNewText(keys) }
            .setSecondary(R.string.ocr_g1text_keep_mine) { keepEditedText(keys) }
            .build()
        newTextSheet = sheet
        sheet.show()
    }

    /** The person chose the newly read text: their in-session edit is replaced, by consent. */
    private fun adoptNewText(keys: List<String>) {
        newTextSheet = null
        var currentPageChanged = false
        for (key in keys) {
            val fresh = pendingNewText.remove(key) ?: continue
            originalTexts = originalTexts + (key to fresh)
            pageTexts[key] = fresh
            pageHistories.remove(key)
            unreadKeys.remove(key)
            if (key == currentPageKey) currentPageChanged = true
        }
        if (currentPageChanged) {
            applyingHistory = true
            editText.setText(pageTexts[currentPageKey] ?: "")
            editText.setSelection(0)
            applyingHistory = false
        }
        setupPageTabs()
        recomputeDirty()
        updateWordCount()
        updateStatus()
        updateSubtitle()
    }

    /**
     * The person kept their edit. The store text is acknowledged as the new baseline, so
     * "Save edits" writes their text once — they have just said they want it.
     */
    private fun keepEditedText(keys: List<String>) {
        newTextSheet = null
        for (key in keys) {
            val fresh = pendingNewText.remove(key) ?: continue
            originalTexts = originalTexts + (key to fresh)
        }
        recomputeDirty()
        updateWordCount()
        updateStatus()
        updateSubtitle()
    }

    // ------------------------------------------------------------------
    // UI setup
    // ------------------------------------------------------------------

    /** R1: standard header — "Read text", the document name, a labelled More action. */
    private fun setupToolbar() {
        val built = SwHeader.build(
            context = this,
            title = getString(R.string.ed14_read_text),
            subtitle = docTitle,
            onBack = { back() },
            actions = listOf(
                SwHeader.Action(R.drawable.ic_sw_more, getString(R.string.more)) { showMoreSheet() }
            )
        )
        binding.headerHost.addView(
            built,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            )
        )
        header = built
    }

    /** Back has one route: finish editing first, then ask about unsaved corrections. */
    private fun back() {
        when {
            editing && !isDirty -> setEditing(false)
            isDirty -> showUnsavedConfirm()
            else -> finish()
        }
    }

    /** R1: the header's labelled More action (About reading text / All pages). */
    private fun showMoreSheet() {
        SwSheet.builder(this)
            .setTitle(R.string.more)
            .setOptions(
                buildList {
                    add(getString(R.string.w5e_ocr_about_title))
                    if (pageTexts.size > 1) add(getString(R.string.ux130_l4_all_pages))
                }
            ) { which, _ ->
                if (which == 0) showAboutReading() else showAllPagesSheet()
            }
            .setSecondary(android.R.string.cancel)
            .build()
            .show()
    }

    private fun showAllPagesSheet() {
        if (pageTexts.size <= 1) {
            Toast.makeText(this, R.string.ed14_one_page, Toast.LENGTH_SHORT).show()
            return
        }
        SwSheet.builder(this)
            .setTitle(R.string.ux130_l4_all_pages)
            .setOptions(
                listOf(
                    getString(R.string.ocr_copy_all),
                    getString(R.string.ocr_share_all),
                    getString(R.string.ux130_l4_save_as_txt)
                )
            ) { which, _ ->
                when (which) {
                    0 -> copyAllPages()
                    1 -> shareAllPages()
                    else -> saveCurrent()
                }
            }
            .setSecondary(android.R.string.cancel)
            .build()
            .show()
    }

    /** v2 UI: 08_text_ocr — the language chip beside the Page/Text switch. */
    private fun addLanguageChip() {
        val chip = com.scanwhirl.app.ui.kit.SwChip(this).apply {
            id = R.id.ocrLangChip
            bind(
                R.drawable.ic_sym_language,
                getString(languageLabel(OcrLanguageSettings.get(this@OcrEditorActivity)))
            )
            // L2: the chip is now the OCR language switch (English / English + हिंदी / हिंदी).
            isClickable = true
            isFocusable = true
            setOnClickListener { showLanguageSheet() }
        }
        // S1-3: 1.3.0 kept 8.7 dp of end inset; the J5 reflow squeezed the label's
        // right edge onto the chip's hairline. Give the chip a real end inset and its
        // measured intrinsic width so the host cannot compress the label.
        val d = resources.displayMetrics.density
        val inset = (12 * d).toInt()
        chip.setPadding(inset, chip.paddingTop, inset, chip.paddingBottom)
        chip.measure(
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        chip.minimumWidth = chip.measuredWidth
        binding.ocrLangHost.addView(
            chip,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
        // S1-3: at 2.0 the Page/Text pair and the language chip cannot share one row;
        // put the chip on its own row under the pair instead of clipping it.
        if (resources.configuration.fontScale >= 1.6f) {
            binding.ocrSegmentRow.orientation = LinearLayout.VERTICAL
            val segment = binding.ocrSegmentRow.getChildAt(0)
            (segment.layoutParams as? LinearLayout.LayoutParams)?.let {
                it.width = LinearLayout.LayoutParams.MATCH_PARENT
                it.height = LinearLayout.LayoutParams.WRAP_CONTENT
                it.weight = 0f
                segment.layoutParams = it
            }
            (binding.ocrLangHost.layoutParams as? LinearLayout.LayoutParams)?.let {
                it.width = LinearLayout.LayoutParams.MATCH_PARENT
                it.height = LinearLayout.LayoutParams.WRAP_CONTENT
                it.topMargin = (8 * d).toInt()
                binding.ocrLangHost.layoutParams = it
            }
            binding.ocrLangHost.gravity = android.view.Gravity.END
        }
        com.scanwhirl.app.ui.A11yTargets.fixChip(chip)
    }

    private fun languageLabel(language: OcrLanguage): Int = when (language) {
        OcrLanguage.ENGLISH -> R.string.ocr_lang_english
        OcrLanguage.ENGLISH_HINDI -> R.string.ocr_lang_english_hindi
        OcrLanguage.HINDI -> R.string.ocr_lang_hindi
    }

    /** v2 UI: 08_text_ocr — pick the language; a doc-backed page is read again in it. */
    private fun showLanguageSheet() {
        if (rereading) return
        val languages = listOf(OcrLanguage.ENGLISH, OcrLanguage.ENGLISH_HINDI, OcrLanguage.HINDI)
        com.scanwhirl.app.ui.kit.SwSheet.builder(this)
            .setTitle(R.string.ocr_lang_title)
            .setMessage(R.string.ocr_lang_note)
            .setOptions(
                languages.map { getString(languageLabel(it)) },
                checked = languages.indexOf(OcrLanguageSettings.get(this))
            ) { which, _ ->
                onLanguagePicked(languages[which.coerceIn(0, languages.lastIndex)])
            }
            .setSecondary(android.R.string.cancel)
            .build()
            .show()
    }

    private fun onLanguagePicked(language: OcrLanguage) {
        val id = docId
        if (id == null) {
            OcrLanguageSettings.set(this, language)
            Toast.makeText(this, R.string.ocr_lang_saved, Toast.LENGTH_SHORT).show()
            recreate()
            return
        }
        // W5: reading again replaces stored text, so it never happens silently:
        // the person confirms that corrections will be replaced.
        com.scanwhirl.app.ui.kit.SwSheet.builder(this)
            .setTitle(R.string.ocr_w5_reread_title)
            .setMessage(R.string.ocr_w5_reread_msg)
            .setPrimary(R.string.ocr_w5_reread_confirm) { reReadDocument(id, language) }
            .setSecondary(android.R.string.cancel) { }
            .build()
            .show()
    }

    /** W5: the confirmed re-read; drops unsaved edits only after the person agreed. */
    private fun reReadDocument(id: String, language: OcrLanguage) {
        if (rereading) return
        rereading = true
        OcrLanguageSettings.set(this, language)
        // The confirmation replaces unsaved edits, so drop them before recreation
        // instead of restoring them on top of the freshly recognised text.
        setEditing(false)
        // F-01: the screen recreates when the re-read ends and carries no unsaved text
        // across it, so nothing may accept new edits while it runs.
        setRereadLock(true)
        pageTexts.clear()
        pageTexts.putAll(originalTexts)
        isDirty = false
        pageHistories.clear()
        Toast.makeText(this, R.string.ocr_lang_reading, Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            try {
                OcrReindex(repo).reRecognise(id, language, replaceCorrections = true)
                readProblem = PROBLEM_FAILED // Only displayed if a page remains unread.
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val unavailable = OcrEngine.isUnavailable(e)
                readProblem = if (unavailable) PROBLEM_UNAVAILABLE else PROBLEM_FAILED
                Toast.makeText(
                    this@OcrEditorActivity,
                    if (unavailable) getString(R.string.ocr_unavailable_toast)
                    else getString(R.string.ocr_lang_failed, V2vFailureCopy.message(this@OcrEditorActivity, e)),
                    Toast.LENGTH_LONG
                ).show()
            }
            recreate()
        }
    }

    private var fullShortRailWidth = 0

    private fun fitShortPageRail() {
        if (fullShortRailWidth <= 0) return
        val rail = binding.pageTabsScroll
        val width = rail.width - rail.paddingLeft - rail.paddingRight
        val compact = width > 0 && fullShortRailWidth > width
        for (index in 0 until chipGroup.childCount) {
            val chip = chipGroup.getChildAt(index) as Chip
            val key = chip.tag as String
            val label = if (compact) {
                pageNumberOf(key).toString() + if (key in unreadKeys) " !" else ""
            } else chip.contentDescription
            if (chip.text != label) chip.text = label
        }
    }

    private fun setupPageTabs() {
        fullShortRailWidth = 0
        chipGroup = binding.pageTabs
        chipGroup.removeAllViews()
        chipGroup.isSingleSelection = true
        chipGroup.isSelectionRequired = true
        val gap = com.scanwhirl.app.ui.kit.SwStyle.dp(this, 8f)
        chipGroup.setChipSpacingHorizontal(gap)
        chipGroup.setChipSpacingVertical(com.scanwhirl.app.ui.kit.SwStyle.dp(this, 4f))

        if (pageTexts.size <= 1) {
            chipGroup.visibility = View.GONE
            return
        }
        chipGroup.visibility = View.VISIBLE
        // S2 (round 4): the checked tab was a flat white pill over outlined peers, so ON looked
        // OFF. Use the Page/Text segment treatment: pale-cyan fill, accent outline and text.
        val cyan = com.scanwhirl.app.ui.kit.SwStyle.color(this, R.color.cyan_primary)
        val soft = com.scanwhirl.app.ui.kit.SwStyle.color(this, R.color.sw_cyan_soft)
        val hair = com.scanwhirl.app.ui.kit.SwStyle.color(this, R.color.sw_cyan_hair)
        val ink = com.scanwhirl.app.ui.kit.SwStyle.color(this, R.color.text_hologram_hi)
        val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
        val fillStates = android.content.res.ColorStateList(states,
            intArrayOf(soft, android.graphics.Color.TRANSPARENT))
        val strokeStates = android.content.res.ColorStateList(states, intArrayOf(cyan, hair))
        val textStates = android.content.res.ColorStateList(states, intArrayOf(cyan, ink))
        val strokePx = com.scanwhirl.app.ui.kit.SwStyle.dp(this, 1f).toFloat()
        // 1.3.1 fontcap: 130 % is the highest scale this release renders; use the compact
        // page tabs there (full "Page 1 · not read" chips wrap and get cut at 320 dp).
        val compact = resources.configuration.fontScale >= 1.3f

        for (key in pageTexts.keys.sortedWith(PageOrder.keyComparator)) {
            val full = if (key in unreadKeys) {
                getString(R.string.ocr_page_label_unread, pageNumberOf(key))
            } else {
                pageLabel(key)
            }
            val chip = Chip(this).apply {
                // A compact tab keeps a visible not-read marker ("1 !"), not only the
                // contentDescription (acceptance round-2 S3).
                text = if (compact) {
                    pageNumberOf(key).toString() + if (key in unreadKeys) " !" else ""
                } else full
                contentDescription = full
                tag = key
                setCheckable(true)
                isChecked = (key == currentPageKey)
                chipBackgroundColor = fillStates
                setChipStrokeColor(strokeStates)
                chipStrokeWidth = strokePx
                setTextColor(textStates)
                setOnClickListener { showPage(key) }
            }
            chipGroup.addView(chip)
        }

        // Keep the one-tap rail. Only shorten a three-page modern rail whose actual
        // localized chips exceed its viewport; other lengths keep their existing scroll.
        if (!compact && resources.configuration.screenWidthDp >= 400 && chipGroup.childCount == 3) {
            val free = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            fullShortRailWidth = chipGroup.paddingLeft + chipGroup.paddingRight + 2 * gap
            for (index in 0 until chipGroup.childCount) {
                val chip = chipGroup.getChildAt(index)
                chip.measure(free, free)
                fullShortRailWidth += chip.measuredWidth
            }
            fitShortPageRail()
        }
    }

    private fun setupEditText() {
        editText = binding.editText
        var typingOld: String = ""
        editText.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {
                if (!applyingHistory) typingOld = s?.toString() ?: ""
            }
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                if (applyingHistory) return
                val current = s?.toString() ?: ""
                pageTexts[currentPageKey] = current
                val history = pageHistories[currentPageKey] ?: TextHistory().also {
                    pageHistories[currentPageKey] = it
                }
                history.record(typingOld, current, TextHistory.Kind.TYPING)
                if (editing && resources.configuration.fontScale > 1.3f) revealEditorCaret()
                typingOld = current
                recomputeDirty()
                updateWordCount()
                updateUndoRedoState()
                updateActionAvailability()
            }
        })
    }

    private fun recomputeDirty() {
        isDirty = pageTexts.any { (k, v) -> v != (originalTexts[k] ?: "") }
        queueDraft()
        updateFootnote()
    }

    /** v2 UI: 08_text_ocr — the three text fixes live in one sheet. */
    private fun showTidySheet() {
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val sheet = com.scanwhirl.app.ui.kit.SwSheet.builder(this)
            .setTitle(R.string.ocr_tidy_text)
            .setContent(body)
            .setSecondary(R.string.sheet_cancel)
            .build()
        val rowId = intArrayOf(R.id.ocrTidyJoin, R.id.ocrTidySpaces, R.id.ocrTidyGaps)
        val icons = intArrayOf(
            R.drawable.ic_sym_notes_lines, R.drawable.ic_sym_format_list_numbered,
            R.drawable.ic_sym_compress
        )
        val titles = intArrayOf(
            R.string.ocr_join_lines, R.string.ocr_fix_spaces, R.string.ocr_remove_gaps
        )
        val descriptions = intArrayOf(
            R.string.ocr_join_lines_desc, R.string.ocr_fix_spaces_desc, R.string.ocr_remove_gaps_desc
        )
        val actions = listOf<((String) -> String)>(
            { OcrCleanup.joinLines(it) }, { OcrCleanup.fixSpaces(it) }, { OcrCleanup.removeGaps(it) }
        )
        for (i in 0..2) {
            val row = LinearLayout(this).apply {
                id = rowId[i]
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                isClickable = true
                isFocusable = true
                minimumHeight = com.scanwhirl.app.ui.kit.SwStyle.dp(this@OcrEditorActivity, 56f)
                setPadding(0, com.scanwhirl.app.ui.kit.SwStyle.dp(this@OcrEditorActivity, 8f), 0,
                    com.scanwhirl.app.ui.kit.SwStyle.dp(this@OcrEditorActivity, 8f))
                setOnClickListener {
                    applyCleanup(actions[i])
                    sheet.dismiss()
                }
            }
            row.addView(
                android.widget.ImageView(this).apply {
                    setImageResource(icons[i])
                    imageTintList = android.content.res.ColorStateList.valueOf(
                        com.scanwhirl.app.ui.kit.SwStyle.color(this@OcrEditorActivity, R.color.cyan_primary)
                    )
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                },
                LinearLayout.LayoutParams(
                    com.scanwhirl.app.ui.kit.SwStyle.dp(this, 22f),
                    com.scanwhirl.app.ui.kit.SwStyle.dp(this, 22f)
                ).apply { marginEnd = com.scanwhirl.app.ui.kit.SwStyle.dp(this@OcrEditorActivity, 12f) }
            )
            val text = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            text.addView(
                com.scanwhirl.app.ui.kit.SwStyle.text(
                    this, 15f,
                    com.scanwhirl.app.ui.kit.SwStyle.color(this@OcrEditorActivity, R.color.text_hologram_hi),
                    bold = true
                ).apply { setText(titles[i]) }
            )
            text.addView(
                com.scanwhirl.app.ui.kit.SwStyle.text(
                    this, 12.5f,
                    com.scanwhirl.app.ui.kit.SwStyle.color(this@OcrEditorActivity, R.color.text_hologram_dim)
                ).apply { setText(descriptions[i]) }
            )
            row.addView(text, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            body.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        sheet.show()
    }

    private fun setupActionBar() {
        wordCount = binding.wordCount
        btnUndo = binding.btnUndo
        btnRedo = binding.btnRedo
        btnUndo.setOnClickListener { doUndo() }
        btnRedo.setOnClickListener { doRedo() }
        binding.btnSave.setOnClickListener { saveCurrent() }

        val actions = binding.ocrActions
        val strip = SwToolStrip.chips(
            this,
            listOf(
                SwToolStrip.ChipItem(
                    R.drawable.ic_sym_content_copy, getString(R.string.ed14_copy)
                ) { copyCurrent() },
                SwToolStrip.ChipItem(
                    R.drawable.ic_sym_share, getString(R.string.ed14_share)
                ) { shareCurrent() },
                SwToolStrip.ChipItem(
                    R.drawable.ic_sym_auto_fix_high, getString(R.string.ocr_tidy_text)
                ) {
                    if (!rereading) {
                        if (!editing) setEditing(true)
                        showTidySheet()
                    }
                },
                SwToolStrip.ChipItem(
                    R.drawable.ic_sym_description, getString(R.string.ed14_to_word)
                ) {
                        com.scanwhirl.app.ui.tools.ToolLaunch.start(this, "to_word")
                }
            )
        )
        actions.removeAllViews()
        actions.addView(
            strip,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
        // Keep the 1.3.1 ids on the restyled chip cells (screen tests find them by id).
        // The OCR strip is not consumed by ToolNaming, so its labels can keep the old
        // swChipLabel id the shipped screen tests look up.
        val cells = strip.findViewById<LinearLayout>(R.id.swStripContent)
        listOf(R.id.btnCopy, R.id.btnShare, R.id.btnTidyText, R.id.btnToWord)
            .forEachIndexed { index, id ->
                val cell = cells?.getChildAt(index) ?: return@forEachIndexed
                cell.id = id
                cell.findViewById<TextView>(R.id.swStripLabel)?.id = R.id.swChipLabel
            }

        setupModeSwitch()
        setupReadRow()
        updateWordCount()
        updateUndoRedoState()
        updateActionAvailability()
    }

    /**
     * V035/V040 (S1): text actions are real only when there is text. With nothing read the
     * action strip is hidden, Try again is the one filled primary, and the banner is the one
     * empty/error state. When text exists, Save .txt is the one filled primary.
     */
    private fun updateActionAvailability() {
        if (!::binding.isInitialized) return
        val current = pageTexts[currentPageKey].orEmpty().isNotBlank()
        val any = pageTexts.values.any { it.isNotBlank() }
        val locked = rereading || saving || retrying
        fun set(id: Int, on: Boolean) {
            findViewById<View>(id)?.let { view ->
                view.isEnabled = on && !locked
                view.alpha = if (view.isEnabled) 1f else 0.38f
            }
        }
        set(R.id.btnTidyText, current)
        set(R.id.btnCopy, current)
        set(R.id.btnShare, current)
        // Save .txt exports every page (renderAllPages), so one readable page is enough even
        // when the page currently open is blank/not read.
        set(R.id.btnSave, any)
        set(R.id.btnToWord, current)
        binding.ocrActions.isVisible = any || editing
        updateStatusPrimary()
    }

    /** In the empty/error state the filled Try again is the one primary; in read it is hidden. */
    private fun updateStatusPrimary() {
        val retry = binding.btnOcrRetry
        retry.isEnabled = !retrying
        retry.alpha = if (retry.isEnabled) 1f else 0.38f
    }

    /** Page indicator, Edit / Finish editing, and Save edits. */
    private fun setupReadRow() {
        binding.btnEditText.setOnClickListener {
            if (!rereading) setEditing(!editing)
        }
        binding.btnSaveEdits.setOnClickListener { saveEdits() }
        binding.btnTxtRetry.setOnClickListener {
            hideTxtFailure()
            retryTextExport?.invoke() ?: saveCurrent()
        }
        // R1: one quiet outlined style at one height; Save .txt is the only filled primary.
        for (button in listOf(binding.btnSaveEdits, binding.btnEditText)) {
            button.minHeight = SwStyle.dp(this, SwStyle.TOUCH_MIN_DP)
            button.minimumWidth = SwStyle.dp(this, 48f)
            button.textSize = 13f
            button.gravity = android.view.Gravity.CENTER
            button.includeFontPadding = true
            button.setPadding(SwStyle.dp(this, 10f), 0, SwStyle.dp(this, 10f), 0)
            button.insetTop = 0
            button.insetBottom = 0
            button.setTextColor(SwStyle.color(this, R.color.tok_text))
            button.backgroundTintList = android.content.res.ColorStateList.valueOf(
                SwStyle.color(this, R.color.tok_surface_2)
            )
            button.strokeColor = android.content.res.ColorStateList.valueOf(
                SwStyle.color(this, R.color.tok_hairline_functional)
            )
            button.strokeWidth = SwStyle.dp(this, 1f)
            button.cornerRadius = SwStyle.dp(this, SwStyle.RADIUS_CONTROL_DP)
        }
    }

    /**
     * W5 read-first: read mode keeps the text selectable but not typeable; edit mode
     * installs the key listener and shows Save edits. Switching modes never changes
     * the text or the page.
     */
    private fun setEditing(edit: Boolean) {
        if (edit && rereading) return
        val leavingEditor = editing && !edit
        editing = edit
        val field = editText
        // setTextIsSelectable() re-applies the current text; without this guard the
        // TextWatcher would treat that as typing and blank the page's stored text.
        val wasApplying = applyingHistory
        applyingHistory = true
        try {
            if (edit) {
                field.setTextIsSelectable(false)
                field.isFocusable = true
                field.isFocusableInTouchMode = true
                field.isCursorVisible = true
                field.inputType = InputType.TYPE_CLASS_TEXT or
                    InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                    InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                field.keyListener = TextKeyListener.getInstance()
            } else {
                field.setKeyListener(null)
                field.isCursorVisible = false
                field.setTextIsSelectable(true)
            }
        } finally {
            applyingHistory = wasApplying
        }
        if (edit) {
            field.requestFocus()
            field.post {
                if (!editing || !field.hasFocus() || !field.hasWindowFocus()) return@post
                val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                imm.showSoftInput(field, InputMethodManager.SHOW_IMPLICIT)
            }
        } else {
            if (leavingEditor) {
                val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                imm.hideSoftInputFromWindow(field.windowToken, 0)
            }
            field.clearFocus()
        }
        // UX-L4-02: the decided wording, drawn and spoken, with no legacy token.
        val editLabel = if (edit) R.string.ux130_l4_finish_editing else R.string.ed14_edit
        binding.btnEditText.setText(editLabel)
        binding.btnEditText.contentDescription = getString(editLabel)
        binding.btnSaveEdits.isVisible = edit
        // Read-first keeps one 48dp action line: the edit bar (Undo/Redo/word count)
        // replaces the read line only while the person is editing.
        binding.ocrEditBar.isVisible = edit
        binding.wordCount.isVisible = edit
        arrangeEditor(edit)
        updateUndoRedoState()
        updateActionAvailability()
    }

    // A fixed export bar plus the IME can leave less than one line for the editor.
    // Keep all actions reachable in the reading scroll until editing finishes.
    private fun revealEditorCaret() {
        editText.post {
            if (!editing || !editText.hasFocus()) return@post
            val offset = editText.selectionEnd.coerceIn(0, editText.length())
            editText.bringPointIntoView(offset)
            val layout = editText.layout ?: return@post
            val line = layout.getLineForOffset(offset)
            val top = editText.totalPaddingTop
            editText.requestRectangleOnScreen(android.graphics.Rect(
                0, top + layout.getLineTop(line), editText.width, top + layout.getLineBottom(line)
            ), true)
        }
    }

    private fun arrangeEditor(edit: Boolean) {
        val scroll = binding.ocrReadingScroll
        val column = scroll.getChildAt(0) as LinearLayout
        val export = binding.ocrExportBar
        val target = if (edit) column else binding.root
        if (export.parent !== target) {
            (export.parent as LinearLayout).removeView(export)
            target.addView(export)
        }
        val indicator = binding.ocrPageIndicator
        val row = binding.ocrCardHead
        val host = if (edit) binding.ocrCard else row
        if (indicator.parent !== host) {
            (indicator.parent as LinearLayout).removeView(indicator)
            host.addView(indicator, 0, LinearLayout.LayoutParams(
                if (edit) LinearLayout.LayoutParams.MATCH_PARENT else 0,
                LinearLayout.LayoutParams.WRAP_CONTENT, if (edit) 0f else 1f
            ))
        }
        binding.ocrCard.layoutParams = binding.ocrCard.layoutParams.apply {
            val extra = (resources.configuration.fontScale / 1.3f).coerceAtLeast(1f)
            height = SwStyle.dp(this@OcrEditorActivity, (if (edit) 352f else 200f) * extra)
        }
        if (edit) {
            editText.post {
                if (editing && editText.hasFocus()) editText.bringPointIntoView(editText.selectionEnd.coerceAtLeast(0))
            }
        }
    }

    /** F-01: while a confirmed re-read runs, every control that edits the text is off. */
    private fun setRereadLock(locked: Boolean) {
        binding.btnEditText.isEnabled = !locked
        binding.btnSaveEdits.isEnabled = !locked
        updateUndoRedoState()
        updateActionAvailability()
    }

    private fun setupModeSwitch() {
        binding.ocrModePage.setOnClickListener { setPageMode(true) }
        binding.ocrModeText.setOnClickListener { setPageMode(false) }
        addLanguageChip()
        setPageMode(false)
    }

    /** v2 UI: 08_text_ocr — Page and Text share the pane; Text stays editable. */
    private fun setPageMode(page: Boolean) {
        pageMode = page
        binding.ocrPagePane.isVisible = page
        binding.editText.isVisible = !page
        val d = resources.displayMetrics.density
        val active = com.scanwhirl.app.ui.kit.SwStyle.rounded(
            this, getColor(com.scanwhirl.app.R.color.sw_cyan_soft), 10f
        )
        for ((view, on) in listOf(
            binding.ocrModePage to page,
            binding.ocrModeText to !page
        )) {
            view.background = if (on) active else null
            view.setTextColor(
                getColor(
                    if (on) com.scanwhirl.app.R.color.cyan_primary
                    else com.scanwhirl.app.R.color.text_hologram_dim
                )
            )
            view.setPadding(0, 0, 0, 0)
            view.minimumHeight = (48 * d).toInt()
        }
        if (page) loadPageImage(currentPageKey)
    }

    /** The scan behind this page; null when the text came from a plain file. */
    private fun loadPageImage(key: String) {
        val doc = docId?.let { repo.getDocument(it) }
        val file = doc?.pageFiles?.firstOrNull { it.name == key }
        val note = binding.ocrPagePaneNote
        val overlay = binding.ocrPageOverlay
        if (file == null || !file.exists()) {
            binding.ocrPageImage.setImageDrawable(null)
            overlay.setPage(emptyList(), 0, 0)
            note.isVisible = true
            return
        }
        note.isVisible = false
        val geometry = runCatching {
            docId?.let { repo.ocrGeometry(it) }?.get(key)
        }.getOrNull()
        val token = key
        lifecycleScope.launch {
            val bitmap = withContext(Dispatchers.IO) {
                com.scanwhirl.app.util.ImageTools.decodeOriented(file, 1600)
            }
            if (token != currentPageKey || !pageMode) return@launch
            if (bitmap == null) {
                binding.ocrPageImage.setImageDrawable(null)
                note.isVisible = true
                return@launch
            }
            binding.ocrPageImage.setImageBitmap(bitmap)
            overlay.setPage(
                geometry?.lines.orEmpty(),
                geometry?.width ?: bitmap.width,
                geometry?.height ?: bitmap.height
            )
        }
        overlay.onLineTap = { line -> jumpToLine(line) }
    }

    /** v2 UI: 08_text_ocr — a tapped line box opens the Text tab at that line. */
    private fun jumpToLine(line: com.scanwhirl.app.model.OcrLine) {
        setPageMode(false)
        val text = editText.text.toString()
        val at = text.indexOf(line.text)
        if (at >= 0) {
            if (editing) editText.requestFocus()
            editText.setSelection(at.coerceAtMost(text.length))
        }
    }

    private fun updateSubtitle() {
        val name = docTitle ?: getString(R.string.ed14_read_text)
        val total = maxOf(1, pageTexts.size)
        val current = pageNumberOf(currentPageKey).coerceIn(1, total)
        // R1: the document name is the header subtitle; the card's header row carries
        // the explicit "Page n of m" indicator.
        header?.updateSubtitle(name)
        binding.ocrPageIndicator.text = getString(R.string.ocr_w5_page_of, current, total)
    }

    // ------------------------------------------------------------------
    // Page display
    // ------------------------------------------------------------------

    private fun showPage(key: String) {
        currentPageKey = key
        editText.hint = if (key in unreadKeys) getString(R.string.ocr_page_not_read_hint) else null
        // Loading a page is not an edit: it must not fill the undo history.
        applyingHistory = true
        editText.setText(pageTexts[key] ?: "")
        applyingHistory = false
        // N1 (found on device): a page opened with the cursor at its last character
        // scrolled the text box to the bottom, so people read the end first. A page
        // being read starts at its first line; a tap still moves the cursor.
        editText.setSelection(0)
        updatePageTabs()
        updateWordCount()
        updateUndoRedoState()
        updateStatus()
        updateSubtitle()
        if (pageMode) loadPageImage(key)
    }

    // ------------------------------------------------------------------
    // M06: honest recognition status
    // ------------------------------------------------------------------

    /**
     * One banner, one truth:
     *  - every page read but nothing recognised → "No text was found" (no Retry)
     *  - recognition unavailable on this device → explain it, offer Retry
     *  - no page could be read → say so, offer Retry
     *  - some pages not read → "Text on n of m pages; page x, y not read", Retry
     *  - otherwise nothing.
     * Typing is always possible: text you type for a page is saved as that page's
     * text and becomes searchable, which is real manual entry, not fake OCR.
     */
    private fun updateStatus() {
        updateFootnote()
        val total = pageTexts.size
        val unread = unreadKeys.size
        val id = docId
        val retriesUsedUp = id != null && unread > 0 && retriesUsedUp(id)
        val message: String? = when {
            retrying -> getString(R.string.ocr_status_retrying)
            docId == null ->
                if ((originalTexts["temp"] ?: "").isBlank()) getString(R.string.ocr_status_no_text_temp) else null
            unread == 0 ->
                if (originalTexts.values.all { it.isBlank() }) getString(R.string.ocr_status_no_text) else null
            readProblem == PROBLEM_UNAVAILABLE -> getString(R.string.ocr_status_unavailable)
            retriesUsedUp -> getString(R.string.ocr_g1text_retries_used)
            unread >= total -> getString(R.string.ocr_status_not_read)
            else -> resources.getQuantityString(
                R.plurals.ocr_status_partial, total,
                total - unread, total,
                unreadKeys.sortedWith(PageOrder.keyComparator).joinToString(", ") { pageNumberOf(it).toString() }
            )
        }
        binding.ocrStatus.isVisible = message != null
        binding.ocrStatusText.text = message
        val canRetry = docId != null && unread > 0 && !retrying
        binding.btnOcrRetry.isVisible = canRetry
        updateActionAvailability()
    }

    /** D9-2: stored text alone proves neither on-device recognition nor a PDF text layer. */
    private fun updateFootnote() {
        val id = docId
        val searchable = id?.let { repo.getDocument(it)?.isSearchable } == true
        // Valid geometry is bound to the stored text digest; manual corrections invalidate
        // it. Also suppress the claim while this page has an unsaved edit.
        val phoneRead = id != null &&
            repo.ocrGeometry(id)[currentPageKey]?.let { it.width > 0 && it.height > 0 } == true &&
            pageTexts[currentPageKey] == originalTexts[currentPageKey]
        val label = when {
            phoneRead && searchable -> R.string.ocr_foot_note
            phoneRead -> R.string.ocr_d04_phone_read
            searchable -> R.string.ocr_d04_searchable
            else -> null
        }
        binding.ocrFootNote.isVisible = label != null
        binding.ocrFootNote.text = label?.let { getString(it) }.orEmpty()
    }

    /** F-02: true when the stored retry budget for an unread page is used up. */
    private fun retriesUsedUp(id: String): Boolean = try {
        ScanWhirlApp.from(this).indexer.retryExhausted(id)
    } catch (_: Exception) {
        false
    }

    /**
     * Reads the unread pages again. Already stored pages, including corrected
     * text, are never re-read or overwritten. A page the person has typed into
     * keeps their text.
     */
    private fun retryReading() {
        val id = docId ?: return
        if (retrying || unreadKeys.isEmpty()) return
        retrying = true
        updateStatus()
        lifecycleScope.launch {
            val report = try {
                // An explicit Try again gives every page a fresh automatic retry budget (F-02).
                ScanWhirlApp.from(this@OcrEditorActivity).indexer.index(id, resetAttempts = true)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            val texts = withContext(Dispatchers.IO) { repo.ocrDoc(id) }
            retrying = false
            var newlyRead = 0
            for (key in unreadKeys.toList()) {
                val text = texts[key] ?: continue
                unreadKeys.remove(key)
                newlyRead++
                originalTexts = originalTexts + (key to text)
                if ((pageTexts[key] ?: "").isEmpty()) pageTexts[key] = text
            }
            readProblem = report?.let { problemOf(it) } ?: PROBLEM_FAILED
            recomputeDirty()
            setupPageTabs()
            applyingHistory = true
            showPage(currentPageKey)
            applyingHistory = false
            if (newlyRead > 0) {
                Toast.makeText(
                    this@OcrEditorActivity,
                    resources.getQuantityString(R.plurals.ocr_retry_read, newlyRead, newlyRead),
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    private fun pageNumberOf(key: String): Int =
        (key.substringAfterLast("_").substringBefore(".").toIntOrNull() ?: 0) + 1

    private fun updatePageTabs() {
        if (chipGroup.visibility == View.GONE) return
        for (i in 0 until chipGroup.childCount) {
            val chip = chipGroup.getChildAt(i) as Chip
            val key = chip.tag as String
            chip.isChecked = (key == currentPageKey)
        }
    }

    private fun updateWordCount() {
        val text = editText.text.toString()
        if (text.isBlank() && currentPageKey in unreadKeys) {
            // Not "0 words": nothing was read here.
            wordCount.text = getString(R.string.ocr_page_not_read)
            return
        }
        val words = if (text.isBlank()) 0 else text.trim().split(Regex("\\s+")).size
        val resId = if (isDirty) R.string.ocr_word_count_edited else R.string.ocr_word_count
        wordCount.text = getString(resId, words)
    }

    private fun pageLabel(key: String): String {
        return if (key.startsWith("page_")) {
            val num = key.substringAfterLast("_").substringBefore(".").toIntOrNull() ?: 0
            getString(R.string.ocr_page_label, num + 1)
        } else {
            key
        }
    }

    // ------------------------------------------------------------------
    // Cleanup actions
    // ------------------------------------------------------------------

    private fun applyCleanup(transform: (String) -> String) {
        if (rereading) return
        val snap = editText.text.toString()
        val newText = transform(snap)
        if (newText == snap) return // no-op: nothing changes, no history needed
        val history = pageHistories[currentPageKey] ?: TextHistory().also {
            pageHistories[currentPageKey] = it
        }
        history.record(snap, newText, TextHistory.Kind.ACTION)
        applyingHistory = true
        editText.setText(newText)
        editText.setSelection(newText.length)
        applyingHistory = false
        pageTexts[currentPageKey] = newText
        recomputeDirty()
        updateWordCount()
        updateUndoRedoState()
    }

    private fun doUndo() {
        if (rereading) return
        val history = pageHistories[currentPageKey] ?: return
        val previous = history.undo(editText.text.toString()) ?: return
        applyingHistory = true
        editText.setText(previous)
        editText.setSelection(previous.length)
        applyingHistory = false
        pageTexts[currentPageKey] = previous
        recomputeDirty()
        updateWordCount()
        updateUndoRedoState()
    }

    private fun doRedo() {
        if (rereading) return
        val history = pageHistories[currentPageKey] ?: return
        val next = history.redo(editText.text.toString()) ?: return
        applyingHistory = true
        editText.setText(next)
        editText.setSelection(next.length)
        applyingHistory = false
        pageTexts[currentPageKey] = next
        recomputeDirty()
        updateWordCount()
        updateUndoRedoState()
    }

    private fun updateUndoRedoState() {
        val history = pageHistories[currentPageKey]
        val canU = !rereading && history?.canUndo == true
        val canR = !rereading && history?.canRedo == true
        btnUndo.isEnabled = canU
        btnUndo.alpha = if (canU) 1f else 0.38f
        btnRedo.isEnabled = canR
        btnRedo.alpha = if (canR) 1f else 0.38f
    }

    // ------------------------------------------------------------------
    // Copy / Share / Save
    // ------------------------------------------------------------------

    /**
     * Text and clipboard are exports too. A document-backed editor re-reads its
     * current state at the tap; a Vault or locked document never sends plaintext.
     */
    private fun ocrExportAllowed(route: ExportAuthorization.Route): Boolean {
        val id = docId ?: return true
        val doc = runCatching { repo.getDocument(id) }.getOrNull()
        if (doc == null) {
            Toast.makeText(this, R.string.sharegate_refused_unreadable, Toast.LENGTH_LONG).show()
            return false
        }
        return ExportAuthorization.guard(this, doc, route)
    }

    private fun copyCurrent() {
        if (!ocrExportAllowed(ExportAuthorization.Route.CLIPBOARD)) return
        val text = editText.text.toString()
        ClipboardPrivacy.copy(this, "ocr", text)
        com.google.android.material.snackbar.Snackbar.make(
            binding.root, R.string.ocr_w5_page_copied,
            com.google.android.material.snackbar.Snackbar.LENGTH_SHORT
        ).show()
    }

    /**
     * W5: "Save edits" persists the corrected OCR text in the document (search,
     * reopen) and writes no file. It never claims a .txt copy; [saveCurrent] does
     * that. The screen closes only after the library write really succeeded.
     */
    private fun saveEdits(finishAfter: Boolean = false) {
        if (saving || rereading) return
        val id = docId
        if (id == null) {
            Toast.makeText(this, R.string.ocr_w5_not_in_library, Toast.LENGTH_LONG).show()
            return
        }
        // D9-1: never write text this screen has not seen replaced underneath.
        syncWithStore()
        if (pendingNewText.isNotEmpty()) {
            askAboutNewText()
            return
        }
        val changedPages = pageTexts.filter { (k, v) -> v != (originalTexts[k] ?: "") }
        if (changedPages.isEmpty()) {
            Toast.makeText(this, R.string.ocr_w5_no_edits, Toast.LENGTH_SHORT).show()
            if (finishAfter) finish()
            return
        }
        val baseline = changedPages.keys.associateWith { key ->
            if (key in unreadKeys) null else originalTexts[key]
        }
        saving = true
        lifecycleScope.launch {
            try {
                when (writeChangedPages(id, changedPages, baseline)) {
                    WriteOutcome.WRITTEN -> Unit
                    WriteOutcome.DOCUMENT_MISSING ->
                        throw IllegalStateException("Document no longer exists")
                    WriteOutcome.CHANGED_UNDERNEATH -> {
                        // The store changed under us (a re-read landed): ask, never overwrite.
                        finishSaveAttempt()
                        syncWithStore()
                        return@launch
                    }
                }
                originalTexts = originalTexts + changedPages
                if (unreadKeys.removeAll(changedPages.keys)) setupPageTabs()
                recomputeDirty()
                updateWordCount()
                updateStatus()
                updateSubtitle()
                hideTxtFailure()
                Toast.makeText(this@OcrEditorActivity, R.string.ocr_w5_edits_saved, Toast.LENGTH_SHORT).show()
                finishSaveAttempt()
                if (finishAfter) finish()
            } catch (e: CancellationException) {
                finishSaveAttempt()
                throw e
            } catch (e: Exception) {
                finishSaveAttempt()
                Toast.makeText(
                    this@OcrEditorActivity,
                    getString(R.string.page_op_failed, V2vFailureCopy.message(this@OcrEditorActivity, e)),
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    /** Deterministic recognition/save interleaving for regression tests; unset in production. */
    @Volatile
    internal var beforeAtomicOcrWriteForTests: (() -> Unit)? = null

    /**
     * D9-1: writes [changes] only when the store still holds [baseline] for every page in it.
     * [WriteOutcome.CHANGED_UNDERNEATH] means a re-read finished underneath: the caller asks
     * instead of silently replacing the freshly stored text.
     */
    private suspend fun writeChangedPages(
        id: String,
        changes: Map<String, String>,
        baseline: Map<String, String?>
    ): WriteOutcome = withContext(NonCancellable + Dispatchers.IO) {
        if (changes.isEmpty()) return@withContext WriteOutcome.WRITTEN
        if (!File(repo.docsDir, id).isDirectory) return@withContext WriteOutcome.DOCUMENT_MISSING
        beforeAtomicOcrWriteForTests?.invoke()
        val result = repo.updateOcrPagesIfUnchanged(id, baseline, changes)
            ?: return@withContext WriteOutcome.DOCUMENT_MISSING
        if (result.conflictingKeys.isNotEmpty()) {
            // Preserve even absent -> recognized-empty conflicts: syncWithStore normalizes those.
            withContext(Dispatchers.Main) {
                result.conflictingKeys.forEach { key ->
                    pendingNewText[key] = result.texts[key].orEmpty()
                }
            }
            return@withContext WriteOutcome.CHANGED_UNDERNEATH
        }
        WriteOutcome.WRITTEN
    }

    private enum class WriteOutcome { WRITTEN, CHANGED_UNDERNEATH, DOCUMENT_MISSING }

    /** W5: the .txt write failed but the library text is kept; Retry is next to it. */
    private fun showTxtFailure() {
        val message = if (docId != null) {
            R.string.ocr_w5_txt_failed_kept
        } else {
            R.string.ocr_w5_txt_failed_here
        }
        binding.ocrTxtFailureText.setText(message)
        binding.ocrTxtFailure.isVisible = true
    }

    private fun hideTxtFailure() {
        binding.ocrTxtFailure.isVisible = false
    }

    private fun shareCurrent() {
        if (!ocrExportAllowed(ExportAuthorization.Route.OCR_TEXT)) return
        val text = editText.text.toString()
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, getString(R.string.ocr_editor_title))
            putExtra(Intent.EXTRA_TEXT, text)
        }
        startActivity(Intent.createChooser(send, getString(R.string.ocr_share_text)))
    }

    /** R1 naming B: Save .txt asks for the file name first, prefilled "<name> - text". */
    private fun saveCurrent(finishAfterSave: Boolean = false) {
        if (saving) return
        val base = docTitle ?: getString(R.string.ed14_read_text)
        val initial = OutputNames.forTool(
            base,
            getString(R.string.ed14_verb_text),
            repo.listDocuments().map { it.name }
        )
        val field = SwNameField.create(
            context = this,
            initial = initial,
            suffix = ".txt",
            existingNames = { repo.listDocuments().map { it.name }.toSet() }
        )
        val sheet = SwSheet.builder(this)
            .setTitle(R.string.ed14_save_text_title)
            .setContent(field)
            .setPrimary(R.string.ocr_save_btn)
            .build()
        sheet.keepOpenOnPrimary()
        sheet.primaryButton.setOnClickListener {
            val typed = field.getName()
            if (typed.isBlank() || typed.any { it in "/\\:*?\"<>|" }) {
                field.showMessage(getString(R.string.j34_name_error))
                return@setOnClickListener
            }
            val fileName = "${ExportNames.stripKnownExtension(field.finalName())}.txt"
            sheet.dismiss()
            val id = docId
            val write = {
                if (id != null) saveDocumentTxt(id, finishAfterSave, fileName)
                else saveTempTxt(fileName, finishAfterSave)
            }
            retryTextExport = write
            write()
        }
        sheet.show()
    }

    /** Temp mode: save as .txt via DownloadSaver (M06 transaction). */
    private fun saveTempTxt(fileName: String, finishAfterSave: Boolean) {
        exportText(
            editText.text.toString(),
            fileName,
            if (finishAfterSave) ACTION_TEMP_TXT_FINISH else ACTION_TEMP_TXT
        ) {
            originalTexts = pageTexts.toMap()
            isDirty = false
            updateWordCount()
            if (finishAfterSave) finish()
        }
    }

    /**
     * H5/H6: in a document-backed editor "Save .txt" writes the OCR text under the chosen
     * file name (UTF-8) into Documents/ScanWhirl, exactly like the temporary-text export.
     * The corrected text is stored on the document first so search keeps finding it; the
     * "edited" marker is cleared only after the .txt write succeeded. A failed write is
     * reported and the edits stay in the editor.
     */
    private fun saveDocumentTxt(id: String, finishAfterSave: Boolean, fileName: String) {
        if (saving) return
        if (!ocrExportAllowed(ExportAuthorization.Route.OCR_TEXT)) return
        syncWithStore()
        if (pendingNewText.isNotEmpty()) {
            askAboutNewText()
            return
        }
        val changedPages = pageTexts.filter { (k, v) -> v != (originalTexts[k] ?: "") }
        val baseline = changedPages.keys.associateWith { key ->
            if (key in unreadKeys) null else originalTexts[key]
        }
        saving = true
        updateActionAvailability()
        lifecycleScope.launch {
            // 1. Keep the corrected text searchable in the document. This never needs
            //    storage permission, so a permission prompt cannot lose an edit.
            try {
                if (changedPages.isNotEmpty()) {
                    when (writeChangedPages(id, changedPages, baseline)) {
                        WriteOutcome.WRITTEN -> Unit
                        WriteOutcome.DOCUMENT_MISSING ->
                            throw IllegalStateException("Document no longer exists")
                        WriteOutcome.CHANGED_UNDERNEATH -> {
                            // A re-read landed underneath: ask before anything is overwritten.
                            finishSaveAttempt()
                            syncWithStore()
                            return@launch
                        }
                    }
                    // Typed text for an unread page is now that page's stored text.
                    if (unreadKeys.removeAll(changedPages.keys)) setupPageTabs()
                    updateStatus()
                }
            } catch (e: CancellationException) {
                finishSaveAttempt()
                throw e
            } catch (e: Exception) {
                finishSaveAttempt()
                Toast.makeText(
                    this@OcrEditorActivity,
                    getString(R.string.page_op_failed, V2vFailureCopy.message(this@OcrEditorActivity, e)),
                    Toast.LENGTH_LONG
                ).show()
                return@launch
            }
            // 2. Write the .txt (and ask for storage permission only if the OS refuses it).
            writeDocumentTxt(fileName, finishAfterSave)
        }
    }

    /** The `.txt` half of [saveDocumentTxt]; the document text is already stored. */
    private fun writeDocumentTxt(fileName: String, finishAfterSave: Boolean, retried: Boolean = false) {
        if (!ocrExportAllowed(ExportAuthorization.Route.OCR_TEXT)) return
        lifecycleScope.launch {
            try {
                val saved = withContext(NonCancellable + Dispatchers.IO) {
                    DownloadSaver.saveText(this@OcrEditorActivity, renderAllPages(), fileName)
                }
                // Only now is the file really there: clear the "edited" marker.
                originalTexts = pageTexts.toMap()
                isDirty = false
                updateWordCount()
                updateStatus()
                val message = when {
                    !saved.created -> getString(R.string.export_already_saved, saved.name)
                    saved.keptEarlier -> getString(R.string.export_saved_new_copy, saved.name)
                    else -> getString(R.string.text_saved_docs, saved.name)
                }
                com.scanwhirl.app.util.SavedSnackbar.show(
                    binding.root,
                    message,
                    onOpen = { com.scanwhirl.app.util.PdfOpener.open(this@OcrEditorActivity, saved.uri) },
                    onUndo = null
                )
                Toast.makeText(this@OcrEditorActivity, message, Toast.LENGTH_LONG).show()
                hideTxtFailure()
                finishSaveAttempt()
                // The sheet asked to close only after the save landed. On a failure the
                // error above says the .txt could not be written; the document text is
                // already stored, so the edits are never lost either way.
                if (finishAfterSave) finish()
            } catch (e: CancellationException) {
                finishSaveAttempt()
                throw e
            } catch (e: Exception) {
                if (!retried && needsStoragePermission() &&
                    Environment.getExternalStorageState() == Environment.MEDIA_MOUNTED
                ) {
                    // Pre-Android-10 public storage: ask, then retry the same write.
                    withStoragePermission(
                        if (finishAfterSave) ACTION_DOC_TXT_RETRY_FINISH else ACTION_DOC_TXT_RETRY,
                        fileName,
                        onDenied = {
                            reportTxtFailure(e)
                            showTxtFailure()
                            finishSaveAttempt()
                        },
                        action = { writeDocumentTxt(fileName, finishAfterSave, retried = true) }
                    )
                } else {
                    reportTxtFailure(e)
                    showTxtFailure()
                    finishSaveAttempt()
                    // W5: a failed .txt write keeps the screen open with Retry. The
                    // document text was stored first, so the message can say it is kept.
                }
            }
        }
    }

    private fun reportTxtFailure(e: Exception) {
        Toast.makeText(
            this,
            getString(R.string.text_save_failed, V2vFailureCopy.message(this@OcrEditorActivity, e)),
            Toast.LENGTH_LONG
        ).show()
    }

    private fun finishSaveAttempt() {
        saving = false
        updateActionAvailability()
    }

    /** Before Android 10 the public Documents folder needs the storage permission. */
    private fun needsStoragePermission(): Boolean =
        Build.VERSION.SDK_INT < 29 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) !=
            PackageManager.PERMISSION_GRANTED

    /**
     * M06: writes [text] to Documents/ScanWhirl/[fileName] with the export
     * transaction. An earlier .txt is never overwritten, and an identical one
     * is reported as already saved. A failure is shown and never crashes the
     * editor; edits stay in place. [onSaved] runs only after a verified save.
     *
     * B2: this is the single permission gate for temp-text exports. Every caller supplies its
     * operation kind, so a result re-delivered after rotation can rebuild the right action.
     */
    private fun exportText(
        text: String,
        fileName: String,
        kind: String,
        onSaved: () -> Unit = {}
    ) {
        if (saving) return
        withStoragePermission(kind, fileName) {
            performTextExport(text, fileName, onSaved)
        }
    }

    /** B2: the write itself, separated from the gate so a recreated screen can run it once. */
    private fun performTextExport(text: String, fileName: String, onSaved: () -> Unit) {
        textWriteStartsForTest++
        saving = true
        updateActionAvailability()
        lifecycleScope.launch {
            try {
                val saved = withContext(NonCancellable + Dispatchers.IO) {
                    DownloadSaver.saveText(this@OcrEditorActivity, text, fileName)
                }
                val message = when {
                    !saved.created -> getString(R.string.export_already_saved, saved.name)
                    saved.keptEarlier -> getString(R.string.export_saved_new_copy, saved.name)
                    else -> getString(R.string.text_saved_docs, saved.name)
                }
                com.scanwhirl.app.util.SavedSnackbar.show(
                    binding.root,
                    message,
                    onOpen = { com.scanwhirl.app.util.PdfOpener.open(this@OcrEditorActivity, saved.uri) },
                    onUndo = null
                )
                // The outcome is also a toast so it is reported even when a
                // snackbar cannot show (and existing export tests read it).
                Toast.makeText(this@OcrEditorActivity, message, Toast.LENGTH_LONG).show()
                hideTxtFailure()
                saving = false
                updateActionAvailability()
                onSaved()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                saving = false
                updateActionAvailability()
                Toast.makeText(
                    this@OcrEditorActivity,
                    getString(R.string.text_save_failed, V2vFailureCopy.message(this@OcrEditorActivity, e)),
                    Toast.LENGTH_LONG
                ).show()
                // W5: temp text stays on screen; the failure is actionable with Retry.
                showTxtFailure()
            }
        }
    }

    private var pendingExport: (() -> Unit)? = null
    private var pendingDenied: (() -> Unit)? = null
    private var pendingKind: String? = null
    private var pendingTarget: String? = null
    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (restoringState != null) deferredGrant = granted else handleGrant(granted)
        }

    private fun handleGrant(granted: Boolean) {
        val action = pendingExport
        val denied = pendingDenied
        pendingExport = null
        pendingDenied = null
        pendingKind = null
        pendingTarget = null
        if (granted) {
            action?.invoke()
        } else {
            Toast.makeText(this, R.string.storage_perm_needed, Toast.LENGTH_LONG).show()
            denied?.invoke()
        }
    }

    /**
     * Before Android 10 the public Documents folder needs the storage permission.
     * [onDenied] lets a caller release its own in-progress state when the person
     * refuses; the temporary-text save keeps the old behaviour of just saying so.
     */
    private fun withStoragePermission(
        kind: String,
        target: String,
        onDenied: (() -> Unit)? = null,
        action: () -> Unit
    ) {
        if (!needsStoragePermission()) {
            action()
        } else {
            pendingExport = action
            pendingDenied = onDenied
            pendingKind = kind
            pendingTarget = target
            permissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
    }

    private fun sanitizeTitle(title: String): String {
        return title.replace(Regex("[\\\\/:*?\"<>|\\n\\r\\t]"), "_").trim().take(60)
            .ifBlank { "Document" }
    }

    // ------------------------------------------------------------------
    // Copy all / Share all / Save all as .txt (overflow menu)
    // ------------------------------------------------------------------

    private fun copyAllPages() {
        if (!ocrExportAllowed(ExportAuthorization.Route.CLIPBOARD)) return
        val all = renderAllPages()
        ClipboardPrivacy.copy(this, "ocr-all", all)
        Toast.makeText(this, R.string.ocr_w5_all_copied, Toast.LENGTH_SHORT).show()
    }

    private fun shareAllPages() {
        if (!ocrExportAllowed(ExportAuthorization.Route.OCR_TEXT)) return
        val all = renderAllPages()
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, getString(R.string.ocr_editor_title))
            putExtra(Intent.EXTRA_TEXT, all)
        }
        startActivity(Intent.createChooser(send, getString(R.string.ocr_share_text)))
    }

    private fun saveAllAsTxt() {
        if (!ocrExportAllowed(ExportAuthorization.Route.OCR_TEXT)) return
        val title = docTitle ?: "Document"
        val fileName = "${sanitizeTitle(title)}.txt"
        val write = { exportText(renderAllPages(), fileName, ACTION_TEMP_TXT_ALL) }
        retryTextExport = write
        write()
    }

    /** Test seam: the overflow "Save all as .txt" action without opening the menu. */
    internal fun saveAllAsTxtForTest() = saveAllAsTxt()

    /** Renders all pages with localized "Page N" headings. Omits headings for a single page. */
    private fun renderAllPages(): String {
        val entries = pageTexts.entries.sortedWith { a, b -> PageOrder.keyComparator.compare(a.key, b.key) }
        return if (entries.size <= 1) {
            entries.firstOrNull()?.value ?: ""
        } else {
            // M06 (found on device): headings are 1-based like the tabs (they said
            // "Page 0"), and a page that was never read says so in the export
            // instead of looking like a page with no text.
            entries.joinToString("\n\n") { (key, text) ->
                val heading = if (key in unreadKeys && text.isBlank()) {
                    getString(R.string.ocr_page_label_unread, pageNumberOf(key))
                } else {
                    getString(R.string.ocr_page_label, pageNumberOf(key))
                }
                "$heading\n$text"
            }
        }
    }

    // ------------------------------------------------------------------
    // Unsaved-changes confirm (SwSheet)
    // ------------------------------------------------------------------

    /**
     * W5: back with edits offers the three honest outcomes: Save edits (library
     * text only), Save .txt and close (a file, then close) or Discard. The sheet's
     * primary keeps the corrections in the document; the close icon keeps editing.
     */
    private fun showUnsavedConfirm() {
        // UX-L4-02: four distinct outcomes. "Save edits" (primary) keeps library
        // text; "Save as .txt" writes a file; "Keep editing" is the secondary; and
        // the destructive "Discard edits" row is separate and confirmed.
        com.scanwhirl.app.ui.kit.SwSheet.builder(this)
            .setTitle(R.string.ocr_unsaved_title)
            .setMessage(R.string.ocr_w5_back_msg)
            .setOptions(
                listOf(
                    getString(R.string.ux130_l4_save_as_txt),
                    getString(R.string.ux130_l4_discard_edits)
                )
            ) { which, _ ->
                if (which == 0) {
                    saveCurrent(finishAfterSave = true)
                } else {
                    val confirm = com.scanwhirl.app.ui.kit.SwSheet.builder(this)
                        .setTitle(R.string.ux130_l4_discard_edits_confirm)
                        .setMessage(R.string.ux_uxg_ocr_discard_warning)
                        // Keep editing is the safe default (the emphasised primary); the
                        // destructive Discard is the lower, danger-fenced secondary.
                        .setPrimary(R.string.ocr_w5_keep_editing) { }
                        .setSecondary(R.string.ux130_l4_discard_edits) { finish() }
                        .build()
                    // UXG G4: the destructive action is visibly fenced off in danger tokens,
                    // never the ordinary cyan used by safe saves. A mis-tap on the default
                    // keeps the edits; discarding needs the danger-labelled row on purpose.
                    confirm.secondaryButton.apply {
                        background = com.scanwhirl.app.ui.kit.SwStyle.rounded(
                            context,
                            com.scanwhirl.app.ui.kit.SwStyle.color(context, R.color.laser_danger_surface),
                            radiusDp = 16f,
                            stroke = com.scanwhirl.app.ui.kit.SwStyle.color(context, R.color.laser_danger_border),
                            strokeDp = 2f
                        )
                        setTextColor(com.scanwhirl.app.ui.kit.SwStyle.color(context, R.color.laser_danger))
                    }
                    confirm.show()
                }
            }
            .setPrimary(R.string.ocr_w5_save_edits) { saveEdits(finishAfter = true) }
            .setSecondary(R.string.ocr_w5_keep_editing) { }
            .build()
            .show()
    }

    override fun onDestroy() {
        disposedDrafts = true
        draftHandler.removeCallbacks(prepareDraft)
        discardDraft(preparedDraft?.token)
        preparedDraft = null
        super.onDestroy()
        // #7 (audit): recognized text and its undo history do not outlive this screen.
        pageTexts.clear()
        pageHistories.clear()
        pendingNewText.clear()
        // Only delete the temp cache file when the activity is truly finishing,
        // not when it's being destroyed for a configuration change (rotation).
        if (isFinishing && !isChangingConfigurations) {
            discardDraft(checkpoint)
            cacheFileToDelete?.let { it.delete() }
        }
        cacheFileToDelete = null
    }

    companion object {
        const val EXTRA_DOC_ID = "com.scanwhirl.app.extra.DOC_ID"
        const val EXTRA_TEXT_PATH = "com.scanwhirl.app.extra.TEXT_PATH"
        const val EXTRA_TITLE = "com.scanwhirl.app.extra.TITLE"
        /** M06: why some pages have no text after the last pass (doc mode). */
        const val EXTRA_READ_PROBLEM = "com.scanwhirl.app.extra.READ_PROBLEM"
        const val PROBLEM_UNAVAILABLE = "unavailable"
        const val PROBLEM_FAILED = "failed"
        private val DRAFT_IO = java.util.concurrent.Executors.newSingleThreadExecutor { task ->
            Thread(task, "ocr-draft-save").apply { isDaemon = true }
        }
        private const val STATE_DRAFT_MISSING = "ocr-draft-not-recoverable"
        private const val STATE_GRANT = "ocr-draft-grant"
        private const val STATE_PROBLEM = "readProblem"
        /** D9-1: the text this session was loaded against, kept across a rotation. */
        private const val STATE_BASELINE = "baselineTexts"
        /** B2: pending storage-permission operations (kind only; never the user's text). */
        private const val ACTION_TEMP_TXT = "ocr_temp_txt"
        private const val ACTION_TEMP_TXT_FINISH = "ocr_temp_txt_finish"
        private const val ACTION_TEMP_TXT_ALL = "ocr_temp_txt_all"
        private const val ACTION_DOC_TXT_RETRY = "ocr_doc_txt_retry"
        private const val ACTION_DOC_TXT_RETRY_FINISH = "ocr_doc_txt_retry_finish"

        fun problemOf(report: OcrIndexer.IndexReport): String? = when {
            report.unavailable -> PROBLEM_UNAVAILABLE
            report.failedPages > 0 -> PROBLEM_FAILED
            else -> null
        }
    }
}
