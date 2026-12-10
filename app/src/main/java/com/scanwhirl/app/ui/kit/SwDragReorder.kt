package com.scanwhirl.app.ui.kit

import android.view.MotionEvent
import android.view.View
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import java.util.Collections
import java.util.WeakHashMap

/**
 * 1.4.0 R1 — drag-to-reorder for the page grids, started from a dedicated handle.
 *
 * Wraps [ItemTouchHelper] and starts a drag only when the finger lands on the handle view
 * (anything with `id == handleViewId` inside the touched item). A long press anywhere else does
 * NOT reorder, so a page tap still selects/opens. Call [Controller.detach] when the screen goes
 * away (or the grid is rebuilt with a different adapter).
 *
 * The host owns the data. [onMoved] is called for every hover position and MUST move the item
 * in the adapter's backing list and call `notifyItemMoved(from, to)` — ItemTouchHelper's live
 * reflow depends on the adapter agreeing with the move. [onDropped] runs once, after the finger
 * lifts or the drag is cancelled. Use the list overload when the adapter reads straight from a
 * mutable list; it performs the move and the notify for you.
 *
 * Usage (page grid adapter):
 * ```
 * class PageGridAdapter(val pages: MutableList<File>) : RecyclerView.Adapter<VH>() {
 *     // item_page_grid.xml gains a handle: <ImageView android:id="@+id/pageDragHandle" .../>
 *     // ... onBindViewHolder: nothing to wire; the helper installs itself when the item view
 *     // is attached, so a rebind never loses the handle.
 * }
 *
 * private val reorder = SwDragReorder.attach(
 *     recyclerView = grid,
 *     handleViewId = R.id.pageDragHandle,     // the id wave 2 puts on the handle view
 *     items = adapter.pages,
 *     onDropped = { host.onPageOrderChanged(adapter.pages.toList()) }
 * )
 *
 * // later, for keyboard/TalkBack reordering, call the same helper:
 * reorder.startDragAt(index)
 * // and when the screen is destroyed:
 * reorder.detach()
 * ```
 */
object SwDragReorder {

    /** The handle installed on a RecyclerView; one per grid. */
    interface Controller {
        /** When false, touches on the handle do not start a drag. */
        var isEnabled: Boolean

        /** Starts a drag for the item at [index] (keyboard / accessibility "move" actions). */
        fun startDragAt(index: Int): Boolean

        /** Removes the ItemTouchHelper and every handle listener this controller installed. */
        fun detach()
    }

    /**
     * Attaches a handle-started reorder to [recyclerView]. [onMoved] must update the adapter
     * (move + `notifyItemMoved`); [onDropped] is the one "the order changed" callback.
     */
    fun attach(
        recyclerView: RecyclerView,
        handleViewId: Int,
        onMoved: (from: Int, to: Int) -> Unit,
        onDropped: () -> Unit = {}
    ): Controller = Impl(recyclerView, handleViewId, onMoved, onDropped)

    /**
     * Convenience overload for an adapter that reads straight from [items]: the helper performs
     * `items.add(to, items.removeAt(from))` and `notifyItemMoved(from, to)` itself.
     */
    fun <T> attach(
        recyclerView: RecyclerView,
        handleViewId: Int,
        items: MutableList<T>,
        onDropped: () -> Unit = {}
    ): Controller = attach(
        recyclerView = recyclerView,
        handleViewId = handleViewId,
        onMoved = { from, to ->
            if (from in items.indices && to in items.indices && from != to) {
                items.add(to, items.removeAt(from))
                recyclerView.adapter?.notifyItemMoved(from, to)
            }
        },
        onDropped = onDropped
    )

    private class Impl(
        private val recyclerView: RecyclerView,
        private val handleViewId: Int,
        private val onMoved: (Int, Int) -> Unit,
        private val onDropped: () -> Unit
    ) : Controller, RecyclerView.OnChildAttachStateChangeListener {

        override var isEnabled: Boolean = true

        private val installed: MutableSet<View> =
            Collections.newSetFromMap(WeakHashMap<View, Boolean>())

        private val callback = object : ItemTouchHelper.SimpleCallback(
            ItemTouchHelper.UP or ItemTouchHelper.DOWN or
                ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT,
            0
        ) {
            override fun isLongPressDragEnabled(): Boolean = false

            override fun onMove(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                target: RecyclerView.ViewHolder
            ): Boolean {
                val from = viewHolder.bindingAdapterPosition
                val to = target.bindingAdapterPosition
                if (from == RecyclerView.NO_POSITION || to == RecyclerView.NO_POSITION) return false
                if (from == to) return false
                onMoved(from, to)
                return true
            }

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) = Unit

            override fun clearView(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder
            ) {
                super.clearView(recyclerView, viewHolder)
                onDropped()
            }
        }

        private val helper = ItemTouchHelper(callback)

        init {
            helper.attachToRecyclerView(recyclerView)
            recyclerView.addOnChildAttachStateChangeListener(this)
            for (index in 0 until recyclerView.childCount) {
                installHandle(recyclerView.getChildAt(index))
            }
        }

        override fun startDragAt(index: Int): Boolean {
            val holder = recyclerView.findViewHolderForAdapterPosition(index) ?: return false
            helper.startDrag(holder)
            return true
        }

        override fun detach() {
            helper.attachToRecyclerView(null)
            recyclerView.removeOnChildAttachStateChangeListener(this)
            installed.forEach { it.setOnTouchListener(null) }
            installed.clear()
        }

        override fun onChildViewAttachedToWindow(view: View) {
            installHandle(view)
        }

        override fun onChildViewDetachedFromWindow(view: View) = Unit

        private fun installHandle(itemView: View) {
            val handle = itemView.findViewById<View>(handleViewId) ?: return
            if (!installed.add(handle)) return
            handle.setOnTouchListener { _, event ->
                if (event.actionMasked != MotionEvent.ACTION_DOWN || !isEnabled) {
                    return@setOnTouchListener false
                }
                val holder = recyclerView.findContainingViewHolder(handle)
                if (holder == null || holder.bindingAdapterPosition == RecyclerView.NO_POSITION) {
                    return@setOnTouchListener false
                }
                helper.startDrag(holder)
                // Consume the DOWN so the item's own tap does not also fire; RecyclerView's
                // ItemTouchHelper still receives the following MOVE events at its level.
                true
            }
        }
    }
}
