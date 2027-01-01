package com.scanwhirl.app.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextWatcher
import android.text.style.ForegroundColorSpan
import android.view.ContextThemeWrapper
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions
import com.google.mlkit.vision.documentscanner.GmsDocumentScanning
import com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult
import com.google.android.material.chip.Chip
import com.google.android.material.snackbar.Snackbar
import com.scanwhirl.app.R
import com.scanwhirl.app.ScanWhirlApp
import com.scanwhirl.app.databinding.ActivityScanReviewBinding
import com.scanwhirl.app.databinding.ItemReviewFilmBinding
import com.scanwhirl.app.ui.kit.SwSheet
import com.scanwhirl.app.ui.kit.SwSheetCommand
import com.scanwhirl.app.ui.kit.SwSheetCommandGroup
import com.scanwhirl.app.ui.kit.SwStyle
import com.scanwhirl.app.ui.kit.SwToolStrip
import com.scanwhirl.app.ui.pagegrid.PageThumbLoader
import com.scanwhirl.app.store.SavedCopyPolicy
import com.scanwhirl.app.store.SavedReviewConflictException
import com.scanwhirl.app.store.PendingScans
import com.scanwhirl.app.tools.ScanLauncher
import com.scanwhirl.app.tools.V2cFailureMap
import com.scanwhirl.app.tools.V2cReceiptStore
import com.scanwhirl.app.util.CategoryLabels
import com.scanwhirl.app.util.CategoryRules
import com.scanwhirl.app.util.CategoryStyle
import com.scanwhirl.app.util.DownloadSaver
import com.scanwhirl.app.util.ImageTools
import com.scanwhirl.app.util.PageOrder
import com.scanwhirl.app.util.PageReplace
import com.scanwhirl.app.util.Prefs
import com.scanwhirl.app.util.ScanFilter
import com.scanwhirl.app.util.SecureView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.ceil

/**
 * Shown after the scanner or a photo import: one review screen with two modes
 * (Review slice 1, "Index + Focus").
 *
 *  - FOCUS: one large page with "Page N of M", a numbered filmstrip, swipe or
 *    48dp arrows between pages, and labelled Crop / Rotate / Filter / Add page /
 *    More. Tapping the page (or Crop) opens the existing [PageViewerActivity]
 *    for zoom and crop; Focus comes back to the page that was on screen.
 *  - ARRANGE: the shared [com.scanwhirl.app.ui.pagegrid.PageGridView] with its
 *    2D grip drag, real page numbers, the selected page ringed, and Earlier /
 *    Later / Move to… which run the very same staging rename as a drag.
 *    Ticking checkboxes still selects several pages for bulk Rotate / Delete.
 *
 * One commit action, "Save N pages", runs the unchanged transactional
 * [saveAndFinish]. Nothing here says "saved" before that verified commit.
 * Back/discard asks for confirmation while pages exist.
 *
 * Pages live in a staging directory that is cleaned up on save or discard.
 * Per-page filters default to Enhance and are kept in `filters.txt` so the
 * full-screen view (a separate activity) sees the same choices.
 */
class ScanReviewActivity : BaseActivity() {

    private lateinit var binding: ActivityScanReviewBinding
    private val repo by lazy { (application as ScanWhirlApp).repository }

    /** Disk/export work: the real IO pool unless a test installed a dispatcher. */
    private val ioWork: kotlinx.coroutines.CoroutineDispatcher
        get() = workDispatcherOverride ?: Dispatchers.IO

    private lateinit var stagingDir: File
    private var pdfFile: File? = null
    private var pages: List<File> = emptyList()
    private var defaultName: String = "Document"
    private var saved = false
    private var saving = false

    /** Per-page filter by absolute path (missing entries default to Enhance). */
    private val filters = mutableMapOf<String, ScanFilter>()

    /** Original paths renamed to `.del` while their Undo snackbar is showing. */
    private val pendingDeletes = mutableSetOf<String>()

    /**
     * Identity of the newest delete batch. A page path can be reused, so a stale
     * snackbar callback must not commit a newer batch that happens to hold the
     * same path.
     */
    private var deleteBatchToken = 0L

    /**
     * Set when pages were added/rotated/deleted/reordered since the scan:
     * the scanner's PDF no longer matches and must be regenerated.
     */
    private var structureChanged = false

    /** T4.1: the category the rail hands to saveScan. */
    private var chosenCategory: String = CategoryRules.UNSORTED

    /** T4.1: once the owner taps a chip by hand, the title stops re-suggesting. */
    private var categoryPickedByHand = false
    private var reviewStateReady = false
    private val reviewStateHandler = Handler(Looper.getMainLooper())
    private val persistReviewStateTask = Runnable { persistReviewState() }

    /** name -> lastModified at load; a diff on resume means the pager edited files. */
    private var initialSnapshot: Map<String, Long> = emptyMap()

    private val selected = linkedSetOf<String>()

    /** Review slice 1: the page shown in Focus and ringed in Arrange (index into [pages]). */
    internal var currentIndex = 0
        private set

    /** True while the Arrange grid is the visible mode. */
    internal var arrangeMode = false
        private set

    /** A filter was changed here (filters live in filters.txt, not in file mtimes). */
    private var filtersEdited = false

    /** Pages were already edited before a configuration change re-created this screen. */
    private var editedBeforeRecreate = false

    private fun isEdited() = structureChanged || filtersEdited || editedBeforeRecreate

    /**
     * A rotate or staging rename pass is running. Page indices and file names are
     * not stable until it lands, so new page operations, the viewer and Save wait.
     */
    internal var pageOpBusy = false
        private set

    private var applyingMode = false
    private var filterProof: ReviewFilterProof? = null

    /** Page name reported by the viewer on return; resolved against the fresh list on reload. */
    private var returnedPageName: String? = null

    private val filmAdapter = FilmAdapter()

    /** One full-size decode at a time for the Focus page (bounded memory). */
    private val ownFocusExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "review-focus").apply { isDaemon = true }
    }

    /**
     * Where the Focus decode runs. [ownFocusExecutor] in the app; a test may install an executor
     * it can join (see `WorkIdle`), so the decoded-image state is read after the decode finishes.
     */
    private val focusExecutor: java.util.concurrent.Executor
        get() = focusDecodeExecutorOverride ?: ownFocusExecutor

    /** The existing full-screen viewer (zoom, crop); reports the page it closed on. */
    private val viewerLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            result.data?.getStringExtra(PageViewerActivity.RESULT_PAGE_NAME)?.let { returnedPageName = it }
        }

    private var pendingDownload: (() -> Unit)? = null
    private var pendingSaveKind: String? = null
    private var pendingSaveTarget: String? = null

    /** Latest result snackbar; used to release retake backup state on dismissal. */
    private var lastSnackbar: Snackbar? = null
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

    /** V2C: the page being retaken (kept across rotation until the capture returns). */
    private var retakeTargetIndex = -1

    /**
     * Identity of the newest retake. A page path can be retaken again while the older
     * Undo bar is still around, so an older bar's Undo or dismissal must never touch the
     * newer retake's backup.
     */
    private var retakeToken = 0L

    /**
     * V2C C2: one page is replaced through the existing ML Kit capture launcher.
     * Cancellation leaves the original page exactly as it was.
     */
    private val retakeLauncher =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
            val index = retakeTargetIndex
            retakeTargetIndex = -1
            if (result.resultCode != RESULT_OK || result.data == null || index < 0) return@registerForActivityResult
            val uris = GmsDocumentScanningResult.fromActivityResultIntent(result.data)
                ?.pages.orEmpty().mapNotNull { it.imageUri }
            if (uris.size != 1) {
                recordReceipt(
                    getString(R.string.v2c_receipt_retake_failed),
                    getString(R.string.v2c_error_unreadable)
                )
                return@registerForActivityResult
            }
            val bytes = try {
                contentResolver.openInputStream(uris.first())?.use(ImageTools::readPageBytes)
            } catch (_: Exception) {
                null
            }
            if (bytes == null) {
                recordReceipt(
                    getString(R.string.v2c_receipt_retake_failed),
                    getString(R.string.v2c_error_unreadable)
                )
            } else {
                replaceStagedPage(index, bytes)
            }
        }

    /** Another scanner batch ("Add pages"), appended to this staging folder. */
    private val scannerLauncher =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
            if (result.resultCode != RESULT_OK || result.data == null) return@registerForActivityResult
            val scanResult = GmsDocumentScanningResult.fromActivityResultIntent(result.data)
            val uris = scanResult?.pages.orEmpty().mapNotNull { it.imageUri }
            if (uris.isEmpty()) {
                recordReceipt(
                    getString(R.string.v2c_receipt_capture_failed),
                    getString(R.string.scan_no_pages)
                )
                Toast.makeText(this, R.string.scan_no_pages, Toast.LENGTH_SHORT).show()
            } else {
                appendStagedPages(uris)
            }
        }

    /** Direct gallery import ("Add from gallery"): EXIF orientation only, no crop. */
    private val galleryPagesLauncher =
        registerForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
            if (uris.isNotEmpty()) {
                appendStagedPages(uris, galleryPhotos = true)
            } else {
                Toast.makeText(this, R.string.scan_no_pages, Toast.LENGTH_SHORT).show()
            }
        }

    private val backCallback = object : OnBackPressedCallback(true) {
        override fun handleOnBackPressed() {
            if (saving || refuseWhileBusy()) return
            // Clearing the selection first is friendlier than discarding the scan.
            if (selected.isNotEmpty()) {
                clearSelection()
                return
            }
            confirmDiscard()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SecureView.applyForDocument(this, window, protected = false)
        binding = ActivityScanReviewBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.root.background = com.scanwhirl.app.ui.kit.SwStyle.workspace(this)
        binding.root.applySystemBarsPadding()
        onBackPressedDispatcher.addCallback(this, backCallback)

        stagingDir = File(intent.getStringExtra(EXTRA_STAGING) ?: return finish())
        // SW-2: a `.del` page can outlive its Undo window through a process death, including
        // a relaunch from Recents WITH saved state (no snackbar owns the markers then). A
        // configuration change already restored them in onDestroy, and tombstones keep a
        // committed delete gone - so this is safe on every entry, not only a fresh one.
        restoreOrphanedDeletes()
        pages = listStaged()
        if (pages.isEmpty()) {
            Toast.makeText(this, R.string.doc_not_found, Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        intent.getStringExtra(EXTRA_PDF)?.let { path ->
            File(path).takeIf { it.exists() && it.length() > 0 }?.let { pdfFile = it }
        }
        defaultName = intent.getStringExtra(EXTRA_NAME)?.takeIf { it.isNotBlank() } ?: "Document"
        val restored = savedInstanceState?.getString(REVIEW_STATE)?.let {
            PendingScans.decodeReviewState(stagingDir, it)
        } ?: PendingScans.latestReviewState(stagingDir)
        restored?.let {
            defaultName = it.defaultName
            chosenCategory = it.category
            categoryPickedByHand = it.categoryPickedByHand
        }
        binding.titleInput.setText(restored?.title ?: defaultName)
        setupCategoryRail()
        paintCategoryRail()
        reviewStateReady = true
        scheduleReviewState()
        loadFilters()
        initialSnapshot = snapshot()

        savedInstanceState?.let {
            currentIndex = it.getInt(STATE_CURRENT, 0)
            arrangeMode = it.getBoolean(STATE_ARRANGE, false)
            filtersEdited = it.getBoolean(STATE_FILTERS_EDITED, false)
            editedBeforeRecreate = it.getBoolean(STATE_EDITED, false)
            retakeTargetIndex = it.getInt(STATE_RETAKE_INDEX, -1)
        }
        currentIndex = currentIndex.coerceIn(0, pages.lastIndex)
        // B2: save is gated by a storage prompt on old Android. If the answer arrives on this
        // recreated screen, rebuild the commit from the token (kind + staging dir, no page bytes).
        PendingSaveAction.restore(savedInstanceState, ACTION_SAVE_REVIEW, ACTION_SAVE_REVIEW_NEW)
            ?.let { (kind, target) ->
                if (target == stagingDir.path) {
                    pendingSaveKind = kind
                    pendingSaveTarget = target
                    pendingDownload = {
                        commitSave(
                            if (kind == ACTION_SAVE_REVIEW_NEW) SavedCopyPolicy.SAVE_AS_NEW
                            else SavedCopyPolicy.ASK
                        )
                    }
                }
            }
        showLatestReceipt()

        binding.pageGrid.filterFor = { f -> filters[f.path] ?: ScanFilter.ORIGINAL }
        binding.pageGrid.checkedAt = { i -> selected.contains(pages.getOrNull(i)?.path) }
        binding.pageGrid.currentAt = { i -> i == currentIndex }
        binding.pageGrid.spanCount = 2
        binding.pageGrid.onTap = { i -> onGridTap(i) }
        binding.pageGrid.onCheckToggle = { i -> toggleSelect(i) }
        binding.pageGrid.onDropped = { from, to -> reorderStaging(from, to, announce = true) }

        setupFocus()
        setupArrange()
        fitLargeTextTools()
        binding.modeToggle.addOnButtonCheckedListener { _, id, checked ->
            if (checked && !applyingMode) setMode(arrange = id == R.id.btnModeArrange)
        }
        applyMode(animate = false)
        val back = com.scanwhirl.app.ui.kit.SwBackButton.create(this) {
            if (!saving) confirmDiscard()
        }.apply { id = R.id.swHeaderBack }
        binding.headerHost.addView(
            back,
            android.widget.LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                com.scanwhirl.app.ui.kit.SwStyle.dp(this, 48f)
            )
        )
        A11yTargets.fixTitleField(binding.titleInput)
        binding.titleInput.hint = getString(R.string.review_name_hint)
        binding.titleInput.contentDescription = getString(R.string.name_hint)

        binding.btnSelClear.setOnClickListener { clearSelection() }
        binding.btnSelRotate.setOnClickListener { rotateSelected(clockwise = true) }
        binding.btnSelDelete.setOnClickListener { deleteSelected() }
        binding.btnSelEdit.setOnClickListener {
            val path = selected.singleOrNull() ?: return@setOnClickListener
            val index = pages.indexOfFirst { it.path == path }
            if (index >= 0) {
                showPage(index)
                setMode(arrange = false)
            }
        }
        // Same transactional save as ever; it only waits for a running rename to land.
        binding.btnSavePdf.setOnClickListener { if (!refuseWhileBusy()) saveAndFinish() }
    }

    override fun onResume() {
        super.onResume()
        if (saved || !::stagingDir.isInitialized) return
        // The full-screen view may have discarded the scan (last page deleted).
        if (!stagingDir.exists()) {
            finish()
            return
        }
        reloadFromDisk()
        // A configuration change may recreate this screen while an old instance's
        // bounded IO job finishes a staged page. The shared lease prevents other writes;
        // refresh after the lease settles, including any page that landed during teardown.
        val pendingAppend = activeAppends[stagingDir.absolutePath]
        if (pendingAppend != null) lifecycleScope.launch {
            val count = pendingAppend.await()
            if (!saved && !isDestroyed && stagingDir.isDirectory) {
                if (count > 0) {
                    pdfFile = null
                    structureChanged = true
                }
                reloadFromDisk()
            }
        }
    }

    override fun onDestroy() {
        filterProof?.close()
        filterProof = null
        ownFocusExecutor.shutdown()
        reviewStateHandler.removeCallbacks(persistReviewStateTask)
        if (!saved) {
            if (isChangingConfigurations) {
                // SW-2: a rotation / font / theme change is not the end of the Undo window.
                // Put the hidden pages back instead of committing them; the recreated screen
                // starts with a clean, complete page list.
                restorePendingDeletes()
            } else {
                // Leaving the screen for good makes any pending page delete permanent.
                commitPendingDeletes(pendingDeletes.toList())
            }
        }
        // After a verified save the pending deletes are already final: never restore them,
        // even if a configuration change tears this screen down while AutoExport runs.
        if (saved || isFinishing) clearRetakeBackups()
        super.onDestroy()
    }

    /** SW-2: renames every pending `.del` page back and forgets the batch. */
    private fun restorePendingDeletes() {
        val paths = pendingDeletes.toList()
        pendingDeletes.clear()
        paths.forEach { path ->
            val hidden = File(path + DEL_SUFFIX)
            if (hidden.exists()) stagingRename(hidden, File(path))
        }
    }

    /**
     * SW-2: a `.del` page left behind by a process death is put back on a fresh open.
     * A `.gone` tombstone marks a delete that really committed but could not unlink its
     * hidden file: that one stays deleted. A page that cannot be renamed back is kept
     * on disk (never deleted) and retried on the next open.
     */
    private fun restoreOrphanedDeletes() {
        stagingDir.listFiles { f -> f.name.endsWith(DEL_SUFFIX) }?.forEach { hidden ->
            val original = File(hidden.path.removeSuffix(DEL_SUFFIX))
            val tombstone = File(original.path + TOMBSTONE_SUFFIX)
            if (tombstone.exists()) {
                // Only drop the tombstone once the hidden file is really gone; otherwise
                // the next open would resurrect a committed delete.
                if (hidden.delete()) tombstone.delete()
            } else if (!original.exists()) {
                stagingRename(hidden, original)
            }
        }
    }

    private fun currentTitle(): String =
        binding.titleInput.text?.toString()?.trim().orEmpty().ifBlank { defaultName }

    private fun reviewState() = PendingScans.ReviewState(
        binding.titleInput.text?.toString().orEmpty(), defaultName, chosenCategory, categoryPickedByHand
    )

    private fun scheduleReviewState() {
        if (!reviewStateReady || saved || saving) return
        reviewStateHandler.removeCallbacks(persistReviewStateTask)
        reviewStateHandler.postDelayed(persistReviewStateTask, 350)
    }

    /** Lifecycle flush is submitted immediately and outlives this Activity.
     * Force-kill before the debounce/flush completes can still lose the last characters.
     */
    private fun persistReviewState() {
        reviewStateHandler.removeCallbacks(persistReviewStateTask)
        if (!reviewStateReady || saved || saving) return
        // Discarded elsewhere (the viewer deleted the last page): nothing left to describe,
        // and a failed write there must not be reported as lost metadata.
        if (!stagingDir.isDirectory) return
        val write = PendingScans.queueReviewState(stagingDir, reviewState())
        (application as ScanWhirlApp).appScope.launch {
            try {
                withContext(ioWork) { write.get() }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    if (!isDestroyed && !saved && stagingDir.isDirectory) Toast.makeText(this@ScanReviewActivity,
                        R.string.review_state_failed, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    override fun onPause() {
        persistReviewState()
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt(STATE_CURRENT, currentIndex)
        outState.putBoolean(STATE_ARRANGE, arrangeMode)
        outState.putBoolean(STATE_FILTERS_EDITED, filtersEdited)
        outState.putBoolean(STATE_EDITED, isEdited())
        outState.putInt(STATE_RETAKE_INDEX, retakeTargetIndex)
        // B2: the pending commit's lambda cannot be saved; persist only its operation token.
        PendingSaveAction.save(outState, pendingSaveKind, pendingSaveTarget)
        if (reviewStateReady) {
            outState.putString(REVIEW_STATE, PendingScans.encodeReviewState(stagingDir, reviewState()))
            persistReviewState()
        }
        super.onSaveInstanceState(outState)
    }

    // ------------------------------------------------------------------
    // Category rail (T4.1)
    // ------------------------------------------------------------------

    /**
     * Single-select chips under the title. Pre-selects
     * [CategoryRules.classify] of the current name, re-suggests live as the
     * name changes, and stops doing so the moment a chip is tapped by hand.
     */
    private fun setupCategoryRail() {
        // Scoped context so only these chips pick up Widget.ScanWhirl.Chip
        // (same pattern as Home's filter rail).
        val ctx = ContextThemeWrapper(this, R.style.ThemeOverlay_ScanWhirl_ChipRail)
        for (cat in CategoryRules.ALL) {
            val chip = Chip(ctx).apply {
                id = android.view.View.generateViewId()
                tag = cat
                text = CategoryLabels.display(ctx, cat)
                setOnClickListener { pickCategory(cat) }
            }
            binding.categoryRail.addView(chip)
        }
        // The last chip must not be cut at the right edge of the rail.
        val end = (16 * resources.displayMetrics.density).toInt()
        binding.categoryRail.setPadding(
            binding.categoryRail.paddingLeft,
            binding.categoryRail.paddingTop,
            end,
            binding.categoryRail.paddingBottom
        )
        binding.titleInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                suggestCategoryFromTitle()
                scheduleReviewState()
            }
        })
        suggestCategoryFromTitle()
    }

    /** Manual pick wins: the name stops re-suggesting (T4.1). */
    private fun pickCategory(cat: String) {
        categoryPickedByHand = true
        chosenCategory = cat
        paintCategoryRail()
        scheduleReviewState()
    }

    /** Live suggestion from the title — until the owner picks by hand. */
    private fun suggestCategoryFromTitle() {
        if (categoryPickedByHand) return
        chosenCategory = CategoryRules.classify(currentTitle())
        paintCategoryRail()
    }

    /**
     * One checked chip at a time; the hint shows while nothing is selected.
     * The chosen chip is painted in its category colour with a tick, so the
     * choice is visible on screen (WP-05 gate caveat 1), not only in the saved badge.
     */
    private fun paintCategoryRail() {
        val rail = binding.categoryRail
        for (i in 0 until rail.childCount) {
            val chip = rail.getChildAt(i) as Chip
            val active = chip.tag == chosenCategory
            chip.isChecked = active
            paintCategoryChip(chip, chip.tag as String, active)
        }
        binding.categoryCaption.isVisible = chosenCategory == CategoryRules.UNSORTED
        if (::stagingDir.isInitialized) renderStatus()
    }

    private fun paintCategoryChip(chip: Chip, cat: String, active: Boolean) {
        val color = CategoryStyle.color(cat, this)
        val density = resources.displayMetrics.density
        chip.chipBackgroundColor = ColorStateList.valueOf(
            if (active) (color and 0x00FFFFFF) or (0x33 shl 24)
            else ContextCompat.getColor(this, R.color.rv_surface)
        )
        chip.chipStrokeColor = ColorStateList.valueOf(
            if (active) color else ContextCompat.getColor(this, R.color.rv_hairline)
        )
        chip.chipStrokeWidth = (if (active) 2f else 1f) * density
        chip.setTextColor(if (active) color else ContextCompat.getColor(this, R.color.rv_ink_2))
        chip.setTypeface(null, if (active) Typeface.BOLD else Typeface.NORMAL)
        chip.isCheckedIconVisible = active
        if (active) {
            chip.setCheckedIconResource(R.drawable.ic_check)
            chip.checkedIconTint = ColorStateList.valueOf(color)
        }
    }

    // ------------------------------------------------------------------
    // Staging folder
    // ------------------------------------------------------------------

    private fun listStaged(): List<File> =
        stagingDir.listFiles { f -> f.extension.equals("jpg", true) }
            ?.sortedWith(PageOrder.comparator)
            ?: emptyList()

    private fun snapshot(): Map<String, Long> =
        pages.associate { it.path to it.lastModified() }

    /** Re-reads pages + filters from disk (after the pager edited them). */
    internal fun reloadFromDisk() {
        pages = listStaged()
        if (pages.isEmpty()) {
            Toast.makeText(this, R.string.doc_not_found, Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        if (snapshot() != initialSnapshot) structureChanged = true
        val previousFilters = filters.toMap()
        loadFilters()
        // Edit can change the saved preset without ever modifying a staged JPEG.
        if (filters.any { (page, filter) -> previousFilters[page]?.let { it != filter } == true }) {
            filtersEdited = true
        }
        selected.retainAll(pages.map { it.path }.toSet())
        // Back from the viewer: Focus returns to the page that was on screen there.
        returnedPageName?.let { name ->
            pages.indexOfFirst { it.name == name }.takeIf { it >= 0 }?.let { currentIndex = it }
        }
        returnedPageName = null
        currentIndex = currentIndex.coerceIn(0, pages.lastIndex)
        binding.pageGrid.submit(pages)
        updateSelectionUi()
        renderPages()
    }

    /** Rebuilds the filter map: file entries win, missing pages default to Enhance. */
    private fun loadFilters() {
        val fromFile = File(stagingDir, FILTERS_FILE).takeIf { it.exists() }
            ?.readText()?.lineSequence()
            ?.mapNotNull { line ->
                val parts = line.split('=', limit = 2)
                if (parts.size == 2) parts[0] to ScanFilter.fromId(parts[1]) else null
            }?.toMap()
            ?: emptyMap()
        filters.clear()
        pages.forEach { filters[it.path] = fromFile[it.name] ?: ScanFilter.ORIGINAL }
    }

    // ------------------------------------------------------------------
    // Grid interactions: tap / multi-select / drag
    // ------------------------------------------------------------------

    private fun openPageViewer(index: Int, crop: Boolean = false) {
        if (refuseWhileBusy() || index !in pages.indices) return
        viewerLauncher.launch(
            if (crop) PageViewerActivity.stagingCropIntent(this, stagingDir.path, index)
            else PageViewerActivity.stagingIntent(this, stagingDir.path, index)
        )
    }

    /** Arrange: tap to toggle selection; Edit opens the selected page in Focus. */
    private fun onGridTap(index: Int) {
        if (index in pages.indices) toggleSelect(index)
    }

    /** Ticks/untick a page. Called by the grid checkbox. */
    internal fun toggleSelect(index: Int) {
        val path = pages.getOrNull(index)?.path ?: return
        if (!selected.remove(path)) selected.add(path)
        updateSelectionUi()
        binding.pageGrid.refresh()
    }

    internal fun clearSelection() {
        selected.clear()
        updateSelectionUi()
        binding.pageGrid.refresh()
    }

    private fun updateSelectionUi() {
        val count = selected.size
        // ONE fixed-height row: the hint when nothing is ticked, the count + labelled Edit /
        // Delete when pages are. The grid never jumps between the two states.
        if (count == 0) {
            binding.selCount.setText(R.string.vw14_arrange_hint)
            binding.selCount.setTextColor(ContextCompat.getColor(this, R.color.tok_text_3))
        } else {
            binding.selCount.text =
                resources.getQuantityString(R.plurals.selected_count, count, count)
            binding.selCount.setTextColor(ContextCompat.getColor(this, R.color.tok_text))
        }
        binding.btnSelEdit.isVisible = count > 0
        binding.btnSelEdit.isEnabled = count == 1
        binding.btnSelDelete.isVisible = count > 0
        // The retired bars never show.
        binding.selectBar.isVisible = false
        binding.arrangeTools.isVisible = false
    }

    /**
     * Persists a move (grip drag, Earlier / Later / Move to…, or its Undo): the new
     * order becomes the staging order through the same rename pass in every case.
     */
    internal fun reorderStaging(from: Int, to: Int, announce: Boolean = false) {
        if (from !in pages.indices || to !in pages.indices || from == to) return
        if (refuseWhileBusy()) {
            reloadFromDisk() // a drag already moved the cell on screen: put it back
            return
        }
        pageOpBusy = true
        // After renumbering, an old retake's pathname may belong to another page.
        retakeToken++
        val newCurrent = movedIndex(currentIndex, from, to)
        val countAtMove = pages.size
        lifecycleScope.launch {
            try {
                val moved = pages.toMutableList().apply { add(to, removeAt(from)) }
                val renumbered = moved.mapIndexed { i, f ->
                    String.format(Locale.ROOT, "page_%03d.jpg", i) to
                        (filters[f.path] ?: ScanFilter.ORIGINAL)
                }
                withContext(ioWork) {
                    clearRetakeBackups()
                    // Any pending delete must land first (its .del may collide).
                    commitPendingDeletes(pendingDeletes.toList())
                    val tmpNames = mutableListOf<Pair<File, File>>() // tmp -> original name
                    try {
                        moved.forEachIndexed { i, f ->
                            val tmp = File(stagingDir, String.format(Locale.ROOT, "tmp_%03d.jpg", i))
                            if (!stagingRename(f, tmp)) throw IOException("Could not move ${f.name}")
                            tmpNames += tmp to f
                        }
                        tmpNames.forEachIndexed { i, (tmp, _) ->
                            val target = File(stagingDir, String.format(Locale.ROOT, "page_%03d.jpg", i))
                            if (!stagingRename(tmp, target)) throw IOException("Could not name ${target.name}")
                        }
                    } catch (t: Throwable) {
                        // SW-2: a failed rename must never leave a half-renamed folder or a
                        // silently changed order. Two phases: first put every already-named
                        // page back under its tmp name (freeing all original names again),
                        // then every tmp back under its original name.
                        tmpNames.forEachIndexed { i, (tmp, _) ->
                            val named = File(stagingDir, String.format(Locale.ROOT, "page_%03d.jpg", i))
                            if (!tmp.exists() && named.exists()) stagingRename(named, tmp)
                        }
                        tmpNames.forEach { (tmp, original) ->
                            if (tmp.exists() && !original.exists()) stagingRename(tmp, original)
                        }
                        throw t
                    }
                }
                // Filters follow their files through the renumbering.
                renumbered.forEach { (name, filter) ->
                    filters[File(stagingDir, name).path] = filter
                }
                structureChanged = true
                // Write the renumbered map directly: `pages` is stale until reload.
                File(stagingDir, FILTERS_FILE).writeText(
                    renumbered.joinToString("\n") { (name, filter) -> "$name=${filter.id}" }
                )
                pageOpBusy = false
                currentIndex = newCurrent
                reloadFromDisk()
                if (announce) {
                    haptic(confirmHaptic())
                    snack(getString(R.string.review_moved, to + 1)) {
                        if (pages.size == countAtMove) reorderStaging(to, from)
                    }
                }
            } catch (e: Exception) {
                pageOpBusy = false
                Toast.makeText(
                    this@ScanReviewActivity,
                    getString(R.string.page_op_failed, e.message),
                    Toast.LENGTH_LONG
                ).show()
                reloadFromDisk()
            }
        }
    }

    // ------------------------------------------------------------------
    // Multi-select: rotate / delete
    // ------------------------------------------------------------------

    /** The ticked pages, or — with nothing ticked — the current page. */
    private fun actionTargets(): List<File> =
        if (selected.isNotEmpty()) pages.filter { it.path in selected }
        else listOfNotNull(pages.getOrNull(currentIndex))

    private fun rotateSelected(clockwise: Boolean) {
        rotatePages(actionTargets(), clockwise, announce = selected.isEmpty())
    }

    /** Rotates real page files in place (ImageTools.rotate90); Undo turns them back. */
    private fun rotatePages(targets: List<File>, clockwise: Boolean, announce: Boolean) {
        if (targets.isEmpty() || refuseWhileBusy()) return
        pageOpBusy = true
        val shownIndex = currentIndex
        lifecycleScope.launch {
            try {
                withContext(ioWork) { targets.forEach { ImageTools.rotate90(it, clockwise) } }
                targets.forEach { PageThumbLoader.invalidate(it) }
                structureChanged = true
                pageOpBusy = false
                reloadFromDisk()
                if (announce) {
                    haptic(confirmHaptic())
                    snack(getString(R.string.review_rotated, shownIndex + 1)) {
                        if (targets.all { it.exists() }) rotatePages(targets, !clockwise, announce = false)
                    }
                }
            } catch (e: Exception) {
                pageOpBusy = false
                Toast.makeText(
                    this@ScanReviewActivity,
                    getString(R.string.page_op_failed, e.message),
                    Toast.LENGTH_LONG
                ).show()
                reloadFromDisk()
            }
        }
    }

    /**
     * Deletes the selection with one Undo snackbar: files are renamed to
     * `.del` immediately (hidden everywhere) and only really go when the
     * snackbar times out, is replaced, or the screen closes. Deleting every
     * page means discarding the scan — confirmed first.
     */
    internal fun deleteSelected() {
        val victims = actionTargets()
        if (victims.isEmpty()) return
        if (victims.size >= pages.size) {
            confirmDiscard()
            return
        }
        if (refuseWhileBusy()) return
        // This snackbar replaces any previous one: the old Undo window is over.
        commitPendingDeletes(pendingDeletes.toList())
        val firstVictim = pages.indexOf(victims.first())
        // SW-2: a failed rename must not be reported as a deletion. Only pages that
        // really became `.del` join the pending batch (and can be undone/committed).
        val hidden = mutableListOf<String>()
        victims.forEach { victim ->
            if (hideForDelete(victim)) hidden += victim.path
        }
        if (hidden.size != victims.size) {
            Toast.makeText(
                this,
                getString(R.string.page_op_failed, getString(R.string.review_page_hide_failed)),
                Toast.LENGTH_LONG
            ).show()
        }
        if (hidden.isEmpty()) {
            reloadFromDisk()
            return
        }
        pendingDeletes.addAll(hidden)
        selected.clear()
        // Stay at the same place: the next page slides into view.
        currentIndex = firstVictim.coerceIn(0, (pages.size - hidden.size - 1).coerceAtLeast(0))
        reloadFromDisk()
        haptic(rejectHaptic())

        val batch = hidden.toList()
        val token = ++deleteBatchToken
        styled(Snackbar.make(binding.root, R.string.page_deleted, Snackbar.LENGTH_LONG))
            .setAction(R.string.undo) {
                if (token == deleteBatchToken && pendingDeletes.containsAll(batch)) undoDeletes(batch)
            }
            .addCallback(object : Snackbar.Callback() {
                override fun onDismissed(transientBottomBar: Snackbar?, event: Int) {
                    // SW-2: a teardown (rotation, font/theme change) also dismisses the bar.
                    // Only a real timeout or a replacement may commit, and only for pages
                    // that are still pending - never for ones an Undo already restored.
                    if (event == DISMISS_EVENT_ACTION) return
                    if (isChangingConfigurations || isDestroyed) return
                    // A reused path may make an OLD bar's batch look pending again:
                    // only the newest batch may commit.
                    if (token != deleteBatchToken) return
                    if (!pendingDeletes.containsAll(batch)) return
                    commitPendingDeletes(batch)
                }
            })
            .show()
    }

    private fun undoDeletes(paths: Collection<String>) {
        var failed = 0
        paths.forEach { path ->
            val hidden = File(path + DEL_SUFFIX)
            if (!hidden.exists()) {
                pendingDeletes.remove(path)
                return@forEach
            }
            val restored = stagingRename(hidden, File(path)) || run {
                // A rename can fail on a momentarily full or busy volume. Copying is the
                // same recovery promise the viewer's orphan path makes: the page comes
                // back, then the hidden marker goes. The copy goes to a temp file and is
                // renamed into place, so a failed copy never leaves a truncated page.
                val temp = File(path + ".restore")
                try {
                    hidden.copyTo(temp, overwrite = true)
                    if (temp.length() != hidden.length()) {
                        temp.delete()
                        false
                    } else if (!stagingRename(temp, File(path))) {
                        temp.delete()
                        false
                    } else {
                        hidden.delete()
                        true
                    }
                } catch (_: Exception) {
                    temp.delete()
                    false
                }
            }
            if (restored) {
                pendingDeletes.remove(path)
            } else {
                // A failed Undo must never leave the page marked for a later delete:
                // the `.del` file stays on disk and is restored on the next fresh open.
                pendingDeletes.remove(path)
                failed++
            }
        }
        reloadFromDisk()
        if (failed > 0) {
            Toast.makeText(
                this,
                getString(R.string.page_op_failed, getString(R.string.review_page_restore_failed)),
                Toast.LENGTH_LONG
            ).show()
        }
    }

    /** Deletes the `.del` files of [paths] for good (no-op when already gone). */
    internal fun commitPendingDeletes(paths: Collection<String>) {
        paths.forEach { path ->
            pendingDeletes.remove(path)
            val hidden = File(path + DEL_SUFFIX)
            if (!hidden.exists()) return@forEach
            if (!hidden.delete()) {
                // The delete is committed but the unlink failed: a tombstone keeps a
                // later fresh open from resurrecting it as an orphan.
                runCatching { File(path + TOMBSTONE_SUFFIX).writeText("1") }
            }
        }
    }

    /**
     * SW-2: hides [victim] for the Undo window without losing an older file at the
     * same (re-usable) page path.
     *
     * A path can be reused after a committed delete, so the sidecars beside it may
     * belong to an earlier incarnation:
     *  - An existing `.del` is never renamed over: `renameTo` would silently replace
     *    it and the older page would be gone. Only a `.del` already marked by a
     *    `.gone` tombstone is a committed delete and may be dropped; an unmarked one
     *    is an orphan the next open restores, so this hide is refused (page kept).
     *  - A `.gone` tombstone must be gone BEFORE the rename. If it survived, a later
     *    open would take the fresh Undo-pending `.del` for a committed delete and
     *    remove the new page. When the marker cannot be removed, nothing is hidden.
     *
     * Returns true only when the page is safely at `<page>.del`.
     */
    private fun hideForDelete(victim: File): Boolean {
        val hidden = File(victim.path + DEL_SUFFIX)
        val tombstone = File(victim.path + TOMBSTONE_SUFFIX)
        if (hidden.exists()) {
            // No tombstone: keep the older file for a later restore and leave the
            // page visible instead of overwriting it.
            if (!tombstone.exists() || !hidden.delete()) return false
        }
        // Also retries a tombstone whose `.del` was already cleaned up.
        if (tombstone.exists() && !tombstone.delete()) return false
        return stagingRename(victim, hidden)
    }

    // ------------------------------------------------------------------
    // Review slice 1: Focus + Arrange
    // ------------------------------------------------------------------

    @android.annotation.SuppressLint("ClickableViewAccessibility") // taps re-dispatch performClick()
    /**
     * At 200% text the stacked icon+label tool buttons need ~74dp, which squeezes the page stage
     * and can clip the rail. Put the glyph beside the label instead: the rail scrolls
     * horizontally, every target stays >=48dp, and the labels stay on one line.
     */
    private fun fitLargeTextTools() {
        if (resources.configuration.fontScale < 1.8f) return
        val density = resources.displayMetrics.density
        val ids = listOf(
            R.id.btnToolCrop, R.id.btnToolRotate, R.id.btnToolFilter,
            R.id.btnToolAdd, R.id.btnToolDelete, R.id.btnToolRetake,
            R.id.btnArrEarlier, R.id.btnArrLater, R.id.btnArrMove,
            R.id.btnArrEdit, R.id.btnArrDelete
        )
        ids.forEach { id ->
            val button = findViewById<com.google.android.material.button.MaterialButton>(id)
                ?: return@forEach
            button.iconGravity =
                com.google.android.material.button.MaterialButton.ICON_GRAVITY_TEXT_START
            button.iconPadding = (6 * density).toInt()
            button.minHeight = (48 * density).toInt()
        }
    }

    private fun setupFocus() {
        binding.filmstrip.layoutManager =
            LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        binding.filmstrip.adapter = filmAdapter
        binding.filmstrip.itemAnimator = null

        binding.btnPrevPage.setOnClickListener { showPage(currentIndex - 1) }
        binding.btnNextPage.setOnClickListener { showPage(currentIndex + 1) }
        binding.focusImage.setOnClickListener { openPageViewer(currentIndex) }
        val swipeMin = 48f * resources.displayMetrics.density
        val gestures = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean =
                binding.focusImage.performClick()
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                val dx = e2.x - (e1?.x ?: e2.x)
                if (abs(dx) < swipeMin || abs(vx) < abs(vy)) return false
                showPage(if (dx < 0) currentIndex + 1 else currentIndex - 1)
                return true
            }
        })
        // Swipe = next/previous page, tap = open the zoomable viewer (also via TalkBack click).
        binding.focusImage.setOnTouchListener { _, e -> gestures.onTouchEvent(e) }

        binding.btnToolCrop.setOnClickListener { openPageViewer(currentIndex, crop = true) }
        binding.btnToolRotate.setOnClickListener {
            rotatePages(listOfNotNull(pages.getOrNull(currentIndex)), clockwise = true, announce = true)
        }
        binding.btnToolFilter.setOnClickListener { chooseFilterForCurrent() }
        binding.btnToolAdd.setOnClickListener { showAddMenu() }
        binding.btnToolDelete.setOnClickListener {
            pages.getOrNull(currentIndex)?.let { deletePage(it) }
        }
        binding.btnToolRetake.setOnClickListener { showRetakeSheet() }

        // The full-width modern workspace privileges the paper and exposes only
        // complete direct controls. Retake/Delete don't need a half-visible duplicate.
        // Preserve the scroll rail + its no-drag menu in constrained layouts.
        focusActionsFit = hasFullReviewToolRow()
        if (focusActionsFit) placeOptionalCategoriesAfterPaper()

        val strip = SwToolStrip.tools(
            this,
            (if (focusActionsFit) reviewFocusActions.take(4) else reviewFocusActions).map { action ->
                SwToolStrip.ToolItem(action.icon, getString(action.label)) { runReviewAction(action) }
            },
            fadeColor = SwStyle.color(this, R.color.rv_bg)
        )
        binding.focusTools.addView(
            strip,
            android.widget.FrameLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        binding.museReviewMore.apply {
            contentDescription = getString(R.string.kit_more_tools)
            background = SwStyle.rounded(this@ScanReviewActivity,
                SwStyle.color(this@ScanReviewActivity, R.color.tok_surface), 12f,
                SwStyle.color(this@ScanReviewActivity, R.color.tok_hairline_functional))
            foreground = SwStyle.pressRipple(this@ScanReviewActivity, 12f)
            setOnFocusChangeListener { v, focused ->
                v.foreground = if (focused) SwStyle.focusOutline(this@ScanReviewActivity, 12f)
                    else SwStyle.pressRipple(this@ScanReviewActivity, 12f)
            }
            SwStyle.asButton(this)
            setOnClickListener { openFocusToolsMenu() }
        }
    }

    private data class ReviewFocusAction(
        val key: String,
        val label: Int,
        val icon: Int,
        val button: Int,
        val destructive: Boolean = false
    )

    private val reviewFocusActions = listOf(
        ReviewFocusAction("crop", R.string.crop_action, R.drawable.ic_sw_crop, R.id.btnToolCrop),
        ReviewFocusAction("rotate", R.string.review_tool_rotate, R.drawable.ic_sw_rotate, R.id.btnToolRotate),
        ReviewFocusAction("filter", R.string.filter_action, R.drawable.ic_sw_filter, R.id.btnToolFilter),
        ReviewFocusAction("add", R.string.review_tool_add, R.drawable.ic_sw_add_page, R.id.btnToolAdd),
        ReviewFocusAction("delete", R.string.delete, R.drawable.ic_sw_delete, R.id.btnToolDelete, destructive = true),
        ReviewFocusAction("retake", R.string.vw14_retake, R.drawable.ic_sym_photo_camera, R.id.btnToolRetake)
    )

    private var focusActionsFit = false

    private fun hasFullReviewToolRow(): Boolean {
        val width = resources.configuration.screenWidthDp
        if (width < 400) return false
        val more = binding.museReviewMore
        val label = ceil(more.paint.measureText(more.text.toString()).toDouble()).toInt()
        val moreWidth = maxOf(more.minimumWidth, label + more.paddingStart + more.paddingEnd)
        val railWidth = SwStyle.dp(this, SwStyle.STRIP_CELL_DP) * 4
        val gapsAndOuterRails = SwStyle.dp(this, 4f) + 2 * SwStyle.dp(this, SwStyle.RAIL_DP)
        val available = minOf(SwStyle.dp(this, width.toFloat()), resources.displayMetrics.widthPixels)
        return railWidth + moreWidth + gapsAndOuterRails <= available
    }

    private fun placeOptionalCategoriesAfterPaper() {
        val categories = binding.categoryBlock
        (categories.parent as ViewGroup).removeView(categories)
        // Focus already supplies the same 16dp horizontal rail.
        categories.setPaddingRelative(0, categories.paddingTop, 0, categories.paddingBottom)
        binding.museReviewOptionalMeta.addView(categories, ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        binding.museReviewOptionalMeta.isVisible = true
    }

    private fun runReviewAction(action: ReviewFocusAction) {
        binding.root.findViewById<View>(action.button).performClick()
    }

    /** More holds only overflow when the direct controls fit, otherwise offers a no-drag route. */
    private fun openFocusToolsMenu() {
        if (refuseWhileBusy() || pages.isEmpty()) return
        val commands = if (focusActionsFit) reviewFocusActions.drop(4) else reviewFocusActions
        val groups = commands.groupBy { it.destructive }.toSortedMap()
            .values.map { actions ->
                SwSheetCommandGroup(null, actions.map {
                    SwSheetCommand(it.key, getString(it.label), it.icon, destructive = it.destructive)
                })
            }
        lateinit var menu: SwSheet
        menu = SwSheet.builder(this)
            .setTitle(R.string.kit_more_tools)
            .setCommands(groups) { id ->
                menu.dismiss()
                commands.firstOrNull { it.key == id }?.let(::runReviewAction)
            }
            .setSecondary(android.R.string.cancel)
            .build()
            .setOnDismissListener { binding.museReviewMore.requestFocus() }
        if (SecureView.isSecure(window)) menu.secure()
        menu.show()
    }

    private fun setupArrange() {
        binding.btnArrEarlier.setOnClickListener {
            reorderStaging(currentIndex, currentIndex - 1, announce = true)
        }
        binding.btnArrLater.setOnClickListener {
            reorderStaging(currentIndex, currentIndex + 1, announce = true)
        }
        binding.btnArrMove.setOnClickListener { showMoveTo() }
        binding.btnArrEdit.setOnClickListener { setMode(arrange = false) }
        binding.btnArrDelete.setOnClickListener {
            pages.getOrNull(currentIndex)?.let { deletePage(it) }
        }
        // Reorder starts from the handle on each tile; a tap toggles selection.
        binding.pageGrid.handleReorder = true
    }

    /** Switches Focus <-> Arrange; the current page and the order carry across. */
    internal fun setMode(arrange: Boolean) {
        if (arrangeMode == arrange) return
        arrangeMode = arrange
        haptic(HapticFeedbackConstants.CLOCK_TICK)
        applyMode(animate = true)
    }

    private fun applyMode(animate: Boolean) {
        applyingMode = true
        binding.modeToggle.check(if (arrangeMode) R.id.btnModeArrange else R.id.btnModeFocus)
        applyingMode = false
        val show = if (arrangeMode) binding.arrangePanel else binding.focusPanel
        val hide = if (arrangeMode) binding.focusPanel else binding.arrangePanel
        hide.animate().cancel()
        hide.isVisible = false
        hide.alpha = 1f
        show.isVisible = true
        binding.categoryBlock.isVisible = !arrangeMode
        if (animate) {
            show.alpha = 0f
            show.animate().alpha(1f).setDuration(180L).start()
        }
        if (arrangeMode) binding.pageGrid.scrollToPage(currentIndex)
        else if (pages.isNotEmpty()) renderCurrent()
        if (!arrangeMode) binding.focusPanel.post { ensureStageMinHeight() }
    }

    /**
     * F1-FIT: the Focus panel scrolls once the labels no longer fit (200 % text
     * on a narrow phone). A weight-1 stage then measures to zero, which would
     * hide the page completely, so it keeps a real preview height instead.
     */
    private fun ensureStageMinHeight() {
        val stage = binding.focusStage
        val min = (160 * resources.displayMetrics.density).toInt()
        if (stage.height < min && stage.layoutParams.height != min) {
            stage.layoutParams = stage.layoutParams.also { it.height = min }
        }
    }

    /** Makes [index] the current page (Focus page, filmstrip ring, Arrange ring). */
    internal fun showPage(index: Int) {
        if (index !in pages.indices || index == currentIndex) return
        val old = currentIndex
        currentIndex = index
        filmAdapter.notifyItemChanged(old)
        filmAdapter.notifyItemChanged(index)
        binding.pageGrid.refresh()
        haptic(HapticFeedbackConstants.CLOCK_TICK)
        renderCurrent()
        renderStatus()
    }

    /** Everything that depends on the page list (after any reload). */
    private fun renderPages() {
        if (pages.isEmpty()) return
        currentIndex = currentIndex.coerceIn(0, pages.lastIndex)
        filmAdapter.notifyDataSetChanged()
        binding.btnSavePdf.text =
            resources.getQuantityString(R.plurals.review_save_pages, pages.size, pages.size)
        // L2-03: no unenforced "Order looks right" ritual. One honest hint stays
        // visible in Arrange; the accessible Earlier/Later/Move to actions remain.
        renderStatus()
        renderCurrent()
    }

    private fun renderCurrent() {
        val n = pages.size
        val i = currentIndex
        // L2-03: the page position now lives in the single reviewStatus line.
        // pageStatus is an empty, hidden legacy node; no duplicate status is shown.
        binding.modeToggle.isVisible = n > 1 || arrangeMode
        binding.filmstrip.isVisible = n > 1
        binding.btnPrevPage.isVisible = n > 1
        binding.btnNextPage.isVisible = n > 1
        binding.btnPrevPage.isEnabled = i > 0
        binding.btnNextPage.isEnabled = i < n - 1
        binding.btnPrevPage.alpha = if (i > 0) 1f else 0.3f
        binding.btnNextPage.alpha = if (i < n - 1) 1f else 0.3f
        binding.btnArrEarlier.isEnabled = i > 0
        binding.btnArrLater.isEnabled = i < n - 1
        binding.btnArrMove.isEnabled = n > 1
        binding.focusImage.contentDescription = getString(R.string.review_preview_desc, i + 1, n)
        binding.filmstrip.scrollToPosition(i)
        if (arrangeMode) binding.pageGrid.scrollToPage(i)
        pages.getOrNull(i)?.let { loadFocusImage(it) }
    }

    /**
     * L2-03: one status line — "Page %1$d of %2$d · <category> · Not saved yet".
     * The separate page counter stays as a hidden compatibility node; the owner
     * sees only this line, and it always names the unsaved state honestly.
     */
    private fun renderStatus() {
        val text = SpannableStringBuilder()
        text.append(getString(R.string.ux130_l2_review_status, currentIndex + 1, pages.size))
        if (chosenCategory != CategoryRules.UNSORTED) {
            text.append(" · ").append(CategoryLabels.display(this, chosenCategory))
        }
        text.append(" · ")
        text.append(
            getString(
                if (isEdited()) R.string.review_status_edited
                else R.string.review_status_unsaved
            ),
            ForegroundColorSpan(ContextCompat.getColor(this, R.color.rv_warn)),
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        binding.reviewStatus.text = text
    }

    /**
     * Shows the current page large. A cached filmstrip thumb appears at once; one
     * display-size decode (never the raw file at full size) replaces it. A tag guard
     * drops late results when the owner has already moved on.
     */
    private fun loadFocusImage(file: File) {
        val filter = filters[file.path] ?: ScanFilter.ORIGINAL
        val key = "${file.path}|${file.lastModified()}|${file.length()}|${filter.id}"
        val view = binding.focusImage
        if (view.tag == key) return
        view.tag = key
        view.setImageBitmap(PageThumbLoader.cached(file, FILM_THUMB_PX, filter))
        binding.focusError.isVisible = false
        binding.focusLoading.isVisible = true
        val target = focusTargetPx()
        try {
            focusExecutor.execute {
                val shown: Bitmap? = try {
                    ReviewFilterProof.decodePage(file, target, filter)
                } catch (_: Throwable) {
                    null // unreadable or out of memory: say so, never crash Review
                }
                runOnUiThread {
                    if (isDestroyed || view.tag != key) return@runOnUiThread
                    binding.focusLoading.isVisible = false
                    if (shown != null) {
                        view.setImageBitmap(shown)
                    } else {
                        view.setImageDrawable(null)
                        binding.focusError.isVisible = true
                    }
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            // Screen is closing.
        }
    }

    private fun focusTargetPx(): Int {
        val v = binding.focusImage
        val longest = maxOf(v.width, v.height).takeIf { it > 0 }
            ?: maxOf(resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels) / 2
        return longest.coerceIn(800, 1600)
    }

    /** Filter proof stays read-only; only Apply updates the existing per-page staging choice. */
    private fun chooseFilterForCurrent() {
        val file = pages.getOrNull(currentIndex) ?: return
        if (refuseWhileBusy() || filterProof != null) return
        val index = currentIndex
        val previous = filters[file.path] ?: ScanFilter.ORIGINAL
        val revisionTime = file.lastModified()
        val revisionSize = file.length()
        val target = if (resources.configuration.screenWidthDp < 360) 760 else 1024
        val returnFocus = currentFocus
        lateinit var proof: ReviewFilterProof
        proof = ReviewFilterProof(
            host = this,
            pageNumber = index + 1,
            initial = previous,
            worker = focusExecutor,
            decode = { filter -> ReviewFilterProof.decodePage(file, target, filter) },
            sourceIsCurrent = {
                !isFinishing && !isDestroyed && !pageOpBusy && !saving && !saved &&
                    pages.getOrNull(currentIndex) == file && file.isFile &&
                    file.lastModified() == revisionTime && file.length() == revisionSize &&
                    (filters[file.path] ?: ScanFilter.ORIGINAL) == previous
            },
            apply = { chosen ->
                val wasEdited = filtersEdited
                filters[file.path] = chosen
                filtersEdited = true
                writeFilters()
                binding.pageGrid.refresh()
                renderPages()
                // The staged pixels stay intact. Undo restores the same filter metadata.
                snack(getString(R.string.review_filter_set, index + 1, getString(chosen.labelRes))) {
                    filters[file.path] = previous
                    filtersEdited = wasEdited
                    writeFilters()
                    binding.pageGrid.refresh()
                    renderPages()
                }
            },
            finished = {
                if (filterProof === proof) filterProof = null
                if (!isFinishing && !isDestroyed && returnFocus?.isShown == true) returnFocus.requestFocus()
            }
        )
        filterProof = proof
        proof.show()
    }

    /** Rewrites filters.txt; entries for pages hidden by a pending delete are kept for Undo. */
    private fun writeFilters() {
        val file = File(stagingDir, FILTERS_FILE)
        val merged = LinkedHashMap<String, String>()
        file.takeIf { it.exists() }?.readText()?.lineSequence()?.forEach { line ->
            val parts = line.split('=', limit = 2)
            if (parts.size == 2) merged[parts[0]] = parts[1]
        }
        pages.forEach { merged[it.name] = (filters[it.path] ?: ScanFilter.ORIGINAL).id }
        file.writeText(merged.entries.joinToString("\n") { "${it.key}=${it.value}" })
    }

    private fun showAddMenu() {
        if (saving || saved || refuseWhileBusy()) return
        com.scanwhirl.app.ui.kit.SwSheet.builder(this)
            .setTitle(R.string.review_tool_add)
            .setOptions(listOf(getString(R.string.add_pages), getString(R.string.add_from_gallery))) { which, _ ->
                if (which == 0) launchAddPages() else showGalleryAddSheet()
            }
            .build()
            .show()
    }

    /**
     * L2-02: gallery additions get an explicit corner-adjust step. The primary
     * action runs the existing gallery-crop pipeline and only appends the
     * corrected URIs; the secondary keeps the old straight-photo import as an
     * opt out. Cancel and any failure leave the current page list untouched.
     */
    internal fun showGalleryAddSheet() {
        if (saving || saved || refuseWhileBusy()) return
        val sheet = com.scanwhirl.app.ui.kit.SwSheet.builder(this)
            .setTitle(R.string.ux130_l2_add_gallery_title)
            .setMessage(R.string.ux130_l2_add_gallery_msg)
            .setPrimary(R.string.ux130_l2_add_gallery_adjust) {
                com.scanwhirl.app.tools.launchGalleryCropForReview(this)
            }
            .setSecondary(R.string.ux130_l2_add_gallery_plain) {
                galleryPagesLauncher.launch("image/*")
            }
            .build()
        sheet.setOnDismissListener { /* an undecided import never changes staging */ }
        sheet.show()
    }

    /** Move to…: an explicit numbered position, the accessible alternative to dragging. */
    private fun showMoveTo() {
        if (pages.size < 2 || refuseWhileBusy()) return
        val from = currentIndex
        val labels = pages.indices.map { getString(R.string.review_move_position, it + 1) }
        com.scanwhirl.app.ui.kit.SwSheet.builder(this)
            .setTitle(getString(R.string.review_move_title, from + 1))
            .setOptions(labels, from) { which, _ ->
                if (which != from) reorderStaging(from, which, announce = true)
            }
            .setSecondary(android.R.string.cancel)
            .build()
            .show()
    }

    private fun deletePage(file: File) {
        selected.clear()
        selected.add(file.path)
        deleteSelected()
    }

    /** True (with a short note) while a rename/rotate is still landing. */
    private fun refuseWhileBusy(): Boolean {
        val appending = ::stagingDir.isInitialized && activeAppends.containsKey(stagingDir.absolutePath)
        if (!pageOpBusy && !appending) return false
        Toast.makeText(this, R.string.review_busy, Toast.LENGTH_SHORT).show()
        return true
    }

    private fun haptic(kind: Int) {
        binding.root.performHapticFeedback(kind)
    }

    private fun confirmHaptic(): Int =
        if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM
        else HapticFeedbackConstants.VIRTUAL_KEY

    private fun rejectHaptic(): Int =
        if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.REJECT
        else HapticFeedbackConstants.LONG_PRESS

    /** Result snackbar with Undo when [undo] is given. */
    private fun snack(text: CharSequence, undo: (() -> Unit)?) = snack(text, undo, null)

    /** With [onDismissed], the caller can release state when Undo is no longer possible. */
    private fun snack(
        text: CharSequence,
        undo: (() -> Unit)?,
        onDismissed: ((Int) -> Unit)?
    ) {
        val bar = styled(Snackbar.make(binding.root, text, Snackbar.LENGTH_LONG))
        lastSnackbar = bar
        if (undo != null) bar.setAction(R.string.undo) { undo() }
        if (onDismissed != null) {
            bar.addCallback(object : Snackbar.Callback() {
                override fun onDismissed(transientBottomBar: Snackbar?, event: Int) {
                    if (event != DISMISS_EVENT_ACTION) onDismissed(event)
                }
            })
        }
        bar.show()
    }

    /** Test seam for dismissing the visible Undo snackbar deterministically. */
    internal fun lastSnackbarForTest(): Snackbar? = lastSnackbar

    /**
     * Floats above the visible tool row (never over Earlier / Later, so repeated
     * taps keep working) in the review's dark ink style.
     */
    private fun styled(bar: Snackbar): Snackbar {
        val anchor: View = if (!arrangeMode) binding.focusTools else binding.arrangeRow
        return bar.setAnchorView(anchor)
            .setBackgroundTint(ContextCompat.getColor(this, R.color.rv_surface_2))
            .setTextColor(ContextCompat.getColor(this, R.color.rv_ink))
            .setActionTextColor(ContextCompat.getColor(this, R.color.rv_accent))
    }

    private inner class FilmAdapter : RecyclerView.Adapter<FilmVH>() {
        override fun getItemCount() = pages.size
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            FilmVH(ItemReviewFilmBinding.inflate(LayoutInflater.from(parent.context), parent, false))
        override fun onBindViewHolder(holder: FilmVH, position: Int) = holder.bind(position)
    }

    private inner class FilmVH(private val b: ItemReviewFilmBinding) : RecyclerView.ViewHolder(b.root) {
        fun bind(index: Int) {
            val file = pages[index]
            val current = index == currentIndex
            b.filmNum.text = String.format(Locale.ROOT, "%d", index + 1)
            b.filmNum.setBackgroundResource(if (current) R.drawable.bg_rv_num_current else R.drawable.bg_rv_num)
            b.filmNum.setTextColor(
                ContextCompat.getColor(this@ScanReviewActivity, if (current) R.color.rv_on_commit else R.color.rv_ink)
            )
            b.root.isSelected = current
            b.root.contentDescription = getString(
                if (current) R.string.review_film_page_current else R.string.review_film_page, index + 1
            )
            PageThumbLoader.load(file, FILM_THUMB_PX, filters[file.path] ?: ScanFilter.ORIGINAL, b.filmThumb)
            b.root.setOnClickListener {
                val pos = bindingAdapterPosition
                if (pos != RecyclerView.NO_POSITION) showPage(pos)
            }
        }
    }

    // ------------------------------------------------------------------
    // Add pages (second scanner batch)
    // ------------------------------------------------------------------

    /**
     * Opens Google's on-device document scanner (ML Kit), like the home
     * screen. Gallery import is off inside the scanner because it applies
     * perspective crop — photos are added via "Add from gallery" instead.
     */
    private fun launchAddPages() {
        if (saving || saved || refuseWhileBusy()) return
        val options = GmsDocumentScannerOptions.Builder()
            .setGalleryImportAllowed(false)
            .setScannerMode(
                if (Prefs.autoEnhanceScan(this)) {
                    GmsDocumentScannerOptions.SCANNER_MODE_FULL
                } else {
                    GmsDocumentScannerOptions.SCANNER_MODE_BASE
                }
            )
            // M08: JPEG only — the PDF Google could also encode was never read.
            .setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_JPEG)
            .setPageLimit(ScanLauncher.CAMERA_PAGE_LIMIT)
            .build()
        try {
            GmsDocumentScanning.getClient(options)
                .getStartScanIntent(this)
                .addOnSuccessListener { sender ->
                    scannerLauncher.launch(IntentSenderRequest.Builder(sender).build())
                }
                .addOnFailureListener { e ->
                    val reason = V2cFailureMap.message(this, e)
                    recordReceipt(getString(R.string.v2c_receipt_capture_failed), reason)
                    Toast.makeText(this, reason, Toast.LENGTH_LONG).show()
                }
        } catch (e: Exception) {
            val reason = V2cFailureMap.message(this, e)
            recordReceipt(getString(R.string.v2c_receipt_capture_failed), reason)
            Toast.makeText(this, reason, Toast.LENGTH_LONG).show()
        }
    }

    /** Which normalizer the latest append used (test seam for the gallery fallback). */
    internal var lastAppendUsedHeicAwareForTest: Boolean = false
        private set

    /**
     * L2-02/L2-04: raw photos handed over by the scanner-module fallback can be
     * HEIC/HEIF, so normalizeGalleryPhoto (not the JPEG-only page path) is used.
     */
    internal fun appendGalleryFallbackPages(uris: List<Uri>) =
        appendStagedPages(uris, galleryPhotos = true)

    /** Copies [uris] into the staging folder with continuing page numbers. */
    internal fun appendStagedPages(uris: List<Uri>, galleryPhotos: Boolean = false) {
        if (uris.isEmpty() || saving || saved || isFinishing || isDestroyed || refuseWhileBusy()) return
        lastAppendUsedHeicAwareForTest = galleryPhotos
        val key = stagingDir.absolutePath
        val lease = CompletableDeferred<Int>()
        activeAppends[key] = lease
        pageOpBusy = true
        lifecycleScope.launch {
            val requestedCount = uris.size
            var appendedCount = 0
            var failed = false
            try {
                withContext(ioWork) {
                    // Count pages hidden for Undo (.del) too; never overwrite a prior page.
                    var next = PendingScans.lastPageNumber(stagingDir)
                    uris.forEach { uri ->
                        ensureActive()
                        val bytes = contentResolver.openInputStream(uri)?.use(ImageTools::readPageBytes)
                            ?: throw IllegalArgumentException("Cannot read this image. Choose it again.")
                        val jpeg = if (galleryPhotos) ImageTools.normalizeGalleryPhoto(bytes)
                            else ImageTools.normalizePage(bytes)
                        ensureActive()
                        next += 1
                        val target = File(stagingDir, String.format(Locale.ROOT, "page_%03d.jpg", next))
                        check(!target.exists()) { "Page number already exists" }
                        // Stage + validate + rename: disk-full and interrupted writes never
                        // expose a broken .jpg to PendingScans.pages or overwrite an original.
                        val staged = PageReplace.stageBytes(target, jpeg)
                        try {
                            ensureActive()
                            PageReplace.commit(staged)
                            appendedCount++
                        } finally {
                            staged.discard()
                        }
                    }
                }
            } catch (e: CancellationException) {
                // Preserve fully landed pages without a fabricated failure on recreation.
                throw e
            } catch (e: Exception) {
                failed = true
                if (!isFinishing && !isDestroyed && appendedCount == 0) recordReceipt(
                    getString(R.string.v2c_receipt_capture_failed),
                    V2cFailureMap.message(this@ScanReviewActivity, e)
                )
            } catch (e: OutOfMemoryError) {
                failed = true
                if (!isFinishing && !isDestroyed && appendedCount == 0) recordReceipt(
                    getString(R.string.v2c_receipt_capture_failed),
                    V2cFailureMap.message(this@ScanReviewActivity, e)
                )
            } finally {
                pageOpBusy = false
                activeAppends.remove(key)
                lease.complete(appendedCount)
                // A later bad input must not hide earlier pages. Reload from disk
                // before showing a receipt, so the visible list and receipt agree.
                if (!isFinishing && !isDestroyed && !isChangingConfigurations && !saved) {
                    if (appendedCount > 0) {
                        pdfFile = null
                        structureChanged = true
                        currentIndex = pages.size
                        reloadFromDisk()
                        if (appendedCount < requestedCount) recordReceipt(
                            getString(R.string.muse_review_import_partial),
                            getString(R.string.muse_review_import_partial_detail, appendedCount, requestedCount)
                        ) else recordReceipt(
                            getString(R.string.v2c_receipt_scan),
                            resources.getQuantityString(R.plurals.review_page_count, appendedCount, appendedCount)
                        )
                    }
                    if (failed) {
                        val message = if (appendedCount > 0) getString(R.string.ux130_l2_gallery_partial_failure)
                        else getString(R.string.stage_failed, getString(R.string.f8_reason_unreadable))
                        Toast.makeText(this@ScanReviewActivity, message, Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // V2C C2: durable named receipts
    // ------------------------------------------------------------------

    /** Records a named outcome inside staging and shows it, not only in a Toast. */
    internal fun recordReceipt(name: String, detail: String) {
        if (::stagingDir.isInitialized) {
            V2cReceiptStore.recordIn(stagingDir, name, detail)
        }
        showLatestReceipt()
    }

    /** Shows the last receipt of this review, or the last scan receipt if none. */
    internal fun showLatestReceipt() {
        if (!::binding.isInitialized) return
        val receipt = (if (::stagingDir.isInitialized) V2cReceiptStore.latestIn(stagingDir) else null)
            ?: V2cReceiptStore.latest(this, "scan")
        binding.v2cReceipt.isVisible = receipt != null
        if (receipt == null) return
        val announcement = "${receipt.name} · ${receipt.detail}"
        binding.v2cReceipt.text = announcement
        binding.v2cReceipt.contentDescription =
            getString(R.string.v2c_receipt_label, announcement)
    }

    /** A retake backup is only for the live Undo window; never leave one behind. */
    private fun clearRetakeBackups() {
        if (!::stagingDir.isInitialized || !stagingDir.isDirectory) return
        stagingDir.listFiles { f -> f.name.endsWith(RETAKE_BACKUP_SUFFIX) }
            ?.forEach { it.delete() }
    }

    // ------------------------------------------------------------------
    // V2C C2: retake exactly one staged page
    // ------------------------------------------------------------------

    /** Confirmation sheet for replacing the currently shown page. */
    internal fun showRetakeSheet() {
        val index = currentIndex
        if (refuseWhileBusy() || index !in pages.indices) return
        com.scanwhirl.app.ui.kit.SwSheet.builder(this)
            .setTitle(R.string.v2c_retake_title)
            .setMessage(getString(R.string.v2c_retake_msg, index + 1))
            .setPrimary(R.string.v2c_retake_confirm) { launchRetake(index) }
            .setSecondary(android.R.string.cancel)
            .build()
            .show()
    }

    /** Uses the existing ML Kit scanner for ONE replacement photo; no engine change. */
    private fun launchRetake(index: Int) {
        if (saving || saved || refuseWhileBusy() || index !in pages.indices) return
        val options = GmsDocumentScannerOptions.Builder()
            .setGalleryImportAllowed(false)
            .setScannerMode(
                if (Prefs.autoEnhanceScan(this)) GmsDocumentScannerOptions.SCANNER_MODE_FULL
                else GmsDocumentScannerOptions.SCANNER_MODE_BASE
            )
            .setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_JPEG)
            // A retake replaces precisely one page. Let the external scanner enforce
            // that contract before the user spends time photographing another page.
            .setPageLimit(RETAKE_PAGE_LIMIT)
            .build()
        retakeTargetIndex = index
        try {
            GmsDocumentScanning.getClient(options)
                .getStartScanIntent(this)
                .addOnSuccessListener { sender ->
                    retakeLauncher.launch(IntentSenderRequest.Builder(sender).build())
                }
                .addOnFailureListener { e ->
                    retakeTargetIndex = -1
                    val reason = V2cFailureMap.message(this, e)
                    recordReceipt(getString(R.string.v2c_receipt_retake_failed), reason)
                }
        } catch (e: Exception) {
            retakeTargetIndex = -1
            recordReceipt(
                getString(R.string.v2c_receipt_retake_failed),
                V2cFailureMap.message(this, e)
            )
        }
    }

    /**
     * Replaces the bytes of one page in place: its file name (hence order),
     * filter entry and all other pages are untouched. The old bytes are kept
     * in a sibling backup until Undo expires, so the replacement is reversible.
     *
     * The swap itself goes through [PageReplace]: the new bytes are staged and
     * fsynced next to the page, then renamed over it. The live page is therefore
     * never deleted or truncated first - a failed swap leaves the original bytes
     * exactly as they were, and a reader never sees the page missing.
     */
    internal fun replaceStagedPage(index: Int, bytes: ByteArray) {
        val target = pages.getOrNull(index) ?: return
        if (refuseWhileBusy()) return
        pageOpBusy = true
        lifecycleScope.launch {
            val token = ++retakeToken
            val backup = File(target.path + RETAKE_BACKUP_SUFFIX)
            try {
                withContext(ioWork) {
                    // A previous retake's Undo window is over: its backup must not linger.
                    clearRetakeBackups()
                    target.copyTo(backup)
                    PageReplace.commit(PageReplace.stageBytes(target, ImageTools.normalizePage(bytes)))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                releaseRetakeBackup(token, backup)
                recordReceipt(
                    getString(R.string.v2c_receipt_retake_failed),
                    V2cFailureMap.message(this@ScanReviewActivity, e)
                )
                reloadFromDisk()
                return@launch
            } finally {
                pageOpBusy = false
            }
            structureChanged = true
            pdfFile = null
            reloadFromDisk()
            recordReceipt(
                getString(R.string.v2c_receipt_retake),
                getString(R.string.v2c_retake_detail, index + 1)
            )
            snack(
                getString(R.string.v2c_receipt_retake),
                undo = { undoRetake(token, target, backup) },
                onDismissed = { releaseRetakeBackup(token, backup) }
            )
        }
    }

    /**
     * Puts the pre-retake bytes back through the same atomic swap. Only the retake
     * that still owns [token] may act: an older Undo bar must not overwrite a newer retake.
     */
    private fun undoRetake(token: Long, target: File, backup: File) {
        if (token != retakeToken || pageOpBusy || saving || saved || !target.isFile || !backup.isFile) return
        try {
            PageReplace.commit(PageReplace.stageCopy(target, backup))
        } catch (e: Exception) {
            recordReceipt(
                getString(R.string.v2c_receipt_retake_failed),
                V2cFailureMap.message(this, e)
            )
            return
        }
        releaseRetakeBackup(token, backup)
        reloadFromDisk()
        recordReceipt(getString(R.string.v2c_receipt_retake), getString(R.string.undo))
    }

    /** Deletes [backup] only while [token] still owns the newest retake. */
    private fun releaseRetakeBackup(token: Long, backup: File) {
        if (token == retakeToken) backup.delete()
    }

    // ------------------------------------------------------------------
    // Save / discard
    // ------------------------------------------------------------------

    private fun saveAndFinish(policy: SavedCopyPolicy = SavedCopyPolicy.ASK) {
        if (saving || saved || refuseWhileBusy()) return
        if (pages.isEmpty()) return
        clearRetakeBackups()
        val kind = if (policy == SavedCopyPolicy.SAVE_AS_NEW) {
            ACTION_SAVE_REVIEW_NEW
        } else {
            ACTION_SAVE_REVIEW
        }
        withStoragePermission(kind, stagingDir.path) { commitSave(policy) }
    }

    /** B2: the transactional commit itself, separated from the permission gate for re-dispatch. */
    private fun commitSave(policy: SavedCopyPolicy) {
        if (saving || saved || refuseWhileBusy()) return
        clearRetakeBackups()
        reviewStateHandler.removeCallbacks(persistReviewStateTask)
        saving = true
        val state = reviewState()
        val progress = showProgress()
        lifecycleScope.launch {
            try {
                val written = try {
                    withContext(ioWork) {
                        PendingScans.queueReviewState(stagingDir, state).get()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    false
                }
                if (!written) {
                    // Name/category not committed (disk fault, or superseded): nothing is
                    // saved, staged pages are untouched, and the owner can retry.
                    saving = false
                    progress.dismiss()
                    recordReceipt(
                        getString(R.string.v2c_receipt_save_failed),
                        getString(R.string.review_state_failed)
                    )
                    Toast.makeText(this@ScanReviewActivity, R.string.review_state_failed,
                        Toast.LENGTH_LONG).show()
                    return@launch
                }
                val uris = pages.map { Uri.fromFile(it) }
                // Complete map: every page defaults to Original unless changed.
                val perPage = pages.mapIndexed { i, f ->
                    i to (filters[f.path] ?: ScanFilter.ORIGINAL)
                }.toMap()
                // Transactional (WP-05): returns only once the document is published and
                // verified. The staging folder carries the stable transaction identity, so
                // a retry after process death resumes this save instead of duplicating it.
                // The staging pages stay untouched until the verified document is in hand.
                val doc = repo.saveScan(
                    uris,
                    null,
                    state.title.trim().ifBlank { state.defaultName },
                    pageFilters = perPage,
                    category = state.category,
                    reviewDir = stagingDir,
                    ifSavedCopyDiffers = policy
                )
                // SW-2: the document is published and verified, so the Undo window is over.
                // Finalize hidden pages HERE - before AutoExport suspends - so a teardown
                // during the export can neither restore nor re-commit them.
                commitPendingDeletes(pendingDeletes.toList())
                saved = true

                // T4.7 (N10): only place a copy in Documents/ScanWhirl when the
                // owner opted in — no more silent copies on every save. Streamed from
                // the saved PDF (never loaded whole); the original is only read.
                // M08: shared with the direct save after Google's scanner.
                val exported: String? = withContext(ioWork) {
                    com.scanwhirl.app.store.AutoExport.afterSave(this@ScanReviewActivity, repo, doc)
                }

                // Verified committed document in hand: only now is the staging source released.
                stagingDir.deleteRecursively()
                progress.dismiss()
                val message = if (exported != null) {
                    exported
                } else {
                    getString(R.string.scan_saved)
                }
                recordReceipt(getString(R.string.v2c_receipt_saved), doc.name)
                Toast.makeText(this@ScanReviewActivity, message, Toast.LENGTH_LONG).show()
                // M06: back on Home, the new document is scrolled into view.
                com.scanwhirl.app.ui.home.HomeReveal.request(doc.id)
                // Register background indexing before the viewer can snapshot this saved PDF.
                // A queue failure cannot undo a committed document or block its viewer.
                try {
                    ScanWhirlApp.from(this@ScanReviewActivity).indexer.enqueue(doc.id)
                } catch (_: Exception) {
                    // The saved document remains available; pending OCR can resume later.
                } catch (_: OutOfMemoryError) {
                    // Do not turn background OCR scheduling into a failed save on low memory.
                }
                if (intent.getBooleanExtra(RETURN_SOURCE, false) && callingActivity?.packageName == packageName) {
                    setResult(RESULT_OK, android.content.Intent().putExtra(SAVED_SOURCE_ID, doc.id))
                } else {
                    startActivity(DocumentViewerActivity.afterReviewSaveIntent(this@ScanReviewActivity, doc.id))
                }
                finish()
            } catch (e: CancellationException) {
                // Not a failed save: the transaction already cleaned up (or had committed).
                saving = false
                progress.dismiss()
                throw e
            } catch (e: SavedReviewConflictException) {
                // An earlier save of this review exists but is not a faithful save of what is
                // on screen now. Nothing was saved, replaced or deleted; the owner chooses.
                saving = false
                progress.dismiss()
                confirmSavedCopyConflict(e)
            } catch (e: Exception) {
                saving = false
                progress.dismiss()
                val page = V2cFailureMap.pageNumberOf(e)
                val reason = if (page != null) {
                    getString(R.string.v2c_error_page_unreadable, page)
                } else {
                    V2cFailureMap.message(this@ScanReviewActivity, e)
                }
                recordReceipt(getString(R.string.v2c_receipt_save_failed), reason)
                Toast.makeText(this@ScanReviewActivity, reason, Toast.LENGTH_LONG).show()
            }
        }
    }

    /** Explicit choice after a replay conflict: a separate new document, or the earlier one. Staging is kept. */
    private fun confirmSavedCopyConflict(conflict: SavedReviewConflictException) {
        val message = if (conflict.reason == SavedReviewConflictException.Reason.REVIEW_CHANGED) {
            R.string.review_conflict_changed
        } else {
            R.string.review_conflict_modified
        }
        com.scanwhirl.app.ui.kit.SwSheet.builder(this)
            .setTitle(R.string.review_conflict_title)
            .setMessage(message)
            .setPrimary(R.string.review_conflict_save_new) { saveAndFinish(SavedCopyPolicy.SAVE_AS_NEW) }
            .setSecondary(R.string.review_conflict_open) {
                startActivity(DocumentViewerActivity.intent(this, conflict.documentId))
            }
            .build()
            .show()
    }

    private fun confirmDiscard() {
        if (saving || saved || refuseWhileBusy()) return
        com.scanwhirl.app.ui.kit.SwSheet.builder(this)
            .setTitle(R.string.review_discard_title)
            .setMessage(R.string.review_discard_msg)
            .setPrimary(R.string.discard) { discard() }
            .setSecondary(android.R.string.cancel)
            .build()
            .show()
    }

    private fun discard() {
        if (saving || saved || refuseWhileBusy()) return
        clearRetakeBackups()
        saved = true // stops any later cleanup concerns; staging is removed now
        // fixflow F22 fallout: a queued review-state write must not leave a file in the folder
        // and keep a discarded scan visible as "unfinished" (see PendingScans.discard).
        PendingScans.discard(stagingDir)
        finish()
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

    private fun showProgress(): com.scanwhirl.app.ui.kit.SwProgress {
        return com.scanwhirl.app.ui.kit.SwProgress.show(this, getString(R.string.review_saving))
    }

    companion object {
        // Main-thread-only leases. A finishing Activity's IO coroutine retains the
        // lease across configuration changes until its final atomic write/cancel ends.
        private val activeAppends = mutableMapOf<String, CompletableDeferred<Int>>()
        internal const val RETURN_SOURCE = "sw.RETURN_SOURCE"
        internal const val SAVED_SOURCE_ID = "sw.SAVED_SOURCE_ID"
        /**
         * Test seam: where this screen's disk work runs (the review state, page edits, the
         * export). Null in the app, which keeps [Dispatchers.IO]. Robolectric tests install a
         * drainable worker through `WorkIdle`, so a test reads the review state after the write
         * finished instead of polling for it.
         */
        @JvmField
        @androidx.annotation.VisibleForTesting
        internal var workDispatcherOverride: kotlinx.coroutines.CoroutineDispatcher? = null

        /**
         * Test seam: the Focus page's decode executor. Null in the app, which keeps the
         * per-activity single thread; a test installs an executor it can join (see `WorkIdle`).
         */
        @JvmField
        @androidx.annotation.VisibleForTesting
        internal var focusDecodeExecutorOverride: java.util.concurrent.Executor? = null

        /**
         * Test seam: the file rename used by the staging page operations (hide for Undo,
         * restore, reorder). A real rename in the app; a test can force a failure to prove
         * that nothing is lost or reported as done. Always reset by the test's cleanup.
         */
        @JvmField
        @androidx.annotation.VisibleForTesting
        internal var stagingRename: (java.io.File, java.io.File) -> Boolean =
            { from, to -> from.renameTo(to) }

        private const val ACTION_SAVE_REVIEW = "review_save"
        private const val ACTION_SAVE_REVIEW_NEW = "review_save_new"
        private const val EXTRA_STAGING = "staging_dir"
        private const val EXTRA_PDF = "pdf_path"
        private const val EXTRA_NAME = "default_name"
        private const val FILTERS_FILE = "filters.txt"
        private const val DEL_SUFFIX = ".del"
        /** Marks a committed delete whose hidden file could not be unlinked. */
        private const val TOMBSTONE_SUFFIX = ".gone"
        private const val RETAKE_BACKUP_SUFFIX = ".retake"
        private const val REVIEW_STATE = "review_state"
        private const val STATE_CURRENT = "review_current_page"
        private const val STATE_ARRANGE = "review_arrange_mode"
        private const val STATE_FILTERS_EDITED = "review_filters_edited"
        private const val STATE_EDITED = "review_edited"
        private const val STATE_RETAKE_INDEX = "v2c_retake_index"
        internal const val RETAKE_PAGE_LIMIT = 1

        /** Filmstrip thumb decode target (px); also the instant Focus placeholder. */
        private const val FILM_THUMB_PX = 200

        /** Where page [current] ends up after a move of [from] to [to]. */
        internal fun movedIndex(current: Int, from: Int, to: Int): Int = when {
            current == from -> to
            from < current && to >= current -> current - 1
            from > current && to <= current -> current + 1
            else -> current
        }

        fun intent(context: Context, stagingDir: String, pdfPath: String?, defaultName: String): Intent =
            Intent(context, ScanReviewActivity::class.java)
                .putExtra(EXTRA_STAGING, stagingDir)
                .putExtra(EXTRA_PDF, pdfPath)
                .putExtra(EXTRA_NAME, defaultName)
    }
}
