package com.scanwhirl.app.ui.kit

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import com.scanwhirl.app.R

/**
 * C3 — the one page pager.
 *
 * Centred, wrap-content, bounded: at most 244dp or the parent width minus 32dp, never a
 * full-bleed capsule. 48dp square arrow targets with 20dp glyphs, a 14sp/700 counter and one
 * `tok_surface_2` track at 12dp radius. There is no separate round backing per arrow and no fake
 * selected arrow: the current page is text with a spoken position.
 *
 * A long localized counter moves to its own centred line above the same bounded arrows instead
 * of being cropped. Review can pass a different counter ("1 of 2 to check") and keep the actual
 * page identity separate. The pager is interactive only; a passive proof caption is plain text.
 */
class SwPagePager @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {

    val previousButton: ImageButton
    val nextButton: ImageButton
    val counterView: TextView
    private val stackedPrevious: ImageButton
    private val stackedNext: ImageButton
    private val counterStacked: TextView
    private val singleRow: LinearLayout
    private val stacked: LinearLayout
    private val stackedArrows: LinearLayout

    var onPrevious: (() -> Unit)? = null
    var onNext: (() -> Unit)? = null

    /** When set, the counter itself is a 48dp named "Go to page" action. */
    var onJump: (() -> Unit)? = null
        set(value) {
            field = value
            configureCounterAction()
        }

    var page: Int = 1
        private set
    var pageCount: Int = 1
        private set

    /** Single-page documents need no interactive pager; hosts can keep it for review counts. */
    var hideOnSinglePage: Boolean = true

    private var horizontalGutterDp: Float = 32f

    private var stackedMode = false
    private var customCounter = false
    private var spokenCounter: CharSequence = ""

    init {
        id = R.id.swPagePager
        background = SwStyle.rounded(
            context,
            SwStyle.color(context, R.color.tok_surface_2),
            SwStyle.RADIUS_CONTROL_DP,
            stroke = SwStyle.color(context, R.color.tok_line)
        )
        val padH = SwStyle.dp(context, 8f)
        val padV = SwStyle.dp(context, 4f)

        previousButton = arrow(R.drawable.ic_sym_chevron_right, R.string.kit_previous_page, 180f)
        nextButton = arrow(R.drawable.ic_sym_chevron_right, R.string.kit_next_page, 0f)
        stackedPrevious = arrow(R.drawable.ic_sym_chevron_right, R.string.kit_previous_page, 180f)
        stackedNext = arrow(R.drawable.ic_sym_chevron_right, R.string.kit_next_page, 0f)
        previousButton.setOnClickListener { onPrevious?.invoke() }
        nextButton.setOnClickListener { onNext?.invoke() }
        stackedPrevious.setOnClickListener { onPrevious?.invoke() }
        stackedNext.setOnClickListener { onNext?.invoke() }

        counterView = counter(R.id.swPagerCounter)
        counterStacked = counter(R.id.swPagerCounterStacked).apply {
            minHeight = SwStyle.dp(context, 48f)
        }

        singleRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(padH, padV, padH, padV)
            addView(previousButton)
            addView(counterView)
            addView(nextButton)
        }
        stackedArrows = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            addView(stackedPrevious)
            addView(stackedNext)
        }
        stacked = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(padH, padV, padH, padV)
            addView(counterStacked)
            addView(stackedArrows)
            isVisible = false
        }
        addView(singleRow)
        addView(stacked)
        configureCounterAction()
    }

    private fun counter(idRes: Int): TextView = SwStyle.text(
        context, SwType.LABEL_SP, SwStyle.color(context, R.color.tok_text), bold = true
    ).apply {
        id = idRes
        gravity = Gravity.CENTER
        minWidth = SwStyle.dp(context, 48f)
        minHeight = SwStyle.dp(context, 48f)
        maxLines = 2
        ellipsize = null
        includeFontPadding = com.scanwhirl.app.util.AppLanguage.showingHindi(context)
        setPadding(SwStyle.dp(context, 4f), 0, SwStyle.dp(context, 4f), 0)
    }

    private fun arrow(iconRes: Int, descriptionRes: Int, rotationDeg: Float): ImageButton =
        ImageButton(context).apply {
            setImageResource(iconRes)
            rotation = rotationDeg
            background = SwStyle.rounded(context, Color.TRANSPARENT, 999f)
            val size = SwStyle.dp(context, 48f)
            layoutParams = LinearLayout.LayoutParams(size, size)
            scaleType = android.widget.ImageView.ScaleType.CENTER_INSIDE
            setPadding(
                SwStyle.dp(context, 14f), SwStyle.dp(context, 14f),
                SwStyle.dp(context, 14f), SwStyle.dp(context, 14f)
            )
            contentDescription = context.getString(descriptionRes)
            SwMotion.press(this)
        }

    /** 1-based page index and a whole page count. */
    fun bind(index: Int, count: Int): SwPagePager = apply {
        page = index.coerceAtLeast(1)
        pageCount = count.coerceAtLeast(0)
        customCounter = false
        counterView.text = context.getString(R.string.kit_page_counter, page, pageCount)
        counterStacked.text = counterView.text
        spokenCounter = context.getString(R.string.kit_page_of, page, pageCount)
        updateCounterDescription()
        setArrowEnabled(previousButton, page > 1, 180f)
        setArrowEnabled(stackedPrevious, page > 1, 180f)
        setArrowEnabled(nextButton, page < pageCount, 0f)
        setArrowEnabled(stackedNext, page < pageCount, 0f)
        isVisible = !hideOnSinglePage || pageCount > 1
        requestLayout()
    }

    /** An inline pager can share the edit row's gutter without shrinking the buttons. */
    fun useInlineTrack() {
        horizontalGutterDp = 0f
        for (track in listOf(singleRow, stacked)) {
            track.setPadding(0, track.paddingTop, 0, track.paddingBottom)
        }
    }

    /**
     * Review's affected-item count is not a page identity: pass "1 of 2 to check" as the visible
     * and spoken counter. The pager keeps its own bounded arrow buttons.
     */
    fun setCounter(visible: CharSequence, spoken: CharSequence): SwPagePager = apply {
        customCounter = true
        counterView.text = visible
        counterStacked.text = visible
        spokenCounter = spoken
        isVisible = true
        configureCounterAction()
        requestLayout()
    }

    fun setNavigationEnabled(canGoBack: Boolean, canGoForward: Boolean): SwPagePager = apply {
        setArrowEnabled(previousButton, canGoBack, 180f)
        setArrowEnabled(stackedPrevious, canGoBack, 180f)
        setArrowEnabled(nextButton, canGoForward, 0f)
        setArrowEnabled(stackedNext, canGoForward, 0f)
    }

    private fun setArrowEnabled(button: ImageButton, enabled: Boolean, rotation: Float) {
        button.isEnabled = enabled
        button.isClickable = enabled
        button.alpha = 1f
        button.imageTintList = ColorStateList.valueOf(
            SwStyle.color(context, if (enabled) R.color.tok_text else R.color.tok_chevron)
        )
        // The glyphs are two copies of the right chevron; a disabled one keeps its position.
        button.rotation = rotation
    }

    private fun configureCounterAction() {
        val jump = onJump
        val action = jump != null
        for (counter in listOf(counterView, counterStacked)) {
            // Android sets the clickable flag even for a null listener. Set it last.
            counter.setOnClickListener(jump?.let { callback -> View.OnClickListener { callback() } })
            counter.isClickable = action
            counter.isFocusable = action
            counter.background = if (action) {
                SwStyle.selectableRow(context, radiusDp = 8f)
            } else {
                null
            }
            if (action) {
                counter.minHeight = SwStyle.dp(context, 48f)
                SwStyle.asButton(counter)
            } else {
                ViewCompat.setAccessibilityDelegate(counter, null)
            }
        }
        updateCounterDescription()
    }

    private fun updateCounterDescription() {
        val description = if (onJump == null) {
            spokenCounter
        } else {
            val label = context.getString(R.string.kit_page_jump)
            if (spokenCounter.isBlank()) label else "$spokenCounter, $label"
        }
        counterView.contentDescription = description
        counterStacked.contentDescription = description
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val parentWidth = MeasureSpec.getSize(widthSpec)
        val cap = minOf(
            SwStyle.dp(context, 244f),
            if (parentWidth > 0) parentWidth - SwStyle.dp(context, horizontalGutterDp) else Int.MAX_VALUE
        ).coerceAtLeast(SwStyle.dp(context, 120f))
        val unlimited = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        counterView.measure(unlimited, unlimited)
        val intrinsic = previousButton.layoutParams.width +
            nextButton.layoutParams.width +
            counterView.measuredWidth +
            singleRow.paddingLeft + singleRow.paddingRight
        stackedMode = intrinsic > cap || counterView.lineCount > 1
        singleRow.isVisible = !stackedMode
        stacked.isVisible = stackedMode

        val target = if (stackedMode) stacked else singleRow
        target.measure(
            MeasureSpec.makeMeasureSpec(cap, MeasureSpec.AT_MOST),
            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        )
        setMeasuredDimension(target.measuredWidth, target.measuredHeight)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val child = if (stackedMode) stacked else singleRow
        child.layout(0, 0, child.measuredWidth, child.measuredHeight)
    }
}
