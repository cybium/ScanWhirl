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
    /** Visible separation for independently painted siblings, not segmented choices or nav. */
    const val INDEPENDENT_ACTION_GAP_DP = SPACE_2_DP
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

    /** 1.4.0 R1: ONE horizontal rail for every screen's content (spec §Global). */
    const val RAIL_DP = 16f

    /** 1.4.0 R1: the primary commit's fixed height and radius (spec §Global). */
    const val PRIMARY_HEIGHT_DP = 56f
    const val PRIMARY_RADIUS_DP = 16f

    /** 1.4.0 R1: standard header, dock and the round back button. */
    const val HEADER_HEIGHT_DP = 60f
    const val DOCK_HEIGHT_DP = 64f
    const val BACK_BUTTON_DP = 40f

    /** 1.4.0 R1: the one scrolling strip's cell, plate, fade and indicator. */
    const val STRIP_CELL_DP = 72f
    const val STRIP_PLATE_WIDTH_DP = 48f
    const val STRIP_PLATE_HEIGHT_DP = 28f
    const val STRIP_FADE_DP = 32f
    const val STRIP_INDICATOR_DP = 2f

    /** 1.4.0 R1: ONE Pro badge size everywhere (18dp tall, 12sp/700). */
    const val PRO_BADGE_HEIGHT_DP = 18f

    fun dp(context: Context, value: Float): Int =
        (value * context.resources.displayMetrics.density).toInt()

    /**
     * Muse-P1 token contract: every tok_* colour of colors_tokens.xml mapped to
     * its swTok* theme attr (attrs_sw.xml), so one overlay recolours all kit
     * call sites. Pinned brand tokens are included; they simply fall back to
     * the raw resource because no overlay sets them. SwThemeResolverTest pins
     * 100% coverage of the tok_ ids.
     */
    private val tokenAttr: Map<Int, Int> = mapOf(
        R.color.tok_bg to R.attr.swTokBg,
        R.color.tok_surface to R.attr.swTokSurface,
        R.color.tok_surface_2 to R.attr.swTokSurface2,
        R.color.tok_surface_3 to R.attr.swTokSurface3,
        R.color.tok_line to R.attr.swTokLine,
        R.color.tok_text to R.attr.swTokText,
        R.color.tok_text_2 to R.attr.swTokText2,
        R.color.tok_text_3 to R.attr.swTokText3,
        R.color.tok_boundary to R.attr.swTokBoundary,
        R.color.tok_chevron to R.attr.swTokChevron,
        R.color.tok_hairline_functional to R.attr.swTokHairlineFunctional,
        R.color.tok_drag_handle to R.attr.swTokDragHandle,
        R.color.tok_accent to R.attr.swTokAccent,
        R.color.tok_on_accent to R.attr.swTokOnAccent,
        R.color.tok_accent_soft to R.attr.swTokAccentSoft,
        R.color.tok_accent_line to R.attr.swTokAccentLine,
        R.color.tok_ok to R.attr.swTokOk,
        R.color.tok_ok_soft to R.attr.swTokOkSoft,
        R.color.tok_warn to R.attr.swTokWarn,
        R.color.tok_warn_soft to R.attr.swTokWarnSoft,
        R.color.tok_danger to R.attr.swTokDanger,
        R.color.tok_danger_soft to R.attr.swTokDangerSoft,
        R.color.tok_scrim to R.attr.swTokScrim,
        R.color.tok_badge_fill to R.attr.swTokBadgeFill,
        R.color.tok_canvas to R.attr.swTokCanvas,
        R.color.tok_pro to R.attr.swTokPro,
        R.color.tok_pro_soft to R.attr.swTokProSoft,
        R.color.tok_on_paper to R.attr.swTokOnPaper,
        R.color.tok_on_scrim to R.attr.swTokOnScrim,
        R.color.tok_preview_backdrop to R.attr.swTokPreviewBackdrop,
        R.color.tok_nav_bar_dark to R.attr.swTokNavBarDark,
        R.color.tok_switch_track_off to R.attr.swTokSwitchTrackOff,
        R.color.tok_switch_thumb_off to R.attr.swTokSwitchThumbOff,
        R.color.tok_cat_study to R.attr.swTokCatStudy,
        R.color.tok_cat_receipts to R.attr.swTokCatReceipts,
        R.color.tok_cat_ids to R.attr.swTokCatIds,
        R.color.tok_cat_forms to R.attr.swTokCatForms,
        R.color.tok_cat_other to R.attr.swTokCatOther
    )

    /**
     * Legacy alias -> tok_ target (values/colors*.xml, 140 entries at Muse-P1).
     * Aliases are resolved to their token before the attr lookup.
     */
    private val aliasToToken: Map<Int, Int> = mapOf(
        R.color.void_abyss to R.color.tok_bg,
        R.color.void_nebula to R.color.tok_surface,
        R.color.glass_surface to R.color.tok_surface,
        R.color.glass_surface_raised to R.color.tok_surface_2,
        R.color.glass_surface_high to R.color.tok_surface_3,
        R.color.cyan_primary to R.color.tok_accent,
        R.color.cyan_dim to R.color.tok_text_3,
        R.color.cyan_glow_soft to R.color.tok_accent_soft,
        R.color.cyan_border_idle to R.color.tok_accent_line,
        R.color.cyan_border_hair to R.color.tok_line,
        R.color.cyan_border_active to R.color.tok_accent,
        R.color.cyan_pressed_fill to R.color.tok_accent_soft,
        R.color.text_hologram_hi to R.color.tok_text,
        R.color.text_hologram_mid to R.color.tok_text_2,
        R.color.text_hologram_dim to R.color.tok_text_3,
        R.color.gold_pro_primary to R.color.tok_pro,
        R.color.gold_pro_surface to R.color.tok_pro_soft,
        R.color.gold_pro_glow to R.color.tok_pro_soft,
        R.color.gold_tile_fill to R.color.tok_pro_soft,
        R.color.gold_tile_border to R.color.tok_pro,
        R.color.laser_danger to R.color.tok_danger,
        R.color.laser_danger_surface to R.color.tok_danger_soft,
        R.color.laser_danger_border to R.color.tok_danger,
        R.color.chip_void to R.color.tok_surface_2,
        R.color.scrim_deep to R.color.tok_scrim,
        R.color.cat_study to R.color.tok_cat_study,
        R.color.cat_receipts to R.color.tok_cat_receipts,
        R.color.cat_ids to R.color.tok_cat_ids,
        R.color.cat_forms to R.color.tok_cat_forms,
        R.color.cat_other to R.color.tok_cat_other,
        R.color.sf_primary to R.color.tok_accent,
        R.color.sf_on_primary to R.color.tok_on_accent,
        R.color.sf_primary_container to R.color.tok_surface_2,
        R.color.sf_on_primary_container to R.color.tok_text,
        R.color.sf_secondary to R.color.tok_accent,
        R.color.sf_secondary_container to R.color.tok_surface,
        R.color.sf_on_secondary_container to R.color.tok_text_2,
        R.color.sf_tertiary to R.color.tok_pro,
        R.color.sf_on_tertiary to R.color.tok_on_accent,
        R.color.sf_background to R.color.tok_bg,
        R.color.sf_surface to R.color.tok_surface,
        R.color.sf_on_surface to R.color.tok_text,
        R.color.sf_surface_variant to R.color.tok_surface_2,
        R.color.sf_on_surface_variant to R.color.tok_text_2,
        R.color.sf_outline to R.color.tok_chevron,
        R.color.sf_outline_variant to R.color.tok_line,
        R.color.pro_gold to R.color.tok_pro,
        R.color.pro_badge_bg to R.color.tok_pro_soft,
        R.color.pro_badge_stroke to R.color.tok_pro,
        R.color.free_badge_bg to R.color.tok_accent_soft,
        R.color.free_badge_stroke to R.color.tok_accent_line,
        R.color.scan_disc_top to R.color.tok_accent,
        R.color.scan_disc_bottom to R.color.tok_accent,
        R.color.scan_disc_gold_top to R.color.tok_pro,
        R.color.scan_disc_gold_bottom to R.color.tok_pro,
        R.color.sf_title_field to R.color.tok_surface_2,
        R.color.sf_tool_bg to R.color.tok_surface_2,
        R.color.sf_pro_bg to R.color.tok_pro_soft,
        R.color.sf_card_bg to R.color.tok_surface,
        R.color.sf_card_stroke to R.color.tok_line,
        R.color.sf_search_bg to R.color.tok_surface_2,
        R.color.sf_icon_badge to R.color.tok_accent_soft,
        R.color.pdf_bg to R.color.tok_bg,
        R.color.pdf_toolbar to R.color.tok_surface,
        R.color.sf_toolbar to R.color.tok_surface,
        R.color.sf_ic_camera to R.color.tok_text,
        R.color.rv_bg to R.color.tok_bg,
        R.color.rv_surface to R.color.tok_surface,
        R.color.rv_surface_2 to R.color.tok_surface_2,
        R.color.rv_hairline to R.color.tok_line,
        R.color.rv_ink to R.color.tok_text,
        R.color.rv_ink_2 to R.color.tok_text_2,
        R.color.rv_ink_3 to R.color.tok_text_3,
        R.color.rv_accent to R.color.tok_accent,
        R.color.rv_accent_fill to R.color.tok_accent_soft,
        R.color.rv_commit to R.color.tok_text,
        R.color.rv_on_commit to R.color.tok_bg,
        R.color.rv_danger to R.color.tok_danger,
        R.color.rv_warn to R.color.tok_warn,
        R.color.rv_warn_fill to R.color.tok_warn_soft,
        R.color.rv_scrim_badge to R.color.tok_badge_fill,
        R.color.sw_scan to R.color.tok_accent,
        R.color.sw_on_scan to R.color.tok_on_accent,
        R.color.sw_ok to R.color.tok_ok,
        R.color.ok_green to R.color.tok_ok,
        R.color.ok_green_soft to R.color.tok_ok_soft,
        R.color.ok_green_hair to R.color.tok_ok,
        R.color.sw_boundary_functional to R.color.tok_boundary,
        R.color.sw_divider_boundary to R.color.tok_line,
        R.color.sw_cyan_hair to R.color.tok_hairline_functional,
        R.color.sw_cyan_hair_strong to R.color.tok_accent_line,
        R.color.sw_cyan_soft to R.color.tok_accent_soft,
        R.color.sw_gold_hair to R.color.tok_pro,
        R.color.sw_gold_soft to R.color.tok_pro_soft,
        R.color.sw_scrim_sheet to R.color.tok_scrim,
        R.color.sw_sheet_grab to R.color.tok_drag_handle,
        R.color.sw_field_border to R.color.tok_line,
        R.color.sw_chip_border to R.color.tok_line,
        R.color.sw_thumb_locked to R.color.tok_surface_3,
        R.color.sw_thumb_ink to R.color.tok_text_3,
        R.color.sw_disc_ink to R.color.tok_on_accent,
        R.color.sw_disc_light to R.color.tok_accent,
        R.color.sw_disc_dark to R.color.tok_accent,
        R.color.sw_on_gold to R.color.tok_on_accent,
        R.color.sw_gold_light to R.color.tok_pro,
        R.color.sw_cc_canvas to R.color.tok_canvas,
        R.color.sw_cc_boundary to R.color.tok_boundary,
        R.color.copydiet_pro2_primary to R.color.tok_text,
        R.color.copydiet_pro2_secondary to R.color.tok_text_2,
        R.color.copydiet_pro2_tertiary to R.color.tok_text_3,
        R.color.copydiet_pro2_accent to R.color.tok_accent,
        R.color.sw_sh2_text_primary to R.color.tok_text,
        R.color.sw_sh2_text_secondary to R.color.tok_text_2,
        R.color.sw_sh2_text_tertiary to R.color.tok_text_3,
        R.color.sw_sh2_text_danger to R.color.tok_danger,
        R.color.sw_sh2_text_warning to R.color.tok_warn,
        R.color.v3_text_primary to R.color.tok_text,
        R.color.v3_text_secondary to R.color.tok_text_2,
        R.color.v3_action_accent to R.color.tok_accent,
        R.color.f2_text_primary to R.color.tok_text,
        R.color.f2_text_secondary to R.color.tok_text_2,
        R.color.f2_text_tertiary to R.color.tok_text_3,
        R.color.f2_action_accent to R.color.tok_accent,
        R.color.f2_danger to R.color.tok_danger,
        R.color.lx_primary to R.color.tok_text,
        R.color.lx_secondary to R.color.tok_text_2,
        R.color.lx_tertiary to R.color.tok_text_3,
        R.color.lx_action to R.color.tok_accent,
        R.color.lx_warning to R.color.tok_warn,
        R.color.protect_ok to R.color.tok_ok,
        R.color.protect_warn to R.color.tok_warn,
        R.color.protect_info_fill to R.color.tok_accent_soft,
        R.color.protect_hair to R.color.tok_accent_line,
        R.color.protect_field_line to R.color.tok_line,
        R.color.protect_meter_off to R.color.tok_surface_3,
        R.color.protect_gold_soft to R.color.tok_pro_soft,
        R.color.protect_gold_hair to R.color.tok_pro,
        R.color.sw_text_primary to R.color.tok_text,
        R.color.sw_text_secondary to R.color.tok_text_2,
        R.color.sw_text_tertiary to R.color.tok_text_3
    )

    /**
     * The swTok* attr backing [res], or 0 when [res] is outside the token
     * contract (non-token colours keep the old direct lookup). Exposed
     * internally as the coverage hook for SwThemeResolverTest.
     */
    internal fun attrFor(res: Int): Int = tokenAttr[aliasToToken[res] ?: res] ?: 0

    /**
     * Resolves [res] through the active theme when it is a token (or an alias of
     * one): a runtime overlay such as Theme.ScanWhirl.Signature sets ?attr/swTok*
     * and every existing call site follows without edits. Under a theme that sets
     * nothing (the default Theme.ScanWhirl) this falls back to ContextCompat, so
     * today's rendering is unchanged. The inert gold-accent remap stays first;
     * the Gold Leaf palette resolves through its own overlay like any other def.
     */
    fun color(context: Context, res: Int): Int {
        if (SwTheme.isGoldAccent(context)) return SwTheme.accent(context, res)
        val attr = attrFor(res)
        val theme = context.theme
        if (attr != 0 && theme != null) {
            val value = TypedValue()
            if (theme.resolveAttribute(attr, value, true)) return value.data
        }
        return ContextCompat.getColor(context, res)
    }

    /**
     * Kit card. The two surfaces are semantic tokens (light: white/#eef3f4,
     * dark: #162024/#1d2a2f), so no dark-only literal survives the card paint.
     * Radius is the token card radius; callers may still pass an explicit legacy value.
     */
    fun card(context: Context, radiusDp: Float = RADIUS_CARD_DP): GradientDrawable =
        GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(color(context, R.color.glass_surface_raised), color(context, R.color.glass_surface))
        ).apply {
            cornerRadius = dp(context, radiusDp).toFloat()
            setStroke(dp(context, 1f).coerceAtLeast(1), color(context, R.color.sw_cyan_hair))
        }

    /** Paint behind controls only. Page rasters keep their source colours. */
    fun workspace(context: Context): GradientDrawable {
        val base = color(context, R.color.tok_bg)
        val accent = color(context, R.color.tok_accent)
        val theme = SwThemeDef.current(context)
        fun tint(color: Int, amount: Float) =
            androidx.core.graphics.ColorUtils.blendARGB(base, color, amount)
        val dark = androidx.core.graphics.ColorUtils.calculateLuminance(base) < .5
        if (dark && theme == SwThemeDef.AMOLED) return GradientDrawable().apply { setColor(base) }
        if (theme == SwThemeDef.GRAPHITE) return GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(tint(accent, .06f), base))
        if (dark) return GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(tint(accent, .14f), tint(accent, .045f), base)).apply {
            gradientType = GradientDrawable.RADIAL_GRADIENT
            setGradientCenter(if (theme == SwThemeDef.MIDNIGHT) .94f else .51f, .28f)
            gradientRadius = dp(context, 420f).toFloat()
        }
        val light = when (theme) {
            SwThemeDef.ARCTIC, SwThemeDef.MIDNIGHT -> 0xffd3eeff.toInt()
            SwThemeDef.ROSE -> 0xffffe0de.toInt()
            SwThemeDef.FOREST -> 0xffdbeacd.toInt()
            else -> 0xffffdfaa.toInt()
        }
        return GradientDrawable(GradientDrawable.Orientation.TL_BR,
            intArrayOf(tint(light, .52f), tint(android.graphics.Color.WHITE, .52f), base, tint(accent, .11f)))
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

    /** How far the Scan pill's gradient end is blended from the accent toward the page bg. */
    const val SCAN_GRADIENT_END_BG = 0.18f

    /**
     * The Scan pill's face: the themed accent into the same accent blended
     * [SCAN_GRADIENT_END_BG] toward the page background. The 1.3.0 sheen was
     * #00F0FF -> #00B8D4 (a darker cyan); blending toward bg keeps that two-step
     * depth in every theme without a second pinned colour. The glyph ink is
     * tok_on_accent, the token pair that is guaranteed to clear AA on accent.
     */
    fun scanGradient(context: Context, radiusDp: Float = 15f): GradientDrawable {
        val accent = color(context, R.color.tok_accent)
        val end = androidx.core.graphics.ColorUtils.blendARGB(
            accent, color(context, R.color.tok_bg), SCAN_GRADIENT_END_BG
        )
        return gradient(context, accent, end, radiusDp)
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
     * 1.4.0 R1: THE Pro badge. One size everywhere (18dp tall, 12sp/700, `tok_pro` on
     * `tok_pro_soft` with a quiet 1dp keyline). Callers add it after a label or overlay it on
     * a cell; they never restyle a second gold pill.
     */
    fun proBadge(
        context: Context,
        text: CharSequence = context.getString(R.string.badge_pro)
    ): TextView = TextView(context).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, SwType.CAPTION_SP)
        typeface = SwType.of(context, SwType.BOLD)
        includeFontPadding = false
        maxLines = 1
        ellipsize = null
        gravity = Gravity.CENTER
        minimumHeight = dp(context, PRO_BADGE_HEIGHT_DP)
        setPadding(dp(context, 6f), 0, dp(context, 6f), 0)
        setTextColor(color(context, R.color.tok_pro))
        val ready = color(context, R.color.tok_pro)
        background = pill(
            context,
            ready,
            color(context, R.color.tok_pro_soft),
            androidx.core.graphics.ColorUtils.setAlphaComponent(ready, 0x59)
        )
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
        val radius = PRIMARY_RADIUS_DP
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
