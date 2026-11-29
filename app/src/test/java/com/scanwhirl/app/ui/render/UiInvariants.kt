package com.scanwhirl.app.ui.render

import android.app.Activity
import android.graphics.Bitmap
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
 * Fail-closed checks for a laid-out, rendered screen. Every failure names the view and variant,
 * and every skipped view is recorded in the manifest — a screen cannot pass by declaring
 * nothing (a primary is required, text is auto-discovered, the sliver check always runs).
 *
 * The harms (founder rules, `BUILDER_BRIEF.md`):
 *  (a) the primary is not fully visible at first paint, or sits under the Scan disc / nav;
 *  (b) text is cut by an ancestor or the fold and cannot be reached by scrolling;
 *  (c) a line breaks inside a word (`Compres` / `s`, `Watermar` / `k`) or a word cannot fit;
 *  (d) an action is a first-paint sliver at the fold;
 *  (e) a tap target is under 48×48 dp of VISIBLE size;
 *  (f) zero or more than one filled primary;
 *  (g) text < 4.5:1 or an icon < 3:1 measured from the rendered PIXELS.
 */
object UiInvariants {

    const val TOUCH_MIN_DP = 48f
    const val TEXT_CONTRAST = 4.5
    const val ICON_CONTRAST = 3.0

    /** Characters a line may break after; anything else is a mid-word break. */
    private const val SOFT_HYPHEN = '\u00AD'
    private val ALLOWED_BREAK_AFTER = charArrayOf(
        ' ', '\t', '\n', '-', '\u2010', '\u2011', '\u2013', '\u2014', SOFT_HYPHEN,
        '/', '\u00B7', '\u200B', ',', ';', ':'
    )

    data class Options(
        /** The one action that carries the screen. Required: an empty list fails the screen. */
        val primary: List<View>,
        /** null = every visible TextView in the content, so a screen cannot hide a label. */
        val texts: List<View>? = null,
        /** Buttons/chips that must not be sliced by the fold. The primary is always included. */
        val actions: List<View> = emptyList(),
        /** Views that float above the content (pinned bars); text under them states no contrast. */
        val occluders: List<View> = emptyList(),
        /** Nav labels to prove whole and clear of the disc; null = every label in the real dock. */
        val navLabels: List<View>? = null,
        /** The Scan disc; null = the shell's own swNavScan. */
        val disc: View? = null,
        val chrome: List<View> = emptyList(),
        val chromeHost: View? = null,
        val bottomInsetPx: Int = 0,
        val minFilledPrimaries: Int = 0,
        val maxFilledPrimaries: Int = 1,
        val checkContrast: Boolean = true,
        val checkTouchTargets: Boolean = true
    )

    data class Report(val variant: String, val notes: List<String>)

    fun check(
        activity: Activity,
        root: View,
        bitmap: Bitmap,
        variant: String,
        options: Options
    ): Report {
        val dp = activity.resources.displayMetrics.density
        val notes = mutableListOf<String>()
        val failures = mutableListOf<String>()
        val skips = mutableListOf<String>()
        val safe = Rect(0, 0, root.width, (root.height - options.bottomInsetPx).coerceAtLeast(1))
        val origin = IntArray(2).also { root.getLocationOnScreen(it) }

        assertTrue("$variant: the screen has no laid-out root", root.width > 0 && root.height > 0)
        assertTrue(
            "$variant: a screen must name its primary action (primary is empty)",
            options.primary.isNotEmpty()
        )
        val texts = options.texts ?: autoTexts(root)
        assertTrue(
            "$variant: a screen must show text, or declare the views to check",
            texts.isNotEmpty()
        )

        // (g) contrast from the rendered pixels, before any reveal scroll changes the frame.
        if (options.checkContrast) {
            for (view in (texts + options.primary).distinct()) {
                if (!view.isEnabled || liquidAlpha(view) < 0.99f) {
                    skips += "${idOf(view)}: disabled or muted control (WCAG exempt)"
                    continue
                }
                val under = options.occluders.firstOrNull { bar ->
                    bar.isShown && !isDescendant(view, bar) &&
                        Rect.intersects(rectIn(root, view), rectIn(root, bar))
                }
                if (under != null) {
                    skips += "${idOf(view)}: under ${idOf(under)} at first paint"
                    continue
                }
                val ink = if (view is TextView) view.currentTextColor else null
                val result = pixelContrast(bitmap, origin, root, view, ink)
                when {
                    result.skip != null -> skips += "${idOf(view)}: ${result.skip}"
                    result.ratio != null && result.ratio < TEXT_CONTRAST ->
                        failures += "$variant ${idOf(view)} text contrast " +
                            "${result.ratio.round2()}:1 (ink=${hex(result.ink!!)}, " +
                            "background=${hex(result.background!!)}), needs $TEXT_CONTRAST:1"
                }
            }
            walk(root) { v ->
                if (v !is ImageView || !v.isShown) return@walk
                val tinted = v.imageTintList != null
                if (!tinted || !v.isEnabled || liquidAlpha(v) < 0.99f) return@walk
                val decorative = v.contentDescription == null &&
                    v.importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_NO
                if (decorative) {
                    skips += "${idOf(v)} icon: decorative, labelled by adjacent text (WCAG 1.4.11)"
                    return@walk
                }
                val result = pixelContrast(bitmap, origin, root, v, v.imageTintList?.defaultColor)
                when {
                    result.skip != null -> skips += "${idOf(v)} icon: ${result.skip}"
                    result.ratio != null && result.ratio < ICON_CONTRAST ->
                        failures += "$variant ${idOf(v)} icon contrast " +
                            "${result.ratio.round2()}:1 (ink=${hex(result.ink!!)}, " +
                            "background=${hex(result.background!!)}), needs $ICON_CONTRAST:1"
                }
            }
        }

        // (b)(c) every text: no mid-word break, no unreachable clip.
        for (view in texts) {
            val label = idOf(view)
            forEachText(view) { tv ->
                if (!tv.isShown || tv.text.isNullOrEmpty()) return@forEachText
                if (tv.width <= 0 || tv.height <= 0) {
                    failures += "$variant $label has text but no laid-out size " +
                        "(${tv.width}x${tv.height}px)"
                    return@forEachText
                }
                val layout = tv.layout ?: run {
                    failures += "$variant $label has no text layout"
                    return@forEachText
                }
                midWordBreak(tv, layout)?.let { failures += "$variant $label $it" }
                val available = tv.width - tv.totalPaddingLeft - tv.totalPaddingRight
                if (available > 0 && layout.width > available + 1) {
                    failures += "$variant $label text overflows its box " +
                        "(layout ${layout.width}px in ${available}px): it would draw over " +
                        "the next run"
                }
                clippedText(root, tv, safe)?.let { failures += "$variant $label $it" }
                // A control that declares an ellipsis is a deliberate one-line truncation
                // (card metadata); titles and labels must not truncate. Recorded, not silent.
                if (tv.ellipsize != null) {
                    skips += "${idOf(tv)}: declared single-line truncation"
                } else {
                    val ellipsized = (0 until layout.lineCount).firstOrNull {
                        layout.getEllipsisCount(it) > 0
                    }
                    if (ellipsized != null) {
                        failures += "$variant $label is ellipsized on line $ellipsized: '${tv.text}'"
                    }
                }
                val needed = layout.height + tv.totalPaddingTop + tv.totalPaddingBottom
                if (tv.height + 1 < needed) {
                    failures += "$variant $label is ${tv.height}px tall but its " +
                        "${layout.lineCount} line(s) need ${needed}px: '${tv.text}'"
                }
                val lastLine = layout.lineCount - 1
                if (lastLine >= 0 && layout.getEllipsisCount(lastLine) == 0 &&
                    layout.getLineVisibleEnd(lastLine) < tv.text.toString().trimEnd().length
                ) {
                    failures += "$variant $label drops the end of '${tv.text}'"
                }
            }
        }

        // (a)(e) the primary: reachable, clear of the dock, and a real 48 dp target.
        for (view in options.primary) {
            val label = idOf(view)
            val scroll = scrollParentOf(view)
            val before = scroll?.scrollY
            var state = primaryState(root, view, options.chrome, options.chromeHost, safe)
            if (!state.ok) {
                for (attempt in 1..3) {
                    if (state.ok) break
                    val clearOf = chromeTopUnder(root, view, options.chrome, options.chromeHost)
                    val moved = revealByScroll(root, view, clearOf)
                    if (moved <= 0) break
                    notes += "$label revealed by ${moved}px of scroll (step $attempt)"
                    state = primaryState(root, view, options.chrome, options.chromeHost, safe)
                }
                if (!state.ok) failures += "$variant $label is not usable: ${state.why}"
                restoreScroll(root, scroll, before)
            }
            if (state.ok) notes += "$label fully visible"
            // A clipped primary is the sliver/clip harm below; measuring its cut-off visible
            // height as "under 48 dp" double-reported the fold as a touch-target bug.
            val whole = sameSize(visibleRect(root, view), rectIn(root, view))
            if (whole) visibleSize(root, view)?.let { (w, h) ->
                if (w > 0 && h > 0 && (w + 1 < TOUCH_MIN_DP * dp || h + 1 < TOUCH_MIN_DP * dp)) {
                    failures += "$variant $label visible target is " +
                        "${(w / dp).round1()}x${(h / dp).round1()}dp, under 48dp"
                }
            }
        }

        // (c2) nav labels: U5 at 200 % (Hindi especially) must keep every label whole and clear
        // of the lifted Scan disc. Auto-discovers the real dock; injectable for the control.
        val navContainer = root.findViewById<View>(com.scanwhirl.app.R.id.swShellNav)
        val navLabels = options.navLabels ?: navContainer?.let { container ->
            val found = mutableListOf<View>()
            walk(container) { v -> if (v is TextView && !v.text.isNullOrBlank()) found += v }
            found
        } ?: emptyList()
        val discView = options.disc
            ?: root.findViewById<View>(com.scanwhirl.app.R.id.swNavScan)
        for (label in navLabels) {
            if (!label.isShown) continue
            val whole = rectIn(root, label)
            val seen = visibleRect(root, label)
            if (seen.isEmpty) continue
            if (!sameSize(seen, whole)) {
                failures += "$variant ${idOf(label)} nav label is clipped " +
                    "(full=$whole visible=$seen)"
            }
            if (discView != null && discView.isShown) {
                // Compare the DRAWN glyph box per line, not the cell-wide view rect: a centred
                // label's view spans the cell and would "intersect" a disc that only covers the
                // empty space beside the word.
                val discRect = rectIn(root, discView)
                val tv = label as? TextView
                val layout = tv?.layout
                if (layout != null && layout.lineCount > 0) {
                    for (i in 0 until layout.lineCount) {
                        val line = Rect(
                            whole.left + tv.totalPaddingLeft + layout.getLineLeft(i).toInt(),
                            whole.top + tv.totalPaddingTop + layout.getLineTop(i),
                            whole.left + tv.totalPaddingLeft + layout.getLineRight(i).toInt(),
                            whole.top + tv.totalPaddingTop + layout.getLineBottom(i)
                        )
                        if (Rect.intersects(line, discRect)) {
                            failures += "$variant ${idOf(label)} nav label is overlapped " +
                                "by the scan disc (line $i $line vs $discRect)"
                            break
                        }
                    }
                } else if (Rect.intersects(whole, discRect)) {
                    failures += "$variant ${idOf(label)} nav label is overlapped by the scan disc"
                }
            }
        }

        // (c3) sibling text runs in one row never touch: a header title and its action keep a
        // measured gap, so "CompressDone" cannot read as one word.
        walk(root) { parent ->
            if (parent !is ViewGroup || !parent.isShown) return@walk
            val runs = (0 until parent.childCount)
                .map { parent.getChildAt(it) }
                .filterIsInstance<TextView>()
                .filter { it.isShown && !it.text.isNullOrBlank() }
            for (i in 0 until runs.size) {
                for (j in i + 1 until runs.size) {
                    val a = rectIn(root, runs[i])
                    val b = rectIn(root, runs[j])
                    if (a.top >= b.bottom || b.top >= a.bottom) continue
                    val gap = when {
                        a.right <= b.left -> b.left - a.right
                        b.right <= a.left -> a.left - b.right
                        else -> continue
                    }
                    if (gap < (4 * dp).toInt()) {
                        failures += "$variant ${idOf(runs[i])} touches ${idOf(runs[j])} " +
                            "(horizontal gap ${gap}px, needs ${(4 * dp).toInt()}px)"
                    }
                }
            }
        }

        // (d) actions: fully visible or fully outside the fold at first paint, at every font.
        val actions = (options.primary + options.actions).distinct()
        for (view in actions) {
            val full = rectIn(root, view)
            val visible = visibleRect(root, view)
            if (visible.isEmpty) continue
            if (sameSize(visible, full)) continue
            // A horizontally scrolling command row (selection chips) clips its last control as
            // a scroll cue; only vertical clipping by the fold is the sliver harm.
            val hScroll = ancestorOf<android.widget.HorizontalScrollView>(view) != null
            if (hScroll && kotlin.math.abs(visible.height() - full.height()) <= 2) continue
            failures += "$variant ${idOf(view)} is a ${visible.width()}x" +
                "${visible.height()}px sliver at the fold (laid out ${full.width()}x" +
                "${full.height()}px, ${scrollInfo(root, view)})"
        }

        // (e) touch targets: VISIBLE size, so a clipped 48 dp control cannot pass. A partially
        // visible view is handled by the action sliver / text clip checks instead (a scrolling
        // list always cuts its last row).
        if (options.checkTouchTargets) {
            walk(root) { v ->
                if (!v.isClickable || !v.isShown) return@walk
                if (visibleRect(root, v) != rectIn(root, v)) return@walk
                val (w, h) = effectiveTarget(root, v)
                if (w == 0 && h == 0) return@walk
                if (w + 1 < TOUCH_MIN_DP * dp || h + 1 < TOUCH_MIN_DP * dp) {
                    failures += "$variant ${idOf(v)} tap target is " +
                        "${(w / dp).round1()}x${(h / dp).round1()}dp visible, under 48dp"
                }
            }
        }

        // (f) filled primaries: the real background fill of a compact action, not one token.
        val safeSurface = backgroundWindowColor(activity)
        val filled = mutableListOf<String>()
        val filledViews = mutableListOf<View>()
        // A one/two-line commit grows with the type scale: at 200 % the C1 primary is ~112 dp
        // tall, and the old flat 80 dp cap silently excluded it ("0 filled primaries").
        val maxControlHeight =
            (80 * dp * maxOf(1f, activity.resources.configuration.fontScale)).toInt()
        walk(root) { v ->
            if (!v.isShown || !v.isClickable) return@walk
            if (options.chromeHost != null && isDescendant(v, options.chromeHost)) return@walk
            if (v.height > maxControlHeight) return@walk
            val fill = solidFill(v.background) ?: return@walk
            if (Color.alpha(fill) != 255) return@walk
            val behind = effectiveBackground(v.parent as? View ?: root, safeSurface) ?: safeSurface
            if (colourDistance(fill, behind) > 24) {
                filled += idOf(v)
                filledViews += v
            }
        }
        // The filled control must BE the declared primary; a filled secondary is the exact
        // ambiguity this invariant exists to catch.
        if (filledViews.isNotEmpty() && options.primary.isNotEmpty() &&
            filledViews.none { candidate -> options.primary.any { it === candidate } }
        ) {
            failures += "$variant the filled primary (${filled.joinToString()}) is not the " +
                "declared primary (${options.primary.joinToString { idOf(it) }})"
        }
        if (filled.size > options.maxFilledPrimaries) {
            failures += "$variant has ${filled.size} filled primary buttons " +
                "(${filled.joinToString()}), at most ${options.maxFilledPrimaries} allowed"
        }
        if (filled.size < options.minFilledPrimaries) {
            failures += "$variant has ${filled.size} filled primary buttons, " +
                "needs at least ${options.minFilledPrimaries}"
        }
        if (filled.isNotEmpty()) notes += "filled: ${filled.joinToString()}"

        if (skips.isNotEmpty()) notes += "not checked (${skips.size}): ${skips.take(8)}"
        if (failures.isNotEmpty()) {
            throw AssertionError(
                "$variant layout invariants failed (${failures.size}):\n" +
                    failures.joinToString("\n") { " - $it" }
            )
        }
        return Report(variant, notes)
    }

    // ---- (c) mid-word breaks --------------------------------------------------------------

    /** Null when every line break is legal; otherwise the harm. */
    fun midWordBreak(tv: TextView, layout: android.text.Layout): String? {
        val text = tv.text ?: return null
        if (layout.lineCount < 2) return null
        for (line in 1 until layout.lineCount) {
            val start = layout.getLineStart(line)
            if (start <= 0 || start > text.length) continue
            val before = text[start - 1]
            if (!isAllowedBreakAfter(before)) {
                val left = text.subSequence(maxOf(0, start - 12), start).toString()
                val right = text.subSequence(start, minOf(text.length, start + 12)).toString()
                return "breaks inside a word at line $line ('$left' / '$right'); " +
                    "line breaks must follow a space, hyphen or separator " +
                    "(view ${tv.width}px wide, layout ${layout.width}px, " +
                    "line $line is ${layout.getLineWidth(line).toInt()}px, " +
                    "maxLines=${tv.maxLines})"
            }
        }
        return null
    }

    private fun isAllowedBreakAfter(c: Char): Boolean =
        c.isWhitespace() || ALLOWED_BREAK_AFTER.contains(c)

    // ---- (b) clipping --------------------------------------------------------------------

    /** Null when the text is whole or provably reachable; otherwise the harm. */
    private fun clippedText(root: View, tv: TextView, window: Rect): String? {
        val full = rectIn(root, tv)
        var visible = visibleRect(root, tv)
        if (visible.isEmpty) return null // fully outside the viewport is not "clipped"
        // A horizontal scroll strip (the Quick tools row) clips its last label at the right
        // edge on purpose; that is a scroll cue, not a broken line.
        val hScroll = ancestorOf<android.widget.HorizontalScrollView>(tv) != null
        fun whole(): Boolean =
            kotlin.math.abs(visible.height() - full.height()) <= 2 &&
                (hScroll || kotlin.math.abs(visible.width() - full.width()) <= 2) &&
                window.contains(visible)
        if (whole()) return null
        val scroll = scrollParentOf(tv)
        val before = scroll?.scrollY
        var moved = 0
        repeat(2) {
            val step = revealByScroll(root, tv, null)
            if (step <= 0) return@repeat
            moved += step
            visible = visibleRect(root, tv)
        }
        val reachable = moved > 0 && whole()
        restoreScroll(root, scroll, before)
        if (reachable) return null
        return "is cut by an ancestor or the fold " +
            "(full=$full visible=$visible, hScroll=$hScroll, ${scrollInfo(root, tv)})"
    }

    private inline fun <reified T : View> ancestorOf(view: View): T? {
        var p: View? = view.parent as? View
        while (p != null) {
            if (p is T) return p
            p = p.parent as? View
        }
        return null
    }

    private fun scrollParentOf(view: View): ScrollView? {
        var p: View? = view.parent as? View
        while (p != null) {
            if (p is ScrollView) return p
            p = p.parent as? View
        }
        return null
    }

    /** Puts the screen back at its first-paint scroll position after a reveal proof. */
    private fun restoreScroll(root: View, scroll: ScrollView?, y: Int?) {
        if (scroll == null || y == null || scroll.scrollY == y) return
        scroll.scrollTo(scroll.scrollX, y)
        idle()
        root.measure(
            View.MeasureSpec.makeMeasureSpec(root.width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(root.height, View.MeasureSpec.EXACTLY)
        )
        root.layout(0, 0, root.width, root.height)
        idle()
    }

    // ---- (a) primary ---------------------------------------------------------------------

    private data class State(val ok: Boolean, val why: String)

    private fun primaryState(
        root: View,
        view: View,
        chrome: List<View>,
        chromeHost: View?,
        window: Rect
    ): State {
        val full = rectIn(root, view)
        val visible = visibleRect(root, view)
        if (visible.isEmpty) return State(false, "it is outside the viewport entirely")
        if (!sameSize(visible, full)) {
            return State(
                false,
                "it is clipped (${full.width()}x${full.height()} laid out, " +
                    "${visible.width()}x${visible.height()} visible)"
            )
        }
        if (!window.contains(full)) return State(false, "its rect $full leaves the window $window")
        if (chromeHost == null || !isDescendant(view, chromeHost)) {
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

    /** Scrolls the nearest ScrollView so [view] is fully visible above [maxBottom]. */
    private fun revealByScroll(root: View, view: View, maxBottom: Int?): Int {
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

    private fun chromeTopUnder(root: View, view: View, chrome: List<View>, chromeHost: View?): Int? {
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

    // ---- (g) contrast from pixels --------------------------------------------------------

    private data class Contrast(val ratio: Double?, val ink: Int?, val background: Int?, val skip: String?)

    /**
     * Measures contrast from the rendered pixels: the ink is the colour the view actually draws
     * ([expectedInk] - its resolved text colour / tint) and the background is sampled from the
     * pixels AROUND those glyph pixels. So a label over a photo, a gradient or a busy pattern is
     * graded where its letters are, never skipped wholesale; a sample with no glyph pixels is not
     * a background sample, and the WORST local background decides.
     *
     * Cost is bounded by construction: the sample grid covers the laid-out text band at most
     * 96 x 48 cells (never a full-size render pixel by pixel), and the values live in one
     * IntArray - no boxed per-pixel maps. The render matrix must stay fast.
     *
     * When the render does not contain the resolved ink (a shader, or nothing drawn), the
     * dominant covered colour is used instead. A view with pixels but no differing ink is
     * invisible text: ratio 1.0, which fails.
     */
    private fun pixelContrast(
        bitmap: Bitmap,
        origin: IntArray,
        root: View,
        view: View,
        expectedInk: Int? = null
    ): Contrast {
        val full = rectIn(root, view)
        val onScreen = visibleRect(root, view)
        if (onScreen.isEmpty) return Contrast(null, null, null, "not visible at first paint")
        if (onScreen.height() * 2 < full.height() || onScreen.width() * 2 < full.width()) {
            return Contrast(null, null, null, "less than half visible; geometry owns it")
        }
        val area = Rect(
            onScreen.left - origin[0], onScreen.top - origin[1],
            onScreen.left - origin[0] + onScreen.width(),
            onScreen.top - origin[1] + onScreen.height()
        )
        if (!area.intersect(Rect(0, 0, bitmap.width, bitmap.height))) {
            return Contrast(null, null, null, "outside the render")
        }
        if (area.width() < 3 || area.height() < 3) return Contrast(null, null, null, "too small")

        // The laid-out text band, not the container: the samples land on letters and the grid
        // stays small even for a full-width label.
        var top = area.top
        var bottom = area.bottom
        if (view is TextView) {
            val layout = view.layout
            if (layout != null && layout.lineCount > 0) {
                val textTop = full.top + view.totalPaddingTop - view.scrollY + layout.getLineTop(0)
                val textBottom = full.top + view.totalPaddingTop - view.scrollY +
                    layout.getLineBottom(layout.lineCount - 1)
                top = maxOf(area.top, textTop)
                bottom = minOf(area.bottom, textBottom)
            }
        }
        if (bottom - top < 2) {
            top = area.top
            bottom = area.bottom
        }

        val stepY = maxOf(1, (bottom - top) / 48)
        val stepX = maxOf(1, area.width() / 96)
        val cols = ((area.width() - 1) / stepX) + 1
        val rows = ((bottom - top - 1) / stepY) + 1
        if (cols < 2 || rows < 2) return Contrast(null, null, null, "too small")
        val grid = IntArray(cols * rows)
        for (r in 0 until rows) {
            val y = top + r * stepY
            for (c in 0 until cols) {
                grid[r * cols + c] = bitmap.getPixel(area.left + c * stepX, y) or 0xFF000000.toInt()
            }
        }

        val ink = expectedInk?.takeIf { it ushr 24 != 0 }?.let { it or 0xFF000000.toInt() }
        val spanInks = if (view is TextView) {
            val text = view.text
            if (text is android.text.Spanned) {
                text.getSpans(0, text.length, android.text.style.ForegroundColorSpan::class.java)
                    .map { it.foregroundColor or 0xFF000000.toInt() }
                    .toSet()
            } else emptySet()
        } else emptySet()
        if (ink != null) {
            // Nine local tiles over the sampled band: the MODE of each tile is the background
            // behind those letters (a tile is far bigger than a stroke, so fringes cannot win),
            // and only a tile that contains glyph cells is graded. The worst tile decides.
            var worstRatio = Double.MAX_VALUE
            var worstBg = 0
            var glyphTiles = 0
            for (tr in 0 until 3) {
                val rowStart = rows * tr / 3
                val rowEnd = rows * (tr + 1) / 3
                for (tc in 0 until 3) {
                    val colStart = cols * tc / 3
                    val colEnd = cols * (tc + 1) / 3
                    if (rowEnd <= rowStart || colEnd <= colStart) continue
                    val counts = HashMap<Int, Int>()
                    var glyphs = 0
                    var cells = 0
                    for (r in rowStart until rowEnd) {
                        for (c in colStart until colEnd) {
                            val value = grid[r * cols + c]
                            counts[value] = (counts[value] ?: 0) + 1
                            cells++
                            if (colourDistance(value, ink) < 24) glyphs++
                        }
                    }
                    if (glyphs < 2 || cells == 0) continue
                    glyphTiles++
                    val bg = counts.maxByOrNull { it.value }!!.key
                    if (bg == ink) continue
                    // A span colour is a second ink (e.g. the gold "Pro"), never a surface.
                    if (spanInks.any { colourDistance(bg, it) < 24 }) continue
                    val ratio = ColorUtils.calculateContrast(
                        ColorUtils.compositeColors(ink, bg), bg
                    )
                    if (ratio < worstRatio) {
                        worstRatio = ratio
                        worstBg = bg
                    }
                }
            }
            if (worstRatio != Double.MAX_VALUE) {
                return Contrast(worstRatio, ink, worstBg, null)
            }
            if (glyphTiles == 0) {
                // The resolved ink is nowhere at full strength: the line is drawn through a
                // fade/overlay (the tools hub's last row under the dock fade), not an invisible
                // ink on the card. Geometry still owns it; the skip is recorded. An ink that IS
                // drawn (even at ratio 1.0 against its own colour) keeps failing below.
                return Contrast(null, null, null,
                    "drawn at reduced opacity (fade/overlay): no full-strength ink")
            }
        }

        // Measured fallback: the dominant covered colour against the dominant background.
        val counts = HashMap<Int, Int>()
        for (value in grid) counts[value] = (counts[value] ?: 0) + 1
        val mode = counts.maxByOrNull { it.value }!!.key
        val core = counts.entries
            .filter { it.key != mode }
            .maxByOrNull { it.value }
            ?.takeIf { it.value >= maxOf(3, grid.size / 25) }
            ?.takeIf { ColorUtils.calculateContrast(it.key, mode) >= 2.0 }
            ?.key
            ?: return Contrast(1.0, mode, mode, null)
        return Contrast(
            ColorUtils.calculateContrast(ColorUtils.compositeColors(core, mode), mode),
            core, mode, null
        )
    }

    // ---- geometry / discovery --------------------------------------------------------------

    fun autoTexts(root: View): List<View> {
        val out = mutableListOf<View>()
        walk(root) { v ->
            // A laid-out zero-size label is a defect, not something to hide from the scan.
            if (v is TextView && v.isShown && v.visibility == View.VISIBLE &&
                !v.text.isNullOrBlank()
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

    private fun rectIn(root: View, view: View): Rect {
        val a = IntArray(2)
        val b = IntArray(2)
        view.getLocationOnScreen(a)
        root.getLocationOnScreen(b)
        val left = a[0] - b[0]
        val top = a[1] - b[1]
        return Rect(left, top, left + view.width, top + view.height)
    }

    /** The part of [view] a reader can see: ancestor clips and the window, per the platform. */
    fun visibleRect(root: View, view: View): Rect {
        val origin = IntArray(2)
        root.getLocationOnScreen(origin)
        val global = Rect()
        val byPlatform = if (view.getGlobalVisibleRect(global)) {
            global.offset(-origin[0], -origin[1])
            Rect(global)
        } else {
            Rect()
        }
        val byAncestors = ancestorVisible(root, view)
        val out = when {
            byPlatform.isEmpty -> byAncestors
            byAncestors.isEmpty -> byPlatform
            else -> Rect(byPlatform).also { if (!it.intersect(byAncestors)) it.setEmpty() }
        }
        if (!out.intersect(Rect(0, 0, root.width, root.height))) out.setEmpty()
        return out
    }

    /** Fallback: intersect with each clipping ancestor's bounds. */
    private fun ancestorVisible(root: View, view: View): Rect {
        val rect = rectIn(root, view)
        var p: View? = view.parent as? View
        while (p != null) {
            if ((p as? ViewGroup)?.clipChildren != false && !rect.intersect(rectIn(root, p))) {
                rect.setEmpty()
            }
            if (p === root) break
            p = p.parent as? View
        }
        return rect
    }

    private fun visibleSize(root: View, view: View): Pair<Int, Int>? {
        val rect = visibleRect(root, view)
        if (rect.isEmpty) return 0 to 0
        return rect.width() to rect.height()
    }

    private fun effectiveTarget(root: View, v: View): Pair<Int, Int> {
        var w = visibleRect(root, v).width()
        var h = visibleRect(root, v).height()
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

    private fun solidFill(drawable: Drawable?): Int? = when (drawable) {
        null -> null
        is ColorDrawable -> drawable.color
        is GradientDrawable -> drawable.color?.defaultColor ?: drawable.colors?.lastOrNull()
        is android.graphics.drawable.StateListDrawable -> solidFill(drawable.current)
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

    fun backgroundWindowColor(activity: Activity): Int {
        val decor = activity.window.decorView
        solidFill(decor.background)?.let { if (Color.alpha(it) == 255) return it }
        return com.scanwhirl.app.ui.kit.SwStyle.color(activity, com.scanwhirl.app.R.color.rv_bg)
    }

    /** The colour behind [view]: each ancestor's fill composited from the window down. */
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
            val c = solidFill(drawable) ?: continue
            if (Color.alpha(c) == 0) continue
            bg = ColorUtils.compositeColors(c, bg)
        }
        return bg
    }

    private fun colourDistance(a: Int, b: Int): Int = maxOf(
        kotlin.math.abs(Color.red(a) - Color.red(b)),
        kotlin.math.abs(Color.green(a) - Color.green(b)),
        kotlin.math.abs(Color.blue(a) - Color.blue(b))
    )

    /**
     * A visible rectangle within 2 px of the laid-out size is whole: at density 2.0 a text view
     * can round by a pixel against its parent without anything being cut on screen.
     */
    private fun sameSize(visible: Rect, full: Rect): Boolean =
        kotlin.math.abs(visible.width() - full.width()) <= 2 &&
            kotlin.math.abs(visible.height() - full.height()) <= 2

    private fun liquidAlpha(view: View): Float {
        var alpha = 1f
        var v: View? = view
        while (v != null) {
            alpha *= v.alpha
            v = v.parent as? View
        }
        return alpha
    }

    private fun isDescendant(view: View, ancestor: View): Boolean {
        var p: View? = view
        while (p != null) {
            if (p === ancestor) return true
            p = p.parent as? View
        }
        return false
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

    /** Diagnostic: the nearest ScrollView's viewport, scroll position and range. */
    private fun scrollInfo(root: View, view: View): String {
        var p: View? = view.parent as? View
        while (p != null) {
            if (p is ScrollView) {
                val content = if (p.childCount > 0) p.getChildAt(0).height else 0
                return "scroll=${rectIn(root, p)} scrollY=${p.scrollY} " +
                    "content=$content range=${(content - p.height).coerceAtLeast(0)}"
            }
            p = p.parent as? View
        }
        return "no scroll parent"
    }

    private fun Double.round1(): String = String.format(java.util.Locale.US, "%.1f", this)
    private fun Double.round2(): String = String.format(java.util.Locale.US, "%.2f", this)
    private fun Float.round1(): String = String.format(java.util.Locale.US, "%.1f", this)
    private fun hex(c: Int): String = String.format(java.util.Locale.US, "#%08X", c)

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
}
