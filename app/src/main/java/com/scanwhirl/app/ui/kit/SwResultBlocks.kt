package com.scanwhirl.app.ui.kit

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.isVisible
import com.scanwhirl.app.R

/** The three semantic tones a result block may carry. Meaning is always paired with text. */
enum class SwTone { NEUTRAL, OK, WARN, DANGER }

/**
 * C6 — the truthful outcome block: at most one 24dp status icon and a 24sp/700 headline.
 * No hero ornament and no generic "PDF ready" when the task knows better.
 */
class SwOutcomeBlock @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : LinearLayout(context, attrs) {

    val iconView: ImageView
    val titleView: TextView
    val detailView: TextView

    init {
        id = R.id.swOutcomeBlock
        orientation = VERTICAL
        val row = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        iconView = ImageView(context).apply {
            id = R.id.swOutcomeIcon
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            visibility = View.GONE
        }
        row.addView(
            iconView,
            LayoutParams(SwStyle.dp(context, 24f), SwStyle.dp(context, 24f)).apply {
                marginEnd = SwStyle.dp(context, 12f)
            }
        )
        titleView = SwStyle.text(
            context, SwType.RESULT_TITLE_SP, SwStyle.color(context, R.color.tok_text),
            bold = true
        ).apply {
            id = R.id.swOutcomeTitle
            maxLines = 3
            ellipsize = null
            hyphenationFrequency = android.text.Layout.HYPHENATION_FREQUENCY_NONE
            breakStrategy = android.graphics.text.LineBreaker.BREAK_STRATEGY_SIMPLE
            setLineSpacing(0f, 1.05f)
        }
        row.addView(titleView, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        addView(row, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        detailView = SwStyle.text(
            context, SwType.BODY_SP, SwStyle.color(context, R.color.tok_text_2)
        ).apply {
            id = R.id.swOutcomeDetail
            maxLines = 3
            ellipsize = null
            hyphenationFrequency = android.text.Layout.HYPHENATION_FREQUENCY_NONE
            visibility = View.GONE
        }
        addView(
            detailView,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = SwStyle.dp(context, 4f)
            }
        )
    }

    fun bind(
        title: CharSequence,
        detail: CharSequence? = null,
        iconRes: Int? = null,
        tone: SwTone = SwTone.NEUTRAL
    ): SwOutcomeBlock = apply {
        titleView.text = title
        if (detail.isNullOrBlank()) {
            detailView.visibility = View.GONE
        } else {
            detailView.text = detail
            detailView.visibility = View.VISIBLE
        }
        if (iconRes == null) {
            iconView.visibility = View.GONE
            titleView.setPadding(0, 0, 0, 0)
        } else {
            iconView.setImageResource(iconRes)
            iconView.imageTintList = android.content.res.ColorStateList.valueOf(toneColour(tone))
            iconView.visibility = View.VISIBLE
        }
        contentDescription = if (detail.isNullOrBlank()) title else "$title. $detail"
    }

    private fun toneColour(tone: SwTone): Int = SwStyle.color(
        context,
        when (tone) {
            SwTone.OK -> R.color.tok_ok
            SwTone.WARN -> R.color.tok_warn
            SwTone.DANGER -> R.color.tok_danger
            SwTone.NEUTRAL -> R.color.tok_accent
        }
    )
}

/**
 * C6 — essential measured facts. A label is 14sp/500 secondary ink, a value 16sp/600 primary
 * ink; at 320dp/font 2.0 a row stacks label above value instead of squeezing either. Values stay
 * whole: [Fact.comparison] uses non-breaking spaces inside each measurement.
 */
class SwFactsBlock @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : LinearLayout(context, attrs) {

    data class Fact(
        val label: CharSequence,
        val value: CharSequence,
        val tone: SwTone = SwTone.NEUTRAL
    ) {
        companion object {
            private const val NBSP = '\u00A0'

            /** "1.8 MB → 420 KB" with each measurement unbreakable. */
            fun comparison(label: CharSequence, before: CharSequence, after: CharSequence): Fact =
                Fact(label, "${before.tight()} → ${after.tight()}")

            private fun CharSequence.tight(): String = toString().replace(' ', NBSP)
        }
    }

    init {
        id = R.id.swFactsBlock
        orientation = VERTICAL
    }

    fun setFacts(facts: List<Fact>): SwFactsBlock = apply {
        removeAllViews()
        facts.forEach { fact -> addFact(fact) }
    }

    fun addFact(fact: Fact): SwFactsBlock = apply {
        val row = FactRow(context)
        row.bind(fact)
        addView(
            row,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = if (childCount == 0) 0 else SwStyle.dp(context, 8f)
            }
        )
    }

    private class FactRow(context: Context) : ViewGroup(context) {
        private val labelView = SwStyle.text(
            context, SwType.LABEL_SP, SwStyle.color(context, R.color.tok_text_2)
        ).apply {
            typeface = SwType.medium(context)
            maxLines = 2
            ellipsize = null
            hyphenationFrequency = android.text.Layout.HYPHENATION_FREQUENCY_NONE
        }
        private val valueView = SwStyle.text(
            context, SwType.BODY_SP, SwStyle.color(context, R.color.tok_text), bold = true
        ).apply {
            maxLines = 3
            ellipsize = null
            hyphenationFrequency = android.text.Layout.HYPHENATION_FREQUENCY_NONE
            breakStrategy = android.graphics.text.LineBreaker.BREAK_STRATEGY_SIMPLE
        }
        private val iconView = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            visibility = View.GONE
        }
        private var stacked = false

        init {
            labelView.gravity = Gravity.CENTER_VERTICAL
            valueView.gravity = Gravity.CENTER_VERTICAL
            addView(iconView)
            addView(labelView)
            addView(valueView)
        }

        override fun generateDefaultLayoutParams(): LayoutParams =
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)

        fun bind(fact: SwFactsBlock.Fact) {
            labelView.text = fact.label
            valueView.text = fact.value
            valueView.setTextColor(
                SwStyle.color(
                    context,
                    when (fact.tone) {
                        SwTone.OK -> R.color.tok_text
                        SwTone.WARN -> R.color.tok_warn
                        SwTone.DANGER -> R.color.tok_danger
                        SwTone.NEUTRAL -> R.color.tok_text
                    }
                )
            )
            when (fact.tone) {
                SwTone.NEUTRAL -> iconView.visibility = View.GONE
                SwTone.OK -> {
                    iconView.setImageResource(R.drawable.ic_sym_check_circle)
                    iconView.imageTintList = android.content.res.ColorStateList.valueOf(
                        SwStyle.color(context, R.color.tok_ok)
                    )
                    iconView.visibility = View.VISIBLE
                }
                SwTone.WARN -> {
                    iconView.setImageResource(R.drawable.ic_sw_warning)
                    iconView.imageTintList = android.content.res.ColorStateList.valueOf(
                        SwStyle.color(context, R.color.tok_warn)
                    )
                    iconView.visibility = View.VISIBLE
                }
                SwTone.DANGER -> {
                    iconView.setImageResource(R.drawable.ic_sym_error)
                    iconView.imageTintList = android.content.res.ColorStateList.valueOf(
                        SwStyle.color(context, R.color.tok_danger)
                    )
                    iconView.visibility = View.VISIBLE
                }
            }
            contentDescription = "${fact.label}: ${fact.value}"
            requestLayout()
        }

        override fun onMeasure(widthSpec: Int, heightSpec: Int) {
            val available = (MeasureSpec.getSize(widthSpec) - paddingLeft - paddingRight)
                .coerceAtLeast(1)
            val iconW = if (iconView.visibility == View.VISIBLE) {
                SwStyle.dp(context, 16f) + SwStyle.dp(context, 6f)
            } else {
                0
            }
            val gap = SwStyle.dp(context, 12f)
            labelView.measure(
                MeasureSpec.makeMeasureSpec(available, MeasureSpec.AT_MOST),
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            )
            valueView.measure(
                MeasureSpec.makeMeasureSpec(available, MeasureSpec.AT_MOST),
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            )
            if (iconView.visibility == View.VISIBLE) {
                val size = SwStyle.dp(context, 16f)
                iconView.measure(
                    MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY)
                )
            }
            val sideBySide = labelView.measuredWidth + gap + valueView.measuredWidth + iconW
            stacked = sideBySide > available
            if (stacked) {
                labelView.measure(
                    MeasureSpec.makeMeasureSpec(available, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
                )
                valueView.measure(
                    MeasureSpec.makeMeasureSpec(available, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
                )
            }
            val height = if (stacked) {
                labelView.measuredHeight + SwStyle.dp(context, 2f) + valueView.measuredHeight
            } else {
                maxOf(labelView.measuredHeight, valueView.measuredHeight, iconView.measuredHeight)
            }
            setMeasuredDimension(available, height)
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val iconW = if (iconView.visibility == View.VISIBLE) {
                SwStyle.dp(context, 16f) + SwStyle.dp(context, 6f)
            } else {
                0
            }
            if (iconView.visibility == View.VISIBLE) {
                val size = SwStyle.dp(context, 16f)
                iconView.layout(0, 0, size, size)
            }
            if (stacked) {
                labelView.layout(iconW, 0, width, labelView.measuredHeight)
                val top = labelView.measuredHeight + SwStyle.dp(context, 2f)
                valueView.layout(0, top, width, top + valueView.measuredHeight)
            } else {
                labelView.layout(iconW, 0, iconW + labelView.measuredWidth, height)
                valueView.layout(
                    width - valueView.measuredWidth, 0, width, height
                )
            }
        }
    }
}

/**
 * C6 — the location receipt. `tok_surface_2`, 12dp radius, 12dp padding, a 20dp icon and a
 * 16sp/700 title over a 14sp/400 filename/path. Neutral for an unsaved copy; the host states the
 * success outcome separately, never by turning a receipt into a button.
 */
class SwReceiptBlock @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : LinearLayout(context, attrs) {

    val iconView: ImageView
    val titleView: TextView
    val detailView: TextView
    val actionView: TextView

    init {
        id = R.id.swReceiptBlock
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = SwStyle.rounded(
            context,
            SwStyle.color(context, R.color.tok_surface_2),
            SwStyle.RADIUS_CONTROL_DP
        )
        val pad = SwStyle.dp(context, 12f)
        setPadding(pad, pad, pad, pad)

        iconView = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        addView(
            iconView,
            LayoutParams(SwStyle.dp(context, 20f), SwStyle.dp(context, 20f)).apply {
                marginEnd = SwStyle.dp(context, 12f)
            }
        )

        val texts = LinearLayout(context).apply { orientation = VERTICAL }
        titleView = SwStyle.text(
            context, SwType.BODY_SP, SwStyle.color(context, R.color.tok_text), bold = true
        ).apply {
            maxLines = 2
            ellipsize = null
            hyphenationFrequency = android.text.Layout.HYPHENATION_FREQUENCY_NONE
        }
        detailView = SwStyle.text(
            context, SwType.LABEL_SP, SwStyle.color(context, R.color.tok_text_2)
        ).apply {
            maxLines = 3
            ellipsize = null
            hyphenationFrequency = android.text.Layout.HYPHENATION_FREQUENCY_NONE
            breakStrategy = android.graphics.text.LineBreaker.BREAK_STRATEGY_SIMPLE
        }
        texts.addView(titleView)
        texts.addView(
            detailView,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = SwStyle.dp(context, 2f)
            }
        )
        addView(texts, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))

        actionView = SwStyle.text(
            context, SwType.LABEL_SP, SwStyle.color(context, R.color.tok_accent), bold = true
        ).apply {
            gravity = Gravity.CENTER
            minHeight = SwStyle.dp(context, 48f)
            minWidth = SwStyle.dp(context, 48f)
            setPadding(SwStyle.dp(context, 8f), 0, 0, 0)
            visibility = GONE
            SwStyle.asButton(this)
        }
        addView(actionView, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
    }

    fun bind(
        title: CharSequence,
        detail: CharSequence? = null,
        iconRes: Int = R.drawable.ic_sw_saved
    ): SwReceiptBlock = apply {
        iconView.setImageResource(iconRes)
        iconView.imageTintList = android.content.res.ColorStateList.valueOf(
            SwStyle.color(context, R.color.tok_text_2)
        )
        titleView.text = title
        detailView.text = detail?.toString().orEmpty()
        detailView.visibility = if (detail.isNullOrBlank()) GONE else VISIBLE
        contentDescription = if (detail.isNullOrBlank()) title else "$title, $detail"
    }

    fun setAction(label: CharSequence, onClick: (() -> Unit)?): SwReceiptBlock = apply {
        actionView.text = label
        actionView.isVisible = true
        actionView.isClickable = onClick != null
        actionView.setOnClickListener { onClick?.invoke() }
        contentDescription = "${titleView.text}, ${detailView.text}, $label"
    }
}

/**
 * C6 — expandable proof. One 16dp card with 12dp inner padding, an aspect-fit preview on
 * `tok_canvas`, 14sp/500 captions with 8dp room and one 48dp-named entry to expand. A paired
 * comparison stays inline (120dp image area) with the same scale and crop; the host opens the
 * full before/after when detail is needed.
 */
class SwPreviewCard @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : LinearLayout(context, attrs) {

    val imageView: ImageView
    val beforeView: ImageView
    val afterView: ImageView
    val captionView: TextView
    val beforeCaption: TextView
    val afterCaption: TextView
    val toggle: TextView
    private val singlePane: FrameLayout
    private val pair: LinearLayout
    private val captionPair: LinearLayout
    private var expandable = false
    private var inPlace = true
    private var expanded = false
    private var onToggle: ((Boolean) -> Unit)? = null
    private var singleCaption: CharSequence = ""

    var isExpanded: Boolean
        get() = expanded
        set(value) {
            expanded = value
            paintSize()
        }

    init {
        id = R.id.swPreviewCard
        orientation = VERTICAL
        val outer = SwStyle.dp(context, 12f)
        setPadding(outer, outer, outer, outer)
        background = SwStyle.rounded(
            context,
            SwStyle.color(context, R.color.tok_surface),
            SwStyle.RADIUS_CARD_DP,
            stroke = SwStyle.color(context, R.color.tok_line)
        )

        singlePane = FrameLayout(context).apply {
            background = SwStyle.rounded(
                context,
                SwStyle.color(context, R.color.tok_canvas),
                12f
            )
        }
        imageView = ImageView(context).apply {
            id = R.id.swPreviewImage
            scaleType = ImageView.ScaleType.FIT_CENTER
            adjustViewBounds = false
        }
        singlePane.addView(
            imageView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            ).apply { setMargins(outer, outer, outer, outer) }
        )
        addView(singlePane, LayoutParams(LayoutParams.MATCH_PARENT, SwStyle.dp(context, 160f)))
        singlePane.isClickable = false

        pair = LinearLayout(context).apply {
            orientation = HORIZONTAL
            visibility = GONE
        }
        fun pane(id: Int): Pair<FrameLayout, ImageView> {
            val frame = FrameLayout(context).apply {
                background = SwStyle.rounded(
                    context,
                    SwStyle.color(context, R.color.tok_canvas),
                    12f
                )
            }
            val image = ImageView(context).apply {
                this.id = id
                scaleType = ImageView.ScaleType.FIT_CENTER
            }
            frame.addView(
                image,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                ).apply { setMargins(8, 8, 8, 8) }
            )
            return frame to image
        }
        val before = pane(R.id.swPreviewBefore)
        val after = pane(R.id.swPreviewAfter)
        beforeView = before.second
        afterView = after.second
        pair.addView(before.first, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        pair.addView(after.first, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply {
            marginStart = SwStyle.dp(context, 8f)
        })
        addView(pair, LayoutParams(LayoutParams.MATCH_PARENT, SwStyle.dp(context, 120f)))

        val captions = LinearLayout(context).apply {
            orientation = HORIZONTAL
            visibility = GONE
        }
        captionPair = captions
        beforeCaption = captionText()
        afterCaption = captionText().apply { gravity = Gravity.END }
        captions.addView(beforeCaption, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        captions.addView(afterCaption, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = SwStyle.dp(context, 8f)
        })
        addView(captions, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = SwStyle.dp(context, 8f)
        })

        captionView = captionText().apply { id = R.id.swPreviewCaption }
        addView(captionView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = SwStyle.dp(context, 8f)
        })

        toggle = SwStyle.text(
            context, SwType.LABEL_SP, SwStyle.color(context, R.color.tok_accent), bold = true
        ).apply {
            id = R.id.swPreviewToggle
            gravity = Gravity.CENTER
            minHeight = SwStyle.dp(context, 48f)
            setPadding(SwStyle.dp(context, 8f), 0, SwStyle.dp(context, 8f), 0)
            visibility = GONE
            SwStyle.asButton(this)
        }
        addView(toggle, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = SwStyle.dp(context, 4f)
        })

        setOnClickListener { if (expandable) toggleExpanded() }
        isClickable = false
        isFocusable = false
    }

    private fun captionText(): TextView = SwStyle.text(
        context, SwType.LABEL_SP, SwStyle.color(context, R.color.tok_text_2)
    ).apply {
        maxLines = 2
        ellipsize = null
        hyphenationFrequency = android.text.Layout.HYPHENATION_FREQUENCY_NONE
    }

    fun setSingle(
        drawable: Drawable?,
        caption: CharSequence,
        contentDescription: CharSequence = caption
    ): SwPreviewCard = apply {
        singleCaption = caption
        singlePane.isVisible = true
        pair.isVisible = false
        captionPair.isVisible = false
        imageView.setImageDrawable(drawable)
        imageView.contentDescription = contentDescription
        captionView.text = caption
        captionView.isVisible = caption.isNotBlank()
        paintSize()
        updateDescription()
    }

    fun setComparison(
        before: Drawable?,
        after: Drawable?,
        captionBefore: CharSequence,
        captionAfter: CharSequence
    ): SwPreviewCard = apply {
        singlePane.isVisible = false
        pair.isVisible = true
        beforeView.setImageDrawable(before)
        afterView.setImageDrawable(after)
        beforeCaption.text = captionBefore
        afterCaption.text = captionAfter
        beforeView.contentDescription = captionBefore
        afterView.contentDescription = captionAfter
        captionView.isVisible = false
        captionPair.isVisible = true
        expanded = false
        paintSize()
        updateDescription()
    }

    /**
     * [inPlace] grows the card itself; otherwise the host opens a full-screen proof and this card
     * stays compact. Either way the card is the single 48dp+ entry, named for TalkBack.
     */
    fun setExpandable(
        enabled: Boolean,
        inPlace: Boolean = true,
        onToggle: ((Boolean) -> Unit)? = null
    ): SwPreviewCard = apply {
        expandable = enabled
        this.inPlace = inPlace
        this.onToggle = onToggle
        toggle.visibility = if (enabled && inPlace) VISIBLE else GONE
        isClickable = enabled
        isFocusable = enabled
        toggle.isClickable = false
        toggle.isFocusable = false
        toggle.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        paintSize()
        updateDescription()
    }

    fun hidePreview(): SwPreviewCard = apply { visibility = GONE }

    private fun toggleExpanded() {
        val next = !expanded
        expanded = next
        if (inPlace) paintSize()
        updateDescription()
        onToggle?.invoke(next)
    }

    private fun paintSize() {
        val toggleText = if (expanded) {
            context.getString(R.string.kit_collapse_preview)
        } else {
            context.getString(R.string.kit_expand_preview)
        }
        toggle.text = toggleText
        singlePane.layoutParams = (singlePane.layoutParams as LayoutParams).apply {
            height = SwStyle.dp(
                context,
                if (expanded) 320f else 160f
            )
        }
        pair.layoutParams = (pair.layoutParams as LayoutParams).apply {
            height = SwStyle.dp(context, if (expanded) 200f else 120f)
        }
        requestLayout()
    }

    private fun updateDescription() {
        val spoken = if (pair.isVisible) {
            "${beforeCaption.text}, ${afterCaption.text}"
        } else {
            singleCaption
        }
        contentDescription = when {
            expandable && expanded ->
                "${context.getString(R.string.kit_collapse_preview)}, $spoken"
            expandable -> "${context.getString(R.string.kit_expand_preview)}, $spoken"
            else -> spoken
        }
    }
}

/**
 * C6 — the action area. It IS C1 (one pinned primary in its own layout space); [moreButton] is
 * the single 48dp header trigger the host places beside the task title, not a second button in
 * the bar. Secondary actions live in the More sheet, never in this dock.
 */
class SwResultActionArea @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : SwPrimaryBar(context, attrs) {

    init {
        id = R.id.swResultActions
    }

    /** A 48dp icon trigger for the header. The host owns placing it and opening the sheet. */
    fun createMoreButton(): View = SwStyle.iconButton(
        context,
        R.drawable.ic_sw_more,
        SwStyle.color(context, R.color.tok_text_2)
    ).apply {
        contentDescription = context.getString(R.string.kit_more)
    }
}
