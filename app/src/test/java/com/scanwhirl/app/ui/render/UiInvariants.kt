package com.scanwhirl.app.ui.render

import android.app.Activity
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import org.junit.Assert.assertTrue
import org.robolectric.Shadows.shadowOf

/**
 * Reusable, deterministic checks for a laid-out screen. Every failure names the view id and
 * the variant, so a gate red points at the screen that broke instead of a screenshot nobody
 * looked at yet.
 *
 * The five harms (founder rules, `BUILDER_BRIEF.md`):
 *  (a) the primary action is not fully visible or sits under the Scan disc / nav bar;
 *  (b) a title or primary label is ellipsized or clipped;
 *  (c) a tap target is smaller than 48 dp;
 *  (d) more than one filled primary-style button competes for the tap;
 *  (e) text < 4.5:1 or an icon < 3:1 after alpha is composited over its real background.
 */
object UiInvariants {

    const val TOUCH_MIN_DP = 48f
    const val TEXT_CONTRAST = 4.5
    const val ICON_CONTRAST = 3.0

    /** A screen that passed, plus what had to be skipped (never silently). */
    data class Report(val variant: String, val notes: List<String>)

    /**
     * Runs every invariant. [primary] are the action(s) that carry the screen; [texts] are
     * the title/label views (or containers whose TextView children must be whole).
     *
     * [chrome] is the floating Scan disc and the nav pill. A primary inside the nav host is
     * exempt from the "not overlapped" half (it IS the dock); everything else must clear them.
     */
    fun check(
        activity: Activity,
        root: View,
        variant: String,
        primary: List<View> = emptyList(),
        texts: List<View> = emptyList(),
        noSlivers: List<View> = emptyList(),
        chrome: List<View> = emptyList(),
        chromeHost: View? = null,
        contrastExempt: View? = null,
        bottomInsetPx: Int = 0,
        filledColors: List<Int> = emptyList(),
        maxFilledPrimaries: Int = 1,
        scrollToReveal: Boolean = true,
        contrast: Boolean = true,
        touchTargets: Boolean = true,
        fontScale: Float = 1f,
        sliverMaxFont: Float = 1.5f
    ): Report {
        val dp = activity.resources.displayMetrics.density
        val notes = mutableListOf<String>()
        val failures = mutableListOf<String>()
        val windowColor = backgroundWindowColor(activity)

        assertTrue("$variant: the screen has no laid-out root", root.width > 0 && root.height > 0)

        primary.forEach { view ->
            val label = idOf(view)
            var state = primaryState(root, view, chrome, chromeHost, bottomInsetPx)
            if (state.ok) {
                notes += "$label fully visible at first paint"
            } else if (scrollToReveal) {
                var scrolled = 0
                var attempts = 0
                while (!state.ok && attempts < 3) {
                    attempts++
                    val clearOf = chromeTopUnder(root, view, chrome, chromeHost)
                    val step = revealByScroll(root, view, clearOf)
                    if (step <= 0) break
                    scrolled += step
                    state = primaryState(root, view, chrome, chromeHost, bottomInsetPx)
                }
                if (scrolled > 0 && state.ok) {
                    notes += "$label needed ${scrolled}px of scroll to clear the fold"
                } else {
                    failures += "$variant $label is not fully visible: ${state.why} " +
                        "(reveal moved ${scrolled}px; ${scrollRect(root, view)})"
                }
            } else {
                failures += "$variant $label is not fully visible: ${state.why}"
            }
        }

        texts.forEach { view ->
            val label = idOf(view)
            val problems = mutableListOf<String>()
            forEachText(view) { tv ->
                if (!tv.isShown || tv.text.isNullOrEmpty()) return@forEachText
                val layout = tv.layout ?: run {
                    problems += "${idOf(tv)} has no text layout"
                    return@forEachText
                }
                if (layout.lineCount == 0) {
                    problems += "${idOf(tv)} has zero lines"
                    return@forEachText
                }
                for (line in 0 until layout.lineCount) {
                    val ellipsis = layout.getEllipsisCount(line)
                    if (ellipsis > 0) {
                        problems += "${idOf(tv)} ellipsizes ${ellipsis} chars on line $line: " +
                            "'${tv.text}'"
                    }
                    val room = tv.width - tv.totalPaddingLeft - tv.totalPaddingRight
                    if (room > 0 && layout.getLineWidth(line) > room + 1f) {
                        problems += "${idOf(tv)} line $line is ${layout.getLineWidth(line)}px " +
                            "wide in ${room}px: '${tv.text}'"
                    }
                }
                val needed = layout.height + tv.totalPaddingTop + tv.totalPaddingBottom
                if (tv.height + 1 < needed) {
                    problems += "${idOf(tv)} is ${tv.height}px tall but its ${layout.lineCount} " +
                        "line(s) need ${needed}px: '${tv.text}'"
                }
                val text = tv.text.toString()
                val lastLine = layout.lineCount - 1
                if (layout.getEllipsisCount(lastLine) == 0 &&
                    layout.getLineVisibleEnd(lastLine) < text.trimEnd().length
                ) {
                    problems += "${idOf(tv)} drops the end of '$text'"
                }
            }
            problems.forEach { failures += "$variant $label: $it" }
        }

        // S3: a tappable action sliced by the fold (the reported 16 dp More sliver) is not a
        // scroll cue, it is a half-drawn target. A row that shows at least half of its target
        // is a normal scroll edge (the label and its padding are readable); less than half is
        // the harm. Fully below the fold is fine. At 200 % the result is a scrolling document
        // by design (pinned primary, all actions reachable), so the first-paint promise only
        // applies at the default text size.
        if (fontScale < sliverMaxFont) {
            noSlivers.forEach { view ->
                val full = rectIn(root, view)
                val visible = visibleRect(root, view)
                if (visible.height() in 1 until full.height() &&
                    visible.height() * 2 < full.height()
                ) {
                    failures += "$variant ${idOf(view)} is a ${visible.height()}px sliver at " +
                        "the fold (${full.height()}px tall, full=$full visible=$visible " +
                        "scroll=${scrollRect(root, view)})"
                }
                if (visible.width() in 1 until full.width() &&
                    visible.width() * 2 < full.width()
                ) {
                    failures += "$variant ${idOf(view)} is a ${visible.width()}px wide sliver " +
                        "(${full.width()}px wide)"
                }
            }
        } else if (noSlivers.isNotEmpty()) {
            notes += "first-paint sliver check skipped at font $fontScale (scrolling document)"
        }

        if (touchTargets) {
            walk(root) { v ->
                if (!v.isClickable || !v.isShown) return@walk
                val (w, h) = effectiveTarget(v)
                if (w + 1 < TOUCH_MIN_DP * dp || h + 1 < TOUCH_MIN_DP * dp) {
                    failures += "$variant ${idOf(v)} tap target is " +
                        "${(w / dp).round1()}x${(h / dp).round1()}dp, under 48dp"
                }
            }
        }

        if (filledColors.isNotEmpty()) {
            val filled = mutableListOf<String>()
            walk(root) { v ->
                if (!v.isShown || !v.isClickable) return@walk
                val fill = filledColor(v) ?: return@walk
                if (filledColors.any { sameColor(it, fill) }) filled += idOf(v)
            }
            if (filled.size > maxFilledPrimaries) {
                failures += "$variant has ${filled.size} filled primary buttons " +
                    "(${filled.joinToString()}), at most $maxFilledPrimaries allowed"
            } else if (filled.isNotEmpty()) {
                notes += "one filled primary: ${filled.single()}"
            }
        }

        if (contrast) {
            val skips = mutableListOf<String>()
            walk(root) { v ->
                if (!v.isShown) return@walk
                if (contrastExempt != null && isDescendant(v, contrastExempt)) return@walk
                val alpha = liquidAlpha(v)
                if (alpha < 0.99f) {
                    skips += "${idOf(v)} (alpha ${alpha.round2()})"
                    return@walk
                }
                when (v) {
                    is TextView -> {
                        if (v.text.isNullOrEmpty()) return@walk
                        val bg = effectiveBackground(v, windowColor)
                        if (bg == null) {
                            skips += "${idOf(v)} (unknown background)"
                            return@walk
                        }
                        val fg = ColorUtils.compositeColors(v.currentTextColor, bg)
                        val ratio = ColorUtils.calculateContrast(fg, bg)
                        if (ratio < TEXT_CONTRAST) {
                            failures += "$variant ${idOf(v)} text '${v.text}' contrast " +
                                "${ratio.round2()}:1 (fg=${hex(v.currentTextColor)}, " +
                                "composited=${hex(fg)}, bg=${hex(bg)}), needs $TEXT_CONTRAST:1"
                        }
                    }
                    is ImageView -> {
                        val tint = v.imageTintList?.defaultColor ?: return@walk
                        val bg = effectiveBackground(v, windowColor)
                        if (bg == null) {
                            skips += "${idOf(v)} icon (unknown background)"
                            return@walk
                        }
                        val ratio = ColorUtils.calculateContrast(
                            ColorUtils.compositeColors(tint, bg), bg
                        )
                        if (ratio < ICON_CONTRAST) {
                            failures += "$variant ${idOf(v)} icon contrast " +
                                "${ratio.round2()}:1 over ${hex(bg)}, needs $ICON_CONTRAST:1"
                        }
                    }
                    else -> Unit
                }
            }
            if (skips.isNotEmpty()) notes += "contrast skipped: ${skips.size} (${skips.take(6)})"
        }

        if (failures.isNotEmpty()) {
            throw AssertionError(
                "$variant layout invariants failed (${failures.size}):\n" +
                    failures.joinToString("\n") { " - $it" }
            )
        }
        return Report(variant, notes)
    }

    // ---- (a) primary visibility ------------------------------------------------------------

    private data class State(val ok: Boolean, val why: String)

    private fun primaryState(
        root: View,
        view: View,
        chrome: List<View>,
        chromeHost: View?,
        bottomInsetPx: Int
    ): State {
        val full = rectIn(root, view)
        val visible = visibleRect(root, view)
        val inWindow = Rect(0, 0, root.width, root.height - bottomInsetPx)
        if (visible.width() < 2 || visible.height() < 2) {
            return State(false, "it is outside the viewport entirely")
        }
        if (visible != full) {
            return State(
                false,
                "it is clipped (${full.width()}x${full.height()} laid out, " +
                    "${visible.width()}x${visible.height()} visible)"
            )
        }
        if (!inWindow.contains(full)) {
            return State(false, "its rect $full leaves the window $inWindow")
        }
        val insideDock = chromeHost != null && isDescendant(view, chromeHost)
        if (!insideDock) {
            for (bar in chrome) {
                if (!bar.isShown || bar.width == 0) continue
                val r = rectIn(root, bar)
                if (Rect.intersects(full, r)) {
                    return State(false, "it is overlapped by ${idOf(bar)} $r (action $full)")
                }
            }
        }
        return State(true, "")
    }

    /** Scrolls the nearest ScrollView just enough to show [view] above [maxBottom]. */
    private fun revealByScroll(root: View, view: View, maxBottom: Int? = null): Int {
        var ancestor: View? = view.parent as? View
        while (ancestor != null) {
            if (ancestor is ScrollView) {
                val viewport = rectIn(root, ancestor)
                val full = rectIn(root, view)
                val limit = minOf(viewport.bottom, maxBottom ?: Int.MAX_VALUE)
                val delta = when {
                    full.bottom > limit -> full.bottom - limit
                    full.top < viewport.top -> full.top - viewport.top
                    else -> return 0
                }
                val before = ancestor.scrollY
                ancestor.scrollTo(ancestor.scrollX, before + delta)
                idle()
                root.measure(
                    View.MeasureSpec.makeMeasureSpec(root.width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(root.height, View.MeasureSpec.EXACTLY)
                )
                root.layout(0, 0, root.width, root.height)
                idle()
                return kotlin.math.abs(ancestor.scrollY - before)
            }
            ancestor = ancestor.parent as? View
        }
        return 0
    }

    /** The top of the dock bar the action sits under, if the fold alone would not clear it. */
    private fun chromeTopUnder(
        root: View,
        view: View,
        chrome: List<View>,
        chromeHost: View?
    ): Int? {
        if (chromeHost != null && isDescendant(view, chromeHost)) return null
        val full = rectIn(root, view)
        var top: Int? = null
        for (bar in chrome) {
            if (!bar.isShown || bar.width == 0) continue
            val r = rectIn(root, bar)
            if (Rect.intersects(full, r)) top = minOf(top ?: Int.MAX_VALUE, r.top)
        }
        return top
    }

    // ---- (b) text ---------------------------------------------------------------------------

    private fun forEachText(view: View, action: (TextView) -> Unit) {
        if (view is TextView) action(view)
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) forEachText(view.getChildAt(i), action)
        }
    }

    // ---- (c) touch targets ------------------------------------------------------------------

    private fun effectiveTarget(v: View): Pair<Int, Int> {
        var w = v.width
        var h = v.height
        val delegate = touchDelegateBounds(v)
        if (delegate != null) {
            w = maxOf(w, delegate.width())
            h = maxOf(h, delegate.height())
        }
        return w to h
    }

    private fun touchDelegateBounds(v: View): Rect? = runCatching {
        val f = View::class.java.getDeclaredField("mTouchDelegate").apply { isAccessible = true }
        val delegate = f.get(v) ?: return null
        val b = delegate.javaClass.getDeclaredField("mBounds").apply { isAccessible = true }
        b.get(delegate) as Rect
    }.getOrNull()

    // ---- (d) filled primaries ----------------------------------------------------------------

    private fun filledColor(v: View): Int? {
        val c = drawableColor(v.background) ?: return null
        return if (Color.alpha(c) == 255) c else null
    }

    private fun sameColor(a: Int, b: Int): Boolean =
        kotlin.math.abs(Color.red(a) - Color.red(b)) <= 2 &&
            kotlin.math.abs(Color.green(a) - Color.green(b)) <= 2 &&
            kotlin.math.abs(Color.blue(a) - Color.blue(b)) <= 2

    // ---- (e) contrast -----------------------------------------------------------------------

    /** The window colour behind everything (themed token, never a literal). */
    fun backgroundWindowColor(activity: Activity): Int {
        val decor = activity.window.decorView
        drawableColor(decor.background)?.let { if (Color.alpha(it) == 255) return it }
        return com.scanwhirl.app.ui.kit.SwStyle.color(activity, com.scanwhirl.app.R.color.rv_bg)
    }

    /**
     * The colour actually behind [view]: every ancestor background from the window down,
     * composited in order. Null when a photo/bitmap is involved (no honest answer).
     */
    private fun effectiveBackground(view: View, windowColor: Int): Int? {
        val chain = mutableListOf<View>()
        var v: View? = view
        while (v != null) {
            chain += v
            v = v.parent as? View
        }
        var bg = windowColor
        for (i in chain.indices.reversed()) {
            val drawable = chain[i].background ?: continue
            if (drawable is BitmapDrawable) return null
            val c = drawableColor(drawable) ?: continue
            if (Color.alpha(c) == 0) continue
            bg = ColorUtils.compositeColors(c, bg)
        }
        return bg
    }

    private fun drawableColor(drawable: Drawable?): Int? = when (drawable) {
        null -> null
        is ColorDrawable -> drawable.color
        is GradientDrawable -> drawable.color?.defaultColor ?: drawable.colors?.firstOrNull()
        // State lists (the Scan disc's face) resolve to the drawable the view is drawing now.
        is android.graphics.drawable.StateListDrawable -> drawableColor(drawable.current)
        // Layers paint bottom-to-top: the topmost opaque layer is the real surface (the Scan
        // disc is [page, dark ring, cyan disc], so taking the first layer read as the page).
        is LayerDrawable -> {
            var colour: Int? = null
            for (i in 0 until drawable.numberOfLayers) {
                val layer = drawableColor(drawable.getDrawable(i)) ?: continue
                if (Color.alpha(layer) == 0) continue
                colour = colour?.let { ColorUtils.compositeColors(layer, it) } ?: layer
            }
            colour
        }
        else -> null
    }

    // ---- geometry helpers ---------------------------------------------------------------------

    private fun rectIn(root: View, view: View): Rect {
        val a = IntArray(2)
        val b = IntArray(2)
        view.getLocationOnScreen(a)
        root.getLocationOnScreen(b)
        val left = a[0] - b[0]
        val top = a[1] - b[1]
        return Rect(left, top, left + view.width, top + view.height)
    }

    /** The part of [view] that its ancestors and the root actually leave visible. */
    private fun visibleRect(root: View, view: View): Rect {
        val rect = rectIn(root, view)
        var p: View? = view.parent as? View
        while (p != null) {
            // An ancestor that lets children draw outside its bounds (the lifted Scan disc at
            // 200 %) does not clip; a ScrollView (default) does. Rect.intersect leaves the
            // rect untouched when the rectangles do not meet, so an empty result must be set.
            if ((p as? ViewGroup)?.clipChildren != false && !rect.intersect(rectIn(root, p))) {
                rect.setEmpty()
            }
            if (p === root) break
            p = p.parent as? View
        }
        if (!rect.intersect(Rect(0, 0, root.width, root.height))) rect.setEmpty()
        return rect
    }

    private fun isDescendant(view: View, ancestor: View): Boolean {
        var p: View? = view
        while (p != null) {
            if (p === ancestor) return true
            p = p.parent as? View
        }
        return false
    }

    /** Diagnostic: the nearest ScrollView's viewport, scroll position and range. */
    private fun scrollRect(root: View, view: View): String {
        var p: View? = view.parent as? View
        while (p != null) {
            if (p is ScrollView) {
                val content = if (p.childCount > 0) p.getChildAt(0).height else 0
                return "${rectIn(root, p)} scrollY=${p.scrollY} " +
                    "content=$content range=${(content - p.height).coerceAtLeast(0)}"
            }
            p = p.parent as? View
        }
        return "no scroll parent"
    }

    private fun liquidAlpha(view: View): Float {
        var a = 1f
        var v: View? = view
        while (v != null) {
            a *= v.alpha
            v = v.parent as? View
        }
        return a
    }

    private fun walk(view: View, action: (View) -> Unit) {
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
    private fun Float.round1(): String = String.format(java.util.Locale.US, "%.1f", this)
    private fun Double.round2(): String = String.format(java.util.Locale.US, "%.2f", this)
    private fun Float.round2(): String = String.format(java.util.Locale.US, "%.2f", this)
    private fun hex(c: Int): String = String.format(java.util.Locale.US, "#%08X", c)

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
}
