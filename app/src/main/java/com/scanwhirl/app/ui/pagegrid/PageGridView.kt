package com.scanwhirl.app.ui.pagegrid

import android.content.Context
import android.graphics.Rect
import android.graphics.Typeface
import android.os.Build
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.isVisible
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.DefaultItemAnimator
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import com.scanwhirl.app.R
import com.scanwhirl.app.databinding.ItemPageGridBinding
import com.scanwhirl.app.ui.kit.SwDragReorder
import com.scanwhirl.app.ui.kit.SwMotion
import com.scanwhirl.app.ui.kit.SwStyle
import com.scanwhirl.app.ui.kit.SwType
import com.scanwhirl.app.util.ScanFilter
import java.io.File

/** Prefer an intentional hover inside a card, not a swipe through its border or gutter. */
internal fun reorderGripInsideCard(
    x: Float, y: Float, left: Int, top: Int, right: Int, bottom: Int, inset: Int
): Boolean {
    val width = right - left
    val height = bottom - top
    if (width <= 0 || height <= 0) return false
    val margin = inset.coerceIn(0, minOf(width, height) / 4)
    return x >= left + margin && x < right - margin &&
        y >= top + margin && y < bottom - margin
}

/**
 * v2 UI: Organize pages grid (owner revision) — the one page grid used by the saved-document
 * viewer and the scan review screen.
 *
 *  - Normal state: a clean thumbnail with its page number. Tap opens the page.
 *  - Long-press enters the host's selection mode and selects that page; dragging after the
 *    long-press reorders (ItemTouchHelper, both axes) and reports one [onDropped].
 *  - The small round check is shown only while [checkboxesVisible] is true (selection mode).
 *
 * Scan review keeps checkboxes visible in its Arrange mode; the saved-document viewer turns
 * them on only after a long-press.
 */
class PageGridView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : RecyclerView(context, attrs) {

    /** Called with the page index when a cell is tapped. */
    var onTap: ((Int) -> Unit)? = null

    /** Called when a cell's check is tapped (host owns the selected set). */
    var onCheckToggle: ((Int) -> Unit)? = null

    /** Long-press: the host enters selection mode and selects this page. */
    var onLongPress: ((Int) -> Unit)? = null

    /** Drag finished after moving: indices are pre-drag positions of the item. */
    var onDropped: ((from: Int, to: Int) -> Unit)? = null

    /** One atomic group drop. Files are identities, never visual slot numbers. */
    var onOrderDropped: ((order: List<File>, moved: List<File>) -> Unit)? = null
    var onMoveSelected: (() -> Unit)? = null
    var onRotate: ((Int) -> Unit)? = null
    var onDelete: ((Int) -> Unit)? = null
    /** A long-press began inside an existing (different) selection: only the pressed page moves. */
    var onSelectionKept: (() -> Unit)? = null
    /** True while a page is lifted: the host hides the dock so the preview is never clipped. */
    var onDragActive: ((Boolean) -> Unit)? = null
    var provenanceFor: (File, Int) -> Int? = { _, _ -> null }
    var identityFor: (File) -> String = { it.path }
    internal var hapticProbe: ((Int) -> Unit)? = null

    /** Which filter a cell's file should display (file-based so it stays correct mid-drag). */
    var filterFor: (File) -> ScanFilter = { ScanFilter.ORIGINAL }

    /**
     * Identity of the submitted page set. Pages are immutable: every edit writes a new
     * `r_<n>` replacement, so the set itself is the revision and binding never stats a file.
     */
    private var pageRevision: String = "0"

    /** Whether the cell at [index] shows a ticked check (host state). */
    var checkedAt: (Int) -> Boolean = { false }

    /** Set false to disable reordering. */
    var dragEnabled: Boolean = true

    /**
     * When true only the page handle starts a drag. Both entry points use the same
     * group selection, movement, cancellation and drop logic.
     */
    var handleReorder: Boolean = false
        set(value) {
            if (field == value) return
            cancelDrag()
            field = value
            gridAdapter.notifyDataSetChanged()
        }

    /** Only compact Organize selection promotes the visual order labels ahead of the paper. */
    var leadWithPageContext: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            // Changed geometry and text only; retain the same holders, paper and file identities.
            gridAdapter.notifyItemRangeChanged(0, gridAdapter.itemCount, "page-context")
        }

    /** Whether cells show their round selection check (selection mode). */
    var checkboxesVisible: Boolean = true
        set(value) {
            if (field == value) return
            field = value
            gridAdapter.notifyDataSetChanged()
        }

    /**
     * Review slice 1: the page shown in Review's Focus mode. It wears the accent ring
     * (`state_activated`) and an accent number badge.
     */
    var currentAt: (Int) -> Boolean = { false }

    /** Columns in the grid (two by default). */
    var spanCount: Int
        get() = (layoutManager as GridLayoutManager).spanCount
        set(value) {
            val lm = layoutManager as GridLayoutManager
            if (lm.spanCount == value) return
            lm.spanCount = value.coerceAtLeast(1)
            gridAdapter.notifyDataSetChanged()
        }

    private val gridAdapter = GridAdapter()

    // 1.3.0's proven ItemTouchHelper long-press drag. One gesture: the long press enters
    // selection and starts the drag; movement reflows through notifyItemMoved; clearView
    // commits exactly one drop. No window overlay, so there is no second-hold dead end.
    private var dragFrom = NO_POSITION
    private var dragTo = NO_POSITION
    private var dragAnchor: File? = null
    private var dragGroup: List<File> = emptyList()
    private var dragBefore: List<File> = emptyList()
    private var activeHolder: ViewHolder? = null
    private data class HandleGrab(val holder: ViewHolder, val x: Float, val y: Float)
    private var handleGrab: HandleGrab? = null
    private var originalElevation = 0f
    private var originalTranslationZ = 0f
    /** Test seam: Robolectric may defer ItemTouchHelper's select callback. */
    private var seededDrag = false

    private val dragCallback = object : ItemTouchHelper.SimpleCallback(
        ItemTouchHelper.UP or ItemTouchHelper.DOWN or
            ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT,
        0
    ) {
        override fun isLongPressDragEnabled(): Boolean = dragEnabled && !handleReorder

        override fun chooseDropTarget(
            selected: ViewHolder,
            dropTargets: MutableList<ViewHolder>,
            curX: Int,
            curY: Int
        ): ViewHolder? {
            val grab = handleGrab
            if (!handleReorder || grab == null || grab.holder !== selected) {
                return super.chooseDropTarget(selected, dropTargets, curX, curY)
            }
            // With a top grip, a finger can be well inside the target before the
            // dragged card's leading edge crosses the other card's leading edge.
            // Anchor the target to what the user grabbed, not to that flush edge.
            val x = curX + grab.x
            val y = curY + grab.y
            if (!dragEnabled || x < 0f || y < 0f || x >= width || y >= height) return null
            val margin = px(8f).toInt()
            return dropTargets.firstOrNull { target ->
                val slot = target.itemView
                slot.isShown && target.bindingAdapterPosition != NO_POSITION && reorderGripInsideCard(
                    x, y, slot.left, slot.top, slot.right, slot.bottom, margin
                )
            }
        }

        override fun onMove(
            recyclerView: RecyclerView,
            viewHolder: ViewHolder,
            target: ViewHolder
        ): Boolean {
            // The host refresh on selection can invalidate the dragged holder's binding
            // position; the anchor file is the stable identity.
            val to = target.bindingAdapterPosition
            val from = dragAnchor?.let { gridAdapter.pages.indexOf(it) } ?: NO_POSITION
            if (from == NO_POSITION || to == NO_POSITION || from == to) return false
            if (dragFrom != NO_POSITION) dragTo = to
            // (c) neighbours reflow live through the adapter's notifyItemMoved.
            gridAdapter.move(from, to)
            return true
        }

        override fun onSwiped(viewHolder: ViewHolder, direction: Int) = Unit

        override fun onSelectedChanged(viewHolder: ViewHolder?, actionState: Int) {
            super.onSelectedChanged(viewHolder, actionState)
            if (seededDrag && activeHolder != null) return
            if (actionState != ItemTouchHelper.ACTION_STATE_DRAG || viewHolder == null) return
            val index = viewHolder.bindingAdapterPosition
            if (index == NO_POSITION) return
            activeHolder = viewHolder
            dragBefore = gridAdapter.pages.toList()
            dragFrom = index
            dragTo = index
            dragAnchor = gridAdapter.pages.getOrNull(index)
            val selected = dragBefore.indices.filter { checkedAt(it) }
            val inSelection = selected.isNotEmpty() && index in selected
            // A press outside an existing selection moves only the pressed page; the host
            // explains it. A press inside a multi-page selection moves the whole group.
            dragGroup = if (inSelection && selected.size > 1) {
                selected.map { dragBefore[it] }
            } else {
                listOfNotNull(dragAnchor)
            }
            if (selected.isNotEmpty() && !inSelection) onSelectionKept?.invoke()
            if (!handleReorder) onLongPress?.invoke(index)
            onDragActive?.invoke(true)
            pulse(if (Build.VERSION.SDK_INT >= 34) HapticFeedbackConstants.DRAG_START
                else HapticFeedbackConstants.LONG_PRESS)
            // (b) lift: 8 dp elevation/translationZ and 1.05 scale, animated; reduce motion
            // keeps the elevation but never scales.
            val view = viewHolder.itemView
            originalElevation = view.elevation
            originalTranslationZ = view.translationZ
            view.elevation = px(8f)
            view.translationZ = px(8f)
            if (SwMotion.enabled(context)) {
                view.animate().scaleX(1.05f).scaleY(1.05f)
                    .setDuration(SwMotion.duration(context, SwMotion.SHORT))
                    .setInterpolator(SwMotion.emphasized()).start()
            } else {
                view.scaleX = 1f
                view.scaleY = 1f
            }
        }

        override fun clearView(recyclerView: RecyclerView, viewHolder: ViewHolder) {
            super.clearView(recyclerView, viewHolder)
            settleLift(viewHolder, animate = SwMotion.enabled(context))
            val from = dragFrom
            val to = dragTo
            val group = dragGroup
            val before = dragBefore
            val anchor = dragAnchor
            handleGrab = null
            activeHolder = null
            seededDrag = false
            dragFrom = NO_POSITION
            dragTo = NO_POSITION
            dragGroup = emptyList()
            dragBefore = emptyList()
            dragAnchor = null
            onDragActive?.invoke(false)
            if (from == NO_POSITION) return
            if (group.size > 1 && onOrderDropped != null && anchor != null) {
                // (d)/(e) one atomic group drop; the host commits the draft and provenance.
                val current = gridAdapter.pages.toList()
                val remaining = current.filterNot { it in group }
                val anchorNow = current.indexOf(anchor).coerceAtLeast(0)
                val insertAt = current.take(anchorNow).count { it !in group }
                val order = remaining.toMutableList().apply {
                    addAll(insertAt.coerceIn(0, size), group)
                }
                // The anchor moved live one slot at a time; land the whole group atomically.
                gridAdapter.pages = order.toMutableList()
                gridAdapter.notifyDataSetChanged()
                if (order != before) {
                    pulse(if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM
                        else HapticFeedbackConstants.VIRTUAL_KEY)
                    onOrderDropped?.invoke(order, group)
                }
                return
            }
            if (from != to) {
                pulse(if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM
                    else HapticFeedbackConstants.VIRTUAL_KEY)
                onDropped?.invoke(from, to)
            }
        }
    }

    private val dragHelper = ItemTouchHelper(dragCallback)

    /** Restore the lifted cell to its resting visuals. */
    private fun settleLift(viewHolder: ViewHolder, animate: Boolean) {
        val view = viewHolder.itemView
        if (animate) {
            view.animate().translationZ(originalTranslationZ).scaleX(1f).scaleY(1f)
                .setDuration(SwMotion.duration(context, SwMotion.SETTLE))
                .withEndAction { view.elevation = originalElevation }.start()
        } else {
            view.animate().cancel()
            view.translationZ = originalTranslationZ
            view.scaleX = 1f
            view.scaleY = 1f
            view.elevation = originalElevation
        }
    }

    init {
        layoutManager = GridLayoutManager(context, 2)
        adapter = gridAdapter
        itemAnimator = object : DefaultItemAnimator() {
            override fun animateMove(
                holder: ViewHolder, fromX: Int, fromY: Int, toX: Int, toY: Int
            ): Boolean {
                val result = super.animateMove(holder, fromX, fromY, toX, toY)
                holder.itemView.animate().setInterpolator(SwMotion.standard())
                return result
            }
        }.apply {
            moveDuration = SwMotion.duration(context, SwMotion.MEDIUM)
            changeDuration = 0L
            supportsChangeAnimations = false
        }
        dragHelper.attachToRecyclerView(this)
        clipToPadding = false
        setPadding(paddingLeft, paddingTop, paddingRight, maxOf(paddingBottom, px(24f).toInt()))
    }

    override fun onDetachedFromWindow() {
        cancelDrag()
        super.onDetachedFromWindow()
    }

    /**
     * Cancel an in-flight drag: restore the pre-drag order, drop the lift visuals and clear
     * ItemTouchHelper's own selected state. No host drop, no draft entry, no stuck screen.
     */
    fun cancelDrag(): Boolean {
        handleGrab = null
        val viewHolder = activeHolder ?: return false
        settleLift(viewHolder, animate = false)
        if (dragBefore.isNotEmpty()) {
            gridAdapter.pages = dragBefore.toMutableList()
            gridAdapter.notifyDataSetChanged()
        }
        activeHolder = null
        seededDrag = false
        dragFrom = NO_POSITION
        dragTo = NO_POSITION
        dragGroup = emptyList()
        dragBefore = emptyList()
        dragAnchor = null
        onDragActive?.invoke(false)
        dragHelper.attachToRecyclerView(null)
        if (isAttachedToWindow) dragHelper.attachToRecyclerView(this)
        return true
    }

    /** Replaces the displayed pages. The list is copied; callers may pass a temp. */
    fun submit(pages: List<File>) {
        cancelDrag()
        gridAdapter.pages = pages.toMutableList()
        pageRevision = revisionOf(pages)
        gridAdapter.notifyDataSetChanged()
    }

    private fun revisionOf(pages: List<File>): String {
        var hash = 17
        // Reordering is not a content revision. Keep cached content attached to its identity.
        for (path in pages.map { it.path }.sorted()) hash = hash * 31 + path.hashCode()
        return Integer.toHexString(hash)
    }

    /** Test seam: the thumbnail revision must not change when pages are only reordered. */
    internal fun revisionForTest(pages: List<File>): String = revisionOf(pages)

    /** Re-binds every cell (selection, filter or file content changed in place). */
    fun refresh() {
        gridAdapter.notifyDataSetChanged()
    }

    fun pageCount(): Int = gridAdapter.itemCount

    fun pageAt(index: Int): File? = gridAdapter.pages.getOrNull(index)

    /** Current page order (post-drag). */
    fun pageOrder(): List<File> = gridAdapter.pages.toList()

    /** Test/host helper: reorder without a gesture. */
    fun moveItem(from: Int, to: Int) {
        gridAdapter.move(from, to)
    }

    /**
     * Accessibility reorder: the same adapter move a drag performs, followed by the host's
     * one [onDropped] so the draft order is persisted, and an announcement of the new slot.
     */
    private fun moveBy(from: Int, to: Int) {
        if (from !in 0 until gridAdapter.itemCount || to !in 0 until gridAdapter.itemCount) return
        if (from == to) return
        val moving = gridAdapter.pages[from]
        gridAdapter.move(from, to)
        // Positions changed: re-bind so every tile announces its new "Page X of Y".
        gridAdapter.notifyDataSetChanged()
        if (onOrderDropped != null) onOrderDropped?.invoke(pageOrder(), listOf(moving))
        else onDropped?.invoke(from, to)
        post {
            scrollToPosition(to)
            findViewHolderForAdapterPosition(to)?.itemView?.let {
                it.requestFocus()
                it.performAccessibilityAction(
                    android.view.accessibility.AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
            }
        }
        if (onOrderDropped == null) announceForAccessibility(
            context.getString(R.string.a11y_moved_to, to + 1, gridAdapter.itemCount))
    }

    /** Index of the top-most visible cell (used by "save this page"). */
    fun firstVisiblePosition(): Int =
        (layoutManager as GridLayoutManager).findFirstVisibleItemPosition()

    /** Brings the cell at [index] on screen (no animation; cheap for 30+ pages). */
    fun scrollToPage(index: Int) {
        if (index in 0 until gridAdapter.itemCount) scrollToPosition(index)
    }

    /** Turn only the paper, in a fixed cell. Reordering never changes page artwork rotation. */
    fun animatePageTurns(indices: List<Int>, clockwise: Boolean) {
        if (!SwMotion.enabled(context)) return
        indices.forEach { index ->
            val cell = findViewHolderForAdapterPosition(index)?.itemView ?: return@forEach
            val thumb = cell.findViewById<ImageView>(R.id.pageThumb) ?: return@forEach
            val host = thumb.parent as? ViewGroup ?: return@forEach
            val drawable = thumb.drawable ?: return@forEach
            val turning = ImageView(context).apply {
                setImageDrawable(drawable.constantState?.newDrawable()?.mutate() ?: drawable)
                scaleType = ImageView.ScaleType.FIT_CENTER
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            turning.measure(MeasureSpec.makeMeasureSpec(thumb.width, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(thumb.height, MeasureSpec.EXACTLY))
            turning.layout(thumb.left, thumb.top, thumb.right, thumb.bottom)
            host.overlay.add(turning)
            thumb.alpha = 0f
            val fit = minOf(thumb.width.toFloat() / thumb.height.coerceAtLeast(1),
                thumb.height.toFloat() / thumb.width.coerceAtLeast(1))
            turning.animate().rotation(if (clockwise) 90f else -90f).scaleX(fit).scaleY(fit)
                .setDuration(SwMotion.duration(context, SwMotion.SETTLE))
                .setInterpolator(SwMotion.standard()).withEndAction {
                    host.overlay.remove(turning)
                    thumb.alpha = 1f
                }.start()
        }
    }

    /** Test seam: the lifted cell, for elevation/scale assertions. */
    internal fun liftForTest(): View? = activeHolder?.itemView

    /** Test seam: start the same ItemTouchHelper drag a long press starts. */
    internal fun startDragAt(index: Int): Boolean {
        if (!dragEnabled || activeHolder != null) return false
        val viewHolder = findViewHolderForAdapterPosition(index) ?: return false
        dragHelper.startDrag(viewHolder)
        // Robolectric can defer the ItemTouchHelper select callback; the test seam drives
        // the exact same callback synchronously so the drag state is observable.
        if (activeHolder == null) {
            seededDrag = true
            dragCallback.onSelectedChanged(viewHolder, ItemTouchHelper.ACTION_STATE_DRAG)
        }
        return true
    }

    /** Test seam: a full start-drag → adapter move → drop, as a finger drag would produce. */
    internal fun simulateDrag(from: Int, to: Int): Boolean {
        if (!startDragAt(from)) return false
        val viewHolder = activeHolder ?: findViewHolderForAdapterPosition(from) ?: return false
        if (activeHolder == null) {
            // Robolectric can deliver startDrag without onSelectedChanged synchronously.
            activeHolder = viewHolder
            dragBefore = gridAdapter.pages.toList()
            dragFrom = from
            dragTo = from
            dragAnchor = gridAdapter.pages.getOrNull(from)
            dragGroup = listOfNotNull(dragAnchor)
        }
        moveAnchorTo(to)
        dragCallback.clearView(this, viewHolder)
        return true
    }

    internal fun previewDragTo(to: Int) {
        if (activeHolder == null) return
        moveAnchorTo(to)
    }

    /** Move the dragged anchor to [to], the same adapter move ItemTouchHelper reports. */
    private fun moveAnchorTo(to: Int): Boolean {
        val anchor = dragAnchor ?: return false
        val from = gridAdapter.pages.indexOf(anchor)
        if (from !in 0 until gridAdapter.itemCount || to !in 0 until gridAdapter.itemCount) {
            return false
        }
        if (from == to) return false
        gridAdapter.move(from, to)
        if (dragFrom != NO_POSITION) dragTo = to
        return true
    }

    /** Test seam: release the finger at [x],[y]; outside the grid is a cancelled drag. */
    internal fun dropForTest(x: Float, y: Float): Boolean {
        val viewHolder = activeHolder ?: return false
        val valid = x in 0f..width.toFloat() &&
            y in paddingTop.toFloat()..(height - paddingBottom).toFloat()
        if (valid) dragCallback.clearView(this, viewHolder) else cancelDrag()
        return true
    }

    internal fun isSettlingForTest(): Boolean = false

    private fun px(dp: Float) = SwStyle.dp(context, dp).toFloat()

    private fun pulse(feedback: Int) {
        hapticProbe?.invoke(feedback)
        performHapticFeedback(feedback)
    }

    /** Cell width in px, used as the thumbnail decode target. */
    private fun thumbTargetPx(): Int {
        val usable = if (width > 0) width else resources.displayMetrics.widthPixels
        val cell = (usable - paddingLeft - paddingRight) / spanCount
        return (cell * 3 / 2).coerceAtLeast(160)
    }

    private inner class GridAdapter : Adapter<VH>() {
        var pages: MutableList<File> = mutableListOf()
        private val ids = mutableMapOf<String, Long>()
        init { setHasStableIds(true) }
        override fun getItemId(position: Int): Long =
            ids.getOrPut(identityFor(pages[position])) { ids.size.toLong() }

        fun move(from: Int, to: Int) {
            if (from !in pages.indices || to !in pages.indices || from == to) return
            pages.add(to, pages.removeAt(from))
            notifyItemMoved(from, to)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val binding = ItemPageGridBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            // The glass card face: set in code (MaterialCardView drops XML backgrounds).
            binding.root.setBackgroundResource(R.drawable.bg_glass_card_ripple)
            return VH(binding)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            holder.bind(pages[position], position)
        }

        override fun onBindViewHolder(holder: VH, position: Int, payloads: MutableList<Any>) {
            if (payloads.isEmpty()) holder.bind(pages[position], position)
            else holder.bindLabels(pages[position], position)
        }

        override fun getItemCount() = pages.size
    }

    private fun newProvenanceLabel() = SwStyle.text(context, SwType.CAPTION_SP,
        SwStyle.color(context, R.color.text_hologram_mid), metadata = true).apply {
        gravity = android.view.Gravity.CENTER
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private val compactProvenanceLineHeight by lazy(LazyThreadSafetyMode.NONE) {
        // An empty TextView uses the base font's line metrics; a populated Hindi
        // caption also measures its fallback glyphs. Reserve the shaped local line
        // once per grid, without putting a fake caption into an unmoved card.
        newProvenanceLabel().apply {
            text = context.getString(R.string.j5_was_page, 1)
            val natural = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            measure(natural, natural)
        }.measuredHeight
    }

    private inner class VH(private val binding: ItemPageGridBinding) :
        RecyclerView.ViewHolder(binding.root) {

        private val column = binding.pageControlBand.parent as LinearLayout
        private var contextLeads = false
        private var controlsLead = false
        private var ordinalSharesBand = true

        private val provenance = newProvenanceLabel().apply { tag = "j5-provenance" }

        init {
            SwDragReorder.bindHandle(binding.pageDragHandle) { event ->
                if (!handleReorder || !dragEnabled || activeHolder != null ||
                    bindingAdapterPosition == NO_POSITION
                ) {
                    return@bindHandle false
                }
                val handle = binding.pageDragHandle
                val grabArea = Rect(0, 0, handle.width, handle.height)
                binding.root.offsetDescendantRectToMyCoords(handle, grabArea)
                handleGrab = HandleGrab(this, grabArea.left + event.x, grabArea.top + event.y)
                dragHelper.startDrag(this)
                true
            }
            // Keep full hit targets and a visible, centered ordinal in one band off the paper.
            listOf(binding.checkSelectTouch, binding.pageDragHandle).forEach { action ->
                action.setOnFocusChangeListener { v, focused ->
                    v.foreground = if (focused) SwStyle.focusOutline(context, 9f)
                        else SwStyle.pressRipple(context, 9f)
                }
                action.foreground = SwStyle.pressRipple(context, 9f)
            }
            SwStyle.asButton(binding.checkSelectTouch)
            // Keep physical drag and true accessibility moves on the same stable card.
            // This handle is not a dead Activate button; the card also offers non-drag moves.
            binding.pageDragHandle.isFocusable = false
            ViewCompat.setAccessibilityDelegate(binding.pageDragHandle, object : AccessibilityDelegateCompat() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfoCompat) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.isClickable = false
                    info.removeAction(AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_CLICK)
                    val pos = bindingAdapterPosition
                    if (!dragEnabled || !handleReorder || pos == NO_POSITION) return
                    if (pos > 0) info.addAction(AccessibilityNodeInfoCompat.AccessibilityActionCompat(
                        R.id.a11y_move_up, context.getString(R.string.j5_move_earlier, pos + 1)))
                    if (pos < gridAdapter.itemCount - 1) info.addAction(
                        AccessibilityNodeInfoCompat.AccessibilityActionCompat(
                            R.id.a11y_move_down, context.getString(R.string.j5_move_later, pos + 1)))
                }

                override fun performAccessibilityAction(host: View, action: Int, args: android.os.Bundle?): Boolean {
                    val pos = bindingAdapterPosition
                    if (dragEnabled && handleReorder && pos != NO_POSITION) {
                        if (action == R.id.a11y_move_up && pos > 0) {
                            moveBy(pos, pos - 1)
                            return true
                        }
                        if (action == R.id.a11y_move_down && pos < gridAdapter.itemCount - 1) {
                            moveBy(pos, pos + 1)
                            return true
                        }
                    }
                    return super.performAccessibilityAction(host, action, args)
                }
            })
            // S2 acceptance: the provenance baseline sat on the card's rounded bottom edge and
            // its descenders were cut in every leg, worst at 2.0. A real bottom inset keeps the
            // whole label inside the card (the text node's bottom is now 8dp above the card).
            column.addView(provenance, provenanceColumnParams())
            // R-19: the 3:4 paper box is owned by AspectRatioLayout, exactly as in 1.3.0.
            // A self-referential "cap the artwork to the current cell" listener used to
            // shrink the page on every layout pass until only the number rows were left
            // (bare 1/2/3 cards). Never derive the paper height from the card height: the
            // card height is the paper plus these identity rows.
            binding.pageNum.typeface = SwType.bold(context)
            binding.pageNum.textSize = SwType.BODY_SP
            binding.root.minimumHeight = px(48f).toInt()
            binding.root.cardElevation = px(1f)
            // 1.3.0: 14 dp, the same radius the card face drawable uses, so the card's
            // one outline and its clipping match.
            binding.root.radius = px(14f)
            paintCheck(selected = false)
        }

        /**
         * Give the check a reliably readable circular face and outline on either theme:
         * neutral `tok_surface` + `tok_text_2` when unchecked, the
         * existing `tok_accent`/`tok_on_accent` pair when checked. Both pairs are >=3:1 in
         * either theme, so a green photo cannot swallow the mark.
         */
        private fun paintCheck(selected: Boolean) {
            val face = if (selected) R.color.tok_accent else R.color.tok_surface
            val ring = if (selected) R.color.tok_accent else R.color.tok_text_2
            binding.checkSelect.background = SwStyle.rounded(
                context, SwStyle.color(context, face), 999f,
                SwStyle.color(context, ring), strokeDp = 1.5f)
            binding.checkSelect.imageTintList = android.content.res.ColorStateList.valueOf(
                SwStyle.color(context, if (selected) R.color.tok_on_accent else R.color.tok_text_2))
        }

        private fun provenanceColumnParams() = LinearLayout.LayoutParams(
            LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = px(8f).toInt() }

        private fun placePageContext() {
            val beforePaper = checkboxesVisible || handleReorder || leadWithPageContext
            // Keep the ordinary ordinal footer on compact Arrange. The moved-card
            // receipt shares the existing band with the grip so neither falls beneath
            // the compact viewport. Unmoved cards do not gain another text row.
            val compactDragOnly = handleReorder && !checkboxesVisible &&
                context.resources.configuration.screenWidthDp in 1..320
            val sharesBand = !compactDragOnly
            if (contextLeads == leadWithPageContext && controlsLead == beforePaper &&
                ordinalSharesBand == sharesBand) return
            contextLeads = leadWithPageContext
            controlsLead = beforePaper
            ordinalSharesBand = sharesBand
            provenance.minimumHeight = if (contextLeads) compactProvenanceLineHeight else 0
            val band = binding.pageControlBand
            (binding.pageNum.parent as ViewGroup).removeView(binding.pageNum)
            (provenance.parent as ViewGroup).removeView(provenance)
            column.removeView(band)
            if (controlsLead) column.addView(band, 0) else column.addView(band)
            if (ordinalSharesBand) {
                band.addView(binding.pageNum, 1, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
                if (contextLeads) column.addView(provenance, 1, provenanceColumnParams())
                else column.addView(provenance, provenanceColumnParams())
            } else {
                band.addView(provenance, 1, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
                column.addView(binding.pageNum, LinearLayout.LayoutParams(
                    LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            }
        }

        fun bindLabels(file: File, index: Int) {
            val selected = checkedAt(index)
            paintCheck(selected)
            placePageContext()
            binding.pageNum.text = (index + 1).toString()
            val was = provenanceFor(file, index)
            provenance.text = was?.let { context.getString(R.string.j5_was_page, it) }
            // On a short selection screen keep the neighbouring paper tops aligned.
            // INVISIBLE reserves one empty text line without announcing fake provenance.
            provenance.visibility = when {
                was != null -> VISIBLE
                contextLeads -> INVISIBLE
                else -> GONE
            }
            binding.root.contentDescription = context.getString(
                if (selected) R.string.a11y_page_of_selected else R.string.a11y_page_of,
                index + 1, gridAdapter.itemCount) +
                (was?.let { ", " + context.getString(R.string.j5_original_page, it) } ?: "")
            binding.checkSelectTouch.contentDescription = context.getString(
                if (checkboxesVisible && selected) R.string.muse_deselect_page_of
                else R.string.a11y_select_page_of, index + 1, gridAdapter.itemCount)
            binding.root.isSelected = selected
            binding.root.alpha = 1f
            // Retain symmetric slots when just one control is present, so moving into
            // or out of selection never shifts the ordinal sideways. No empty band in Browse.
            val missingControl = if (ordinalSharesBand && (checkboxesVisible || handleReorder))
                INVISIBLE else GONE
            binding.checkSelectTouch.visibility = if (checkboxesVisible) VISIBLE else missingControl
            binding.checkSelectTouch.isSelected = checkboxesVisible && selected
            // Keep the decorative check hidden too, independent of a reserved parent slot.
            binding.checkSelect.isVisible = checkboxesVisible
            binding.checkSelect.imageAlpha = if (selected) 255 else 0
            binding.pageDragHandle.visibility = if (handleReorder) VISIBLE else missingControl
            binding.pageDragHandle.contentDescription =
                context.getString(R.string.vw14_drag_page, index + 1)
        }

        fun bind(file: File, index: Int) {
            bindLabels(file, index)
            val total = gridAdapter.itemCount
            val selected = checkedAt(index)
            binding.pageNum.text = String.format(java.util.Locale.ROOT, "%d", index + 1)
            val current = currentAt(index)
            binding.root.isActivated = current
            binding.currentRing.isVisible = current
            // v2 UI: 07_reader_dock — page identity lives under the paper, never on top of it:
            // a mid-grey tabular number that turns accent (and bold) for Review's current page.
            binding.pageNum.setBackgroundResource(0)
            binding.pageNum.setTextColor(
                context.getColor(
                    if (current) R.color.cyan_primary else R.color.text_hologram_mid
                )
            )
            binding.pageNum.setTypeface(null, if (current) Typeface.BOLD else Typeface.NORMAL)
            binding.root.contentDescription = context.getString(
                if (selected) R.string.a11y_page_of_selected else R.string.a11y_page_of,
                index + 1,
                total
            )
            provenanceFor(file, index)?.let {
                binding.root.contentDescription = binding.root.contentDescription.toString() +
                    ", " + context.getString(R.string.j5_original_page, it)
            }
            PageThumbLoader.load(
                file,
                thumbTargetPx(),
                filterFor(file),
                binding.pageThumb,
                revision = pageRevision
            )

            // Keep checkbox and drag independent. bindLabels controls visibility and position.
            binding.checkSelectTouch.setOnClickListener {
                val pos = bindingAdapterPosition
                if (pos != NO_POSITION) onCheckToggle?.invoke(pos)
            }

            binding.root.setOnClickListener {
                val pos = bindingAdapterPosition
                if (pos != NO_POSITION) onTap?.invoke(pos)
            }
            // A locked/protected surface selects but never drags. ItemTouchHelper is the
            // drag owner everywhere else; only when it is disabled do we give the cell a
            // long-click route so selection still works.
            binding.root.setOnLongClickListener(
                if (!dragEnabled && onLongPress != null) {
                    View.OnLongClickListener {
                        val pos = bindingAdapterPosition
                        if (pos == NO_POSITION) false else {
                            onLongPress?.invoke(pos)
                            true
                        }
                    }
                } else null
            )
            // Drag reorder has an accessibility twin: Move up / Move down in the local
            // context menu, so pages reorder without a long-press-and-drag gesture.
            ViewCompat.setAccessibilityDelegate(binding.root, object : AccessibilityDelegateCompat() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfoCompat) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    val pos = bindingAdapterPosition
                    // UX-L4-01: selection has a TalkBack route, not just a long-press.
                    if (pos != NO_POSITION) {
                        info.addAction(
                            AccessibilityNodeInfoCompat.AccessibilityActionCompat(
                                R.id.ux130_l4_a11y_select_page,
                                context.getString(if (checkboxesVisible && checkedAt(pos))
                                    R.string.muse_deselect_page else R.string.ux130_l4_select_page)
                            )
                        )
                    }
                    if (dragEnabled && pos != NO_POSITION) {
                        buildList {
                            if (pos > 0) add(R.string.j5_move_first to R.string.j5_move_page_first)
                            if (pos < gridAdapter.itemCount - 1)
                                add(R.string.j5_move_last to R.string.j5_move_page_last)
                            if (onMoveSelected != null && gridAdapter.pages.indices.any { checkedAt(it) })
                                add(R.string.j5_move_selected to R.string.j5_move_selected)
                            if (onRotate != null) add(R.string.a11y_rotate_cw to R.string.a11y_rotate_cw)
                            if (onDelete != null && gridAdapter.itemCount > 1)
                                add(R.string.j5_delete_page to R.string.j5_delete_page_number)
                        }.forEach { (id, label) ->
                            info.addAction(AccessibilityNodeInfoCompat.AccessibilityActionCompat(
                                id, context.getString(label, pos + 1)))
                        }
                        if (pos > 0) {
                            info.addAction(
                                AccessibilityNodeInfoCompat.AccessibilityActionCompat(
                                    R.id.a11y_move_up,
                                    context.getString(R.string.j5_move_earlier, pos + 1)
                                )
                            )
                        }
                        if (pos < gridAdapter.itemCount - 1) {
                            info.addAction(
                                AccessibilityNodeInfoCompat.AccessibilityActionCompat(
                                    R.id.a11y_move_down,
                                    context.getString(R.string.j5_move_later, pos + 1)
                                )
                            )
                        }
                    }
                }

                override fun performAccessibilityAction(host: View, action: Int, args: android.os.Bundle?): Boolean {
                    val pos = bindingAdapterPosition
                    if (pos != NO_POSITION) {
                        when (action) {
                            R.string.j5_move_first -> { moveBy(pos, 0); return true }
                            R.string.j5_move_last -> { moveBy(pos, gridAdapter.itemCount - 1); return true }
                            R.string.j5_move_selected -> { onMoveSelected?.invoke(); return true }
                            R.string.a11y_rotate_cw -> { onRotate?.invoke(pos); return true }
                            R.string.j5_delete_page -> { onDelete?.invoke(pos); return true }
                            R.id.ux130_l4_a11y_select_page -> {
                                // Enter selection on the first actuation; toggle afterwards.
                                if (!checkboxesVisible) onLongPress?.invoke(pos) else onCheckToggle?.invoke(pos)
                                return true
                            }
                            R.id.a11y_move_up -> if (pos > 0) {
                                moveBy(pos, pos - 1)
                                return true
                            }
                            R.id.a11y_move_down -> if (pos < gridAdapter.itemCount - 1) {
                                moveBy(pos, pos + 1)
                                return true
                            }
                        }
                    }
                    return super.performAccessibilityAction(host, action, args)
                }
            })
            // Selection enters from onSelectedChanged (drag start), so a long press without
            // movement still selects; movement drags. The long-click route above exists only
            // when ItemTouchHelper is disabled for a locked document.
            binding.root.isSelected = selected
        }
    }

}
