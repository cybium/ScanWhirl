package com.scanwhirl.app.ui.tools

import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import android.net.Uri
import android.widget.Toast
import com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult
import com.scanwhirl.app.tools.ScanLauncher
import com.scanwhirl.app.tools.HomeHost
import com.scanwhirl.app.ui.kit.SwProgress
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.Typeface
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.scanwhirl.app.R
import com.scanwhirl.app.ScanWhirlApp
import com.scanwhirl.app.model.ScanDocument
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.tools.CompressTarget
import com.scanwhirl.app.tools.CompressionPresentation
import com.scanwhirl.app.ui.BaseActivity
import com.scanwhirl.app.ui.DocumentActionDispatcher
import com.scanwhirl.app.ui.DocumentViewerActivity
import com.scanwhirl.app.ui.MergePdfActivity
import com.scanwhirl.app.ui.applySystemBarsPadding
import com.scanwhirl.app.ui.kit.SwSheet
import com.scanwhirl.app.ui.kit.SwStyle
import com.scanwhirl.app.ui.kit.SwTool
import com.scanwhirl.app.ui.kit.ToolRegistry
import com.scanwhirl.app.ui.pagegrid.PageThumbLoader
import com.scanwhirl.app.ui.protect.UnlockSheet
import com.scanwhirl.app.util.ImageTools
import com.scanwhirl.app.util.LongImage
import com.scanwhirl.app.util.PageRanges
import com.scanwhirl.app.util.ScanFilter
import com.scanwhirl.app.util.SizeUnits
import com.scanwhirl.app.util.StatusLine
import com.scanwhirl.app.util.ZipExporter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/**
 * v2 UI: 03_tools_hub — one setup screen for every L4 tool.
 *
 * The source picker and the option views are built per tool: a ranges field for Split and
 * Extract, format/quality for PDF to images, a target size for Compress, and so on. ID card is
 * not here at all: [IdCardActivity] is its only path. Everything is built with the kit
 * (`SwStyle`) on the ink background.
 * Running the tool publishes through `ScanRepository` and opens [ToolResultActivity].
 */
class ToolSetupActivity : BaseActivity(), HomeHost, com.scanwhirl.app.tools.SourceReviewHost {
    private var pendingAcquired: String? = null
    private val reviewResult = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK) {
            result.data?.getStringExtra(com.scanwhirl.app.ui.ScanReviewActivity.SAVED_SOURCE_ID)
                ?.let { loadDocs(firstLoad = false, acquired = it) }
        }
    }
    override fun reviewSource(intent: Intent) {
        reviewResult.launch(intent.putExtra(com.scanwhirl.app.ui.ScanReviewActivity.RETURN_SOURCE, true))
    }
    private val pickPhotos = registerForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        if (uris.isNotEmpty()) scanner.stageAndReview(uris)
    }
    private var listingVersion = 0
    private var listingFailed = false
    private val scannerResult = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        if (result.resultCode == RESULT_OK) {
            val pages = result.data?.let { GmsDocumentScanningResult.fromActivityResultIntent(it) }?.pages.orEmpty()
                .mapNotNull { it.imageUri }
            scanner.saveScanned(pages)
        }
    }
    private val scanner: ScanLauncher by lazy {
        ScanLauncher(this, repo, this) { sender ->
            scannerResult.launch(IntentSenderRequest.Builder(sender).build())
        }
    }
    private val pickPdf = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) confirmToolImport(uri)
    }
    private fun confirmToolImport(uri: Uri) {
        SwSheet.builder(this)
            .setTitle(R.string.tool_import_pdf)
            .setMessage(R.string.source_intake_pdf_loss)
            .setPrimary(R.string.tool_import_pdf) { importForTool(uri) }
            .setSecondary(android.R.string.cancel)
            .build().show()
    }

    override fun refreshList() = loadDocs(firstLoad = false)
    override fun showProgress(titleRes: Int): SwProgress = SwProgress.show(this, getString(titleRes))
    override fun toast(res: Int, duration: Int) = Toast.makeText(this, res, duration).show()
    override fun toast(message: CharSequence, duration: Int) = Toast.makeText(this, message, duration).show()
    override fun scanSaved(doc: ScanDocument, exportNote: String?) {
        loadDocs(firstLoad = false, acquired = doc.id)
        if (!exportNote.isNullOrBlank()) toast(exportNote)
    }

    private var intakeJob: kotlinx.coroutines.Job? = null
    private fun importForTool(uri: Uri) {
        if (intakeJob?.isActive == true) return
        var progress: SwSheet? = null
        var name: String? = null
        intakeJob = lifecycleScope.launch {
            val importJob = coroutineContext[kotlinx.coroutines.Job]
            try {
                name = withContext(Dispatchers.IO) { com.scanwhirl.app.tools.FlowUtil.devicePdfName(repo, uri) }
                repo.importPdfAsScanPlanned(uri, name, onPlan = { plan ->
                    val choice = DevicePdfGate.decide(this@ToolSetupActivity, plan)
                    if (choice != ScanRepository.ImportDecision.Cancel) withContext(Dispatchers.Main) {
                        progress = DevicePdfGate.progress(this@ToolSetupActivity) { importJob?.cancel() }
                            .also { it.show() }
                    }
                    choice
                }, onPage = { done, total ->
                    runOnUiThread { progress?.setMessage(DevicePdfGate.progressText(this@ToolSetupActivity, done, total)) }
                }, onCommitted = { committed ->
                    // Index the actual committed item, even if late cancellation suppresses the
                    // suspend function's return. Never present a rolled-back temporary file.
                    ScanWhirlApp.from(this@ToolSetupActivity).indexer.enqueue(committed.id)
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed) {
                            loadDocs(firstLoad = false, acquired = committed.id)
                        }
                    }
                })
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (problem: Exception) {
                val reason = (problem as? com.scanwhirl.app.util.PdfImport.ImportException)?.reason
                if (reason == com.scanwhirl.app.util.PdfImport.Reason.PASSWORD) {
                    com.scanwhirl.app.tools.LockFlow(this@ToolSetupActivity, repo, this@ToolSetupActivity,
                        { docs }, { _ -> }).importProtectedPdf(uri, name) { saved ->
                            loadDocs(firstLoad = false, acquired = saved.id)
                        }
                } else {
                    SwSheet.note(this@ToolSetupActivity, getString(R.string.tool_import_pdf),
                        getString(when (reason) {
                            com.scanwhirl.app.util.PdfImport.Reason.NO_SPACE -> R.string.import_failed_no_space
                            com.scanwhirl.app.util.PdfImport.Reason.LOW_MEMORY -> R.string.import_failed_low_memory
                            com.scanwhirl.app.util.PdfImport.Reason.NO_ACCESS -> R.string.import_failed_no_access
                            com.scanwhirl.app.util.PdfImport.Reason.EMPTY -> R.string.import_failed_empty
                            else -> R.string.import_failed_read
                        })).show()
                }
            } finally { progress?.dismiss() }
        }
    }


    private lateinit var repo: ScanRepository
    private lateinit var tool: SwTool
    private var toolId = ""
    private var docs: List<ScanDocument> = emptyList()
    /** False until the first library listing arrives (C07: the layout is up first). */
    private var docsLoaded = false

    /**
     * F11 (H3-4): the ids whose document has an unsaved page draft, read with the listing (off the
     * main thread). Run uses it as a one-frame pre-check, so a normal tap still validates at once;
     * the authoritative re-read happens in [DocumentActionDispatcher.confirmSavedPages].
     */
    private var draftIds: Set<String> = emptySet()

    /** Selected source documents, in tap order (Merge keeps this order). */
    private val selected = LinkedHashSet<String>()

    private var format = ScanRepository.ImageExportFormat.JPG
    private var quality = 90
    private var level = 1
    private var target: Long? = null
    private var rangesText = ""
    private var nameText = ""
    /** The last name we prefilled ourselves; if the user has edited it we never overwrite it. */
    private var autoName = ""
    /** True once the name came from saved instance state: an erased name must stay erased. */
    private var nameFromState = false
    private var targetText = ""
    private var wordPictures = false
    private var excelTablesOnly = true
    /** Merged "Pages by range" (LAUNCH DECISION 29 Nov): true = separate files. */
    private var rangeSeparate = true
    private var compressEstimates: List<Long>? = null
    private var estimatesFor: String? = null

    /** V2T T2: a caller may hand us one verified output document to act on. */
    private var preselectedDocId: String? = null

    private lateinit var column: LinearLayout
    private lateinit var optionsHost: LinearLayout
    private lateinit var errorView: TextView
    private lateinit var runButton: TextView
    private lateinit var progressOverlay: View
    private lateinit var headerView: com.scanwhirl.app.ui.kit.SwHeader
    /** Scrollable spacer below the last option: the pinned Continue can never cover an input. */
    private lateinit var bottomSpacer: View
    private var pinnedBarHeight = 0

    /** True when the single-source chooser has been unfolded by "Change". */
    private var sourceExpanded = false

    /** Fold the list to the chosen document only when the user (or the caller) actually chose one: a silent default must never hide the list. */
    private var foldSources = false
    /** The one editable name field; null for the separate-files Pages outcome. */
    private var nameField: com.scanwhirl.app.ui.kit.SwNameField? = null

    /** The inline "Enter a name" error under the field; visible only while the field is blank. */
    private var nameErrorView: TextView? = null

    /** The four compress rows and the size label inside each (rebuilt with the options). */
    private val levelRows = mutableListOf<LinearLayout>()
    private val levelSizes = mutableListOf<TextView>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // With the keyboard open the viewport shrinks; the ScrollView must resize (not pan) so
        // every option stays reachable by scrolling above the pinned action bar.
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        repo = ScanWhirlApp.from(this).repository
        val id = intent.getStringExtra(EXTRA_TOOL_ID).orEmpty()
        preselectedDocId = intent.getStringExtra(EXTRA_SELECTED_DOC_ID)
        foldSources = preselectedDocId != null
        val found = ToolRegistry.byId(id)
        if (found == null) {
            finish()
            return
        }
        // intent either (the Text screen's Context launch, a future caller). Free gets the same
        // shell offer the hub shows, before any executable UI is built.
        tool = found
        toolId = id
        // The merged tool starts on the non-destructive one-PDF outcome; the old Split door
        // preselects separate files, and the old Extract door preselects one PDF.
        rangeSeparate = id == "split"
        nameText = ""
        autoName = ""
        // H5-2: a recreation (rotation, dark mode, font size, language) must come back on the
        // same document with the same typed values, never on whatever is newest.
        if (savedInstanceState != null) restoreSetupState(savedInstanceState)
        // C07: draw the screen first, then stat the library off the main thread.
        setContentView(buildRoot())
        render()
        loadDocs(firstLoad = savedInstanceState == null)
    }

    // ---- recreation (H5-2) ------------------------------------------------

    /**
     * H5-2: the screen has no `android:configChanges`, so every rotation / theme / font-size /
     * language change recreates it. Without this it silently fell back to the newest document
     * and cleared the typed ranges, name and target size, so Run could work on the wrong file.
     */
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (!::tool.isInitialized) return
        outState.putString("pending-source", pendingAcquired)
        outState.putStringArrayList(KEY_SELECTED, ArrayList(selected))
        outState.putString(KEY_FORMAT, format.name)
        outState.putInt(KEY_QUALITY, quality)
        outState.putInt(KEY_LEVEL, level)
        outState.putString(KEY_RANGES, rangesText)
        outState.putString(KEY_NAME, nameText)
        outState.putString(KEY_TARGET, targetText)
        outState.putBoolean(KEY_WORD_PICTURES, wordPictures)
        outState.putBoolean(KEY_EXCEL_TABLES, excelTablesOnly)
        outState.putBoolean(KEY_RANGE_SEPARATE, rangeSeparate)
    }

    private fun restoreSetupState(saved: Bundle) {
        selected.clear()
        pendingAcquired = saved.getString("pending-source")
        saved.getStringArrayList(KEY_SELECTED)?.let { selected.addAll(it) }
        format = saved.getString(KEY_FORMAT)
            ?.let { name ->
                ScanRepository.ImageExportFormat.values().firstOrNull { it.name == name }
            }
            ?: format
        quality = saved.getInt(KEY_QUALITY, quality)
        level = saved.getInt(KEY_LEVEL, level)
        rangesText = saved.getString(KEY_RANGES).orEmpty()
        nameText = saved.getString(KEY_NAME).orEmpty()
        nameFromState = saved.containsKey(KEY_NAME)
        targetText = saved.getString(KEY_TARGET).orEmpty()
        wordPictures = saved.getBoolean(KEY_WORD_PICTURES, false)
        excelTablesOnly = saved.getBoolean(KEY_EXCEL_TABLES, true)
        rangeSeparate = saved.getBoolean(KEY_RANGE_SEPARATE, rangeSeparate)
    }

    override fun onResume() {
        super.onResume()
        // onCreate already started the initial read. A racing refresh can expose rows
        // before the default selection and suggested filename have been applied.
        if (!::tool.isInitialized || !docsLoaded) return
        loadDocs(firstLoad = false)
    }

    /**
     * C07: `listDocuments` stats every page of every document. It runs in the caller's lifecycle
     * scope on IO; the setup chrome is already on screen while it works.
     */
    private fun loadDocs(firstLoad: Boolean, acquired: String? = null) {
        if (acquired != null) pendingAcquired = acquired
        val version = ++listingVersion
        lifecycleScope.launch {
            val (fresh, drafts) = withContext(Dispatchers.IO) {
                val listed = try { repo.listDocuments() } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) { null }
                listed to if (listed != null) openDraftsIn(listed) else emptySet()
            }
            if (version != listingVersion || isFinishing || isDestroyed || !::tool.isInitialized) return@launch
            listingFailed = fresh == null
            if (fresh == null) {
                docsLoaded = true
                render()
                return@launch
            }
            docs = fresh
            draftIds = drafts
            if (firstLoad) {
                preselectedDocId?.let { preferred ->
                    if (docs.any { it.id == preferred }) selected += preferred
                }
                if (selected.isEmpty()) docs.firstOrNull()?.let { selected += it.id }
                // Design B: every file-making tool is prefilled with "<stem> - <verb>"; the
                // collision fallback " (2)" is added by the field only when the name is taken.
                nameText = suggestedNameForSelection()
                autoName = nameText
            } else {
                selected.retainAll { id -> docs.any { it.id == id } }
            }
            docsLoaded = true
            val received = pendingAcquired
            pendingAcquired = null
            if (received != null && docs.any { it.id == received } && received !in selected) {
                choose(received)
            } else render()
        }
    }

    /**
     * F11 (H3-4): the ids among [listed] whose document has an unsaved page draft. A manifest
     * that cannot be read counts as a draft (it is not "no draft").
     */
    private suspend fun openDraftsIn(listed: List<ScanDocument>): Set<String> =
        listed.mapNotNull { doc ->
            val draft = runCatching { repo.draftOf(doc.id) }
            val open = draft.isFailure || (draft.getOrNull()?.changes ?: 0) > 0
            if (open) doc.id else null
        }.toSet()

    // ---- layout -----------------------------------------------------------

    private fun buildRoot(): View {
        val root = FrameLayout(this).apply {
            background = SwStyle.workspace(this@ToolSetupActivity)
        }
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(content, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        headerView = com.scanwhirl.app.ui.kit.SwHeader.build(
            this,
            title = getString(tool.title),
            subtitle = headerSubtitle(),
            onBack = { finish() }
        ).apply {
            subtitleView.id = R.id.toolSetupPurpose
            subtitleView.maxLines = 3
        }
        content.addView(headerView, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        // The source list can be longer than the screen: keep its scrollbar visible instead of
        // letting it fade out, so a long library is obviously scrollable (owner screenshot).
        val scroll = ScrollView(this).apply {
            id = R.id.toolSetupScroll
            isFillViewport = true
            isVerticalScrollBarEnabled = true
            isScrollbarFadingEnabled = false
            scrollBarStyle = View.SCROLLBARS_INSIDE_INSET
        }
        column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val rail = SwStyle.dp(this@ToolSetupActivity, com.scanwhirl.app.ui.kit.SwStyle.RAIL_DP)
            setPadding(rail, 0, rail, 0)
        }
        bottomSpacer = View(this).apply { tag = BOTTOM_SPACER_TAG }
        if (resources.configuration.fontScale > 1.3f) {
            // At extreme text sizes a pinned heading and the IME can consume the
            // entire form. Let the heading scroll away with the source selection.
            content.removeView(headerView)
            scroll.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(headerView)
                addView(column)
            })
        } else {
            scroll.addView(column)
        }
        content.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))

        // Pinned action bar: the kit's one 56dp primary, flat on tok_surface with its 1dp line.
        val bar = LinearLayout(this).apply {
            id = R.id.toolSetupBar
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(SwStyle.color(this@ToolSetupActivity, R.color.tok_surface))
            setPadding(0, 0, 0, SwStyle.dp(this@ToolSetupActivity, 8f))
        }
        errorView = SwStyle.text(this, 13f, SwStyle.color(this, R.color.tok_danger)).apply {
            id = R.id.toolSetupError
            isVisible = false
            setPadding(
                SwStyle.dp(this@ToolSetupActivity, com.scanwhirl.app.ui.kit.SwStyle.RAIL_DP),
                0,
                SwStyle.dp(this@ToolSetupActivity, com.scanwhirl.app.ui.kit.SwStyle.RAIL_DP),
                SwStyle.dp(this@ToolSetupActivity, 8f)
            )
        }
        bar.addView(errorView, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        val primary = com.scanwhirl.app.ui.kit.SwPrimaryBar(this).apply {
            setPrimary(getString(if (tool.id == "zip") R.string.tl14_zip_create else R.string.tools_setup_run)) { run() }
        }
        primary.primaryButton.id = R.id.toolSetupRun
        runButton = primary.primaryButton
        bar.addView(primary, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        content.addView(bar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        // The spacer follows the real bar height (it grows while an error line is shown), so the
        // last input can always be scrolled clear of Continue at 100% font, 360 and 411 dp.
        bar.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            val h = v.height
            if (h > 0 && pinnedBarHeight != h) {
                pinnedBarHeight = h
                resizeBottomSpacer()
            }
        }

        progressOverlay = buildProgress()
        root.addView(progressOverlay, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        root.applySystemBarsPadding()
        return root
    }

    private fun headerSubtitle(): CharSequence? {
        val purpose = ToolFirstScreenCopy.text(this, tool.id).orEmpty()
        return purpose.takeIf { it.isNotBlank() }
    }

    private fun buildProgress(): View = FrameLayout(this).apply {
        id = R.id.toolSetupProgress
        isVisible = false
        setBackgroundColor(SwStyle.color(context, R.color.tok_scrim))
        isClickable = true
        addView(
            LinearLayout(this@ToolSetupActivity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                addView(ProgressBar(this@ToolSetupActivity))
                addView(
                    SwStyle.text(this@ToolSetupActivity, 14f, SwStyle.color(this@ToolSetupActivity, R.color.text_hologram_mid)).apply {
                        text = getString(R.string.tools_setup_working)
                        gravity = Gravity.CENTER
                    },
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = SwStyle.dp(this@ToolSetupActivity, 12f) }
                )
            },
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { gravity = Gravity.CENTER }
        )
    }

    private fun addIntakeActions() {
        val scan = com.scanwhirl.app.ui.kit.SwPrimaryBar(this)
        scan.setPrimary(getString(R.string.shell_nav_scan)) { scanner.launchScanner() }
        scan.primaryButton.tag = "tool-source-camera"
        column.addView(scan)
        fun secondary(label: Int, tagValue: String, click: () -> Unit) {
            column.addView(SwStyle.text(this, 16f, SwStyle.color(this, R.color.tok_accent), bold = true).apply {
                text = getString(label)
                tag = tagValue
                gravity = Gravity.CENTER
                minimumHeight = gapDp(52f)
                isFocusable = true
                accessibilityDelegate = object : View.AccessibilityDelegate() {
                    override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
                        super.onInitializeAccessibilityNodeInfo(host, info)
                        info.className = android.widget.Button::class.java.name
                    }
                }
                setOnClickListener { click() }
            }, LinearLayout.LayoutParams(-1, -2))
        }
        secondary(R.string.photos_add_title, "tool-source-photos") { pickPhotos.launch("image/*") }
        secondary(R.string.tool_import_pdf, "tool-source-pdf") { pickPdf.launch(arrayOf("application/pdf")) }
    }

    private fun render() {
        column.removeAllViews()
        levelRows.clear()
        levelSizes.clear()
        nameField = null
        nameErrorView = null
        // A missing source is a choice, not a failed filename. Keep all normal setup
        // controls, and the current tool on the back stack, until acquisition returns.
        findViewById<View>(R.id.toolSetupBar)?.isVisible = !listingFailed && docs.isNotEmpty()
        if (listingFailed) {
            column.addView(SwStyle.text(this, 16f, SwStyle.color(this, R.color.tok_text)).apply {
                text = getString(R.string.source_library_unavailable)
            })
            column.addView(com.scanwhirl.app.ui.kit.SwPrimaryBar(this).apply {
                setPrimary(getString(R.string.source_retry)) { loadDocs(firstLoad = false) }
            })
            runButton.isEnabled = false
            return
        }
        if (docs.isEmpty()) {
            if (!docsLoaded) {
                column.addView(ProgressBar(this))
            } else {
                column.addView(sectionLabel(getString(R.string.tools_pick_choose_doc)))
                addIntakeActions()
            }
            runButton.isEnabled = false
            return
        }
        // The standard header already carries the tool name and its one-line purpose.
        column.addView(sectionLabel(if (tool.id == "zip") getString(R.string.tl14_zip_selected, selected.size)
            else getString(R.string.tools_pick_choose_doc)))
        column.addView(documentSource())
        if (isMultiSource() && docs.size < 2) {
            addIntakeActions()
        } else if (sourceExpanded || !foldSources) {
            // Existing documents need not be the right input. Keep this out of the folded
            // summary; Change/Add documents or the unselected source list exposes it.
            column.addView(SwStyle.text(this, 14f, SwStyle.color(this, R.color.tok_accent), bold = true).apply {
                tag = "tool-source-acquire-another"
                text = getString(R.string.source_acquire_another)
                minimumHeight = gapDp(48f)
                gravity = Gravity.CENTER_VERTICAL
                isFocusable = true
                SwStyle.asButton(this)
                setOnClickListener {
                    val commands = listOf(
                        com.scanwhirl.app.ui.kit.SwSheetCommand("camera", getString(R.string.shell_nav_scan), R.drawable.ic_document_scanner),
                        com.scanwhirl.app.ui.kit.SwSheetCommand("photos", getString(R.string.photos_add_title), R.drawable.ic_gallery),
                        com.scanwhirl.app.ui.kit.SwSheetCommand("pdf", getString(R.string.tool_import_pdf), R.drawable.ic_sym_folder_open)
                    )
                    lateinit var menu: SwSheet
                    menu = SwSheet.builder(this@ToolSetupActivity).setTitle(R.string.source_acquire_another)
                        .setCommands(listOf(com.scanwhirl.app.ui.kit.SwSheetCommandGroup(null, commands))) { key ->
                            menu.dismiss()
                            when (key) {
                                "camera" -> scanner.launchScanner()
                                "photos" -> pickPhotos.launch("image/*")
                                "pdf" -> pickPdf.launch(arrayOf("application/pdf"))
                            }
                        }.setSecondary(android.R.string.cancel).build()
                    if (com.scanwhirl.app.util.SecureView.isSecure(window)) menu.secure()
                    menu.show()
                }
            })
        }
        // Compress keeps its only editable name with the source rather than
        // after both compression sections, where the fixed footer could clip it.
        val compressNameAboveOptions = toolId == "compress" && nameFieldVisible()
        fun addNameSection() {
            column.addView(buildFileNameSection(), LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = gapDp(GROUP_GAP_DP) })
        }
        if (compressNameAboveOptions) addNameSection()
        // R2: the merged Pages screen names its two outcomes in place of the generic
        // "Options" label, so the choice adds no scroll height (the field keeps its proven
        // position above the pinned Continue).
        if (isRangeTool()) {
            column.addView(rangeModeRow(), LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = gapDp(GROUP_GAP_DP) })
        }
        optionsHost = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            id = R.id.toolSetupOptions
        }
        buildOptions()
        // ET1: an outcome fact is not a choice. Only a real control earns the Options heading.
        if (!isRangeTool() && hasRealOption()) {
            column.addView(if (toolId == "compress") compressOptionsHeading()
                else sectionLabel(getString(R.string.tools_setup_options)))
        }
        // Spacing: 16 dp between stacked groups, 8 dp from a label to its own control. On the
        // merged Pages screen the outcome control and the range field are two groups, so the
        // field cannot sit on the control above it.
        column.addView(optionsHost, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { if (isRangeTool()) topMargin = gapDp(GROUP_GAP_DP) })
        if (nameFieldVisible() && !compressNameAboveOptions) addNameSection()
        column.addView(bottomSpacer, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, spacerHeight()
        ))
        refreshNameError()
    }

    /** At least one bar's worth of scrollable empty space below the last option. */
    private fun spacerHeight(): Int =
        maxOf(pinnedBarHeight + SwStyle.dp(this, 8f), SwStyle.dp(this, BAR_CLEARANCE_DP))

    private fun resizeBottomSpacer() {
        if (!::bottomSpacer.isInitialized) return
        bottomSpacer.layoutParams?.let { it.height = spacerHeight() }
        bottomSpacer.requestLayout()
    }

    /**
     * H13 (found on device): Merge's Continue looked ready with one document selected and
     * tapping it only produced an error. It is now visibly disabled (greyed, no ripple)
     * until two documents are picked; the sheet's own note already says two are needed.
     * Other tools keep their existing validation (their errors explain the rest).
     *
     * ET2: the combined Pages screen also follows the REAL source and range. With no
     * document, a blank range or a range the parser rejects, Continue is disabled instead of
     * looking live and answering with an error after the tap.
     */
    private fun applyRunEnabled() {
        if (!::runButton.isInitialized) return
        val ready = runReady()
        runButton.isEnabled = ready
        runButton.isClickable = ready
        runButton.alpha = if (ready) 1f else DISABLED_ALPHA
    }

    /** The same facts the run would check, asked before the tap. */
    private fun runReady(): Boolean {
        if (selected.isEmpty() || (tool.id == "merge" && selected.size < 2)) return false
        // A name is mandatory wherever the screen offers an editable name field: an erased field
        // must never silently fall back to an auto-generated name.
        if (nameFieldVisible() && nameText.isBlank()) return false
        if (tool.id == "compress" && compressionTargetError() != null) return false
        if (isRangeTool()) {
            val doc = selected.firstOrNull()?.let { id -> docs.firstOrNull { it.id == id } }
                ?: return false
            if (rangesText.isBlank()) return false
            val spans = runCatching { PageRanges.parse(rangesText, doc.pageCount) }.getOrNull()
            if (spans.isNullOrEmpty()) return false
        }
        return true
    }

    private fun isRangeTool(): Boolean =
        tool.id == "pages_by_range" || tool.id == "split" || tool.id == "extract"

    /** Every file-making tool shows the editable name field (Pages: only for one new PDF). */
    private fun hasNameField(): Boolean = ToolNaming.createsFile(toolId)

    private fun nameFieldVisible(): Boolean = hasNameField() && !(isRangeTool() && rangeSeparate)

    /**
     * Re-evaluates the pinned commit and the inline required-name error after the field (or a
     * range field) changes. A blank name is shown at the field itself, never only after a tap.
     */
    private fun refreshNameError() {
        val blank = nameFieldVisible() && nameText.isBlank() && selected.isNotEmpty()
        nameErrorView?.isVisible = blank
        applyRunEnabled()
    }

    /**
     * Sentence case, no Latin small-caps tracking (the mockups' section heading). The old
     * label shouted "SOURCE"/"OPTIONS" in capitals, which the owner read as developer chrome.
     */
    private fun sectionLabel(text: String): TextView =
        SwStyle.text(this, 16f, SwStyle.color(this, R.color.text_hologram_hi), bold = true).apply {
            id = R.id.toolSetupSection
            this.text = text
            setPadding(0, gapDp(GROUP_GAP_DP), 0, gapDp(LABEL_GAP_DP))
        }

    /** The one vertical rhythm for this screen: 16 dp between groups, 8 dp label to control. */
    private fun gapDp(dp: Float): Int = SwStyle.dp(this, dp)

    private fun documentSource(): View {
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            id = R.id.toolSetupSource
        }
        if (docs.isEmpty()) {
            list.addView(SwStyle.text(this, 14f, SwStyle.color(this, R.color.tok_text_2)).apply {
                text = getString(R.string.tools_setup_no_docs)
                val pad = SwStyle.dp(this@ToolSetupActivity, 14f)
                setPadding(pad, pad, pad, pad)
                background = SwStyle.card(this@ToolSetupActivity, 16f)
            })
            return list
        }
        if (!isMultiSource()) {
            val chosen = selected.firstOrNull()?.let { id -> docs.firstOrNull { it.id == id } }
            if (chosen != null && foldSources && !sourceExpanded) {
                // Design B: one chosen document, folded; "Change" unfolds the full list.
                list.addView(documentRow(chosen), LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ))
                list.addView(
                    SwStyle.text(this, 14f, SwStyle.color(this, R.color.tok_accent), bold = true).apply {
                        text = getString(R.string.tl14_change)
                        gravity = Gravity.END or Gravity.CENTER_VERTICAL
                        minimumHeight = SwStyle.dp(this@ToolSetupActivity, 48f)
                        isClickable = true
                        isFocusable = true
                        setOnClickListener {
                            sourceExpanded = true
                            render()
                        }
                    },
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                )
                return list
            }
            for (doc in docs) {
                list.addView(documentRow(doc), LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = SwStyle.dp(this@ToolSetupActivity, 8f) })
            }
            if (chosen != null) {
                list.addView(
                    SwStyle.text(this, 14f, SwStyle.color(this, R.color.tok_accent), bold = true).apply {
                        text = getString(R.string.tl14_done)
                        gravity = Gravity.CENTER
                        minimumHeight = SwStyle.dp(this@ToolSetupActivity, 48f)
                        isClickable = true
                        isFocusable = true
                        setOnClickListener {
                            sourceExpanded = false; foldSources = true
                            render()
                        }
                    },
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                )
            }
            return list
        }
        if (tool.id == "merge") list.addView(
            SwStyle.text(this, 12f, SwStyle.color(this, R.color.tok_text_3)).apply {
                text = getString(R.string.tl14_merge_order_note)
                setPadding(0, 0, 0, SwStyle.dp(this@ToolSetupActivity, 8f))
            },
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        val picked = selected.mapNotNull { id -> docs.firstOrNull { it.id == id } }
        if (picked.isNotEmpty() && foldSources && !sourceExpanded) {
            picked.forEach { doc ->
                list.addView(documentRow(doc), LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = SwStyle.dp(this@ToolSetupActivity, 8f) })
            }
            list.addView(
                SwStyle.text(this, 14f, SwStyle.color(this, R.color.tok_accent), bold = true).apply {
                    text = getString(R.string.tl14_add_documents)
                    gravity = Gravity.CENTER
                    minimumHeight = SwStyle.dp(this@ToolSetupActivity, 48f)
                    isClickable = true
                    isFocusable = true
                    setOnClickListener {
                        sourceExpanded = true
                        render()
                    }
                },
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        } else {
            for (doc in docs) {
                list.addView(documentRow(doc), LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = SwStyle.dp(this@ToolSetupActivity, 8f) })
            }
            if (tool.id == "merge") list.addView(
                SwStyle.text(this, 14f, SwStyle.color(this, R.color.tok_accent), bold = true).apply {
                    text = getString(R.string.tl14_done)
                    gravity = Gravity.CENTER
                    minimumHeight = SwStyle.dp(this@ToolSetupActivity, 48f)
                    isClickable = true
                    isFocusable = true
                    setOnClickListener {
                        sourceExpanded = false; foldSources = true
                        render()
                    }
                },
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }
        if (tool.id == "merge") {
            list.addView(SwStyle.text(this, 14f, SwStyle.color(this, R.color.tok_accent), bold = true).apply {
                text = getString(R.string.tools_setup_merge_device)
                gravity = Gravity.CENTER
                isClickable = true
                minimumHeight = SwStyle.dp(this@ToolSetupActivity, 48f)
                setOnClickListener { startActivity(MergePdfActivity.intent(this@ToolSetupActivity)) }
            })
        }
        return list
    }

    private fun isMultiSource(): Boolean = tool.id == "merge" || tool.id == "zip"

    private fun imageOutputSuffix(pageCount: Int, imageFormat: ScanRepository.ImageExportFormat): String {
        val extension = if (imageFormat == ScanRepository.ImageExportFormat.PNG) ".png" else ".jpg"
        return if (pageCount == 1) extension else "$extension.zip"
    }

    /** The one editable file name for this tool, with its fixed extension and collision note. */
    private fun buildFileNameSection(): View {
        val source = selected.firstOrNull()?.let { id -> docs.firstOrNull { it.id == id } }
        val initial = if (nameFromState || nameText.isNotBlank() || autoName.isNotBlank()) {
            nameText
        } else {
            source?.let { ToolNaming.suggested(this, toolId, it.name, docs.map { doc -> doc.name }) }
                .orEmpty()
        }
        // Each ZIP gets a fresh outputDir(). Library PDF names cannot collide there.
        val existing = { if (toolId == "zip") emptySet() else docs.map { it.name }.toSet() }
        val suffix = if (toolId == "pdf_to_images") {
            // Until a source is selected, don't promise an image or an archive.
            source?.let { imageOutputSuffix(it.pageCount, format) }
        } else {
            ToolNaming.suffix(toolId)
        }
        val field = com.scanwhirl.app.ui.kit.SwNameField.create(
            this,
            initial = initial,
            suffix = suffix,
            existingNames = existing,
            exceptName = null
        ) { typed ->
            nameText = typed
            refreshNameError()
        }
        // Every test and the app's own focus helper find the field by its editable id.
        field.input.id = R.id.toolSetupName
        nameField = field

        // The prospective note is part of the name card: a save creates a copy, the original
        // stays. It is tagged so the setup/result copy contracts can find it without an id.
        val note = SwStyle.text(this, 12f, SwStyle.color(this, R.color.tok_text_3)).apply {
            tag = RECEIPT_TAG
            text = getString(R.string.co_new_copy_prospective)
            maxLines = Int.MAX_VALUE
            setLineSpacing(0f, 1.25f)
        }
        val inlineError = SwStyle.text(this, 12f, SwStyle.color(this, R.color.tok_danger)).apply {
            tag = NAME_ERROR_TAG
            text = getString(R.string.co_name_required)
            maxLines = Int.MAX_VALUE
            isVisible = false
        }
        nameErrorView = inlineError
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(field, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ))
            addView(inlineError, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = gapDp(4f) })
            if (toolId != "zip") addView(note, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = gapDp(6f) })
        }
    }

    /**
     * One source in the chooser: the document's real first page (the library's own thumbnail
     * loader and cache, sampled off the main thread), name and "3 pages · 544 KB", a lock badge
     * for a protected file, and a check on the tinted row when it is selected. Rows are 76 dp.
     */
    /**
     * FX1: the page image keeps its own white; the surface BEHIND it is the one shared dark
     * canvas (lane C's sw_cc_canvas) with the same 1dp #3DFFFFFF page edge as CompareView.
     * Lane K's bg_canvas_page_edge.xml is not in this base, so the edge is applied inline here.
     */
    private fun pageThumbBackground() = SwStyle.rounded(
        this,
        SwStyle.color(this, R.color.sw_cc_canvas),
        radiusDp = 8f,
        stroke = Color.parseColor("#3DFFFFFF"),
        strokeDp = 1f
    )

    private fun documentRow(doc: ScanDocument): LinearLayout {
        val selectedHere = doc.id in selected
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            id = R.id.toolSetupDocRow
            tag = doc.id
            isClickable = true
            isFocusable = true
            minimumHeight = SwStyle.dp(this@ToolSetupActivity, 76f)
            val pad = SwStyle.dp(this@ToolSetupActivity, 10f)
            setPadding(pad, pad, pad, pad)
            background = if (selectedHere) {
                SwStyle.gradient(
                    this@ToolSetupActivity,
                    SwStyle.color(this@ToolSetupActivity, R.color.glass_surface_raised),
                    SwStyle.color(this@ToolSetupActivity, R.color.glass_surface),
                    16f,
                    SwStyle.color(this@ToolSetupActivity, R.color.cyan_primary)
                )
            } else {
                SwStyle.card(this@ToolSetupActivity, 16f)
            }
        }
        // 0: the tick stays the row's first child (the selection, never colour alone).
        row.addView(
            ImageView(this).apply {
                id = R.id.toolSetupDocCheck
                setImageResource(R.drawable.ic_sym_check)
                imageTintList = android.content.res.ColorStateList.valueOf(
                    SwStyle.color(this@ToolSetupActivity, R.color.cyan_primary)
                )
                visibility = if (selectedHere) View.VISIBLE else View.INVISIBLE
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            },
            LinearLayout.LayoutParams(
                SwStyle.dp(this@ToolSetupActivity, 22f), SwStyle.dp(this@ToolSetupActivity, 22f)
            ).apply { marginEnd = SwStyle.dp(this@ToolSetupActivity, 10f) }
        )
        // 1: the first page, at least 56 dp wide, 1:1.414.
        val thumb = ImageView(this).apply {
            id = R.id.toolSetupDocThumb
            scaleType = ImageView.ScaleType.CENTER_CROP
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val thumbFrame = FrameLayout(this).apply {
            background = pageThumbBackground()
            clipToOutline = true
            addView(thumb, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            ))
        }
        row.addView(thumbFrame, LinearLayout.LayoutParams(
            SwStyle.dp(this@ToolSetupActivity, 56f), SwStyle.dp(this@ToolSetupActivity, 79f)
        ).apply { marginEnd = SwStyle.dp(this@ToolSetupActivity, 12f) })

        // 2: name (two lines, ellipsis) over the page-count and size line.
        val info = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
        }
        info.addView(SwStyle.text(this, 15.5f, SwStyle.color(this, R.color.text_hologram_hi), bold = true).apply {
            id = R.id.toolSetupDocName
            text = doc.name
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            hyphenationFrequency = android.text.Layout.HYPHENATION_FREQUENCY_NONE
        })
        info.addView(
            SwStyle.text(this, 14f, SwStyle.color(this, R.color.text_hologram_hi)).apply {
                id = R.id.toolSetupDocMeta
                text = resources.getQuantityString(
                    R.plurals.tools_setup_doc_meta, doc.pageCount, doc.pageCount,
                    StatusLine.formatBytes(doc.pdfFile.length())
                )
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            },
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = SwStyle.dp(this@ToolSetupActivity, 3f) }
        )
        row.addView(info, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        // 3: a locked source keeps its lock badge as a direct child of the row.
        if (doc.isLocked) {
            row.addView(
                ImageView(this).apply {
                    setImageResource(R.drawable.ic_sym_lock)
                    imageTintList = android.content.res.ColorStateList.valueOf(
                        SwStyle.color(this@ToolSetupActivity, R.color.gold_pro_primary)
                    )
                    contentDescription = getString(R.string.tools_setup_locked)
                },
                LinearLayout.LayoutParams(
                    SwStyle.dp(this@ToolSetupActivity, 18f), SwStyle.dp(this@ToolSetupActivity, 18f)
                ).apply { marginStart = SwStyle.dp(this@ToolSetupActivity, 8f) }
            )
        }

        // A real first page, through the library's shared loader/cache (off the main thread,
        // sampled, and dropped if the view is re-bound). A locked document shows paper only.
        val firstPage = doc.pageFiles.firstOrNull()
        if (firstPage != null && firstPage.exists() && !doc.isLocked) {
            PageThumbLoader.load(
                firstPage,
                (56f * resources.displayMetrics.density * 2).toInt(),
                ScanFilter.ORIGINAL,
                thumb,
                fitExactly = true,
                skipStale = true
            )
        } else {
            thumb.setImageDrawable(null)
            // Never replace the rounded drawable with a flat fill: that would drop both the
            // shared canvas token and its 1dp page edge. A locked source only tints the inner
            // image slot; the frame stays the same honest empty page surface.
            thumbFrame.background = pageThumbBackground()
            if (doc.isLocked) {
                thumb.setBackgroundColor(SwStyle.color(this, R.color.sw_thumb_locked))
            }
        }

        row.setOnClickListener {
            if (doc.isLocked) promptUnlock(doc) else choose(doc.id)
        }
        return row
    }

    // ---- options ----------------------------------------------------------

    private fun buildOptions() {
        when (tool.id) {
            "pages_by_range", "split", "extract" -> buildRangesOption()
            "pdf_to_images" -> buildPdfToImagesOptions()
            "compress" -> buildCompressOptions()
            "duplicate" -> Unit
            "long_image" -> buildLongImageOption()
            "to_word" -> buildWordOption()
            "to_powerpoint" -> buildPptxOption()
            "to_excel" -> buildExcelOptions()
            "remove_metadata" -> buildCleanOption()
            // ET1: a zero-input tool keeps the screen it really has (source + Continue). The old
            // "This tool has no options." placeholder only described the scaffold itself.
            else -> Unit
        }
    }

    /** The merged tool's two named outcomes (kit C5 segmented control): no extra height over
     * the section label it replaces. */
    private fun rangeModeRow(): View {
        val control = com.scanwhirl.app.ui.kit.SwSegmentedControl(this).apply {
            id = R.id.toolSetupRangeMode
            setSegments(
                listOf(
                    com.scanwhirl.app.ui.kit.SwSegmentedControl.Segment(
                        "separate", getString(R.string.range_mode_separate)
                    ),
                    com.scanwhirl.app.ui.kit.SwSegmentedControl.Segment(
                        "one", getString(R.string.range_mode_one)
                    )
                ),
                selectedId = if (rangeSeparate) "separate" else "one"
            ) { id ->
                rangeSeparate = id == "separate"
                syncRangePreview()
                // The File name section exists only for the one-PDF outcome; rebuild the screen
                // so the field appears/disappears with the chosen outcome.
                render()
            }
        }
        return control
    }

    private fun syncRangePreview() {
        if (!::optionsHost.isInitialized) return
        optionsHost.findViewById<TextView>(R.id.toolSetupRangePreview)?.let { updateRangePreview(it) }
    }

    private fun buildRangesOption() {
        // R2: both outcomes are named in [rangeModeRow] above. Here the range field keeps
        // the exact shape the real-phone overlap fix proved.
        optionsHost.addView(
            field(R.string.tool_intent_page_numbers, R.id.toolSetupRanges, rangesText) { rangesText = it }
        )
        val preview = SwStyle.text(this, 14f, SwStyle.color(this, R.color.text_hologram_hi)).apply {
            id = R.id.toolSetupRangePreview
            setLineSpacing(0f, 1.2f)
        }
        // 8 dp from the field to its own live preview/error line.
        optionsHost.addView(preview, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = gapDp(LABEL_GAP_DP) })
        updateRangePreview(preview)
    }

    private fun updateRangePreview(preview: TextView) {
        val doc = selected.firstOrNull()?.let { id -> docs.firstOrNull { it.id == id } }
        if (doc == null) {
            preview.text = getString(R.string.tools_setup_pick_one)
            applyRunEnabled()
            return
        }
        if (rangesText.isBlank()) {
            // An example always refers to pages the selected file actually has.
            val example = when (doc.pageCount) {
                1 -> "1"
                2 -> "1-2"
                else -> "1, " + doc.pageCount
            }
            preview.text = if (doc.pageCount > 0) getString(R.string.tool_intent_ranges_example, example)
                else getString(R.string.tools_setup_pick_one)
            preview.setTextColor(SwStyle.color(this, R.color.text_hologram_dim))
            applyRunEnabled()
            return
        }
        try {
            val spans = PageRanges.parse(rangesText, doc.pageCount)
            val labels = spans.joinToString(", ") { PageRanges.label(it) }
            preview.text = if (rangeSeparate) {
                resources.getQuantityString(
                    R.plurals.tools_setup_split_preview, spans.size, spans.size, labels
                )
            } else {
                val pages = spans.sumOf { it.size }
                resources.getQuantityString(
                    R.plurals.tools_setup_extract_preview, pages, pages, labels
                )
            }
            preview.setTextColor(SwStyle.color(this, R.color.ok_green))
        } catch (e: IllegalArgumentException) {
            // P1: a typed error carries a string resource; English prose is never
            // printed verbatim into the Hindi screen.
            preview.text = if (e is PageRanges.InvalidPageRange)
                getString(e.messageRes, *e.formatArgs.toTypedArray())
            else getString(R.string.tools_setup_bad_ranges)
            preview.setTextColor(SwStyle.color(this, R.color.laser_danger))
        }
        // ET2: the button follows the range the person sees, not the tap's error message.
        applyRunEnabled()
    }

    private fun buildPdfToImagesOptions() {
        val chips = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val jpg = chip(getString(R.string.tools_setup_jpg), R.id.toolSetupFormatJpg)
        val png = chip(getString(R.string.tools_setup_png), R.id.toolSetupFormatPng)
        fun paint() {
            val jpgOn = format == ScanRepository.ImageExportFormat.JPG
            paintChip(jpg, jpgOn)
            paintChip(png, !jpgOn)
        }
        jpg.setOnClickListener { format = ScanRepository.ImageExportFormat.JPG; paint(); render() }
        png.setOnClickListener { format = ScanRepository.ImageExportFormat.PNG; paint(); render() }
        chips.addView(jpg, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, SwStyle.dp(this, 48f)
        ).apply { marginEnd = SwStyle.dp(this@ToolSetupActivity, 8f) })
        chips.addView(png, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, SwStyle.dp(this, 48f)
        ))
        optionsHost.addView(chips)
        paint()

        if (format == ScanRepository.ImageExportFormat.JPG) {
            val label = SwStyle.text(this, 13f, SwStyle.color(this, R.color.text_hologram_mid)).apply {
                id = R.id.toolSetupQualityValue
                text = getString(R.string.tools_setup_quality_value, quality)
            }
            val seek = SeekBar(this).apply {
                id = R.id.toolSetupQuality
                max = 40
                progress = quality - 60
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(bar: SeekBar?, value: Int, fromUser: Boolean) {
                        quality = 60 + value
                        label.text = getString(R.string.tools_setup_quality_value, quality)
                    }

                    override fun onStartTrackingTouch(bar: SeekBar?) = Unit
                    override fun onStopTrackingTouch(bar: SeekBar?) = Unit
                })
            }
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(
                    SwStyle.text(this@ToolSetupActivity, 13f, SwStyle.color(this@ToolSetupActivity, R.color.text_hologram_mid)).apply {
                        text = getString(R.string.tools_setup_quality)
                    },
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                )
                addView(label)
            }
            optionsHost.addView(row, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = gapDp(GROUP_GAP_DP) })
            optionsHost.addView(seek, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = gapDp(LABEL_GAP_DP) })
        }
        addNote(getString(R.string.cdf1_setup_images_note))
    }

    private fun compressOptionsHeading(): View {
        val heading = sectionLabel(getString(R.string.tools_setup_options)).apply {
            setPadding(0, 0, 0, 0)
        }
        val shortcut = SwStyle.text(this, 14f, SwStyle.color(this, R.color.tok_accent), bold = true).apply {
            id = R.id.toolIntentCustomSize
            text = getString(R.string.tool_intent_custom_size)
            gravity = Gravity.CENTER
            minimumWidth = SwStyle.dp(this@ToolSetupActivity, SwStyle.TOUCH_MIN_DP)
            minimumHeight = SwStyle.dp(this@ToolSetupActivity, SwStyle.TOUCH_MIN_DP)
            setPadding(gapDp(12f), 0, gapDp(12f), 0)
            background = chipBackground(false)
            foreground = SwStyle.pressRipple(this@ToolSetupActivity, 12f)
            setOnFocusChangeListener { view, focused ->
                view.foreground = if (focused) SwStyle.focusOutline(this@ToolSetupActivity, 12f)
                    else SwStyle.pressRipple(this@ToolSetupActivity, 12f)
            }
            SwStyle.asButton(this)
            isFocusable = true
            isEnabled = docsLoaded
            setOnClickListener { revealCustomCompressionSize() }
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, gapDp(4f), 0, gapDp(4f))
            addView(heading, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(shortcut, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = gapDp(LABEL_GAP_DP) })
        }
    }

    /** A second entrance to the existing field, not a second size or preset action. */
    private fun revealCustomCompressionSize() {
        val field = optionsHost.findViewById<EditText>(R.id.toolSetupTarget) ?: return
        val alreadyFocused = field.isFocused
        if (!field.isAttachedToWindow || !field.requestFocus()) return
        if (alreadyFocused) keepFieldAboveBar(field)
        field.post {
            if (!isFinishing && !isDestroyed && field.isAttachedToWindow && field.isFocused &&
                optionsHost.findViewById<EditText>(R.id.toolSetupTarget) === field) {
                WindowCompat.getInsetsController(window, field).show(WindowInsetsCompat.Type.ime())
            }
        }
    }

    private fun buildCompressOptions() {
        // The document's compress sheet wording, in the same order: quality first, smallest last.
        // L3-03: the same ordered labels as the Compress sheet, from one shared table.
        val levels = listOf(
            CompressLevel(CompressionPresentation.levelLabels[0], 0, R.id.toolSetupLevelBest),
            CompressLevel(CompressionPresentation.levelLabels[1], 1, R.id.toolSetupLevelBalanced),
            CompressLevel(CompressionPresentation.levelLabels[2], 2, R.id.toolSetupLevelSmaller),
            CompressLevel(CompressionPresentation.levelLabels[3], 3, R.id.toolSetupLevelSmallest)
        )
        levelRows.clear()
        levelSizes.clear()
        // L3-03: at larger fonts the measured size drops below its label instead of being
        // squeezed beside it. Engine parameters are untouched (see CompressionPresentation).
        val stackEstimate = resources.configuration.fontScale > 1.15f
        // Full-width rows, one level per line: Hindi labels ("सबसे अच्छी क्वालिटी") never fit a
        // three-up chip row at 360 dp, which is what clipped "Mediu / m" on the owner's phone.
        val stack = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            id = R.id.toolSetupLevels
        }
        for (level in levels) {
            val check = ImageView(this).apply {
                id = R.id.toolSetupLevelCheck
                setImageResource(R.drawable.ic_sym_check)
                imageTintList = android.content.res.ColorStateList.valueOf(
                    SwStyle.color(this@ToolSetupActivity, R.color.cyan_primary)
                )
                visibility = View.INVISIBLE
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            val label = SwStyle.text(
                this, 14f, SwStyle.color(this, R.color.text_hologram_dim), bold = true
            ).apply {
                id = R.id.toolSetupLevelLabel
                tag = CHIP_TAG
                text = getString(level.titleRes)
                // L3-03: no definite truncation — a long Hindi label wraps to a second line.
                maxLines = Int.MAX_VALUE
                gravity = Gravity.CENTER_VERTICAL
            }
            val size = SwStyle.text(this, 14f, SwStyle.color(this, R.color.text_hologram_hi)).apply {
                id = R.id.toolSetupLevelSize
                maxLines = 1
                gravity = Gravity.CENTER_VERTICAL or Gravity.END
            }
            val row = LinearLayout(this).apply {
                id = level.id
                orientation = if (stackEstimate) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isClickable = true
                isFocusable = true
                // L3-03: wrap height with a 48dp floor, never a fixed clipped row.
                minimumHeight = SwStyle.dp(this@ToolSetupActivity, 48f)
                val pad = SwStyle.dp(this@ToolSetupActivity, 12f)
                val padV = SwStyle.dp(this@ToolSetupActivity, if (stackEstimate) 8f else 0f)
                setPadding(pad, padV, pad, padV)
                background = chipBackground(false)
                setOnClickListener {
                    this@ToolSetupActivity.level = level.index
                    target = null
                    targetText = ""
                    optionsHost.findViewById<EditText>(R.id.toolSetupTarget)?.setText("")
                    paintLevels()
                }
            }
            row.addView(check, LinearLayout.LayoutParams(
                SwStyle.dp(this@ToolSetupActivity, 20f), SwStyle.dp(this@ToolSetupActivity, 20f)
            ).apply {
                marginEnd = SwStyle.dp(this@ToolSetupActivity, 8f)
                if (stackEstimate) bottomMargin = SwStyle.dp(this@ToolSetupActivity, 4f)
            })
            // L3-03 P1: in a vertical row, width 0 + weight 1 measures to zero
            // and the label disappears. A stacked label must fill the row.
            row.addView(
                label,
                if (stackEstimate) {
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                } else {
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginEnd = SwStyle.dp(this@ToolSetupActivity, 8f)
                    }
                }
            )
            row.addView(size, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { if (stackEstimate) topMargin = SwStyle.dp(this@ToolSetupActivity, 4f) })
            levelRows += row
            levelSizes += size
            stack.addView(row, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = SwStyle.dp(this@ToolSetupActivity, 8f) })
        }
        optionsHost.addView(stack)
        // Valid size and quality preset are mutually exclusive. The paired check
        // makes active size visible without adding a redundant mode picker.
        val sizeLabel = SwStyle.text(this, 16f, SwStyle.color(this, R.color.text_hologram_hi), bold = true).apply {
            id = R.id.toolIntentSizeLabel
            text = getString(CompressionPresentation.aimForSize)
            maxLines = Int.MAX_VALUE
        }
        val sizeCheck = ImageView(this).apply {
            setImageResource(R.drawable.ic_sym_check)
            imageTintList = android.content.res.ColorStateList.valueOf(
                SwStyle.color(this@ToolSetupActivity, R.color.cyan_primary)
            )
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            visibility = View.INVISIBLE
        }
        val sizeHeading = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(sizeLabel, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(sizeCheck, LinearLayout.LayoutParams(SwStyle.dp(this@ToolSetupActivity, 20f),
                SwStyle.dp(this@ToolSetupActivity, 20f)))
        }
        optionsHost.addView(sizeHeading, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = gapDp(LABEL_GAP_DP) })
        val targetError = SwStyle.text(this, 13f, SwStyle.color(this, R.color.tok_danger)).apply {
            id = R.id.toolIntentSizeError
            visibility = View.GONE
            maxLines = Int.MAX_VALUE
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        fun paintTarget() {
            val parsed = parseCompressionTarget()
            val active = parsed is CompressTarget.Result.Bytes
            sizeLabel.isSelected = active
            sizeCheck.visibility = if (active) View.VISIBLE else View.INVISIBLE
            val error = compressionTargetError(parsed)
            targetError.isVisible = error != null
            val message = error?.let { getString(it) }.orEmpty()
            if (targetError.text.toString() != message) targetError.text = message
            paintLevels()
            applyRunEnabled()
        }
        // V2T T2: the same free decimal-KB chips as the Compress sheet, in ONE strip row.
        // A typed target always wins; the selected chip is exposed through its selected paint.
        var suppressChip = false
        val quickStrip = com.scanwhirl.app.ui.kit.SwToolStrip.chips(this, emptyList())
        fun quickId(kb: Int): Int = when (kb) {
            20 -> R.id.v2t_quick_20
            50 -> R.id.v2t_quick_50
            100 -> R.id.v2t_quick_100
            else -> R.id.v2t_quick_200
        }
        fun paintQuick(selectedKb: Int?) {
            quickStrip.updateChips(
                CompressionPresentation.quickTargetKb.map { kb ->
                    val label = getString(CompressionPresentation.quickTargetLabel(kb))
                    com.scanwhirl.app.ui.kit.SwToolStrip.ChipItem(
                        icon = null,
                        label = label,
                        selected = kb == selectedKb
                    ) {
                        suppressChip = true
                        targetText = label
                        optionsHost.findViewById<EditText>(R.id.toolSetupTarget)?.setText(label)
                        paintQuick(kb)
                        suppressChip = false
                    }
                }
            )
            // Keep the four historical chip ids on the real cells (tests and TalkBack find them).
            val host = quickStrip.getChildAt(0) as? ViewGroup ?: return
            val scroller = host.getChildAt(0) as? ViewGroup ?: return
            val content = scroller.getChildAt(0) as? ViewGroup ?: return
            CompressionPresentation.quickTargetKb.forEachIndexed { index, kb ->
                content.getChildAt(index)?.id = quickId(kb)
            }
        }
        val quickHost = LinearLayout(this).apply {
            id = R.id.v2t_quick_group
            orientation = LinearLayout.VERTICAL
            addView(quickStrip)
        }
        optionsHost.addView(quickHost, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = gapDp(LABEL_GAP_DP) })
        // The sheet ends with "Custom size"; the setup page does the same.
        optionsHost.addView(field(
            R.string.tools_pick_custom_size, R.id.toolSetupTarget, targetText,
            inputType = InputType.TYPE_CLASS_TEXT
        ) { text ->
            targetText = text
            paintTarget()
            if (!suppressChip) {
                val match = CompressionPresentation.quickTargetKb.firstOrNull { kb ->
                    text.equals(getString(CompressionPresentation.quickTargetLabel(kb)), true)
                }
                paintQuick(match)
            }
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = gapDp(LABEL_GAP_DP) })
        optionsHost.addView(targetError, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = gapDp(4f) })
        paintQuick(
            CompressionPresentation.quickTargetKb.firstOrNull { kb ->
                targetText.equals(getString(CompressionPresentation.quickTargetLabel(kb)), true)
            }
        )
        paintTarget()
        startEstimate()
        // A re-render (selection change, onResume) rebuilds the size labels: show the estimates
        // that are already known instead of waiting for a job that is skipped.
        updateEstimateLines()
    }

    private fun parseCompressionTarget() = CompressTarget.parse(targetText.trim())

    private fun compressionTargetError(parsed: CompressTarget.Result = parseCompressionTarget()): Int? =
        when (parsed) {
            CompressTarget.Result.Blank, is CompressTarget.Result.Bytes -> null
            CompressTarget.Result.TooLarge -> R.string.compress_target_too_large
            else -> R.string.tools_setup_bad_target
        }

    private data class CompressLevel(val titleRes: Int, val index: Int, val id: Int)

    /** The selected level: soft cyan fill, cyan border and a check, never colour alone. */
    private fun paintLevels() {
        levelRows.forEachIndexed { index, row ->
            val on = targetText.isBlank() && index == level
            row.isSelected = on
            row.background = if (on) {
                SwStyle.rounded(
                    this,
                    SwStyle.color(this, R.color.sw_cyan_soft),
                    radiusDp = 12f,
                    stroke = SwStyle.color(this, R.color.cyan_primary)
                )
            } else {
                chipBackground(false)
            }
            row.findViewById<View>(R.id.toolSetupLevelCheck).visibility =
                if (on) View.VISIBLE else View.INVISIBLE
            row.findViewById<TextView>(R.id.toolSetupLevelLabel).setTextColor(
                SwStyle.color(this, if (on) R.color.cyan_primary else R.color.text_hologram_dim)
            )
            row.findViewById<TextView>(R.id.toolSetupLevelSize).setTextColor(
                SwStyle.color(this, if (on) R.color.text_hologram_mid else R.color.text_hologram_dim)
            )
        }
    }

    /** The kit chip's selected look: cyan border, soft cyan fill and a check. */
    private fun paintChip(chipView: TextView, selected: Boolean) {
        chipView.isSelected = selected
        val ink = SwStyle.color(
            this, if (selected) R.color.cyan_primary else R.color.text_hologram_dim
        )
        chipView.setTextColor(ink)
        chipView.background = if (selected) {
            SwStyle.rounded(
                this,
                SwStyle.color(this, R.color.sw_cyan_soft),
                radiusDp = 12f,
                stroke = SwStyle.color(this, R.color.cyan_primary)
            )
        } else {
            chipBackground(false)
        }
        chipView.setCompoundDrawablesRelativeWithIntrinsicBounds(
            if (selected) R.drawable.ic_sym_check else 0, 0, 0, 0
        )
        // S2 selected-state contrast: the stock white tick nearly vanished on the soft teal
        // fill. The plain tick and the label now use exactly the same selected ink; the
        // outlined selected surface stays, so the state is never colour or tick alone.
        if (selected) {
            chipView.compoundDrawablesRelative.getOrNull(0)?.mutate()?.setColorFilter(
                PorterDuffColorFilter(ink, PorterDuff.Mode.SRC_IN)
            )
        }
        chipView.compoundDrawablePadding = SwStyle.dp(this, 6f)
    }

    /** Estimates each level on two sample pages (the same extrapolation as CompressFlow). */
    private fun startEstimate() {
        val doc = selected.firstOrNull()?.let { id -> docs.firstOrNull { it.id == id } } ?: return
        if (estimatesFor == doc.id) return
        estimatesFor = doc.id
        compressEstimates = null
        updateEstimateLines()
        lifecycleScope.launch {
            val estimates = withContext(Dispatchers.IO) {
                runCatching {
                    val samples = listOfNotNull(
                        doc.pageFiles.firstOrNull(),
                        doc.pageFiles.getOrNull(doc.pageFiles.size / 2)
                    ).distinct().map { it.readBytes() }
                    compressLevels().map { (quality, maxDim) ->
                        val average = samples.map {
                            ImageTools.recompressJpeg(it, quality, maxDim).size.toLong()
                        }.average()
                        // CP1: the same "about" estimate and measured PDF overhead as CompressFlow.
                        SizeUnits.estimateJpegPages(average, doc.pageCount, doc.pageFiles.size)
                    }
                }.getOrNull()
            }
            if (estimates != null && selected.firstOrNull() == doc.id) {
                compressEstimates = estimates
                updateEstimateLines()
            }
        }
    }

    /** Each level's own estimate sits on its row, like the compress sheet's radio list. */
    private fun updateEstimateLines() {
        val estimates = compressEstimates
        levelSizes.forEachIndexed { index, view ->
            view.text = estimates?.getOrNull(index)?.let {
                getString(R.string.cp1_est_only, SizeUnits.format(it))
            }.orEmpty()
        }
    }

    /** The four levels of the document compress sheet: (JPEG quality, longest page side). */
    private fun compressLevels(): List<Pair<Int, Int?>> =
        listOf(80 to null, 65 to 2000, 50 to 1600, 38 to 1200)

    private fun buildLongImageOption() {
        val info = addNote(getString(R.string.tools_setup_long_calculating), topGapDp = GROUP_GAP_DP)
            .apply { id = R.id.toolSetupInfo }
        val doc = selected.firstOrNull()?.let { id -> docs.firstOrNull { it.id == id } } ?: return
        lifecycleScope.launch {
            val plan = withContext(Dispatchers.IO) {
                runCatching {
                    val heights = LongImage.scaledHeights(doc.pageFiles)
                    LongImage.plan(heights).size
                }.getOrNull()
            }
            if (plan != null && !isFinishing) {
                info.text = resources.getQuantityString(R.plurals.tools_setup_long_note, plan, plan)
            } else if (!isFinishing) {
                info.text = getString(R.string.tools_setup_long_failed)
            }
        }
    }

    private fun buildWordOption() {
        val doc = selected.firstOrNull()?.let { id -> docs.firstOrNull { it.id == id } }
        val hasText = doc != null && runCatching { repo.hasOcr(doc.id) }.getOrDefault(false)
        addNote(
            if (hasText) getString(R.string.cdf1_setup_word_note)
            else getString(R.string.cdf1_setup_no_text),
            topGapDp = 0f
        )
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            id = R.id.toolSetupWordPictures
            isClickable = true
            isFocusable = true
            val pad = SwStyle.dp(this@ToolSetupActivity, 12f)
            setPadding(pad, pad, pad, pad)
            // POLISH1: a fixed 48 dp row clipped "Include page pictures" at 2.0; the row
            // sizes to its label but never drops below the 48 dp touch target.
            minimumHeight = SwStyle.dp(this@ToolSetupActivity, 48f)
            background = SwStyle.rounded(
                this@ToolSetupActivity,
                if (wordPictures) SwStyle.color(this@ToolSetupActivity, R.color.glass_surface_raised)
                else SwStyle.color(this@ToolSetupActivity, R.color.glass_surface),
                radiusDp = 12f,
                stroke = if (wordPictures) SwStyle.color(this@ToolSetupActivity, R.color.cyan_primary)
                else SwStyle.color(this@ToolSetupActivity, R.color.sw_field_border)
            )
            setOnClickListener {
                wordPictures = !wordPictures
                render()
            }
            addView(
                ImageView(this@ToolSetupActivity).apply {
                    setImageResource(R.drawable.ic_sym_check)
                    imageTintList = android.content.res.ColorStateList.valueOf(
                        SwStyle.color(this@ToolSetupActivity, R.color.cyan_primary)
                    )
                    visibility = if (wordPictures) View.VISIBLE else View.INVISIBLE
                },
                LinearLayout.LayoutParams(
                    SwStyle.dp(this@ToolSetupActivity, 20f), SwStyle.dp(this@ToolSetupActivity, 20f)
                ).apply { marginEnd = SwStyle.dp(this@ToolSetupActivity, 10f) }
            )
            addView(
                SwStyle.text(this@ToolSetupActivity, 14f, SwStyle.color(this@ToolSetupActivity, R.color.text_hologram_hi)).apply {
                    text = getString(R.string.tools_setup_word_pictures)
                },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            )
        }
        optionsHost.addView(row, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = gapDp(GROUP_GAP_DP) })
        if (wordPictures) addNote(getString(R.string.cdf1_setup_word_pictures_note))
    }

    private fun buildPptxOption() {
        addNote(getString(R.string.cdf1_setup_pptx_note), topGapDp = GROUP_GAP_DP)
    }

    private fun buildExcelOptions() {
        val tables = chip(getString(R.string.tools_setup_excel_tables_only), R.id.toolSetupExcelTables)
        val all = chip(getString(R.string.tools_setup_excel_all_text), R.id.toolSetupExcelAll)
        fun paint() {
            paintChip(tables, excelTablesOnly)
            paintChip(all, !excelTablesOnly)
        }
        tables.setOnClickListener {
            excelTablesOnly = true
            paint()
        }
        all.setOnClickListener {
            excelTablesOnly = false
            paint()
        }
        // Hindi "सिर्फ़ तालिकाएँ" plus the selected check does not fit a half-width chip at
        // 360 dp, so the two choices stack full width like the compress levels.
        val stack = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        stack.addView(tables, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, SwStyle.dp(this, 48f)
        ).apply { bottomMargin = SwStyle.dp(this@ToolSetupActivity, 8f) })
        stack.addView(all, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, SwStyle.dp(this, 48f)
        ))
        optionsHost.addView(stack)
        paint()
        addNote(getString(R.string.cdf1_setup_excel_note))
    }

    private fun buildCleanOption() {
        addNote(getString(R.string.cdf1_setup_metadata_note), topGapDp = GROUP_GAP_DP)
    }

    /** True when the options host holds a control, not only supporting facts (ET1). */
    private fun hasRealOption(): Boolean =
        (0 until optionsHost.childCount).any { index ->
            optionsHost.getChildAt(index).tag != NOTE_TAG
        }

    /** A supporting fact added with the screen's one vertical rhythm. */
    private fun addNote(text: String, topGapDp: Float = LABEL_GAP_DP): TextView {
        val view = note(text)
        optionsHost.addView(view, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = gapDp(topGapDp) })
        return view
    }

    private fun note(text: String): TextView =
        SwStyle.text(this, 14f, SwStyle.color(this, R.color.text_hologram_mid)).apply {
            this.text = text
            // ET1: marks a supporting fact, so the Options heading can tell a fact from a choice.
            tag = NOTE_TAG
            setLineSpacing(0f, 1.25f)
            // Spacing lives on the caller's LayoutParams (addNote), never as hidden padding,
            // so every stacked group uses the same 16/8 dp rhythm.
            setPadding(0, 0, 0, 0)
        }

    private fun field(
        hintRes: Int,
        id: Int,
        initial: String,
        inputType: Int = InputType.TYPE_CLASS_TEXT,
        onChange: (String) -> Unit
    ): EditText = EditText(this).apply {
        this.id = id
        hint = getString(hintRes)
        setHintTextColor(SwStyle.color(this@ToolSetupActivity, R.color.text_hologram_dim))
        setTextColor(SwStyle.color(this@ToolSetupActivity, R.color.text_hologram_hi))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        background = SwStyle.rounded(
            this@ToolSetupActivity,
            SwStyle.color(this@ToolSetupActivity, R.color.glass_surface),
            radiusDp = 14f,
            stroke = SwStyle.color(this@ToolSetupActivity, R.color.sw_field_border)
        )
        val pad = SwStyle.dp(this@ToolSetupActivity, 14f)
        setPadding(pad, pad, pad, pad)
        this.inputType = inputType
        isSingleLine = true
        if (id == R.id.toolSetupTarget) {
            // Keep the unit and example visible even when Hindi needs a second line.
            setHorizontallyScrolling(false)
            maxLines = 3
        }
        // Tapping a field with the IME open scrolls it clear of the pinned Continue button.
        setOnFocusChangeListener { v, focused -> if (focused) keepFieldAboveBar(v) }
        setText(initial)
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                onChange(s?.toString().orEmpty())
                this@ToolSetupActivity.refreshNameError()
                if (this@ToolSetupActivity.tool.id == "split" || this@ToolSetupActivity.tool.id == "extract" ||
                    this@ToolSetupActivity.tool.id == "pages_by_range"
                ) {
                    optionsHost.findViewById<TextView>(R.id.toolSetupRangePreview)
                        ?.let { updateRangePreview(it) }
                }
            }
        })
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        minimumHeight = SwStyle.dp(this@ToolSetupActivity, 52f)
    }

    /**
     * The pinned bar is a sibling of the ScrollView, so a focused field near the bottom would sit
     * behind Continue once the keyboard resizes the viewport. Scroll by the field's own offset in
     * the content, leaving one bar plus a little air below it.
     */
    private fun keepFieldAboveBar(field: View) {
        field.post {
            if (!field.isAttachedToWindow || !field.isFocused) return@post
            val scroll = findViewById<ScrollView>(R.id.toolSetupScroll) ?: return@post
            var y = 0
            var parent = field.parent
            while (parent is View && parent !== scroll) {
                y += parent.top
                parent = parent.parent
            }
            y += field.bottom
            // The bar sits outside the viewport. Reserve extra clearance only if
            // there is still room for the entire field above it.
            val available = scroll.height - SwStyle.dp(this, 12f)
            val visibleBottom = available - pinnedBarHeight.coerceAtMost((available - field.height).coerceAtLeast(0))
            scroll.scrollTo(0, maxOf(0, y - visibleBottom))
        }
    }

    /**
     * A single-line option chip. Its label must fit at 360 dp in English and Hindi: no wrap,
     * no ellipsis, 48 dp tall tap target (the owner's phone clipped "Medium" to "Mediu / m").
     */
    private fun chip(text: String, id: Int): TextView =
        SwStyle.text(this, 14f, SwStyle.color(this, R.color.text_hologram_dim), bold = true).apply {
            this.id = id
            tag = CHIP_TAG
            this.text = text
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(
                SwStyle.dp(this@ToolSetupActivity, 10f), 0,
                SwStyle.dp(this@ToolSetupActivity, 10f), 0
            )
            background = chipBackground(false)
        }

    private fun chipBackground(on: Boolean) = SwStyle.rounded(
        this,
        if (on) SwStyle.color(this, R.color.glass_surface_raised)
        else SwStyle.color(this, R.color.glass_surface),
        radiusDp = 12f,
        stroke = if (on) SwStyle.color(this, R.color.cyan_primary)
        else SwStyle.color(this, R.color.sw_field_border)
    )

    // ---- selection --------------------------------------------------------
    private fun choose(docId: String) {
        if (tool.id == "merge" || tool.id == "zip") {
            if (docId in selected) selected.remove(docId) else selected += docId
        } else {
            selected.clear()
            selected += docId
        }
        // A new source gets a new prefill, but only while the field still shows our own default;
        // a name the person typed is never silently replaced.
        if (hasNameField() && (nameText.isBlank() || nameText == autoName)) {
            nameText = suggestedNameForSelection()
            autoName = nameText
        }
        // ZIP keeps the picker open, including after expanding a preselected source.
        sourceExpanded = false
        if (tool.id == "zip") foldSources = false
        if (!isMultiSource()) foldSources = true
        render()
    }

    /** `<stem> - <localised verb>` for the first selected source, collision-safe. */
    private fun suggestedNameForSelection(): String {
        val source = selected.firstOrNull()?.let { id -> docs.firstOrNull { it.id == id } }
            ?: return ""
        return ToolNaming.suggested(this, toolId, source.name, docs.map { it.name })
    }

    /** The final typed name (collision handled by the field), or null when no field is shown. */
    private fun finalCopyName(): String? {
        val field = nameField ?: return null
        return field.finalName().trim().takeIf { it.isNotBlank() }
    }

    /**
     * A locked source is not a dead end: L3's Unlock sheet takes the password, then the user
     * is told what removing the protection does before anything is changed.
     */
    private fun promptUnlock(doc: ScanDocument) {
        UnlockSheet.showWithGrant(
            activity = this,
            documentName = doc.name,
            verify = { candidate -> repo.checkPdfPassword(doc.id, candidate) },
            onUnlocked = { grant -> unlockAndSelect(doc, grant) }
        )
    }

    /**
     * SAFE-UNLOCK-CONSENT: a right password only proves the file opens. Removing its password
     * changes the copy in the library for good, so that is a separate, explicit yes. Cancel,
     * Back and an outside tap leave the document encrypted and this row unselected; only the
     * primary button reaches [removeProtectionAndSelect].
     */
    private fun unlockAndSelect(doc: ScanDocument, grant: ScanRepository.PdfPasswordGrant) {
        SwSheet.builder(this)
            .setTitle(R.string.tools_setup_unlock_consent_title)
            .setMessage(
                getString(R.string.tools_setup_unlock_consent_body, getString(tool.title))
            )
            .setPrimary(R.string.tools_setup_unlock_consent_primary) {
                removeProtectionAndSelect(doc, grant)
            }
            .setSecondary(R.string.sheet_cancel)
            .build()
            .show()
    }

    /** Runs only after the explicit yes: unlocks the library copy and picks it for the tool. */
    private fun removeProtectionAndSelect(doc: ScanDocument, grant: ScanRepository.PdfPasswordGrant) {
        progressOverlay.isVisible = true
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) { repo.unlockPdf(doc.id, grant) }
                docs = runCatching { repo.listDocuments() }.getOrDefault(emptyList())
                if (tool.id == "merge" || tool.id == "zip") {
                    selected += doc.id
                } else {
                    selected.clear()
                    selected += doc.id
                }
                progressOverlay.isVisible = false
                render()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                progressOverlay.isVisible = false
                render()
                fail(getString(R.string.tools_setup_failed, setupFailureReason(e)))
            }
        }
    }

    // ---- run --------------------------------------------------------------

    private fun run() {
        errorView.isVisible = false
        // F11 (H3-4): every tool here reads the document's SAVED pages and this screen shows no
        // draft bar, so a document with unsaved page edits gets the document screen's own
        // question first. The cheap check is the ids read with the listing, so an ordinary tap
        // still validates and answers at once; the dispatcher re-reads the draft before running.
        if (selected.none { it in draftIds }) {
            runTool()
            return
        }
        DocumentActionDispatcher.confirmSavedPages(
            activity = this,
            repo = repo,
            docIds = selected.toList(),
            onFinishEditing = { doc ->
                startActivity(DocumentViewerActivity.intent(this, doc.id))
                finish()
            }
        ) { runTool() }
    }

    /** Pages by range: one new file per range span (the old Split outcome). */
    private fun runSeparateFiles(docId: String?) {
        val doc = docId?.let { id -> docs.firstOrNull { it.id == id } }
            ?: return fail(getString(R.string.tools_setup_pick_one))
        val spans = try {
            PageRanges.parse(rangesText, doc.pageCount)
        } catch (e: IllegalArgumentException) {
            return fail(
                if (e is PageRanges.InvalidPageRange)
                    getString(e.messageRes, *e.formatArgs.toTypedArray())
                else getString(R.string.tools_setup_bad_ranges)
            )
        }
        execute({
            val ids = repo.splitByRange(doc.id, spans).map { it.id }
            ids to captureDocs(ids)
        }) { (ids, identity) -> openDocs(ids, outputIdentity = identity) }
    }

    /** Pages by range: every selected page in one new PDF (the old Extract outcome). */
    private fun runOneNewPdf(docId: String?, copyName: String?) {
        val doc = docId?.let { id -> docs.firstOrNull { it.id == id } }
            ?: return fail(getString(R.string.tools_setup_pick_one))
        val spans = try {
            PageRanges.parse(rangesText, doc.pageCount)
        } catch (e: IllegalArgumentException) {
            return fail(
                if (e is PageRanges.InvalidPageRange)
                    getString(e.messageRes, *e.formatArgs.toTypedArray())
                else getString(R.string.tools_setup_bad_ranges)
            )
        }
        val indices = spans.flatMap { it.indices().toList() }.distinct().sorted()
        execute({
            val created = repo.extractPages(doc.id, indices)
            // extractPages has no name parameter: apply the typed name right after creation.
            copyName?.let { repo.renameDocument(created.id, it) }
            val ids = listOf(created.id)
            ids to captureDocs(ids)
        }) { (ids, identity) -> openDocs(ids, outputIdentity = identity) }
    }

    private fun runTool() {
        if (nameFieldVisible() && nameText.isBlank()) {
            fail(getString(R.string.co_name_required))
            return
        }
        val docId = selected.firstOrNull()
        // The typed, collision-safe name is read once on the main thread; the IO block below
        // never touches the field.
        val copyName = finalCopyName()
            ?: selected.firstOrNull()?.let { id -> docs.firstOrNull { it.id == id } }
                ?.let { ToolNaming.suggested(this, toolId, it.name, docs.map { doc -> doc.name }) }
                .orEmpty()
                .takeIf { it.isNotBlank() }
        when (tool.id) {
            // R1: all three ids honour the visible choice; the door only preselects it.
            "pages_by_range", "split", "extract" ->
                if (rangeSeparate) runSeparateFiles(docId) else runOneNewPdf(docId, copyName)
            "duplicate" -> {
                val doc = docId?.let { id -> docs.firstOrNull { it.id == id } }
                    ?: return fail(getString(R.string.tools_setup_pick_one))
                execute({
                    val ids = listOf(repo.duplicateDocument(doc.id, copyName).id)
                    ids to captureDocs(ids)
                }) { (ids, identity) -> openDocs(ids, outputIdentity = identity) }
            }
            "merge" -> {
                val ids = selected.toList()
                if (ids.size < 2) return fail(getString(R.string.tools_setup_need_two))
                execute({
                    val out = listOf(repo.mergeDocuments(ids, copyName).id)
                    out to captureDocs(out)
                }) { (out, identity) -> openDocs(out, outputIdentity = identity) }
            }
            "compress" -> {
                val doc = docId?.let { id -> docs.firstOrNull { it.id == id } }
                    ?: return fail(getString(R.string.tools_setup_pick_one))
                val targetBytes = when (val parsed = parseCompressionTarget()) {
                    CompressTarget.Result.Blank -> null
                    is CompressTarget.Result.Bytes -> parsed.value
                    // H3-7: name the ceiling instead of silently chasing a saturated 2 GiB.
                    CompressTarget.Result.TooLarge ->
                        return fail(getString(R.string.compress_target_too_large))
                    else -> return fail(getString(R.string.tools_setup_bad_target))
                }
                target = targetBytes
                val before = doc.pdfFile.takeIf { it.isFile }?.length()
                execute({
                    val out = if (targetBytes != null) {
                        repo.compressScanToTargetForResult(doc.id, targetBytes)?.id
                    } else {
                        val (quality, maxDim) = compressLevel()
                        repo.compressScanForResult(doc.id, quality, maxDim)?.id
                    }
                    val ids = listOfNotNull(out)
                    // compressScan* has no name parameter (ScanRepository is not ours to change),
                    // so apply the typed name right after the producer created the copy.
                    ids.firstOrNull()?.let { id -> copyName?.let { repo.renameDocument(id, it) } }
                    // L3-02 P1: this block runs on Dispatchers.IO, so hashing here
                    // never blocks the main thread.
                    val identity = ToolResultActivity.captureOutputIdentityBlocking(
                        this@ToolSetupActivity, ids, emptyList()
                    )
                    Pair(ids, identity)
                }) { (ids, identity) ->
                    if (ids.isEmpty()) {
                        startActivity(ToolResultActivity.intentLastResult(this))
                        finish()
                        return@execute
                    }
                    openDocs(ids, targetBytes = targetBytes,
                        receiptSourceId = doc.id, outputIdentity = identity, beforeBytes = before)
                }
            }
            "pdf_to_images" -> {
                val doc = docId?.let { id -> docs.firstOrNull { it.id == id } }
                    ?: return fail(getString(R.string.tools_setup_pick_one))
                val imageFormat = format
                val imageQuality = quality
                val single = doc.pageCount == 1
                val name = (copyName ?: baseName(doc)) + imageOutputSuffix(doc.pageCount, imageFormat)
                execute({
                    val out = File(outputDir(), name)
                    repo.pdfToImages(doc.id, imageFormat, zip = !single, outFile = out, quality = imageQuality)
                    val result = ResultFiles(listOf(out), mimeFor(out))
                    result to captureFiles(result.files)
                }) { (result, identity) -> openFiles(result.files, result.mime, outputIdentity = identity) }
            }
            "long_image" -> {
                val doc = docId?.let { id -> docs.firstOrNull { it.id == id } }
                    ?: return fail(getString(R.string.tools_setup_pick_one))
                execute({
                    // exportLongImage appends " - long" itself; write first, then apply the typed
                    // name exactly (single image, or "name 1 of N" when the stitch splits).
                    val verb = ToolNaming.verb(this@ToolSetupActivity, "long_image")
                    val base = copyName?.removeSuffix(" - $verb")?.trim()?.takeIf { it.isNotBlank() }
                        ?: doc.name
                    val written = repo.exportLongImage(doc.id, outputDir(), base)
                    val files = if (copyName.isNullOrBlank()) written else written.mapIndexed { i, f ->
                        val target = File(
                            f.parentFile,
                            if (written.size == 1) "$copyName.jpg"
                            else "$copyName ${i + 1} of ${written.size}.jpg"
                        )
                        f.renameTo(target)
                        if (target.isFile) target else f
                    }
                    val result = ResultFiles(files, "image/jpeg")
                    result to captureFiles(result.files)
                }) { (result, identity) -> openFiles(result.files, result.mime, outputIdentity = identity) }
            }
            "to_word" -> {
                val doc = docId?.let { id -> docs.firstOrNull { it.id == id } }
                    ?: return fail(getString(R.string.tools_setup_pick_one))
                var unreadPages: List<Int> = emptyList()
                execute({
                    val out = File(outputDir(), "${copyName ?: baseName(doc)}.docx")
                    val file = repo.exportWord(doc.id, out, includePictures = wordPictures) {
                        unreadPages = it
                    }
                    val result = ResultFiles(listOf(file), DOCX_MIME)
                    result to captureFiles(result.files)
                }) { (result, identity) ->
                    // O1-1: an export with unread pages is never reported as complete.
                    val unread = unreadPages.size
                    val note = if (unread > 0) {
                        resources.getQuantityString(R.plurals.tools_unread_pages, unread, unread)
                    } else null
                    openFiles(result.files, result.mime, note = note, outputIdentity = identity)
                }
            }
            "to_powerpoint" -> {
                val doc = docId?.let { id -> docs.firstOrNull { it.id == id } }
                    ?: return fail(getString(R.string.tools_setup_pick_one))
                execute({
                    val out = File(outputDir(), "${copyName ?: baseName(doc)}.pptx")
                    repo.exportPowerPoint(doc.id, out)
                    val result = ResultFiles(listOf(out), PPTX_MIME)
                    result to captureFiles(result.files)
                }) { (result, identity) -> openFiles(result.files, result.mime, outputIdentity = identity) }
            }
            "to_excel" -> {
                val doc = docId?.let { id -> docs.firstOrNull { it.id == id } }
                    ?: return fail(getString(R.string.tools_setup_pick_one))
                execute({
                    val out = File(outputDir(), "${copyName ?: baseName(doc)}.xlsx")
                    val report = repo.exportExcel(
                        doc.id, out,
                        tablesOnly = excelTablesOnly,
                        noTableNote = getString(R.string.tools_excel_no_table)
                    )
                    val run = ExcelRun(report, doc)
                    run to captureFiles(listOfNotNull(report.file))
                }) { (run, identity) ->
                    val file = run.report.file
                    if (file == null) {
                        showNoTables(run.doc, run.report.unreadPages.size, run.report.totalPages)
                    } else {
                        // O1-6: show the unread count as well as the table count; neither is hidden.
                        val notes = mutableListOf<String>()
                        if (excelTablesOnly) {
                            notes += getString(
                                R.string.tools_excel_tables_note,
                                run.report.tablePages, run.report.totalPages
                            )
                        }
                        val unread = run.report.unreadPages.size
                        if (unread > 0) {
                            notes += resources.getQuantityString(R.plurals.tools_unread_pages, unread, unread)
                        }
                        openFiles(
                            listOf(file), XLSX_MIME,
                            note = notes.joinToString("\n").takeIf { it.isNotBlank() },
                            outputIdentity = identity
                        )
                    }
                }
            }
            "zip" -> {
                val ids = selected.toList()
                if (ids.isEmpty()) return fail(getString(R.string.tools_setup_pick_one))
                execute({
                    val chosen = ids.mapNotNull { id -> docs.firstOrNull { it.id == id } }
                    val out = File(
                        outputDir(),
                        "${copyName ?: getString(R.string.tools_setup_zip_name)}.zip"
                    )
                    ZipExporter.export(chosen, out)
                    val result = ResultFiles(listOf(out), "application/zip")
                    result to captureFiles(result.files)
                }) { (result, identity) -> openFiles(result.files, result.mime, outputIdentity = identity) }
            }
            "remove_metadata" -> {
                val doc = docId?.let { id -> docs.firstOrNull { it.id == id } }
                    ?: return fail(getString(R.string.tools_setup_pick_one))
                execute({
                    val created = repo.removeMetadata(doc.id)
                    // removeMetadata has no name parameter: apply the typed name after creation.
                    copyName?.let { repo.renameDocument(created.id, it) }
                    val out = listOf(created.id)
                    out to captureDocs(out)
                }) { (out, identity) -> openDocs(out, outputIdentity = identity) }
            }
            else -> fail(getString(R.string.tools_setup_nothing))
        }
    }

    private fun compressLevel(): Pair<Int, Int?> = when (level) {
        0 -> 80 to null
        2 -> 50 to 1600
        3 -> 38 to 1200
        else -> 65 to 2000
    }

    private fun baseName(doc: ScanDocument): String =
        // H2-7: only a known extension is removed ("12.05.2025 Rent receipt" stays whole).
        com.scanwhirl.app.util.ExportNames.baseName(doc.name)

    private fun outputDir(): File =
        File(cacheDir, "documents/tools/${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}")
            .apply { mkdirs() }

    private fun mimeFor(file: File): String = when {
        file.name.endsWith(".zip") -> "application/zip"
        file.name.endsWith(".png") -> "image/png"
        else -> "image/jpeg"
    }

    /**
     * Opens the result for new library documents. [targetBytes] is Compress's wanted size, so the
     * result can say honestly when that size was not reached (T05).
     */
    private fun openDocs(
        ids: List<String>,
        targetBytes: Long? = null,
        receiptSourceId: String? = null,
        outputIdentity: String? = null,
        beforeBytes: Long? = null
    ) {
        if (ids.isEmpty()) return fail(getString(R.string.tools_result_nothing))
        startActivity(
            ToolResultActivity.intent(
                this, com.scanwhirl.app.ui.result.ResultSpec(tool.id, docIds = ids, targetBytes = targetBytes,
                receiptSourceId = receiptSourceId, outputIdentity = outputIdentity,
                adjustIntent = Intent(intent), beforeBytes = beforeBytes)
            )
        )
    }

    private fun openFiles(
        files: List<File>,
        mime: String,
        note: String? = null,
        outputIdentity: String? = null
    ) {
        if (files.isEmpty()) return fail(getString(R.string.tools_result_nothing))
        startActivity(ToolResultActivity.intent(this, com.scanwhirl.app.ui.result.ResultSpec(tool.id, files = files,
            mime = mime, note = note, outputIdentity = outputIdentity, adjustIntent = Intent(intent))))
    }

    /** Blocking helpers: called only inside execute()'s Dispatchers.IO block. */
    private fun captureDocs(ids: List<String>): String? =
        ToolResultActivity.captureOutputIdentityBlocking(this, ids, emptyList())

    private fun captureFiles(files: List<File>): String? =
        ToolResultActivity.captureOutputIdentityBlocking(this, emptyList(), files)

    /**
     * To Excel, Tables only: nothing was written. O1-4: when pages were unreadable, say how many
     * instead of claiming no page has a table; we never looked at their content.
     */
    private fun showNoTables(doc: ScanDocument, unread: Int, total: Int) {
        val title: Int
        val message: String
        when {
            unread > 0 && unread == total -> {
                title = R.string.tools_excel_unread_all_title
                message = getString(R.string.tools_excel_unread_all_msg, unread, total)
            }
            unread > 0 -> {
                title = R.string.tools_excel_no_tables_title
                message = getString(R.string.tools_excel_no_tables_unread_msg, unread, total)
            }
            else -> {
                title = R.string.tools_excel_no_tables_title
                message = getString(R.string.tools_excel_no_tables_msg)
            }
        }
        SwSheet.builder(this)
            .setTitle(title)
            .setMessage(message)
            .setPrimary(R.string.tools_excel_export_all) { exportAllText(doc) }
            .setSecondary(R.string.sheet_cancel)
            .build()
            .show()
    }

    private fun exportAllText(doc: ScanDocument) {
        execute({
            val out = File(outputDir(), "${baseName(doc)}.xlsx")
            repo.exportExcel(
                doc.id, out,
                tablesOnly = false,
                noTableNote = getString(R.string.tools_excel_no_table)
            )
            val files = listOf(out)
            files to captureFiles(files)
        }) { (files, identity) -> openFiles(files, XLSX_MIME, outputIdentity = identity) }
    }

    private fun fail(message: String) {
        errorView.text = message
        errorView.isVisible = true
    }

    /**
     * T37: a page with no recognised text is not a dead end. Name the setting that decides
     * whether the text can be read and give one tap into it; the message stays in the error
     * line after the sheet closes.
     */
    private fun showNoTextGuidance() {
        val message = getString(R.string.tools_word_no_text)
        errorView.text = message
        errorView.isVisible = true
        SwSheet.builder(this)
            .setTitle(R.string.tools_word_no_text_title)
            .setMessage(message)
            .setPrimary(R.string.tools_word_change_language) {
                startActivity(com.scanwhirl.app.ui.SettingsActivity.intent(this))
            }
            .setSecondary(R.string.sheet_cancel)
            .build()
            .show()
    }

    /**
     * P1: known failures are named in the user's language. A JVM message is
     * diagnostics only and is never shown, even as an English fallback.
     */
    private fun setupFailureReason(e: Throwable): String = when {
        ImageTools.isTooLargePhoto(e) -> getString(R.string.p1_setup_failed_too_large)
        e.message?.contains("no pages", true) == true ||
            e.message?.contains("empty document", true) == true ->
            getString(R.string.p1_setup_failed_no_pages)
        e.message?.contains("space", true) == true ||
            e.message?.contains("storage", true) == true ->
            getString(R.string.p1_setup_failed_no_space)
        e is IllegalArgumentException -> getString(R.string.p1_setup_failed_invalid_input)
        e is IllegalStateException -> getString(R.string.p1_setup_failed_unavailable)
        else -> getString(R.string.p1_setup_failed_generic)
    }

    private fun <T> execute(block: suspend () -> T, onDone: (T) -> Unit) {
        progressOverlay.isVisible = true
        runButton.isEnabled = false
        lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.IO) { block() }
                progressOverlay.isVisible = false
                applyRunEnabled()
                onDone(result)
            } catch (e: CancellationException) {
                throw e
            } catch (e: ScanRepository.NoTextForExportException) {
                progressOverlay.isVisible = false
                applyRunEnabled()
                showNoTextGuidance()
            } catch (e: Exception) {
                progressOverlay.isVisible = false
                applyRunEnabled()
                fail(getString(R.string.tools_setup_failed, setupFailureReason(e)))
            }
        }
    }

    private data class ResultFiles(val files: List<File>, val mime: String)

    private data class ExcelRun(val report: ScanRepository.ExcelExport, val doc: ScanDocument)

    companion object {
        private const val EXTRA_TOOL_ID = "tool_id"
        private const val EXTRA_SELECTED_DOC_ID = "v2t_selected_doc_id"
        /** Room kept at the end of the list for the pinned action bar (before its height is known). */
        private const val BAR_CLEARANCE_DP = 96f
        /** One vertical rhythm: 16 dp between stacked groups, 8 dp from a label to its control. */
        private const val GROUP_GAP_DP = 16f
        private const val LABEL_GAP_DP = 8f
        /** Every option chip label carries this tag, so a UI test can walk the chips on any tool. */
        const val CHIP_TAG = "swChip"
        /** The prospective new-copy note under the name field (no new resource id needed). */
        const val RECEIPT_TAG = "co_new_copy_prospective"
        /** A supporting fact, not a control: ET1's Options heading ignores these. */
        const val NOTE_TAG = "swOptionNote"
        /** The scrollable clearance child below the last option. */
        const val BOTTOM_SPACER_TAG = "co_bottom_spacer"
        /** Inline required-name error under the editable field. */
        const val NAME_ERROR_TAG = "co_name_required"
        /** Material's disabled alpha: a disabled button at full alpha still looks tappable. */
        private const val DISABLED_ALPHA = 0.38f

        // H5-2: recreation state, so the screen keeps its document and typed values.
        private const val KEY_SELECTED = "com.scanwhirl.app.ui.tools.SELECTED"
        private const val KEY_FORMAT = "com.scanwhirl.app.ui.tools.FORMAT"
        private const val KEY_QUALITY = "com.scanwhirl.app.ui.tools.QUALITY"
        private const val KEY_LEVEL = "com.scanwhirl.app.ui.tools.LEVEL"
        private const val KEY_RANGES = "com.scanwhirl.app.ui.tools.RANGES"
        private const val KEY_NAME = "com.scanwhirl.app.ui.tools.NAME"
        private const val KEY_TARGET = "com.scanwhirl.app.ui.tools.TARGET"
        private const val KEY_WORD_PICTURES = "com.scanwhirl.app.ui.tools.WORD_PICTURES"
        private const val KEY_EXCEL_TABLES = "com.scanwhirl.app.ui.tools.EXCEL_TABLES"
        private const val KEY_RANGE_SEPARATE = "com.scanwhirl.app.ui.tools.RANGE_SEPARATE"
        private const val DOCX_MIME =
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        private const val PPTX_MIME =
            "application/vnd.openxmlformats-officedocument.presentationml.presentation"
        private const val XLSX_MIME =
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"

        fun intent(context: Context, toolId: String): Intent =
            Intent(context, ToolSetupActivity::class.java).putExtra(EXTRA_TOOL_ID, toolId)

        /** V2T T2: open the setup for a specific verified output document. */
        fun intent(context: Context, toolId: String, selectedDocId: String): Intent =
            intent(context, toolId).putExtra(EXTRA_SELECTED_DOC_ID, selectedDocId)

        /** The tool id this intent opens (tests and the shell read it). */
        fun toolIdOf(intent: Intent): String? = intent.getStringExtra(EXTRA_TOOL_ID)
    }
}
