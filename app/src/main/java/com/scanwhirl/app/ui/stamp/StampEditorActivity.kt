package com.scanwhirl.app.ui.stamp

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import androidx.core.widget.NestedScrollView
import androidx.lifecycle.lifecycleScope
import com.google.android.material.snackbar.Snackbar
import com.scanwhirl.app.R
import com.scanwhirl.app.ui.V2vFailureCopy
import com.scanwhirl.app.ui.TrashActions
import com.scanwhirl.app.databinding.ActivityStampEditorBinding
import com.scanwhirl.app.model.ScanDocument
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.store.SignatureStore
import com.scanwhirl.app.store.StampStore
import com.scanwhirl.app.ui.BaseActivity
import com.scanwhirl.app.ui.applySystemBarsPadding
import com.scanwhirl.app.ui.kit.SwHeader
import com.scanwhirl.app.ui.kit.SwNameField
import com.scanwhirl.app.ui.kit.SwSheet
import com.scanwhirl.app.ui.kit.SwStyle
import com.scanwhirl.app.ui.kit.SwPagePager
import com.scanwhirl.app.ui.kit.SwToolStrip
import com.scanwhirl.app.ui.kit.SwType
import com.scanwhirl.app.ui.tools.ToolResultActivity
import com.scanwhirl.app.util.ExportNames
import com.scanwhirl.app.util.ImageTools
import com.scanwhirl.app.util.InkExtract
import com.scanwhirl.app.util.OutputNames
import com.scanwhirl.app.util.PageStamp
import com.scanwhirl.app.util.Sha256
import com.scanwhirl.app.util.SensitiveScan
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.UUID

/**
 * L5 Phase B — the Stamp editor (70 §3 "Edit & sign", product spec §3.7).
 *
 * Page view with drag / resize / rotate handles, a tool row, undo/redo and **Save as a new
 * copy**. Every tool bakes a real mark through [PageStamp]; Redact can suggest boxes from the
 * page's OCR geometry. The source document is never written (see
 * `ScanRepository.stampDocument`).
 *
 * The screen is a thin shell over [StampEditorState]; the page surface is [StampCanvasView].
 * It is launched with [EXTRA_DOC_ID] and optionally [EXTRA_TOOL], so the Tools hub's
 * Sign / Add text / Draw / Highlight / Watermark / Page numbers / Stamp / Redact tiles can
 * open it already armed.
 */
class StampEditorActivity : BaseActivity() {

    companion object {
        const val EXTRA_DOC_ID = "com.scanwhirl.app.ui.stamp.DOC_ID"
        const val EXTRA_TOOL = "com.scanwhirl.app.ui.stamp.TOOL"
        const val EXTRA_NEW_DOC_ID = "com.scanwhirl.app.ui.stamp.NEW_DOC_ID"

        const val TOOL_SIGN = "sign"
        const val TOOL_TEXT = "text"
        const val TOOL_DRAW = "draw"
        const val TOOL_HIGHLIGHT = "highlight"
        const val TOOL_WATERMARK = "watermark"
        const val TOOL_PAGE_NUMBERS = "page_numbers"
        const val TOOL_STAMP = "stamp"
        const val TOOL_REDACT = "redact"
        const val TOOL_MASK_AADHAAR = "mask_aadhaar"

        private const val DISABLED_ALPHA = 0.38f

        /**
         * E4: the four paper-ink swatches of the Text format bar, in spec order. A mark whose
         * colour is not one of these shows no selected swatch and is never recoloured silently.
         */
        private val TEXT_SWATCHES = intArrayOf(
            0xFF000000.toInt(), // Black
            0xFF145A9E.toInt(), // Blue
            0xFFA6342B.toInt(), // Red
            0xFF006873.toInt()  // Teal
        )

        /** C1 item 4: Back is held only this long during a Save, then the person may leave. */
        internal var saveTimeoutMs: Long = 60_000L

        // H5-1: recreation (rotation, dark mode, font size, language) must not lose user work.
        private const val KEY_MARKS_FILE = "com.scanwhirl.app.ui.stamp.MARKS_FILE"
        private const val KEY_PENDING_PHOTO = "com.scanwhirl.app.ui.stamp.PENDING_PHOTO"
        private const val KEY_INK_KIND = "com.scanwhirl.app.ui.stamp.INK_KIND"
        private const val KEY_HIDE_MODE = "com.scanwhirl.app.ui.stamp.HIDE_MODE"
        private const val KEY_HIDE_LABEL = "com.scanwhirl.app.ui.stamp.HIDE_LABEL"

        /** Cache folder for the serialised editor while the screen is being recreated. */
        private const val STATE_DIR = "stamp_editor"

        /** Intent for a screen or the Tools hub: open [docId] with [tool] already armed. */
        fun intent(context: android.content.Context, docId: String, tool: String? = null): Intent =
            Intent(context, StampEditorActivity::class.java)
                .putExtra(EXTRA_DOC_ID, docId)
                .putExtra(EXTRA_TOOL, tool)
    }

    private lateinit var binding: ActivityStampEditorBinding
    private lateinit var repo: ScanRepository
    private lateinit var document: ScanDocument
    private lateinit var signatureStore: SignatureStore
    private lateinit var stampStore: StampStore

    /** Which list a photo import feeds: the signatures sheet or My stamps. */
    private enum class InkKind { SIGNATURE, STAMP }

    private var inkKind = InkKind.SIGNATURE
    internal var pendingPhotoFile: File? = null

    /** H5-1: the file holding this screen's marks while it is being recreated. */
    private var stateFile: File? = null

    /**
     * F1/ST1: the Hide box action, its rail cell and its More row all reference the same redact
     * glyph as the hub (`ic_sym_ink_eraser`). Its 1.3.0 geometry is restored in the drawable by
     * the icon lane; this screen must never swap in a second box/eraser variant of its own.
     */
    private val hideGlyph = R.drawable.ic_sym_ink_eraser

    private val inkGallery = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) return@registerForActivityResult
        lifecycleScope.launch {
            val file = withContext(Dispatchers.IO) { copyPhotoToCache(uri) }
            if (file == null) {
                note(getString(R.string.stamp_ink_none))
            } else {
                loadInk(file)
            }
        }
    }

    private val inkCamera = registerForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val file = pendingPhotoFile
        pendingPhotoFile = null
        if (!ok || file == null) return@registerForActivityResult
        loadInk(file)
    }

    internal lateinit var editor: StampEditorState
        private set

    /** True once a find/mask flow seeded redactions: save as "<name> - Masked/Redacted". */
    private var hideMode = false

    /** Output label for the current hide flow: "Masked" (Aadhaar preset) or "Redacted". */
    private var hideLabelRes = R.string.private_info_label

    private var findRunning = false

    /**
     * What one "Hide private info" run found. [unreadablePages] are 0-based indexes whose text
     * could not be read at all: those pages were not checked, so they are never called clean.
     */
    internal data class FindOutcome(
        val hits: List<Pair<Int, SensitiveScan.Hit>>,
        val unreadablePages: List<Int> = emptyList()
    )

    /** Test seam: replaces OCR detection with synthetic per-page hits. */
    internal var findScanner: (suspend (List<File>) -> FindOutcome)? = null

    private var saving = false
    private var savingStartedAt = 0L
    private var review: StampReview? = null
    private var pager: SwPagePager? = null

    /** R1: the standard header (back + document name + "Edit & sign"). */
    private var header: SwHeader? = null

    /** R1: the ONE scrolling tool strip; the armed tool paints its plate. */
    private var toolStrip: SwToolStrip? = null
    private var toolStripState: String? = null
    private var formatState: String? = null

    private data class Swatch(
        val cell: View,
        val label: TextView,
        val ring: View,
        val color: Int
    )

    /** One strip tool: its stable cell id, glyph and label are declared together. */
    private data class ToolSpec(
        val id: Int,
        val icon: Int,
        val label: Int,
        val selected: Boolean,
        val action: () -> Unit
    )

    /** Page identity (name -> sha256) captured when the review opened. */
    private var reviewedPages: LinkedHashMap<String, String> = LinkedHashMap()
    private var reviewSaveButton: TextView? = null
    private var outputName = ""
    private var receiptCopyId: String? = null
    private var savedEdits: List<PageStamp.PageEdits>? = null
    private val hideJourney get() = intent.getStringExtra(EXTRA_TOOL) in
        setOf(TOOL_REDACT, TOOL_MASK_AADHAAR)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityStampEditorBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.root.background = SwStyle.workspace(this)
        binding.root.applySystemBarsPadding()
        applyKitChrome()

        repo = ScanRepository(this)
        signatureStore = SignatureStore(this)
        stampStore = StampStore(this)

        val id = intent.getStringExtra(EXTRA_DOC_ID)
        val doc = id?.let { repo.getDocument(it) }
        if (doc == null) {
            note(getString(R.string.stamp_missing))
            finish()
            return
        }
        if (doc.isLocked || doc.isVaulted) {
            note(getString(R.string.stamp_locked))
            finish()
            return
        }
        document = doc
        // C1: the process-scoped save reports to whichever screen is alive when it finishes.
        StampSaveRunner.setReceiver(doc.id, this)
        editor = StampEditorState(doc.pageCount, doc.pageFiles.map { "${doc.id}/${it.name}" })
        if (savedInstanceState != null) restoreEditorState(savedInstanceState)

        buildHeader()
        binding.canvas.listener = object : StampCanvasView.Listener {
            override fun onSelect(index: Int?) {
                editor.select(index)
                if (index != null && binding.canvas.tool == StampCanvasView.Tool.SELECT) {
                    binding.hint.visibility = View.GONE
                }
                refreshSelection()
            }

            override fun onMove(index: Int, dx: Float, dy: Float) {
                if (editor.moveBy(index, dx, dy)) refresh()
            }

            override fun onResize(index: Int, box: PageStamp.Box) {
                if (editor.resizeTo(index, box)) refresh()
            }

            override fun onRotate(index: Int, degrees: Float) {
                if (editor.rotateBy(index, degrees)) refresh()
            }

            override fun onGestureStart() {
                editor.beginGesture()
            }

            override fun onGestureEnd() {
                editor.endGesture()
                refresh()
            }
            override fun onGestureCancel() {
                editor.cancelGesture()
                refresh()
            }

            override fun onPlace(mark: PageStamp.Mark, box: PageStamp.Box) {
                val placed = when (mark) {
                    is PageStamp.Mark.Signature -> mark.copy(box = box)
                    is PageStamp.Mark.Picture -> mark.copy(box = box)
                    else -> return
                }
                editor.add(placed)
                disarm()
                refresh()
            }

            override fun onFreehand(strokes: List<PageStamp.Stroke>) {
                addMark(PageStamp.Mark.Freehand(strokes))
            }

            override fun onBox(tool: StampCanvasView.Tool, box: PageStamp.Box) {
                when (tool) {
                    StampCanvasView.Tool.HIGHLIGHT -> addMark(PageStamp.Mark.Highlight(box))
                    StampCanvasView.Tool.REDACT -> addMark(PageStamp.Mark.Redact(box))
                    else -> Unit
                }
            }

            override fun onDelete(index: Int) {
                if (editor.selected == index && editor.removeSelected()) refresh()
            }
        }

        buildToolStrip()
        bindEditRow()
        bindFormatBar()
        binding.deleteMark.setOnClickListener {
            if (editor.removeSelected()) refresh()
        }
        binding.selectionHint.apply {
            setText(R.string.select_done)
            gravity = Gravity.CENTER
            minimumHeight = SwStyle.dp(context, 48f)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(SwStyle.color(context, R.color.tok_accent))
            typeface = SwType.bold(context)
            foreground = SwStyle.pressRipple(context, 12f)
            SwStyle.asButton(this)
            setOnClickListener {
                binding.canvas.cancelActiveGesture()
                editor.select(null)
                refreshSelection()
            }
        }
        binding.saveCopy.setOnClickListener { save() }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                confirmExit()
            }
        })

        showPage()
        savedInstanceState?.getBundle("j34_viewport")?.let {
            binding.canvas.restoreViewport(it)
            refreshSelection()
        }
        receiptCopyId = savedInstanceState?.getString("j34_receipt")
        outputName = savedInstanceState?.getString("j34_name").orEmpty()
        if (receiptCopyId != null) {
            savedEdits = editor.edits()
            receiptCopyId?.let { repo.getDocument(it) }?.let { showPersistentReceipt(it) }
        }
        if (savedInstanceState == null) {
            applyRequestedTool(intent.getStringExtra(EXTRA_TOOL))
        } else {
            // H5-1: the entry tool belongs to the first launch only; a recreation re-joins a
            // Save that was already going instead of offering a second copy.
            resumeRunningSave()
        }
    }

    // ------------------------------------------------------------------ recreation (H5-1)

    /**
     * H5-1: no `android:configChanges` is declared, so rotation, dark mode, a font-size change
     * and a language change all destroy this screen. The marks are too large to trust to a
     * Bundle (freehand points, imported stamps), so they are written to a small file in the
     * cache folder whose path travels in the Bundle; the file is deleted as soon as it is read.
     */
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (!::editor.isInitialized || !::document.isInitialized) return
        outState.putString(KEY_PENDING_PHOTO, pendingPhotoFile?.path)
        outState.putString(KEY_INK_KIND, inkKind.name)
        outState.putBoolean(KEY_HIDE_MODE, hideMode)
        outState.putInt(KEY_HIDE_LABEL, hideLabelRes)
        outState.putString("j34_receipt", receiptCopyId)
        outState.putString("j34_name", outputName)
        outState.putBundle("j34_viewport", binding.canvas.saveViewport())
        val dir = File(cacheDir, STATE_DIR).apply { mkdirs() }
        val file = File(dir, "state_${document.id}_${UUID.randomUUID().toString().take(8)}.bin")
        try {
            java.io.DataOutputStream(
                java.io.BufferedOutputStream(java.io.FileOutputStream(file))
            ).use { editor.writeTo(it) }
            stateFile?.delete()
            stateFile = file
            outState.putString(KEY_MARKS_FILE, file.path)
        } catch (_: Exception) {
            file.delete()
        }
    }

    /** H5-1: read back everything [onSaveInstanceState] kept, before the screen is drawn. */
    private fun restoreEditorState(saved: Bundle) {
        // The camera app writes this file while the screen is away: keep the path even before
        // the bytes exist, or a recreation during capture would drop the photo again.
        pendingPhotoFile = saved.getString(KEY_PENDING_PHOTO)?.let(::File)
        inkKind = saved.getString(KEY_INK_KIND)
            ?.let { name -> InkKind.values().firstOrNull { it.name == name } }
            ?: InkKind.SIGNATURE
        hideMode = saved.getBoolean(KEY_HIDE_MODE, false)
        hideLabelRes = saved.getInt(KEY_HIDE_LABEL, R.string.private_info_label)
        val file = saved.getString(KEY_MARKS_FILE)?.let(::File) ?: return
        try {
            java.io.DataInputStream(
                java.io.BufferedInputStream(java.io.FileInputStream(file))
            ).use { editor.readFrom(it) }
        } catch (_: Exception) {
            // Unreadable state never blocks the document: the editor opens on a clean page.
        } finally {
            file.delete()
        }
    }

    /**
     * H5-1: after a recreation during Save, wait for the same write instead of starting a second
     * one, so the library never gains a silent duplicate. The marks stay on screen meanwhile.
     */
    private fun resumeRunningSave() {
        if (StampSaveRunner.pendingFor(document.id, SaveMeta(editor.edits(), hideLabelResForSave(), outputName)) == null) return
        saving = true
        savingStartedAt = System.currentTimeMillis()
        binding.saveCopy.setText(R.string.c1_still_saving)
        refreshSelection()
        // The runner's single process-scope watcher (started by writeCopy) reports to the
        // receiver registered in onCreate, so a recreation must not start a second delivery.
    }

    /**
     * 0 means a plain edit; otherwise the label of a hide/Find save.
     *
     * G3 F3: [hideMode] only records WHICH hide flow ran and what it called the copy. Whether the
     * copy really hides anything is decided here, at Save time, from the marks that are actually
     * on the page: Undo / Delete can remove every Redact box after a Find, and a "private info
     * hidden" receipt on that copy would be a false privacy claim.
     */
    private fun hideLabelResForSave(): Int =
        if (editor.hasRedaction()) hideLabelRes else 0

    override fun onDestroy() {
        super.onDestroy()
        // Only a real close discards the state; a recreation needs it after this returns.
        if (!isFinishing) return
        stateFile?.delete()
        // C1 review P1: a bounded-timeout exit must NOT consume the in-flight promise — the write
        // is still running and an editor reopened with the same marks must be able to join it.
        // Only the destroyed screen's receipt target is removed; delivery falls back to a Toast.
        if (::document.isInitialized) StampSaveRunner.clearReceiver(document.id)
    }

    // ------------------------------------------------------------------ chrome

    /** R1: back + document name (up to 2 lines) + "Edit & sign". No undo/redo in the header. */
    private fun buildHeader() {
        val built = SwHeader.build(
            context = this,
            title = document.name,
            subtitle = getString(R.string.stamp_title),
            onBack = { confirmExit() }
        )
        // Keep the 1.3.1 ids on the restyled views (screen tests find them by id).
        built.findViewById<View>(R.id.swHeaderBack)?.id = R.id.stampBack
        built.findViewById<View>(R.id.swHeaderTitle)?.id = R.id.stampDocumentTitle
        if (compactEditor()) built.titleView.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 18f)
        binding.headerHost.addView(
            built,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        header = built
        if (compactEditor() && resources.configuration.fontScale > 1.5f) {
            // Keep the page usable when the heading, history and page controls need
            // multiple lines. All three stay in their original order above the canvas.
            val controls = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            val root = binding.root
            for (child in listOf(binding.headerHost, binding.editRow)) {
                root.removeView(child)
                controls.addView(child)
            }
            val viewport = android.widget.ScrollView(this).apply {
                isScrollbarFadingEnabled = false
                addView(controls)
            }
            root.addView(viewport, 0, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, SwStyle.dp(this, 136f)
            ))
        }
    }

    private fun compactEditor() = resources.configuration.run {
        screenHeightDp in 1..600 && screenWidthDp in 1..360
    }

    /** R1: labelled Undo / Redo on the left of the edit row. The kit pager sits on the right. */
    private fun bindEditRow() {
        for (view in listOf(binding.undo, binding.redo)) {
            if (compactEditor()) {
                // Keep both translated actions beside the pager. Hindi can wrap between
                // words; the original 48dp minimum and spoken descriptions still apply.
                view.setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, 0, 0)
                val inset = SwStyle.dp(this, 3f)
                view.setPadding(inset, 0, inset, 0)
                view.maxWidth = SwStyle.dp(this, 62f)
                view.maxLines = Int.MAX_VALUE
                view.layoutParams.height = ViewGroup.LayoutParams.WRAP_CONTENT
            }
            view.background = SwStyle.rounded(
                this,
                SwStyle.color(this, R.color.tok_surface),
                SwStyle.RADIUS_CONTROL_DP,
                stroke = SwStyle.color(this, R.color.tok_line)
            )
            view.isFocusable = true
            SwStyle.asButton(view)
            view.setOnClickListener {
                if (saving) return@setOnClickListener
                if (view.id == R.id.undo) {
                    if (editor.undo()) refresh()
                } else {
                    if (editor.redo()) refresh()
                }
            }
        }
        binding.undo.isEnabled = false
        binding.redo.isEnabled = false
        binding.undo.alpha = DISABLED_ALPHA
        binding.redo.alpha = DISABLED_ALPHA
    }

    /** The eleven tools of the ONE scrolling strip; [selected] is the armed tool. */
    private fun toolSpecs(): List<ToolSpec> {
        val placed = binding.canvas.placement != null
        val canvasTool = binding.canvas.tool
        fun item(id: Int, icon: Int, label: Int, selected: Boolean, action: () -> Unit) =
            ToolSpec(id, icon, label, selected, action)
        // The Hide journey keeps its purpose-built strip: Hide (armed), Find sensitive info, Select.
        if (hideJourney) {
            return listOf(
                item(R.id.toolRedact, hideGlyph, R.string.ed14_hide,
                    canvasTool == StampCanvasView.Tool.REDACT) {
                    arm(StampCanvasView.Tool.REDACT, R.string.stamp_hint_redact)
                },
                item(R.id.toolFind, R.drawable.ic_sym_search, R.string.j34_find, false) { openFindSheet() },
                item(R.id.toolSelect, R.drawable.ic_sym_gesture, R.string.j34_select,
                    canvasTool != StampCanvasView.Tool.REDACT) { disarm(); refresh() },
                item(R.id.toolMore, R.drawable.ic_sw_more, R.string.j34_more, false) { openMore() }
            )
        }
        return listOf(
            item(R.id.toolSignature, R.drawable.ic_library_quick_sign, R.string.ed14_sign, placed) { pickSignature() },
            item(R.id.toolText, R.drawable.ic_sym_text_fields, R.string.stamp_tool_text, false) { promptText() },
            item(R.id.toolDraw, R.drawable.ic_sym_draw, R.string.stamp_tool_draw,
                canvasTool == StampCanvasView.Tool.DRAW) {
                arm(StampCanvasView.Tool.DRAW, R.string.stamp_hint_draw)
            },
            item(R.id.toolHighlight, R.drawable.ic_sym_ink_highlighter, R.string.stamp_tool_highlight,
                canvasTool == StampCanvasView.Tool.HIGHLIGHT) {
                arm(StampCanvasView.Tool.HIGHLIGHT, R.string.stamp_hint_highlight)
            },
            item(R.id.toolStamp, R.drawable.ic_sym_approval, R.string.stamp_tool_stamp, false) { promptBadges() },
            item(R.id.toolWatermark, R.drawable.ic_sym_watermark, R.string.stamp_tool_watermark, false) {
                promptWatermark()
            },
            item(R.id.toolPageNumbers, R.drawable.ic_sym_format_list_numbered, R.string.stamp_tool_page_numbers, false) {
                addMarkToAll(PageStamp.Mark.PageNumber())
            },
            item(R.id.toolRedact, hideGlyph, R.string.ed14_hide,
                canvasTool == StampCanvasView.Tool.REDACT) {
                arm(StampCanvasView.Tool.REDACT, R.string.stamp_hint_redact)
            },
            item(R.id.toolDate, R.drawable.ic_sym_calendar, R.string.j34_date, false) { promptDate() },
            item(R.id.toolSuggest, R.drawable.ic_sym_auto_fix_high, R.string.stamp_suggest, false) { openFindSheet() },
            item(R.id.toolMore, R.drawable.ic_sw_more, R.string.astra_page_mark_options, false) { openMore() }
        )
    }

    /** Short painted names for the fixed Sign cells; the original spoken name stays on the action. */
    private fun railLabelRes(spec: ToolSpec): Int = when (spec.id) {
        R.id.toolDraw -> R.string.stamp_sign_rail_draw
        R.id.toolWatermark -> R.string.stamp_sign_rail_watermark
        R.id.toolPageNumbers -> R.string.stamp_sign_rail_page_numbers
        R.id.toolMore -> if (spec.label == R.string.astra_page_mark_options) R.string.astra_mark_options_short else spec.label
        else -> spec.label
    }

    private fun toToolItem(spec: ToolSpec, enabled: Boolean): SwToolStrip.ToolItem =
        SwToolStrip.ToolItem(
            icon = spec.icon,
            label = getString(railLabelRes(spec)),
            selected = spec.selected,
            enabled = enabled,
            onClick = spec.action
        )

    /** R1: one scrolling SwToolStrip.tools on the 16dp rail (the host owns the rail). */
    private fun buildToolStrip() {
        val specs = toolSpecs()
        val strip = SwToolStrip.tools(this, specs.map { toToolItem(it, enabled = true) })
        if (!hideJourney) strip.enableWholeToolPaging(R.string.astra_editing_tools)
        binding.stampToolRow.removeAllViews()
        binding.stampToolRow.addView(
            strip,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        toolStrip = strip
        applyToolIds(specs)
    }

    /** Every tool cell keeps the 1.3.1 id the screen tests find. */
    private fun applyToolIds(specs: List<ToolSpec>) {
        val content = toolStrip?.findViewById<LinearLayout>(R.id.swStripContent) ?: return
        specs.forEachIndexed { index, spec ->
            content.getChildAt(index)?.let { cell ->
                cell.id = spec.id
                if (railLabelRes(spec) != spec.label) cell.contentDescription = getString(spec.label)
            }
        }
    }

    /** The armed tool's plate is repainted on every state change (selection, undo, save). */
    private fun paintToolStrip() {
        val state = "${binding.canvas.placement != null}|${binding.canvas.tool}|$saving"
        if (state == toolStripState) return
        toolStripState = state
        val specs = toolSpecs()
        toolStrip?.updateTools(specs.map { toToolItem(it, enabled = !saving) })
        applyToolIds(specs)
    }

    /** R1: the Text format bar's listeners. The bar is painted by [updateFormatBar]. */
    private fun bindFormatBar() {
        val track = SwStyle.rounded(
            this,
            SwStyle.color(this, R.color.tok_surface_2),
            SwStyle.RADIUS_CONTROL_DP,
            stroke = SwStyle.color(this, R.color.tok_line)
        )
        binding.colourRow.background = track
        binding.alignRow.background = SwStyle.rounded(
            this,
            SwStyle.color(this, R.color.tok_surface_2),
            SwStyle.RADIUS_CONTROL_DP,
            stroke = SwStyle.color(this, R.color.tok_line)
        )
        val swatches = listOf(
            binding.formatBlack to 0,
            binding.formatBlue to 1,
            binding.formatRed to 2,
            binding.formatTeal to 3
        )
        swatches.forEach { (cell, index) ->
            cell.setOnClickListener { applyTextColor(index) }
        }
        mapOf(
            binding.formatAlignLeft to PageStamp.TextAlign.LEFT,
            binding.formatAlignCenter to PageStamp.TextAlign.CENTER,
            binding.formatAlignRight to PageStamp.TextAlign.RIGHT
        ).forEach { (cell, align) ->
            cell.setOnClickListener { applyTextAlign(align) }
        }
    }

    private fun applyTextColor(index: Int) {
        val selected = editor.selected ?: return
        if (editor.setTextColor(selected, TEXT_SWATCHES[index])) refresh()
    }

    private fun applyTextAlign(align: PageStamp.TextAlign) {
        val selected = editor.selected ?: return
        if (editor.setTextAlign(selected, align)) refresh()
    }

    /**
     * E4: shown only in Select mode for a selected Text mark. A mark outside the four-swatch
     * palette shows no selected swatch (and is never recoloured without a tap).
     */
    /**
     * R1: shown only while a Text mark is selected. Colour choices carry their names and the
     * three alignments carry an icon AND their word; the selected cell is accent-soft + accent
     * keyline. A mark outside the four-swatch palette shows no selected swatch.
     */
    private fun updateFormatBar(mark: PageStamp.Mark.Text?) {
        val state = mark?.let { "${it.color}|${it.align}" } ?: "none"
        if (state == formatState) return
        formatState = state
        binding.textFormatBar.visibility = if (mark == null) View.GONE else View.VISIBLE
        if (mark == null) return
        val accent = SwStyle.color(this, R.color.tok_accent)
        val quiet = SwStyle.color(this, R.color.tok_text_2)
        val soft = SwStyle.color(this, R.color.tok_accent_soft)
        val colours = listOf(
            Swatch(binding.formatBlack, binding.formatBlackLabel, binding.formatBlackRing,
                TEXT_SWATCHES[0]),
            Swatch(binding.formatBlue, binding.formatBlueLabel, binding.formatBlueRing,
                TEXT_SWATCHES[1]),
            Swatch(binding.formatRed, binding.formatRedLabel, binding.formatRedRing,
                TEXT_SWATCHES[2]),
            Swatch(binding.formatTeal, binding.formatTealLabel, binding.formatTealRing,
                TEXT_SWATCHES[3])
        )
        colours.forEach { swatch ->
            val on = mark.color == swatch.color
            swatch.cell.isSelected = on
            swatch.cell.background = if (on) SwStyle.rounded(this, soft, 9f, stroke = accent) else null
            swatch.label.setTextColor(if (on) accent else quiet)
            swatch.ring.visibility = if (on) View.VISIBLE else View.GONE
        }
        val aligns = listOf(
            Triple(binding.formatAlignLeft, binding.formatAlignLeftIcon, PageStamp.TextAlign.LEFT),
            Triple(binding.formatAlignCenter, binding.formatAlignCenterIcon,
                PageStamp.TextAlign.CENTER),
            Triple(binding.formatAlignRight, binding.formatAlignRightIcon, PageStamp.TextAlign.RIGHT)
        )
        aligns.forEach { (cell, icon, align) ->
            val on = mark.align == align
            cell.isSelected = on
            cell.background = if (on) SwStyle.rounded(this, soft, 9f, stroke = accent) else null
            icon.imageTintList = ColorStateList.valueOf(if (on) accent else quiet)
        }
    }

    private fun promptDate() {
        StampPrompts.text(this, R.string.j34_date, R.string.stamp_text_hint,
            java.text.DateFormat.getDateInstance(java.text.DateFormat.SHORT)
                .format(java.util.Date())) {
            addMark(PageStamp.Mark.Text(it, PageStamp.Box(.08f, .7f, .35f, .75f), size = .035f))
        }
    }

    private fun action(label: Int, run: () -> Unit): TextView =
        SwStyle.quietAction(this, SwStyle.text(this, SwType.BODY_SP,
            SwStyle.color(this, R.color.text_hologram_hi))).apply {
            setText(label)
            gravity = Gravity.CENTER
            // Hindi labels can measure under 48 dp at a normal font; the floor is per target.
            minWidth = dp(SwStyle.TOUCH_MIN_DP)
            minHeight = dp(SwStyle.TOUCH_MIN_DP)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(SwStyle.SPACE_2_DP) }
            setOnClickListener { if (!saving) run() }
        }

    private fun openMore() {
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        lateinit var sheet: SwSheet
        fun entry(label: Int, icon: Int, run: () -> Unit) {
            content.addView(sheetRow(icon, label) { sheet.dismiss(); run() })
        }
        fun header(label: Int) {
            content.addView(SwStyle.text(this, SwType.SMALL_SP,
                SwStyle.color(this, R.color.text_hologram_mid)).apply {
                setText(label)
                setPadding(dp(12f), dp(12f), dp(12f), dp(4f))
            })
        }
        header(R.string.j34_more_edit)
        if (editor.marks().isNotEmpty()) {
            entry(R.string.j34_marks, R.drawable.ic_sym_notes_lines) { marksSheet() }
        }
        entry(R.string.v2v_apply_signature_short, R.drawable.ic_sym_signature) {
            promptApplySignature()
        }
        if (binding.canvas.placement != null) entry(R.string.j34_place_signature, R.drawable.ic_sym_signature) {
            binding.canvas.placement?.let { editor.add(it) }
            disarm(); refresh(); positionSheet()
        }
        entry(R.string.j34_position, R.drawable.ic_sym_aspect_ratio) {
            if (editor.selected != null) positionSheet() else note(getString(R.string.stamp_no_selection))
        }
        if (!hideJourney) entry(
            if (binding.canvas.snapEnabled) R.string.j34_snap_on else R.string.j34_snap_off,
            R.drawable.ic_sym_tune
        ) {
            binding.canvas.snapEnabled = !binding.canvas.snapEnabled
        }
        entry(R.string.j34_add_box, hideGlyph) {
            editor.add(PageStamp.Mark.Redact(PageStamp.Box(.1f, .1f, .5f, .15f)))
            disarm(); refresh(); positionSheet()
        }
        if (editor.selected != null) entry(R.string.stamp_delete, R.drawable.ic_sym_delete) {
            if (editor.removeSelected()) refresh()
        }
        header(R.string.j34_more_page)
        entry(R.string.j34_zoom_in, R.drawable.ic_sym_add) { binding.canvas.setZoom(binding.canvas.zoom * 1.5f) }
        entry(R.string.j34_zoom_out, R.drawable.ic_sym_remove) { binding.canvas.setZoom(binding.canvas.zoom / 1.5f) }
        entry(R.string.j34_page_jump, R.drawable.ic_sym_view_day) { jumpSheet() }
        header(R.string.j34_help)
        entry(R.string.j34_help, R.drawable.ic_sym_info) {
            SwSheet.builder(this).setTitle(R.string.j34_help)
                .setMessage(R.string.j34_help_body).setPrimary(R.string.sheet_got_it).build().show()
        }
        // The sheet itself must never grow past the window: rows scroll inside a bounded viewport
        // so the last entry is reachable at 320 dp and at font 2.0.
        sheet = SwSheet.builder(this).setTitle(R.string.j34_more)
            .setContent(boundedViewport(content)).build()
        sheet.show()
    }

    /** A sheet body that can never grow past the window: whole rows scroll with a 16 dp bottom inset. */
    private fun boundedViewport(content: View): View =
        androidx.core.widget.NestedScrollView(this).apply {
            tag = "bounded-body"
            isFillViewport = false
            clipToPadding = false
            setPadding(0, 0, 0, dp(16f))
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            addView(content, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }

    /** One consistent, full-width kit action row: icon, label, even spacing, 48 dp floor. */
    private fun sheetRow(iconRes: Int, label: Int, run: () -> Unit): LinearLayout =
        sheetRowText(iconRes, getString(label), run)

    private fun sheetRowText(iconRes: Int, text: CharSequence, run: () -> Unit): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            minimumHeight = dp(SwStyle.TOUCH_MIN_DP)
            setPadding(dp(12f), 0, dp(12f), 0)
            background = SwStyle.rounded(this@StampEditorActivity,
                android.graphics.Color.TRANSPARENT, radiusDp = 12f)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(SwStyle.SPACE_2_DP) }
            setOnClickListener { if (!saving) run() }
        }
        row.addView(ImageView(this).apply {
            setImageResource(iconRes)
            imageTintList = android.content.res.ColorStateList.valueOf(
                SwStyle.color(this@StampEditorActivity, R.color.text_hologram_hi)
            )
            layoutParams = LinearLayout.LayoutParams(dp(24f), dp(24f))
                .apply { marginEnd = dp(SwStyle.SPACE_2_DP) }
        })
        row.addView(SwStyle.text(this, SwType.BODY_SP,
            SwStyle.color(this, R.color.text_hologram_hi)).apply {
            setText(text)
            maxLines = 2
            gravity = Gravity.CENTER_VERTICAL
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        return row
    }

    private fun jumpSheet() {
        SwSheet.builder(this).setTitle(R.string.j34_page_jump)
            .setOptions((0 until editor.pageCount).map { getString(R.string.j34_page, it + 1) }) { i, _ ->
                binding.canvas.cancelActiveGesture()
                editor.currentPage = i
                showPage()
            }.build().show()
    }

    private fun marksSheet() {
        val marks = editor.marks()
        SwSheet.builder(this).setTitle(R.string.j34_marks)
            .setOptions(marks.mapIndexed { i, mark ->
                getString(if (mark is PageStamp.Mark.Redact) R.string.j34_area else R.string.j34_mark,
                    i + 1, editor.currentPage + 1)
            }) { i, _ -> editor.select(i); disarm(); refresh(); positionSheet() }.build().show()
    }

    private fun positionSheet() {
        val index = editor.selected ?: return
        val mark = editor.marks().getOrNull(index) ?: return
        val box = when (mark) {
            is PageStamp.Mark.Signature -> mark.box
            is PageStamp.Mark.Picture -> mark.box
            is PageStamp.Mark.Text -> mark.box
            is PageStamp.Mark.Redact -> mark.box
            is PageStamp.Mark.Highlight -> mark.box
            is PageStamp.Mark.Badge -> mark.box
            else -> return
        }
        val height = binding.canvas.pagePointsHeight()
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val values = listOf(box.left * 612f, box.top * height,
            (box.right - box.left) * 612f, (box.bottom - box.top) * height)
        val labels = listOf(R.string.j34_x, R.string.j34_y, R.string.j34_width, R.string.j34_height)
        val fields = values.mapIndexed { i, value ->
            content.addView(SwStyle.text(this, SwType.BODY_SP,
                SwStyle.color(this, R.color.text_hologram_mid)).apply {
                setText(labels[i])
                tag = "position-label-$i"
            })
            EditText(this).apply {
                hint = getString(labels[i])
                contentDescription = hint
                inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
                setText(String.format(Locale.US, "%.2f", value))
                minHeight = dp(SwStyle.TOUCH_MIN_DP)
                content.addView(this)
            }
        }
        val coarse = CheckBox(this).apply {
            setText(R.string.j34_nudge_five)
            minHeight = dp(SwStyle.TOUCH_MIN_DP)
        }
        content.addView(coarse)
        listOf(R.string.a11y_move_left to (-1f to 0f), R.string.a11y_move_right to (1f to 0f),
            R.string.a11y_move_up to (0f to -1f), R.string.a11y_move_down to (0f to 1f)).forEach { (label, delta) ->
            content.addView(action(label) {
                val step = if (coarse.isChecked) 5f else 1f
                editor.moveBy(index, delta.first * step / 612f, delta.second * step / height)
                refresh()
                val x = fields[0].text.toString().toFloatOrNull() ?: 0f
                val y = fields[1].text.toString().toFloatOrNull() ?: 0f
                fields[0].setText((x + delta.first * step).coerceIn(0f, 612f-values[2]).toString())
                fields[1].setText((y + delta.second * step).coerceIn(0f, height-values[3]).toString())
            })
        }
        val sheet = SwSheet.builder(this).setTitle(R.string.j34_position).setContent(content)
            .setPrimary(R.string.j34_apply).build()
        sheet.keepOpenOnPrimary()
        sheet.primaryButton.setOnClickListener {
            val v = fields.map { it.text.toString().toFloatOrNull() }
            if (v.any { it == null || !it.isFinite() || it < 0f } || v[2]!! <= 0 || v[3]!! <= 0 ||
                v[0]!! + v[2]!! > 612f || v[1]!! + v[3]!! > height) {
                fields[0].error = getString(R.string.j34_position_error)
            } else {
                editor.resizeTo(index, PageStamp.Box(v[0]!! / 612f, v[1]!! / height,
                    (v[0]!! + v[2]!!) / 612f, (v[1]!! + v[3]!!) / height), precise = true)
                refresh(); sheet.dismiss()
            }
        }
        sheet.show()
    }

    /** V2V V2: preview the multi-page placement, then apply it as one undoable step. */
    private fun promptApplySignature() {
        val saved = signatureStore.list().firstOrNull()
        if (saved == null) {
            note(getString(R.string.v2v_no_saved_signature))
            return
        }
        SwSheet.builder(this)
            .setTitle(R.string.cdf1_apply_signature)
            .setMessage(R.string.v2v_apply_signature_preview)
            .setPrimary(R.string.cdf1_apply_signature_apply) { applySignatureToAll(saved) }
            .setSecondary(R.string.stamp_keep_editing) { }
            .build()
            .show()
    }

    /**
     * FX1 critic: the receipt is emitted ONLY when a signature mark really is on every page.
     * It counts the pages from the editor state, never from the intent, so a partial batch can
     * never produce a "added to N pages" lie.
     */
    internal fun signatureReceipt(): String? {
        val pages = editor.pageCount
        val complete = (0 until pages).all { page ->
            editor.marks(page).any { it is PageStamp.Mark.Picture || it is PageStamp.Mark.Signature }
        }
        if (!complete) return null
        // COPY_DIET: "Signed N pages" is the deciding receipt; Undo is a separate action.
        return resources.getQuantityString(R.plurals.cdf1_signed_pages, pages, pages)
    }

    /** Test seam: place a saved signature on every page via the editor's undoable batch. */
    internal fun applySignatureToAllForTest(file: java.io.File) {
        applySignatureMarkToAll(PageStamp.Mark.Picture(file, signatureBox()))
    }

    internal fun applySignatureToAll(saved: SignatureStore.SavedSignature) {
        val mark = saved.pngFile?.let { PageStamp.Mark.Picture(it, signatureBox(imageAspect(it))) }
            ?: PageStamp.Mark.Signature(saved.strokes, signatureBox(saved.aspectRatio))
        applySignatureMarkToAll(mark)
    }

    private fun applySignatureMarkToAll(mark: PageStamp.Mark) {
        addMarkToAll(mark)
        // FX1: the old toast named no number and vanished before the person reached page 2,
        // so the mark looked as if it had gone missing. Keep a countable receipt ON the screen
        // and announce it politely only when the batch really covered every page.
        val receipt = signatureReceipt()
        if (receipt == null) {
            note(getString(R.string.stamp_no_marks))
            return
        }
        binding.hint.text = receipt
        binding.hint.contentDescription = receipt
        binding.hint.accessibilityLiveRegion = android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE
        binding.hint.visibility = View.VISIBLE
        noteWithUndo(receipt)
    }

    /** COPY_DIET: the receipt and Undo are two distinct controls, not one sentence. */
    private fun noteWithUndo(message: String) {
        Snackbar.make(binding.root, message, 6000)
            .setAction(R.string.cdf1_undo) { if (editor.undo()) refresh() }
            .show()
    }

    private fun promptText() {
        StampPrompts.text(
            this, R.string.stamp_text_title, R.string.stamp_text_hint, ""
        ) { text -> addMark(PageStamp.Mark.Text(text, textBox(), size = 0.05f)) }
    }

    private fun promptWatermark() {
        StampPrompts.text(
            this, R.string.stamp_watermark_title, R.string.stamp_watermark_hint,
            getString(R.string.stamp_watermark_default)
        ) { text -> addMarkToAll(PageStamp.Mark.Watermark(text)) }
    }

    private fun promptBadges() {
        StampPrompts.badges(
            this,
            stampStore,
            onPick = { kind -> addMark(PageStamp.Mark.Badge(kind, badgeBox())) },
            onStamp = { stamp -> addMark(PageStamp.Mark.Picture(stamp.pngFile, badgeBox())) },
            onImportPhoto = { startInkImport(InkKind.STAMP) }
        )
    }

    private fun applyRequestedTool(tool: String?) {
        when (tool) {
            TOOL_SIGN -> Unit // Page first. Sign opens the offline pad from the single rail.
            TOOL_TEXT -> promptText()
            TOOL_DRAW -> arm(StampCanvasView.Tool.DRAW, R.string.stamp_hint_draw)
            TOOL_HIGHLIGHT -> arm(StampCanvasView.Tool.HIGHLIGHT, R.string.stamp_hint_highlight)
            TOOL_WATERMARK -> promptWatermark()
            TOOL_PAGE_NUMBERS -> addMarkToAll(PageStamp.Mark.PageNumber())
            TOOL_STAMP -> promptBadges()
            TOOL_REDACT -> arm(StampCanvasView.Tool.REDACT, R.string.stamp_hint_redact)
            TOOL_MASK_AADHAAR -> openFindSheet()
            else -> Unit
        }
    }

    private fun arm(tool: StampCanvasView.Tool, hintRes: Int) {
        binding.canvas.cancelActiveGesture()
        binding.canvas.placement = null
        binding.canvas.tool = tool
        // Arming a tool hides the Select-mode chrome without dropping the mark that is still
        // selected: returning to Select restores its handles and controls unchanged.
        binding.hint.setText(hintRes)
        binding.hint.visibility = android.view.View.VISIBLE
        refreshSelection()
    }

    private fun disarm() {
        binding.canvas.placement = null
        binding.canvas.tool = StampCanvasView.Tool.SELECT
        binding.hint.visibility = android.view.View.GONE
    }

    private fun addMark(mark: PageStamp.Mark) {
        editor.add(cascade(mark, editor.marks().size))
        if (mark !is PageStamp.Mark.Redact) disarm()
        refresh()
    }

    /** Each new mark is offset 6% down-right from the previous one; wraps after five. */
    private fun cascade(mark: PageStamp.Mark, index: Int): PageStamp.Mark {
        if (index <= 0) return mark
        val step = 0.06f * (index % 5)
        fun shiftedBox(box: PageStamp.Box): PageStamp.Box {
            val width = (box.right - box.left).coerceAtLeast(0.02f)
            val height = (box.bottom - box.top).coerceAtLeast(0.02f)
            val left = (box.left + step).coerceIn(0f, (1f - width).coerceAtLeast(0f))
            val top = (box.top + step).coerceIn(0f, (1f - height).coerceAtLeast(0f))
            return PageStamp.Box(left, top, left + width, top + height)
        }
        return when (mark) {
            is PageStamp.Mark.Text -> mark.copy(box = shiftedBox(mark.box))
            is PageStamp.Mark.Signature -> mark.copy(box = shiftedBox(mark.box))
            is PageStamp.Mark.Picture -> mark.copy(box = shiftedBox(mark.box))
            is PageStamp.Mark.Badge -> mark.copy(box = shiftedBox(mark.box))
            // Drawn geometry already specifies the exact intended position.
            is PageStamp.Mark.Redact, is PageStamp.Mark.Highlight,
            is PageStamp.Mark.Freehand -> mark
            is PageStamp.Mark.Watermark, is PageStamp.Mark.PageNumber -> mark
        }
    }

    /** Test seams: the photo-ink save+place path without a gallery dialog. */
    internal fun placeImportedSignatureForTest(bitmap: Bitmap) {
        inkKind = InkKind.SIGNATURE
        saveInk(bitmap)
    }

    internal fun placeImportedStampForTest(bitmap: Bitmap) {
        inkKind = InkKind.STAMP
        saveInk(bitmap)
    }

    private fun addMarkToAll(mark: PageStamp.Mark) {
        editor.addToAll(mark)
        disarm()
        refresh()
    }

    private fun pickSignature() {
        StampPrompts.signature(
            this,
            signatureStore,
            onPick = { saved ->
                val file = saved.pngFile
                if (file != null) {
                    armPlacement(PageStamp.Mark.Picture(file, signatureBox(imageAspect(file))))
                } else {
                    armPlacement(
                        PageStamp.Mark.Signature(
                            strokes = saved.strokes,
                            box = signatureBox(saved.aspectRatio),
                            color = android.graphics.Color.BLACK
                        )
                    )
                }
            },
            onImportPhoto = { startInkImport(InkKind.SIGNATURE) }
        )
    }

    private fun armPlacement(mark: PageStamp.Mark) {
        disarm()
        editor.select(null)
        binding.canvas.placement = mark
        binding.hint.setText(R.string.j34_place)
        binding.hint.visibility = View.VISIBLE
        refresh()
    }

    private fun suggestRedactions() {
        val page = document.pageFiles.getOrNull(editor.currentPage)
        val geometry = page?.let { repo.ocrStore.readGeo(document.id)[it.name] }
        if (geometry == null) {
            note(getString(R.string.stamp_no_ocr))
            return
        }
        val suggestions = PageStamp.suggestRedactions(geometry)
        if (suggestions.isEmpty()) {
            note(getString(R.string.cdf1_stamp_no_suggestions))
            return
        }
        val before = editor.marks().size
        editor.addAll(suggestions.map { PageStamp.Mark.Redact(it.box) })
        editor.select(before + suggestions.size - 1)
        arm(StampCanvasView.Tool.REDACT, R.string.stamp_hint_redact)
        refresh()
    }

    /**
     * Redact → **Hide private info**: the sheet first asks WHAT to hide (all choices on), then
     * Find scans only those kinds and lists the counts; the chosen groups become adjustable
     * redaction boxes.
     */
    private fun openFindSheet() {
        if (findRunning) return
        data class Choice(val kinds: Set<SensitiveScan.Kind>, val label: Int, val id: Int)
        val choices = listOf(
            Choice(setOf(SensitiveScan.Kind.PHONE), R.string.find_choice_phone, R.id.findChoicePhone),
            Choice(setOf(SensitiveScan.Kind.EMAIL), R.string.find_choice_email, R.id.findChoiceEmail),
            Choice(
                setOf(
                    SensitiveScan.Kind.AADHAAR, SensitiveScan.Kind.VID,
                    SensitiveScan.Kind.PAN, SensitiveScan.Kind.DRIVING_LICENCE,
                    SensitiveScan.Kind.PASSPORT
                ),
                R.string.find_choice_id,
                R.id.findChoiceId
            ),
            Choice(
                setOf(SensitiveScan.Kind.CARD, SensitiveScan.Kind.IBAN, SensitiveScan.Kind.ACCOUNT),
                R.string.find_choice_cards,
                R.id.findChoiceCards
            ),
            Choice(setOf(SensitiveScan.Kind.SSN), R.string.find_choice_other, R.id.findChoiceOther)
        )
        val boxes = choices.map { choice ->
            CheckBox(this).apply {
                id = choice.id
                text = getString(choice.label)
                isChecked = true
                setTextColor(SwStyle.color(this@StampEditorActivity, R.color.text_hologram_hi))
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13f)
                minimumHeight = SwStyle.dp(this@StampEditorActivity, 48f)
                maxLines = 3
                isSingleLine = false
                buttonTintList = android.content.res.ColorStateList.valueOf(
                    SwStyle.color(this@StampEditorActivity, R.color.cyan_primary)
                )
            }
        }
        val keep4 = CheckBox(this).apply {
            id = R.id.findKeepLast4
            text = getString(R.string.find_choice_keep4)
            isChecked = false
            setTextColor(SwStyle.color(this@StampEditorActivity, R.color.text_hologram_mid))
            minimumHeight = SwStyle.dp(this@StampEditorActivity, 48f)
            buttonTintList = android.content.res.ColorStateList.valueOf(
                SwStyle.color(this@StampEditorActivity, R.color.cyan_primary)
            )
        }
        val explanation = TextView(this).apply {
            text = getString(R.string.cdf1_find_explanation)
            setTextColor(SwStyle.color(this@StampEditorActivity, R.color.text_hologram_mid))
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13f)
            setLineSpacing(0f, 1.2f)
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(explanation)
            val params = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            boxes.forEach { addView(it, params) }
            addView(keep4, params)
        }
        SwSheet.builder(this)
            .setTitle(R.string.find_title)
            .setContent(content)
            .setPrimary(R.string.find_action) {
                val selected = choices.filterIndexed { index, _ -> boxes[index].isChecked }
                    .flatMap { it.kinds }
                    .toSet()
                if (selected.isEmpty()) {
                    note(getString(R.string.find_choose_one))
                } else {
                    runFind(selected, keep4.isChecked)
                }
            }
            .setSecondary(android.R.string.cancel)
            .build()
            .show()
    }

    private fun categoryLabel(kind: SensitiveScan.Kind): Int = when (kind) {
        SensitiveScan.Kind.PHONE -> R.string.find_choice_phone
        SensitiveScan.Kind.EMAIL -> R.string.find_choice_email
        SensitiveScan.Kind.AADHAAR, SensitiveScan.Kind.VID, SensitiveScan.Kind.PAN,
        SensitiveScan.Kind.DRIVING_LICENCE, SensitiveScan.Kind.PASSPORT ->
            R.string.find_choice_id
        SensitiveScan.Kind.CARD, SensitiveScan.Kind.IBAN, SensitiveScan.Kind.ACCOUNT ->
            R.string.find_choice_cards
        SensitiveScan.Kind.SSN -> R.string.find_choice_other
    }

    /** Test seam: run Find with a deterministic scanner and no dialog in the way. */
    internal fun runFindForTest(
        kinds: Set<SensitiveScan.Kind> = setOf(SensitiveScan.Kind.PHONE),
        keepLast4: Boolean = false
    ) = runFind(kinds, keepLast4)

    private fun runFind(kinds: Set<SensitiveScan.Kind>, keepLast4: Boolean) {
        if (findRunning) return
        findRunning = true
        binding.hint.setText(R.string.find_scanning)
        binding.hint.visibility = View.VISIBLE
        lifecycleScope.launch {
            val outcome = try {
                findScanner?.invoke(document.pageFiles) ?: scanSensitive(kinds, keepLast4)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // The whole run failed: every page is unchecked, never "nothing found".
                FindOutcome(emptyList(), document.pageFiles.indices.toList())
            }
            findRunning = false
            binding.hint.visibility = View.GONE
            val hits = outcome.hits.filter { it.second.kind in kinds }
            if (hits.isEmpty()) {
                if (outcome.unreadablePages.isEmpty()) {
                    // Text was read on every page and nothing matched. The snackbar
                    // keeps the existing contract; the sheet makes the honest empty
                    // outcome persistent and visible where the person was looking.
                    note(getString(R.string.cdf1_find_none_body))
                    SwSheet.builder(this@StampEditorActivity)
                        .setTitle(R.string.cdf1_find_none_title)
                        .setMessage(R.string.cdf1_find_none_body)
                        .setPrimary(R.string.cdf1_find_review_page) {
                            arm(StampCanvasView.Tool.REDACT, R.string.stamp_hint_redact)
                        }
                        .build()
                        .show()
                } else {
                    warnUnreadable(outcome.unreadablePages)
                }
                return@launch
            }
            showFindResults(hits, outcome.unreadablePages)
        }
    }

    /**
     * At least one page's text could not be read: say so, say how many pages, and offer the
     * manual box tool. Never a "no private info" line on an unchecked page.
     */
    private fun warnUnreadable(pages: List<Int>) {
        SwSheet.builder(this)
            .setTitle(R.string.find_title)
            .setMessage(unreadableMessage(pages))
            .setPrimary(R.string.cdf1_find_draw_box) {
                arm(StampCanvasView.Tool.REDACT, R.string.stamp_hint_redact)
            }
            .setSecondary(R.string.sheet_got_it)
            .build()
            .show()
    }

    /** "this page" for one failure, the page count for several. */
    private fun unreadableMessage(pages: List<Int>): String =
        if (pages.size == 1) {
            getString(R.string.cdf1_find_unreadable_one)
        } else {
            resources.getQuantityString(R.plurals.find_unreadable_pages, pages.size, pages.size)
        }

    /**
     * OCR (element boxes) on every page, then the detectors; saved geometry is the fallback.
     * A page with no recognisable text (recognizer error, model unavailable, empty result) is
     * reported as unreadable instead of contributing an empty, falsely clean result.
     */
    private suspend fun scanSensitive(
        kinds: Set<SensitiveScan.Kind>,
        keepLast4: Boolean
    ): FindOutcome = withContext(Dispatchers.IO) {
        val out = ArrayList<Pair<Int, SensitiveScan.Hit>>()
        val unreadable = ArrayList<Int>()
        document.pageFiles.forEachIndexed { index, file ->
            val words = runCatching {
                com.scanwhirl.app.util.OcrEngine.recognizeWords(file)
            }.getOrNull()
            if (words != null && words.words.isNotEmpty()) {
                val found = SensitiveScan.find(
                    words.words.map {
                        SensitiveScan.Word(it.text, it.left, it.top, it.right, it.bottom)
                    },
                    words.page.width,
                    words.page.height,
                    kinds,
                    keepLast4,
                    // C1: "Keep last 4 digits" applies to cards too. Unchecked, every box covers
                    // the whole match, including the card's last four digits (no PCI exception
                    // in this copy). Checked, cards keep their last four as before.
                    fullMask = !keepLast4
                )
                out += found.map { index to it }
                return@forEachIndexed
            }
            val page = runCatching {
                com.scanwhirl.app.util.OcrEngine.recognizeFile(file).page
            }.getOrNull()
            if (page != null && page.lines.any { it.text.isNotBlank() }) {
                out += SensitiveScan.find(
                    page, kinds, keepLast4, fullMask = !keepLast4
                ).map { index to it }
            } else {
                unreadable += index
            }
        }
        FindOutcome(out, unreadable)
    }

    private fun showFindResults(
        hits: List<Pair<Int, SensitiveScan.Hit>>,
        unreadablePages: List<Int> = emptyList()
    ) {
        val groups = hits.groupBy { categoryLabel(it.second.kind) }
        val order = listOf(
            R.string.find_choice_phone, R.string.find_choice_email, R.string.find_choice_id,
            R.string.find_choice_cards, R.string.find_choice_other
        )
        val categories = order.filter { groups.containsKey(it) }
        val labels = categories.map { label ->
            "${getString(label)} (${groups.getValue(label).size})"
        }
        val checked = BooleanArray(categories.size) { true }
        val builder = SwSheet.builder(this)
            .setTitle(
                resources.getQuantityString(R.plurals.find_results_title, hits.size, hits.size)
            )
        // Partial failure: the counts below do not cover the pages that could not be read.
        if (unreadablePages.isNotEmpty()) builder.setMessage(unreadableMessage(unreadablePages))
        val sheet = builder
            .setOptions(labels, multiChecked = checked) { index, isChecked ->
                checked[index] = isChecked
            }
            .setPrimary(R.string.find_hide_selected) { applyFind(hits, categories, checked) }
            .setSecondary(android.R.string.cancel)
            .build()
        val candidatePages = hits.map { it.first }.distinct().sorted()
        var candidatePage = 0
        val preview = StampCanvasView(this).apply {
            tag = "find-candidate-preview"
            isEnabled = false
            originalReview = true
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(200f))
        }
        fun showCandidate() {
            val page = candidatePages[candidatePage]
            preview.pageNumber = page + 1
            preview.pageCount = document.pageCount
            preview.pageBitmap = loadPreview(document.pageFiles[page])
            preview.marks = hits.filter { it.first == page }.map { PageStamp.Mark.Redact(it.second.box) }
        }
        sheet.contentContainer.addView(preview)
        sheet.contentContainer.addView(action(R.string.j34_next_candidate_page) {
            candidatePage = (candidatePage + 1) % candidatePages.size
            showCandidate()
        })
        showCandidate()
        sheet.show()
    }

    private fun applyFind(
        hits: List<Pair<Int, SensitiveScan.Hit>>,
        categories: List<Int>,
        checked: BooleanArray
    ) {
        val chosenCategories = categories.filterIndexed { index, _ -> checked[index] }.toSet()
        val chosen = hits.filter { categoryLabel(it.second.kind) in chosenCategories }
        if (chosen.isEmpty()) {
            // C1 review P2: unchecking every category hides nothing. Do not let a *previous*
            // Find's "private info hidden" label survive onto this run's copy; the only truth is
            // whether redaction marks are actually on the page now.
            hideMode = editor.hasRedaction()
            if (!hideMode) hideLabelRes = R.string.private_info_label
            return
        }
        editor.currentPage = chosen.minOf { it.first }
        var added = 0
        editor.beginGesture()
        chosen.groupBy({ it.first }, { it.second.box }).forEach { (page, boxes) ->
            editor.addAllAt(page, boxes.map { PageStamp.Mark.Redact(it) })
            added += boxes.size
        }
        editor.endGesture()
        hideMode = true
        // C1: only claim "private info hidden" when every found item was actually hidden.
        hideLabelRes = if (checked.all { it }) R.string.private_info_label else R.string.c1_redacted_label
        arm(StampCanvasView.Tool.REDACT, R.string.stamp_hint_redact)
        refresh()
        showPage()
        binding.hint.setText(
            resources.getQuantityString(R.plurals.find_applied, added, added)
        )
        binding.hint.visibility = View.VISIBLE
    }

    // ------------------------------------------------------------------ page and chrome

    private fun showPage() {
        val page = document.pageFiles.getOrNull(editor.currentPage) ?: return
        val bitmap = loadPreview(page)
        if (bitmap == null) {
            note(getString(R.string.stamp_missing))
            return
        }
        binding.canvas.pageNumber = editor.currentPage + 1
        binding.canvas.pageCount = document.pageCount
        binding.canvas.pageBitmap = bitmap
        val geometry = repo.ocrStore.readGeo(document.id)[page.name]
        binding.canvas.snapBaselines = geometry?.lines?.map { it.bottom.toFloat() / geometry.height }
            ?: emptyList()
        refresh()
    }

    internal fun refresh() {
        reviewSaveButton?.let { button ->
            val canSave = review?.canSave(editor.revision) == true
            button.isEnabled = canSave
            button.alpha = if (canSave) 1f else DISABLED_ALPHA
        }
        binding.canvas.marks = editor.marks()
        refreshSelection()
        binding.canvas.invalidate()
    }

    private fun refreshSelection() {
        binding.canvas.selectedIndex = editor.selected
        pager?.bind(editor.currentPage + 1, editor.pageCount)
        pager?.setNavigationEnabled(editor.currentPage > 0, editor.currentPage < editor.pageCount - 1)
        binding.canvas.isEnabled = !saving
        // Keep the page steady while drawing. Reclaim the history row only on a
        // pristine single page; once a gesture commits, undo or redo keeps it open.
        binding.editRow.visibility = if (editor.pageCount > 1 || editor.canUndo || editor.canRedo ||
            !editor.isEmpty()) View.VISIBLE else View.GONE
        val canUndo = editor.canUndo && !saving
        val canRedo = editor.canRedo && !saving
        binding.undo.isEnabled = canUndo
        binding.undo.alpha = if (canUndo) 1f else DISABLED_ALPHA
        binding.redo.isEnabled = canRedo
        binding.redo.alpha = if (canRedo) 1f else DISABLED_ALPHA
        val dirty = !editor.isEmpty() && editor.edits() != savedEdits
        binding.saveCopy.isEnabled = dirty && !saving
        if (!saving) binding.saveCopy.setText(
            if (editor.hasRedaction()) R.string.j34_review else R.string.stamp_save_copy
        )
        val tool = binding.canvas.tool
        val editing = tool == StampCanvasView.Tool.SELECT && binding.canvas.placement == null
        val selected = editor.selected?.let { editor.marks().getOrNull(it) }
        val text = if (editing) selected as? PageStamp.Mark.Text else null
        val chrome = editing && selected != null
        binding.selectionArea.visibility = if (chrome) View.VISIBLE else View.GONE
        binding.deleteMark.visibility = if (chrome) View.VISIBLE else View.GONE
        binding.deleteMark.isEnabled = selected != null
        // Formatting replaces the insertion palette until the user taps Done.
        (binding.stampToolRow.parent as View).visibility = if (text != null) View.GONE else View.VISIBLE
        updateFormatBar(text)
        paintToolStrip()
    }
    private fun save() {
        if (saving) return
        if (editor.isEmpty()) {
            note(getString(R.string.stamp_no_marks))
            return
        }
        if (editor.hasRedaction()) {
            openReview()
            return
        }
        nameSheet()
    }

    private fun reviewActionSize(): LinearLayout.LayoutParams {
        val hit = dp(SwStyle.TOUCH_MIN_DP)
        return LinearLayout.LayoutParams(hit, hit)
    }

    // A meaningful symbol with the same spoken label; the visible shape and input target differ.
    private fun reviewGlyph(
        idRes: Int, labelRes: Int, iconRes: Int, directional: Boolean = false, run: () -> Unit
    ): ImageView = ImageView(this).apply {
        id = idRes
        contentDescription = getString(labelRes)
        val glyph = androidx.appcompat.content.res.AppCompatResources.getDrawable(context, iconRes)?.mutate()
        if (directional) glyph?.isAutoMirrored = true
        setImageDrawable(glyph)
        setPadding(dp(12f), dp(12f), dp(12f), dp(12f))
        scaleType = ImageView.ScaleType.FIT_CENTER
        imageTintList = ColorStateList(
            arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
            intArrayOf(SwStyle.color(context, R.color.tok_text_3), SwStyle.color(context, R.color.tok_text))
        )
        background = android.graphics.drawable.StateListDrawable().apply {
            addState(intArrayOf(-android.R.attr.state_enabled), SwStyle.rounded(
                context, SwStyle.color(context, R.color.tok_surface), 16f,
                stroke = SwStyle.color(context, R.color.tok_line)))
            addState(intArrayOf(), SwStyle.rounded(
                context, SwStyle.color(context, R.color.tok_surface_2), 16f,
                stroke = SwStyle.color(context, R.color.tok_hairline_functional)))
        }
        isFocusable = true
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        SwStyle.asButton(this)
        foreground = SwStyle.pressRipple(context, 16f)
        setOnFocusChangeListener { view, focused ->
            view.foreground = if (focused) SwStyle.focusOutline(context, 16f) else SwStyle.pressRipple(context, 16f)
        }
        setOnClickListener { if (isEnabled && !saving) run() }
    }

    internal fun openReview() {
        binding.canvas.cancelActiveGesture()
        val edits = editor.edits()
        val affected = edits.filter { it.marks.any { mark -> mark is PageStamp.Mark.Redact } }
            .map { it.pageIndex }
        if (affected.isEmpty()) return
        val gate = StampReview(editor.revision, affected.toSet())
        review = gate
        // P1: the write is bound to the bytes the person actually reviewed.
        // Unaffected pages are hashed once. An affected page is hashed from the very bytes
        // decoded for its Hidden preview (filled in update()), never from a second file read.
        val affectedSet = affected.toSet()
        reviewedPages = LinkedHashMap<String, String>().apply {
            document.pageFiles.forEachIndexed { index, page ->
                put(page.name, if (index in affectedSet) "" else Sha256.of(page))
            }
        }
        var cursor = 0
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val status = SwStyle.text(this, SwType.BODY_SP, SwStyle.color(this, R.color.text_hologram_hi))
        status.tag = "review-status"
        val preview = StampCanvasView(this).apply {
            tag = "review-page"
            // Review mode must be inspectable: the page is full width and can be pinched/panned.
            isEnabled = true
            allowParentScrollAtOneX = true
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        // S2-7: a white page on a white sheet loses its edges. The review preview sits on the
        // same backdrop/page-edge as the result proof, so the page shape survives in light mode.
        val previewHost = FrameLayout(this).apply {
            tag = "review-page-host"
            background = SwStyle.rounded(this@StampEditorActivity,
                SwStyle.color(this@StampEditorActivity, R.color.tok_preview_backdrop), 16f,
                stroke = SwStyle.color(this@StampEditorActivity, R.color.sw_cc_page_edge))
            clipToOutline = true
            setPadding(dp(8f), dp(8f), dp(8f), dp(8f))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                minOf(dp(360f), (resources.displayMetrics.heightPixels * 0.45f).toInt())
            )
            addView(preview)
        }
        val hidden = action(R.string.j34_hidden) { }
        hidden.tag = "review-hidden"
        val original = action(R.string.j34_original) { }
        original.tag = "review-original"
        // Keep the idle outline so the active mode can be filled without inventing styling.
        val idleHidden = hidden.background
        val idleOriginal = original.background
        val activeMode = SwStyle.gradient(this,
            SwStyle.color(this, R.color.glass_surface_raised),
            SwStyle.color(this, R.color.glass_surface), 16f,
            SwStyle.color(this, R.color.cyan_primary))
        val check = com.google.android.material.checkbox.MaterialCheckBox(this).apply {
            setText(R.string.j34_checked)
            tag = "review-checked"
            minHeight = dp(SwStyle.TOUCH_MIN_DP)
            setTextColor(SwStyle.color(this@StampEditorActivity, R.color.text_hologram_hi))
            typeface = SwType.regular(this@StampEditorActivity)
            // S2-10: checked is the accent box with its tick read from the surface (ink on
            // accent: 4.9:1 light / 9:1 dark); unchecked and disabled keep a >=3:1 outline.
            buttonTintList = android.content.res.ColorStateList(
                arrayOf(
                    intArrayOf(-android.R.attr.state_enabled),
                    intArrayOf(android.R.attr.state_checked),
                    intArrayOf()
                ),
                intArrayOf(
                    SwStyle.color(this@StampEditorActivity, R.color.tok_chevron),
                    SwStyle.color(this@StampEditorActivity, R.color.tok_accent),
                    SwStyle.color(this@StampEditorActivity, R.color.tok_chevron)
                )
            )
        }
        // A real two-state switch: equal joined cells, not two unrelated outlines.
        val modeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(hidden, LinearLayout.LayoutParams(0, dp(SwStyle.TOUCH_MIN_DP), 1f))
            addView(original, LinearLayout.LayoutParams(0, dp(SwStyle.TOUCH_MIN_DP), 1f)
                .apply { marginStart = dp(SwStyle.SPACE_2_DP) })
            setPadding(0, dp(4f), 0, dp(4f))
        }
        content.addView(modeRow); content.addView(status)
        content.addView(SwStyle.text(this, SwType.SMALL_SP,
            SwStyle.color(this, R.color.text_hologram_mid)).apply {
            setText(R.string.j34_review_permanence)
            tag = "review-permanence"
            setPadding(0, dp(4f), 0, dp(4f))
        })
        // Lens controls belong to the fixed 48 dp row outside the document.
        // The canvas still owns clamping and gestures; never fake a separate zoom state here.
        val zoomRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            addView(reviewGlyph(R.id.hideReviewZoomOut, R.string.j34_zoom_out, R.drawable.ic_sw_lens_minus) {
                preview.setZoom(preview.zoom / 1.5f)
            }, reviewActionSize())
            addView(reviewGlyph(R.id.hideReviewZoomIn, R.string.j34_zoom_in, R.drawable.ic_sw_lens_plus) {
                preview.setZoom(preview.zoom * 1.5f)
            }, reviewActionSize().apply { marginStart = dp(SwStyle.SPACE_2_DP) })
        }
        content.addView(zoomRow)
        content.addView(previewHost)
        val prev = reviewGlyph(R.id.hideReviewPrevious, R.string.stamp_prev_page, R.drawable.ic_sw_earlier,
            directional = true) { }
        val next = reviewGlyph(R.id.hideReviewNext, R.string.stamp_next_page, R.drawable.ic_sw_later,
            directional = true) { }
        val pagerStep = SwStyle.text(this, SwType.SMALL_SP, SwStyle.color(this, R.color.tok_text_2)).apply {
            id = R.id.hideReviewStep
            gravity = Gravity.CENTER
            setPadding(dp(SwStyle.SPACE_2_DP), 0, dp(SwStyle.SPACE_2_DP), 0)
            // The full localized mode status already announces both the document page and affected step.
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        content.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(prev, reviewActionSize())
            addView(pagerStep, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(next, reviewActionSize())
        })
        content.addView(check)
        // ST2: hand SwSheet a bare, normally intercepting viewport instead of a measured frame
        // inside the sheet's own body scroll. SwSheet re-hosts this view as its body, so the
        // title, modes, status, zoom, page, pager and acknowledgement are ONE scroll that starts
        // at the top; nothing auto-scrolls the mode/status rows out of reach. The commit button
        // stays a sibling below it, so it is pinned while the acknowledgement scrolls to it.
        val viewport = NestedScrollView(this).apply {
            tag = "review-body"
            isFillViewport = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            addView(content, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        val sheet = SwSheet.builder(this).setTitle(R.string.j34_check_title)
            .setScrollableContent(viewport)
            .setPrimary(R.string.j34_save_hidden).build()
        // The privacy gate must not collapse under a scroll gesture or an accidental swipe:
        // it closes only through its named X, and its body scrolls inside the sheet.
        sheet.lockDrag()
        sheet.keepOpenOnPrimary()
        reviewSaveButton = sheet.primaryButton
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        var visitTick: Runnable? = null
        var visibleSince = 0L
        // The dwell poll holds the canvas and this screen: stop it with the sheet instead of
        // letting a dismissed dialog keep ticking.
        sheet.setOnDismissListener {
            reviewSaveButton = null
            visitTick?.let(handler::removeCallbacks)
            visitTick = null
        }
        /**
         * A page counts only after the canvas has actually drawn its current Hidden composite
         * (a non-placeholder frame) and that preview stayed continuously visible for 450 ms.
         * The clock starts at the draw, never at this schedule call; losing visibility, changing
         * page/mode or a failed rebuild restarts it.
         */
        fun scheduleVisit(page: Int) {
            visitTick?.let(handler::removeCallbacks)
            visibleSince = 0L
            var ticks = 0
            lateinit var tick: Runnable
            tick = Runnable {
                if (!gate.hidden || affected.getOrNull(cursor) != page) return@Runnable
                ticks++
                if (preview.hiddenDrawnFrames == 0L) {
                    // The canvas is still painting its placeholder: a failed render never counts.
                    if (ticks >= 40) status.text = getString(R.string.j34_preview_failed)
                    else handler.postDelayed(tick, 50)
                    return@Runnable
                }
                val shown = android.graphics.Rect()
                val whole = preview.isShown && preview.getGlobalVisibleRect(shown) &&
                    shown.width() >= preview.width / 2 && shown.height() >= preview.height / 2
                if (!whole) {
                    visibleSince = 0L
                    if (ticks < 100) handler.postDelayed(tick, 50)
                    return@Runnable
                }
                val now = SystemClock.uptimeMillis()
                if (visibleSince == 0L) visibleSince = maxOf(now, preview.hiddenDrawnAt)
                if (now - visibleSince >= 450L) {
                    gate.visit(page)
                    check.isEnabled = gate.hidden && gate.allVisited()
                    val canSave = gate.canSave(editor.revision)
                    sheet.primaryButton.isEnabled = canSave
                } else {
                    handler.postDelayed(tick, 50)
                }
            }
            visitTick = tick
            handler.post(tick)
        }
        fun update() {
            val page = affected[cursor]
            val pageFile = document.pageFiles[page]
            val (previewBitmap, previewSha) = loadPreviewForReview(pageFile)
            preview.pageBitmap = previewBitmap
            if (previewSha.isNotEmpty()) reviewedPages[pageFile.name] = previewSha
            preview.pageNumber = page + 1
            preview.pageCount = document.pageCount
            preview.marks = edits.first { it.pageIndex == page }.marks
            preview.originalReview = !gate.hidden
            status.text = getString(if (gate.hidden) R.string.j34_review_hidden_page else R.string.j34_review_original_page,
                page + 1, cursor + 1, affected.size)
            pagerStep.text = getString(R.string.hide_review_affected_step, cursor + 1, affected.size)
            hidden.isSelected = gate.hidden
            original.isSelected = !gate.hidden
            hidden.background = if (gate.hidden) activeMode else idleHidden
            original.background = if (gate.hidden) idleOriginal else activeMode
            check.isEnabled = gate.hidden && gate.allVisited()
            check.isChecked = gate.acknowledged
            prev.isEnabled = cursor > 0
            next.isEnabled = cursor < affected.lastIndex
            val canSave = gate.canSave(editor.revision)
            sheet.primaryButton.isEnabled = canSave
            scheduleVisit(page)
        }
        // A page's dwell clock only starts when its Hidden preview is really on screen. With one
        // scroll (no auto-jump) the person may take longer than one tick burst to scroll down, so
        // a scroll restart re-arms the same 450 ms drawn-frame check for the current page.
        viewport.setOnScrollChangeListener { _, _, _, _, _ ->
            if (!sheet.isShowing || !gate.hidden) return@setOnScrollChangeListener
            val page = affected.getOrNull(cursor) ?: return@setOnScrollChangeListener
            if (!gate.isVisited(page)) scheduleVisit(page)
        }
        hidden.setOnClickListener { gate.showHidden(); update() }
        original.setOnClickListener { gate.showOriginal(); update() }
        prev.setOnClickListener { if (cursor > 0) { cursor--; update() } }
        next.setOnClickListener { if (cursor < affected.lastIndex) { cursor++; update() } }
        check.setOnCheckedChangeListener { _, value ->
            gate.acknowledged = value
            val canSave = gate.canSave(editor.revision)
            sheet.primaryButton.isEnabled = canSave
        }
        sheet.primaryButton.setOnClickListener {
            if (gate.canSave(editor.revision)) { sheet.dismiss(); nameSheet() }
        }
        update()
        sheet.show()
    }

    /** R1 naming B: the save always opens the shared file-name field, prefilled "<name> - signed". */
    private fun nameSheet() {
        val verb = getString(
            if (editor.hasRedaction()) R.string.ed14_verb_hidden else R.string.ed14_verb_signed
        )
        val suggested = outputName.ifBlank {
            OutputNames.forTool(document.name, verb, repo.listDocuments().map { it.name })
        }
        val field = SwNameField.create(
            context = this,
            initial = suggested,
            suffix = ".pdf",
            existingNames = { repo.listDocuments().map { it.name }.toSet() }
        )
        field.input.tag = "editor-copy-name"
        val sheet = SwSheet.builder(this).setTitle(R.string.j34_name_title)
            .setMessage(R.string.j34_original_unchanged)
            .setContent(field).setPrimary(R.string.stamp_save_copy).build()
        // A useful default name is ready. Do not open or inherit the IME on window
        // focus, where it can cover Save on shorter screens. Tapping the field still
        // starts editing, with the shared sheet's resize behavior unchanged.
        sheet.window?.let { window ->
            window.setSoftInputMode(
                (window.attributes.softInputMode and WindowManager.LayoutParams.SOFT_INPUT_MASK_STATE.inv()) or
                    WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
            )
        }
        sheet.keepOpenOnPrimary()
        sheet.primaryButton.setOnClickListener {
            val typed = field.getName()
            if (typed.isBlank() || typed.any { it in "/\\:*?\"<>|" }) {
                field.showMessage(getString(R.string.j34_name_error))
            } else if (editor.hasRedaction() && review?.canSave(editor.revision) != true) {
                sheet.dismiss(); openReview()
            } else {
                outputName = ExportNames.stripKnownExtension(field.finalName())
                sheet.dismiss()
                writeCopy()
            }
        }
        sheet.show()
    }

    private fun writeCopy() {
        if (saving || editor.isEmpty()) return
        if (editor.hasRedaction() && review?.canSave(editor.revision) != true) return
        val reviewed = reviewedPages.toMap()
        if (editor.hasRedaction() &&
            (reviewed.isEmpty() || reviewed.values.any { it.isBlank() })) {
            note(getString(R.string.j34_page_changed))
            return
        }
        saving = true
        savingStartedAt = System.currentTimeMillis()
        refreshSelection()
        binding.saveCopy.isEnabled = false
        binding.saveCopy.setText(R.string.stamp_saving)
        val docId = document.id
        val edits = editor.edits()
        val sourcePages = document.pageFiles.map { it.name }
        val sourceRevision = document.revision
        // G3 F3: one decision, made now, for the name, the SaveMeta and the receipt. Never let a
        // latched Find label survive the removal of its redaction marks.
        val labelRes = hideLabelResForSave()
        val meta = SaveMeta(edits, labelRes, outputName)
        val app = applicationContext
        // C1 review P1: a write for this source document AND these exact marks may already be in
        // flight (this screen was recreated, or a timed-out editor was reopened). Join it — say so
        // on the button — instead of starting a second write and silently making a second copy.
        if (StampSaveRunner.pendingFor(docId, meta) != null) {
            binding.saveCopy.setText(R.string.c1_still_saving)
        } else {
            StampSaveRunner.submit(docId, meta) {
                withContext(Dispatchers.IO) {
                    val writer = ScanRepository(app)
                    val source = writer.getDocument(docId)
                    check(source != null && source.revision == sourceRevision &&
                        source.pageFiles.map { it.name } == sourcePages &&
                        !source.isLocked && !source.isVaulted) { app.getString(R.string.j34_source_changed) }
                    writer.stampDocument(docId, edits, meta.name.takeIf { it.isNotBlank() }, reviewed)
                }
            }
        }
        // Delivery is owned by the runner's process scope, not this screen's lifecycleScope: a
        // person who leaves after the new bounded timeout still gets the receipt as a Toast.
    }

    /** Test seam for the persistent receipt without going through the async runner. */
    internal fun deliverSaveForTest(result: Result<ScanDocument>, labelRes: Int = 0) =
        deliverSave(result, labelRes)

    /**
     * V2V V2: a redaction outcome is permanent until the person dismisses it. It
     * names the new copy, says the original still holds the information, and offers
     * a NAMED, CONFIRMED Trash route. Nothing is deleted automatically.
     */
    private fun showPersistentReceipt(copy: ScanDocument) {
        receiptCopyId = copy.id
        var handled = false
        val sheet = SwSheet.builder(this)
            .setTitle(R.string.v2v_redact_receipt_title)
            .setMessage(getString(R.string.cdf1_redact_receipt_body, copy.name))
            // P2: the safe, reversible choice is primary; Trash is the secondary.
            .setPrimary(R.string.v2v_keep_original) {
                handled = true; receiptCopyId = null; openResult(copy)
            }
            // Deleting the original is not the routine next step: it lives behind More.
            .setSecondary(R.string.j34_more) {
                handled = true
                receiptCopyId = null
                openOriginalActions(copy)
            }
            .build()
        sheet.setOnDismissListener {
            // A user-dismissed receipt leads to the result; lifecycle teardown must retain it.
            if (!handled && lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) {
                receiptCopyId = null
                openResult(copy)
            }
        }
        sheet.show()
    }

    /** The destructive original-management flow, deliberately separate from the success receipt. */
    private fun openOriginalActions(copy: ScanDocument) {
        var destructive = false
        val sheet = SwSheet.builder(this)
            .setTitle(R.string.j34_more)
            .setOptions(listOf(getString(R.string.v2v_move_original_to_trash))) { _, _ ->
                destructive = true
                confirmTrashOriginal(document.id, copy)
            }
            .setSecondary(android.R.string.cancel)
            .build()
        sheet.setOnDismissListener {
            if (!destructive && lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) {
                openResult(copy)
            }
        }
        sheet.show()
    }

    private fun confirmTrashOriginal(id: String, copy: ScanDocument) {
        var handled = false
        val sheet = SwSheet.builder(this)
            .setTitle(R.string.v2v_trash_original_confirm)
            .setMessage(R.string.v2v_trash_original_body)
            .setPrimary(R.string.v2v_keep_original) {
                handled = true; receiptCopyId = null; openResult(copy)
            }
            .setSecondary(R.string.v2v_move_original_to_trash) {
                handled = true
                // Same path as every other Trash route: off the main thread, with the
                // named Undo snackbar. Never delete without this confirmation.
                lifecycleScope.launch {
                    val moved = withContext(Dispatchers.IO) {
                        TrashActions.moveAll(repo, listOf(id))
                    }
                    if (moved.keys.isEmpty()) {
                        note(getString(R.string.trash_move_failed))
                        showPersistentReceipt(copy)
                        return@launch
                    }
                    val root = findViewById<View>(android.R.id.content) ?: window.decorView
                    // The Undo bar IS the receipt. A second snackbar here replaced it at once
                    // and left the reversible move with no visible way back.
                    TrashActions.showMoved(this@StampEditorActivity, root, null, moved) { }
                    receiptCopyId = null
                    // The original is in Trash: the result must say so and must not offer Adjust
                    // back into a missing document.
                    openResult(copy, sourceKept = false)
                }
            }
            .build()
        sheet.setOnDismissListener {
            if (!handled && lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) {
                receiptCopyId = null
                openResult(copy)
            }
        }
        sheet.show()
    }

    /** Reports the finished save on whichever instance of the screen is alive, exactly once. */
    internal fun deliverSave(
        result: Result<ScanDocument>,
        labelRes: Int = 0,
        writtenEdits: List<PageStamp.PageEdits> = editor.edits()
    ) {
        StampSaveRunner.consume(document.id)
        val alive = !isFinishing && !isDestroyed
        result.onSuccess { copy ->
            saving = false
            savedEdits = writtenEdits
            if (alive) refreshSelection()
            if (alive) binding.root.performHapticFeedback(if (android.os.Build.VERSION.SDK_INT >= 30)
                android.view.HapticFeedbackConstants.CONFIRM else android.view.HapticFeedbackConstants.VIRTUAL_KEY)
            if (alive) setResult(RESULT_OK, Intent().putExtra(EXTRA_NEW_DOC_ID, copy.id))
            val redaction = labelRes == R.string.c1_redacted_label ||
                labelRes == R.string.private_info_label
            if (alive && redaction) {
                // V2V V2: the redaction outcome is permanent until dismissed, but the WRITE is
                // over. G3 F1: release the Save lock before showing it, or Back / close keeps
                // reporting "still saving" behind the receipt and the button stays disabled.
                saving = false
                binding.saveCopy.setText(R.string.stamp_save_copy)
                refreshSelection()
                showPersistentReceipt(copy)
            } else {
                val saved = if (labelRes != 0) {
                    getString(savedReceiptRes(labelRes), copy.name)
                } else getString(R.string.stamp_saved, copy.name)
                // App context after a bounded-timeout exit: still one honest receipt.
                Toast.makeText(applicationContext, saved, Toast.LENGTH_LONG).show()
            }
            if (alive && !redaction) openResult(copy)
        }.onFailure { error ->
            val failed = getString(R.string.stamp_save_failed,
                V2vFailureCopy.message(this@StampEditorActivity, error))
            if (alive) {
                saving = false
                binding.saveCopy.setText(R.string.stamp_save_copy)
                binding.saveCopy.isEnabled = true
                refresh()
                note(failed)
            } else {
                Toast.makeText(applicationContext, failed, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun confirmExit() {
        if (binding.canvas.cancelActiveGesture()) return
        // A leftover IME would consume the first Back; drop it before asking.
        (getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager)
            ?.hideSoftInputFromWindow(binding.root.windowToken, 0)
        // E1: leaving mid-save used to create the copy with no receipt (the result went to a
        // dead screen) and invite a duplicate Save on reopen. Keep the screen until the write
        // reports back; a real close with marks still asks to discard as before.
        if (saving) {
            if (System.currentTimeMillis() - savingStartedAt >= saveTimeoutMs) {
                // C1: a bounded wait. The write keeps running in the process-scoped runner and
                // its receipt is reported by deliverSave (app-context Toast), so leaving here
                // cannot lose the copy or its receipt.
                note(getString(R.string.cdf1_saving_timed_out))
                finish()
            } else {
                note(getString(R.string.stamp_saving_wait))
            }
            return
        }
        if (editor.isEmpty() || editor.edits() == savedEdits) {
            finish()
            return
        }
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        lateinit var sheet: SwSheet
        content.addView(action(R.string.stamp_discard) { sheet.dismiss(); finish() })
        sheet = SwSheet.builder(this)
            .setTitle(R.string.j34_save_changes)
            .setMessage(R.string.stamp_discard_message)
            .setContent(content)
            .setPrimary(R.string.stamp_save_copy) { save() }
            .setSecondary(R.string.stamp_keep_editing)
            .build()
        sheet.show()
    }

    private fun openResult(copy: ScanDocument, sourceKept: Boolean = true) {
        val written = savedEdits.orEmpty()
        val areas = written.sumOf { edit -> edit.marks.count { it is PageStamp.Mark.Redact } }
        val pages = written.count { edit -> edit.marks.any { it is PageStamp.Mark.Redact } }
        val facts = if (areas > 0) getString(R.string.j34_areas_pages, areas, pages)
            else getString(R.string.j34_original_unchanged)
        // Clean-branch hook: the shipped result screen, without the W5b-only ResultSpec.
        startActivity(ToolResultActivity.intent(
            this,
            toolId = if (areas > 0) TOOL_REDACT else TOOL_SIGN,
            docIds = listOf(copy.id),
            mime = "application/pdf",
            note = facts,
            sourceKept = sourceKept
        ))
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // Adjust resumes this retained editor. Do not apply the entry tool or reload the source.
        refresh()
    }

    private fun dp(value: Float): Int = SwStyle.dp(this, value)

    // ------------------------------------------------------------------ ink from a photo

    /** "From photo": gallery or camera, then the preview/trim/recolour sheet. */
    private fun startInkImport(kind: InkKind) {
        inkKind = kind
        SwSheet.builder(this)
            .setTitle(R.string.stamp_import_photo)
            .setOptions(
                listOf(
                    getString(R.string.stamp_import_choose),
                    getString(R.string.stamp_import_camera)
                )
            ) { which, _ ->
                if (which == 0) inkGallery.launch("image/*") else launchInkCamera()
            }
            .setSecondary(android.R.string.cancel)
            .build()
            .show()
    }

    private fun launchInkCamera() {
        val dir = File(cacheDir, "documents").apply { mkdirs() }
        val file = File(dir, "ink_${UUID.randomUUID().toString().take(8)}.jpg")
        pendingPhotoFile = file
        val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
        inkCamera.launch(uri)
    }

    private fun copyPhotoToCache(uri: android.net.Uri): File? = try {
        val dir = File(cacheDir, "documents").apply { mkdirs() }
        val file = File(dir, "ink_${UUID.randomUUID().toString().take(8)}.jpg")
        val bytes = contentResolver.openInputStream(uri)?.use(ImageTools::readPageBytes)
        if (bytes == null) null else {
            com.scanwhirl.app.util.Durable.writeFile(file, bytes)
            file
        }
    } catch (_: Exception) {
        null
    }

    private fun loadInk(file: File) {
        // NonCancellable owns bitmap cleanup even if rotation destroys this Activity on IO.
        lifecycleScope.launch(kotlinx.coroutines.NonCancellable) {
            val loaded = StampInkLoader.load(file)
            if (loaded == null) {
                if (!isDestroyed && !isFinishing) note(getString(R.string.stamp_ink_none))
            } else if (isDestroyed || isFinishing) {
                loaded.first.recycle(); loaded.second.bitmap.recycle()
            } else showInkPreview(loaded.first, loaded.second)
        }
    }

    /** Preview on a checkerboard, with Original / Black / Blue for a signature. */
    private fun showInkPreview(source: Bitmap, initial: InkExtract.Extracted) {
        var current: InkExtract.Extracted? = initial
        var closed = false
        var busy = false
        lateinit var sheet: SwSheet
        fun release() {
            if (!source.isRecycled) source.recycle()
            current?.bitmap?.let { if (!it.isRecycled) it.recycle() }
        }

        val preview = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(dp(10f), dp(10f), dp(10f), dp(10f))
            background = checkerboard()
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(210f)
            )
            setImageBitmap(current!!.bitmap)
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(preview)
        }
        if (inkKind == InkKind.SIGNATURE) {
            val chips = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                setPadding(0, dp(10f), 0, 0)
            }
            listOf(
                InkExtract.Recolor.ORIGINAL to R.string.stamp_ink_original,
                InkExtract.Recolor.BLACK to R.string.stamp_ink_black,
                InkExtract.Recolor.BLUE to R.string.stamp_ink_blue
            ).forEachIndexed { index, (recolor, label) ->
                val chip = SwStyle.text(
                    this@StampEditorActivity, 14f,
                    SwStyle.color(this@StampEditorActivity, R.color.cyan_primary),
                    bold = true
                ).apply {
                    text = getString(label)
                    gravity = Gravity.CENTER
                    minWidth = dp(84f)
                    minHeight = dp(SwStyle.TOUCH_MIN_DP)
                    setPadding(dp(10f), 0, dp(10f), 0)
                }
                chip.setOnClickListener {
                    if (busy || closed) return@setOnClickListener
                    busy = true
                    sheet.primaryButton.isEnabled = false
                    lifecycleScope.launch(kotlinx.coroutines.NonCancellable) {
                        val next = StampInkLoader.recolor(source, recolor)
                        busy = false
                        if (closed || isDestroyed) {
                            next?.bitmap?.recycle()
                            release()
                        } else {
                            if (next != null) {
                                val previous = current
                                current = next
                                preview.setImageBitmap(next.bitmap)
                                previous?.bitmap?.let { if (!it.isRecycled) it.recycle() }
                            } else note(getString(R.string.stamp_ink_none))
                            sheet.primaryButton.isEnabled = true
                        }
                    }
                }
                chips.addView(chip, LinearLayout.LayoutParams(0, dp(48f), 1f))
            }
            content.addView(chips)
        }

        sheet = SwSheet.builder(this)
            .setTitle(R.string.stamp_ink_title)
            .setContent(content)
            .setPrimary(R.string.stamp_ink_save) {
                val bitmap = current?.bitmap ?: return@setPrimary
                saveInk(bitmap)
            }
            .setSecondary(android.R.string.cancel)
            .build()
        sheet.setOnDismissListener {
            closed = true
            preview.setImageDrawable(null)
            if (!busy) release()
        }
        sheet.show()
    }

    private fun saveInk(bitmap: Bitmap) {
        try {
            if (inkKind == InkKind.SIGNATURE) {
                val name = getString(R.string.stamp_signature_name, signatureStore.list().size + 1)
                val saved = signatureStore.saveBitmap(name, bitmap)
                val file = requireNotNull(saved.pngFile)
                armPlacement(PageStamp.Mark.Picture(file, signatureBox(imageAspect(file))))
            } else {
                val name = getString(R.string.stamp_stamp_name, stampStore.list().size + 1)
                val saved = stampStore.save(name, bitmap)
                addMark(PageStamp.Mark.Picture(saved.pngFile, badgeBox()))
            }
            bitmap.recycle()
        } catch (e: Exception) {
            note(V2vFailureCopy.message(this, e))
        }
    }

    private fun checkerboard(): Drawable {
        val cell = 12
        val tile = Bitmap.createBitmap(cell * 2, cell * 2, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(tile)
        canvas.drawColor(0xFFEDEDED.toInt())
        val paint = Paint().apply { color = 0xFFC9C9C9.toInt() }
        canvas.drawRect(0f, 0f, cell.toFloat(), cell.toFloat(), paint)
        canvas.drawRect(cell.toFloat(), cell.toFloat(), cell * 2f, cell * 2f, paint)
        return BitmapDrawable(resources, tile).apply {
            tileModeX = Shader.TileMode.REPEAT
            tileModeY = Shader.TileMode.REPEAT
        }
    }

    // ------------------------------------------------------------------ kit chrome

    /** R1: the pinned 56dp primary, the labelled red Delete and the kit page pager. */
    private fun applyKitChrome() {
        binding.saveCopy.background = SwStyle.commitBackground(this)
        binding.saveCopy.setTextColor(
            androidx.core.content.ContextCompat.getColorStateList(this, R.color.sel_kit_primary_text)
        )
        binding.saveCopy.typeface = SwType.bold(this)
        binding.saveCopy.gravity = Gravity.CENTER
        // Painted TextViews are actions: TalkBack hears a Button with its enabled state.
        binding.saveCopy.isFocusable = true
        binding.saveCopy.accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(
                host: View,
                info: android.view.accessibility.AccessibilityNodeInfo
            ) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = Button::class.java.name
            }
        }
        val danger = SwStyle.color(this, R.color.tok_danger)
        binding.deleteMark.background = SwStyle.rounded(
            this,
            SwStyle.color(this, R.color.tok_danger_soft),
            SwStyle.RADIUS_CONTROL_DP,
            stroke = SwStyle.color(this, R.color.tok_danger_soft)
        )
        binding.deleteMark.setTextColor(danger)
        binding.deleteMark.typeface = SwType.semibold(this)
        SwStyle.asButton(binding.deleteMark)
        // R1: the pager shares the edit row with Undo/Redo; single pages keep it hidden.
        val kitPager = SwPagePager(this).apply {
            useInlineTrack()
            id = R.id.swPagePager
            hideOnSinglePage = true
            previousButton.id = R.id.prevPage
            nextButton.id = R.id.nextPage
            counterView.id = R.id.pageIndicator
            onPrevious = {
                if (::editor.isInitialized && editor.currentPage > 0) {
                    binding.canvas.cancelActiveGesture()
                    editor.currentPage -= 1
                    showPage()
                }
            }
            onNext = {
                if (::editor.isInitialized && editor.currentPage < editor.pageCount - 1) {
                    binding.canvas.cancelActiveGesture()
                    editor.currentPage += 1
                    showPage()
                }
            }
        }
        binding.pageNav.addView(kitPager, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT
        ).apply { gravity = Gravity.CENTER })
        pager = kitPager
        // The armed hint is inset helper text, never a full-bleed outlined field.
        binding.hint.background = null
    }

    private fun note(message: String) {
        Snackbar.make(binding.root, message, Snackbar.LENGTH_LONG).show()
    }

    // ------------------------------------------------------------------ defaults and preview

    private fun textBox() = PageStamp.Box(0.08f, 0.06f, 0.92f, 0.16f)

    private fun signatureBox(aspect: Float = 3f): PageStamp.Box {
        val h = minOf(.35f, .4f * 612f / binding.canvas.pagePointsHeight() / aspect)
        val w = h * binding.canvas.pagePointsHeight() / 612f * aspect
        return PageStamp.Box(.22f, .58f, .22f + w, .58f + h)
    }

    private fun imageAspect(file: File): Float {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        return if (bounds.outWidth > 0 && bounds.outHeight > 0)
            bounds.outWidth.toFloat() / bounds.outHeight else 3f
    }

    private fun badgeBox() = PageStamp.Box(0.52f, 0.62f, 0.92f, 0.75f)

    /** Display copy only: sampled to ≤ 1400 px, freed by [StampCanvasView] when replaced. */
    private fun loadPreview(page: File): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(page.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        var w = bounds.outWidth
        var h = bounds.outHeight
        while (w > 1400 || h > 1400) {
            sample *= 2
            w /= 2
            h /= 2
        }
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return BitmapFactory.decodeFile(page.path, options)
    }

    /**
     * J34: read a page once. The same bytes are hashed and decoded into the Hidden preview, so
     * the save binding names exactly what the person was shown (no hash-then-reopen window).
     */
    private fun loadPreviewForReview(page: File): Pair<Bitmap?, String> {
        val bytes = try {
            page.readBytes()
        } catch (_: java.io.IOException) {
            return null to ""
        }
        val sha = Sha256.of(bytes)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null to sha
        var sample = 1
        var w = bounds.outWidth
        var h = bounds.outHeight
        while (w > 1400 || h > 1400) {
            sample *= 2
            w /= 2
            h /= 2
        }
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) to sha
    }
}

/**
 * What one in-flight save is writing, so an editor that reopens with the same marks joins that
 * write instead of starting a second one (C1 review P1). [labelRes] is 0 for a plain edit,
 * otherwise the hide label the copy was named with.
 */
internal data class SaveMeta(
    val edits: List<PageStamp.PageEdits> = emptyList(),
    val labelRes: Int = 0,
    val name: String = ""
)

/** The same honest receipt on the live screen and in the app-context fallback. */
private fun savedReceiptRes(labelRes: Int): Int =
    R.string.cdf1_redact_receipt_body

/**
 * H5-1 / C1: one Save, shared by every instance of the Stamp editor.
 *
 * The screen has no `android:configChanges`, so a rotation, dark-mode switch, font-size change or
 * language change destroys it mid-save. A write tied to the dying screen would be cancelled —
 * leaving either a half-written staging file or, after the person presses Save again, a silent
 * duplicate in the library. This runner keeps the single write on a scope that outlives the
 * screen, remembers the marks it is writing, and sends the receipt to whichever live screen is
 * showing those marks (or to an app-context Toast if the person already left).
 */
internal object StampSaveRunner {

    private val scope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + Dispatchers.Main.immediate
    )

    private var docId: String? = null
    private var pending: kotlinx.coroutines.CompletableDeferred<Result<ScanDocument>>? = null
    private var inFlight = SaveMeta()
    private var receiverId: String? = null
    /** Weak: a receiver that was destroyed after a bounded-timeout exit is never held alive. */
    private var receiver: java.lang.ref.WeakReference<StampEditorActivity>? = null
    private var appContext: Context? = null

    /** The live screen that should receive this save's receipt, if any. */
    fun setReceiver(id: String, activity: StampEditorActivity) {
        receiverId = id
        receiver = java.lang.ref.WeakReference(activity)
        appContext = activity.applicationContext
    }

    /** A real close must not leave a destroyed screen as the receipt target. */
    fun clearReceiver(id: String) {
        if (receiverId == id) {
            receiverId = null
            receiver = null
        }
    }

    /**
     * The save already running for [id], if any. Passing [meta] joins only a write of the same
     * source document and marks; a fresh Save with different marks starts its own write.
     */
    fun pendingFor(
        id: String,
        meta: SaveMeta? = null
    ): kotlinx.coroutines.CompletableDeferred<Result<ScanDocument>>? {
        if (docId != id) return null
        if (meta != null && inFlight != meta) return null
        return pending
    }

    /** Starts [block] once on the process scope; returns the promise every screen can await. */
    fun submit(
        id: String,
        meta: SaveMeta = SaveMeta(),
        block: suspend () -> ScanDocument
    ): kotlinx.coroutines.CompletableDeferred<Result<ScanDocument>> {
        val promise = kotlinx.coroutines.CompletableDeferred<Result<ScanDocument>>()
        docId = id
        pending = promise
        inFlight = meta
        scope.launch {
            // Capture both now: an onDestroy after a bounded-timeout exit clears the runner's
            // fields, but this save must still know where and how to report its receipt.
            val ctx = appContext
            val labelRes = meta.labelRes
            val result = runCatching { block() }
            promise.complete(result)
            val live = receiver?.get()?.takeIf {
                docId == id && receiverId == id && !it.isFinishing && !it.isDestroyed
            }
            if (live != null) {
                live.deliverSave(result, labelRes, meta.edits)
            } else if (ctx != null) {
                fallbackReceipt(result, ctx, id, labelRes)
            }
        }
        return promise
    }

    private fun fallbackReceipt(result: Result<ScanDocument>, ctx: Context, id: String, labelRes: Int) {
        result.onSuccess { copy ->
            val res = if (labelRes != 0) savedReceiptRes(labelRes) else R.string.stamp_saved
            Toast.makeText(ctx, ctx.getString(res, copy.name), Toast.LENGTH_LONG).show()
        }.onFailure { error ->
            Toast.makeText(ctx, ctx.getString(R.string.stamp_save_failed, V2vFailureCopy.message(ctx, error)), Toast.LENGTH_LONG).show()
        }
        consume(id)
    }

    /** Drops the finished save so a later Save starts fresh. */
    fun consume(id: String) {
        if (docId == id) {
            docId = null
            pending = null
            inFlight = SaveMeta()
            receiverId = null
            receiver = null
            appContext = null
        }
    }
}
