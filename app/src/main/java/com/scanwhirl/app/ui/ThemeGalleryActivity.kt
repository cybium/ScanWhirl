package com.scanwhirl.app.ui

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.drawable.RippleDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.core.graphics.ColorUtils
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

/** A real appearance picker: mode, one fictional paper sample and a compact palette list. */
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
                title = getString(R.string.proofline_appearance_title),
                onBack = { finish() }
            ),
            android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        ViewCompat.setAccessibilityHeading(binding.themeModeLabel, true)
        ViewCompat.setAccessibilityHeading(binding.themePaletteHeading, true)
        bindBrightness()
        buildGrid()
        // The recreate that applied a theme lands here: offer the undo it carried.
        val undoId = savedInstanceState?.getString(STATE_UNDO_THEME_ID)
        if (undoId != null) {
            binding.themeGalleryRoot.post {
                if (!isFinishing && !isDestroyed) {
                    binding.themeProofPreview.settleAfterApply()
                    showUndo(undoId)
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_UNDO_THEME_ID, pendingUndoThemeId)
        pendingUndoThemeId = null
    }

    // ---- the 2-up grid ------------------------------------------------------

    private fun buildGrid() {
        val grid = binding.themeGalleryGrid
        grid.removeAllViews()
        val current = SwThemeDef.current(this)
        val gap = SwStyle.dp(this, 12f)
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

    /** Real palette selector: swatches, title and honest state. No nested actions. */
    private fun buildCard(def: SwThemeDef, current: SwThemeDef): View {
        val themed = SwThemeApplier.themed(this, def)
        val cardBinding = ItemThemeGalleryCardBinding.inflate(
            LayoutInflater.from(themed), binding.themeGalleryGrid, false
        )
        val card = cardBinding.root
        card.tag = def.id
        val selected = def == current
        val locked = !def.allowedFor(this)
        card.isSelected = selected
        card.isFocusable = true
        SwStyle.asButton(card)
        // Gold Leaf still uses the canonical offer and is rechecked on selection.
        card.setOnClickListener {
            if (locked) ProOffer.require(this) else chooseTheme(def)
        }
        SwMotion.press(card)
        card.background = RippleDrawable(
            ColorStateList.valueOf(ColorUtils.setAlphaComponent(SwStyle.color(themed, R.color.tok_accent), 34)),
            SwStyle.rounded(
                themed,
                SwStyle.color(themed, R.color.tok_surface),
                12f,
                SwStyle.color(themed, if (selected) R.color.tok_accent else R.color.tok_line),
                if (selected) 2f else 1f
            ),
            null
        )
        card.setOnFocusChangeListener { view, focused ->
            view.foreground = if (focused) SwStyle.focusOutline(themed, 12f) else null
        }

        val primaryName = getString(def.nameRes)
        val hindiName = getString(def.hindiNameRes)
        cardBinding.themeCardName.text = primaryName
        cardBinding.themeCardNameHi.text = hindiName
        cardBinding.themeCardNameHi.isVisible = hindiName != primaryName

        // Retain measured AA on curated palettes and honest wallpaper labels on Auto.
        val badgeText = if (def.isDynamic) {
            getString(R.string.theme_gallery_auto_wallpaper)
        } else {
            getString(checkNotNull(SwContrast.badge(this, def)).labelRes)
        }
        cardBinding.themeCardBadge.text = badgeText
        cardBinding.themeCardCurrentPill.visibility =
            if (selected) View.VISIBLE else View.INVISIBLE
        cardBinding.themeCardLocked.isVisible = locked
        cardBinding.themeCardLockLabel.isVisible = locked

        card.contentDescription = buildList {
            add(primaryName)
            if (hindiName != primaryName) add(hindiName)
            add(badgeText)
            if (locked) add(getString(R.string.badge_pro))
            if (selected) add(getString(R.string.theme_gallery_current))
        }.joinToString(", ")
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
        fun render() {
            val checked = SwBrightness.current(this)
            for ((value, cell) in cells) {
                val on = value == checked
                cell.text = getString(SwBrightness.labelRes(value))
                cell.contentDescription = cell.text
                cell.isSelected = on
                cell.isClickable = true
                cell.isFocusable = true
                SwStyle.asButton(cell)
                cell.setOnFocusChangeListener { view, focused ->
                    view.foreground = if (focused) SwStyle.focusOutline(this, 8f) else null
                }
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

    companion object {
        /** Undo window for a theme switch (Material's snackbar undo convention). */
        const val UNDO_WINDOW_MS = 5000

        private const val STATE_UNDO_THEME_ID = "theme_gallery_undo_id"

        fun intent(context: Context): Intent =
            Intent(context, ThemeGalleryActivity::class.java)
    }
}
