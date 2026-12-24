package com.scanwhirl.app.ui.shell

import android.content.Context
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.widget.SwitchCompat
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.scanwhirl.app.R
import com.scanwhirl.app.ScanWhirlApp
import com.scanwhirl.app.ui.kit.SwStyle
import com.scanwhirl.app.ui.kit.SwType
import com.scanwhirl.app.ui.kit.TrustPill
import com.scanwhirl.app.util.Prefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 1.4.0 — Me tab. Two grouped cards on the one 16dp rail:
 *  1. the Pro row;
 *  2. Also save to Documents (switch), Settings, Backup & restore, Trash (with its count), About.
 * Every push row keeps a visible chevron; dividers inside a card are the quiet `tok_line`.
 */
class MeScreen(
    private val context: Context,
    private val callbacks: Callbacks
) : LinearLayout(context) {

    interface Callbacks {
        fun onPro()
        fun onSettings()
        fun onBackup()
        fun onTrash()
        fun onAbout()
    }

    val list: LinearLayout

    /** Large system font: the decorations give the text their width and height. */
    private val largeFont = context.resources.configuration.fontScale >= 1.6f

    init {
        orientation = VERTICAL
        setPadding(0, 0, 0, SwStyle.dp(context, 20f))

        val bar = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val pad = SwStyle.dp(context, SwStyle.RAIL_DP)
            setPadding(pad, SwStyle.dp(context, 10f), pad, SwStyle.dp(context, 6f))
            minimumHeight = SwStyle.dp(context, SwStyle.HEADER_HEIGHT_DP)
        }
        bar.addView(
            SwStyle.text(
                context, SwType.TITLE_SP, SwStyle.color(context, R.color.text_hologram_hi), bold = true
            ).apply {
                text = context.getString(R.string.me_title)
                typeface = SwType.editorial(context, SwType.BOLD)
                maxLines = 2
            },
            LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        )
        bar.addView(TrustPill.offlineNoAds(context))
        addView(bar)

        list = LinearLayout(context).apply {
            id = R.id.swMeList
            orientation = VERTICAL
            val inset = SwStyle.dp(context, SwStyle.RAIL_DP)
            setPadding(inset, SwStyle.dp(context, 8f), inset, 0)
        }
        addView(list)
        buildRows()
    }

    /** Rebuilds the rows: the Pro row's wording follows a purchase or a test flip. */
    fun refreshProState() {
        buildRows()
    }

    private fun buildRows() {
        list.removeAllViews()
        val pro = com.scanwhirl.app.util.ProGate.isPro(context)
        val proCard = groupCard()
        proCard.addView(
            row(
                R.drawable.ic_sym_star_filled,
                context.getString(if (pro) R.string.me_pro_active else R.string.me_pro),
                context.getString(if (pro) R.string.me_pro_active_summary else R.string.me_pro_summary),
                R.id.swMePro,
                gold = true
            ) { callbacks.onPro() }
        )
        list.addView(proCard, cardParams(top = 4f))

        val card = groupCard()
        // Single Appearance door straight to ThemeGalleryActivity.
        card.addView(
            row(
                R.drawable.ic_sym_tune,
                context.getString(R.string.cybium_appearance_row_title),
                context.getString(R.string.cybium_appearance_row_summary),
                R.id.swMeAppearance
            ) {
                context.startActivity(com.scanwhirl.app.ui.ThemeGalleryActivity.intent(context))
            }
        )
        card.addView(divider())
        val switchRow = toggleRow(
            R.drawable.ic_sw_save_documents,
            context.getString(R.string.me_also_save_to_documents),
            context.getString(R.string.me_also_save_to_documents_summary),
            R.id.swMeAlsoSave,
            R.id.swMeAlsoSaveSwitch,
            Prefs.autoCopyToDocuments(context)
        ) { checked -> Prefs.setAutoCopyToDocuments(context, checked) }
        card.addView(switchRow)
        card.addView(divider())
        card.addView(
            row(
                R.drawable.ic_sym_settings,
                context.getString(R.string.me_settings),
                context.getString(R.string.me_settings_summary),
                R.id.swMeSettings
            ) { callbacks.onSettings() }
        )
        card.addView(divider())
        card.addView(
            row(
                R.drawable.ic_sw_backup,
                context.getString(R.string.me_backup),
                context.getString(R.string.me_backup_summary),
                R.id.swMeBackup
            ) { callbacks.onBackup() }
        )
        card.addView(divider())
        val trashBadge = badge()
        card.addView(
            row(
                R.drawable.ic_sym_delete,
                context.getString(R.string.me_trash),
                context.getString(R.string.me_trash_summary),
                R.id.swMeTrash,
                trail = trashBadge
            ) { callbacks.onTrash() }
        )
        loadTrashCount(trashBadge)
        card.addView(divider())
        card.addView(
            row(
                R.drawable.ic_sym_info,
                context.getString(R.string.me_about),
                context.getString(R.string.me_about_summary),
                R.id.swMeAbout
            ) { callbacks.onAbout() }
        )
        list.addView(card, cardParams(top = 12f))
        list.addView(transparencyCard(), cardParams(top = 14f))
    }

    /** Plain-language 3-row privacy transparency card matching ScanWhirl's real architecture. */
    private fun transparencyCard(): View {
        val box = groupCard().apply {
            id = R.id.swMeTransparencyCard
            val pad = SwStyle.dp(context, 14f)
            setPadding(pad, pad, pad, pad)
        }
        box.addView(
            SwStyle.text(context, 15f, SwStyle.color(context, R.color.tok_text), bold = true).apply {
                text = context.getString(R.string.cybium_transparency_title)
                typeface = SwType.editorial(context, SwType.BOLD)
            }
        )
        fun item(titleRes: Int, bodyRes: Int) {
            box.addView(
                SwStyle.text(context, 13.5f, SwStyle.color(context, R.color.tok_text), bold = true).apply {
                    text = context.getString(titleRes)
                },
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    topMargin = SwStyle.dp(context, 10f)
                }
            )
            box.addView(
                SwStyle.text(context, 12.5f, SwStyle.color(context, R.color.tok_text_2)).apply {
                    text = context.getString(bodyRes)
                    setLineSpacing(0f, 1.15f)
                },
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    topMargin = SwStyle.dp(context, 2f)
                }
            )
        }
        item(R.string.cybium_transparency_docs_title, R.string.cybium_transparency_docs_body)
        item(R.string.cybium_transparency_ml_title, R.string.cybium_transparency_ml_body)
        item(R.string.cybium_transparency_play_title, R.string.cybium_transparency_play_body)
        return box
    }

    private fun cardParams(top: Float): LayoutParams =
        LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = SwStyle.dp(context, top)
        }

    private fun groupCard(): LinearLayout = LinearLayout(context).apply {
        orientation = VERTICAL
        // One grouped card: flat surface, 16dp radius, one decorative line.
        background = SwStyle.groupCard(context)
    }

    private fun divider(): View = View(context).apply {
        setBackgroundColor(SwStyle.color(context, R.color.tok_line))
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, SwStyle.dp(context, 1f).coerceAtLeast(1)).apply {
            val inset = SwStyle.dp(context, 14f)
            setMargins(inset, 0, inset, 0)
        }
    }

    private fun badge(): TextView = SwStyle.text(
        context, SwType.CAPTION_SP, SwStyle.color(context, R.color.text_hologram_mid), bold = true
    ).apply {
        id = R.id.sh14TrashCount
        gravity = Gravity.CENTER
        minimumWidth = SwStyle.dp(context, 24f)
        setPadding(SwStyle.dp(context, 8f), 0, SwStyle.dp(context, 8f), 0)
        background = SwStyle.rounded(context, SwStyle.color(context, R.color.tok_surface_3), 999f)
        isVisible = false
    }

    /** The Trash count is a disk fact, so it is read off the main thread and filled in later. */
    private fun loadTrashCount(badge: TextView) {
        val owner = (context as? androidx.lifecycle.LifecycleOwner)?.lifecycleScope ?: return
        owner.launch {
            val count = withContext(Dispatchers.IO) {
                runCatching {
                    ScanWhirlApp.from(context).repository.trashCount()
                }.getOrDefault(0)
            }
            if (!isAttachedToWindow) return@launch
            badge.text = context.getString(R.string.sh14_me_trash_count, count)
            badge.isVisible = true
        }
    }

    /** A Me row whose only control is a switch. The card itself is the full 48dp target. */
    private fun toggleRow(
        icon: Int,
        title: String,
        summary: String,
        id: Int,
        switchId: Int,
        checked: Boolean,
        onToggle: (Boolean) -> Unit
    ): View {
        val row = RowCard(context).apply {
            this.id = id
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = null
            minimumHeight = SwStyle.dp(context, SwStyle.TOUCH_MIN_DP)
            setPadding(
                SwStyle.dp(context, 14f), SwStyle.dp(context, 8f),
                SwStyle.dp(context, 14f), SwStyle.dp(context, 8f)
            )
            contentDescription = "$title, $summary"
        }
        row.addView(rowIcon(icon), iconParams())
        val info = infoColumn(title, summary, highlight = false)
        row.addView(info, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        val toggle = SwitchCompat(context).apply {
            this.id = switchId
            isChecked = checked
            contentDescription = title
            isFocusable = true
            minimumWidth = SwStyle.dp(context, SwStyle.TOUCH_MIN_DP)
            minimumHeight = SwStyle.dp(context, SwStyle.TOUCH_MIN_DP)
        }
        row.addView(
            toggle,
            LayoutParams(LayoutParams.WRAP_CONTENT, SwStyle.dp(context, SwStyle.TOUCH_MIN_DP)).apply {
                if (largeFont) gravity = Gravity.TOP
            }
        )
        toggle.setOnCheckedChangeListener { _, value -> onToggle(value) }
        row.isClickable = true
        row.isFocusable = true
        row.setOnClickListener { toggle.isChecked = !toggle.isChecked }
        return row
    }

    private fun row(
        icon: Int,
        title: String,
        summary: String,
        id: Int,
        gold: Boolean = false,
        trail: View? = null,
        onClick: () -> Unit
    ): View {
        val row = RowCard(context).apply {
            this.id = id
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = null
            minimumHeight = SwStyle.dp(context, 56f)
            isClickable = true
            isFocusable = true
            contentDescription = if (summary.isBlank()) title else "$title, $summary"
            setPadding(
                SwStyle.dp(context, 14f), SwStyle.dp(context, 8f),
                SwStyle.dp(context, 14f), SwStyle.dp(context, 8f)
            )
            setOnClickListener { onClick() }
        }
        row.addView(rowIcon(icon, gold), iconParams())
        row.addView(infoColumn(title, summary, highlight = gold), LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        trail?.let {
            row.addView(
                it,
                LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
                    .apply { marginEnd = SwStyle.dp(context, 8f) }
            )
        }
        // Every push row keeps its visible chevron (spec §Shell/Me).
        row.addView(
            ImageView(context).apply {
                this.id = R.id.sh14MeChevron
                setImageResource(R.drawable.ic_sym_chevron_right)
                imageTintList = ColorStateList.valueOf(SwStyle.color(context, R.color.tok_chevron))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            },
            LayoutParams(SwStyle.dp(context, 22f), SwStyle.dp(context, 22f))
        )
        return row
    }

    private fun iconParams(): LayoutParams = LayoutParams(
        SwStyle.dp(context, if (largeFont) 20f else 24f),
        SwStyle.dp(context, if (largeFont) 20f else 24f)
    ).apply { marginEnd = SwStyle.dp(context, 14f) }

    private fun rowIcon(icon: Int, gold: Boolean = false): ImageView = ImageView(context).apply {
        setImageResource(icon)
        imageTintList = ColorStateList.valueOf(
            SwStyle.color(context, if (gold) R.color.gold_pro_primary else R.color.cyan_primary)
        )
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun infoColumn(title: String, summary: String, highlight: Boolean): LinearLayout =
        LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            addView(
                SwStyle.text(
                    context, SwType.BODY_SP,
                    SwStyle.color(
                        context,
                        if (highlight) R.color.gold_pro_primary else R.color.text_hologram_hi
                    ),
                    bold = true
                ).apply {
                    text = title
                    if (largeFont) setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 14f)
                    maxLines = 2
                }
            )
            addView(
                SwStyle.text(
                    context,
                    if (largeFont) SwType.CAPTION_SP - 0.5f else 13f,
                    SwStyle.color(context, R.color.text_hologram_dim)
                ).apply {
                    text = summary
                },
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
                    .apply { topMargin = SwStyle.dp(context, 2f) }
            )
        }

    /**
     * ATLAS-F2 (004): a Me row is a text card, so its height is never a design decision —
     * it is whatever the wrapped title + summary need. A plain wrap_content row still lets a
     * limited height spec crush the second summary line, which cut "30 days" at the card
     * border at 200 %. Measuring the row with an unbounded height makes the card grow instead;
     * the tab's ScrollView then scrolls. The 48dp floor still applies.
     */
    private class RowCard(context: Context) : LinearLayout(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            super.onMeasure(
                widthMeasureSpec,
                android.view.View.MeasureSpec.makeMeasureSpec(
                    0, android.view.View.MeasureSpec.UNSPECIFIED
                )
            )
        }
    }
}
