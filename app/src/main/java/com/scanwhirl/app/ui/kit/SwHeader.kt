package com.scanwhirl.app.ui.kit

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.scanwhirl.app.R

/**
 * 1.4.0 R1 — THE standard screen header.
 *
 * 60dp minimum height, 16dp rails, the round [SwBackButton], a title at 22sp/800 (up to two
 * whole-word lines), an optional 12sp `tok_text_3` subtitle, and right-aligned labelled action
 * pills. Important actions are never icon-only: every [Action] shows its icon and its word.
 * A disabled action keeps its word and drops to 0.4 alpha.
 *
 * Usage:
 * ```
 * val header = SwHeader.build(
 *     this,
 *     title = document.name,
 *     subtitle = getString(R.string.stamp_title),
 *     onBack = { finish() },
 *     actions = listOf(
 *         SwHeader.Action(R.drawable.ic_sym_undo, getString(R.string.undo)) { undo() }
 *     )
 * )
 * root.addView(header, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
 * header.updateTitle(newName)
 * header.setActionEnabled(0, canUndo)
 * ```
 *
 * A host that owns a long-lived header keeps this instance and calls the update helpers; a
 * host that rebuilds its screen can call [build] again.
 */
class SwHeader(context: Context) : LinearLayout(context) {

    /**
     * One labelled header action. Rendered as a 40dp visual pill inside a 48dp touch box.
     * [enabled] is the initial state; [setActionEnabled] changes it later.
     */
    data class Action(
        val icon: Int,
        val label: CharSequence,
        val enabled: Boolean,
        val onClick: () -> Unit
    ) {
        constructor(
            icon: Int,
            label: CharSequence,
            onClick: () -> Unit
        ) : this(icon, label, true, onClick)
    }

    val titleView: TextView
    val subtitleView: TextView
    private val textColumn: LinearLayout
    private val actionsRow: LinearLayout
    private val actionViews = mutableListOf<View>()
    private val actionStates = mutableListOf<Action>()

    init {
        id = R.id.swHeader
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = SwStyle.dp(context, SwStyle.HEADER_HEIGHT_DP)
        setPadding(
            SwStyle.dp(context, SwStyle.RAIL_DP),
            SwStyle.dp(context, 6f),
            SwStyle.dp(context, SwStyle.RAIL_DP),
            SwStyle.dp(context, 6f)
        )

        textColumn = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            minimumWidth = 0
        }
        titleView = SwStyle.text(
            context, SwType.TITLE_SP, SwStyle.color(context, R.color.tok_text), bold = true
        ).apply {
            id = R.id.swHeaderTitle
            typeface = SwType.extraBold(context)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            hyphenationFrequency = android.text.Layout.HYPHENATION_FREQUENCY_NONE
            //noinspection WrongConstant
            breakStrategy = android.graphics.text.LineBreaker.BREAK_STRATEGY_SIMPLE
            includeFontPadding = com.scanwhirl.app.util.AppLanguage.showingHindi(context)
        }
        textColumn.addView(
            titleView,
            LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )

        subtitleView = SwStyle.text(
            context, SwType.CAPTION_SP, SwStyle.color(context, R.color.tok_text_3)
        ).apply {
            id = R.id.swHeaderSubtitle
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = com.scanwhirl.app.util.AppLanguage.showingHindi(context)
            visibility = GONE
        }
        textColumn.addView(
            subtitleView,
            LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = SwStyle.dp(context, 2f) }
        )

        actionsRow = LinearLayout(context).apply {
            id = R.id.swHeaderActions
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
        }
    }

    /** Replaces the title without rebuilding the row. */
    fun updateTitle(title: CharSequence): SwHeader = apply {
        titleView.text = title
        titleView.contentDescription = title
    }

    /** Replaces or hides ([subtitle] == null/blank) the subtitle without rebuilding the row. */
    fun updateSubtitle(subtitle: CharSequence?): SwHeader = apply {
        subtitleView.text = subtitle
        subtitleView.visibility = if (subtitle.isNullOrBlank()) View.GONE else View.VISIBLE
    }

    /** Optional measured action beneath the title, outside the document canvas. */
    fun placeTitleControl(control: View): SwHeader = apply {
        (control.parent as? ViewGroup)?.removeView(control)
        textColumn.addView(control, 1, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
    }

    /**
     * Reading layout: the filename owns the width beside Back. Page navigation and
     * labelled actions use a second measured band; neither can squeeze the title
     * or sit on the document. Only readers opt in, before the first layout.
     */
    fun placeReadingControls(control: View): SwHeader = apply {
        (control.parent as? ViewGroup)?.removeView(control)
        val back = findViewById<View>(R.id.swHeaderBack)
        back?.let { removeView(it) }
        removeView(textColumn)
        removeView(actionsRow)
        orientation = VERTICAL
        gravity = Gravity.START
        val titleLine = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            back?.let {
                addView(it, it.layoutParams)
            }
            addView(textColumn, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        }
        addView(titleLine, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        val controls = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            minimumHeight = SwStyle.dp(context, SwStyle.TOUCH_MIN_DP)
            addView(control, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
            addView(View(context).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO },
                LayoutParams(0, 1, 1f))
            addView(actionsRow, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        }
        addView(controls, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    /** Enables/disables one action pill; the word stays visible at 0.4 alpha. */
    fun setActionEnabled(index: Int, enabled: Boolean): SwHeader = apply {
        val view = actionViews.getOrNull(index) ?: return@apply
        val action = actionStates.getOrNull(index) ?: return@apply
        actionStates[index] = action.copy(enabled = enabled)
        view.isEnabled = enabled
        view.isClickable = enabled
        view.alpha = if (enabled) 1f else 0.4f
    }

    /** The number of action pills in the header. */
    val actionCount: Int get() = actionViews.size

    private fun bind(
        title: CharSequence,
        subtitle: CharSequence?,
        onBack: (() -> Unit)?,
        actions: List<Action>
    ) {
        updateTitle(title)
        updateSubtitle(subtitle)
        if (onBack != null) {
            val back = SwBackButton.create(context, onBack).apply { id = R.id.swHeaderBack }
            addView(
                back,
                LayoutParams(
                    SwStyle.dp(context, SwStyle.TOUCH_MIN_DP),
                    SwStyle.dp(context, SwStyle.TOUCH_MIN_DP)
                ).apply { marginEnd = SwStyle.dp(context, SwStyle.SPACE_3_DP) }
            )
        }
        addView(textColumn, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        addView(
            actionsRow,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
        )
        actions.forEach { addAction(it) }
    }

    private fun addAction(action: Action) {
        val pill = LinearLayout(context).apply {
            id = R.id.swHeaderAction
            orientation = HORIZONTAL
            gravity = Gravity.CENTER
            isClickable = action.enabled
            isFocusable = true
            minimumHeight = SwStyle.dp(context, SwStyle.TOUCH_MIN_DP)
            background = pillFace()
            setPadding(SwStyle.dp(context, 10f), 0, SwStyle.dp(context, 12f), 0)
            foreground = pillRipple()
            contentDescription = action.label
        }
        SwStyle.asButton(pill)
        val icon = ImageView(context).apply {
            setImageResource(action.icon)
            imageTintList = ColorStateList.valueOf(SwStyle.color(context, R.color.tok_text))
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        pill.addView(
            icon,
            LayoutParams(SwStyle.dp(context, 20f), SwStyle.dp(context, 20f)).apply {
                marginEnd = SwStyle.dp(context, 4f)
            }
        )
        val label = SwStyle.text(
            context, SwType.LABEL_SP, SwStyle.color(context, R.color.tok_text), bold = true
        ).apply {
            text = action.label
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = com.scanwhirl.app.util.AppLanguage.showingHindi(context)
        }
        pill.addView(label, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        val index = actionViews.size
        pill.setOnClickListener {
            val current = actionStates.getOrNull(index)
            if (current?.enabled == true) current.onClick()
        }
        pill.isEnabled = action.enabled
        pill.isClickable = action.enabled
        pill.alpha = if (action.enabled) 1f else 0.4f
        actionsRow.addView(
            pill,
            LayoutParams(LayoutParams.WRAP_CONTENT, SwStyle.dp(context, SwStyle.TOUCH_MIN_DP))
                .apply { marginStart = SwStyle.dp(context, SwStyle.SPACE_2_DP) }
        )
        actionViews += pill
        actionStates += action
    }

    /** 40dp visual pill inside the 48dp layout box (4dp inset top/bottom). */
    private fun pillFace(): android.graphics.drawable.Drawable {
        val face = SwStyle.rounded(
            context,
            SwStyle.color(context, R.color.tok_surface),
            radiusDp = 999f,
            stroke = SwStyle.color(context, R.color.tok_hairline_functional)
        )
        val vertical = SwStyle.dp(context, 4f)
        return InsetDrawable(face, 0, vertical, 0, vertical)
    }

    private fun pillRipple(): android.graphics.drawable.Drawable {
        val vertical = SwStyle.dp(context, 4f)
        return RippleDrawable(
            ColorStateList.valueOf(
                androidx.core.graphics.ColorUtils.setAlphaComponent(
                    SwStyle.color(context, R.color.tok_text), 30
                )
            ),
            null,
            InsetDrawable(
                SwStyle.rounded(context, Color.WHITE, 999f), 0, vertical, 0, vertical
            )
        )
    }

    companion object {
        /**
         * Builds the standard header. [onBack] == null omits the back button (tabs and roots).
         * [actions] are laid out right-aligned in the order given.
         */
        fun build(
            context: Context,
            title: CharSequence,
            subtitle: CharSequence? = null,
            onBack: (() -> Unit)? = null,
            actions: List<Action> = emptyList()
        ): SwHeader = SwHeader(context).apply {
            bind(title, subtitle, onBack, actions)
        }
    }
}
