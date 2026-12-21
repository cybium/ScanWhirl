package com.scanwhirl.app.ui.kit

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import androidx.annotation.ColorInt
import com.scanwhirl.app.R

/**
 * Two registration corners in the matte outside a fitted page. The host supplies the actual
 * rendered paper and visible viewport in the same local pixel coordinates. It owns spacing,
 * transformations, touch targets and privacy; this primitive never looks at the paper itself.
 */
internal class ProoflineFrame(
    context: Context,
    @ColorInt ink: Int = SwStyle.color(context, R.color.tok_accent)
) {
    private val px = context.resources.displayMetrics.density
    private val gap = 3f * px
    private val line = 1.5f * px
    private val corner = 12f * px
    private val brush = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ink
        style = Paint.Style.STROKE
        strokeWidth = line
        strokeCap = Paint.Cap.ROUND
    }

    /** Intentionally clean at fit-to-edge, at zoom, or when bounds are not known. */
    fun draw(canvas: Canvas, paper: RectF, viewport: RectF) {
        if (paper.isEmpty || viewport.isEmpty || !viewport.contains(paper)) return
        val left = paper.left - gap
        val top = paper.top - gap
        val right = paper.right + gap
        val bottom = paper.bottom + gap
        val halfStroke = line / 2f
        if (!(left - halfStroke >= viewport.left && top - halfStroke >= viewport.top &&
                right + halfStroke <= viewport.right && bottom + halfStroke <= viewport.bottom)
        ) return
        if (paper.width() < corner * 2f || paper.height() < corner * 2f) return

        canvas.drawLine(left, top, left + corner, top, brush)
        canvas.drawLine(left, top, left, top + corner, brush)
        canvas.drawLine(right, bottom, right - corner, bottom, brush)
        canvas.drawLine(right, bottom, right, bottom - corner, brush)
    }
}
