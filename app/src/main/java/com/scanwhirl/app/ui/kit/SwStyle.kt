package com.scanwhirl.app.ui.kit

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import com.scanwhirl.app.R
import com.scanwhirl.app.util.AppLanguage

/**
 * The shared paint for the kit. Colours, radii and roles come from the semantic tokens in
 * `colors_tokens.xml` / `values-night/colors_tokens.xml` and `dimens_tokens.xml`; screens never
 * invent a hex value or a size.
 *
 * Manrope is the design's typeface and is bundled (`res/font/manrope_*.ttf`); [SwType] loads it
 * by weight, with the platform Devanagari fallback for Hindi.
 */
object SwStyle {

    /** W5a: the one space scale (frontend-v09/core/tokens.css `--sp1`..`--sp6`). */
    const val SPACE_1_DP = 4f
    const val SPACE_2_DP = 8f
    const val SPACE_3_DP = 12f
    const val SPACE_4_DP = 16f
    const val SPACE_5_DP = 20f
    const val SPACE_6_DP = 24f

    /** W5a: the one shape scale (`--r-card`, `--r-ctl`, `--r-sheet`). */
    const val RADIUS_CARD_DP = 16f
    const val RADIUS_CONTROL_DP = 12f
    const val RADIUS_SHEET_DP = 24f

    /** W5a: `--touch`. Every tappable kit control keeps at least this box. */
    const val TOUCH_MIN_DP = 48f

    fun dp(context: Context, value: Float): Int =
        (value * context.resources.displayMetrics.density).toInt()

    fun color(context: Context, res: Int): Int =
        if (SwTheme.isGold(context)) SwTheme.accent(context, res)
        else ContextCompat.getColor(context, res)

    /**
     * Kit card: the surface is bounded by a decorative line, not a field outline.
     * Interactive cards can supply an independent focus or selection indicator.
     */
    fun card(context: Context, radiusDp: Float = RADIUS_CARD_DP): GradientDrawable =
        GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(color(context, R.color.glass_surface_raised), color(context, R.color.glass_surface))
        ).apply {
            cornerRadius = dp(context, radiusDp).toFloat()
            setStroke(dp(context, 1f).coerceAtLeast(1), color(context, R.color.tok_line))
        }

    /** Flat rounded surface (sheets, fields, nav bars). */
    fun rounded(
        context: Context,
        fill: Int,
        radiusDp: Float,
        stroke: Int? = null,
        strokeDp: Float = 1f
    ): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(fill)
        cornerRadius = dp(context, radiusDp).toFloat()
        if (stroke != null) setStroke(dp(context, strokeDp).coerceAtLeast(1), stroke)
    }

    /** Vertical two-stop gradient. */
    fun gradient(
        context: Context,
        top: Int,
        bottom: Int,
        radiusDp: Float,
        stroke: Int? = null
    ): GradientDrawable = GradientDrawable(
        GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(top, bottom)
    ).apply {
        cornerRadius = dp(context, radiusDp).toFloat()
        if (stroke != null) setStroke(dp(context, 1f).coerceAtLeast(1), stroke)
    }

    /** The 999px pill used by trust, PRO and Soon tags. */
    fun pill(context: Context, textColor: Int, fill: Int, stroke: Int): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(context, 999f).toFloat()
            setColor(fill)
            setStroke(dp(context, 1f).coerceAtLeast(1), stroke)
        }

    /**
     * Shared text factory. [metadata] is additive: callers that do not pass it keep the exact
     * old size. Hindi always keeps font padding (matras need their ascent/descent room) and
     * zero tracking; Latin metadata keeps `includeFontPadding = false` at 12sp.
     */
    fun text(
        context: Context,
        sizeSp: Float,
        textColor: Int,
        bold: Boolean = false,
        letterSpacing: Float = 0f,
        metadata: Boolean = false
    ): TextView = TextView(context).apply {
        val size = if (metadata) maxOf(sizeSp, metaSizeSp(context)) else sizeSp
        setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        setTextColor(textColor)
        typeface = SwType.of(context, if (bold) SwType.BOLD else SwType.REGULAR)
        // Latin tracking pulls Devanagari matras off their base letters. Hindi keeps 0.
        this.letterSpacing = tracking(context, letterSpacing)
        // Hindi keeps font padding on every role (matras need the ascent/descent room);
        // English keeps the shipped tight metrics, which existing tile/dock geometry pins.
        includeFontPadding = AppLanguage.showingHindi(context)
    }

    /** L5 role token: 12sp metadata floor, 14sp where Devanagari is on screen. */
    fun metaSizeSp(context: Context): Float =
        if (AppLanguage.showingHindi(context)) 14f else 12f

    /**
     * Em tracking for kit labels. English keeps the requested value; Hindi is always 0
     * so a section header or chip does not break matras the way Latin small-caps tracking does.
     */
    fun tracking(context: Context, em: Float): Float =
        if (em == 0f || AppLanguage.showingHindi(context)) 0f else em

    /**
     * Decorative views used as actions must speak as Buttons. Additive: it changes only the
     * accessibility node and focusability, never the label, colour or click listener.
     */
    fun asButton(view: View): View = view.apply {
        isFocusable = true
        ViewCompat.setAccessibilityDelegate(this, object : AccessibilityDelegateCompat() {
            override fun onInitializeAccessibilityNodeInfo(
                host: View,
                info: AccessibilityNodeInfoCompat
            ) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = android.widget.Button::class.java.name
            }
        })
    }

    /** TextView overload keeps the old call sites and their fluent type. */
    fun asButton(view: TextView): TextView = view.apply { asButton(this as View) }

    /**
     * A new quiet action with a boundary that clears 3:1 against the adjacent ink surface and a
     * visible focus ring. Only for NEW controls; existing callers keep their own backgrounds.
     */
    fun quietAction(
        context: Context,
        view: TextView,
        radiusDp: Float = RADIUS_CONTROL_DP,
        strokeDp: Float = 1f
    ): TextView = asButton(view).apply {
        isClickable = true
        minimumHeight = dp(context, TOUCH_MIN_DP)
        val padH = dp(context, 12f)
        setPadding(padH, dp(context, 8f), padH, dp(context, 8f))
        val rest = rounded(
            context, Color.TRANSPARENT, radiusDp,
            stroke = color(context, R.color.sw_boundary_functional), strokeDp = strokeDp
        )
        val focused = rounded(
            context, color(context, R.color.rv_surface_2), radiusDp,
            stroke = color(context, R.color.sw_boundary_functional), strokeDp = 2f
        )
        background = rest
        setOnFocusChangeListener { _, hasFocus -> background = if (hasFocus) focused else rest }
    }

    /** 48dp round icon tap target with the same 24dp tinted glyph. */
    fun iconButton(context: Context, iconRes: Int, tint: Int): android.widget.ImageButton =
        android.widget.ImageButton(context).apply {
            setImageResource(iconRes)
            imageTintList = android.content.res.ColorStateList.valueOf(tint)
            background = rounded(context, Color.TRANSPARENT, 999f)
            val size = dp(context, TOUCH_MIN_DP)
            layoutParams = LinearLayout.LayoutParams(size, size)
            scaleType = android.widget.ImageView.ScaleType.CENTER_INSIDE
            // CENTER_INSIDE never upscales the intrinsic 24dp vector. Retain 8dp padding:
            // callers with an explicit smaller box (e.g. VaultCard) keep their old glyph size.
            setPadding(dp(context, 8f), dp(context, 8f), dp(context, 8f), dp(context, 8f))
        }

    /**
     * W5a-2 (V072): a kit label that never splits a word. At font 2.0 on a 320dp
     * screen a long single word would otherwise be broken mid-glyph ("Messa / ges").
     * Two whole lines are allowed; anything longer ellipsizes.
     */
    fun twoLineLabel(
        context: Context,
        sizeSp: Float,
        textColor: Int,
        maxLines: Int = 2
    ): TextView = text(context, sizeSp, textColor).apply {
        this.maxLines = maxLines
        ellipsize = TextUtils.TruncateAt.END
        hyphenationFrequency = android.text.Layout.HYPHENATION_FREQUENCY_NONE
        breakStrategy = android.graphics.text.LineBreaker.BREAK_STRATEGY_SIMPLE
        includeFontPadding = false
    }

    /**
     * W5a-2 (V063/V091): the one kit divider. It stops at the card's padding on
     * both ends instead of running into the border, and uses the visible
     * functional hairline so "Results" separators no longer vanish in dark.
     */
    fun divider(context: Context, insetDp: Float = SPACE_4_DP): View = View(context).apply {
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(context, 1f).coerceAtLeast(1)
        ).apply {
            setMargins(dp(context, insetDp), 0, dp(context, insetDp), 0)
        }
        setBackgroundColor(color(context, R.color.tok_hairline_functional))
    }

    /**
     * The v2 comment above is obsolete: the bundled Manrope faces DO exist
     * (`res/font/manrope_*.ttf`) and SwType loads them; Hindi resolves through the tested
     * platform Devanagari fallback. Screens ask for a role; they never name a family.
     */

    /** Rounded surface with only the top corners (the sheet's 24dp top, square bottom). */
    fun roundedTop(context: Context, fill: Int, radiusDp: Float): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(fill)
            val r = dp(context, radiusDp).toFloat()
            cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
        }

    /** C7: one group card for settings/command lists. 16dp radius, 1dp decorative line. */
    fun groupCard(context: Context): GradientDrawable = rounded(
        context,
        color(context, R.color.tok_surface),
        RADIUS_CARD_DP,
        stroke = color(context, R.color.tok_line)
    )

    /**
     * A quiet press layer for a 12dp-radius row or cell. [selected] paints the persistent ON
     * surface (accent soft); the ripple is the bounded press, never a second colour system.
     */
    fun selectableRow(
        context: Context,
        selected: Boolean = false,
        radiusDp: Float = RADIUS_CONTROL_DP
    ): android.graphics.drawable.RippleDrawable {
        val fill = if (selected) color(context, R.color.tok_accent_soft) else Color.TRANSPARENT
        val press = android.content.res.ColorStateList.valueOf(
            androidx.core.graphics.ColorUtils.setAlphaComponent(
                color(context, R.color.tok_on_accent), 30
            )
        )
        return android.graphics.drawable.RippleDrawable(
            press,
            rounded(context, fill, radiusDp),
            rounded(context, Color.WHITE, radiusDp)
        )
    }

    /** The 2dp keyboard focus outline used by kit cells (selection keeps its own marker). */
    fun focusOutline(context: Context, radiusDp: Float = RADIUS_CONTROL_DP): GradientDrawable =
        rounded(
            context,
            Color.TRANSPARENT,
            radiusDp,
            stroke = color(context, R.color.tok_boundary),
            strokeDp = 2f
        )

    /** Keyboard focus atop a tonal surface, without turning its idle edge into a focus ring. */
    fun focusForeground(context: Context, radiusDp: Float = RADIUS_CONTROL_DP) =
        android.graphics.drawable.StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), focusOutline(context, radiusDp))
            addState(intArrayOf(), android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
        }

    /**
     * Decorative thumb for a single-child vertical viewport directly inside a fixed host.
     * Draws in the host's coordinates so the 4dp inset costs no list width, even on API 24.
     */
    internal class ScrollThumb(
        private val host: android.view.ViewGroup,
        private val viewport: android.view.ViewGroup
    ) : android.graphics.drawable.Drawable(), View.OnAttachStateChangeListener {
        private val width = dp(host.context, 2f).coerceAtLeast(1)
        private val inset = dp(host.context, 4f)
        private val minimumLength = dp(host.context, 16f)
        private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = color(host.context, R.color.tok_scroll_thumb)
        }
        private var moving = false
        private var lastY = viewport.scrollY
        private val hide = Runnable {
            moving = false
            invalidateSelf()
        }
        private val scroll = android.view.ViewTreeObserver.OnScrollChangedListener {
            val y = viewport.scrollY
            if (y != lastY) {
                lastY = y
                moving = true
                invalidateSelf()
                host.removeCallbacks(hide)
                host.postDelayed(hide, 300L)
            }
        }
        private val resize = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            setBounds(0, 0, host.width, host.height)
        }

        init {
            check(viewport.parent === host)
            viewport.isVerticalScrollBarEnabled = false
            host.overlay.add(this)
            host.addOnLayoutChangeListener(resize)
            host.addOnAttachStateChangeListener(this)
            setBounds(0, 0, host.width, host.height)
            if (host.isAttachedToWindow) onViewAttachedToWindow(host)
        }

        override fun onViewAttachedToWindow(v: View) {
            lastY = viewport.scrollY
            v.viewTreeObserver.addOnScrollChangedListener(scroll)
        }

        override fun onViewDetachedFromWindow(v: View) {
            v.viewTreeObserver.removeOnScrollChangedListener(scroll)
            v.removeCallbacks(hide)
            hide.run()
        }

        fun dispose() {
            if (host.isAttachedToWindow) onViewDetachedFromWindow(host)
            host.removeOnLayoutChangeListener(resize)
            host.removeOnAttachStateChangeListener(this)
            host.overlay.remove(this)
        }

        override fun draw(canvas: android.graphics.Canvas) {
            if (!moving || viewport.visibility != View.VISIBLE) return
            val content = viewport.getChildAt(0) ?: return
            val margins = content.layoutParams as? android.view.ViewGroup.MarginLayoutParams
            val contentHeight = content.height + (margins?.topMargin ?: 0) + (margins?.bottomMargin ?: 0)
            val visibleHeight = viewport.height - viewport.paddingTop - viewport.paddingBottom
            val range = contentHeight - visibleHeight
            if (range <= 0 || visibleHeight <= 0) return

            val length = maxOf(minimumLength.toFloat(), visibleHeight.toFloat() * visibleHeight / contentHeight)
                .coerceAtMost(visibleHeight.toFloat())
            val progress = (viewport.scrollY.toFloat() / range).coerceIn(0f, 1f)
            val top = viewport.top + viewport.paddingTop + (visibleHeight - length) * progress
            val right = (viewport.right - inset).toFloat()
            val radius = width / 2f
            canvas.drawRoundRect(right - width, top, right, top + length, radius, radius, paint)
        }

        override fun setAlpha(alpha: Int) { paint.alpha = alpha }
        override fun setColorFilter(filter: android.graphics.ColorFilter?) { paint.colorFilter = filter }
        @Suppress("DEPRECATION")
        override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
    }

    /** C1: centred action text that speaks as a Button. */
    fun actionLabel(context: Context, sizeSp: Float): TextView =
        object : androidx.appcompat.widget.AppCompatTextView(context) {
            override fun getAccessibilityClassName(): CharSequence =
                android.widget.Button::class.java.name
        }.apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
            typeface = SwType.of(context, SwType.BOLD)
            gravity = Gravity.CENTER
            letterSpacing = 0f
            includeFontPadding = AppLanguage.showingHindi(context)
        }

    /** C1 commit surface: accent, a visible focus ring, and a real disabled fill. */
    fun commitBackground(context: Context): android.graphics.drawable.StateListDrawable {
        val accent = color(context, R.color.tok_accent)
        val radius = 16f
        return android.graphics.drawable.StateListDrawable().apply {
            addState(
                intArrayOf(-android.R.attr.state_enabled),
                rounded(context, color(context, R.color.tok_surface_3), radius)
            )
            addState(
                intArrayOf(android.R.attr.state_focused),
                rounded(
                    context, accent, radius,
                    stroke = color(context, R.color.tok_boundary), strokeDp = 2f
                )
            )
            addState(intArrayOf(), rounded(context, accent, radius))
        }
    }

    /** The bounded press layer for a filled action; content is null, the mask is the shape. */
    fun pressRipple(context: Context, radiusDp: Float = RADIUS_CONTROL_DP):
        android.graphics.drawable.RippleDrawable = android.graphics.drawable.RippleDrawable(
        android.content.res.ColorStateList.valueOf(
            androidx.core.graphics.ColorUtils.setAlphaComponent(
                color(context, R.color.tok_on_accent), 30
            )
        ),
        null,
        rounded(context, Color.WHITE, radiusDp)
    )

    /** Section header: uppercase label + count, on a glass card. */
    fun sectionHeader(context: Context, title: String, count: Int): LinearLayout =
        LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val label = text(context, SwType.CAPTION_SP, color(context, R.color.text_hologram_mid), bold = true, letterSpacing = 0.08f)
            label.text = title.uppercase(java.util.Locale.getDefault())
            addView(label, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(
                text(context, SwType.CAPTION_SP, color(context, R.color.text_hologram_mid), bold = true).apply {
                    text = count.toString()
                }
            )
        }

    fun spacer(context: Context, heightDp: Float): View = View(context).apply {
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(context, heightDp)
        )
    }
}
