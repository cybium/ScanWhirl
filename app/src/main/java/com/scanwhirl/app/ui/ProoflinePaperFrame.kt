package com.scanwhirl.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import com.scanwhirl.app.R
import com.scanwhirl.app.ui.kit.SwStyle

/**
 * Proofline's working paper stage. Registration marks live in the existing 6dp+ gutters;
 * they never depend on the image, XML rounding, a capture or a second bitmap pass.
 */
internal class ProoflinePaperFrame(context: Context) : Drawable() {
    private val density = context.resources.displayMetrics.density
    private val field = SwStyle.color(context, R.color.sw_cc_canvas)
    private val boundary = SwStyle.color(context, R.color.tok_boundary)
    private val accent = SwStyle.color(context, R.color.tok_accent)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var frameAlpha = 255

    override fun draw(canvas: Canvas) {
        val b = bounds
        val left = b.left.toFloat()
        val top = b.top.toFloat()
        val right = b.right.toFloat()
        val bottom = b.bottom.toFloat()
        paint.style = Paint.Style.FILL
        paint.color = field
        paint.alpha = frameAlpha * Color.alpha(field) / 255
        canvas.drawRect(left, top, right, bottom, paint)
        // The mark's short axis is at 2dp; a 1.5dp stroke still fits entirely outside paper.
        val inset = 2f * density
        val reach = 10f * density
        if (b.width() <= 2 * (inset + reach) || b.height() <= 2 * (inset + reach)) return
        val x1 = left + inset
        val x2 = right - inset
        val y1 = top + inset
        val y2 = bottom - inset
        paint.strokeWidth = 1f * density
        paint.color = boundary
        paint.alpha = frameAlpha * Color.alpha(boundary) / 255
        canvas.drawLine(x1 + reach, y1, x2 - reach, y1, paint)
        canvas.drawLine(x1 + reach, y2, x2 - reach, y2, paint)

        paint.strokeWidth = 1.5f * density
        paint.color = accent
        paint.alpha = frameAlpha * Color.alpha(accent) / 255
        canvas.drawLine(x1, y1, x1 + reach, y1, paint)
        canvas.drawLine(x1, y1, x1, y1 + reach, paint)
        canvas.drawLine(x2, y1, x2 - reach, y1, paint)
        canvas.drawLine(x2, y1, x2, y1 + reach, paint)
        canvas.drawLine(x1, y2, x1 + reach, y2, paint)
        canvas.drawLine(x1, y2, x1, y2 - reach, paint)
        canvas.drawLine(x2, y2, x2 - reach, y2, paint)
        canvas.drawLine(x2, y2, x2, y2 - reach, paint)
    }

    override fun setAlpha(alpha: Int) {
        frameAlpha = alpha.coerceIn(0, 255)
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Opacity is not inspected by the renderer on current Android.")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
