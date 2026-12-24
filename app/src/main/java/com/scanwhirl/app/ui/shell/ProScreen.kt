package com.scanwhirl.app.ui.shell

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.os.Parcel
import android.os.Parcelable
import android.view.Gravity
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.doOnPreDraw
import com.scanwhirl.app.R
import com.scanwhirl.app.ui.kit.SwFlowLayout
import com.scanwhirl.app.ui.kit.SwStyle
import com.scanwhirl.app.ui.kit.SwType
import com.scanwhirl.app.ui.kit.ToolRegistry
import com.scanwhirl.app.ui.kit.ToolStatus
import com.scanwhirl.app.ui.kit.TrustPill

/**
 * v2 UI: 06_pro — gold hero, the promise, eight feature cells, Play's price once.
 * PRC-001: the amount is always Play's localized price. Until Play answers, the price line
 * says where the price comes from and shows no number (no hardcoded ₹ fallback).
 * The buy button opens Play Billing; it is never a dead end.
 */
class ProScreen(
    private val context: Context,
    private val callbacks: Callbacks,
    private val active: Boolean = false
) : LinearLayout(context) {

    interface Callbacks {
        fun onClose()
        fun onBuy()
        fun onRestore()
        fun onSeeAllProTools()
    }

    val buyButton: TextView

    /**
     * H3 (device sweep 2026-11-19): the hero, the promise and the tool grid scroll, while the
     * price and "Unlock Pro" stay pinned above the dock. On entry the offer is readable without a
     * swipe, instead of the price panel peeking out from behind the floating dock.
     */
    private val content = LinearLayout(context).apply { orientation = VERTICAL }

    private val rings = mutableListOf<View>()
    private lateinit var mark: ImageView
    private lateinit var titleRow: View
    private lateinit var subtitle: TextView
    private lateinit var trustRow: View
    private val featureCells = mutableListOf<View>()
    private lateinit var priceCard: View
    private lateinit var priceValue: TextView
    private lateinit var priceWrap: FrameLayout
    private lateinit var buyWrap: FrameLayout
    private lateinit var restoreRow: TextView
    private lateinit var continueFree: TextView
    private lateinit var priceStatus: TextView
    private lateinit var retryButton: TextView
    private lateinit var moreRow: TextView
    private lateinit var summaryGrid: LinearLayout
    private lateinit var expandedTools: LinearLayout
    private var expanded = false
    private var moreChevron = R.drawable.ic_chevron_down
    private var restoringState = false
    private lateinit var page: ScrollView
    private lateinit var offer: View
    private lateinit var offerRow: LinearLayout
    private var priceInFlow = false
    private var entrancePlayed = false

    /** True only when Play has actually returned a price. Get Pro is purchasable only then. */
    private var priceKnown = false
    private var buying = false

    /** How far the dock sits below the page bottom; the pinned bar stops above it. */
    private var dockOverlap: (() -> Int)? = null

    /**
     * B2-M4 (device sweep 2026-11-19): the decorative hero was a fixed 150dp, so at 200 % system
     * font the promise chips ("No ads / No account / Offline") were pushed under the pinned
     * price card and sliced in half. The hero is decoration: at large fonts it gives up height
     * so the title, the promise and the chips stay whole above the pinned offer. The words keep
     * their size — nothing that is read shrinks, only the rings and the mark.
     */
    private val largeFont = context.resources.configuration.fontScale >= 1.6f
    // PRO2 critic: the decorative ring hero ate too much of the first screen. Shrink the rings
    // (the leaf emblem stays) so the honest tool list starts higher. At 200% it gives up more
    // height so the promise and the actions stay whole above the pinned offer (B2-M4).
    private val heroDp = if (largeFont) 72f else 96f

    /** Test seam: the order in which the entrance phases actually ran. */
    internal val entranceSteps = mutableListOf<String>()

    init {
        orientation = VERTICAL
        id = R.id.swProScreen
        // Unified Paper & Ink surface: no disconnected cream/gold-leaf island.
        background = android.graphics.drawable.ColorDrawable(
            SwStyle.color(context, R.color.tok_bg)
        )

        // 1.4.0: the standard header with a real back button. Pro is a pushed screen/overlay,
        // so it owns the same 60dp header as every other pushed screen. The old id stays on the
        // back button so existing finders keep working.
        val header = com.scanwhirl.app.ui.kit.SwHeader.build(
            context,
            title = context.getString(R.string.pro_title_prefix).trim() + " " +
                context.getString(R.string.pro_title_pro),
            onBack = { callbacks.onClose() }
        )
        header.findViewById<View>(R.id.swHeaderBack)?.id = R.id.swProClose
        // A pushed screen keeps its header fixed; only the offer page scrolls under it.
        addView(header, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        // UX5-1: a missing price is an honest status, not a claim that payment is off. It and
        // the two free/restore actions live in the scrollable page, immediately visible at the
        // top, so the pinned offer stays the compact two-row price + purchase bar (no four-row
        // footer covering the promise chips at 130/200%).
        priceStatus = SwStyle.text(
            context, 16f, SwStyle.color(context, R.color.copydiet_pro2_primary), bold = true
        ).apply {
            id = R.id.swProPriceStatus
            text = context.getString(R.string.copydiet_pro2_price_unavailable)
            visibility = View.GONE
        }
        // Sits just after the trust chips so the missing-price state is immediately visible.

        val hero = FrameLayout(context).apply {
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, SwStyle.dp(context, heroDp))
            clipChildren = false
        }
        // The rings and the mark keep their proportions when the hero gives up height (B2-M4).
        val heroScale = heroDp / 150f
        for (size in listOf(150, 110, 70)) {
            val ring = SwStyle.dp(context, (size * heroScale).coerceAtLeast(1f))
            val ringView = View(context).apply {
                background = SwStyle.rounded(
                    context, Color.TRANSPARENT, radiusDp = 999f,
                    stroke = androidx.core.graphics.ColorUtils.setAlphaComponent(
                        SwStyle.color(context, R.color.tok_pro), 0x29
                    ),
                    strokeDp = 1f
                )
            }
            rings += ringView
            hero.addView(
                ringView,
                FrameLayout.LayoutParams(ring, ring).apply { gravity = Gravity.CENTER }
            )
        }
        mark = ImageView(context).apply {
            // U1: the Pro hero is a gold leaf emblem (self-drawn, ic_pro_leaf), not the
            // ScanWhirl mark - the mark geometry is frozen and belongs to the launcher.
            setImageResource(R.drawable.ic_pro_leaf)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        hero.addView(
            mark,
            FrameLayout.LayoutParams(
                SwStyle.dp(context, (56f * heroScale).coerceAtLeast(28f)),
                SwStyle.dp(context, (56f * heroScale).coerceAtLeast(28f))
            )
                .apply { gravity = Gravity.CENTER }
        )
        content.addView(hero)

        // ATLAS-F2 (026): the title was two TextViews in a fixed horizontal row, so at 200 % on a
        // 320dp phone "ScanWhirl Pro" ran into both edges. One TextView with a gold span on the
        // word "Pro" wraps at word boundaries inside the page margins instead.
        val titleText = context.getString(R.string.pro_title_prefix).trimEnd() + " " +
            context.getString(R.string.pro_title_pro)
        val titleGold = SwStyle.color(context, R.color.gold_pro_primary)
        val title = SwStyle.text(
            context, 24f, SwStyle.color(context, R.color.tok_text), bold = true
        ).apply {
            text = android.text.SpannableString(titleText).apply {
                val proStart = titleText.lastIndexOf(context.getString(R.string.pro_title_pro))
                if (proStart >= 0) {
                    setSpan(
                        android.text.style.ForegroundColorSpan(titleGold),
                        proStart,
                        titleText.length,
                        android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                    )
                }
            }
            typeface = SwType.editorial(context, bold = true)
            gravity = Gravity.CENTER
            setPadding(SwStyle.dp(context, 14f), 0, SwStyle.dp(context, 14f), 0)
        }
        content.addView(title, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        titleRow = title
        subtitle = SwStyle.text(context, 16f, SwStyle.color(context, R.color.copydiet_pro2_primary), bold = true).apply {
            // COPY_DIET PRO2: the compact sales slogan is deleted — the price card already owns
            // "One payment. No subscription." The owned status is a short P line, not a grey
            // thank-you paragraph.
            text = context.getString(R.string.copydiet_pro2_active_sub)
            gravity = Gravity.CENTER
            // ATLAS-F2 (026): wraps inside the margins instead of running edge to edge.
            setPadding(SwStyle.dp(context, 14f), 0, SwStyle.dp(context, 14f), 0)
            visibility = if (active) View.VISIBLE else View.GONE
        }
        content.addView(
            subtitle,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
                .apply { topMargin = SwStyle.dp(context, 6f) }
        )

        val trustRow = SwFlowLayout(context).apply {
            id = R.id.swProTrust
            val inset = SwStyle.dp(context, SwStyle.RAIL_DP)
            setPadding(inset, 0, inset, 0)
        }
        // State plainly that ads are absent for everyone (never sell "No ads" as a Pro perk).
        trustRow.addView(
            SwStyle.text(context, 12.5f, SwStyle.color(context, R.color.tok_ok), bold = true).apply {
                text = "\u2713 " + context.getString(R.string.cyb_pro_no_ads_note)
                background = SwStyle.rounded(context, SwStyle.color(context, R.color.tok_ok_soft), radiusDp = 999f)
                setPadding(SwStyle.dp(context, 10f), SwStyle.dp(context, 4f), SwStyle.dp(context, 10f), SwStyle.dp(context, 4f))
            },
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
        )
        content.addView(
            trustRow,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
                .apply { topMargin = SwStyle.dp(context, if (largeFont) 4f else 10f) }
        )
        this.trustRow = trustRow

        // Transparent Free Floor card directly on the Pro screen
        val freeCard = LinearLayout(context).apply {
            orientation = VERTICAL
            background = SwStyle.rounded(
                context, SwStyle.color(context, R.color.tok_surface),
                radiusDp = 14f, stroke = SwStyle.color(context, R.color.tok_line), strokeDp = 1f
            )
            val p = SwStyle.dp(context, 12f)
            setPadding(p, p, p, p)
        }
        freeCard.addView(
            SwStyle.text(context, 12f, SwStyle.color(context, R.color.tok_accent), bold = true).apply {
                text = context.getString(R.string.cyb_pro_always_free_title)
                letterSpacing = 0.05f
            }
        )
        freeCard.addView(
            SwStyle.text(context, 13f, SwStyle.color(context, R.color.tok_text)).apply {
                text = context.getString(R.string.cyb_pro_always_free_list)
            },
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = SwStyle.dp(context, 4f)
            }
        )
        content.addView(
            freeCard,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                val m = SwStyle.dp(context, SwStyle.RAIL_DP)
                setMargins(m, SwStyle.dp(context, 10f), m, 0)
            }
        )
        content.addView(
            priceStatus,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
                .apply {
                    leftMargin = SwStyle.dp(context, SwStyle.RAIL_DP)
                    rightMargin = SwStyle.dp(context, SwStyle.RAIL_DP)
                    topMargin = SwStyle.dp(context, 4f)
                }
        )

        // PRO2: the missing-price status is paired with an explicit retry that re-queries Play's
        // product details. The buy path stays disabled until Play actually answers.
        retryButton = SwStyle.text(
            context, 14f, SwStyle.color(context, R.color.copydiet_pro2_accent), bold = true
        ).apply {
            id = R.id.swProPriceRetry
            text = context.getString(R.string.ux130_l5_pro_price_retry)
            contentDescription = text
            gravity = Gravity.CENTER
            minimumHeight = SwStyle.dp(context, 48f)
            isClickable = true
            isFocusable = true
            SwStyle.asButton(this)
            visibility = View.GONE
            setOnClickListener { onRetryPrice() }
        }
        content.addView(
            retryButton,
            LayoutParams(LayoutParams.MATCH_PARENT, SwStyle.dp(context, 48f)).apply {
                val m = SwStyle.dp(context, SwStyle.RAIL_DP)
                setMargins(m, SwStyle.dp(context, 2f), m, 0)
            }
        )

        val feat = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(SwStyle.dp(context, SwStyle.RAIL_DP), SwStyle.dp(context, if (largeFont) 8f else 16f),
                SwStyle.dp(context, SwStyle.RAIL_DP), 0)
        }
        val features = listOf(
            R.drawable.ic_sym_signature to R.string.pro_feat_sign,
            R.drawable.ic_sym_description to R.string.pro_feat_word,
            R.drawable.ic_sym_watermark to R.string.pro_feat_watermark,
            R.drawable.ic_sym_ink_eraser to R.string.pro_feat_redact,
            R.drawable.ic_sym_qr_code_scanner to R.string.pro_feat_scan,
            // W5a-2 (V099): the Pro Batch tools tile uses the same stack glyph as
            // the tool hub, result and selection chip.
            R.drawable.ic_sw_batch to R.string.pro_feat_batch,
            // UX5-12: the feature is Tags; a label/badge glyph, not a folder.
            R.drawable.ic_sym_badge to R.string.pro_feat_folders
        )
        if (largeFont) {
            // Design direction #10: at large type the two-column grid becomes full-width
            // feature rows, so no label is squeezed ("Watermark", "Split by range") and each
            // row is a single measured line pair.
            for ((icon, label) in features) {
                val cell = featureRow(icon, label)
                featureCells += cell
                feat.addView(
                    cell,
                    LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
                        .apply { bottomMargin = SwStyle.dp(context, 4f) }
                )
            }
        } else {
            for (pair in features.chunked(2)) {
                val row = EqualRow(context)
                pair.forEachIndexed { index, (icon, label) ->
                    val cell = feature(icon, label)
                    featureCells += cell
                    row.addView(
                        cell,
                        LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                            // Apply the gap only between the two cells.
                            if (index == 0) marginEnd = SwStyle.dp(context, 10f)
                        }
                    )
                }
                // N7: an odd last tile keeps one normal half-width cell; the other half is an
                // empty spacer, never a full-width "promoted" tile.
                if (pair.size == 1) {
                    row.addView(
                        View(context),
                        // Height 0 keeps the spacer from claiming the AT_MOST row height;
                        // EqualRow then levels it to the tile height.
                        LayoutParams(0, 0, 1f)
                    )
                }
                feat.addView(
                    row,
                    LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
                        .apply { bottomMargin = SwStyle.dp(context, 10f) }
                )
            }
        }
        content.addView(feat)
        summaryGrid = feat

        moreRow = SwStyle.text(context, 14f, SwStyle.color(context, R.color.copydiet_pro2_primary), bold = true).apply {
            id = R.id.swProMore
            text = context.getString(R.string.copydiet_pro2_all_tools, ToolRegistry.proCount())
            contentDescription = text
            gravity = Gravity.CENTER
            // The label must wrap inside the page margins at 200 %, not touch the tile edge.
            setPadding(SwStyle.dp(context, 14f), 0, SwStyle.dp(context, 14f), 0)
            isClickable = true
            isFocusable = true
            SwStyle.asButton(this)
            background = SwStyle.rounded(
                context,
                SwStyle.color(context, R.color.gold_tile_fill),
                radiusDp = 16f,
                stroke = SwStyle.color(context, R.color.gold_tile_border)
            )
            minimumHeight = SwStyle.dp(context, 48f)
            compoundDrawablePadding = SwStyle.dp(context, 8f)
            compoundDrawableTintList = ColorStateList.valueOf(
                SwStyle.color(context, R.color.copydiet_pro2_primary)
            )
            // P1: this control expands the honest Pro catalogue in place. It never sends the
            // person to the Tools tab and never starts a purchase.
            setOnClickListener { setExpanded(!expanded) }
        }
        val pinMoreRow = active && (largeFont || resources.configuration.screenWidthDp < 360)
        val moreParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            val m = SwStyle.dp(context, SwStyle.RAIL_DP)
            setMargins(
                m, SwStyle.dp(context, if (active) 8f else 4f), m,
                if (pinMoreRow) SwStyle.dp(context, 8f) else 0
            )
        }
        // On narrow screens and at large text, keep the active account's catalogue
        // control visible above the nav while the expanded tools scroll.
        if (!pinMoreRow) content.addView(moreRow, moreParams)
        // P1: one counted control, and it expands the complete Pro catalogue right here in the
        // same two-column tile style as the summary grid above. The set is read from the
        // registry, so a held-off or Coming-soon Pro tool is never advertised.
        expandedTools = LinearLayout(context).apply {
            orientation = VERTICAL
            visibility = View.GONE
            // The last tile keeps 16 dp of air above the sticky offer/nav when scrolled to the
            // end, so it can always be brought fully into view.
            setPadding(0, 0, 0, SwStyle.dp(context, 16f))
        }
        val proTools = ToolRegistry.all.filter { it.pro && it.status != ToolStatus.SOON }
        for (pair in proTools.chunked(2)) {
            val row = EqualRow(context)
            pair.forEachIndexed { index, tool ->
                row.addView(
                    feature(tool.icon, tool.title),
                    LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (index == 0) marginEnd = SwStyle.dp(context, 10f)
                    }
                )
            }
            // An odd last tile keeps one normal half-width cell, like the summary grid.
            if (pair.size == 1) {
                row.addView(View(context), LayoutParams(0, 0, 1f))
            }
            expandedTools.addView(
                row,
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
                    .apply { bottomMargin = SwStyle.dp(context, 10f) }
            )
        }
        content.addView(
            expandedTools,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                val m = SwStyle.dp(context, SwStyle.RAIL_DP)
                setMargins(m, SwStyle.dp(context, 10f), m, 0)
            }
        )
        setExpanded(false)

        val price = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = SwStyle.gradient(
                context,
                SwStyle.color(context, R.color.gold_pro_glow),
                SwStyle.color(context, R.color.tok_surface),
                radiusDp = SwStyle.RADIUS_CARD_DP,
                stroke = SwStyle.color(context, R.color.gold_pro_primary)
            )
            setPadding(
                SwStyle.dp(context, 16f), SwStyle.dp(context, 14f),
                SwStyle.dp(context, 16f), SwStyle.dp(context, 14f)
            )
        }
        val priceText = LinearLayout(context).apply { orientation = VERTICAL }
        val priceRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.BOTTOM
        }
        priceValue = SwStyle.text(context, 28f, SwStyle.color(context, R.color.copydiet_pro2_primary), bold = true).apply {
            id = R.id.swProPrice
        }
        priceRow.addView(priceValue)
        priceText.addView(priceRow)
        // COPY_DIET PRO2: the "one time" suffix is deleted; this single S14 line is the only
        // payment disclosure next to the P28 Play price.
        priceText.addView(
            SwStyle.text(context, 14f, SwStyle.color(context, R.color.copydiet_pro2_secondary), bold = true).apply {
                text = context.getString(R.string.copydiet_pro2_once)
            }
        )
        price.addView(priceText, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        price.addView(
            ImageView(context).apply {
                setImageResource(R.drawable.ic_sym_workspace_premium)
                imageTintList = ColorStateList.valueOf(SwStyle.color(context, R.color.gold_pro_primary))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            },
            LayoutParams(SwStyle.dp(context, 34f), SwStyle.dp(context, 34f))
        )
        priceCard = price
        priceWrap = FrameLayout(context).apply {
            addView(
                price,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT
                )
            )
        }
        // Kit C1 (adopted): the Pro commit is the shared SwPrimaryBar. The offer keeps its gold
        // identity (the host owns the face) and the app's id, so every existing finder, the
        // purchasable state and the entrance animation keep working on the real control.
        val buyBar = com.scanwhirl.app.ui.kit.SwPrimaryBar(context)
        buyButton = buyBar.primaryButton.apply {
            id = R.id.swProBuy
            text = context.getString(R.string.ux130_l5_pro_buy)
            gravity = Gravity.CENTER
            setTextColor(SwStyle.color(context, R.color.sw_on_gold))
            background = SwStyle.gradient(
                context,
                SwStyle.color(context, R.color.sw_gold_light),
                SwStyle.color(context, R.color.gold_pro_primary),
                radiusDp = 16f
            )
            isClickable = true
            setOnClickListener { onUnlockPro() }
        }
        // The price card owns the surface: the kit bar contributes the one 56 dp commit only.
        buyBar.setBackgroundColor(android.graphics.Color.TRANSPARENT)
        buyBar.findViewById<View>(R.id.swPrimaryDivider)?.visibility = View.GONE
        buyBar.setPadding(0, 0, 0, 0)
        buyWrap = FrameLayout(context).apply {
            addView(
                buyBar,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT
                )
            )
        }
        // Fail closed: no amount until Play answers, never a built-in number. Called after the
        // page and the measured offer exist; it attaches the offer only for a real price.

        if (!active) {
            // UX5-1: Restore is no longer buried below the feature grid. It and Continue free
            // live in the immediately discoverable action area beside the purchase control.
            continueFree = SwStyle.quietAction(
                context,
                SwStyle.text(context, 14f, SwStyle.color(context, R.color.copydiet_pro2_accent), bold = true)
            ).apply {
                id = R.id.swProContinueFree
                text = context.getString(R.string.ux130_l5_pro_continue_free)
                contentDescription = text
                gravity = Gravity.CENTER
                maxLines = 2
                setOnClickListener { callbacks.onClose() }
            }
            restoreRow = SwStyle.quietAction(
                context,
                SwStyle.text(context, 14f, SwStyle.color(context, R.color.copydiet_pro2_primary), bold = true)
            ).apply {
                id = R.id.swProRestoreAction
                text = context.getString(R.string.ux130_l5_pro_restore)
                contentDescription = text
                gravity = Gravity.CENTER
                maxLines = 2
                setOnClickListener { onRestorePurchase() }
            }
            // minHeight 48dp is set by SwStyle.quietAction; the height wraps so a two-line label
            // at 200% or in Hindi can grow. ActionStack stacks them when they cannot fit side by side.
            val actions = ActionStack(context)
            // PRO2: both exits share the same width and height so they read as one aligned pair
            // (instead of the old unequally sized, vertically offset buttons).
            actions.addView(
                continueFree,
                LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = SwStyle.dp(context, 4f) }
            )
            actions.addView(
                restoreRow,
                LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = SwStyle.dp(context, 4f) }
            )
            content.addView(
                actions,
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
                    .apply {
                        leftMargin = SwStyle.dp(context, SwStyle.RAIL_DP)
                        rightMargin = SwStyle.dp(context, SwStyle.RAIL_DP)
                        topMargin = SwStyle.dp(context, 10f)
                    }
            )
        }
        content.addView(SwStyle.spacer(context, 20f))

        // H3: the offer itself never scrolls away. An active build has no price or Unlock row,
        // so there it is simply the scrollable page.
        val page = ScrollView(context).apply {
            isFillViewport = true
            clipToPadding = false
            addView(
                content,
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }
        this.page = page
        addView(page, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        if (pinMoreRow) addView(moreRow, moreParams)
        if (!active) {
            offer = stickyBar().apply {
                id = R.id.swProOffer
                visibility = View.GONE
                // S2 (round 6): the page content ENDS ABOVE the pinned offer, measured from the
                // offer's own laid-out height.
                addOnLayoutChangeListener { _, _, top, _, bottom, _, _, _, _ ->
                    val height = bottom - top
                    if (page.paddingBottom != height) {
                        page.setPadding(page.paddingLeft, page.paddingTop, page.paddingRight, height)
                    }
                }
            }
            addView(offer, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            applyDockOverlap()
        }
        // PR1: the pinned offer is attached only when Play has returned a real price. An unknown
        // price leaves Price unavailable/Retry and free/Restore in normal page flow.
        showPrice(null)

        // Every animated part starts in its start state before the first frame.
        // the pinned bar is left alone so it is at the bottom from frame 1.
        val lift = SwStyle.dp(context, 12f).toFloat()
        titleRow.alpha = 0f
        titleRow.translationY = lift
        subtitle.alpha = 0f
        subtitle.translationY = lift * 0.6f
        trustRow.alpha = 0f
        trustRow.translationY = lift * 0.7f
        featureCells.forEach {
            it.alpha = 0f
            it.translationY = lift * 0.7f
        }
        rings.forEach {
            it.alpha = 0f
            it.scaleX = 0.72f
            it.scaleY = 0.72f
        }
        mark.rotation = 0f

        // v2 UI: 74_motion — run the entrance only after the first layout pass.
        // Starting on attach drew an empty screen with the bar at the top.
        doOnPreDraw {
            if (!entrancePlayed) {
                entrancePlayed = true
                playEntrance()
            }
        }
        addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit

            override fun onViewDetachedFromWindow(v: View) {
                rings.forEach { it.animate().cancel() }
                mark.animate().cancel()
                titleRow.animate().cancel()
                subtitle.animate().cancel()
                trustRow.animate().cancel()
                featureCells.forEach { it.animate().cancel() }
                priceCard.animate().cancel()
                buyButton.animate().cancel()
            }
        })
    }

    /** Billing seams: L2 wires Play Billing here without touching the layout. */
    private fun onUnlockPro() {
        // PRO2: fail closed. Without Play's real product details there is nothing to buy, so a
        // tap (even a programmatic one) can never launch the billing flow.
        if (!priceKnown || buying || active) return
        callbacks.onBuy()
    }

    /** Re-query Play's product details after "Try again". Stale/null answers change nothing. */
    private fun onRetryPrice() {
        if (active) return
        retryButton.isEnabled = false
        retryButton.alpha = 0.6f
        com.scanwhirl.app.util.ProBilling.price(context) { price ->
            if (isAttachedToWindow) {
                retryButton.isEnabled = true
                retryButton.alpha = 1f
                if (!price.isNullOrBlank()) setPrice(price)
            }
        }
    }

    private fun onRestorePurchase() = callbacks.onRestore()

    private fun refreshBuyAvailability() {
        val canBuy = priceKnown && !buying && !active
        buyButton.isEnabled = canBuy
        buyButton.alpha = if (canBuy) 1f else 0.6f
        buyButton.contentDescription = context.getString(
            if (priceKnown) R.string.ux130_l5_pro_buy else R.string.ux130_l5_pro_price_unavailable
        )
    }

    /**
     * Price copy: PRC-001 — the amount is only ever Play's localized price. A null/blank answer
     * (not loaded, billing unavailable, offline) keeps the line on the no-amount placeholder, so
     * no number is invented and the "one time" mark is not shown next to a missing amount.
     */
    fun setPrice(text: String?) {
        showPrice(text)
    }

    private fun showPrice(text: String?) {
        val amount = text?.trim().orEmpty()
        val known = amount.isNotEmpty()
        priceValue.text = if (known) amount else context.getString(R.string.pro_price_play)
        priceValue.setTextSize(
            android.util.TypedValue.COMPLEX_UNIT_SP,
            if (known) 28f else 16f
        )
        // S2 item 9: a missing price is an honest status on the BUY screen, not a claim that
        // payment is unavailable. An already-owned (active) screen has no price/Unlock row at all,
        // so a missing Play price must not surface a purchase-price error there.
        priceKnown = known
        val showError = !known && !active
        priceStatus.visibility = if (showError) View.VISIBLE else View.GONE
        retryButton.visibility = if (showError) View.VISIBLE else View.GONE
        // PR1: no pinned offer without a real Play price. The payment disclosure stays visible in
        // normal page flow; the amount and the purchase surface do not paint. A loaded price
        // re-attaches the measured offer.
        if (!active && ::page.isInitialized && ::offer.isInitialized) {
            val attached = offer.parent != null
            if (known) {
                if (priceInFlow) {
                    content.removeView(priceWrap)
                    offerRow.addView(
                        priceWrap, 0,
                        LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
                    )
                    priceInFlow = false
                }
                priceValue.visibility = View.VISIBLE
                offer.visibility = View.VISIBLE
                if (!attached) {
                    addView(offer, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
                } else {
                    offer.requestLayout()
                }
            } else {
                // Keep the offer in the tree for its ids, but never paint or pin it.
                offer.visibility = View.GONE
                page.setPadding(page.paddingLeft, page.paddingTop, page.paddingRight, 0)
                if (!priceInFlow) {
                    offerRow.removeView(priceWrap)
                    val index = content.indexOfChild(priceStatus).coerceAtLeast(0)
                    content.addView(
                        priceWrap, index,
                        LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                            val m = SwStyle.dp(context, SwStyle.RAIL_DP)
                            setMargins(m, SwStyle.dp(context, 12f), m, 0)
                        }
                    )
                    priceInFlow = true
                }
                priceValue.visibility = View.GONE
            }
        }
        refreshBuyAvailability()
    }

    private fun playEntrance() {
        if (!com.scanwhirl.app.ui.kit.SwMotion.enabled(context)) {
            // Final state immediately: nothing moves for "Remove animations".
            rings.forEach { it.alpha = 0.32f; it.scaleX = 1f; it.scaleY = 1f }
            titleRow.alpha = 1f; titleRow.translationY = 0f
            subtitle.alpha = 1f; subtitle.translationY = 0f
            trustRow.alpha = 1f; trustRow.translationY = 0f
            featureCells.forEach { it.alpha = 1f; it.translationY = 0f }
            return
        }
        val lift = SwStyle.dp(context, 12f)
        entranceSteps += "rings"
        rings.forEachIndexed { index, ring ->
            ring.alpha = 0f
            ring.scaleX = 0.72f
            ring.scaleY = 0.72f
            ring.animate()
                .alpha(0.7f).scaleX(1f).scaleY(1f)
                .setStartDelay(index * 80L)
                .setDuration(600L)
                .withEndAction {
                    ring.animate().alpha(0.32f).setDuration(260L).start()
                }
                .start()
        }
        mark.rotation = 0f
        mark.animate().rotation(360f).setDuration(600L).start()

        titleRow.alpha = 0f
        titleRow.translationY = lift.toFloat()
        entranceSteps += "title"
        titleRow.animate().alpha(1f).translationY(0f)
            .setStartDelay(120L).setDuration(320L).start()
        subtitle.alpha = 0f
        subtitle.translationY = lift * 0.6f
        subtitle.animate().alpha(1f).translationY(0f)
            .setStartDelay(180L).setDuration(320L).start()

        val cascade = mutableListOf(trustRow).apply { addAll(featureCells) }
        entranceSteps += "cascade"
        cascade.forEachIndexed { index, cell ->
            cell.alpha = 0f
            cell.translationY = (lift * 0.7f)
            cell.animate().alpha(1f).translationY(0f)
                .setStartDelay(200L + index * 30L)
                .setDuration(220L)
                .start()
        }
    }

    /**
     * P1: show or hide the full Pro catalogue in place. The control in the page keeps its
     * identity and flips its own label, so tapping "All N Pro tools" never navigates and a
     * second tap collapses the list again.
     */
    private fun setExpanded(expanded: Boolean) {
        this.expanded = expanded
        // Hiding/returning the summary moves the trigger inside the page by exactly the
        // summary's height. Scroll by that amount so the control stays under the finger and
        // cannot jump off-screen; ScrollView clamps when there is not enough range.
        val keepTrigger = !restoringState && ::page.isInitialized && page.isLaidOut &&
            moreRow.parent === content
        val summaryHeight = if (keepTrigger) summaryGrid.height else 0
        // The full list replaces the bundled summary: no tool is advertised twice.
        summaryGrid.visibility = if (expanded) View.GONE else View.VISIBLE
        expandedTools.visibility = if (expanded) View.VISIBLE else View.GONE
        if (keepTrigger && summaryHeight > 0) {
            page.scrollBy(0, if (expanded) -summaryHeight else summaryHeight)
        }
        moreRow.text = if (expanded) {
            context.getString(R.string.copydiet_pro2_show_fewer)
        } else {
            context.getString(R.string.copydiet_pro2_all_tools, ToolRegistry.proCount())
        }
        moreRow.contentDescription = moreRow.text
        // The chevron points at what the next tap does: down to open, up to close.
        moreChevron = if (expanded) R.drawable.ic_chevron_up else R.drawable.ic_chevron_down
        moreRow.setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, moreChevron, 0)
        // TalkBack hears the state as well as the action label.
        ViewCompat.setStateDescription(
            moreRow,
            context.getString(
                if (expanded) R.string.copydiet_pro2_tools_expanded
                else R.string.copydiet_pro2_tools_collapsed
            )
        )
    }

    /** The expanded state is part of this view's own state, so a rebuild keeps it when possible. */
    override fun onSaveInstanceState(): Parcelable =
        SavedState(super.onSaveInstanceState()).apply { expanded = this@ProScreen.expanded }

    override fun onRestoreInstanceState(state: Parcelable?) {
        if (state is SavedState) {
            super.onRestoreInstanceState(state.superState)
            restoringState = true
            setExpanded(state.expanded)
            restoringState = false
        } else {
            super.onRestoreInstanceState(state)
        }
    }

    private class SavedState : View.BaseSavedState {
        var expanded = false

        constructor(superState: Parcelable?) : super(superState)

        constructor(source: Parcel) : super(source) {
            expanded = source.readInt() == 1
        }

        override fun writeToParcel(out: Parcel, flags: Int) {
            super.writeToParcel(out, flags)
            out.writeInt(if (expanded) 1 else 0)
        }

        companion object {
            @JvmField
            val CREATOR: Parcelable.Creator<SavedState> =
                object : Parcelable.Creator<SavedState> {
                    override fun createFromParcel(source: Parcel) = SavedState(source)
                    override fun newArray(size: Int) = arrayOfNulls<SavedState>(size)
                }
        }
    }

    // Test seams (no behavioural change).
    internal fun entrancePlayedForTest(): Boolean = entrancePlayed
    internal fun allToolsPanelForTest(): View = expandedTools
    internal fun summaryGridForTest(): View = summaryGrid
    internal fun isExpandedForTest(): Boolean = expanded
    internal fun moreChevronForTest(): Int = moreChevron
    internal fun titleForTest(): View = titleRow
    internal fun priceWrapForTest(): FrameLayout = priceWrap
    internal fun buyWrapForTest(): FrameLayout = buyWrap
    internal fun restoreRowForTest(): View? = if (::restoreRow.isInitialized) restoreRow else null

    /**
     * One purchase at a time: while Play is answering, the Buy row is disabled and greyed so a
     * double tap cannot open a second billing flow. [ShellActivity] re-enables it on every
     * terminal outcome (and a recreated screen starts disabled while the purchase is in flight).
     */
    fun setBuying(busy: Boolean) {
        buying = busy
        // Get Pro needs BOTH a real price and an idle purchase slot (PRO2 fail-closed).
        refreshBuyAvailability()
        // p2pro #3: Restore used to be a live tap during a Buy and ProBilling.restore() returned
        // silently (its Busy went to a no-op callback). Disable it with an honest accessible
        // state so the user cannot make a request that will be ignored.
        if (::restoreRow.isInitialized) {
            restoreRow.isEnabled = !busy
            restoreRow.alpha = if (busy) 0.6f else 1f
            restoreRow.contentDescription = context.getString(
                if (busy) R.string.pro_purchase_in_progress else R.string.pro_restore
            )
        }
    }

    /**
     * H3 (device sweep 2026-11-19): the pinned bar's bottom edge stops at the page bottom, i.e.
     * exactly above the floating dock. Passed in by the shell so a future dock that really does
     * cover the page (a non-zero overlap) lifts the bar by that amount, never by a guessed one.
     */
    fun keepClearOfDock(overlapPx: () -> Int) {
        dockOverlap = overlapPx
        applyDockOverlap()
        addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> applyDockOverlap() }
    }

    private fun applyDockOverlap() {
        val px = dockOverlap?.invoke() ?: return
        if (px == paddingBottom) return
        // The dock is measured on the same pass as this screen; re-pad after it settles.
        post {
            if (px != paddingBottom) {
                setPadding(paddingLeft, paddingTop, paddingRight, px)
            }
        }
    }

    /** Pinned price + Unlock row (never scrolls out of view). */
    private fun stickyBar(): View {
        val bar = LinearLayout(context).apply {
            orientation = VERTICAL
            setBackgroundColor(SwStyle.color(context, R.color.rv_bg))
        }
        bar.addView(
            View(context).apply {
                setBackgroundColor(SwStyle.color(context, R.color.sw_cyan_hair))
            },
            LayoutParams(LayoutParams.MATCH_PARENT, 1)
        )
        val row = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(
                SwStyle.dp(context, SwStyle.RAIL_DP), SwStyle.dp(context, 8f),
                SwStyle.dp(context, SwStyle.RAIL_DP), SwStyle.dp(context, 8f)
            )
        }
        offerRow = row
        row.addView(priceWrap, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        // The shine is clipped to the button's rounded bounds, never the screen.
        buyWrap.clipChildren = true
        buyWrap.clipToOutline = true
        buyWrap.background = SwStyle.rounded(
            context, android.graphics.Color.TRANSPARENT, radiusDp = 16f
        )
        row.addView(
            buyWrap,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
                .apply { topMargin = SwStyle.dp(context, 8f) }
        )
        // UX5-1: keep the pinned offer two rows (price + purchase). The free exit, Restore and
        // missing-price status sit at the top of the scrollable copy where they are immediately
        // visible, but cannot grow a footer over the promise chips at 130/200% font.
        bar.addView(row, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        return bar
    }
    internal fun featureCellsForTest(): List<View> = featureCells

    /**
     * V077: sibling tiles in one row share the tallest measured height, so unequal label
     * lengths can no longer leave one card visibly shorter than its neighbour.
     */
    private inner class EqualRow(context: Context) : LinearLayout(context) {
        init {
            orientation = HORIZONTAL
        }

        override fun onMeasure(widthSpec: Int, heightSpec: Int) {
            super.onMeasure(widthSpec, heightSpec)
            if (childCount != 2) return
            val tallest = maxOf(getChildAt(0).measuredHeight, getChildAt(1).measuredHeight)
            for (i in 0 until childCount) {
                val child = getChildAt(i)
                child.measure(
                    MeasureSpec.makeMeasureSpec(child.measuredWidth, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(tallest, MeasureSpec.EXACTLY)
                )
            }
            setMeasuredDimension(measuredWidth, tallest)
        }
    }

    /** Design direction #10: one full-width feature row for large type. */
    private fun featureRow(icon: Int, label: Int): View {
        val cell = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = SwStyle.rounded(
                context,
                androidx.core.graphics.ColorUtils.setAlphaComponent(
                    SwStyle.color(context, R.color.tok_pro), 0x2A
                ),
                radiusDp = SwStyle.RADIUS_CARD_DP,
                stroke = androidx.core.graphics.ColorUtils.setAlphaComponent(
                    SwStyle.color(context, R.color.tok_pro), 0x2E
                )
            )
            setPadding(
                SwStyle.dp(context, 14f), SwStyle.dp(context, 12f),
                SwStyle.dp(context, 14f), SwStyle.dp(context, 12f)
            )
            minimumHeight = SwStyle.dp(context, 64f)
        }
        cell.addView(
            ImageView(context).apply {
                setImageResource(icon)
                imageTintList = ColorStateList.valueOf(SwStyle.color(context, R.color.gold_pro_primary))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            },
            LayoutParams(SwStyle.dp(context, 24f), SwStyle.dp(context, 24f))
                .apply { marginEnd = SwStyle.dp(context, 12f) }
        )
        cell.addView(
            SwStyle.text(context, 15f, SwStyle.color(context, R.color.copydiet_pro2_primary), bold = true).apply {
                text = context.getString(label)
                maxLines = 2
                ellipsize = null
                hyphenationFrequency = android.text.Layout.HYPHENATION_FREQUENCY_NONE
                //noinspection WrongConstant
                breakStrategy = android.text.Layout.BREAK_STRATEGY_SIMPLE
                gravity = Gravity.START
            },
            LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        )
        return cell
    }

    private fun feature(icon: Int, label: Int): View {
        // V076/V077: at 200 % the icon sits above the label, giving a long word the whole
        // cell width, and every cell gets the same floor so sibling tiles stay the same height.
        val stacked = resources.configuration.fontScale >= 1.6f
        val cell = LinearLayout(context).apply {
            orientation = if (stacked) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = SwStyle.rounded(
                context,
                androidx.core.graphics.ColorUtils.setAlphaComponent(
                    SwStyle.color(context, R.color.tok_pro), 0x2A
                ),
                radiusDp = SwStyle.RADIUS_CARD_DP,
                stroke = androidx.core.graphics.ColorUtils.setAlphaComponent(
                    SwStyle.color(context, R.color.tok_pro), 0x2E
                )
            )
            val pad = SwStyle.dp(context, if (stacked) 10f else 12f)
            setPadding(pad, SwStyle.dp(context, if (stacked) 12f else 6f),
                pad, SwStyle.dp(context, if (stacked) 12f else 6f))
            minimumHeight = SwStyle.dp(context, if (stacked) 96f else 48f)
        }
        cell.addView(
            ImageView(context).apply {
                setImageResource(icon)
                imageTintList = ColorStateList.valueOf(SwStyle.color(context, R.color.gold_pro_primary))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            },
            LayoutParams(SwStyle.dp(context, 22f), SwStyle.dp(context, 22f)).apply {
                if (stacked) bottomMargin = SwStyle.dp(context, 8f)
                else marginEnd = SwStyle.dp(context, 10f)
            }
        )
        val labelText = context.getString(label)
        val singleWord = !labelText.contains(' ')
        cell.addView(
            SwStyle.text(context, 13.5f, SwStyle.color(context, R.color.copydiet_pro2_primary), bold = true).apply {
                text = labelText
                // UX5-3: SwStyle.text applied the 13.5sp token; no px cap. Three wrap lines are
                // allowed so the measured height always matches the laid-out text at 130/200%.
                maxLines = if (singleWord) 1 else 3
                ellipsize = null
                hyphenationFrequency = android.text.Layout.HYPHENATION_FREQUENCY_NONE
                gravity = if (stacked) Gravity.CENTER else Gravity.START
                //noinspection WrongConstant
                breakStrategy = android.text.Layout.BREAK_STRATEGY_SIMPLE
                setLineSpacing(0f, 1.1f)
                // S1: a single word (Watermark, वॉटरमार्क) must never be split; it shrinks to
                // fit its cell instead. Multi-word labels still wrap at their spaces.
                if (singleWord) {
                    androidx.core.widget.TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(
                        this, 9, 14, 1, android.util.TypedValue.COMPLEX_UNIT_SP
                    )
                }
            },
            if (stacked) LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
            else LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        )
        return cell
    }
}

/**
 * The free exit and Restore sit side by side only when both labels actually fit. A 200% or
 * Hindi "Restore purchase" needs two lines, so the row switches to a vertical stack before the
 * text can clip. The decision is measured, not guessed from locale or font scale. In either
 * orientation the two actions are forced to the same width and height (PRO2 alignment).
 */
private class ActionStack(context: Context) : LinearLayout(context) {

    private var paramsApplied = -1

    init {
        orientation = HORIZONTAL
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        if (childCount == 2 && View.MeasureSpec.getMode(widthSpec) != View.MeasureSpec.UNSPECIFIED) {
            val available = View.MeasureSpec.getSize(widthSpec)
            val needed = naturalWidth(0, available) + naturalWidth(1, available) +
                SwStyle.dp(context, 8f)
            val wanted = if (
                resources.configuration.fontScale >= 1.6f ||
                resources.configuration.screenWidthDp <= 360 ||
                needed > available
            ) VERTICAL else HORIZONTAL
            applyOrientation(wanted)
            if (wanted == VERTICAL) {
                // Enforce on every pass: a stacked pair must share the exact same edges.
                // setMargins clears both the absolute and the relative start/end margins.
                for (i in 0 until childCount) {
                    val lp = getChildAt(i).layoutParams as LayoutParams
                    lp.setMargins(0, lp.topMargin, 0, lp.bottomMargin)
                    lp.marginStart = 0
                    lp.marginEnd = 0
                }
            }
        }
        super.onMeasure(widthSpec, heightSpec)
    }

    private fun applyOrientation(wanted: Int) {
        if (paramsApplied == wanted) return
        orientation = wanted
        paramsApplied = wanted
        for (i in 0 until childCount) {
            val lp = getChildAt(i).layoutParams as LayoutParams
            if (wanted == HORIZONTAL) {
                lp.width = 0
                lp.weight = 1f
                lp.height = LayoutParams.MATCH_PARENT
                lp.setMargins(
                    if (i == 0) 0 else SwStyle.dp(context, 4f), 0,
                    if (i == 0) SwStyle.dp(context, 4f) else 0, 0
                )
                lp.marginStart = if (i == 0) 0 else SwStyle.dp(context, 4f)
                lp.marginEnd = if (i == 0) SwStyle.dp(context, 4f) else 0
            } else {
                lp.width = LayoutParams.MATCH_PARENT
                lp.weight = 0f
                lp.height = LayoutParams.WRAP_CONTENT
                // A stacked pair shares the exact same left/right edges: only the vertical
                // gap differs. setMargins clears the relative start/end pair too.
                lp.setMargins(0, if (i == 0) 0 else SwStyle.dp(context, 8f), 0, 0)
                lp.marginStart = 0
                lp.marginEnd = 0
            }
        }
    }

    /** Probes a child unwrapped, then restores its real layout params for the parent's pass. */
    private fun naturalWidth(index: Int, available: Int): Int {
        val child = getChildAt(index)
        val params = child.layoutParams as LayoutParams
        val width = params.width
        val weight = params.weight
        params.width = LayoutParams.WRAP_CONTENT
        params.weight = 0f
        child.measure(
            View.MeasureSpec.makeMeasureSpec(available, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        val result = child.measuredWidth
        params.width = width
        params.weight = weight
        return result
    }
}
