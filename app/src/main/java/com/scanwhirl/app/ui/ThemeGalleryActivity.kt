package com.scanwhirl.app.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import com.scanwhirl.app.R
import com.scanwhirl.app.databinding.ActivityThemeGalleryBinding
import com.scanwhirl.app.databinding.ItemThemeGalleryCardBinding
import com.scanwhirl.app.ui.kit.ProOffer
import com.scanwhirl.app.ui.kit.SwBrightness
import com.scanwhirl.app.ui.kit.SwContrast
import com.scanwhirl.app.ui.kit.SwHaptics
import com.scanwhirl.app.ui.kit.SwHeader
import com.scanwhirl.app.ui.kit.SwMotion
import com.scanwhirl.app.ui.kit.SwSnackbar
import com.scanwhirl.app.ui.kit.SwStyle
import com.scanwhirl.app.ui.kit.SwThemeApplier
import com.scanwhirl.app.ui.kit.SwThemeDef
import com.scanwhirl.app.util.Prefs

/**
 * Muse-P1 B2 (SLOT-step1d): the theme gallery.
 *
 * Mode (System, Light, Dark) comes first and shares Settings' [SwBrightness].
 * The current palette has one fictional document sample. Each [SwThemeDef]
 * shows its real swatches under its own [SwThemeApplier.themed] overlay, with
 * its measured [SwContrast] badge or Auto's wallpaper label.
 *
 * Tapping a card persists the def ([Prefs.setThemeId]) and recreates; the
 * recreated screen offers Undo for [UNDO_WINDOW_MS], carrying the previous id
 * through the saved state so the window survives the recreate it caused.
 */
class ThemeGalleryActivity : BaseActivity() {

    private lateinit var binding: ActivityThemeGalleryBinding

    /** The def to restore if Undo is tapped; handed to the next instance via saved state. */
    private var pendingUndoThemeId: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityThemeGalleryBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.root.applySystemBarsPadding()
        binding.themeGalleryHeaderHost.addView(
            SwHeader.build(
                this,
                title = getString(R.string.muse_clarity_appearance_title),
                onBack = { finish() }
            ),
            android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        ViewCompat.setAccessibilityHeading(binding.themeModeHeading, true)
        ViewCompat.setAccessibilityHeading(binding.themePaletteHeading, true)
        val current = SwThemeDef.current(this)
        binding.themeGalleryCurrentName.setText(current.nameRes)
        bindBrightness()
        buildGrid(current)
        // The recreate that applied a theme lands here: offer the undo it carried.
        val undoId = savedInstanceState?.getString(STATE_UNDO_THEME_ID)
        if (undoId != null) {
            binding.themeGalleryRoot.post {
                if (!isFinishing && !isDestroyed) showUndo(undoId)
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_UNDO_THEME_ID, pendingUndoThemeId)
        pendingUndoThemeId = null
    }

    // ---- the 2-up grid ------------------------------------------------------

    private fun buildGrid(current: SwThemeDef) {
        val grid = binding.themeGalleryGrid
        grid.removeAllViews()
        val gap = SwStyle.dp(this, 8f)
        var row: LinearLayout? = null
        SwThemeDef.entries.forEachIndexed { index, def ->
            if (index % 2 == 0) {
                row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.TOP
                }
                grid.addView(
                    row,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = gap }
                )
            }
            val params = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            ).apply {
                if (index % 2 == 0) marginEnd = gap / 2 else marginStart = gap / 2
            }
            row!!.addView(buildCard(def, current), params)
        }
    }

    /**
     * A swatch under [def]'s own overlay. The whole card is the sole target.
     */
    private fun buildCard(def: SwThemeDef, current: SwThemeDef): View {
        val themed = SwThemeApplier.themed(this, def)
        val inflater = LayoutInflater.from(themed)
        val cardBinding = ItemThemeGalleryCardBinding.inflate(
            inflater, binding.themeGalleryGrid, false
        )
        val card = cardBinding.root
        card.tag = def.id
        card.isClickable = true
        card.isFocusable = true
        // Gold Leaf is a Pro palette: Free users get a locked card that opens the
        // Pro offer instead of applying it (the applier refuses it as well).
        val locked = !def.allowedFor(this)
        card.setOnClickListener {
            if (locked) ProOffer.require(this) else chooseTheme(def)
        }
        SwStyle.asButton(card)
        addFocusOutline(card, 16f)
        SwMotion.press(card)

        // Locale-pure palette names: Hindi shows Hindi, English shows English.
        val showingHindi = com.scanwhirl.app.util.AppLanguage.showingHindi(this)
        val primaryName = getString(def.nameRes)
        cardBinding.themeCardName.text = primaryName
        cardBinding.themeCardName.typeface = com.scanwhirl.app.ui.kit.SwType.editorial(this, bold = true)
        cardBinding.themeCardNameHi.text = if (showingHindi) getString(def.hindiNameRes) else ""
        cardBinding.themeCardNameHi.isVisible = showingHindi && getString(def.hindiNameRes) != primaryName

        // Explain palette status cleanly without cryptic bare badges or mid-word breaks.
        val badgeText = if (def.isDynamic) {
            getString(R.string.theme_gallery_auto_wallpaper)
        } else {
            val contrastLabel = getString(checkNotNull(SwContrast.badge(this, def)).labelRes)
            getString(R.string.cyb_theme_contrast_label, contrastLabel)
        }
        cardBinding.themeCardBadge.text = badgeText
        cardBinding.themeCardBadge.maxLines = 2
        cardBinding.themeCardFacts.orientation = LinearLayout.VERTICAL
        cardBinding.themeCardFacts.gravity = Gravity.START
        cardBinding.themeCardBadge.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        val selected = def == current
        // Auto's wallpaper label is the only full phrase. Give it a whole row
        // so it never has to fit beside Current at narrow widths or large text.
        if (def.isDynamic) {
            cardBinding.themeCardFacts.orientation = LinearLayout.VERTICAL
            cardBinding.themeCardFacts.gravity = Gravity.START
            cardBinding.themeCardBadge.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        // The real Pro label sits by the contrast fact, not over the swatches.
        if (locked) {
            cardBinding.themeCardStatus.addView(
                SwStyle.proBadge(themed).apply {
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                },
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT
                ).apply { gravity = Gravity.END or Gravity.CENTER_VERTICAL }
            )
        }

        // Selected: accent ring + check + "Current". Keep the slot reserved so
        // selecting a palette does not reflow its label while the screen reloads.
        card.isSelected = selected
        card.setBackgroundResource(
            if (selected) R.drawable.bg_theme_card_selected else R.drawable.bg_theme_card_preview
        )
        cardBinding.themeCardCurrentPill.visibility =
            if (selected) View.VISIBLE else View.INVISIBLE

        val spoken = buildList {
            add(primaryName)
            add(badgeText)
            if (locked) add(getString(R.string.badge_pro))
            if (selected) add(getString(R.string.theme_gallery_current))
        }
        card.contentDescription = spoken.joinToString(", ")
        return card
    }

    // ---- one theme choice ---------------------------------------------------

    private fun chooseTheme(def: SwThemeDef) {
        // The card is the gate, but never trust only the view state: a Pro-only
        // palette is refused here too (the applier refuses it as a third guard).
        if (!def.allowedFor(this)) {
            ProOffer.require(this)
            return
        }
        val current = SwThemeDef.current(this)
        if (def == current) return
        pendingUndoThemeId = current.id
        SwHaptics.tick(binding.themeGalleryRoot)
        Prefs.setThemeId(this, def.id)
        // U1: the one recreate for this change - the base onResume check must not repeat it.
        recreateForThemeChange()
    }

    /** Undo window after a theme change: restores the previous def, no second undo. */
    private fun showUndo(previousId: String) {
        val previous = SwThemeDef.byId(previousId)
        SwSnackbar.show(
            activity = this,
            root = binding.themeGalleryRoot,
            message = getString(R.string.theme_gallery_applied),
            actionLabel = getString(R.string.undo),
            durationMs = UNDO_WINDOW_MS
        ) {
            Prefs.setThemeId(this, previous.id)
            // U1: same one-recreate rule as choosing a theme.
            recreateForThemeChange()
        }
    }

    // ---- brightness (the one axis, shared with Settings) --------------------

    private fun bindBrightness() {
        val cells = listOf(
            Prefs.THEME_SYSTEM to binding.themeBrightnessSystem,
            Prefs.THEME_LIGHT to binding.themeBrightnessLight,
            Prefs.THEME_DARK to binding.themeBrightnessDark
        )
        for ((value, cell) in cells) {
            cell.text = getString(SwBrightness.labelRes(value))
            cell.contentDescription = cell.text
            cell.isFocusable = true
            cell.accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, node: AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, node)
                    node.className = android.widget.RadioButton::class.java.name
                    node.isCheckable = true
                    node.isChecked = host.isSelected
                }
            }
            addFocusOutline(cell, 10f)
        }
        fun render() {
            val checked = SwBrightness.current(this)
            for ((value, cell) in cells) {
                val on = value == checked
                cell.isSelected = on
                cell.setTextColor(
                    SwStyle.color(this, if (on) R.color.tok_accent else R.color.tok_text_2)
                )
                cell.setBackgroundResource(
                    if (on) R.drawable.bg_theme_segment_selected else 0
                )
                cell.setOnClickListener {
                    SwBrightness.apply(this, value)
                    render()
                }
            }
        }
        render()
    }

    private fun addFocusOutline(view: View, radiusDp: Float) {
        view.setOnFocusChangeListener { v, focused ->
            v.foreground = if (focused) SwStyle.focusOutline(v.context, radiusDp) else null
        }
    }

    companion object {
        /** Undo window for a theme switch (Material's snackbar undo convention). */
        const val UNDO_WINDOW_MS = 5000

        private const val STATE_UNDO_THEME_ID = "theme_gallery_undo_id"

        fun intent(context: Context): Intent =
            Intent(context, ThemeGalleryActivity::class.java)
    }
}
