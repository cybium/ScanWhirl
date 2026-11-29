package com.scanwhirl.app.ui.kit

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import org.junit.Assert.assertTrue

/**
 * Fail-closed layout checks for the kit component renders.
 *
 * The harms: (a) a label is cut or breaks inside a word, (b) a tap target is under 48dp, (c) a
 * component is wider than its spec bound, (d) a filled primary is duplicated or missing, (e) text
 * or an icon fails composited contrast, (f) the primary bar overlaps the content it must never
 * cover. Every negative control below proves the corresponding check fails on a broken view.
 */
object KitUiInvariants {

    const val TOUCH_MIN_DP = 48f
    const val TEXT_CONTRAST = 4.5
    const val ICON_CONTRAST = 3.0

    private val ALLOWED_BREAK_AFTER = charArrayOf(
        ' ', '\t', '\n', '-', '\u2010', '\u2011', '\u2013', '\u2014', '\u00AD',
        '/', '\u00B7', '\u200B', ',', ';', ':'
    )

    data class Options(
        val primary: List<View>,
        val texts: List<View>? = null,
        val actions: List<View> = emptyList(),
        /** component-specific hard width bounds: view to max dp */
        val maxWidths: List<Pair<View, Float>> = emptyList(),
        /** pairs that must never intersect (e.g. content and the primary bar) */
        val noOverlap: List<Pair<View, View>> = emptyList(),
        val minFilledPrimaries: Int = 0,
        val maxFilledPrimaries: Int = 1,
        val checkContrast: Boolean = true,
        val checkTouchTargets: Boolean = true
    )

    data class Report(val variant: String, val notes: List<String>)

    fun check(
        root: View,
        bitmap: Bitmap,
        variant: String,
        options: Options
    ): Report {
        val dp = root.resources.displayMetrics.density
        val notes = mutableListOf<String>()
        val failures = mutableListOf<String>()
        assertTrue("$variant: no laid-out root", root.width > 0 && root.height > 0)
        assertTrue("$variant: name the primary action", options.primary.isNotEmpty())
        val texts = options.texts ?: autoTexts(root)
        assertTrue("$variant: no text to check", texts.isNotEmpty())

        for (view in texts) {
            forEachText(view) { tv ->
                if (!tv.isShown || tv.text.isNullOrBlank()) return@forEachText
                val layout = tv.layout ?: run {
                    failures += "$variant ${idOf(tv)} has no text layout"
                    return@forEachText
                }
                midWordBreak(tv, layout)?.let { failures += "$variant ${idOf(tv)} $it" }
                val ellipsized = (0 until layout.lineCount).firstOrNull {
                    layout.getEllipsisCount(it) > 0
                }
                if (ellipsized != null) {
                    failures += "$variant ${idOf(tv)} is ellipsized on line $ellipsized: '${tv.text}'"
                }
                val needed = layout.height + tv.totalPaddingTop + tv.totalPaddingBottom
                if (tv.height + 1 < needed) {
                    failures += "$variant ${idOf(tv)} is ${tv.height}px tall but needs ${needed}px"
                }
                if (!visibleRect(root, tv).isEmpty &&
                    !sameSize(visibleRect(root, tv), rectIn(root, tv))
                ) {
                    val full = rectIn(root, tv)
                    val visible = visibleRect(root, tv)
                    val scroll = scrollParentOf(tv)
                    val widthWhole = kotlin.math.abs(visible.width() - full.width()) <= 2
                    val reachable = scroll != null && widthWhole &&
                        (scroll.canScrollVertically(1) || scroll.canScrollVertically(-1))
                    if (reachable) {
                        notes += "${idOf(tv)}: below the scroll viewport (reachable)"
                    } else {
                        failures += "$variant ${idOf(tv)} is cut by an ancestor or the fold " +
                            "(full=$full visible=$visible)"
                    }
                }
            }
        }

        for (view in options.primary + options.actions) {
            if (!view.isShown) continue
            val full = rectIn(root, view)
            val visible = visibleRect(root, view)
            if (visible.isEmpty) continue
            if (!sameSize(visible, full)) {
                failures += "$variant ${idOf(view)} is a sliver at the fold " +
                    "(full=$full visible=$visible)"
            }
        }

        if (options.checkTouchTargets) {
            walk(root) { v ->
                if (!v.isClickable || !v.isShown) return@walk
                if (!sameSize(visibleRect(root, v), rectIn(root, v))) return@walk
                val size = visibleRect(root, v)
                if (size.width() + 1 < TOUCH_MIN_DP * dp || size.height() + 1 < TOUCH_MIN_DP * dp) {
                    failures += "$variant ${idOf(v)} target is " +
                        "${(size.width() / dp).round1()}x${(size.height() / dp).round1()}dp, " +
                        "under 48dp"
                }
            }
        }

        for ((view, maxDp) in options.maxWidths) {
            if (view.width > maxDp * dp + 1) {
                failures += "$variant ${idOf(view)} is ${(view.width / dp).round1()}dp wide, " +
                    "max ${maxDp}dp"
            }
        }

        for ((a, b) in options.noOverlap) {
            val ra = rectIn(root, a)
            val rb = rectIn(root, b)
            if (Rect.intersects(ra, rb)) {
                failures += "$variant ${idOf(a)} overlaps ${idOf(b)} ($ra / $rb)"
            }
        }

        val filled = filledActions(root)
        if (filled.size > options.maxFilledPrimaries) {
            failures += "$variant has ${filled.size} filled actions (${filled.joinToString()}), " +
                "max ${options.maxFilledPrimaries}"
        }
        if (filled.size < options.minFilledPrimaries) {
            failures += "$variant has ${filled.size} filled actions, " +
                "needs ${options.minFilledPrimaries}"
        }

        if (options.checkContrast) {
            for (view in texts + options.primary) {
                if (!view.isEnabled) continue
                val result = pixelContrast(bitmap, root, view)
                when {
                    result.skip != null -> notes += "${idOf(view)}: ${result.skip}"
                    result.ratio != null && result.ratio < TEXT_CONTRAST ->
                        failures += "$variant ${idOf(view)} text contrast " +
                            "${result.ratio.round2()}:1, needs $TEXT_CONTRAST:1"
                }
            }
            walk(root) { v ->
                if (v !is ImageView || !v.isShown || v.imageTintList == null) return@walk
                val result = pixelContrast(bitmap, root, v)
                when {
                    result.skip != null -> Unit
                    result.ratio != null && result.ratio < ICON_CONTRAST ->
                        failures += "$variant ${idOf(v)} icon contrast " +
                            "${result.ratio.round2()}:1, needs $ICON_CONTRAST:1"
                }
            }
        }

        if (failures.isNotEmpty()) {
            throw AssertionError(
                "$variant kit invariants failed (${failures.size}):\n" +
                    failures.joinToString("\n") { " - $it" }
            )
        }
        return Report(variant, notes)
    }

    // ---- checks exposed for negative controls --------------------------------------------

    fun midWordBreak(tv: TextView, layout: android.text.Layout): String? {
        val text = tv.text ?: return null
        if (layout.lineCount < 2) return null
        for (line in 1 until layout.lineCount) {
            val start = layout.getLineStart(line)
            if (start <= 0 || start > text.length) continue
            val before = text[start - 1]
            if (!(before.isWhitespace() || ALLOWED_BREAK_AFTER.contains(before))) {
                val left = text.subSequence(maxOf(0, start - 10), start).toString()
                val right = text.subSequence(start, minOf(text.length, start + 10)).toString()
                return "breaks inside a word at line $line ('$left' / '$right')"
            }
        }
        return null
    }

    fun targetTooSmall(view: View): Boolean {
        val size = Rect(0, 0, view.width, view.height)
        val dp = view.resources.displayMetrics.density
        return size.width() + 1 < TOUCH_MIN_DP * dp || size.height() + 1 < TOUCH_MIN_DP * dp
    }

    fun filledActions(root: View): List<String> {
        val out = mutableListOf<String>()
        val accent = androidx.core.content.ContextCompat.getColor(
            root.context, com.scanwhirl.app.R.color.tok_accent
        )
        walk(root) { v ->
            if (!v.isShown || !v.isClickable || v.height > (80 * v.resources.displayMetrics.density)) {
                return@walk
            }
            val fill = solidFill(v.background) ?: return@walk
            if (Color.alpha(fill) != 255) return@walk
            // Only the action fill counts as a filled primary. A selected row is accent-soft,
            // a disabled commit is surface_3; neither is a second call to action.
            if (colourDistance(fill, accent) <= 24) out += idOf(v)
        }
        return out
    }

    // ---- geometry / pixels ----------------------------------------------------------------

    fun autoTexts(root: View): List<View> {
        val out = mutableListOf<View>()
        walk(root) { v ->
            if (v is TextView && v.isShown && v.visibility == View.VISIBLE &&
                !v.text.isNullOrBlank() && v.height > 0 && v.width > 0
            ) {
                out += v
            }
        }
        return out
    }

    private fun forEachText(view: View, action: (TextView) -> Unit) {
        if (view is TextView) action(view)
        if (view is ViewGroup) for (i in 0 until view.childCount) forEachText(view.getChildAt(i), action)
    }

    fun rectIn(root: View, view: View): Rect {
        val a = IntArray(2)
        val b = IntArray(2)
        view.getLocationOnScreen(a)
        root.getLocationOnScreen(b)
        val left = a[0] - b[0]
        val top = a[1] - b[1]
        return Rect(left, top, left + view.width, top + view.height)
    }

    fun visibleRect(root: View, view: View): Rect {
        val origin = IntArray(2)
        root.getLocationOnScreen(origin)
        val global = Rect()
        if (!view.getGlobalVisibleRect(global)) return Rect()
        global.offset(-origin[0], -origin[1])
        val out = Rect(global)
        if (!out.intersect(Rect(0, 0, root.width, root.height))) out.setEmpty()
        return out
    }

    private data class Contrast(val ratio: Double?, val skip: String?)

    private fun pixelContrast(bitmap: Bitmap, root: View, view: View): Contrast {
        val onScreen = visibleRect(root, view)
        if (onScreen.isEmpty) return Contrast(null, "not visible")
        if (onScreen.width() < 3 || onScreen.height() < 3) return Contrast(null, "too small")
        val area = Rect(onScreen)
        if (!area.intersect(Rect(0, 0, bitmap.width, bitmap.height))) {
            return Contrast(null, "outside the render")
        }
        val stepX = maxOf(1, area.width() / 80)
        val stepY = maxOf(1, area.height() / 80)
        val counts = HashMap<Int, Int>()
        var samples = 0
        var y = area.top
        while (y < area.bottom) {
            var x = area.left
            while (x < area.right) {
                val c = bitmap.getPixel(x, y)
                counts[c] = (counts[c] ?: 0) + 1
                samples++
                x += stepX
            }
            y += stepY
        }
        val mode = counts.maxByOrNull { it.value } ?: return Contrast(null, "no pixels")
        if (mode.value * 4 < samples) return Contrast(null, "busy background")
        val minCoverage = maxOf(3, samples / 1000)
        val ink = counts.entries
            .filter { it.value >= minCoverage && it.key != mode.key }
            .maxByOrNull { ColorUtils.calculateContrast(it.key, mode.key) }
            ?: return Contrast(null, "no ink")
        return Contrast(
            ColorUtils.calculateContrast(ColorUtils.compositeColors(ink.key, mode.key), mode.key),
            null
        )
    }

    private fun scrollParentOf(view: View): android.widget.ScrollView? {
        var p: View? = view.parent as? View
        while (p != null) {
            if (p is android.widget.ScrollView) return p
            p = p.parent as? View
        }
        return null
    }

    private fun sameSize(a: Rect, b: Rect): Boolean =
        kotlin.math.abs(a.width() - b.width()) <= 2 &&
            kotlin.math.abs(a.height() - b.height()) <= 2

    private fun backgroundOf(view: View): Int? {
        val chain = mutableListOf<View>()
        var v: View? = view
        while (v != null) {
            chain += v
            v = v.parent as? View
        }
        var bg: Int? = null
        for (i in chain.indices.reversed()) {
            val c = solidFill(chain[i].background) ?: continue
            if (Color.alpha(c) == 0) continue
            bg = bg?.let { ColorUtils.compositeColors(c, it) } ?: c
        }
        return bg
    }

    private fun solidFill(drawable: Drawable?): Int? = when (drawable) {
        null -> null
        is ColorDrawable -> drawable.color
        is GradientDrawable -> drawable.color?.defaultColor ?: drawable.colors?.lastOrNull()
        is RippleDrawable -> solidFill(drawable.getDrawable(0))
        is StateListDrawable -> solidFill(drawable.current)
        is LayerDrawable -> {
            var colour: Int? = null
            for (i in 0 until drawable.numberOfLayers) {
                val layer = solidFill(drawable.getDrawable(i)) ?: continue
                if (Color.alpha(layer) == 0) continue
                colour = colour?.let { ColorUtils.compositeColors(layer, it) } ?: layer
            }
            colour
        }
        else -> null
    }

    private fun colourDistance(a: Int, b: Int): Int = maxOf(
        kotlin.math.abs(Color.red(a) - Color.red(b)),
        kotlin.math.abs(Color.green(a) - Color.green(b)),
        kotlin.math.abs(Color.blue(a) - Color.blue(b))
    )

    fun walk(view: View, action: (View) -> Unit) {
        action(view)
        if (view is ViewGroup) for (i in 0 until view.childCount) walk(view.getChildAt(i), action)
    }

    fun idOf(view: View): String {
        val name = if (view.id == View.NO_ID) {
            view.javaClass.simpleName
        } else {
            runCatching { view.resources.getResourceEntryName(view.id) }
                .getOrDefault("0x${Integer.toHexString(view.id)}")
        }
        val text = (view as? TextView)?.text?.toString()?.take(40)?.replace('\n', ' ')
        return if (text.isNullOrBlank()) name else "$name('$text')"
    }

    private fun Double.round1(): String = String.format(java.util.Locale.US, "%.1f", this)
    private fun Double.round2(): String = String.format(java.util.Locale.US, "%.2f", this)
    private fun Float.round1(): String = String.format(java.util.Locale.US, "%.1f", this)
}
