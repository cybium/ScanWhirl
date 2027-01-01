package com.scanwhirl.app.ui.kit

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.scanwhirl.app.R
import com.scanwhirl.app.util.ImageTools
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** One side of a comparison. [imagePath] is optional: when absent we show [emptyText] instead. */
data class ComparePane(
    val imagePath: String? = null,
    val caption: String,
    val detail: List<String> = emptyList(),
    val emptyText: String? = null,
    val sourceId: String? = null,
    val sourceRevision: Long? = null
)

/** How much proof this result carries. NONE means no image at all (state-only tools). */
enum class CompareMode { ZOOM_STACKED, AFTER_ONLY, NONE, COMPRESS_FIRST_PAGE }

/**
 * The whole comparison. [outcome] is kept for compatibility/a11y; the visible hero lives in the
 * result screen. [mode] decides whether we show a stacked zoom pair, one After page, or nothing.
 */
data class CompareModel(
    val outcome: String,
    val before: ComparePane,
    val after: ComparePane,
    val pageLabel: String? = null,
    val showToggle: Boolean = true,
    val mode: CompareMode = CompareMode.ZOOM_STACKED
)

/**
 * Lane RS: the one proof surface on a tool result.
 *
 * - Compress/Resize: Before ABOVE After, full width, the SAME top-left crop rectangle and the same
 *   scale on both, so text stays legible in portrait and sharpness loss is visible (lead decision,
 *   replacing the old segmented Before|After toggle).
 * - Stamp/Sign/Watermark/Page numbers: one After page on the dark canvas, no Before.
 * - Protect/Unlock/OCR/Clear metadata: no image at all.
 *
 * Every page is decoded bounded and OFF the main thread. Results are generation-guarded; both the
 * decoded source pages and the crops this view owns are recycled on rebind and on detach. A
 * locked/vaulted source is never passed here by the producer.
 */
class CompareView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : LinearLayout(context, attrs, defStyleAttr) {

    private val compressSwitch = switchButton(R.id.ccCompressSwitch, R.string.cc_show_original).apply {
        visibility = GONE
    }
    private var compressLoading = false
    private var compressShowingAfter = true

    private fun switchButton(id: Int, title: Int) =
        SwStyle.quietAction(context, SwStyle.text(context, 14f,
            ContextCompat.getColor(context, R.color.sw_text_primary), bold = true).apply {
            this.id = id
            setText(title)
            minimumHeight = SwStyle.dp(context, 48f)
            minimumWidth = minimumHeight
            gravity = Gravity.CENTER
        })

    private val outcomeView: TextView
    private val beforeLabel: TextView
    private val afterLabel: TextView
    private val pageChip: TextView
    private val beforeFrame: FrameLayout
    private val afterFrame: FrameLayout
    private val beforePageFrame: FrameLayout
    private val afterPageFrame: FrameLayout
    private val beforeImage: ImageView
    private val afterImage: ImageView
    private val caption: TextView
    private val detail: TextView
    private val zoomCaption: TextView

    private var model: CompareModel? = null
    private var beforeBitmap: Bitmap? = null
    private var afterBitmap: Bitmap? = null
    private var beforeCrop: Rect? = null
    private var afterCrop: Rect? = null

    /**
     * Proof panes give up height on short phones. The action row under the comparison must not
     * be sliced by the fold (S3: a 16 dp `More` sliver), and two 132 dp panes plus their labels
     * are taller than a 360x800 dp window can show with the actions. The atlas device (891 dp)
     * keeps the full 132 dp panes.
     */
    private val paneHeightDp: Float = when {
        // R14: at large type the two panes must not push the proof chrome under the dock.
        resources.configuration.fontScale > 1.15f -> 72f
        resources.configuration.screenHeightDp >= 850 -> 132f
        resources.configuration.screenHeightDp >= 700 -> 104f
        else -> 72f
    }

    /** The one in-flight decode; cancelled on a new bind and on detach. */
    private var decodeJob: Job? = null
    /** Invalidates results from a decode that was cancelled mid-flight. */
    private var decodeGeneration = 0

    /** Test seam: called on the decode (IO) thread just before each bounded decode. */
    internal var decodeProbe: ((String) -> Unit)? = null
    /** Test seam: called with the identical crop rectangle chosen for each pane. */
    internal var cropProbe: ((Rect) -> Unit)? = null
    /** Test seam: called after both images (or honest empty states) are rendered. */
    internal var onDecodeComplete: (() -> Unit)? = null
    /** Test seam: the bitmaps this view freed (after the ImageViews were cleared). */
    internal var onBitmapsReleased: ((Bitmap?, Bitmap?) -> Unit)? = null

    init {
        orientation = VERTICAL
        background = SwStyle.rounded(
            context, canvasColor(), 16f,
            stroke = ContextCompat.getColor(context, R.color.sw_cc_boundary), strokeDp = 1f
        )
        // R1: the stroke belongs to this outer card only. Inset the children horizontally and
        // clip to the same 16dp shape so no Before/After canvas or label paints over the edge.
        val inset = SwStyle.dp(context, 16f)
        setPadding(inset, 0, inset, SwStyle.dp(context, 12f))
        clipToOutline = true
        contentDescription = context.getString(R.string.cc_compare_label)

        // Kept as an a11y node only: the outcome sentence is the result screen's hero now.
        outcomeView = SwStyle.text(
            context, 13f, ContextCompat.getColor(context, R.color.text_hologram_mid), bold = true
        ).apply {
            id = R.id.ccOutcome
            visibility = GONE
            maxLines = Int.MAX_VALUE
        }
        addView(outcomeView, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        addView(compressSwitch,
            LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = SwStyle.dp(context, 8f)
            })

        beforeLabel = newLabel(R.string.rs_before_size_label).apply { id = R.id.ccBeforeTab }
        addView(beforeLabel, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        beforeFrame = newCanvasFrame().apply { id = R.id.ccBeforeFrame }
        beforePageFrame = newPageFrame()
        val beforePair = newPage(beforeFrame, beforePageFrame, R.id.ccBeforeImage)
        beforeImage = beforePair.second
        addView(beforeFrame, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, SwStyle.dp(context, paneHeightDp)).apply { topMargin = SwStyle.dp(context, 4f) })

        afterLabel = newLabel(R.string.rs_after_size_label).apply { id = R.id.ccAfterTab }
        addView(afterLabel, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = SwStyle.dp(context, 8f) })

        afterFrame = newCanvasFrame().apply { id = R.id.ccPageFrame }
        afterPageFrame = newPageFrame()
        val afterPair = newPage(afterFrame, afterPageFrame, R.id.ccAfterImage)
        afterImage = afterPair.second
        addView(afterFrame, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, SwStyle.dp(context, paneHeightDp)).apply { topMargin = SwStyle.dp(context, 4f) })

        pageChip = SwStyle.text(
            context, 14f, ContextCompat.getColor(context, R.color.sw_text_primary),
            bold = true, metadata = true
        ).apply {
            id = R.id.ccPageChip
            gravity = Gravity.CENTER
            visibility = GONE
            setPadding(0, 0, 0, SwStyle.dp(context, 12f))
            androidx.core.widget.TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(
                this, 12, 16, 1, android.util.TypedValue.COMPLEX_UNIT_SP
            )
        }
        addView(pageChip, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        caption = SwStyle.text(
            context, 13f, ContextCompat.getColor(context, R.color.text_hologram_hi), bold = true
        ).apply {
            id = R.id.ccCaption
            maxLines = Int.MAX_VALUE
            visibility = GONE
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        }
        addView(caption, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        detail = SwStyle.text(
            context, 14f, ContextCompat.getColor(context, R.color.sw_text_secondary),
            metadata = true
        ).apply {
            id = R.id.ccDetail
            maxLines = Int.MAX_VALUE
            visibility = GONE
        }
        // Source or output unavailable is a decision-relevant fact, even on short screens.
        // Put it ahead of the paper rather than after a page that can extend under the dock.
        addView(detail, indexOfChild(beforeLabel),
            LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = SwStyle.dp(context, 8f)
                bottomMargin = SwStyle.dp(context, 4f)
            })

        zoomCaption = SwStyle.text(
            // 14 sp metadata needs 4.5:1 on the canvas; the secondary ink measured 4.33:1.
            context, 14f, ContextCompat.getColor(context, R.color.sw_text_primary), metadata = true
        ).apply {
            id = R.id.rsZoomCaption
            text = context.getString(R.string.rs_zoom_caption)
            gravity = Gravity.CENTER
        }
        addView(zoomCaption, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = SwStyle.dp(context, 6f) })
    }

    private fun canvasColor(): Int = ContextCompat.getColor(context, R.color.sw_cc_canvas)

    private fun newLabel(captionRes: Int): TextView =
        SwStyle.text(
            context, 14f, ContextCompat.getColor(context, R.color.sw_text_primary),
            bold = true, metadata = true
        ).apply {
            text = context.getString(captionRes)
            // R24: a pane label is a heading, not a dead button. R12: cap the chrome label so
            // it cannot grow to ~28sp and dominate the evidence at 200%.
            androidx.core.view.ViewCompat.setAccessibilityHeading(this, true)
            minimumHeight = SwStyle.dp(context, 32f)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(
                SwStyle.dp(context, 16f), 0, SwStyle.dp(context, 16f), 0
            )
            androidx.core.widget.TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(
                this, 12, 16, 1, android.util.TypedValue.COMPLEX_UNIT_SP
            )
        }

    private fun newCanvasFrame(): FrameLayout = FrameLayout(context).apply {
        background = ColorDrawable(canvasColor())
        setPadding(SwStyle.dp(context, 8f), SwStyle.dp(context, 8f), SwStyle.dp(context, 8f), SwStyle.dp(context, 8f))
    }

    private fun newPageFrame(): FrameLayout = FrameLayout(context).apply {
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(ContextCompat.getColor(context, R.color.sw_cc_page))
            cornerRadius = SwStyle.dp(context, 4f).toFloat()
            setStroke(
                SwStyle.dp(context, 1f).coerceAtLeast(1),
                ContextCompat.getColor(context, R.color.sw_cc_page_edge)
            )
        }
        clipToOutline = true
    }

    private fun newPage(host: FrameLayout, page: FrameLayout, imageId: Int): Pair<FrameLayout, ImageView> {
        val image = ImageView(context).apply {
            id = imageId
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = context.getString(R.string.cc_compare_label)
        }
        page.addView(image, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        host.addView(page, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        return page to image
    }

    /**
     * The top text block of the page, cropped on whole words: the rectangle is taken from the
     * page's actual ink, with paper margins around it, so no glyph is ever sliced (S3: a 2.5×
     * fixed crop cut `fictio` / `Sca nWl` in half). Both panes use the same rule, so the same
     * page layout yields the same rectangle.
     */
    internal fun zoomRect(width: Int, height: Int): Rect = Rect(
        (width * 0.06f).toInt(),
        (height * 0.08f).toInt(),
        (width * 0.46f).toInt(),
        (height * 0.42f).toInt()
    )

    /**
     * Ink-aware crop: find the text block in the top third of the page and return its bounds
     * plus a paper margin, so the crop always ends on paper, never through a glyph.
     */
    internal fun textBlockRect(page: Bitmap): Rect {
        val w = page.width
        val h = page.height
        if (w < 8 || h < 8) return zoomRect(w, h)
        val bandTop = (h * 0.03f).toInt()
        val bandBottom = (h * 0.34f).toInt().coerceAtLeast(bandTop + 1)
        val stepX = maxOf(1, w / 500)
        val stepY = maxOf(1, h / 700)
        fun ink(x: Int, y: Int): Boolean {
            val c = page.getPixel(x, y)
            return (Color.red(c) + Color.green(c) + Color.blue(c)) / 3 < 190
        }
        var left = w
        var right = 0
        var firstRow = -1
        var lastRow = -1
        var y = bandTop
        while (y < bandBottom) {
            var rowInk = false
            var x = 0
            while (x < w) {
                if (ink(x, y)) {
                    rowInk = true
                    if (x < left) left = x
                    if (x > right) right = x
                }
                x += stepX
            }
            if (rowInk) {
                if (firstRow < 0) firstRow = y
                lastRow = y
            }
            y += stepY
        }
        if (firstRow < 0 || right <= left) return zoomRect(w, h)
        val marginX = maxOf(8, (w * 0.02f).toInt())
        val marginY = maxOf(8, (h * 0.012f).toInt())
        return Rect(
            (left - marginX).coerceAtLeast(0),
            (firstRow - marginY).coerceAtLeast(0),
            (right + marginX + 1).coerceAtMost(w),
            (lastRow + marginY + 1).coerceAtMost(h)
        )
    }

    internal fun zoomRects(): Pair<Rect?, Rect?> = beforeCrop to afterCrop

    /**
     * Bind new data and (when paths are present) decode both panes off the main thread.
     * [mainDispatcher] is a test seam; production callers keep the default Main dispatcher.
     */
    fun bind(
        model: CompareModel,
        scope: CoroutineScope,
        mainDispatcher: CoroutineDispatcher = Dispatchers.Main,
        canDecode: (String) -> Boolean = { true }
    ) {
        decodeGeneration++
        decodeJob?.cancel()
        decodeJob = null
        releaseBitmaps()
        beforeCrop = null
        afterCrop = null

        this.model = model
        compressSwitch.visibility = GONE
        compressSwitch.setOnClickListener(null)
        compressLoading = false
        compressShowingAfter = true
        // A fitted Compress bitmap defines the paper edge; the stable stage is matte.
        // Keep the legacy paper drawable for Resize and the marking preview.
        afterPageFrame.background = if (model.mode == CompareMode.COMPRESS_FIRST_PAGE) null
            else newPageFrame().background
        outcomeView.text = model.outcome
        pageChip.text = model.pageLabel
        pageChip.visibility =
            if (model.mode == CompareMode.AFTER_ONLY || model.pageLabel.isNullOrBlank()) GONE else VISIBLE

        when (model.mode) {
            CompareMode.COMPRESS_FIRST_PAGE -> {
                visibility = VISIBLE
                beforeLabel.visibility = GONE
                beforeFrame.visibility = GONE
                afterLabel.visibility = VISIBLE
                afterFrame.visibility = VISIBLE
                zoomCaption.visibility = GONE
                afterFrame.layoutParams = LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, SwStyle.dp(context, 208f)
                ).apply { topMargin = SwStyle.dp(context, 4f) }
                fun choose(after: Boolean) = bindCompressSide(model, scope, mainDispatcher, canDecode, after)
                compressSwitch.setOnClickListener {
                    if (!compressLoading && it.visibility == VISIBLE && this.model === model) {
                        choose(!compressShowingAfter)
                    }
                }
                choose(true)
                return
            }
            CompareMode.NONE -> {
                visibility = GONE
                onDecodeComplete?.invoke()
                return
            }
            CompareMode.AFTER_ONLY -> {
                visibility = VISIBLE
                beforeLabel.visibility = GONE
                beforeFrame.visibility = GONE
                afterLabel.visibility = VISIBLE
                afterFrame.visibility = VISIBLE
                zoomCaption.visibility = GONE
                // S2-3/R15: a Sign/Redact proof is a portrait page card, not a 104 dp strip.
                afterFrame.layoutParams = LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, SwStyle.dp(context, 220f)
                ).apply { topMargin = SwStyle.dp(context, 4f) }
            }
            CompareMode.ZOOM_STACKED -> {
                visibility = VISIBLE
                beforeLabel.visibility = VISIBLE
                beforeFrame.visibility = VISIBLE
                afterLabel.visibility = VISIBLE
                afterFrame.visibility = VISIBLE
                zoomCaption.visibility = VISIBLE
                afterFrame.layoutParams = LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, SwStyle.dp(context, paneHeightDp)
                ).apply { topMargin = SwStyle.dp(context, 4f) }
            }
        }

        beforeLabel.text = if (model.mode == CompareMode.ZOOM_STACKED) {
            context.getString(R.string.cc_before)
        } else {
            model.before.caption
        }
        afterLabel.text = if (model.mode == CompareMode.ZOOM_STACKED) {
            context.getString(R.string.rs_after_label)
        } else {
            model.after.caption.ifBlank { context.getString(R.string.rs_after_label) }
        }
        beforeLabel.contentDescription = context.getString(
            R.string.cc_caption_a11y, model.outcome, beforeLabel.text
        )
        afterLabel.contentDescription = context.getString(
            R.string.cc_caption_a11y, model.outcome, afterLabel.text
        )

        val beforePath = model.before.imagePath?.takeIf { it.isNotBlank() }
        val afterPath = model.after.imagePath?.takeIf { it.isNotBlank() }
        // Missing-source facts are known now, not after asynchronous image decoding.
        renderEmpty()
        if (model.mode == CompareMode.ZOOM_STACKED) {
            setStackedPresence(beforePath != null, afterPath != null)
        }
        if (beforePath == null && afterPath == null) {
            onDecodeComplete?.invoke()
            return
        }
        val generation = decodeGeneration
        decodeJob = scope.launch(Dispatchers.IO) {
            val before = decode(beforePath, canDecode)
            val after = decode(afterPath, canDecode)
            // A meaningful zoom pair must compare the SAME part of the resized document.
            // The source selects the region; scale its coordinates, not an independent crop
            // around new ink in the output. Only one available? Show that entire real page.
            val bc = before?.let {
                if (after == null) Rect(0, 0, it.width, it.height) else textBlockRect(it)
            }
            val ac = after?.let { output ->
                if (model.mode == CompareMode.AFTER_ONLY || before == null || bc == null)
                    Rect(0, 0, output.width, output.height)
                else {
                    fun scale(v: Int, src: Int, dst: Int) =
                        ((v.toLong() * dst + src / 2) / src).toInt().coerceIn(0, dst)
                    val left = scale(bc.left, before.width, output.width).coerceAtMost(output.width - 1)
                    val top = scale(bc.top, before.height, output.height).coerceAtMost(output.height - 1)
                    Rect(left, top,
                        scale(bc.right, before.width, output.width).coerceAtLeast(left + 1),
                        scale(bc.bottom, before.height, output.height).coerceAtLeast(top + 1))
                }
            }
            val beforeCropBitmap = if (before != null && bc != null) crop(before, bc) else null
            val afterCropBitmap = if (after != null && ac != null) crop(after, ac) else null
            before?.recycle()
            if (after !== before) after?.recycle()
            withContext(mainDispatcher) {
                if (generation != decodeGeneration) {
                    recycleDecoded(beforeCropBitmap, afterCropBitmap)
                    onBitmapsReleased?.invoke(beforeCropBitmap, afterCropBitmap)
                    return@withContext
                }
                beforeBitmap = beforeCropBitmap
                afterBitmap = afterCropBitmap
                beforeCrop = bc
                afterCrop = ac
                bc?.let { cropProbe?.invoke(it) }
                ac?.let { cropProbe?.invoke(it) }
                render()
                onDecodeComplete?.invoke()
            }
        }
    }

    private fun bindCompressSide(
        bound: CompareModel,
        scope: CoroutineScope,
        mainDispatcher: CoroutineDispatcher,
        canDecode: (String) -> Boolean,
        wantAfter: Boolean
    ) {
        val generation = ++decodeGeneration
        decodeJob?.cancel()
        releaseBitmaps()
        afterImage.visibility = INVISIBLE
        compressLoading = true
        // Never show cached pixels after a tap. Both real assets are checked again; only
        // the side ultimately displayed transfers ownership to the view.
        afterLabel.setText(R.string.cc_compress_loading)
        detail.visibility = GONE
        decodeJob = scope.launch(mainDispatcher) {
            var original: Bitmap? = null
            var output: Bitmap? = null
            try {
                withContext(Dispatchers.IO) {
                    fun read(pane: ComparePane): Bitmap? {
                        val path = pane.imagePath ?: return null
                        return runCatching {
                            if (!canDecode(path)) null else {
                                decodeProbe?.invoke(path)
                                ImageTools.decodeSampledFile(File(path), 1200)
                            }
                        }.getOrNull()
                    }
                    original = read(bound.before)
                    output = read(bound.after)
                    if (original != null && runCatching { bound.before.imagePath?.let(canDecode) }.getOrNull() != true) {
                        original?.recycle()
                        original = null
                    }
                    if (output != null && runCatching { bound.after.imagePath?.let(canDecode) }.getOrNull() != true) {
                        output?.recycle()
                        output = null
                    }
                }
                if (generation != decodeGeneration || model !== bound) return@launch
                val both = original != null && output != null
                val after = wantAfter || !both
                val chosen = if (after) output else original
                if (after) output = null else original = null
                afterBitmap = chosen
                afterImage.setImageBitmap(chosen)
                afterImage.visibility = if (chosen != null) VISIBLE else INVISIBLE
                val label = if (after) R.string.rs_after_label else R.string.cc_before
                afterLabel.setText(label)
                afterImage.contentDescription = afterLabel.text
                compressShowingAfter = after
                compressLoading = false
                compressSwitch.setText(if (after) R.string.cc_show_original else R.string.cc_show_compressed)
                compressSwitch.visibility = if (both) VISIBLE else GONE
                afterFrame.visibility = if (chosen == null) GONE else VISIBLE
                afterLabel.visibility = if (chosen == null) GONE else VISIBLE
                detail.setText(if (chosen == null) R.string.cc_no_after_image else R.string.cc_no_before_image)
                detail.visibility = if (both) GONE else VISIBLE
                onDecodeComplete?.invoke()
            } finally {
                original?.recycle()
                output?.recycle()
            }
        }
    }

    private fun setStackedPresence(hasBefore: Boolean, hasAfter: Boolean) {
        beforeLabel.visibility = if (hasBefore) VISIBLE else GONE
        beforeFrame.visibility = beforeLabel.visibility
        afterLabel.visibility = if (hasAfter) VISIBLE else GONE
        afterFrame.visibility = afterLabel.visibility
        zoomCaption.visibility = if (hasBefore && hasAfter) VISIBLE else GONE
        val pane = if (hasBefore && hasAfter) paneHeightDp else 220f
        for (frame in listOf(beforeFrame, afterFrame)) {
            val size = SwStyle.dp(context, pane)
            (frame.layoutParams as? LayoutParams)?.let { params ->
                if (params.height != size) { params.height = size; frame.layoutParams = params }
            }
        }
    }

    private fun renderEmpty(decoded: Boolean = false) {
        val lines = mutableListOf<String>()
        model?.let { m ->
            if (m.mode == CompareMode.ZOOM_STACKED &&
                (m.before.imagePath == null || (decoded && beforeBitmap == null))) {
                lines.add(m.before.emptyText ?: context.getString(R.string.cc_no_before_image))
            }
            if (m.after.imagePath == null || (decoded && afterBitmap == null)) {
                lines.add(m.after.emptyText ?: context.getString(R.string.cc_no_after_image))
            }
        }
        detail.text = lines.joinToString("\n")
        detail.visibility = if (lines.isEmpty()) GONE else VISIBLE
    }

    private fun crop(source: Bitmap, rect: Rect): Bitmap? = try {
        val w = (rect.right - rect.left).coerceAtLeast(1)
        val h = (rect.bottom - rect.top).coerceAtLeast(1)
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        Canvas(out).drawBitmap(source, rect, Rect(0, 0, w, h), Paint())
        // S3: no fade and no fixed cut — textBlockRect already ends on paper, so the edge is a
        // clean paper margin rather than a washed-out glyph.
        out
    } catch (_: Exception) {
        null
    }

    public override fun onDetachedFromWindow() {
        decodeGeneration++
        decodeJob?.cancel()
        decodeJob = null
        releaseBitmaps()
        super.onDetachedFromWindow()
    }

    /** Detach the drawables BEFORE recycling, so no frame can draw a freed bitmap. */
    private fun releaseBitmaps() {
        beforeImage.setImageDrawable(null)
        afterImage.setImageDrawable(null)
        val before = beforeBitmap
        val after = afterBitmap
        beforeBitmap = null
        afterBitmap = null
        if (before == null && after == null) return
        recycleDecoded(before, after)
        onBitmapsReleased?.invoke(before, after)
    }

    private fun recycleDecoded(before: Bitmap?, after: Bitmap?) {
        if (before != null && !before.isRecycled) before.recycle()
        if (after != null && !after.isRecycled && after !== before) after.recycle()
    }

    private suspend fun decode(path: String?, canDecode: (String) -> Boolean): Bitmap? = withContext(Dispatchers.IO) {
        if (path == null) return@withContext null
        try {
            if (!canDecode(path)) return@withContext null
            decodeProbe?.invoke(path)
            val file = File(path)
            if (!file.isFile || file.length() == 0L) return@withContext null
            ImageTools.decodeSampledFile(file, 1200)
        } catch (_: Exception) {
            null
        }
    }

    private fun render() {
        val current = model ?: return
        beforeImage.visibility = GONE
        afterImage.visibility = GONE
        beforeImage.setImageDrawable(null)
        afterImage.setImageDrawable(null)

        // S2-3/R15: size the portrait proof card to the page's own aspect ratio at 220 dp tall.
        if (current.mode == CompareMode.AFTER_ONLY) {
            val page = afterBitmap
            if (page != null && page.height > 0) {
                val span = (width - paddingLeft - paddingRight).coerceAtLeast(1)
                val h = SwStyle.dp(context, 220f)
                val w = (h.toFloat() * page.width / page.height).toInt().coerceIn(1, span)
                afterFrame.layoutParams = LayoutParams(w, h).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    topMargin = SwStyle.dp(context, 4f)
                }
            }
        }

        beforeBitmap?.let {
            beforeImage.visibility = VISIBLE
            beforeImage.setImageBitmap(it)
            beforeImage.contentDescription = context.getString(
                R.string.cc_before_image_a11y, current.before.caption
            )
        }
        afterBitmap?.let {
            afterImage.visibility = VISIBLE
            afterImage.setImageBitmap(it)
            afterImage.contentDescription = context.getString(
                R.string.cc_after_image_a11y, current.after.caption
            )
        }
        if (current.mode == CompareMode.ZOOM_STACKED) setStackedPresence(beforeBitmap != null, afterBitmap != null)
        renderEmpty(decoded = true)
    }

    // ---- test seams -------------------------------------------------------

    internal fun outcomeText(): String = outcomeView.text.toString()
    internal fun captionText(): String = afterLabel.text.toString()
    internal fun beforeCaptionText(): String = beforeLabel.text.toString()
    internal fun emptyLabel(): TextView = detail
    internal fun displayedBitmap(): Bitmap? = (afterImage.drawable as? BitmapDrawable)?.bitmap
    internal fun heldBitmaps(): Pair<Bitmap?, Bitmap?> = beforeBitmap to afterBitmap
    internal fun decodeGeneration(): Int = decodeGeneration
    internal fun pageImageView(): ImageView = afterImage
    internal fun compareFrame(): FrameLayout = afterFrame
    internal fun pageFrameView(): FrameLayout = afterPageFrame
    internal fun beforeButton(): TextView = beforeLabel
    internal fun afterButton(): TextView = afterLabel
    internal fun beforeImageView(): ImageView = beforeImage
    internal fun isShowingAfter(): Boolean = true
    internal fun showBefore() = Unit
    internal fun showAfter() = Unit
}
