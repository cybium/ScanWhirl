package com.scanwhirl.app.ui.kit

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import com.scanwhirl.app.R

/**
 * The appearance sample is a drawn fictional document, not a capture, bitmap,
 * or file read. Paper is neutral; only the platen, guides and trim are themed.
 * The same artwork therefore demonstrates both light and dark chrome without
 * implying that a palette recolors a person's document.
 */
class SwThemeProofView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG)
    private val faultlineArt = if (SwThemeDef.current(context) == SwThemeDef.FAULTLINE) {
        context.getDrawable(R.drawable.ill_proofline_faultline)?.mutate()
    } else null
    private val platen = SwStyle.color(context, R.color.tok_canvas)
    private val outline = SwStyle.color(context, R.color.tok_boundary)
    private val accent = SwStyle.color(context, R.color.tok_accent)
    private val deck = SwStyle.color(context, R.color.tok_surface)
    private val darkInk = SwStyle.color(context, R.color.tok_on_paper)
    private val paper = Color.rgb(252, 248, 239)
    private val rules = Color.rgb(181, 171, 157)

    init {
        // The adjacent real text label supplies the description. This art is not a control.
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 1f || h <= 1f) return
        val dp = resources.displayMetrics.density
        val edge = 1f * dp
        val corner = 18f * dp
        ink.style = Paint.Style.FILL
        ink.color = outline
        canvas.drawRoundRect(0f, 0f, w, h, corner, corner, ink)
        ink.color = platen
        canvas.drawRoundRect(edge, edge, w - edge, h - edge, corner - edge, corner - edge, ink)

        // A fictional paper panel only. The editor uses a plain contrasting matte.
        faultlineArt?.let { art ->
            val aw = (w - 2 * edge).toInt().coerceAtMost(((h - 2 * edge) * 280f / 110f).toInt())
            if (aw > 0) {
                val ah = (aw * 110f / 280f).toInt()
                val x = (width - aw) / 2
                val y = (height - ah) / 2
                art.setBounds(x, y, x + aw, y + ah)
                art.draw(canvas)
                return
            }
        }

        val stockW = (h * 0.69f).coerceAtMost(w * 0.51f)
        val stockH = h * 0.75f
        val x = w * 0.5f - stockW * 0.5f
        val y = (h - stockH) * 0.5f
        val right = x + stockW
        val bottom = y + stockH
        val bleed = 5f * dp
        val mark = 12f * dp

        // Unlike the old faux controls, the registration geometry has no
        // words and remains entirely outside the sample paper.
        ink.color = accent
        ink.strokeWidth = 1.5f * dp
        canvas.drawLine(x - mark - bleed, y - bleed, x - bleed, y - bleed, ink)
        canvas.drawLine(x - bleed, y - bleed, x - bleed, y + mark - bleed, ink)
        canvas.drawLine(right + bleed, y - bleed, right + mark + bleed, y - bleed, ink)
        canvas.drawLine(right + bleed, y - bleed, right + bleed, y + mark - bleed, ink)
        canvas.drawLine(x - mark - bleed, bottom + bleed, x - bleed, bottom + bleed, ink)
        canvas.drawLine(x - bleed, bottom + bleed, x - bleed, bottom - mark + bleed, ink)
        canvas.drawLine(right + bleed, bottom + bleed, right + mark + bleed, bottom + bleed, ink)
        canvas.drawLine(right + bleed, bottom + bleed, right + bleed, bottom - mark + bleed, ink)
        // Side registration avoids unnecessary decoration in the narrow case.
        if (x > 37f * dp) {
            ink.color = outline
            ink.strokeWidth = dp
            for (i in 0..4) {
                val tickY = h * (0.32f + i * 0.09f)
                val tick = (if (i == 2) 13f else 7f) * dp
                canvas.drawLine(16f * dp, tickY, 16f * dp + tick, tickY, ink)
                canvas.drawLine(w - 16f * dp - tick, tickY, w - 16f * dp, tickY, ink)
            }
        }

        ink.color = deck
        canvas.drawRoundRect(x + 3f * dp, y + 3f * dp, right + 3f * dp, bottom + 3f * dp,
            3f * dp, 3f * dp, ink)
        ink.color = paper
        canvas.drawRoundRect(x, y, right, bottom, 2f * dp, 2f * dp, ink)

        val leftLine = x + stockW * 0.14f
        val lineW = stockW * 0.72f
        ink.color = darkInk
        canvas.drawRoundRect(leftLine, y + stockH * 0.15f, leftLine + lineW * 0.59f,
            y + stockH * 0.205f, 1.5f * dp, 1.5f * dp, ink)
        ink.color = rules
        canvas.drawRect(leftLine, y + stockH * 0.27f, leftLine + lineW, y + stockH * 0.282f, ink)
        canvas.drawRect(leftLine, y + stockH * 0.32f, leftLine + lineW * 0.72f, y + stockH * 0.332f, ink)
        for (i in 0..3) {
            val ruleY = y + stockH * (0.45f + 0.105f * i)
            // Printed ruled grid, fixed across every appearance choice.
            canvas.drawRect(leftLine, ruleY, leftLine + lineW, ruleY + edge, ink)
        }
        canvas.drawRect(leftLine + lineW * 0.64f, y + stockH * 0.45f,
            leftLine + lineW * 0.64f + edge, y + stockH * 0.765f, ink)
        ink.color = darkInk
        canvas.drawRect(leftLine, y + stockH * 0.85f, leftLine + lineW * 0.26f,
            y + stockH * 0.867f, ink)
    }

    /** Decorative settle only: the new theme and all controls have already been committed. */
    internal fun settleAfterApply() {
        if (!SwMotion.enabled(context)) return
        animate().cancel()
        alpha = 0.82f
        animate().alpha(1f)
            .setDuration(SwMotion.duration(context, SwMotion.MEDIUM))
            .setInterpolator(SwMotion.standard())
            .start()
    }

    override fun onDetachedFromWindow() {
        animate().cancel()
        alpha = 1f
        super.onDetachedFromWindow()
    }
}

/** A silent, actual three-role color sample. Palette selection belongs to the parent row. */
class SwThemeSwatchView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val accent = SwStyle.color(context, R.color.tok_accent)
    private val canvasRole = SwStyle.color(context, R.color.tok_canvas)
    private val surface = SwStyle.color(context, R.color.tok_surface)
    private val boundary = SwStyle.color(context, R.color.tok_boundary)

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 1f || h <= 1f) return
        val radius = 5f * resources.displayMetrics.density
        val gap = 2f * resources.displayMetrics.density
        val first = w * 0.41f
        val second = w * 0.72f
        paint.color = accent
        canvas.drawRoundRect(0f, 0f, first - gap, h, radius, radius, paint)
        paint.color = canvasRole
        canvas.drawRoundRect(first, 0f, second - gap, h, radius, radius, paint)
        paint.color = boundary
        canvas.drawRoundRect(second, 0f, w, h, radius, radius, paint)
        paint.color = surface
        canvas.drawRoundRect(second + 1f, 1f, w - 1f, h - 1f,
            (radius - 1f).coerceAtLeast(0f), (radius - 1f).coerceAtLeast(0f), paint)
    }
}
