package com.scanwhirl.app.ui.stamp

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import android.os.Bundle
import android.os.SystemClock
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.HapticFeedbackConstants
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.content.ContextCompat
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.customview.widget.ExploreByTouchHelper
import com.scanwhirl.app.R
import com.scanwhirl.app.util.PageStamp
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * The handles a selected mark shows, all in the mark's own (unrotated) frame.
 * [DELETE] sits at the top-right corner (E2); the other three corners resize (E5).
 */
internal enum class SelectionHandle { NONE, DELETE, ROTATE, TOP_LEFT, BOTTOM_RIGHT, BOTTOM_LEFT }

/**
 * Rotates [x],[y] about ([cx],[cy]) by [degrees], with the same sign convention as
 * `Canvas.rotate` (positive = clockwise on screen). `PageStamp` rotates a mark about its
 * box centre with `Canvas.rotate`, so this is the one function that maps between the
 * mark's local frame and the screen.
 */
internal fun rotatePoint(x: Float, y: Float, cx: Float, cy: Float, degrees: Float): PointF {
    if (degrees == 0f) return PointF(x, y)
    val radians = Math.toRadians(degrees.toDouble())
    val cosine = cos(radians).toFloat()
    val sine = sin(radians).toFloat()
    val dx = x - cx
    val dy = y - cy
    return PointF(cx + dx * cosine - dy * sine, cy + dx * sine + dy * cosine)
}

/**
 * Which selection handle accepts a touch at [x],[y] (already inverse-rotated into the
 * mark's local frame) for the inset selection [rect]. Every handle has a 48 dp interaction
 * region; when those overlap, the nearest handle wins and the visible X wins against the
 * resize dot it replaced.
 */
internal fun selectionHandleAt(
    rect: RectF,
    x: Float,
    y: Float,
    touchRadius: Float,
    knobOffset: Float,
    resizable: Boolean,
    rotatable: Boolean
): SelectionHandle {
    fun distance(px: Float, py: Float): Float = hypot(x - px, y - py)

    val delete = distance(rect.right, rect.top)
    if (delete <= touchRadius) return SelectionHandle.DELETE
    val candidates = mutableListOf<Pair<SelectionHandle, Float>>()
    if (rotatable) candidates += SelectionHandle.ROTATE to
        distance(rect.centerX(), rect.top - knobOffset)
    if (resizable) {
        candidates += SelectionHandle.TOP_LEFT to distance(rect.left, rect.top)
        candidates += SelectionHandle.BOTTOM_RIGHT to distance(rect.right, rect.bottom)
        candidates += SelectionHandle.BOTTOM_LEFT to distance(rect.left, rect.bottom)
    }
    return candidates.filter { it.second <= touchRadius }
        .minByOrNull { it.second }?.first ?: SelectionHandle.NONE
}

/**
 * L5 Phase B — the page surface of the stamp editor.
 *
 * It shows the current page with every placed mark, the selection box and its handles, and
 * turns touches into editor calls: tap selects, drag moves, a corner resizes, the knob rotates.
 * Draw / Highlight / Redact are armed modes that collect one gesture and report the finished
 * mark (or box) to [listener]; the editor then returns to Select.
 *
 * Marks are normalised to the page, so the preview and the saved page always agree. Rendering
 * reuses [PageStamp.render] on a display-sized copy (≤ 1400 px), never the output page.
 */
class StampCanvasView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    enum class Tool { SELECT, DRAW, HIGHLIGHT, REDACT }

    interface Listener {
        fun onSelect(index: Int?)
        fun onMove(index: Int, dx: Float, dy: Float)
        fun onResize(index: Int, box: PageStamp.Box)
        fun onRotate(index: Int, degrees: Float)
        fun onFreehand(strokes: List<PageStamp.Stroke>)
        fun onBox(tool: Tool, box: PageStamp.Box)

        /** E1: brackets a drag / resize / rotate so the editor records ONE undo step per gesture. */
        fun onGestureStart() {}
        fun onGestureEnd() {}
        fun onGestureCancel() {}
        fun onPlace(mark: PageStamp.Mark, box: PageStamp.Box) {}

        /** E2: the X handle and the accessibility "Delete selected mark" action. */
        fun onDelete(index: Int) {}
    }

    var listener: Listener? = null
    var placement: PageStamp.Mark? = null
    var originalReview = false
        set(value) { field = value; rebuild() }
    var zoom = 1f
        private set
    private var panX = 0f
    private var panY = 0f
    private var multiTouch = false
    private var span = 0f
    private var centroid = PointF()
    private var down = PointF()
    private var origin = PointF()
    private var dragged = false
    /** Review mode: at 1x an empty-page drag belongs to the sheet body, not the canvas. */
    var allowParentScrollAtOneX = false
    var snapEnabled = false
    var snapBaselines: List<Float> = emptyList()
    private var snapY: Float? = null
    private var snapResidualY = 0f
    private var gestureChanged = false
    private val slop = ViewConfiguration.get(context).scaledTouchSlop

    fun setZoom(value: Float) {
        zoom = value.coerceIn(1f, 5f)
        boundPan()
        invalidate()
    }

    fun saveViewport(): Bundle = Bundle().apply {
        putFloat("zoom", zoom); putFloat("panX", panX); putFloat("panY", panY)
        putString("tool", tool.name); putBoolean("snap", snapEnabled)
    }
    fun restoreViewport(saved: Bundle) {
        zoom = saved.getFloat("zoom", 1f).coerceIn(1f,5f)
        panX = saved.getFloat("panX"); panY = saved.getFloat("panY")
        tool = Tool.values().firstOrNull { it.name == saved.getString("tool") } ?: Tool.SELECT
        snapEnabled = saved.getBoolean("snap")
        invalidate()
    }

    fun cancelActiveGesture(): Boolean {
        if (mode == Mode.NONE) return false
        listener?.onGestureCancel()
        mode = Mode.NONE
        deleteIndex = -1
        previewStroke.clear()
        previewBox = null
        stopEdgePan()
        invalidate()
        return true
    }

    var pageBitmap: Bitmap? = null
        set(value) {
            if (field === value) return
            if (field?.isRecycled == false) field?.recycle()
            field = value
            rebuild()
        }

    var marks: List<PageStamp.Mark> = emptyList()
        set(value) {
            field = value
            contentDescription = describeState()
            rebuild()
            accessibilityHelper.invalidateRoot()
        }

    var selectedIndex: Int? = null
        set(value) {
            if (field == value) return
            field = value
            contentDescription = describeState()
            if (value != null) announceForAccessibility(describeState())
            invalidate()
        }

    var pageNumber: Int = 1
        set(value) {
            field = value
            contentDescription = describeState()
        }
    var pageCount: Int = 1
        set(value) {
            field = value
            contentDescription = describeState()
        }

    var tool: Tool = Tool.SELECT
        set(value) {
            if (field == value) return
            field = value
            previewStroke.clear()
            previewBox = null
            invalidate()
        }

    private var composite: Bitmap? = null

    private val density = resources.displayMetrics.density
    private fun dp(value: Float): Float = value * density

    /**
     * GPT-DESIGN-SPEC §3: on paper the selection is #006873 in BOTH themes. The bright dark
     * theme cyan is 1.41:1 on white, so it is never used for chrome over a document.
     */
    private val selectionInk = 0xFF006873.toInt()
    private val deleteDiscInk = 0xFF0E1316.toInt()
    /** The armed-tool preview (draw / redact) keeps its existing look. */
    private val accent = ContextCompat.getColor(context, R.color.tok_accent)
    private val voidInk = ContextCompat.getColor(context, R.color.void_abyss)

    /** Visible sizes; the 48 dp touch regions are separate and never drawn. */
    private val handleRadius = dp(4f)
    private val knobRadius = dp(5f)
    private val handleTouchRadius = dp(24f)
    private val knobOffset = dp(12f)
    private val deleteRadius = dp(8f)
    private val previewHandleRadius = dp(6f)

    private val selectionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.25f)
        color = selectionInk
    }
    /** 1 dp stem joining the rotate knob to the box. */
    private val stemPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1f)
        color = selectionInk
    }
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = selectionInk
    }
    /** The redact-drag preview keeps its old cyan fill. */
    private val previewHandleFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = accent
    }
    /** White ring so a handle reads on white paper, not only on a dark backdrop. */
    private val selectionHandleRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1f)
        color = Color.WHITE
        strokeCap = Paint.Cap.ROUND
    }
    private val deleteFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = deleteDiscInk
    }
    /** The untouched redact-drag preview keeps its old dark ring. */
    private val previewHandleRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1f)
        color = voidInk
    }
    private val deleteGlyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.5f)
        color = Color.WHITE
        strokeCap = Paint.Cap.ROUND
    }
    private val previewPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2f)
        color = accent
        pathEffect = DashPathEffect(floatArrayOf(dp(7f), dp(5f)), 0f)
    }
    private val inkPreviewPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2.5f)
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = accent
    }
    /** A hide box being dragged: translucent, so it never passes for the committed black mark. */
    private val redactPreviewFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = (voidInk and 0x00FFFFFF) or (0x99 shl 24)
    }
    private val dimPaint = Paint().apply { color = (voidInk and 0x00FFFFFF) or 0x66000000 }

    private val accessibilityHelper by lazy { CanvasAccessibility() }

    init {
        // A TalkBack user reaches the marks through the local context menu: move, resize,
        // rotate and delete are custom accessibility actions, never a precision drag.
        isClickable = true
        isFocusable = true
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        contentDescription = describeState()
        ViewCompat.setAccessibilityDelegate(this, accessibilityHelper)
    }

    private fun markLabel(mark: PageStamp.Mark): String = context.getString(
        when (mark) {
            is PageStamp.Mark.Text -> R.string.a11y_mark_text
            is PageStamp.Mark.Signature -> R.string.a11y_mark_signature
            is PageStamp.Mark.Picture -> R.string.a11y_mark_picture
            is PageStamp.Mark.Highlight -> R.string.a11y_mark_highlight
            is PageStamp.Mark.Badge -> R.string.a11y_mark_badge
            is PageStamp.Mark.Redact -> R.string.a11y_mark_redact
            is PageStamp.Mark.Freehand -> R.string.a11y_mark_ink
            is PageStamp.Mark.Watermark -> R.string.a11y_mark_watermark
            is PageStamp.Mark.PageNumber -> R.string.a11y_mark_page_number
        }
    )

    private fun describeState(): String {
        val mark = marks.getOrNull(selectedIndex ?: -1)
        return if (mark == null) {
            context.getString(R.string.a11y_no_mark_selected, pageNumber, pageCount)
        } else {
            context.getString(
                R.string.a11y_mark_selected, markLabel(mark), pageNumber, pageCount
            )
        }
    }

    private fun resizeBy(index: Int, mark: PageStamp.Mark, delta: Float): Boolean {
        val bounds = normalizedBounds(mark) ?: return false
        val hw = (bounds.width() / 2f + delta).coerceAtLeast(0.01f)
        val hh = (bounds.height() / 2f + delta).coerceAtLeast(0.01f)
        val cx = bounds.centerX()
        val cy = bounds.centerY()
        val left = (cx - hw).coerceIn(0f, 1f)
        val top = (cy - hh).coerceIn(0f, 1f)
        val right = (cx + hw).coerceIn(0f, 1f)
        val bottom = (cy + hh).coerceIn(0f, 1f)
        listener?.onResize(index, PageStamp.Box(left, top, right, bottom))
        return true
    }

    override fun dispatchHoverEvent(event: MotionEvent): Boolean =
        accessibilityHelper.dispatchHoverEvent(event) || super.dispatchHoverEvent(event)

    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean =
        accessibilityHelper.dispatchKeyEvent(event) || super.dispatchKeyEvent(event)

    private inner class CanvasAccessibility : ExploreByTouchHelper(this@StampCanvasView) {
        override fun getVirtualViewAt(x: Float, y: Float): Int {
            val page = pageRect()
            if (page.isEmpty) return INVALID_ID
            return hitTest(x, y, page).takeIf { it >= 0 } ?: INVALID_ID
        }

        override fun getVisibleVirtualViews(ids: MutableList<Int>) {
            val page = pageRect()
            if (page.isEmpty) return
            marks.forEachIndexed { i, mark ->
                val bounds = normalizedBounds(mark)?.let { toView(it,page) }
                if (bounds != null && RectF.intersects(bounds, RectF(0f,0f,width.toFloat(),height.toFloat()))) ids += i
            }
        }

        override fun onPopulateNodeForVirtualView(id: Int, info: AccessibilityNodeInfoCompat) {
            val mark = marks[id]
            val bounds = normalizedBounds(mark)?.let { toView(it,pageRect()) } ?: RectF(0f,0f,1f,1f)
            val padX = max(0f, (dp(48f)-bounds.width())/2f)
            val padY = max(0f, (dp(48f)-bounds.height())/2f)
            bounds.inset(-padX,-padY)
            val rect = android.graphics.Rect()
            bounds.roundOut(rect)
            info.setBoundsInParent(rect)
            info.contentDescription = if (mark is PageStamp.Mark.Redact)
                context.getString(R.string.j34_area,id+1,pageNumber)
                else context.getString(R.string.j34_named_mark,markLabel(mark),id+1,pageNumber)
            info.className = android.widget.Button::class.java.name
            info.isSelected = id == selectedIndex
            info.isEnabled = this@StampCanvasView.isEnabled && listener != null
            info.isClickable = listener != null
            if (listener == null) return
            info.addAction(AccessibilityNodeInfoCompat.ACTION_CLICK)
            listOf(R.id.a11y_move_left, R.id.a11y_move_right, R.id.a11y_move_up, R.id.a11y_move_down,
                R.id.a11y_grow, R.id.a11y_shrink, R.id.a11y_delete_mark).forEach { action ->
                val label = when (action) {
                    R.id.a11y_move_left -> R.string.a11y_move_left
                    R.id.a11y_move_right -> R.string.a11y_move_right
                    R.id.a11y_move_up -> R.string.a11y_move_up
                    R.id.a11y_move_down -> R.string.a11y_move_down
                    R.id.a11y_grow -> R.string.a11y_grow
                    R.id.a11y_shrink -> R.string.a11y_shrink
                    else -> R.string.a11y_delete_selected_mark
                }
                info.addAction(AccessibilityNodeInfoCompat.AccessibilityActionCompat(action,context.getString(label)))
            }
        }

        override fun onPerformActionForVirtualView(id: Int, action: Int, args: Bundle?): Boolean {
            if (!isEnabled || listener == null) return false
            tool = Tool.SELECT
            listener?.onSelect(id)
            if (action == AccessibilityNodeInfoCompat.ACTION_CLICK) return true
            return performAccessibilityAction(this@StampCanvasView,action,args)
        }

        override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfoCompat) {
            super.onInitializeAccessibilityNodeInfo(host, info)
            info.contentDescription = describeState()
            info.isFocusable = true
            val index = selectedIndex ?: return
            val mark = marks.getOrNull(index) ?: return
            fun action(id: Int, label: Int) {
                info.addAction(
                    AccessibilityNodeInfoCompat.AccessibilityActionCompat(
                        id, context.getString(label)
                    )
                )
            }
            if (tool == Tool.SELECT) {
                action(R.id.a11y_move_left, R.string.a11y_move_left)
                action(R.id.a11y_move_right, R.string.a11y_move_right)
                action(R.id.a11y_move_up, R.string.a11y_move_up)
                action(R.id.a11y_move_down, R.string.a11y_move_down)
                if (mark !is PageStamp.Mark.Freehand) {
                    action(R.id.a11y_grow, R.string.a11y_grow)
                    action(R.id.a11y_shrink, R.string.a11y_shrink)
                }
                if (canRotate(mark)) {
                    action(R.id.a11y_rotate_cw, R.string.a11y_rotate_cw)
                    action(R.id.a11y_rotate_ccw, R.string.a11y_rotate_ccw)
                }
            }
            action(R.id.a11y_delete_mark, R.string.a11y_delete_selected_mark)
        }

        override fun performAccessibilityAction(host: View, action: Int, args: Bundle?): Boolean {
            if (!isEnabled || listener == null) return false
            val index = selectedIndex
            val mark = marks.getOrNull(index ?: -1)
            if (index != null && mark != null) {
                when (action) {
                    R.id.a11y_move_left -> {
                        listener?.onMove(index, -0.02f, 0f)
                        contentDescription = describeState()
                        return true
                    }
                    R.id.a11y_move_right -> {
                        listener?.onMove(index, 0.02f, 0f)
                        contentDescription = describeState()
                        return true
                    }
                    R.id.a11y_move_up -> {
                        listener?.onMove(index, 0f, -0.02f)
                        contentDescription = describeState()
                        return true
                    }
                    R.id.a11y_move_down -> {
                        listener?.onMove(index, 0f, 0.02f)
                        contentDescription = describeState()
                        return true
                    }
                    R.id.a11y_grow -> return resizeBy(index, mark, 0.02f)
                    R.id.a11y_shrink -> return resizeBy(index, mark, -0.02f)
                    R.id.a11y_rotate_cw -> {
                        listener?.onRotate(index, 5f)
                        return true
                    }
                    R.id.a11y_rotate_ccw -> {
                        listener?.onRotate(index, -5f)
                        return true
                    }
                    R.id.a11y_delete_mark -> {
                        listener?.onDelete(index)
                        return true
                    }
                }
            }
            return super.performAccessibilityAction(host, action, args)
        }
    }

    private var mode = Mode.NONE
    private var moveIndex = -1

    /**
     * J34 privacy gate: frames where a real Hidden composite (not the placeholder) was painted
     * since the last [rebuild]. The review counts the page only from [hiddenDrawnAt], never from
     * the moment the visit was scheduled.
     */
    @Volatile var hiddenDrawnFrames: Long = 0L
        private set
    @Volatile var hiddenDrawnAt: Long = 0L
        private set

    /** Test seam: a failed Hidden composite allocation must leave the placeholder frame. */
    @androidx.annotation.VisibleForTesting
    internal var failHiddenComposite = false
    private var lastNorm = PointF()

    private var resizeIndex = -1
    private var resizeAnchor = PointF()
    private var resizeCorner = PointF()

    private var rotateIndex = -1
    private var lastAngle = 0f

    /** E2: set on DOWN over the X; the tap fires on UP, never on pointer-down. */
    private var deleteIndex = -1

    private val previewStroke = ArrayList<PointF>()
    private var previewBox: RectF? = null

    private enum class Mode { NONE, MOVE, RESIZE, ROTATE, DELETE, DRAWING, BOXING, PLACE, PAN }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val page = pageRect()
        val shown = composite
        if (shown != null && !shown.isRecycled) {
            // Only a real Hidden composite counts for the privacy review; the placeholder below is
            // a failed frame and must never satisfy the visit gate.
            if (!originalReview) {
                if (hiddenDrawnFrames == 0L) hiddenDrawnAt = SystemClock.uptimeMillis()
                hiddenDrawnFrames++
            }
            canvas.drawBitmap(shown, null, page, null)
        } else {
            canvas.drawRect(page, dimPaint)
        }
        if (page.isEmpty) return
        drawPreview(canvas, page)
        // The selected mark keeps its outline even while a tool is armed: a committed box must
        // look different from the translucent box still being dragged.
        drawSelection(canvas, page)
    }

    private fun drawPreview(canvas: Canvas, page: RectF) {
        if (previewStroke.isNotEmpty()) {
            val path = Path()
            previewStroke.forEachIndexed { index, point ->
                val x = page.left + point.x * page.width()
                val y = page.top + point.y * page.height()
                if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            canvas.drawPath(path, inkPreviewPaint)
        }
        previewBox?.let { box ->
            val rect = toView(box, page)
            if (tool == Tool.REDACT && !originalReview) {
                // In progress: translucent fill, dashed edge and handles. The committed mark is
                // the only opaque black box, so the drag is always distinguishable from the result.
                canvas.drawRect(rect, redactPreviewFill)
                canvas.drawRect(rect, previewPaint)
                corners(rect).forEach { corner ->
                    canvas.drawCircle(corner.x, corner.y, previewHandleRadius, previewHandleFill)
                    canvas.drawCircle(corner.x, corner.y, previewHandleRadius, previewHandleRing)
                }
            } else canvas.drawRect(rect, previewPaint)
        }
        snapY?.let { y ->
            canvas.drawLine(page.left, page.top + y * page.height(),
                page.right, page.top + y * page.height(), selectionPaint)
        }
        if (originalReview) marks.filterIsInstance<PageStamp.Mark.Redact>().forEach {
            canvas.drawRect(toView(box(it.box), page), previewPaint)
        }
    }

    private fun drawSelection(canvas: Canvas, page: RectF) {
        val mark = marks.getOrNull(selectedIndex ?: return) ?: return
        val rect = selectionRect(mark, page) ?: return
        val rotation = rotationOf(mark)
        val cx = rect.centerX()
        val cy = rect.centerY()
        canvas.save()
        // E3: PageStamp rotates a mark about its box centre. The 6 dp inset is symmetric, so
        // this is the same pivot, and the whole box and its anchors turn with the mark.
        if (rotation != 0f) canvas.rotate(rotation, cx, cy)
        canvas.drawRect(rect, selectionPaint)
        if (tool == Tool.SELECT) {
            if (mark !is PageStamp.Mark.Freehand) {
                // E2: the top-end corner is the X; the other three corners still resize.
                drawHandle(canvas, rect.left, rect.top)
                drawHandle(canvas, rect.right, rect.bottom)
                drawHandle(canvas, rect.left, rect.bottom)
            }
            if (canRotate(mark)) {
                val knobY = rect.top - knobOffset
                canvas.drawLine(cx, rect.top, cx, knobY + knobRadius, stemPaint)
                drawHandle(canvas, knobRadius, cx, knobY)
            }
        }
        canvas.restore()
        if (tool == Tool.SELECT) {
            // The X glyph stays upright while its anchor rotates with the mark.
            val delete = rotatePoint(rect.right, rect.top, cx, cy, rotation)
            drawDeleteHandle(canvas, delete.x, delete.y)
        }
    }

    private fun drawHandle(canvas: Canvas, x: Float, y: Float) = drawHandle(canvas, handleRadius, x, y)

    private fun drawHandle(canvas: Canvas, radius: Float, x: Float, y: Float) {
        canvas.drawCircle(x, y, radius, handlePaint)
        canvas.drawCircle(x, y, radius, selectionHandleRing)
    }

    private fun drawDeleteHandle(canvas: Canvas, x: Float, y: Float) {
        canvas.drawCircle(x, y, deleteRadius, deleteFillPaint)
        canvas.drawCircle(x, y, deleteRadius, selectionHandleRing)
        val arm = dp(4.5f)
        canvas.drawLine(x - arm, y - arm, x + arm, y + arm, deleteGlyphPaint)
        canvas.drawLine(x + arm, y - arm, x - arm, y + arm, deleteGlyphPaint)
    }

    // ------------------------------------------------------------------ geometry

    private fun pageRect(): RectF {
        val bmp = pageBitmap ?: return RectF()
        if (width == 0 || height == 0) return RectF()
        val pad = dp(10f)
        val availableW = max(1f, width - 2 * pad)
        val availableH = max(1f, height - 2 * pad)
        val scale = min(availableW / bmp.width, availableH / bmp.height)
        val w = bmp.width * scale * zoom
        val h = bmp.height * scale * zoom
        val left = (width - w) / 2f + panX
        val top = (height - h) / 2f + panY
        return RectF(left, top, left + w, top + h)
    }

    private fun toView(bounds: RectF, page: RectF): RectF = RectF(
        page.left + bounds.left * page.width(),
        page.top + bounds.top * page.height(),
        page.left + bounds.right * page.width(),
        page.top + bounds.bottom * page.height()
    )

    private fun toNormalised(x: Float, y: Float, page: RectF): PointF {
        if (page.width() <= 0f || page.height() <= 0f) return PointF()
        return PointF(
            ((x - page.left) / page.width()).coerceIn(0f, 1f),
            ((y - page.top) / page.height()).coerceIn(0f, 1f)
        )
    }

    private fun corners(rect: RectF) = listOf(
        PointF(rect.left, rect.top),
        PointF(rect.right, rect.top),
        PointF(rect.right, rect.bottom),
        PointF(rect.left, rect.bottom)
    )

    /** The 6 dp-outset selection box: both the drawn chrome and the touch targets use it. */
    private fun selectionRect(mark: PageStamp.Mark, page: RectF): RectF? =
        normalizedBounds(mark)?.let { toView(it, page).apply { inset(-dp(6f), -dp(6f)) } }

    /**
     * E3: Text, Signature and Picture carry a rotation in degrees and PageStamp applies it
     * about the box centre; every other mark is always upright.
     */
    private fun rotationOf(mark: PageStamp.Mark): Float = when (mark) {
        is PageStamp.Mark.Text -> mark.rotation
        is PageStamp.Mark.Signature -> mark.rotation
        is PageStamp.Mark.Picture -> mark.rotation
        else -> 0f
    }

    private fun normalizedBounds(mark: PageStamp.Mark): RectF? = when (mark) {
        is PageStamp.Mark.Text -> box(mark.box)
        is PageStamp.Mark.Signature -> box(mark.box)
        is PageStamp.Mark.Picture -> box(mark.box)
        is PageStamp.Mark.Highlight -> box(mark.box)
        is PageStamp.Mark.Badge -> box(mark.box)
        is PageStamp.Mark.Redact -> box(mark.box)
        is PageStamp.Mark.Freehand -> freehandBounds(mark.strokes)
        is PageStamp.Mark.Watermark, is PageStamp.Mark.PageNumber -> null
    }

    private fun box(box: PageStamp.Box): RectF = RectF(
        min(box.left, box.right).coerceIn(0f, 1f),
        min(box.top, box.bottom).coerceIn(0f, 1f),
        max(box.left, box.right).coerceIn(0f, 1f),
        max(box.top, box.bottom).coerceIn(0f, 1f)
    )

    private fun freehandBounds(strokes: List<PageStamp.Stroke>): RectF? {
        var l = 1f
        var t = 1f
        var r = 0f
        var b = 0f
        var any = false
        strokes.forEach { stroke ->
            stroke.points.forEach { p ->
                any = true
                l = min(l, p.x); t = min(t, p.y); r = max(r, p.x); b = max(b, p.y)
            }
        }
        if (!any) return null
        val pad = 0.012f
        return RectF(
            (l - pad).coerceIn(0f, 1f),
            (t - pad).coerceIn(0f, 1f),
            (r + pad).coerceIn(0f, 1f),
            (b + pad).coerceIn(0f, 1f)
        )
    }

    private fun canRotate(mark: PageStamp.Mark): Boolean =
        mark is PageStamp.Mark.Text ||
            mark is PageStamp.Mark.Signature ||
            mark is PageStamp.Mark.Picture

    /**
     * E3: a rotated mark is hit only where it is actually drawn. Every unrotated mark keeps
     * the old normalised-bounds test exactly.
     */
    private fun hitTest(x: Float, y: Float, page: RectF): Int {
        val norm = toNormalised(x, y, page)
        for (i in marks.indices.reversed()) {
            val mark = marks[i]
            val bounds = normalizedBounds(mark) ?: continue
            val rotation = rotationOf(mark)
            if (rotation == 0f) {
                if (bounds.contains(norm.x, norm.y)) return i
            } else {
                val rect = toView(bounds, page)
                val local = rotatePoint(x, y, rect.centerX(), rect.centerY(), -rotation)
                if (rect.contains(local.x, local.y)) return i
            }
        }
        return -1
    }

    // ------------------------------------------------------------------ touch

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) return false
        if (event.actionMasked == MotionEvent.ACTION_POINTER_DOWN) {
            cancelActiveGesture()
            multiTouch = true
            span = pointerSpan(event)
            centroid = pointerCenter(event)
            return true
        }
        if (multiTouch) {
            if (event.actionMasked == MotionEvent.ACTION_MOVE && event.pointerCount >= 2) {
                val center = pointerCenter(event)
                val nextSpan = pointerSpan(event)
                val old = zoom
                zoom = (zoom * nextSpan / span.coerceAtLeast(1f)).coerceIn(1f, 5f)
                val ratio = zoom / old
                panX = center.x - width / 2f - (centroid.x - width / 2f - panX) * ratio
                panY = center.y - height / 2f - (centroid.y - height / 2f - panY) * ratio
                centroid = center
                span = nextSpan
                boundPan()
                invalidate()
            }
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                multiTouch = false
            }
            return true
        }
        val page = pageRect()
        if (page.isEmpty) return false
        val norm = toNormalised(event.x, event.y, page)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                lastNorm.set(norm)
                origin.set(norm)
                down.set(event.x, event.y)
                dragged = false
                gestureChanged = false
                snapY = null
                snapResidualY = 0f
                if (allowParentScrollAtOneX && zoom <= 1f &&
                    (placement == null) && hitTest(event.x, event.y, page) < 0
                ) {
                    parent?.requestDisallowInterceptTouchEvent(false)
                    return false
                }
                if (placement != null) {
                    mode = Mode.PLACE
                    return true
                }
                when (tool) {
                    Tool.DRAW -> {
                        previewStroke.clear()
                        previewStroke += PointF(norm.x, norm.y)
                        mode = Mode.DRAWING
                        invalidate()
                    }
                    Tool.HIGHLIGHT, Tool.REDACT -> {
                        previewBox = RectF(norm.x, norm.y, norm.x, norm.y)
                        mode = Mode.BOXING
                        invalidate()
                    }
                    Tool.SELECT -> startSelect(event, page)
                }
                // Only a transform gesture opens an undo step; a bare tap only selects.
                if (mode == Mode.MOVE || mode == Mode.RESIZE || mode == Mode.ROTATE) {
                    listener?.onGestureStart()
                }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!dragged && distanceTo(event.x, event.y, down) > slop) {
                    dragged = true
                    if (mode != Mode.PAN && mode != Mode.NONE && mode != Mode.DELETE) {
                        performHapticFeedback(if (android.os.Build.VERSION.SDK_INT >= 30)
                            HapticFeedbackConstants.GESTURE_START else HapticFeedbackConstants.VIRTUAL_KEY)
                    }
                }
                if (!dragged) return true
                when (mode) {
                    Mode.DRAWING -> {
                        val last = previewStroke.lastOrNull()
                        if (last == null || distance(last, norm) > 0.002f) {
                            previewStroke += PointF(norm.x, norm.y)
                            invalidate()
                        }
                    }
                    Mode.BOXING -> {
                        previewBox = RectF(
                            min(origin.x, norm.x), min(origin.y, norm.y),
                            max(origin.x, norm.x), max(origin.y, norm.y)
                        )
                        invalidate()
                    }
                    Mode.MOVE -> {
                        val dx = norm.x - lastNorm.x
                        var dy = norm.y - lastNorm.y
                        val mark = marks.getOrNull(moveIndex)
                        val bounds = mark?.let(::normalizedBounds)
                        if (snapEnabled && mark !is PageStamp.Mark.Redact && bounds != null) {
                            val proposed = bounds.bottom + dy + snapResidualY
                            val latched = snapY
                            val candidate = if (latched != null && kotlin.math.abs(proposed-latched)*page.height() <= dp(10f))
                                latched else snapBaselines.minByOrNull { kotlin.math.abs(proposed-it) }
                                    ?.takeIf { kotlin.math.abs(proposed-it)*page.height() <= dp(6f) }
                            snapY = candidate
                            snapResidualY = if (candidate != null) proposed - candidate else 0f
                            dy = (candidate ?: proposed) - bounds.bottom
                        }
                        if (kotlin.math.abs(dx) + kotlin.math.abs(dy) > 0.001f) {
                            gestureChanged = true
                            listener?.onMove(moveIndex, dx, dy)
                            lastNorm.set(norm)
                        }
                    }
                    Mode.RESIZE -> {
                        val mark = marks.getOrNull(resizeIndex)
                        // E3: the drag is measured in the mark's own (unrotated) frame, so a
                        // rotated corner grows the box along its own axes and the opposite
                        // corner stays put in that frame. Rotation 0 keeps the old maths.
                        val rotation = mark?.let(::rotationOf) ?: 0f
                        val dxView = (norm.x - origin.x) * page.width()
                        val dyView = (norm.y - origin.y) * page.height()
                        val delta = rotatePoint(dxView, dyView, 0f, 0f, -rotation)
                        val target = PointF(
                            resizeCorner.x + delta.x / page.width(),
                            resizeCorner.y + delta.y / page.height()
                        )
                        var box = PageStamp.Box(
                            min(resizeAnchor.x, target.x), min(resizeAnchor.y, target.y),
                            max(resizeAnchor.x, target.x), max(resizeAnchor.y, target.y)
                        )
                        if (mark is PageStamp.Mark.Signature || mark is PageStamp.Mark.Picture) {
                            val old = mark?.let(::normalizedBounds)
                            if (old != null) {
                                val ratio = old.width() / old.height()
                                val w = min(box.right - box.left, (box.bottom - box.top) * ratio)
                                val h = w / ratio
                                val l = if (target.x < resizeAnchor.x) resizeAnchor.x - w else resizeAnchor.x
                                val t = if (target.y < resizeAnchor.y) resizeAnchor.y - h else resizeAnchor.y
                                box = PageStamp.Box(l, t, l + w, t + h)
                            }
                        }
                        listener?.onResize(resizeIndex, box)
                        gestureChanged = true
                    }
                    Mode.ROTATE -> {
                        val mark = marks.getOrNull(rotateIndex)
                        val bounds = mark?.let { normalizedBounds(it) }
                        if (bounds != null) {
                            // The pointer angle is measured on screen, where PageStamp rotates
                            // the mark, not in the anisotropic normalised page space.
                            val rect = toView(bounds, page)
                            val angle = Math.toDegrees(
                                atan2((event.y - rect.centerY()).toDouble(),
                                    (event.x - rect.centerX()).toDouble())
                            ).toFloat()
                            var delta = angle - lastAngle
                            if (delta > 180f) delta -= 360f
                            if (delta < -180f) delta += 360f
                            if (kotlin.math.abs(delta) > 0.5f) {
                                listener?.onRotate(rotateIndex, delta)
                                gestureChanged = true
                                lastAngle = angle
                            }
                        }
                    }
                    Mode.PLACE -> {
                        previewBox = RectF(min(origin.x, norm.x), min(origin.y, norm.y),
                            max(origin.x, norm.x), max(origin.y, norm.y))
                        invalidate()
                    }
                    Mode.PAN -> {
                        panX += event.x - down.x
                        panY += event.y - down.y
                        down.set(event.x, event.y)
                        boundPan()
                        invalidate()
                    }
                    Mode.NONE -> Unit
                    Mode.DELETE -> Unit
                }
                updateEdgePan(event.x, event.y)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val cancelled = event.actionMasked == MotionEvent.ACTION_CANCEL
                // Closes the undo step opened on DOWN (a no-op when this was a draw / box or a
                // bare tap). CANCEL ends it too, so a half-done gesture is still one step.
                stopEdgePan()
                if (cancelled) listener?.onGestureCancel() else listener?.onGestureEnd()
                when (mode) {
                    Mode.DRAWING -> {
                        if (!cancelled && previewStroke.isNotEmpty()) {
                            val points = previewStroke.map { PageStamp.Point(it.x, it.y) }
                            listener?.onFreehand(listOf(PageStamp.Stroke(points)))
                            gestureChanged = true
                        }
                        previewStroke.clear()
                    }
                    Mode.BOXING -> {
                        val box = previewBox
                        if (!cancelled && dragged && box != null && box.width() * 612f >= 4f &&
                            box.height() * pagePointsHeight() >= 4f) {
                            val armed = tool
                            listener?.onBox(
                                armed,
                                PageStamp.Box(box.left, box.top, box.right, box.bottom)
                            )
                            gestureChanged = true
                        }
                        previewBox = null
                    }
                    Mode.PLACE -> if (!cancelled) {
                        val mark = placement
                        if (mark != null) {
                            val default = normalizedBounds(mark) ?: RectF(.2f, .5f, .6f, .6f)
                            val ratio = default.width() / default.height()
                            val requested = previewBox
                            val w = if (dragged && requested != null)
                                min(requested.width(), requested.height() * ratio)
                                else default.width()
                            val h = w / ratio
                            if (w > 0f && h > 0f) {
                                val l = (requested?.left ?: (origin.x - w / 2)).coerceIn(0f, 1f - w)
                                val t = (requested?.top ?: (origin.y - h / 2)).coerceIn(0f, 1f - h)
                                listener?.onPlace(mark, PageStamp.Box(l, t, l + w, t + h))
                                gestureChanged = true
                                placement = null
                            }
                        }
                    }
                    // E2: deleting is a completed tap only; a drag that started on the X
                    // neither deletes nor moves.
                    Mode.DELETE -> if (!cancelled && !dragged && deleteIndex >= 0) {
                        listener?.onDelete(deleteIndex)
                    }
                    else -> Unit
                }
                deleteIndex = -1
                mode = Mode.NONE
                previewStroke.clear()
                previewBox = null
                snapY = null
                if (!cancelled && gestureChanged) {
                    performHapticFeedback(if (android.os.Build.VERSION.SDK_INT >= 30)
                        HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.VIRTUAL_KEY)
                }
                invalidate()
                if (!cancelled) performClick()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    private fun startSelect(event: MotionEvent, page: RectF) {
        val selected = selectedIndex
        if (selected != null) {
            val mark = marks.getOrNull(selected)
            val bounds = mark?.let { normalizedBounds(it) }
            if (mark != null && bounds != null) {
                val rect = selectionRect(mark, page)
                if (rect != null) {
                    val rotation = rotationOf(mark)
                    // E3: every anchor and the X are tested in the mark's own frame.
                    val local = rotatePoint(
                        event.x, event.y, rect.centerX(), rect.centerY(), -rotation
                    )
                    val handle = selectionHandleAt(
                        rect, local.x, local.y, handleTouchRadius, knobOffset,
                        resizable = mark !is PageStamp.Mark.Freehand,
                        rotatable = canRotate(mark)
                    )
                    when (handle) {
                        SelectionHandle.DELETE -> {
                            mode = Mode.DELETE
                            deleteIndex = selected
                            return
                        }
                        SelectionHandle.ROTATE -> {
                            mode = Mode.ROTATE
                            rotateIndex = selected
                            val box = toView(bounds, page)
                            lastAngle = Math.toDegrees(
                                atan2(
                                    (event.y - box.centerY()).toDouble(),
                                    (event.x - box.centerX()).toDouble()
                                )
                            ).toFloat()
                            return
                        }
                        SelectionHandle.TOP_LEFT -> {
                            beginResize(selected, bounds, SelectionHandle.TOP_LEFT)
                            return
                        }
                        SelectionHandle.BOTTOM_RIGHT -> {
                            beginResize(selected, bounds, SelectionHandle.BOTTOM_RIGHT)
                            return
                        }
                        SelectionHandle.BOTTOM_LEFT -> {
                            beginResize(selected, bounds, SelectionHandle.BOTTOM_LEFT)
                            return
                        }
                        SelectionHandle.NONE -> Unit
                    }
                }
            }
        }
        val hit = hitTest(event.x, event.y, page)
        listener?.onSelect(if (hit >= 0) hit else null)
        if (hit >= 0) {
            mode = Mode.MOVE
            moveIndex = hit
        } else mode = Mode.PAN
    }

    /**
     * E3: the dragged corner and the fixed opposite corner are both stored in the mark's
     * local (unrotated) frame; [onTouchEvent] measures the drag in that same frame.
     */
    private fun beginResize(index: Int, bounds: RectF, handle: SelectionHandle) {
        mode = Mode.RESIZE
        resizeIndex = index
        when (handle) {
            SelectionHandle.TOP_LEFT -> {
                resizeAnchor = PointF(bounds.right, bounds.bottom)
                resizeCorner = PointF(bounds.left, bounds.top)
            }
            SelectionHandle.BOTTOM_RIGHT -> {
                resizeAnchor = PointF(bounds.left, bounds.top)
                resizeCorner = PointF(bounds.right, bounds.bottom)
            }
            SelectionHandle.BOTTOM_LEFT -> {
                resizeAnchor = PointF(bounds.right, bounds.top)
                resizeCorner = PointF(bounds.left, bounds.bottom)
            }
            else -> Unit
        }
    }

    fun pagePointsHeight(): Float = pageBitmap?.let { 612f * it.height / it.width } ?: 792f

    private fun pointerCenter(e: MotionEvent) = PointF(
        (e.getX(0) + e.getX(1)) / 2f, (e.getY(0) + e.getY(1)) / 2f)
    private fun pointerSpan(e: MotionEvent): Float =
        kotlin.math.hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1))

    private fun boundPan() {
        val bmp = pageBitmap ?: return
        val scale = min((width - dp(20f)) / bmp.width, (height - dp(20f)) / bmp.height)
        val maxX = max(0f, (bmp.width * scale * zoom - width) / 2f + dp(10f))
        val maxY = max(0f, (bmp.height * scale * zoom - height) / 2f + dp(10f))
        panX = panX.coerceIn(-maxX, maxX)
        panY = panY.coerceIn(-maxY, maxY)
    }

    private var edgeX = 0f
    private var edgeY = 0f
    private var edgePosted = false
    private val edgePan = object : Runnable {
        override fun run() {
            edgePosted = false
            if (zoom <= 1f || mode !in listOf(Mode.MOVE, Mode.RESIZE)) return
            fun speed(p: Float, size: Int): Float = when {
                p < dp(32f) -> (dp(32f) - p).coerceAtMost(dp(32f)) / dp(32f)
                p > size - dp(32f) -> -(p - size + dp(32f)).coerceAtMost(dp(32f)) / dp(32f)
                else -> 0f
            } * dp(240f) / 60f
            val dx = speed(edgeX, width)
            val dy = speed(edgeY, height)
            if (dx == 0f && dy == 0f) return
            panX += dx; panY += dy
            boundPan()
            val e = MotionEvent.obtain(0, android.os.SystemClock.uptimeMillis(),
                MotionEvent.ACTION_MOVE, edgeX, edgeY, 0)
            onTouchEvent(e)
            e.recycle()
        }
    }
    private fun updateEdgePan(x: Float, y: Float) {
        edgeX = x; edgeY = y
        if (!edgePosted && zoom > 1f && mode in listOf(Mode.MOVE, Mode.RESIZE)) {
            edgePosted = true
            postOnAnimation(edgePan)
        }
    }
    private fun stopEdgePan() { removeCallbacks(edgePan); edgePosted = false }

    private fun distance(a: PointF, b: PointF): Float {
        val dx = a.x - b.x
        val dy = a.y - b.y
        return kotlin.math.sqrt(dx * dx + dy * dy)
    }

    private fun distanceTo(x: Float, y: Float, target: PointF): Float {
        val dx = x - target.x
        val dy = y - target.y
        return kotlin.math.sqrt(dx * dx + dy * dy)
    }

    // ------------------------------------------------------------------ rendering

    private fun rebuild() {
        hiddenDrawnFrames = 0L
        hiddenDrawnAt = 0L
        val base = pageBitmap
        if (base == null || base.isRecycled) {
            composite?.let { if (!it.isRecycled) it.recycle() }
            composite = null
            invalidate()
            return
        }
        val next = if (failHiddenComposite) null else try {
            base.copy(Bitmap.Config.ARGB_8888, true)
        } catch (_: Throwable) {
            null
        }
        if (next != null) {
            PageStamp.render(next, if (originalReview) marks.filterNot { it is PageStamp.Mark.Redact }
                else marks, pageNumber, pageCount)
        }
        composite?.let { if (!it.isRecycled && it !== next) it.recycle() }
        composite = next
        invalidate()
    }

    /** Test seam: rebuild with the current [failHiddenComposite] setting. */
    internal fun rerenderForTest() = rebuild()

    /** Test seam: the page geometry the canvas uses (needs a laid-out view and page bitmap). */
    @androidx.annotation.VisibleForTesting
    internal fun pageRectForTest(): RectF = pageRect()

    /** Test seam: the exact 6 dp-outset selection box shared by drawing and touch. */
    @androidx.annotation.VisibleForTesting
    internal fun selectionRectForTest(index: Int): RectF? {
        val mark = marks.getOrNull(index) ?: return null
        return selectionRect(mark, pageRect())
    }

    /**
     * Test seam: paint through the real [onDraw] path, so the privacy gate observes a frame
     * exactly as it would on a device (Robolectric does not rasterise the dialog itself).
     */
    internal fun drawHiddenFrameForTest() {
        if (width <= 0 || height <= 0) {
            val w = 600
            val h = 900
            measure(
                android.view.View.MeasureSpec.makeMeasureSpec(w, android.view.View.MeasureSpec.EXACTLY),
                android.view.View.MeasureSpec.makeMeasureSpec(h, android.view.View.MeasureSpec.EXACTLY)
            )
            layout(0, 0, w, h)
        }
        val bitmap = Bitmap.createBitmap(max(1, width), max(1, height), Bitmap.Config.ARGB_8888)
        draw(Canvas(bitmap))
        bitmap.recycle()
    }

    override fun onDetachedFromWindow() {
        // A view torn down mid-gesture (screen close) must not leave the editor's undo step open.
        cancelActiveGesture()
        composite?.let { if (!it.isRecycled) it.recycle() }
        composite = null
        if (pageBitmap?.isRecycled == false) pageBitmap?.recycle()
        pageBitmap = null
        super.onDetachedFromWindow()
    }
}
