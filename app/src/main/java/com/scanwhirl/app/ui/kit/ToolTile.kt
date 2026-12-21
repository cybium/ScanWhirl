package com.scanwhirl.app.ui.kit

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.RippleDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.isVisible
import com.scanwhirl.app.R

/**
 * v2 UI: 01_home_A / 03_tools_hub — one tool tile, one geometry everywhere
 * (Tools tab, Home quick tools, the stamp editor's tool row).
 *
 * Owner critique 2026-11-18: the glyph nearly touched the tile's top edge and read
 * smaller and lighter than the label under it. A tile is now:
 *
 *  - a 48dp tonal rounded square (14dp radius) holding a 26dp accent glyph, centred;
 *  - the label below it: 12sp semibold (11sp in the Home quick row), centred on the tile's
 *    own width, two lines (three on Home at 200 % font), breaking on word boundaries. A Home
 *    quick tile is never ellipsized (T23, owner device sweep 2026-11-19: "Compress" ended in
 *    "…" at 200 % and "Read text" was dropped); the hub keeps an ellipsis as its last resort.
 *    The label can never be wider than its column and never draws outside the tile: a centred
 *    label whose text layout is wider than its box paints over its neighbours (lead's
 *    1.2.3-test3 check: the six Hindi quick labels ran together on one line, and "Batch
 *    tools" spilled to the left of its column in the hub);
 *  - the icon + label group centred horizontally, with the tag's band reserved above the
 *    container so tagged and untagged tiles line up;
 *  - the PRO badge (12sp, gold, the word PRO) on the container's top-right corner, clear
 *    of the glyph and clear of the tile edge — as ONE line. When the word is wider than the
 *    48dp corridor above the glyph (200 % system font on the owner's phone, B2-M1: "PR" / "O"
 *    over the icon), the badge moves under the label, where the whole column is available, and
 *    stays gold with the full word (UI_PLAN §0.11). It is never wrapped and never shrunk, and a
 *    lock glyph is not needed at any font the app supports.
 *
 * The tile is exactly its content (12dp + 48dp + 8dp + label + 8dp, no fixed minimum): the
 * lead's 2026-11-18 visual check found the old ~125dp rows wasted a screen of tools. The
 * tag's band comes out of the 12dp top space, so a larger system font grows the band
 * instead of pushing the badge off the tile. A two-line label simply grows the tile.
 */
class ToolTile(context: Context) : FrameLayout(context) {

    val iconView: ImageView

    /** The 48dp tonal container behind the glyph (the PRO tag sits on its top-right corner). */
    val iconBox: FrameLayout

    /** The container plus the band the PRO tag needs above it (layout space, never clipped). */
    val iconSlot: FrameLayout
    val labelView: TextView
    val proTag: TextView
    val soonTag: TextView

    /**
     * True when the PRO badge could not fit the 48dp corridor above the glyph and sits under the
     * label instead (large system fonts, B2-M1). Exposed so a test can tell the two placements
     * apart without guessing from pixels.
     */
    var proTagBelowLabel = false
        private set

    /** True after [asHubTile]: the Tools hub's 1.3.0 grid geometry and accent tint. */
    private var hubStyle = false

    private val inner: LinearLayout

    var tool: SwTool? = null
        private set

    init {
        isClickable = true
        isFocusable = true
        SwMotion.press(this)
        background = SwStyle.rounded(context, Color.TRANSPARENT, radiusDp = 14f)
        foreground = RippleDrawable(
            ColorStateList.valueOf(SwStyle.color(context, R.color.sw_cyan_soft)),
            null,
            SwStyle.rounded(context, Color.WHITE, radiusDp = 14f)
        )
        val d = resources.displayMetrics.density

        inner = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            // No side padding: the label gets the tile's full width, which keeps a five
            // column grid's longest word ("Searchable") on one line at 12sp.
            setPadding(0, SwStyle.dp(context, 12f), 0, SwStyle.dp(context, 8f))
        }
        addView(
            inner,
            LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )

        proTag = tagView(context, context.getString(R.string.badge_pro), gold = true)
        soonTag = tagView(context, context.getString(R.string.tool_soon_tag), gold = false)
        proTag.id = R.id.swToolProTag
        soonTag.id = R.id.swToolSoonTag

        // The badge is one line, always (tagView enforces it). 12sp gold on a 48dp corridor is
        // fine at 100 % and 130 %; at 200 % the word is wider than the corridor, so it is
        // placed under the label instead of being squeezed into it (B2-M1).
        proTag.measure(
            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        )
        proTagBelowLabel = proTag.measuredWidth > SwStyle.dp(context, 48f)

        iconBox = FrameLayout(context).apply {
            background = SwStyle.rounded(
                context,
                SwStyle.color(context, R.color.glass_surface_high),
                radiusDp = 14f
            )
        }

        iconView = ImageView(context).apply {
            id = R.id.swToolIcon
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            imageTintList = ColorStateList.valueOf(SwStyle.color(context, R.color.cyan_primary))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        iconBox.addView(
            iconView,
            FrameLayout.LayoutParams(SwStyle.dp(context, 26f), SwStyle.dp(context, 26f), Gravity.CENTER)
        )

        // The badge hangs on the container's top-right corner: its bottom edge is 8dp below
        // the container's top, so it never reaches the glyph (which starts 11dp down). The
        // band it needs is real layout space (a negative-offset badge was clipped by its
        // container), but it is paid for out of the tile's 12dp top space, not on top of it:
        // a tile is 12 + 48 + 8 + label + 8, nothing more. A badge that cannot fit the corridor
        // (B2-M1) gets no band at all: it goes under the label instead.
        val overhang =
            if (proTagBelowLabel) 0 else maxOf(0, proTag.measuredHeight - SwStyle.dp(context, 8f))
        iconSlot = FrameLayout(context)
        iconSlot.addView(
            iconBox,
            FrameLayout.LayoutParams(
                SwStyle.dp(context, 48f), SwStyle.dp(context, 48f),
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            )
        )
        if (!proTagBelowLabel) {
            iconSlot.addView(
                proTag,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP or Gravity.END
                )
            )
        }
        iconSlot.addView(
            soonTag,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.END
            )
        )
        inner.addView(
            iconSlot,
            LinearLayout.LayoutParams(
                SwStyle.dp(context, 48f), SwStyle.dp(context, 48f) + overhang
            )
        )

        labelView = SwStyle.text(
            context, LABEL_SP, SwStyle.color(context, R.color.text_hologram_hi), bold = false
        ).apply {
            id = R.id.swToolLabel
            typeface = SwType.semibold(context)
            // Exactly the column, centred on both axes, at most two lines. Gravity.CENTER
            // (not TOP) keeps the text inside the box even if a font reports odd padding.
            gravity = Gravity.CENTER
            maxLines = 2
            // The hub keeps ellipsis as its last resort; a Home quick tile clears it in
            // asQuick() so a word is never replaced by "…" (T23 H1/H2).
            ellipsize = android.text.TextUtils.TruncateAt.END
            setLineSpacing(0f, 1f)
            hyphenationFrequency = android.text.Layout.HYPHENATION_FREQUENCY_NONE
            // Greedy word wrapping (HIGH_QUALITY let Devanagari lines come out wider than
            // the column, which a centred label paints across its neighbours); a word still
            // wider than the column is broken instead of overflowing.
            // LineBreaker's constant (== Layout.BREAK_STRATEGY_SIMPLE == 0) is a compile-time
            // int, inlined, so it is safe below API 29; it satisfies lint's WrongConstant check.
            breakStrategy = android.graphics.text.LineBreaker.BREAK_STRATEGY_SIMPLE
        }
        inner.addView(
            labelView,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = SwStyle.dp(context, 8f) }
        )

        // B2-M1: at 200 % the badge does not fit the 48dp corridor, so it moves under the
        // label where the whole column is available. Same gold pill, same word, one line, and
        // it can no longer sit on the icon.
        if (proTagBelowLabel) {
            inner.addView(
                proTag,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = SwStyle.dp(context, 6f) }
            )
        }

        // 12dp is the brief's minimum between the tile top and the icon container; the badge
        // hangs in that band, so the tile never grows past its content (a bigger font grows
        // the band instead of clipping the badge).
        inner.setPadding(
            0,
            maxOf(SwStyle.dp(context, 2f), SwStyle.dp(context, 12f) - overhang),
            0,
            SwStyle.dp(context, 8f)
        )
    }

    fun bind(tool: SwTool) {
        this.tool = tool
        setImageResourceInternal(tool.icon)
        labelView.text = context.getString(tool.title)
        // One tag at most: Soon wins over PRO, and the tag is never dimmed.
        // A Pro build owns every tool, so no PRO tag is drawn there at all.
        val soon = tool.status == ToolStatus.SOON
        val showPro = tool.pro && !com.scanwhirl.app.util.ProGate.isPro(context)
        proTag.isVisible = showPro && !soon
        soonTag.isVisible = soon
        // Only the icon + label fade on a Soon tile; the tag stays readable.
        inner.alpha = if (soon) 0.55f else 1f
        alpha = 1f
        contentDescription = buildString {
            append(labelView.text)
            if (showPro) append(", ").append(context.getString(R.string.badge_pro))
            if (soon) append(", ").append(context.getString(R.string.tool_soon_tag))
        }
        // Soon tiles are no longer rendered by the hubs; the sheet stays reachable from the
        // catalogue. Wiring the tap here keeps every tile a real action.
        setOnClickListener { host?.launchTool(tool) }
    }

    /** A short label for the Home quick row (the tile keeps its full title elsewhere). */
    fun setLabel(text: CharSequence) {
        labelView.text = text
        contentDescription = buildString {
            append(text)
            // Same rule as bind(): a Pro build owns every tool, so no PRO is spoken or drawn.
            if (tool?.pro == true && !com.scanwhirl.app.util.ProGate.isPro(context)) {
                append(", ").append(context.getString(R.string.badge_pro))
            }
        }
    }

    /** The host that runs this tile's launch lambda (set by the screen that owns it). */
    var host: ToolHost? = null

    /**
     * Home quick row: five columns on a 360dp phone, so the column is narrower than the tool
     * grid. The geometry is the same (48dp container, 26dp glyph); the label is 11sp and may
     * use two lines — never smaller, because a 9sp Hindi label both reads badly and ran the
     * six labels together on the lead's phone (1.2.3-test3).
     */
    fun asQuick() {
        labelView.setTextSize(TypedValue.COMPLEX_UNIT_SP, QUICK_LABEL_SP)
        // T23-FIX-HOME-200 (H1/H2): a Home quick label is never truncated. On the device at
        // 200 % "Compress" became "Comp…" and "फ़ाइल छोटी करें" ended in "…" — the owner lost
        // the one word that names the tool. The tile grows instead.
        labelView.ellipsize = null
        // At 200 % a two-word Hindi label needs a third line in a narrow column; a taller
        // tile is honest, a dropped word is not. Normal sizes keep two.
        if (resources.configuration.fontScale >= 1.6f) labelView.maxLines = 3
        // The grid column already bounds the label. Extra inset breaks "Compress"
        // even at 100% on the 360dp five-slot row.
        labelView.setPadding(0, 0, 0, 0)
        // At 130 % the 72dp cell is ~2px short of "Compress". A hair of negative tracking
        // keeps the word whole without changing its 12sp size.
        if (resources.configuration.fontScale >= 1.25f &&
            resources.configuration.fontScale < 1.6f
        ) {
            labelView.letterSpacing = -0.02f
            // Horizontal condensation only; the 12sp accessibility size is unchanged.
            labelView.textScaleX = 0.94f
        }
        // 1.3.0 look (restored): the glyph plate and the name are centred in the tile's own
        // column, so a row of tiles reads as evenly distributed across the content gutter.
        // (W5c 63c5074f had pinned both to the left edge; that made the row look slid off
        // the screen and put the first plate at ~4dp instead of the 1.3.0 20dp.)
        inner.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        inner.setPadding(0, inner.paddingTop, 0, inner.paddingBottom)
        // Child-level gravity is what actually positions a fixed-width child in a vertical
        // LinearLayout; mGravity alone left the 48dp slot at x=0 in the 88dp quick column.
        (iconSlot.layoutParams as? LinearLayout.LayoutParams)?.gravity = Gravity.CENTER_HORIZONTAL
        labelView.gravity = Gravity.CENTER
    }

    /** Home only: a command glyph, not a second row of document-sized tiles. */
    fun asLibraryCommand() {
        val iconSize = SwStyle.dp(context, 24f)
        val well = SwStyle.dp(context, 34f)
        val badgeLane = if (proTag.parent === iconSlot && proTag.isVisible) {
            proTag.measuredHeight + SwStyle.dp(context, 2f)
        } else 0
        minimumHeight = SwStyle.dp(context, 48f)
        inner.setPadding(0, SwStyle.dp(context, 3f), 0, SwStyle.dp(context, 5f))
        iconSlot.layoutParams = (iconSlot.layoutParams as LinearLayout.LayoutParams).apply {
            height = well + badgeLane
        }
        iconBox.layoutParams = (iconBox.layoutParams as FrameLayout.LayoutParams).apply {
            height = well
        }
        iconBox.background = null
        iconView.layoutParams = (iconView.layoutParams as FrameLayout.LayoutParams).apply {
            width = iconSize
            height = iconSize
        }
        labelView.layoutParams = (labelView.layoutParams as LinearLayout.LayoutParams).apply {
            topMargin = SwStyle.dp(context, 3f)
        }
        labelView.letterSpacing = 0f
        labelView.textScaleX = 1f
        setOnFocusChangeListener { view, focused ->
            view.background = if (focused) SwStyle.focusOutline(context, 10f)
                else SwStyle.rounded(context, Color.TRANSPARENT, radiusDp = 10f)
        }
    }

    /**
     * 1.3.0 Tools-hub geometry (GPT-DESIGN-SPEC §3, `02_tools.png`):
     *
     *  - 48dp icon well, 14dp radius, `tok_surface_3`, with a centred 22dp `tok_accent` glyph;
     *  - a 10dp badge lane above the well: the gold PRO pill's top edge sits 10dp above the
     *    well and its end edge is flush with the well's end, overlapping it by 8dp;
     *  - label 13sp medium on a 17sp line, 8dp under the well, centred; English wraps to two
     *    lines, Hindi to three, and no label is ever ellipsized or cut;
     *  - the whole cell is the tap/focus target.
     *
     * The Home quick row and the editor rail keep the base geometry; only the hub calls this.
     */
    fun asHubTile() {
        hubStyle = true
        val well = SwStyle.dp(context, 48f)
        val lane = SwStyle.dp(context, 10f)
        val glyph = SwStyle.dp(context, 22f)

        // The badge is noninteractive: the tile's own label carries the Pro entitlement.
        proTag.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        proTag.typeface = SwType.semibold(context)
        proTag.setTextColor(SwStyle.color(context, R.color.tok_pro))
        proTag.letterSpacing = 0.02f
        proTag.gravity = Gravity.CENTER
        // The badge is a fixed 18dp pill; font padding would clip the 12sp word at the cap.
        proTag.includeFontPadding = false
        proTag.setPadding(SwStyle.dp(context, 6f), 0, SwStyle.dp(context, 6f), 0)
        val gold = SwStyle.color(context, R.color.tok_pro)
        // A quiet 1dp gold keyline: the same token at ~35% alpha, never a second colour.
        val keyline = (gold and 0x00FFFFFF) or (0x59 shl 24)
        proTag.background = SwStyle.rounded(
            context,
            SwStyle.color(context, R.color.tok_pro_soft),
            radiusDp = 999f,
            stroke = keyline
        )
        proTag.isClickable = false
        proTag.isFocusable = false
        proTag.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO

        // Reparent the badge into the icon slot: top-end corner of the well, end edge flush.
        (proTag.parent as? ViewGroup)?.removeView(proTag)
        iconSlot.addView(
            proTag,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                SwStyle.dp(context, 18f),
                Gravity.TOP or Gravity.END
            )
        )

        // A 10dp lane above the 48dp well, so the 18dp pill overlaps the well by 8dp.
        (iconSlot.layoutParams as LinearLayout.LayoutParams).height = lane + well
        (iconSlot.layoutParams as LinearLayout.LayoutParams).gravity = Gravity.CENTER_HORIZONTAL
        (iconSlot.layoutParams as LinearLayout.LayoutParams).width = well

        (iconBox.layoutParams as FrameLayout.LayoutParams).apply {
            width = well
            height = well
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        }
        iconBox.background = SwStyle.rounded(
            context, SwStyle.color(context, R.color.tok_surface_3), radiusDp = 14f
        )
        (iconView.layoutParams as FrameLayout.LayoutParams).apply {
            width = glyph
            height = glyph
        }
        if (tool != null) setImageResourceInternal(tool!!.icon)

        val labelParams = labelView.layoutParams as LinearLayout.LayoutParams
        labelParams.topMargin = SwStyle.dp(context, 8f)
        labelView.layoutParams = labelParams
        labelView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        labelView.typeface = SwType.medium(context)
        labelView.setTextColor(SwStyle.color(context, R.color.tok_text))
        // Never condense a hub label: the column count makes every word fit at its true width.
        labelView.textScaleX = 1f
        // Whole words only: no ellipsis. English gets two lines, Hindi three (a longer
        // Devanagari name must never be cut to hit an English line count).
        labelView.maxLines = if (com.scanwhirl.app.util.AppLanguage.showingHindi(context)) 3 else 2
        labelView.ellipsize = null
        labelView.gravity = Gravity.CENTER
        // 17sp line height: compensate the typeface's natural line with extra leading.
        val fm = labelView.paint.fontMetricsInt
        val natural = (fm.descent - fm.ascent).toFloat()
        labelView.setLineSpacing(
            (SwStyle.dp(context, 17f) - natural).coerceAtLeast(0f), 1f
        )

        inner.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        inner.setPadding(0, 0, 0, 0)
        background = SwStyle.rounded(context, Color.TRANSPARENT, radiusDp = 14f)
        foreground = RippleDrawable(
            ColorStateList.valueOf(SwStyle.color(context, R.color.sw_cyan_soft)),
            null,
            SwStyle.rounded(context, SwStyle.color(context, R.color.tok_text), radiusDp = 14f)
        )
        minimumHeight = SwStyle.dp(context, 48f)
    }

    /** Shell-only paint: leaves label, badge, focus, measured grid and launch unchanged. */
    internal fun restyleHubWell(fill: Int) {
        iconBox.background = SwStyle.rounded(context, fill, 9f, stroke = SwStyle.color(context, R.color.tok_line))
    }

    /**
     * Query only: the existing tool becomes one full-width command. The title, original icon,
     * entitlement and bind() launch stay on the same tile; only its layout changes.
     */
    internal fun asSearchResult(purpose: String?, leadingMatch: Boolean) {
        fun dp(value: Float) = SwStyle.dp(context, value)
        val rowRadius = 12f
        val well = dp(40f)
        val glyph = dp(24f)

        inner.removeAllViews()
        (proTag.parent as? ViewGroup)?.removeView(proTag)
        (soonTag.parent as? ViewGroup)?.removeView(soonTag)
        inner.orientation = LinearLayout.HORIZONTAL
        inner.gravity = Gravity.CENTER_VERTICAL
        inner.setPaddingRelative(dp(12f), dp(8f), dp(12f), dp(8f))
        inner.addView(iconSlot, LinearLayout.LayoutParams(well, well))
        iconBox.layoutParams = FrameLayout.LayoutParams(well, well, Gravity.CENTER)
        iconBox.background = SwStyle.rounded(
            context, SwStyle.color(context, R.color.tok_surface_3), radiusDp = 11f
        )
        iconView.layoutParams = FrameLayout.LayoutParams(glyph, glyph, Gravity.CENTER)
        hubStyle = true
        tool?.let { setImageResourceInternal(it.icon) }

        val words = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        labelView.gravity = Gravity.START
        labelView.setTextSize(TypedValue.COMPLEX_UNIT_SP, SwType.BODY_SP)
        labelView.typeface = if (leadingMatch) SwType.bold(context) else SwType.semibold(context)
        labelView.setTextColor(SwStyle.color(context, R.color.tok_text))
        labelView.maxLines = Int.MAX_VALUE
        labelView.ellipsize = null
        words.addView(labelView, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        if (purpose != null) {
            words.addView(
                SwStyle.text(context, 13f, SwStyle.color(context, R.color.tok_text_2), metadata = true).apply {
                    text = purpose
                    gravity = Gravity.START
                },
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(4f) }
            )
            // The whole row remains one accessible button. Keep the canonical title first.
            contentDescription = "${contentDescription}, $purpose"
        }
        inner.addView(words, LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
        ).apply { marginStart = dp(12f) })
        inner.addView(proTag, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = dp(8f) })
        inner.addView(ImageView(context).apply {
            setImageResource(R.drawable.ic_sym_chevron_right)
            imageTintList = ColorStateList.valueOf(SwStyle.color(context, R.color.tok_text_2))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(dp(18f), dp(18f)).apply { marginStart = dp(8f) })

        val surface = SwStyle.color(context, R.color.tok_surface_2)
        val rest = SwStyle.rounded(context, surface, radiusDp = rowRadius)
        val focus = SwStyle.rounded(
            context, surface, radiusDp = rowRadius,
            stroke = SwStyle.color(context, R.color.tok_boundary), strokeDp = 2f
        )
        background = rest
        setOnFocusChangeListener { view, focused -> view.background = if (focused) focus else rest }
        foreground = RippleDrawable(
            ColorStateList.valueOf(SwStyle.color(context, R.color.sw_cyan_soft)),
            null,
            SwStyle.rounded(context, Color.WHITE, radiusDp = rowRadius)
        )
        minimumHeight = dp(56f)
    }

    /**
     * VQA V023: on a 640dp-tall phone (the API 24 leg) a 94dp tile pushes the second row's
     * labels under the dock. Reclaim the badge band and the generous gaps: the 48dp icon
     * container, the whole label and the 48dp touch target all stay; only empty space goes.
     */
    fun compact() {
        val d = resources.displayMetrics.density
        inner.setPadding(
            SwStyle.dp(context, 4f), (2f * d).toInt(),
            SwStyle.dp(context, 4f), (2f * d).toInt()
        )
        // Keep a 4dp band above the 48dp plate so the PRO word still clears the glyph.
        (iconSlot.layoutParams as LinearLayout.LayoutParams).height = (52f * d).toInt()
        (labelView.layoutParams as LinearLayout.LayoutParams).topMargin = (2f * d).toInt()
    }

    private fun setImageResourceInternal(res: Int) {
        iconView.setImageResource(res)
        iconView.imageTintList = ColorStateList.valueOf(
            SwStyle.color(
                context,
                when {
                    tool?.status == ToolStatus.SOON -> R.color.text_hologram_dim
                    hubStyle -> R.color.tok_accent
                    else -> R.color.cyan_primary
                }
            )
        )
    }

    private fun tagView(context: Context, text: String, gold: Boolean): TextView =
        SwStyle.text(
            context,
            12f,
            SwStyle.color(context, if (gold) R.color.tok_pro else R.color.text_hologram_dim),
            bold = true,
            letterSpacing = if (gold) 0.06f else 0f
        ).apply {
            this.text = text
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            // A badge is one line: the words are never broken across lines (B2-M1).
            maxLines = 1
            ellipsize = null
            if (gold) {
                // 1.4.0 R1: ONE Pro badge size — 18dp tall, 12sp/700, tok_pro on tok_pro_soft.
                minimumHeight = SwStyle.dp(context, SwStyle.PRO_BADGE_HEIGHT_DP)
                includeFontPadding = false
                setPadding(
                    SwStyle.dp(context, 6f), 0, SwStyle.dp(context, 6f), 0
                )
            } else {
                setPadding(
                    SwStyle.dp(context, 6f), SwStyle.dp(context, 1f),
                    SwStyle.dp(context, 6f), SwStyle.dp(context, 1f)
                )
            }
            background = if (gold) {
                val ready = SwStyle.color(context, R.color.tok_pro)
                SwStyle.pill(
                    context,
                    ready,
                    SwStyle.color(context, R.color.tok_pro_soft),
                    androidx.core.graphics.ColorUtils.setAlphaComponent(ready, 0x59)
                )
            } else {
                SwStyle.rounded(
                    context,
                    Color.TRANSPARENT,
                    radiusDp = 5f,
                    stroke = SwStyle.color(context, R.color.sw_field_border)
                )
            }
        }

    /** Unavailable actions are visibly greyed (38%), never a silent dead tap. */
    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        alpha = if (enabled) 1f else 0.38f
    }

    private companion object {
        /** The label's size in the tool grids (the hub, the stamp editor). */
        const val LABEL_SP = 12f

        /** The Home quick row's floor: never smaller, two lines instead. */
        const val QUICK_LABEL_SP = 12f
    }
}
