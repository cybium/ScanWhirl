package com.scanwhirl.app.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.util.LruCache
import android.util.TypedValue
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.appcompat.widget.AppCompatImageView
import com.scanwhirl.app.R
import com.scanwhirl.app.ui.kit.SwStyle
import java.text.NumberFormat

/**
 * The PDF's page index, not a second viewer. Page numbers are available as soon as
 * the index opens. Only visible cells request real miniature renders, one at a time.
 * All ownership is scoped to the Reader; no image or page number is persisted.
 */
internal class ReaderPageDeck(
    private val strip: HorizontalScrollView,
    private val row: LinearLayout,
    private val canvasColor: Int,
    private val requestThumbnail: (Int, (Bitmap?) -> Unit) -> Unit,
    private val onChoosePage: (Int) -> Unit,
    private val mayShowPages: () -> Boolean,
) {
    private val context = strip.context
    private val tileWidth = SwStyle.dp(context, 62f)
    private val tileHeight = SwStyle.dp(context, 72f)
    private val gap = SwStyle.dp(context, 6f)
    private val tiles = mutableListOf<PageTile>()
    private val mounted = mutableSetOf<Int>()
    private val unavailable = mutableSetOf<Int>()
    private val cache = LruCache<Int, Bitmap>(12)
    private val numbers = NumberFormat.getIntegerInstance(context.resources.configuration.locales[0])
        .apply { isGroupingUsed = false }
    private var current = -1
    private var opening = false
    private var busy = false
    private var epoch = 0
    private var disposed = false

    init {
        strip.setOnScrollChangeListener { _, _, _, _, _ -> serviceVisible() }
        strip.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> serviceVisible() }
    }

    fun toggle(pageCount: Int, at: Int) {
        if (disposed || pageCount <= 0 || !mayShowPages()) return
        if (strip.visibility == View.VISIBLE) {
            strip.visibility = View.GONE
            epoch++
            clearMounted()
            cache.evictAll()
            unavailable.clear()
            return
        }
        if (tiles.isEmpty()) {
            for (index in 0 until pageCount) {
                val tile = PageTile(context, numbers.format(index + 1), canvasColor).apply {
                    contentDescription = context.getString(R.string.page_indicator, index + 1, pageCount)
                    setOnClickListener { onChoosePage(index) }
                }
                tiles += tile
                row.addView(tile, LinearLayout.LayoutParams(tileWidth, tileHeight).apply {
                    if (index + 1 < pageCount) marginEnd = gap
                })
            }
        }
        opening = true
        strip.visibility = View.VISIBLE
        markCurrent(at)
        strip.post { serviceVisible() }
    }

    fun markCurrent(index: Int) {
        if (disposed || index < 0) return
        if (index != current) {
            tiles.getOrNull(current)?.setCurrent(false)
            current = index
            if (strip.visibility == View.VISIBLE) reveal(index)
        }
        tiles.getOrNull(index)?.setCurrent(true)
        serviceVisible()
    }

    private fun reveal(index: Int) {
        val tile = tiles.getOrNull(index) ?: return
        if (strip.width <= 0 || tile.width <= 0) return
        val start = strip.scrollX
        val end = start + strip.width
        val x = when {
            tile.left < start -> tile.left - gap
            tile.right > end -> tile.right - strip.width + gap
            else -> return
        }
        strip.scrollTo(x.coerceAtLeast(0), 0)
    }

    private fun serviceVisible() {
        if (disposed || busy || strip.visibility != View.VISIBLE ||
            strip.width <= 0 || row.width <= 0 || tiles.isEmpty()
        ) return
        if (!mayShowPages()) return
        if (opening) {
            opening = false
            reveal(current)
            if (busy) return
        }
        val start = strip.scrollX
        val end = start + strip.width
        val readingStart = if (row.layoutDirection == View.LAYOUT_DIRECTION_RTL) {
            row.width - end - row.paddingRight
        } else {
            start - row.paddingLeft
        }
        val step = (tileWidth + gap).coerceAtLeast(1)
        val first = (readingStart / step - 1).coerceIn(0, tiles.lastIndex)
        val last = (first + strip.width / step + 3).coerceAtMost(tiles.lastIndex)
        val visible = (first..last).filter { tiles[it].right > start && tiles[it].left < end }
        val retain = mounted.intersect(visible.toSet())
        for (index in mounted - retain) tiles[index].setImageDrawable(null)
        mounted.retainAll(retain)
        for (index in visible) {
            if (index in mounted) continue
            val bitmap = cache.get(index) ?: continue
            tiles[index].setImageBitmap(bitmap)
            mounted += index
        }
        val chosen = visible.firstOrNull { it == current && it !in mounted && it !in unavailable }
            ?: visible.firstOrNull { it !in mounted && it !in unavailable }
            ?: return
        val requestedEpoch = epoch
        busy = true
        requestThumbnail(chosen) { bitmap ->
            busy = false
            if (disposed || requestedEpoch != epoch || strip.visibility != View.VISIBLE) {
                bitmap?.recycle()
            } else if (bitmap == null) {
                unavailable += chosen
            } else {
                cache.put(chosen, bitmap)
            }
            serviceVisible()
        }
    }

    private fun clearMounted() {
        for (index in mounted) tiles[index].setImageDrawable(null)
        mounted.clear()
    }

    fun dispose() {
        if (disposed) return
        disposed = true
        epoch++
        clearMounted()
        cache.evictAll()
        unavailable.clear()
        row.removeAllViews()
        tiles.clear()
    }

    private class PageTile(context: Context, private val number: String, private val bg: Int) :
        AppCompatImageView(context) {
        private val edge = SwStyle.color(context, R.color.sw_cc_page_edge)
        private val text = SwStyle.color(context, R.color.tok_text)
        private val accent = SwStyle.color(context, R.color.tok_accent)
        private val fill = SwStyle.color(context, R.color.tok_accent_soft)
        private val thin = SwStyle.dp(context, 1f).toFloat().coerceAtLeast(1f)
        private val outline = SwStyle.dp(context, 2f).toFloat().coerceAtLeast(thin)
        private val radius = SwStyle.dp(context, 8f).toFloat()
        private val captionHeight = SwStyle.dp(context, 23f)
        private val brush = Paint(Paint.ANTI_ALIAS_FLAG)
        private val caption = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            textSize = TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_SP, 12f, context.resources.displayMetrics
            )
            textAlign = Paint.Align.CENTER
        }

        init {
            scaleType = ImageView.ScaleType.FIT_CENTER
            val gutter = SwStyle.dp(context, 5f)
            setPadding(gutter, gutter, gutter, captionHeight)
            isFocusable = true
            isClickable = true
            SwStyle.asButton(this)
            foreground = SwStyle.pressRipple(context, 8f)
            setOnFocusChangeListener { _, _ -> invalidate() }
        }

        fun setCurrent(selected: Boolean) {
            if (isSelected == selected) return
            isSelected = selected
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            if (width <= 0 || height <= 0) return
            val weight = if (isSelected) outline else thin
            val inset = weight / 2f
            brush.style = Paint.Style.FILL
            brush.color = if (isSelected) fill else bg
            canvas.drawRoundRect(inset, inset, width - inset, height - inset, radius, radius, brush)
            super.onDraw(canvas)
            brush.style = Paint.Style.STROKE
            brush.strokeWidth = weight
            brush.color = if (isSelected) accent else edge
            canvas.drawRoundRect(inset, inset, width - inset, height - inset, radius, radius, brush)
            caption.color = text
            val middle = height - captionHeight / 2f
            canvas.drawText(number, width / 2f, middle - (caption.ascent() + caption.descent()) / 2f, caption)
            if (isSelected) {
                // A real shape marks the current page, not just a colored border/fill.
                // Its small caption-gutter position never touches the thumbnail or numeral.
                val start = SwStyle.dp(context, 12f).toFloat()
                val x = if (layoutDirection == View.LAYOUT_DIRECTION_RTL) width - start else start
                val step = SwStyle.dp(context, 3f).toFloat()
                brush.color = text
                brush.strokeWidth = outline
                brush.strokeCap = Paint.Cap.ROUND
                canvas.drawLine(x - step, middle, x, middle + step, brush)
                canvas.drawLine(x, middle + step, x + step * 1.35f, middle - step, brush)
                brush.strokeCap = Paint.Cap.BUTT
            }
            if (isFocused) {
                // An inset focus ring is independent of the outer current-page outline.
                val inner = SwStyle.dp(context, 3f).toFloat()
                brush.color = text
                brush.strokeWidth = thin
                canvas.drawRoundRect(inner, inner, width - inner, height - inner, radius, radius, brush)
            }
        }
    }

    companion object {
        internal const val THUMB_LIMIT = 144
    }
}
