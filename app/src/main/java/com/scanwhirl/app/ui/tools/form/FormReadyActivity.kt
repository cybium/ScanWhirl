package com.scanwhirl.app.ui.tools.form

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.scanwhirl.app.R
import com.scanwhirl.app.ui.BaseActivity
import com.scanwhirl.app.ui.CropView
import com.scanwhirl.app.ui.applySystemBarsPadding
import com.scanwhirl.app.tools.ExactResize
import com.scanwhirl.app.ui.kit.SwSheet
import com.scanwhirl.app.ui.kit.SwStyle
import com.scanwhirl.app.ui.tools.ToolResultActivity
import com.scanwhirl.app.util.Durable
import com.scanwhirl.app.util.ExactKbEncoder
import com.scanwhirl.app.util.FormCrop
import com.scanwhirl.app.util.FormPresets
import com.scanwhirl.app.util.FormUnit
import com.scanwhirl.app.util.ImageTools
import com.scanwhirl.app.util.SignatureCleanup
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import kotlin.math.min

/**
 * FORM1: prepare a photo, signature, thumb impression or declaration for an Indian exam/government
 * form, fully offline.
 *
 * A preset is an EDITABLE EXAMPLE, never a promise of portal acceptance: the screen leads with
 * "Check your form's exact rules" and the measured result says the true byte count, pixel size,
 * DPI and whether the file landed inside the requested KB band. The person picks a photo through
 * SAF (no new permission), confirms the aspect on the existing [CropView], then this screen makes
 * a fresh JPEG in its own cache. The picked original is never written to.
 *
 * The lead wires the Tools entry later; this activity only exposes [intent] and [TOOL_ID].
 */
class FormReadyActivity : BaseActivity() {

    private lateinit var cropView: CropView
    private lateinit var widthField: EditText
    private lateinit var heightField: EditText
    private lateinit var minField: EditText
    private lateinit var maxField: EditText
    private lateinit var bandErrorView: TextView
    private lateinit var bandInfoView: TextView
    private lateinit var cleanupBox: CheckBox
    private lateinit var savePresetButton: TextView
    private lateinit var usePresetButton: TextView
    private lateinit var cleanupPreview: View
    private lateinit var previewOriginal: ImageView
    private lateinit var previewCleaned: ImageView
    private lateinit var readout: TextView
    private lateinit var example: TextView
    private lateinit var pickButton: TextView
    private lateinit var applyButton: TextView
    private lateinit var errorView: TextView
    private lateinit var progress: View
    private lateinit var noticeView: TextView
    private lateinit var aboutToggle: TextView
    private lateinit var aboutDetails: View
    private lateinit var presetStatusView: TextView
    private lateinit var applyBar: LinearLayout
    private lateinit var scrollView: ScrollView
    private lateinit var rangeErrorView: TextView
    private lateinit var dimLabelsRow: LinearLayout
    private lateinit var dimsRow: LinearLayout
    private lateinit var unitLabel: TextView
    private lateinit var unitsRow: LinearLayout
    private lateinit var minWidthField: EditText
    private lateinit var maxWidthField: EditText
    private lateinit var minHeightField: EditText
    private lateinit var maxHeightField: EditText

    // J1: Exact is the opening mode (the researched example size). Range is one tap away and
    // keeps the whole portrait; crop is ALWAYS an explicit opt-in, never a silent side effect.
    private var rangeMode = false
    private var cropExplicit = false
    /** True while the crop handles are on screen; false once "Apply crop" confirms the frame. */
    private var cropEditorOpen = false
    private var cropVisible = false
    private var cropRectBeforeExplicit: RectF? = null
    private var minW = 350
    private var maxW = 600
    private var minH = 450
    private var maxH = 800
    private lateinit var fitPreview: FitPreviewView
    private lateinit var modeRangeChip: TextView
    private lateinit var modeExactChip: TextView
    private lateinit var cropButton: TextView
    private lateinit var cropApplyButton: TextView
    private lateinit var cropCancelButton: TextView
    private lateinit var framingNote: TextView
    private lateinit var rangeFields: LinearLayout
    private lateinit var pixelLimitsLabel: TextView

    /** Rebuilds the single preset chip strip after a selection change. */
    private var formTitle: TextView? = null
    private var presetStripPaint: (() -> Unit)? = null
    private val dpiChips = mutableMapOf<Int, TextView>()
    private val unitChips = mutableMapOf<FormUnit, TextView>()

    // Form Studio v2 visual controls
    private lateinit var specsDrawer: LinearLayout
    private lateinit var specsToggleButton: TextView
    private lateinit var studioSummaryLine: TextView
    private lateinit var studioEmptyPrompt: LinearLayout
    private lateinit var studioEmptyText: TextView
    private lateinit var studioActionRow: LinearLayout
    private lateinit var studioCleanChip: TextView
    private lateinit var checkFormatRow: TextView
    private lateinit var checkDimsRow: TextView
    private lateinit var checkSizeRow: TextView
    private var studioTabViews = mutableMapOf<String, TextView>()

    /** Lane F1: one durable id for this operation; the output name is derived from it. */
    private var opId: String = UUID.randomUUID().toString()

    private var encodeJob: Job? = null
    private var previewJob: Job? = null
    private var previewGeneration = 0
    private var previewOriginalBitmap: Bitmap? = null
    private var previewCleanedBitmap: Bitmap? = null

    /** True while a worker still reads the preview bitmap; onDestroy must not recycle it then. */
    @Volatile
    private var bitmapInUse = false
    @Volatile
    private var destroyed = false

    private var spec: FormPresets.Spec = FormPresets.PHOTO
    private var unit: FormUnit = FormUnit.PX
    private var widthValue = 200f
    private var heightValue = 230f
    private var minKb = 20
    private var maxKb = 50
    private var dpi = FormPresets.DPI_200
    private var cleanup = false

    private var bitmap: Bitmap? = null
    private var imagePath: String? = null
    /** UX_RULES_SCANNER §7: the human name the person picked, used to name the saved file. */
    private var sourceName: String = "photo"
    private var busy = false
    private var settingFields = false

    private var lastOutput: File? = null
    /** P2 pre-review: the exact source-pixel rectangles used by preview and export. */
    private var lastPreviewRect: RectF? = null
    private var lastExportRect: RectF? = null

    /**
     * SEC2 N3: once an output is handed to the result screen, that screen owns
     * the cache file; this activity must not delete bytes it still needs.
     */
    private var outputHandedOff = false

    /** Tests: the exact note given to the shared result screen after a run. */
    @Volatile
    internal var lastNoteForTest: String? = null

    /** Tests: the Adjust hand-off, carrying the EXACT inputs back to this screen. */
    @Volatile
    internal var lastAdjustIntentForTest: Intent? = null

    /** Tests: true once the IO block (encode/write) has returned or thrown, even after destroy. */
    @Volatile
    internal var ioFinishedForTest = false

    /** Tests: "whole" / "bars" / "crop" - what the live preview is actually showing. */
    internal var lastFramingForTest: String = "whole"

    /** Lane F2: the accessible status announced whenever a source starts preparing. */
    internal var lastAnnouncedForTest: String? = null

    /** Lane F1: how many times a worker had to recycle a bitmap after onDestroy had run. */
    internal var deferredBitmapRecyclesForTest: Int = 0

    private fun announcePreparing() {
        val message = getString(R.string.form1_preparing)
        lastAnnouncedForTest = message
        progress.contentDescription = message
        progress.announceForAccessibility(message)
    }

    private val pick = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri == null) {
            showPickPrompt()
        } else {
            // Lane F1: never read gallery bytes on the main thread, and never read an unbounded
            // stream. The resolver call and the bounded read both happen on the worker.
            val name = displayNameOf(uri) ?: "photo"
            showPreparing()
            lifecycleScope.launch {
                val bytes = withContext(Dispatchers.IO) {
                    runCatching {
                        contentResolver.openInputStream(uri)?.use { FormPresets.readBounded(it) }
                    }.getOrNull()
                }
                progress.isVisible = false
                if (bytes == null) showPickFailure() else acceptPickedBytes(bytes, name)
            }
        }
    }

    /** SAF display name without a storage permission; a missing column falls back to "photo". */
    private fun displayNameOf(uri: Uri): String? = runCatching {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (i >= 0 && c.moveToFirst()) c.getString(i) else null
        }
    }.getOrNull()?.takeIf { it.isNotBlank() }

    private fun showPreparing() {
        progress.isVisible = true
        announcePreparing()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The preset can be used as-is. Keep the keyboard closed until the user
        // edits a field so it does not cover Choose photo on short displays.
        window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN)
        setContentView(buildRoot())
        if (savedInstanceState == null) {
            // J1 Adjust: a shared-result hand-off resumes this exact workspace, even if the
            // process died, instead of resetting to a preset.
            when {
                intent.hasExtra(KEY_ADJUST) -> restoreState(adjustBundle(intent))
                intent.getStringExtra(EXTRA_PRESET) == PRESET_PASSPORT -> {
                    // Lead decision 29 Nov: Passport is merged into Form photo. The Passport tile
                    // routes here with this extra; its 35 x 45 mm rule becomes 413 x 531 px at
                    // 300 DPI, and every preset stays switchable.
                    selectPreset(FormPresets.PASSPORT)
                }
                applyIncomingFormExtras() -> Unit
                else -> selectPreset(FormPresets.PHOTO)
            }
        } else {
            // restoreState applies the aspect BEFORE the async image load. Setting it afterwards
            // races the decode: when the image arrived first, CropView's aspect setter re-fitted
            // the restored rectangle and silently moved the user's crop after a rotation.
            restoreState(savedInstanceState)
        }
    }

    // ---- screen -----------------------------------------------------------

    private fun buildRoot(): View {
        val root = FrameLayout(this).apply {
            setBackgroundColor(SwStyle.color(this@FormReadyActivity, R.color.void_abyss))
            applySystemBarsPadding()
        }
        // The scroll viewport and the pinned bar share one column, so the bar takes its measured
        // height out of the viewport instead of floating over the last rows. The old sibling
        // overlay half-cut the DPI/Save/Load rows and hid the whole post-pick preview.
        val host = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scrollView = ScrollView(this)
        val mainColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(
                SwStyle.dp(this@FormReadyActivity, 18f), SwStyle.dp(this@FormReadyActivity, 10f),
                SwStyle.dp(this@FormReadyActivity, 18f), SwStyle.dp(this@FormReadyActivity, 24f)
            )
        }
        scrollView.addView(mainColumn, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        host.addView(scrollView, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))

        host.addView(
            com.scanwhirl.app.ui.kit.SwHeader.build(
                this,
                title = getString(R.string.cyb_form_title),
                subtitle = null,
                onBack = { finish() }
            ).apply {
                findViewById<TextView>(R.id.swHeaderTitle)?.let { title ->
                    title.id = R.id.formReadyTitle
                    title.typeface = com.scanwhirl.app.ui.kit.SwType.editorial(this@FormReadyActivity, bold = true)
                    formTitle = title
                    title.ellipsize = null
                }
            },
            0,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        // Action pills row cleanly below the header so 320dp + 200% font never squeezes the title.
        val studioToolsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
        }
        studioToolsRow.addView(
            SwStyle.text(
                this@FormReadyActivity, 13f,
                SwStyle.color(this@FormReadyActivity, R.color.tok_accent), bold = true
            ).apply {
                id = R.id.cyb_form_paste_btn
                text = getString(R.string.cyb_form_paste_rules)
                gravity = Gravity.CENTER
                minimumHeight = SwStyle.dp(this@FormReadyActivity, 48f)
                setPadding(SwStyle.dp(this@FormReadyActivity, 14f), 0, SwStyle.dp(this@FormReadyActivity, 14f), 0)
                background = SwStyle.rounded(
                    this@FormReadyActivity, SwStyle.color(this@FormReadyActivity, R.color.tok_accent_soft),
                    radiusDp = 999f, stroke = SwStyle.color(this@FormReadyActivity, R.color.tok_accent_line), strokeDp = 1f
                )
                isClickable = true
                isFocusable = true
                SwStyle.asButton(this)
                setOnClickListener { showPasteRulesSheet() }
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = SwStyle.dp(this@FormReadyActivity, 8f)
            }
        )
        specsToggleButton = SwStyle.text(
            this@FormReadyActivity, 13f,
            SwStyle.color(this@FormReadyActivity, R.color.tok_text), bold = true
        ).apply {
            id = R.id.cyb_form_specs_btn
            text = getString(R.string.cyb_form_edit_specs)
            gravity = Gravity.CENTER
            minimumHeight = SwStyle.dp(this@FormReadyActivity, 48f)
            setPadding(SwStyle.dp(this@FormReadyActivity, 14f), 0, SwStyle.dp(this@FormReadyActivity, 14f), 0)
            background = SwStyle.rounded(
                this@FormReadyActivity, SwStyle.color(this@FormReadyActivity, R.color.tok_surface_2),
                radiusDp = 999f, stroke = SwStyle.color(this@FormReadyActivity, R.color.tok_line), strokeDp = 1f
            )
            isClickable = true
            isFocusable = true
            SwStyle.asButton(this)
            setOnClickListener { toggleSpecsDrawer() }
        }
        studioToolsRow.addView(
            specsToggleButton,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )
        mainColumn.addView(
            studioToolsRow,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = SwStyle.dp(this@FormReadyActivity, 10f)
            }
        )

        // 1. Visual segmented tabs: Photo · Signature · Thumbprint
        val tabBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = SwStyle.rounded(
                this@FormReadyActivity, SwStyle.color(this@FormReadyActivity, R.color.tok_surface_2),
                radiusDp = 14f, stroke = SwStyle.color(this@FormReadyActivity, R.color.tok_line), strokeDp = 1f
            )
            val p = SwStyle.dp(this@FormReadyActivity, 4f)
            setPadding(p, p, p, p)
        }
        val primaryTabs = listOf(
            Triple(R.id.cyb_form_tab_photo, FormPresets.PHOTO, R.string.cyb_form_tab_photo),
            Triple(R.id.cyb_form_tab_sign, FormPresets.SIGNATURE, R.string.cyb_form_tab_sign),
            Triple(R.id.cyb_form_tab_thumb, FormPresets.THUMB, R.string.cyb_form_tab_thumb)
        )
        for ((tabId, preset, labelRes) in primaryTabs) {
            val tabView = SwStyle.text(this, 13.5f, SwStyle.color(this, R.color.tok_text), bold = true).apply {
                id = tabId
                text = getString(labelRes)
                gravity = Gravity.CENTER
                minimumHeight = SwStyle.dp(this@FormReadyActivity, 42f)
                maxLines = 1
                isClickable = true
                isFocusable = true
                SwStyle.asButton(this)
                setOnClickListener { selectPreset(preset) }
            }
            studioTabViews[preset.id] = tabView
            tabBar.addView(tabView, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        mainColumn.addView(tabBar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = SwStyle.dp(this@FormReadyActivity, 10f) })

        // 2. Clean 1-line preset summary pill
        val summaryCard = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = SwStyle.rounded(
                this@FormReadyActivity, SwStyle.color(this@FormReadyActivity, R.color.tok_surface),
                radiusDp = 12f, stroke = SwStyle.color(this@FormReadyActivity, R.color.tok_line), strokeDp = 1f
            )
            val padH = SwStyle.dp(this@FormReadyActivity, 12f)
            val padV = SwStyle.dp(this@FormReadyActivity, 8f)
            setPadding(padH, padV, padH, padV)
            isClickable = true
            isFocusable = true
            setOnClickListener { toggleSpecsDrawer() }
        }
        studioSummaryLine = SwStyle.text(this, 13f, SwStyle.color(this, R.color.tok_text), bold = true).apply {
            id = R.id.cyb_form_summary_line
            maxLines = 2
        }
        summaryCard.addView(studioSummaryLine, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        summaryCard.addView(
            SwStyle.text(this, 12.5f, SwStyle.color(this, R.color.tok_accent), bold = true).apply {
                text = getString(R.string.cyb_form_summary_change)
                setPadding(SwStyle.dp(this@FormReadyActivity, 8f), 0, 0, 0)
            }
        )
        mainColumn.addView(summaryCard, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = SwStyle.dp(this@FormReadyActivity, 10f) })

        // 3. Dominant Live Framing & Crop Preview Stage (above the fold!)
        val stageCard = LinearLayout(this).apply {
            id = R.id.cyb_form_stage_card
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = SwStyle.rounded(
                this@FormReadyActivity, SwStyle.color(this@FormReadyActivity, R.color.tok_surface),
                radiusDp = 16f, stroke = SwStyle.color(this@FormReadyActivity, R.color.tok_line), strokeDp = 1f
            )
            val pad = SwStyle.dp(this@FormReadyActivity, 12f)
            setPadding(pad, pad, pad, pad)
        }
        studioEmptyPrompt = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            minimumHeight = SwStyle.dp(this@FormReadyActivity, 190f)
            background = SwStyle.rounded(
                this@FormReadyActivity, SwStyle.color(this@FormReadyActivity, R.color.tok_surface_2),
                radiusDp = 12f, stroke = SwStyle.color(this@FormReadyActivity, R.color.tok_accent_line), strokeDp = 1.5f
            )
            val p = SwStyle.dp(this@FormReadyActivity, 20f)
            setPadding(p, p, p, p)
            isClickable = true
            isFocusable = true
            setOnClickListener { pick.launch("image/*") }
            addView(
                ImageView(this@FormReadyActivity).apply {
                    setImageResource(R.drawable.ic_sym_photo_camera)
                    imageTintList = ColorStateList.valueOf(SwStyle.color(this@FormReadyActivity, R.color.tok_accent))
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                },
                LinearLayout.LayoutParams(SwStyle.dp(this@FormReadyActivity, 36f), SwStyle.dp(this@FormReadyActivity, 36f)).apply {
                    bottomMargin = SwStyle.dp(this@FormReadyActivity, 10f)
                }
            )
            studioEmptyText = SwStyle.text(this@FormReadyActivity, 14.5f, SwStyle.color(this@FormReadyActivity, R.color.tok_text), bold = true).apply {
                text = getString(R.string.cyb_form_stage_empty_photo)
                gravity = Gravity.CENTER
            }
            addView(studioEmptyText)
        }
        stageCard.addView(studioEmptyPrompt, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        fitPreview = FitPreviewView(this).apply {
            id = R.id.formReadyFitPreview
            isVisible = false
            background = SwStyle.rounded(
                this@FormReadyActivity, SwStyle.color(this@FormReadyActivity, R.color.rv_surface_2),
                radiusDp = 12f
            )
            clipToOutline = true
        }
        stageCard.addView(fitPreview, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, SwStyle.dp(this@FormReadyActivity, 220f)
        ))

        cropView = CropView(this).apply {
            id = R.id.formReadyCrop
            isVisible = false
            background = SwStyle.rounded(
                this@FormReadyActivity, SwStyle.color(this@FormReadyActivity, R.color.rv_surface_2),
                radiusDp = 12f
            )
        }
        stageCard.addView(cropView, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, SwStyle.dp(this@FormReadyActivity, 220f)
        ))

        studioActionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            isVisible = false
            setPadding(0, SwStyle.dp(this@FormReadyActivity, 10f), 0, 0)
        }
        fun stageChip(labelRes: Int, onClick: () -> Unit): TextView = SwStyle.text(
            this, 13f, SwStyle.color(this, R.color.tok_accent), bold = true
        ).apply {
            text = getString(labelRes)
            gravity = Gravity.CENTER
            minimumHeight = SwStyle.dp(this@FormReadyActivity, 40f)
            setPadding(SwStyle.dp(this@FormReadyActivity, 12f), 0, SwStyle.dp(this@FormReadyActivity, 12f), 0)
            background = SwStyle.rounded(
                this@FormReadyActivity, SwStyle.color(this@FormReadyActivity, R.color.tok_accent_soft),
                radiusDp = 999f, stroke = SwStyle.color(this@FormReadyActivity, R.color.tok_accent_line), strokeDp = 1f
            )
            isClickable = true
            isFocusable = true
            SwStyle.asButton(this)
            setOnClickListener { onClick() }
        }
        studioActionRow.addView(stageChip(R.string.cyb_form_stage_change_cta) { pick.launch("image/*") },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = SwStyle.dp(this@FormReadyActivity, 8f)
            })
        studioActionRow.addView(stageChip(R.string.cyb_form_stage_crop_cta) { setCropExplicit(true) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = SwStyle.dp(this@FormReadyActivity, 8f)
            })
        studioCleanChip = stageChip(R.string.cyb_form_stage_clean_cta) {
            cleanup = !cleanup
            settingFields = true
            cleanupBox.isChecked = cleanup
            settingFields = false
            refresh()
        }.apply { isVisible = false }
        studioActionRow.addView(studioCleanChip)
        stageCard.addView(studioActionRow)
        mainColumn.addView(stageCard, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = SwStyle.dp(this@FormReadyActivity, 10f) })

        // 4. Real Measured Compliance Checklist Card
        val checklistCard = LinearLayout(this).apply {
            id = R.id.cyb_form_checklist
            orientation = LinearLayout.VERTICAL
            background = SwStyle.rounded(
                this@FormReadyActivity, SwStyle.color(this@FormReadyActivity, R.color.tok_surface),
                radiusDp = 14f, stroke = SwStyle.color(this@FormReadyActivity, R.color.tok_line), strokeDp = 1f
            )
            val pad = SwStyle.dp(this@FormReadyActivity, 12f)
            setPadding(pad, pad, pad, pad)
        }
        checklistCard.addView(
            SwStyle.text(this, 11.5f, SwStyle.color(this, R.color.tok_text_2), bold = true).apply {
                text = getString(R.string.cyb_form_check_heading)
                letterSpacing = 0.06f
            }
        )
        checkFormatRow = SwStyle.text(this, 13.5f, SwStyle.color(this, R.color.tok_ok), bold = true).apply {
            setPadding(0, SwStyle.dp(this@FormReadyActivity, 6f), 0, 0)
        }
        checkDimsRow = SwStyle.text(this, 13.5f, SwStyle.color(this, R.color.tok_ok), bold = true).apply {
            setPadding(0, SwStyle.dp(this@FormReadyActivity, 4f), 0, 0)
        }
        checkSizeRow = SwStyle.text(this, 13.5f, SwStyle.color(this, R.color.tok_ok), bold = true).apply {
            setPadding(0, SwStyle.dp(this@FormReadyActivity, 4f), 0, 0)
        }
        checklistCard.addView(checkFormatRow)
        checklistCard.addView(checkDimsRow)
        checklistCard.addView(checkSizeRow)
        mainColumn.addView(checklistCard, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = SwStyle.dp(this@FormReadyActivity, 10f) })

        // Collapsible drawer housing every raw spec control (closed by default, zero parameter wall!)
        specsDrawer = LinearLayout(this).apply {
            id = R.id.cyb_form_specs_drawer
            orientation = LinearLayout.VERTICAL
            isVisible = false
            background = SwStyle.rounded(
                this@FormReadyActivity, SwStyle.color(this@FormReadyActivity, R.color.tok_surface),
                radiusDp = 14f, stroke = SwStyle.color(this@FormReadyActivity, R.color.tok_line), strokeDp = 1f
            )
            val pad = SwStyle.dp(this@FormReadyActivity, 14f)
            setPadding(pad, pad, pad, pad)
        }
        mainColumn.addView(specsDrawer, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        // Temporarily target specsDrawer so all raw 1.4.0 spec fields keep their exact ids and wiring
        val column = specsDrawer

        noticeView = SwStyle.text(this, 14f, SwStyle.color(this, R.color.f2_text_secondary)).apply {
            id = R.id.formReadyNotice
            text = getString(R.string.form1_notice)
            maxLines = Int.MAX_VALUE
            setLineSpacing(0f, 1.25f)
            setPadding(0, SwStyle.dp(this@FormReadyActivity, 4f), 0, SwStyle.dp(this@FormReadyActivity, 4f))
        }
        column.addView(noticeView)

        aboutToggle = SwStyle.text(this, 14f, SwStyle.color(this, R.color.f2_action_accent), bold = true).apply {
            id = R.id.formReadyAboutToggle
            text = getString(R.string.form1_about_requirements)
            maxLines = Int.MAX_VALUE
            minimumHeight = SwStyle.dp(this@FormReadyActivity, 48f)
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            setOnClickListener { toggleAbout() }
        }
        column.addView(aboutToggle)
        wireAboutA11y()
        aboutDetails = SwStyle.text(this, 14f, SwStyle.color(this, R.color.f2_text_secondary)).apply {
            id = R.id.formReadyAboutDetails
            text = getString(R.string.form1_notice_details) + "\n" + getString(R.string.form1_photo_cm_note)
            maxLines = Int.MAX_VALUE
            setLineSpacing(0f, 1.25f)
            isVisible = false
            setPadding(0, SwStyle.dp(this@FormReadyActivity, 4f), 0, SwStyle.dp(this@FormReadyActivity, 10f))
        }
        column.addView(aboutDetails)

        // All six presets inside the drawer (keeps Passport/Declaration/Custom and all IDs)
        val presets = listOf(
            Triple(R.id.formReadyPresetPhoto, FormPresets.PHOTO, R.string.form1_preset_photo),
            Triple(R.id.formReadyPresetSignature, FormPresets.SIGNATURE, R.string.form1_preset_signature),
            Triple(R.id.formReadyPresetThumb, FormPresets.THUMB, R.string.form1_preset_thumb),
            Triple(R.id.formReadyPresetDeclaration, FormPresets.DECLARATION, R.string.form1_preset_declaration),
            Triple(R.id.formReadyPresetPassport, FormPresets.PASSPORT, R.string.form1_preset_passport),
            Triple(R.id.formReadyPresetCustom, FormPresets.CUSTOM, R.string.form1_preset_custom)
        )
        val presetStrip = com.scanwhirl.app.ui.kit.SwToolStrip.chips(
            this, emptyList(), SwStyle.color(this, R.color.tok_surface)
        ).apply {
            enableActionPaging(wholeActions = true)
        }
        fun paintPresetStrip() {
            presetStrip.updateChips(
                presets.map { (_, preset, labelRes) ->
                    com.scanwhirl.app.ui.kit.SwToolStrip.ChipItem(
                        icon = null,
                        label = getString(labelRes),
                        selected = preset.id == spec.id
                    ) { selectPreset(preset) }
                }
            )
            val content = presetStrip.findViewById<ViewGroup>(R.id.swStripContent)
            presets.forEachIndexed { index, (id, preset, _) ->
                val cell = content.getChildAt(index)
                cell.id = id
                cell.tag = preset.id == spec.id
                chipA11y(cell)
            }
        }
        presetStripPaint = { paintPresetStrip() }
        column.addView(presetStrip, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = SwStyle.dp(this@FormReadyActivity, 4f) })
        paintPresetStrip()

        val exampleLabel = SwStyle.text(this, 14f, SwStyle.color(this, R.color.f2_text_secondary)).apply {
            text = getString(R.string.form1_example_label)
            maxLines = Int.MAX_VALUE
            setPadding(0, SwStyle.dp(this@FormReadyActivity, 8f), 0, 0)
        }
        column.addView(exampleLabel)
        example = SwStyle.text(this, 14f, SwStyle.color(this, R.color.f2_text_primary), bold = true).apply {
            id = R.id.formReadyExample
            maxLines = Int.MAX_VALUE
        }
        column.addView(example)

        val modeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, SwStyle.dp(this@FormReadyActivity, 10f), 0, 0)
        }
        modeRangeChip = modeChip(R.id.formReadyModeRange, R.string.form1_mode_range) { changeMode(false) }
        modeExactChip = modeChip(R.id.formReadyModeExact, R.string.form1_mode_exact) { changeMode(true) }
        modeRow.addView(modeRangeChip, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = SwStyle.dp(this@FormReadyActivity, 8f)
        })
        modeRow.addView(modeExactChip, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        column.addView(modeRow)

        val dimLabels = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, SwStyle.dp(this@FormReadyActivity, 10f), 0, 0)
        }
        dimLabelsRow = dimLabels
        dimLabels.addView(fieldLabel(R.id.formReadyWidthLabel, R.string.form1_width_label),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = SwStyle.dp(this@FormReadyActivity, 6f)
            })
        dimLabels.addView(fieldLabel(R.id.formReadyHeightLabel, R.string.form1_height_label),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        column.addView(dimLabels)

        val dims = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        dimsRow = dims
        widthField = numberField(R.id.formReadyWidth, R.string.form1_width_hint)
        heightField = numberField(R.id.formReadyHeight, R.string.form1_height_hint)
        dims.addView(widthField, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = SwStyle.dp(this@FormReadyActivity, 6f)
        })
        dims.addView(heightField, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        column.addView(dims)

        // Range is a pixel window; say it once above the four fields instead of repeating "(px)"
        // in labels that then wrapped onto 2-3 lines and knocked the Min/Max fields off one baseline.
        pixelLimitsLabel = fieldLabel(R.id.formReadyPixelLimits, R.string.form1_pixel_limits).apply {
            isVisible = false
            setPadding(0, SwStyle.dp(this@FormReadyActivity, 10f), 0, 0)
        }
        column.addView(pixelLimitsLabel)
        // Four editable range bounds; shown only in Range mode. The fields are created before the
        // bottom action bar exists, so seed their text with the watcher muted.
        settingFields = true
        rangeFields = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            isVisible = false
        }
        val rangeFieldsLayout = rangeFields
        val rangeRow1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val rangeRow2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, SwStyle.dp(this@FormReadyActivity, 6f), 0, 0)
        }
        val stackRange = resources.configuration.screenWidthDp <= 320 ||
            resources.configuration.fontScale >= 1.5f
        minWidthField = rangeNumberField(R.id.formReadyMinWidth, minW) { minW = it }
        maxWidthField = rangeNumberField(R.id.formReadyMaxWidth, maxW) { maxW = it }
        minHeightField = rangeNumberField(R.id.formReadyMinHeight, minH) { minH = it }
        maxHeightField = rangeNumberField(R.id.formReadyMaxHeight, maxH) { maxH = it }
        fun rangeCell(field: EditText, label: Int): LinearLayout =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                val labelView = fieldLabel(0, label)
                // Equal label heights keep a paired Min/Max on one baseline; when the pair is
                // stacked (F4) a blank second line would detach the label from its own field.
                labelView.minLines = if (stackRange) 1 else 2
                addView(labelView)
                addView(field, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ))
            }
        val widthCells = listOf(
            rangeCell(minWidthField, R.string.form1_min_width) to R.string.form1_min_width,
            rangeCell(maxWidthField, R.string.form1_max_width) to R.string.form1_max_width
        )
        val heightCells = listOf(
            rangeCell(minHeightField, R.string.form1_min_height) to R.string.form1_min_height,
            rangeCell(maxHeightField, R.string.form1_max_height) to R.string.form1_max_height
        )
        if (stackRange) {
            // 320 dp / 2.0 font: Hindi labels need three lines at half width. One field per row,
            // so the pair is stacked (no unequal baselines, no clipped label).
            (widthCells + heightCells).forEach { (cell, _) ->
                rangeFieldsLayout.addView(cell, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ))
            }
        } else {
            widthCells.forEachIndexed { index, (cell, _) ->
                rangeRow1.addView(cell, LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
                ).apply { if (index == 0) marginEnd = SwStyle.dp(this@FormReadyActivity, 6f) })
            }
            heightCells.forEachIndexed { index, (cell, _) ->
                rangeRow2.addView(cell, LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
                ).apply { if (index == 0) marginEnd = SwStyle.dp(this@FormReadyActivity, 6f) })
            }
            rangeFieldsLayout.addView(rangeRow1)
            rangeFieldsLayout.addView(rangeRow2)
        }
        column.addView(rangeFields)
        rangeErrorView = SwStyle.text(this, 14f, SwStyle.color(this, R.color.f2_danger), bold = true).apply {
            id = R.id.formReadyRangeError
            isVisible = false
            maxLines = Int.MAX_VALUE
            setPadding(0, SwStyle.dp(this@FormReadyActivity, 4f), 0, 0)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        column.addView(rangeErrorView)
        settingFields = false

        unitLabel = fieldLabel(R.id.formReadyUnitLabel, R.string.form1_unit_label).apply {
            setPadding(0, SwStyle.dp(this@FormReadyActivity, 8f), 0, 0)
        }
        column.addView(unitLabel)
        val units = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        unitsRow = units
        for ((u, id, spoken) in listOf(
            Triple(FormUnit.PX, R.id.formReadyUnitPx, R.string.form1_unit_px_spoken),
            Triple(FormUnit.CM, R.id.formReadyUnitCm, R.string.form1_unit_cm_spoken),
            Triple(FormUnit.MM, R.id.formReadyUnitMm, R.string.form1_unit_mm_spoken),
            Triple(FormUnit.INCH, R.id.formReadyUnitInch, R.string.form1_unit_inch_spoken)
        )) {
            val chip = SwStyle.text(this, 14f, SwStyle.color(this, R.color.f2_text_primary), bold = true).apply {
                this.id = id
                text = u.name.lowercase()
                contentDescription = getString(spoken)
                gravity = Gravity.CENTER
                minimumHeight = SwStyle.dp(this@FormReadyActivity, 48f)
                isClickable = true
                isFocusable = true
                setOnClickListener { changeUnit(u) }
            }
            unitChips[u] = chip
            chipA11y(chip)
            units.addView(chip, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = SwStyle.dp(this@FormReadyActivity, 4f)
            })
        }
        column.addView(units)

        val bandLabels = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, SwStyle.dp(this@FormReadyActivity, 10f), 0, 0)
        }
        bandLabels.addView(fieldLabel(R.id.formReadyMinLabel, R.string.form1_min_label),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = SwStyle.dp(this@FormReadyActivity, 6f)
            })
        bandLabels.addView(fieldLabel(R.id.formReadyMaxLabel, R.string.form1_max_label),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        column.addView(bandLabels)

        val bands = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        minField = numberField(R.id.formReadyMinKb, R.string.form1_min_hint)
        maxField = numberField(R.id.formReadyMaxKb, R.string.form1_max_hint)
        bands.addView(minField, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = SwStyle.dp(this@FormReadyActivity, 6f)
        })
        bands.addView(maxField, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        column.addView(bands)

        bandErrorView = SwStyle.text(this, 14f, SwStyle.color(this, R.color.f2_danger), bold = true).apply {
            id = R.id.formReadyBandError
            isVisible = false
            maxLines = Int.MAX_VALUE
            setPadding(0, SwStyle.dp(this@FormReadyActivity, 4f), 0, 0)
        }
        column.addView(bandErrorView)

        // The actual byte bounds are visible; the arithmetic is available on demand.
        bandInfoView = SwStyle.text(this, 14f, SwStyle.color(this, R.color.f2_action_accent), bold = true).apply {
            id = R.id.formReadyKbInfo
            maxLines = Int.MAX_VALUE
            minimumHeight = SwStyle.dp(this@FormReadyActivity, 48f)
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            setOnClickListener {
                SwSheet.note(
                    this@FormReadyActivity,
                    getString(R.string.form1_kb_info_title),
                    getString(R.string.form1_kb_info_body)
                ).show()
            }
        }.also { column.addView(it) }

        // J1 reorder: every rule (DPI included) is editable before the one primary. The primary
        // itself lives in the single bottom dock below, so it is reachable at 2.0 font too.

        val dpiRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, SwStyle.dp(this@FormReadyActivity, 10f), 0, 0)
        }
        dpiRow.addView(SwStyle.text(this, 14f, SwStyle.color(this, R.color.f2_text_primary), bold = true).apply {
            text = "DPI"
        }, LinearLayout.LayoutParams(SwStyle.dp(this, 44f), ViewGroup.LayoutParams.WRAP_CONTENT))
        for ((d, id) in listOf(
            FormPresets.DPI_100 to R.id.formReadyDpi100,
            FormPresets.DPI_200 to R.id.formReadyDpi200,
            FormPresets.DPI_300 to R.id.formReadyDpi300
        )) {
            val chip = SwStyle.text(this, 16f, SwStyle.color(this, R.color.f2_text_primary), bold = true).apply {
                this.id = id
                text = d.toString()
                gravity = Gravity.CENTER
                minimumHeight = SwStyle.dp(this@FormReadyActivity, 48f)
                isClickable = true
                isFocusable = true
                setOnClickListener { changeDpi(d) }
            }
            dpiChips[d] = chip
            chipA11y(chip)
            dpiRow.addView(chip, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = SwStyle.dp(this@FormReadyActivity, 4f)
            })
        }
        column.addView(dpiRow)

        cleanupBox = CheckBox(this).apply {
            id = R.id.formReadyCleanup
            text = getString(R.string.form1_cleanup)
            setTextColor(SwStyle.color(this@FormReadyActivity, R.color.f2_text_primary))
            buttonTintList = ColorStateList.valueOf(SwStyle.color(this@FormReadyActivity, R.color.f2_action_accent))
            gravity = Gravity.CENTER_VERTICAL
            maxLines = Int.MAX_VALUE
            minimumHeight = SwStyle.dp(this@FormReadyActivity, 48f)
            setOnCheckedChangeListener { _, checked ->
                if (!settingFields) {
                    cleanup = checked
                    refreshCleanupPreview()
                }
            }
        }
        column.addView(cleanupBox)

        // Lane F2: a local save/use pair. No account, no cloud, no permission.
        val presetActions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, SwStyle.dp(this@FormReadyActivity, 10f), 0, 0)
        }
        savePresetButton = action(getString(R.string.form1_save_preset), R.id.formReadySavePreset, false) { savePreset() }
        usePresetButton = action(getString(R.string.form1_use_preset), R.id.formReadyUsePreset, false) { useSavedPreset() }
        presetActions.addView(savePresetButton, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = SwStyle.dp(this@FormReadyActivity, 6f)
        })
        presetActions.addView(usePresetButton, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        column.addView(presetActions)

        // Feedback stays beside the preset buttons in the neutral text colour. It used to be the
        // red error view at the very bottom, where it was both alarming and clipped off screen.
        presetStatusView = SwStyle.text(this, 14f, SwStyle.color(this, R.color.f2_text_secondary)).apply {
            id = R.id.formReadyPresetStatus
            isVisible = false
            maxLines = Int.MAX_VALUE
            setPadding(0, SwStyle.dp(this@FormReadyActivity, 4f), 0, 0)
        }
        column.addView(presetStatusView)

        // One dock owns the single primary in both states: Choose photo before a source exists,
        // Make file after. A docked primary is reachable at 2.0 font, where an in-flow primary
        // fell below the fold (atlas "rules-missing").
        pickButton = action(getString(R.string.form1_pick), R.id.formReadyPick, true) { pick.launch("image/*") }

        // Lane F2 / council §4: before/after on a dark canvas, shown before cleanup is applied.
        cleanupPreview = LinearLayout(this).apply {
            id = R.id.formReadyCleanupPreview
            orientation = LinearLayout.HORIZONTAL
            isVisible = false
            setPadding(0, SwStyle.dp(this@FormReadyActivity, 8f), 0, 0)
            contentDescription = context.getString(R.string.form1_cleanup_preview)
        }
        previewOriginal = addPreviewCell(cleanupPreview as LinearLayout, R.id.formReadyPreviewOriginal, R.string.form1_preset_original)
        previewCleaned = addPreviewCell(cleanupPreview as LinearLayout, R.id.formReadyPreviewCleaned, R.string.form1_preset_cleaned)
        column.addView(cleanupPreview)

        readout = SwStyle.text(this, 16f, SwStyle.color(this, R.color.f2_text_primary), bold = true).apply {
            id = R.id.formReadyReadout
            maxLines = Int.MAX_VALUE
            setPadding(0, SwStyle.dp(this@FormReadyActivity, 10f), 0, 0)
        }
        column.addView(readout)

        // Live previews now live inside the dominant top stageCard above specsDrawer.
        framingNote = SwStyle.text(this, 14f, SwStyle.color(this, R.color.f2_text_secondary)).apply {
            id = R.id.formReadyFramingNote
            maxLines = Int.MAX_VALUE
            setPadding(0, SwStyle.dp(this@FormReadyActivity, 8f), 0, 0)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        column.addView(framingNote)

        val framingRow = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        cropButton = action(getString(R.string.form1_crop_to_fit), R.id.formReadyCropButton, false) {
            setCropExplicit(true)
        }
        framingRow.addView(cropButton, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = SwStyle.dp(this@FormReadyActivity, 6f) })
        column.addView(framingRow)

        // Primary CTA bar is ALWAYS pinned outside ScrollView so it never clips at 320dp or 200% text.
        applyBar = LinearLayout(this).apply {
            id = R.id.formReadyApplyBar
            orientation = LinearLayout.VERTICAL
            isVisible = true
            setBackgroundColor(SwStyle.color(this@FormReadyActivity, R.color.tok_surface))
            setPadding(
                SwStyle.dp(this@FormReadyActivity, 18f), SwStyle.dp(this@FormReadyActivity, 10f),
                SwStyle.dp(this@FormReadyActivity, 18f), SwStyle.dp(this@FormReadyActivity, 12f)
            )
        }
        applyBar.addView(pickButton, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        applyButton = action(getString(R.string.form1_apply), R.id.formReadyApply, true) { apply() }
        applyBar.addView(applyButton, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        // The dock appears only after a source exists; Choose photo is in the setup column.
        // While crop handles are live, these two take the dock: Apply crop is the one filled
        // commit and Cancel crop is the quiet dismissal. Both stay above the fold at 2x/Hindi.
        cropApplyButton = action(getString(R.string.form1_apply_crop), R.id.formReadyCropApply, true) {
            applyCrop()
        }
        cropCancelButton = action(getString(R.string.form1_cancel_crop), R.id.formReadyCropCancel, false) {
            setCropExplicit(false)
        }
        val cropDock = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        cropDock.addView(cropApplyButton, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        cropDock.addView(cropCancelButton, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = SwStyle.dp(this@FormReadyActivity, 6f) })
        applyBar.addView(cropDock, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        // The bar is a sibling in the layout column, not an overlay: the ScrollView loses exactly
        // the bar's height, so no row can ever render underneath it.
        host.addView(applyBar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        root.addView(host, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        setApplyEnabled(false)

        errorView = SwStyle.text(this, 14f, SwStyle.color(this, R.color.f2_danger), bold = true).apply {
            id = R.id.formReadyError
            isVisible = false
            maxLines = Int.MAX_VALUE
            setPadding(0, SwStyle.dp(this@FormReadyActivity, 8f), 0, 0)
        }
        mainColumn.addView(errorView)

        progress = FrameLayout(this).apply {
            id = R.id.formReadyProgress
            isVisible = false
            isClickable = true
            setBackgroundColor(SwStyle.color(context, R.color.tok_scrim))
            addView(ProgressBar(this@FormReadyActivity), FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { gravity = Gravity.CENTER })
        }
        root.addView(progress, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        return root
    }

    private fun fieldLabel(id: Int, labelRes: Int): TextView =
        SwStyle.text(this, 14f, SwStyle.color(this, R.color.f2_text_primary), bold = true).apply {
            this.id = id
            text = getString(labelRes)
            maxLines = Int.MAX_VALUE
        }

    private fun addPreviewCell(parent: LinearLayout, id: Int, labelRes: Int): ImageView {
        val cell = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val image = ImageView(this).apply {
            this.id = id
            scaleType = ImageView.ScaleType.FIT_CENTER
            adjustViewBounds = true
            minimumHeight = SwStyle.dp(this@FormReadyActivity, 96f)
            background = SwStyle.rounded(
                this@FormReadyActivity, SwStyle.color(this@FormReadyActivity, R.color.rv_surface_2),
                radiusDp = 12f
            )
        }
        cell.addView(image, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, SwStyle.dp(this@FormReadyActivity, 110f)
        ))
        cell.addView(SwStyle.text(this, 12.5f, SwStyle.color(this, R.color.text_hologram_mid)).apply {
            text = getString(labelRes)
            gravity = Gravity.CENTER
            maxLines = Int.MAX_VALUE
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        parent.addView(cell, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = SwStyle.dp(this@FormReadyActivity, 4f)
        })
        return image
    }

    private fun numberField(id: Int, hintRes: Int): EditText = EditText(this).apply {
        this.id = id
        hint = getString(hintRes)
        inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        isSingleLine = true
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        setTextColor(SwStyle.color(this@FormReadyActivity, R.color.f2_text_primary))
        setHintTextColor(SwStyle.color(this@FormReadyActivity, R.color.f2_text_secondary))
        minimumHeight = SwStyle.dp(this@FormReadyActivity, 48f)
        val pad = SwStyle.dp(this@FormReadyActivity, 12f)
        setPadding(pad, SwStyle.dp(this@FormReadyActivity, 8f), pad, SwStyle.dp(this@FormReadyActivity, 8f))
        background = SwStyle.rounded(
            this@FormReadyActivity, SwStyle.color(this@FormReadyActivity, R.color.rv_surface_2),
            radiusDp = 12f, stroke = SwStyle.color(this@FormReadyActivity, R.color.sw_cyan_hair)
        )
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                if (settingFields) return
                when (this@apply.id) {
                    R.id.formReadyWidth -> {
                        widthValue = s?.toString()?.toFloatOrNull() ?: 0f
                        updateCropAspect() // crop follows the edited dimensions
                    }
                    R.id.formReadyHeight -> {
                        heightValue = s?.toString()?.toFloatOrNull() ?: 0f
                        updateCropAspect()
                    }
                    R.id.formReadyMinKb -> minKb = s?.toString()?.toIntOrNull() ?: 0
                    R.id.formReadyMaxKb -> maxKb = s?.toString()?.toIntOrNull() ?: 0
                }
                refresh()
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })
    }

    private fun modeChip(id: Int, labelRes: Int, onClick: () -> Unit): TextView =
        SwStyle.text(this, 14f, SwStyle.color(this, R.color.f2_text_primary), bold = true).apply {
            this.id = id
            text = getString(labelRes)
            gravity = Gravity.CENTER
            maxLines = Int.MAX_VALUE
            minimumHeight = SwStyle.dp(this@FormReadyActivity, 48f)
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }.also { chipA11y(it) }

    private fun rangeNumberField(id: Int, initial: Int, onValue: (Int) -> Unit): EditText =
        EditText(this).apply {
            this.id = id
            setText(initial.toString())
            inputType = InputType.TYPE_CLASS_NUMBER
            isSingleLine = true
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTextColor(SwStyle.color(this@FormReadyActivity, R.color.f2_text_primary))
            setHintTextColor(SwStyle.color(this@FormReadyActivity, R.color.f2_text_secondary))
            minimumHeight = SwStyle.dp(this@FormReadyActivity, 48f)
            val pad = SwStyle.dp(this@FormReadyActivity, 12f)
            setPadding(pad, SwStyle.dp(this@FormReadyActivity, 8f), pad, SwStyle.dp(this@FormReadyActivity, 8f))
            background = SwStyle.rounded(
                this@FormReadyActivity, SwStyle.color(this@FormReadyActivity, R.color.rv_surface_2),
                radiusDp = 12f, stroke = SwStyle.color(this@FormReadyActivity, R.color.sw_cyan_hair)
            )
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    if (settingFields) return
                    onValue(s?.toString()?.toIntOrNull() ?: 0)
                    refresh()
                }
                override fun afterTextChanged(s: Editable?) = Unit
            })
        }

    /**
     * J1: the live output shape. The source is drawn with ONE uniform scale inside the target
     * aspect; anything left over is a bar, never a stretch and never a cut. Bars are therefore a
     * visible, reversible choice, not a silent crop.
     */
    private inner class FitPreviewView(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private var targetW = 1
        private var targetH = 1
        /** The confirmed crop region, shown after "Apply crop"; null means the whole source. */
        private var sourceRect: RectF? = null

        fun setTarget(w: Int, h: Int) {
            targetW = w.coerceAtLeast(1)
            targetH = h.coerceAtLeast(1)
            invalidate()
        }

        fun setSourceRect(rect: RectF?) {
            sourceRect = rect?.let { RectF(it) }
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val source = bitmap?.takeIf { !it.isRecycled } ?: return
            val vw = width.toFloat()
            val vh = height.toFloat()
            if (vw <= 0f || vh <= 0f) return
            // F10: clip the page to the card's own 14dp rounded shape, not only its children.
            val rounded = android.graphics.Path().apply {
                addRoundRect(
                    RectF(0f, 0f, vw, vh),
                    SwStyle.dp(this@FormReadyActivity, 14f).toFloat(),
                    SwStyle.dp(this@FormReadyActivity, 14f).toFloat(),
                    android.graphics.Path.Direction.CW
                )
            }
            canvas.clipPath(rounded)
            // J1: draw the SAVED frame exactly as ExactKbEncoder builds it: a white JPEG page
            // with the photo centred inside, so a bar is white paper, not a near-black overlay.
            // White-on-#162024 (dark) and white-on-#E0F1F3 (light) are both >= 3:1 composited.
            canvas.drawColor(SwStyle.color(this@FormReadyActivity, R.color.tok_preview_backdrop))
            val aspect = targetW.toFloat() / targetH.toFloat()
            val fw: Float
            val fh: Float
            if (vw / vh > aspect) {
                fh = vh; fw = vh * aspect
            } else {
                fw = vw; fh = vw / aspect
            }
            val left = (vw - fw) / 2f
            val top = (vh - fh) / 2f
            paint.color = Color.WHITE
            canvas.drawRect(left, top, left + fw, top + fh, paint)
            val src = sourceRect?.takeUnless { it.isEmpty }
                ?: RectF(0f, 0f, source.width.toFloat(), source.height.toFloat())
            val scale = min(fw / src.width(), fh / src.height())
            val dw = src.width() * scale
            val dh = src.height() * scale
            val dx = left + (fw - dw) / 2f
            val dy = top + (fh - dh) / 2f
            val srcI = android.graphics.Rect(
                src.left.toInt().coerceIn(0, source.width - 1),
                src.top.toInt().coerceIn(0, source.height - 1),
                src.right.toInt().coerceIn(1, source.width),
                src.bottom.toInt().coerceIn(1, source.height)
            )
            val dstI = android.graphics.Rect(
                dx.toInt(), dy.toInt(), (dx + dw).toInt(), (dy + dh).toInt()
            )
            canvas.drawBitmap(source, srcI, dstI, paint)
        }
    }

    /** Exact keeps typed pixels; Range asks fitInside for a whole-photo size inside the bounds. */
    private fun outputPixels(): Pair<Int, Int>? {
        if (!rangeMode) return currentPixels()
        // S1: fitInside requires four positive, ordered bounds. Clearing or reversing any field
        // used to reach it through the TextWatcher and throw IllegalArgumentException on the main
        // thread. Invalid bounds are a named inline error, never an encoder/FitInside argument.
        if (rangeErrorText() != null) return null
        val source = bitmap?.takeIf { !it.isRecycled } ?: return currentPixels()
        val fit = FormCrop.fitInside(source.width, source.height, minW, maxW, minH, maxH)
        return if (fit.fits) fit.width to fit.height else null
    }

    /**
     * S1: one clear reason the Range window cannot be used, or null when it can. Empty, zero,
     * reversed and over-cap values each name their rule; the screen keeps Save disabled.
     */
    private fun rangeErrorText(): String? {
        val fields = listOf(minWidthField, maxWidthField, minHeightField, maxHeightField)
        val texts = fields.map { it.text.toString().trim() }
        if (texts.any { it.isEmpty() }) return getString(R.string.form1_range_blank)
        val values = texts.map { it.toIntOrNull() }
        if (values.any { it == null }) return getString(R.string.form1_range_number)
        val (minWv, maxWv, minHv, maxHv) = values.map { it!! }
        val cap = FormPresets.MAX_FORM_LONG_SIDE
        if (minWv < 1 || minHv < 1) return getString(R.string.form1_range_positive)
        if (maxWv < minWv || maxHv < minHv) return getString(R.string.form1_range_reversed)
        if (maxWv > cap || maxHv > cap) return getString(R.string.form1_range_too_big, cap)
        return null
    }

    private fun changeMode(exact: Boolean) {
        val nextRange = !exact
        if (rangeMode == nextRange) return
        rangeMode = nextRange
        cropExplicit = false // returning to either rule restores the whole photo
        cropEditorOpen = false
        updateCropAspect()
        refresh()
        // F9: switching to Range grows the rule block; bring the framing preview back on screen.
        if (hasImageForTest()) {
            scrollView.post {
                scrollView.smoothScrollTo(0, fitPreview.top - SwStyle.dp(this, 16f))
            }
        }
    }

    /** Enter the crop step, or leave it and discard the frame (cancel/keep whole). */
    private fun setCropExplicit(show: Boolean) {
        if (show) {
            if (cropEditorOpen) return
            cropRectBeforeExplicit = cropView.getCropRect().takeUnless { it.isEmpty }
                ?: cropRectBeforeExplicit
            cropExplicit = true
            cropEditorOpen = true
        } else {
            if (!cropExplicit && !cropEditorOpen) return
            cropRectBeforeExplicit?.let { cropView.setCropRect(it) }
            cropExplicit = false
            cropEditorOpen = false
        }
        updateFraming()
        refresh()
    }

    /** "Apply crop": confirm the frame; the preview then shows the cropped result as it will save. */
    private fun applyCrop() {
        if (!cropEditorOpen) return
        cropEditorOpen = false
        cropExplicit = true
        updateFraming()
        refresh()
    }

    private fun updateFraming() {
        val live = cropVisible
        fitPreview.isVisible = live && !cropEditorOpen
        cropView.isVisible = live && cropEditorOpen
        cropButton.isVisible = live && !cropEditorOpen
        updateDock()
        // After Apply crop the preview shows the saved region, not the whole source again.
        fitPreview.setSourceRect(
            if (cropExplicit && !cropEditorOpen) cropView.getCropRect().takeUnless { it.isEmpty } else null
        )
        if (!live) {
            framingNote.text = ""
            lastFramingForTest = "whole"
            return
        }
        val output = outputPixels()
        val (w, h) = output ?: currentPixels()
        fitPreview.setTarget(w, h)
        val source = bitmap
        val bars = source != null &&
            kotlin.math.abs(w.toFloat() / h - source.width.toFloat() / source.height) > 1e-3f
        framingNote.text = keepUnits(when {
            output == null ->
                if (rangeMode && rangeErrorText() != null) "" else getString(R.string.form1_doesnt_fit)
            cropEditorOpen -> getString(
                if (spec.id == FormPresets.PASSPORT.id) R.string.form1_passport_crop_hint
                else R.string.form1_crop_hint
            )
            // F8: an applied crop is not the whole photo. State the confirmed frame.
            cropExplicit -> getString(R.string.form1_crop_to_fit) + "\u00A0· " +
                getString(R.string.form1_readout, w, h)
            bars -> getString(R.string.form1_bars_note)
            else -> getString(R.string.form1_whole_kept)
        })
        val framing = getString(
            R.string.form1_fitting_summary, w, h,
            getString(if (cropExplicit) R.string.form1_crop_to_fit else R.string.form1_whole_kept)
        )
        fitPreview.contentDescription = keepUnits(framing + if (bars) " · " + getString(R.string.form1_bars_note) else "")
        lastFramingForTest = if (cropExplicit) "crop" else if (bars) "bars" else "whole"
    }

    /**
     * TalkBack announces which preset/unit/DPI chip is active. [refresh] writes the current state
     * into the chip tag; the delegate reads it so it stays correct after every edit and rotation.
     */
    private fun chipA11y(chip: View) {
        ViewCompat.setAccessibilityDelegate(chip, object : AccessibilityDelegateCompat() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfoCompat) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                val on = host.tag as? Boolean == true
                // F2: these are single-choice sets, so announce a radio, not a bare checkable.
                info.className = android.widget.RadioButton::class.java.name
                info.isCheckable = true
                info.isChecked = on
                info.stateDescription = host.context.getString(
                    if (on) R.string.form1_selected else R.string.form1_not_selected
                )
            }
        })
    }

    private fun action(text: String, id: Int, primary: Boolean, onClick: () -> Unit): TextView =
        SwStyle.asButton(SwStyle.text(this, 14f, SwStyle.color(
            this, if (primary) R.color.sw_disc_ink else R.color.f2_text_primary
        ), bold = true).apply {
            this.id = id
            this.text = text
            gravity = Gravity.CENTER
            maxLines = Int.MAX_VALUE
            minimumHeight = SwStyle.dp(
                this@FormReadyActivity,
                if (primary) com.scanwhirl.app.ui.kit.SwStyle.PRIMARY_HEIGHT_DP
                else com.scanwhirl.app.ui.kit.SwStyle.TOUCH_MIN_DP
            )
            background = SwStyle.rounded(
                this@FormReadyActivity,
                SwStyle.color(this@FormReadyActivity, if (primary) R.color.cyan_primary else R.color.glass_surface),
                radiusDp = 16f
            )
            setOnClickListener { onClick() }
        })

    private fun toggleAbout() {
        val expanded = aboutDetails.visibility != View.VISIBLE
        aboutDetails.isVisible = expanded
        aboutToggle.tag = expanded
        aboutToggle.sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
    }

    private fun wireAboutA11y() {
        aboutToggle.tag = false
        ViewCompat.setAccessibilityDelegate(aboutToggle, object : AccessibilityDelegateCompat() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfoCompat) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = android.widget.Button::class.java.name
                info.stateDescription = host.context.getString(
                    if (host.tag as? Boolean == true) R.string.form1_expanded else R.string.form1_collapsed
                )
            }
        })
    }

    /** One owner for the dock: Make file only after a source exists, and the crop pair in crop. */
    private fun setApplyEnabled(enabled: Boolean) {
        applyButton.isEnabled = enabled
        applyButton.alpha = if (enabled) 1f else 0.5f
        updateDock()
    }

    /**
     * FP1: the fixed footer has three mutually exclusive states.
     * - no source: Choose photo;
     * - source, crop closed: Make file (plus Cancel crop when a confirmed crop can be undone);
     * - crop handles live: Apply crop (the single primary) + Cancel crop, with Make file hidden.
     */
    private fun updateDock() {
        if (!this::cropApplyButton.isInitialized) return
        val hasImage = hasImageForTest()
        val editingCrop = cropVisible && cropEditorOpen
        // Keep the dock always visible outside ScrollView so the primary CTA is always reachable.
        applyBar.isVisible = true
        applyButton.isVisible = hasImage && !editingCrop
        if (hasImage && !editingCrop) {
            applyButton.text = getString(R.string.cyb_form_cta_create, minKb, maxKb)
        }
        pickButton.isVisible = !hasImage
        if (::studioEmptyPrompt.isInitialized) studioEmptyPrompt.isVisible = !hasImage
        if (::studioActionRow.isInitialized) studioActionRow.isVisible = hasImage && !editingCrop
        if (::studioCleanChip.isInitialized) {
            studioCleanChip.isVisible = isSignatureMode() && hasImage && !editingCrop
            studioCleanChip.setBackground(
                SwStyle.rounded(
                    this,
                    SwStyle.color(this, if (cleanup) R.color.tok_accent else R.color.tok_accent_soft),
                    radiusDp = 999f,
                    stroke = SwStyle.color(this, R.color.tok_accent_line), strokeDp = 1f
                )
            )
            studioCleanChip.setTextColor(
                SwStyle.color(this, if (cleanup) R.color.tok_on_accent else R.color.tok_accent)
            )
        }
        cropApplyButton.isVisible = editingCrop
        cropCancelButton.isVisible = cropVisible && cropExplicit
    }

    private fun toggleSpecsDrawer() {
        if (!::specsDrawer.isInitialized) return
        val show = !specsDrawer.isVisible
        specsDrawer.isVisible = show
        specsToggleButton.text = getString(
            if (show) R.string.cyb_form_hide_specs else R.string.cyb_form_edit_specs
        )
        if (show) {
            specsDrawer.post { scrollView.smoothScrollTo(0, specsDrawer.top) }
        }
    }

    private fun showPasteRulesSheet() {
        val input = EditText(this).apply {
            hint = getString(R.string.cyb_form_paste_hint)
            minLines = 3
            gravity = Gravity.TOP or Gravity.START
            setTextColor(SwStyle.color(this@FormReadyActivity, R.color.tok_text))
            setHintTextColor(SwStyle.color(this@FormReadyActivity, R.color.tok_text_2))
            val pad = SwStyle.dp(this@FormReadyActivity, 12f)
            setPadding(pad, pad, pad, pad)
            background = SwStyle.rounded(
                this@FormReadyActivity, SwStyle.color(this@FormReadyActivity, R.color.tok_surface_2),
                radiusDp = 12f, stroke = SwStyle.color(this@FormReadyActivity, R.color.tok_line), strokeDp = 1f
            )
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(
                SwStyle.text(this@FormReadyActivity, 13.5f, SwStyle.color(this@FormReadyActivity, R.color.tok_text_2)).apply {
                    text = getString(R.string.cyb_form_paste_body)
                    setPadding(0, 0, 0, SwStyle.dp(this@FormReadyActivity, 10f))
                }
            )
            addView(input, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ))
        }
        SwSheet.builder(this)
            .setTitle(R.string.cyb_form_paste_title)
            .setContent(box)
            .setPrimary(R.string.cyb_form_paste_apply) {
                val parsed = com.scanwhirl.app.util.FormRuleParser.parse(input.text?.toString().orEmpty())
                if (!parsed.hasAny) {
                    android.widget.Toast.makeText(
                        this, getString(R.string.cyb_form_paste_empty), android.widget.Toast.LENGTH_LONG
                    ).show()
                    return@setPrimary
                }
                if (parsed.dpi != null) dpi = parsed.dpi
                if (parsed.width != null && parsed.height != null && parsed.unit != null) {
                    rangeMode = false
                    unit = parsed.unit
                    widthValue = parsed.width
                    heightValue = parsed.height
                    spec = FormPresets.CUSTOM
                }
                if (parsed.minKb != null) minKb = parsed.minKb
                if (parsed.maxKb != null) maxKb = parsed.maxKb
                writeFields()
                updateCropAspect()
                refresh()
                android.widget.Toast.makeText(
                    this, getString(R.string.cyb_form_paste_applied, parsed.summary()), android.widget.Toast.LENGTH_LONG
                ).show()
            }
            .setSecondary(android.R.string.cancel)
            .build()
            .show()
    }

    private fun isSignatureMode(): Boolean = spec.id == "signature"

    private fun showCrop(show: Boolean) {
        cropVisible = show
        updateFraming()
    }

    private fun interpretedByteBounds(min: Int, max: Int): LongRange =
        (min * FormPresets.BYTES_PER_KB)..(max * FormPresets.DISPLAY_BYTES_PER_KB)

    private fun refreshByteBounds(bandError: String?) {
        val label = if (bandError != null) {
            getString(R.string.form1_kb_info_title)
        } else {
            val range = interpretedByteBounds(minKb, maxKb)
            val numbers = java.text.NumberFormat.getIntegerInstance(resources.configuration.locales[0])
            getString(R.string.form1_byte_limits, numbers.format(range.first), numbers.format(range.last))
        }
        bandInfoView.text = label
        bandInfoView.contentDescription = label
    }

    /** Each broken rule names itself; a decimal is not silently rounded into a zero KB limit. */
    private fun kbError(): String? {
        val minText = minField.text.toString().trim()
        val maxText = maxField.text.toString().trim()
        if (minText.isBlank() || maxText.isBlank()) return getString(R.string.form1_kb_blank)
        val min = minText.toIntOrNull()
        val max = maxText.toIntOrNull()
        val decimal = listOf(minText, maxText).any { it.any { c -> c == '.' || c == ',' } }
        if (min == null || max == null || decimal) return getString(R.string.form1_kb_decimal)
        if (min < 1) return getString(R.string.form1_kb_min_nonpositive)
        // A nonpositive maximum is the same broken rule as a maximum below the (at least 1) floor.
        val lower = maxOf(min, 1)
        if (max < lower) return getString(R.string.form1_kb_max_below_min, lower)
        // Identical displayed KB values can still be an impossible interval because the two
        // fields have different existing byte conventions. Reject it before any encoding.
        if (interpretedByteBounds(min, max).isEmpty()) return getString(R.string.form1_byte_limits_no_overlap)
        return null
    }

    // ---- state and live readout -------------------------------------------

    /**
     * PM-3: ExactResize.formPhotoIntent sends width/height and an optional max KB. Refuse anything
     * that cannot be a real form photo instead of silently clipping it, and initialise Custom so
     * the person sees exactly what was handed over. Returns false when nothing usable was sent.
     */
    private fun applyIncomingFormExtras(): Boolean {
        val w = intent.getIntExtra(ExactResize.EXTRA_WIDTH, 0)
        val h = intent.getIntExtra(ExactResize.EXTRA_HEIGHT, 0)
        if (w <= 0 || h <= 0 || !FormPresets.fitsFormLimit(w, h)) return false
        val max = if (intent.hasExtra(ExactResize.EXTRA_MAX_KB)) {
            intent.getIntExtra(ExactResize.EXTRA_MAX_KB, 0)
        } else {
            0
        }
        if (max != 0 && max !in 1..10_000) return false
        spec = FormPresets.CUSTOM
        unit = FormUnit.PX
        dpi = FormPresets.DPI_200
        widthValue = w.toFloat()
        heightValue = h.toFloat()
        minKb = 1
        maxKb = if (max > 0) max else FormPresets.CUSTOM.maxKb
        // A handed-over size arrives in Exact mode; Range starts from a window around it so the
        // two modes never disagree about the same form.
        minW = (w / 2).coerceAtLeast(1)
        maxW = (w * 2).coerceAtMost(FormPresets.MAX_FORM_LONG_SIDE)
        minH = (h / 2).coerceAtLeast(1)
        maxH = (h * 2).coerceAtMost(FormPresets.MAX_FORM_LONG_SIDE)
        rangeMode = false
        cleanup = false
        writeFields()
        updateCropAspect()
        refresh()
        return true
    }

    private fun selectPreset(preset: FormPresets.Spec) {
        spec = preset
        unit = FormUnit.PX
        widthValue = preset.widthPx.toFloat()
        heightValue = preset.heightPx.toFloat()
        dpi = preset.dpi
        minKb = preset.minKb
        maxKb = preset.maxKb
        cleanup = preset.signatureCleanup
        // J1: the Range window belongs to the preset. Signature must not inherit Photo's
        // 450-800 px window (it only says "does not fit" there).
        minW = preset.minW
        maxW = preset.maxW
        minH = preset.minH
        maxH = preset.maxH
        writeFields()
        updateCropAspect()
        // FX2: switching to Signature reframes the ink; switching back centres on the whole image.
        val live = bitmap?.takeIf { !it.isRecycled }
        val focus = if (isSignatureMode() && live != null) SignatureCleanup.inkBounds(live) else null
        cropView.setDefaultFocus(focus)
        if (live != null) cropView.setImage(live)
        refresh()
    }

    private fun writeFields() {
        settingFields = true
        widthField.setText(formatValue(widthValue))
        heightField.setText(formatValue(heightValue))
        minField.setText(minKb.toString())
        maxField.setText(maxKb.toString())
        minWidthField.setText(minW.toString())
        maxWidthField.setText(maxW.toString())
        minHeightField.setText(minH.toString())
        maxHeightField.setText(maxH.toString())
        cleanupBox.isChecked = cleanup
        settingFields = false
    }

    private fun formatValue(value: Float): String =
        if (value % 1f == 0f) value.toInt().toString()
        else String.format(java.util.Locale.ROOT, "%.2f", value)

    private fun currentPixels(): Pair<Int, Int> =
        FormPresets.toPixels(widthValue.coerceAtLeast(1f), unit, dpi) to
            FormPresets.toPixels(heightValue.coerceAtLeast(1f), unit, dpi)

    /** F1: editing dimensions must re-shape the crop frame; the aspect setter is CropView's API. */
    private fun updateCropAspect() {
        val (w, h) = outputPixels() ?: currentPixels()
        cropView.aspectRatio = w.toFloat() / h.coerceAtLeast(1)
    }

    /** F1: changing unit converts the numbers, so a 3.5 cm entry stays 3.5 cm, not 3.5 px. */
    private fun changeUnit(next: FormUnit) {
        if (next == unit) return
        val (wPx, hPx) = currentPixels()
        unit = next
        widthValue = FormPresets.fromPixels(wPx, next, dpi)
        heightValue = FormPresets.fromPixels(hPx, next, dpi)
        writeFields()
        updateCropAspect()
        refresh()
    }

    /** F1: a DPI change keeps the requested pixels by re-expressing a physical size. */
    private fun changeDpi(next: Int) {
        if (next == dpi) return
        val (wPx, hPx) = currentPixels()
        dpi = next
        if (unit != FormUnit.PX) {
            widthValue = FormPresets.fromPixels(wPx, unit, dpi)
            heightValue = FormPresets.fromPixels(hPx, unit, dpi)
        }
        writeFields()
        updateCropAspect()
        refresh()
    }

    private fun savePreset() {
        FormPresets.saveEditable(this, FormPresets.Editable(
            widthValue, heightValue, unit, dpi, minKb, maxKb, cleanup
        ))
        presetStatusView.text = getString(R.string.form1_preset_saved)
        presetStatusView.setTextColor(SwStyle.color(this, R.color.f2_text_secondary))
        presetStatusView.isVisible = true
        refresh()
    }

    private fun useSavedPreset() {
        val saved = FormPresets.loadEditable(this)
        if (saved == null) {
            // Local state is P, but never the danger colour: a missing preset is not an error.
            presetStatusView.text = getString(R.string.form1_no_preset)
            presetStatusView.setTextColor(SwStyle.color(this, R.color.f2_text_primary))
            presetStatusView.isVisible = true
            return
        }
        presetStatusView.isVisible = false
        unit = saved.unit
        dpi = saved.dpi
        minKb = saved.minKb
        maxKb = saved.maxKb
        cleanup = saved.cleanup
        widthValue = saved.width
        heightValue = saved.height
        writeFields()
        updateCropAspect()
        refresh()
    }

    /**
     * PM-2: Bitmap.createBitmap/createScaledBitmap may return the INPUT bitmap itself when the
     * rectangle already matches it. Never recycle or display an alias of the source or of a
     * preview the ImageView owns; give each owner an independently mutable copy.
     */
    private fun ownedCopy(source: Bitmap, candidate: Bitmap): Bitmap =
        if (candidate === source) {
            source.copy(source.config ?: Bitmap.Config.ARGB_8888, true)
        } else {
            candidate
        }

    /** F2: compute a small original/processed pair on a worker; apply never uses this copy. */
    private fun refreshCleanupPreview() {
        previewJob?.cancel()
        val generation = ++previewGeneration
        val source = bitmap
        val rect = cropView.getCropRect()
        if (!cleanup || source == null || source.isRecycled || bitmapInUse ||
            rect.width() < 1f || rect.height() < 1f
        ) {
            releasePreviewBitmaps()
            cleanupPreview.isVisible = false
            return
        }
        // P2 pre-review: the preview must show EXACTLY the region the encoder will save. Use the
        // same exact-aspect snapping as apply(), never the raw float drag rectangle.
        val (targetW, targetH) = outputPixels() ?: currentPixels()
        val snapped = FormCrop.snapToAspect(
            rect, targetW.toFloat() / targetH, source.width, source.height
        )
        lastPreviewRect = RectF(snapped)
        val left = snapped.left
        val top = snapped.top
        val width = snapped.width()
        val height = snapped.height()
        // The copy is made on the caller's thread while the source is known live; the bounded
        // scaling and thresholding run on a worker.
        val rawRegion = runCatching { Bitmap.createBitmap(source, left, top, width, height) }.getOrNull()
        if (rawRegion == null) {
            cleanupPreview.isVisible = false
            return
        }
        // PM-2: an immutable source whose crop covers the whole image aliases rawRegion.
        val region = ownedCopy(source, rawRegion)
        previewJob = lifecycleScope.launch {
            try {
                val pair = withContext(Dispatchers.IO) {
                    val scale = (240f / maxOf(width, height).toFloat()).coerceAtMost(1f)
                    val pw = (width * scale).toInt().coerceAtLeast(1)
                    val ph = (height * scale).toInt().coerceAtLeast(1)
                    val scaled = Bitmap.createScaledBitmap(region, pw, ph, true)
                    // PM-2: when the region is already at preview size this returns the region
                    // itself; the ImageView and the worker finally block must not own the same
                    // pixels. SignatureCleanup always returns a fresh bitmap.
                    val original = ownedCopy(region, scaled)
                    val cleaned = SignatureCleanup.clean(original)
                    original to cleaned
                }
                if (generation != previewGeneration || previewJob?.isActive != true || destroyed) {
                    pair.first.recycle()
                    pair.second.recycle()
                    return@launch
                }
                releasePreviewBitmaps()
                previewOriginalBitmap = pair.first
                previewCleanedBitmap = pair.second
                previewOriginal.setImageBitmap(pair.first)
                previewCleaned.setImageBitmap(pair.second)
                cleanupPreview.isVisible = true
            } finally {
                region.recycle()
            }
        }
    }

    private fun releasePreviewBitmaps() {
        previewOriginalBitmap?.takeIf { !it.isRecycled }?.recycle()
        previewCleanedBitmap?.takeIf { !it.isRecycled }?.recycle()
        previewOriginalBitmap = null
        previewCleanedBitmap = null
        previewOriginal.setImageBitmap(null)
        previewCleaned.setImageBitmap(null)
    }

    private fun refresh() {
        // Name the actual selected preset even when its pill is on another rail page.
        // An explicit switch away restores the ordinary editor heading.
        formTitle?.let { title ->
            val current = getString(if (spec.id == FormPresets.PASSPORT.id) {
                R.string.form1_preset_passport
            } else R.string.cyb_form_title)
            if (title.text != current) title.text = current
            // SwHeader initially stamps the generic spoken title. A preset changes both.
            if (title.contentDescription != current) title.contentDescription = current
        }
        // Range never shows the typed Width/Height: those are the Exact rules, and showing them
        // beside Range's own work made the readout disagree with the file (200 x 230 on screen,
        // 450 x 800 saved). Range's readout is the real fitInside output.
        val rangeCheck = if (rangeMode) rangeErrorText() else null
        val output = outputPixels()
        val (w, h) = output ?: currentPixels()
        val tooLarge = !FormPresets.fitsFormLimit(w, h)
        readout.text = keepUnits(getString(R.string.form1_readout, w, h))
        example.text = keepUnits(
            if (rangeMode) {
                getString(R.string.form1_example_range, minW, maxW, minH, maxH, minKb, maxKb)
            } else {
                getString(R.string.form1_example, spec.widthPx, spec.heightPx, spec.minKb, spec.maxKb)
            }
        )
        val sizeMessage = getString(R.string.form1_size_too_large)
        val fitMessage = getString(R.string.form1_doesnt_fit)
        val targetMissed = rangeMode && rangeCheck == null && output == null && hasImageForTest()
        rangeFields.isVisible = rangeMode
        pixelLimitsLabel.isVisible = rangeMode
        dimLabelsRow.isVisible = !rangeMode
        dimsRow.isVisible = !rangeMode
        unitLabel.isVisible = !rangeMode
        unitsRow.isVisible = !rangeMode
        if (rangeMode) {
            rangeErrorView.text = rangeCheck.orEmpty()
            rangeErrorView.isVisible = rangeCheck != null
        } else {
            rangeErrorView.isVisible = false
            rangeErrorView.text = ""
        }
        if (tooLarge) {
            errorView.text = sizeMessage
            errorView.isVisible = true
        } else if (targetMissed) {
            errorView.text = fitMessage
            errorView.isVisible = true
        } else if (errorView.text.toString() == sizeMessage || errorView.text.toString() == fitMessage) {
            errorView.isVisible = false
            errorView.text = ""
        }
        // F1 + critique: blank, decimal, nonpositive and reversed KB each name the rule that
        // failed; none of them is silently turned into zero and sent to the encoder.
        val bandMessage = kbError()
        if (bandMessage == null) {
            bandErrorView.isVisible = false
            bandErrorView.text = ""
        } else {
            bandErrorView.text = bandMessage
            bandErrorView.isVisible = true
        }
        refreshByteBounds(bandMessage)
        // Update Form Studio v2 visual tabs, summary line, empty prompt, and compliance checklist.
        if (::studioSummaryLine.isInitialized) {
            val dimLabel = if (rangeMode) "$minW-$maxW x $minH-$maxH px" else "$w x $h px"
            studioSummaryLine.text = getString(
                R.string.cyb_form_summary_format, dimLabel, minKb.toString(), maxKb.toString(), dpi
            )
            studioTabViews.forEach { (presetId, tabView) ->
                val active = presetId == spec.id
                tabView.background = if (active) {
                    SwStyle.rounded(this, SwStyle.color(this, R.color.tok_surface), radiusDp = 10f)
                } else {
                    null
                }
                tabView.setTextColor(SwStyle.color(this, if (active) R.color.tok_accent else R.color.tok_text_2))
            }
            studioEmptyText.text = getString(
                when (spec.id) {
                    FormPresets.SIGNATURE.id -> R.string.cyb_form_stage_empty_sign
                    FormPresets.THUMB.id -> R.string.cyb_form_stage_empty_thumb
                    else -> R.string.cyb_form_stage_empty_photo
                }
            )
            val okColor = SwStyle.color(this, R.color.tok_ok)
            val warnColor = SwStyle.color(this, R.color.tok_warn)
            val badColor = SwStyle.color(this, R.color.tok_danger)
            checkFormatRow.text = "\u2713 " + getString(R.string.cyb_form_check_format_ok, dpi)
            checkFormatRow.setTextColor(okColor)
            val barsAdded = lastFramingForTest == "bars"
            checkDimsRow.text = (if (barsAdded) "! " else "\u2713 ") + getString(
                if (barsAdded) R.string.cyb_form_check_dims_warn else R.string.cyb_form_check_dims_ok,
                "$w x $h px"
            )
            checkDimsRow.setTextColor(if (tooLarge) badColor else if (barsAdded) warnColor else okColor)
            if (bandMessage == null) {
                val range = interpretedByteBounds(minKb, maxKb)
                checkSizeRow.text = "\u2713 " + getString(
                    R.string.cyb_form_check_size_ok, range.first, range.last, minKb, maxKb
                )
                checkSizeRow.setTextColor(okColor)
            } else {
                checkSizeRow.text = "\u2715 $bandMessage"
                checkSizeRow.setTextColor(badColor)
            }
        }
        // Critique: the cleanup control and its effect belong to Signature mode only.
        cleanupBox.isVisible = isSignatureMode()
        if (!isSignatureMode() && cleanup) {
            settingFields = true
            cleanup = false
            cleanupBox.isChecked = false
            settingFields = false
        }
        usePresetButton.isEnabled = FormPresets.loadEditable(this) != null
        setApplyEnabled(
            hasImageForTest() && !tooLarge && !targetMissed && bandMessage == null &&
                rangeCheck == null
        )
        refreshCleanupPreview()
        updateFraming()
        val hi = SwStyle.color(this, R.color.text_hologram_hi)
        val soft = SwStyle.color(this, R.color.sw_cyan_soft)
        val hair = SwStyle.color(this, R.color.sw_cyan_hair_strong)
        val surface = SwStyle.color(this, R.color.rv_surface_2)
        presetStripPaint?.invoke()
        for ((d, chip) in dpiChips) {
            val on = d == dpi
            chip.tag = on
            chip.isSelected = on
            chip.setTextColor(hi)
            // J1: the CTA is the ONLY filled cyan. A selected chip is a soft tint plus a hair
            // line, so five filled blocks no longer compete with the primary. The label keeps
            // the high-contrast text token: accent-on-soft measured 4.49:1, under the 4.5 floor.
            chip.background = SwStyle.rounded(
                this, if (on) soft else surface, 12f, stroke = if (on) hair else null
            )
        }
        for ((u, chip) in unitChips) {
            val on = u == unit
            chip.tag = on
            chip.isSelected = on
            chip.setTextColor(hi)
            // J1: the CTA is the ONLY filled cyan. A selected chip is a soft tint plus a hair
            // line, so five filled blocks no longer compete with the primary. The label keeps
            // the high-contrast text token: accent-on-soft measured 4.49:1, under the 4.5 floor.
            chip.background = SwStyle.rounded(
                this, if (on) soft else surface, 12f, stroke = if (on) hair else null
            )
        }
        for ((chip, on) in listOf(modeRangeChip to rangeMode, modeExactChip to !rangeMode)) {
            chip.tag = on
            chip.isSelected = on
            chip.setTextColor(hi)
            // J1: the CTA is the ONLY filled cyan. A selected chip is a soft tint plus a hair
            // line, so five filled blocks no longer compete with the primary. The label keeps
            // the high-contrast text token: accent-on-soft measured 4.49:1, under the 4.5 floor.
            chip.background = SwStyle.rounded(
                this, if (on) soft else surface, 12f, stroke = if (on) hair else null
            )
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(KEY_SPEC, spec.id)
        outState.putString(KEY_UNIT, unit.name)
        outState.putFloat(KEY_W, widthValue)
        outState.putFloat(KEY_H, heightValue)
        outState.putInt(KEY_MIN, minKb)
        outState.putInt(KEY_MAX, maxKb)
        outState.putInt(KEY_DPI, dpi)
        outState.putBoolean(KEY_CLEANUP, cleanup)
        outState.putString(KEY_OP_ID, opId)
        outState.putString(KEY_SOURCE_NAME, sourceName)
        outState.putBoolean(KEY_RANGE, rangeMode)
        outState.putBoolean(KEY_CROP, cropExplicit)
        outState.putInt(KEY_MIN_W, minW)
        outState.putInt(KEY_MAX_W, maxW)
        outState.putInt(KEY_MIN_H, minH)
        outState.putInt(KEY_MAX_H, maxH)
        imagePath?.let { outState.putString(KEY_IMAGE, it) }
        val rect = cropView.getCropRect()
        if (rect.width() > 0f && rect.height() > 0f) {
            outState.putFloatArray(KEY_RECT, floatArrayOf(rect.left, rect.top, rect.right, rect.bottom))
        }
    }

    private fun restoreState(state: Bundle) {
        spec = FormPresets.byId(state.getString(KEY_SPEC).orEmpty())
        unit = runCatching { FormUnit.valueOf(state.getString(KEY_UNIT).orEmpty()) }.getOrDefault(FormUnit.PX)
        widthValue = state.getFloat(KEY_W, spec.widthPx.toFloat())
        heightValue = state.getFloat(KEY_H, spec.heightPx.toFloat())
        minKb = state.getInt(KEY_MIN, spec.minKb)
        maxKb = state.getInt(KEY_MAX, spec.maxKb)
        dpi = state.getInt(KEY_DPI, spec.dpi)
        cleanup = state.getBoolean(KEY_CLEANUP, spec.signatureCleanup)
        opId = state.getString(KEY_OP_ID).takeUnless { it.isNullOrBlank() } ?: UUID.randomUUID().toString()
        sourceName = state.getString(KEY_SOURCE_NAME).takeUnless { it.isNullOrBlank() } ?: "photo"
        rangeMode = state.getBoolean(KEY_RANGE, false)
        cropExplicit = state.getBoolean(KEY_CROP, false)
        minW = state.getInt(KEY_MIN_W, 350)
        maxW = state.getInt(KEY_MAX_W, 600)
        minH = state.getInt(KEY_MIN_H, 450)
        maxH = state.getInt(KEY_MAX_H, 800)
        writeFields()
        refresh()
        // Apply the aspect while the crop view has no image: the setter cannot re-fit anything
        // yet. setImage() then fits the frame once, and setCropRect() restores the exact frame.
        cropView.aspectRatio = (outputPixels() ?: currentPixels()).let { (w, h) -> w.toFloat() / h }
        val path = state.getString(KEY_IMAGE)
        val rect = state.getFloatArray(KEY_RECT)
        if (path == null) {
            showPickPrompt()
            return
        }
        imagePath = path
        progress.isVisible = true
        lifecycleScope.launch {
            val decoded = withContext(Dispatchers.IO) {
                val bytes = runCatching {
                    File(path).takeIf { it.isFile && it.length() in 1L..FormPresets.MAX_SOURCE_BYTES }
                        ?.inputStream()?.use { FormPresets.readBounded(it) }
                }.getOrNull()
                if (bytes == null) {
                    null
                } else {
                    val (bmp, uprightBytes) = ImageTools.decodeFormSource(bytes, 2400)
                    // The pick cache stores upright bytes; if this cache predates FX2 the decode
                    // above still normalises them, so the rect is always in upright source space.
                    runCatching { writePickCache(uprightBytes) }
                    val focus = if (isSignatureMode()) SignatureCleanup.inkBounds(bmp) else null
                    bmp to focus
                }
            }
            progress.isVisible = false
            if (decoded == null) {
                showPickFailure()
                return@launch
            }
            bitmap = decoded.first
            cropView.setDefaultFocus(decoded.second)
            cropView.setImage(decoded.first)
            showCrop(true)
            if (rect != null && rect.size == 4) cropView.setCropRect(RectF(rect[0], rect[1], rect[2], rect[3]))
            refresh()
            pickButton.isVisible = false
        }
    }

    /**
     * J1 Adjust: the result screen resumes this activity with CLEAR_TOP/SINGLE_TOP. Replay the
     * producer's snapshot so the exact rules, source and framing come back even if the process died.
     */
    private fun adjustBundle(intent: Intent): Bundle =
        (intent.extras?.let { Bundle(it) } ?: Bundle()).also { it.remove(KEY_ADJUST) }

    /** The exact inputs Adjust must restore: rules, source name/path, framing and crop rect. */
    private fun snapshotBundle(): Bundle = Bundle().apply {
        putString(KEY_SPEC, spec.id)
        putString(KEY_UNIT, unit.name)
        putFloat(KEY_W, widthValue)
        putFloat(KEY_H, heightValue)
        putInt(KEY_MIN, minKb)
        putInt(KEY_MAX, maxKb)
        putInt(KEY_DPI, dpi)
        putBoolean(KEY_CLEANUP, cleanup)
        putString(KEY_OP_ID, opId)
        putString(KEY_SOURCE_NAME, sourceName)
        putBoolean(KEY_RANGE, rangeMode)
        putBoolean(KEY_CROP, cropExplicit)
        putInt(KEY_MIN_W, minW)
        putInt(KEY_MAX_W, maxW)
        putInt(KEY_MIN_H, minH)
        putInt(KEY_MAX_H, maxH)
        imagePath?.let { putString(KEY_IMAGE, it) }
        val r = cropView.getCropRect()
        if (r.width() > 0f && r.height() > 0f) {
            putFloatArray(KEY_RECT, floatArrayOf(r.left, r.top, r.right, r.bottom))
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.hasExtra(KEY_ADJUST)) restoreState(adjustBundle(intent))
    }

    // ---- picked photo -----------------------------------------------------

    private fun showPickPrompt() {
        setApplyEnabled(false)
        showCrop(false)
        pickButton.isVisible = true
    }

    private fun showPickFailure() {
        errorView.text = getString(R.string.form1_pick_failed)
        errorView.isVisible = true
        showPickPrompt()
    }

    /** Test seam for the SAF picker (which cannot run under Robolectric) and its real callback. */
    internal fun acceptPickedBytes(bytes: ByteArray, name: String? = null) {
        if (!name.isNullOrBlank()) sourceName = name
        showPreparing()
        lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                val (decoded, uprightBytes) = ImageTools.decodeFormSource(bytes, 2400)
                val path = writePickCache(uprightBytes)
                if (path == null) {
                    decoded.recycle()
                    null
                } else {
                    imagePath = path
                    // FX2: only a signature frames its ink; a photo centres on the whole image.
                    val focus = if (isSignatureMode()) SignatureCleanup.inkBounds(decoded) else null
                    decoded to focus
                }
            }
            progress.isVisible = false
            val decoded = loaded?.first
            if (decoded == null) {
                showPickFailure()
                return@launch
            }
            if (!bitmapInUse) bitmap?.takeIf { !it.isRecycled }?.recycle()
            bitmap = decoded
            cropView.setDefaultFocus(loaded.second)
            cropView.setImage(decoded)
            cropExplicit = false
            cropEditorOpen = false
            cropRectBeforeExplicit = null
            showCrop(true)
            updateCropAspect()
            errorView.isVisible = false
            pickButton.isVisible = false
            refresh() // re-checks the size cap before enabling Apply
            // The picker returns to the top of a long form; bring the honest framing preview
            // into view so the person sees what Make file will use without hunting for it.
            fitPreview.post {
                scrollView.smoothScrollTo(0, fitPreview.top.coerceAtLeast(0))
            }
        }
    }

    private fun writePickCache(bytes: ByteArray): String? = runCatching {
        val dir = File(cacheDir, "form1_pick").apply { mkdirs() }
        val final = File(dir, "photo.jpg")
        val tmp = File(dir, "photo.jpg.tmp")
        tmp.writeBytes(bytes)
        if (final.exists()) final.delete()
        if (!tmp.renameTo(final)) {
            tmp.delete()
            return@runCatching null
        }
        final.absolutePath
    }.getOrNull()

    // ---- encode and hand to the shared result screen ----------------------

    private fun apply() {
        if (busy) return
        if (kbError() != null) {
            refresh()
            return
        }
        val source = bitmap ?: return
        val rect = cropView.getCropRect()
        if (rect.width() < 1f || rect.height() < 1f) return
        // J1: WHOLE photo by default. Only an explicit crop mode cuts pixels. ExactKbEncoder
        // applies one uniform scale and writes honest bars; it never stretches or silently crops.
        val (targetW, targetH) = outputPixels() ?: run {
            errorView.text = getString(R.string.form1_doesnt_fit)
            errorView.isVisible = true
            return
        }
        val snapped: Rect? = if (cropExplicit) {
            FormCrop.snapToAspect(rect, targetW.toFloat() / targetH, source.width, source.height)
                .takeIf { it.width() >= 1 && it.height() >= 1 }
        } else null
        if (cropExplicit && snapped == null) return
        lastExportRect = if (snapped != null) RectF(snapped)
        else RectF(0f, 0f, source.width.toFloat(), source.height.toFloat())
        if (!FormPresets.fitsFormLimit(targetW, targetH)) {
            errorView.text = getString(R.string.form1_size_too_large)
            errorView.isVisible = true
            setApplyEnabled(false)
            return
        }
        val dpiNow = dpi
        val minNow = minKb
        val maxNow = maxKb
        val acceptedBytes = interpretedByteBounds(minNow, maxNow)
        val minBytes = acceptedBytes.first
        val maxBytes = acceptedBytes.last
        val doCleanup = cleanup && isSignatureMode()

        busy = true
        bitmapInUse = true
        showPreparing()
        encodeJob?.cancel()
        encodeJob = lifecycleScope.launch {
            try {
                val (result, file, identity) = withContext(Dispatchers.IO) {
                    // Whole-photo mode passes the immutable source straight to the encoder; the
                    // only pixels removed here are those the person cut in explicit Crop mode.
                    val rawRegion = snapped?.let {
                        Bitmap.createBitmap(source, it.left, it.top, it.width(), it.height())
                    }
                    // PM-2: crop == whole immutable source => rawRegion === source. Recycle only
                    // our own copy, never the bitmap CropView and Make file still display.
                    val region = if (rawRegion != null) ownedCopy(source, rawRegion) else source
                    val cleaned = if (doCleanup) SignatureCleanup.clean(region) else null
                    try {
                        val encoded = ExactKbEncoder.encode(
                            cleaned ?: region, targetW, targetH, dpiNow, minBytes, maxBytes,
                            isCancelled = { encodeJob?.isCancelled == true || destroyed }
                        )
                        // One run directory per capture. The former exists()-then-write name in
                        // the shared form1_out root was not run-unique, so an old receipt could
                        // name another run's output. Only the directory is new: the final file
                        // name, photo bytes and encoder are unchanged.
                        if (destroyed || encodeJob?.isCancelled == true) {
                            throw java.util.concurrent.CancellationException("cancelled before publish")
                        }
                        val root = File(cacheDir, "form1_out")
                        // Back can run while the encoder works. onDestroy deletes form1_out; never
                        // recreate it after that, or the privacy sweep has to chase a new orphan.
                        if (destroyed || isFinishing) {
                            throw java.util.concurrent.CancellationException("finished before publish")
                        }
                        val dir = File(root, UUID.randomUUID().toString()).apply { mkdirs() }
                        if (destroyed || isFinishing) {
                            dir.deleteRecursively()
                            throw java.util.concurrent.CancellationException("finished before publish")
                        }
                        // UX_RULES_SCANNER §7: a human name derived from the picked file.
                        val out = File(dir, uniqueOutputName(dir))
                        // Stage under .tmp, fsync, ask cancellation again, then rename: a crash or
                        // Back never publishes a partial JPEG with the final name.
                        val tmp = File(dir, out.name + ".tmp")
                        Durable.writeFile(tmp, encoded.bytes)
                        if (destroyed || isFinishing || encodeJob?.isCancelled == true) {
                            tmp.delete()
                            throw java.util.concurrent.CancellationException("cancelled before publish")
                        }
                        if (!tmp.renameTo(out)) {
                            tmp.delete()
                            throw java.io.IOException("Could not publish ${out.name}")
                        }
                        // Producer-time F: identity of the final saved bytes, captured on IO
                        // right after the write (never later, at Undo).
                        val identity = ToolResultActivity.captureOutputIdentityBlocking(
                            this@FormReadyActivity, emptyList(), listOf(out)
                        )
                        Triple(encoded, out, identity)
                    } finally {
                        cleaned?.recycle()
                        if (region !== source) region.recycle()
                        ioFinishedForTest = true
                    }
                }
                progress.isVisible = false
                busy = false
                lastOutput = file
                // FX2: every number is measured from the bytes actually published. J1: an
                // over/under KB target is named honestly, never reported as a fit.
                val note = buildNote(file, targetW, targetH, dpiNow, minNow, maxNow, result.outcome)
                lastNoteForTest = note
                // D4: a below-minimum output reaches the result as a warning headline and the
                // exact minimum, never as "Photo ready"; Adjust stays on the result.
                val over = result.outcome == ExactKbEncoder.Outcome.ABOVE_MAX
                val below = result.outcome == ExactKbEncoder.Outcome.BELOW_MIN
                startActivity(ToolResultActivity.intent(
                    this@FormReadyActivity, TOOL_ID,
                    files = listOf(file), mime = "image/jpeg", note = note,
                    outputIdentity = identity, sourceKept = true,
                    outcomeClass = when {
                        below -> "BELOW_MIN"
                        over -> "TARGET_MISSED"
                        else -> null
                    },
                    formMinKb = if (below) minNow else null,
                    // W5b: keep this exact source, rules and framing alive for Adjust.
                    adjustIntent = Intent(intent)
                ))
                // SEC2 N3: ownership moves to the result screen before this exits.
                outputHandedOff = true
                // Keep this exact source, rules and framing alive for Adjust.
            } catch (e: CancellationException) {
                throw e
            } catch (e: OutOfMemoryError) {
                // The phone cannot hold this rendition. Free the preview on every path and say
                // so in the app's own words instead of letting the process die.
                cropView.clearImage()
                showCrop(false)
                bitmap?.takeIf { !it.isRecycled }?.recycle()
                bitmap = null
                errorView.text = getString(R.string.form1_out_of_memory)
                errorView.isVisible = true
                refresh()
            } catch (e: Exception) {
                errorView.text = getString(R.string.form1_encode_failed)
                errorView.isVisible = true
            } finally {
                // F1: onDestroy must never recycle a bitmap a worker still holds. When destroy
                // won the race, the worker releases it here instead.
                bitmapInUse = false
                if (destroyed) {
                    source.takeIf { !it.isRecycled }?.recycle()
                    if (bitmap === source) bitmap = null
                    deferredBitmapRecyclesForTest++
                }
                progress.isVisible = false
                busy = false
            }
        }
    }

    /** UX_RULES_SCANNER §7: "<source> signature.jpg" / "<source> photo.jpg", collisions " (2)". */
    private fun uniqueOutputName(dir: File): String {
        val base = sourceName.substringBeforeLast('.').trim()
            .ifBlank { "photo" }
            .replace(Regex("[\\\\/:*?\"<>|]"), "_")
            .take(60)
        val role = when (spec.id) {
            "signature" -> "signature"
            "thumb" -> "thumb"
            "declaration" -> "declaration"
            else -> "photo"
        }
        val stem = "$base $role"
        var candidate = "$stem.jpg"
        var n = 2
        while (File(dir, candidate).exists()) {
            candidate = "$stem ($n).jpg"
            n++
        }
        return candidate
    }

    /**
     * FX2 / UX_RULES_SCANNER: one hero line (measured pixels + measured KB from the SAVED file)
     * and one status per failed check, each with numbers and an OK/X marker. No repeated receipt
     * lines, no "kept" size that disagrees with the file. Below-minimum is always X, never "ready".
     */
    /**
     * N5: a number and its unit are one non-breaking token ("45.8\u00A0KB", "413\u00A0px",
     * "200\u00A0DPI"), so a wrap never strands the unit or the value.
     */
    private fun keepUnits(text: String): String = text
        .replace(" x ", " x\u00A0")
        .replace(" × ", " ×\u00A0")
        .replace(
            Regex("(?i)\\b(\\d+(?:[.,]\\d+)?)\\s*(px|dpi|kb|mb|gb|b|bytes?|cm|mm|inch)\\b"),
            "$1\u00A0$2"
        )
        .replace(Regex("\\bDPI\\s+(\\d)"), "DPI\u00A0$1")

    private fun buildNote(
        file: File,
        requestedWidth: Int,
        requestedHeight: Int,
        requestedDpi: Int,
        min: Int,
        max: Int,
        outcome: ExactKbEncoder.Outcome? = null
    ): String {
        val savedBytes = file.length()
        val raw = file.readBytes()
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(raw, 0, raw.size, bounds)
        val w = bounds.outWidth
        val h = bounds.outHeight
        val dpiNow = ExactKbEncoder.readJfifDpi(raw)
        val sizeText = FormPresets.formatKb(savedBytes)
        val bandText = getString(R.string.form1_band_short, min, max)
        val lines = mutableListOf(
            getString(R.string.form1_result_hero, w, h, sizeText)
        )
        var ready = true
        if (w != requestedWidth || h != requestedHeight) {
            ready = false
            lines += getString(R.string.form1_result_px_bad, w, h, requestedWidth, requestedHeight)
        }
        if (dpiNow != requestedDpi) {
            ready = false
            lines += getString(R.string.form1_result_dpi_bad, dpiNow ?: 0, requestedDpi)
        }
        if (savedBytes !in interpretedByteBounds(min, max)) {
            ready = false
            lines += getString(R.string.form1_result_band_bad, sizeText, bandText, dpiNow ?: 0)
        }
        // J1: an honest plain-language line for each miss, so the result never says "matches"
        // when the encoder could not reach the requested band.
        when (outcome) {
            ExactKbEncoder.Outcome.ABOVE_MAX ->
                lines += getString(R.string.form1_result_over, sizeText)
            ExactKbEncoder.Outcome.BELOW_MIN ->
                lines += getString(R.string.form1_result_under, sizeText)
            else -> Unit
        }
        if (ready) {
            lines += getString(R.string.form1_result_ok, sizeText, requestedDpi)
        }
        return keepUnits(lines.joinToString("\n"))
    }

    override fun onDestroy() {
        destroyed = true
        previewJob?.cancel()
        previewGeneration++
        releasePreviewBitmaps()
        cropView.clearImage()
        // F1: an encode worker may still be reading this bitmap. Leave it to the worker's
        // finally block instead of recycling under it.
        if (!bitmapInUse) {
            bitmap?.takeIf { !it.isRecycled }?.recycle()
            bitmap = null
        }
        if (isFinishing && !isChangingConfigurations) {
            // SEC2 N3: a picked plaintext copy is never needed after the flow ends.
            // An output that was handed off belongs to the result screen; an
            // abandoned one is safe to remove here. Rotation keeps both so a
            // process death inside the flow can still restore the work.
            runCatching { File(cacheDir, "form1_pick").deleteRecursively() }
            if (!outputHandedOff) {
                runCatching { File(cacheDir, "form1_out").deleteRecursively() }
            }
        }
        super.onDestroy()
    }

    // ---- test seams -------------------------------------------------------

    /** The decoded preview is present once the picked photo has been read. */
    internal fun hasImageForTest(): Boolean = bitmap?.takeIf { !it.isRecycled } != null
    /** FX2: the EXIF-normalised source the crop frame lives in. */
    internal fun sourceBitmapForTest(): Bitmap? = bitmap?.takeIf { !it.isRecycled }
    internal fun currentWidthPxForTest(): Int = currentPixels().first
    internal fun currentHeightPxForTest(): Int = currentPixels().second
    internal fun currentMinKbForTest(): Int = minKb
    internal fun currentMaxKbForTest(): Int = maxKb
    internal fun currentDpiForTest(): Int = dpi
    internal fun currentCleanupForTest(): Boolean = cleanup
    internal fun currentUnitForTest(): FormUnit = unit
    internal fun previewVisibleForTest(): Boolean = cleanupPreview.isVisible
    internal fun cropVisibleForTest(): Boolean = cropView.isVisible
    internal fun cleanupVisibleForTest(): Boolean = cleanupBox.isVisible
    internal fun pinnedApplyVisibleForTest(): Boolean = applyBar.isVisible
    internal fun presetStatusTextForTest(): String = presetStatusView.text.toString()
    internal fun noticeTextForTest(): String = noticeView.text.toString()
    internal fun opIdForTest(): String = opId
    internal fun lastOutputForTest(): File? = lastOutput
    internal fun lastOutputNameForTest(): String? = lastOutput?.name

    internal fun buildNoteForTest(
        result: ExactKbEncoder.Result, width: Int, height: Int, dpi: Int
    ): String {
        val file = File(cacheDir, "form1_note_test_${opId}.jpg")
        Durable.writeFile(file, result.bytes)
        return try {
            buildNote(file, width, height, dpi, minKb, maxKb)
        } finally {
            runCatching { file.delete() }
        }
    }

    /** FX2: the human output name, exposed for the numeric naming gate. */
    internal fun outputNameForTest(): String = uniqueOutputName(File(cacheDir, "form1_out"))

    internal fun currentSpecIdForTest(): String = spec.id
    internal fun previewCropRectForTest(): RectF? = lastPreviewRect
    internal fun exportCropRectForTest(): RectF? = lastExportRect
    internal fun previewBitmapsForTest(): List<Bitmap> =
        listOfNotNull(previewOriginalBitmap, previewCleanedBitmap)

    /**
     * PM-2: install a caller-owned (possibly immutable) bitmap exactly as a picked decode would,
     * so a test can prove that cleanup/export never recycle or alias it.
     */
    internal fun useBitmapForTest(bitmap: Bitmap, name: String? = null) {
        if (!name.isNullOrBlank()) sourceName = name
        this.bitmap = bitmap
        cropView.setDefaultFocus(if (isSignatureMode()) SignatureCleanup.inkBounds(bitmap) else null)
        cropView.setImage(bitmap)
        cropExplicit = false
        cropEditorOpen = false
        cropRectBeforeExplicit = null
        showCrop(true)
        updateCropAspect()
        // Mirror a real pick: the primary that opened the picker leaves the screen, so a test
        // that uses this seam sees the same single-primary state production shows.
        pickButton.isVisible = false
        errorView.isVisible = false
        refresh()
    }

    /** Test seams for the confirmed crop frame (the view keeps it in image pixels). */
    internal fun setCropRectForTest(rect: RectF) {
        cropExplicit = true
        cropView.setCropRect(rect)
        updateFraming()
    }
    internal fun cropRectForTest(): RectF = cropView.getCropRect()

    /** Test seam for Range mode and its editable bounds. */
    internal fun setRangeForTest(minW: Int, maxW: Int, minH: Int, maxH: Int) {
        rangeMode = true
        cropExplicit = false
        this.minW = minW; this.maxW = maxW; this.minH = minH; this.maxH = maxH
        settingFields = true
        minWidthField.setText(minW.toString())
        maxWidthField.setText(maxW.toString())
        minHeightField.setText(minH.toString())
        maxHeightField.setText(maxH.toString())
        settingFields = false
        updateCropAspect()
        refresh()
    }
    internal fun cropExplicitForTest(): Boolean = cropExplicit
    internal fun rangeModeForTest(): Boolean = rangeMode
    internal fun outputPixelsForTest(): Pair<Int, Int>? = outputPixels()
    /** S1: the one inline reason Range cannot be used, or null when it can. */
    internal fun rangeErrorForTest(): String? = if (rangeMode) rangeErrorText() else null
    internal fun applyEnabledForTest(): Boolean = applyButton.isEnabled
    internal fun scrollViewportForTest(): Int = scrollView.height
    internal fun applyBarHeightForTest(): Int = applyBar.height
    internal fun scrollOffsetForTest(): Int = scrollView.scrollY

    /** Real signal that the crop view has published its image and rect, not just our own field. */
    internal fun cropReadyForTest(): Boolean = !cropView.getCropRect().isEmpty

    /** Test seam for editable custom values, mirroring what the fields do. */
    internal fun setCustomValuesForTest(w: Float, h: Float, u: FormUnit, d: Int, min: Int, max: Int) {
        unit = u
        dpi = d
        minKb = min
        maxKb = max
        widthValue = w
        heightValue = h
        writeFields()
        refresh()
    }

    companion object {
        /** The lead wires this id into the Tools hub; no registry file is edited in this lane. */
        const val TOOL_ID = "form_ready"

        /**
         * Passport is merged into Form photo (lead, 29 Nov). The removed Passport tile routes
         * here with [EXTRA_PRESET] = [PRESET_PASSPORT]; polish1 references these two constants.
         */
        const val EXTRA_PRESET = "EXTRA_PRESET"
        const val PRESET_PASSPORT = "passport"

        private const val KEY_SPEC = "form1_spec"
        private const val KEY_UNIT = "form1_unit"
        private const val KEY_W = "form1_width"
        private const val KEY_H = "form1_height"
        private const val KEY_MIN = "form1_min"
        private const val KEY_MAX = "form1_max"
        private const val KEY_DPI = "form1_dpi"
        private const val KEY_CLEANUP = "form1_cleanup"
        private const val KEY_OP_ID = "form1_op_id"
        private const val KEY_IMAGE = "form1_image"
        private const val KEY_RECT = "form1_rect"
        private const val KEY_SOURCE_NAME = "form1_source_name"
        private const val KEY_RANGE = "form1_range_mode"
        private const val KEY_CROP = "form1_crop_explicit"
        private const val KEY_MIN_W = "form1_min_w"
        private const val KEY_MAX_W = "form1_max_w"
        private const val KEY_MIN_H = "form1_min_h"
        private const val KEY_MAX_H = "form1_max_h"
        private const val KEY_ADJUST = "form1_adjust_snapshot"

        fun intent(context: Context): Intent = Intent(context, FormReadyActivity::class.java)
    }
}
