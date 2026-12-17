package com.scanwhirl.app.ui

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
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
 * Every [SwThemeDef] is rendered as a live mini-mock of a ScanWhirl screen,
 * inflated under its OWN overlay ([SwThemeApplier.themed] with an explicit def)
 * - never the currently selected theme - so the grid is a real side-by-side of
 * the whole slate. A curated card carries its honest T1-derived AA badge
 * ([SwContrast]); Auto cannot be statically gated and says "Uses your
 * wallpaper" instead. The brightness axis (System / Light / Dark) stays a
 * separate control on the same screen, sharing Settings' one implementation
 * ([SwBrightness]).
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
                title = getString(R.string.theme_gallery_title),
                subtitle = getString(R.string.theme_gallery_subtitle),
                onBack = { finish() }
            ),
            android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        buildGrid()
        bindBrightness()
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

    /**
     * One preview card under [def]'s own overlay. The mini-mock controls are a
     * picture; the CARD is the single 48dp+ target with one TalkBack name.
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
        SwMotion.press(card)

        // Bilingual name, per the existing convention: the localized name first,
        // then the Hindi label only when it says something the first line doesn't
        // (in a Hindi UI the two are the same string - show it once).
        val primaryName = getString(def.nameRes)
        val hindiName = getString(def.hindiNameRes)
        cardBinding.themeCardName.text = primaryName
        cardBinding.themeCardNameHi.text = hindiName
        cardBinding.themeCardNameHi.isVisible = hindiName != primaryName

        // Badge: curated defs show their measured level (never hidden, only
        // downgraded); Auto names the wallpaper because dynamic colour cannot be
        // statically gated (PHASE1 §7 T5).
        val badgeText = if (def.isDynamic) {
            getString(R.string.theme_gallery_auto_wallpaper)
        } else {
            getString(checkNotNull(SwContrast.badge(this, def)).labelRes)
        }
        cardBinding.themeCardBadge.text = badgeText

        // Locked (Pro-only palette): a lock glyph over the preview and the standard
        // Pro pill, so the card reads as premium without changing the AA fact.
        if (locked) {
            val pro = SwStyle.proBadge(themed)
            cardBinding.themeCardPreview.addView(
                pro,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT
                ).apply { gravity = Gravity.BOTTOM or Gravity.END }
            )
            val lock = ImageView(themed).apply {
                setImageResource(R.drawable.ic_sym_lock_filled)
                imageTintList = ColorStateList.valueOf(
                    SwStyle.color(themed, R.color.tok_pro)
                )
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            val lockSize = SwStyle.dp(this, 20f)
            cardBinding.themeCardPreview.addView(
                lock,
                FrameLayout.LayoutParams(lockSize, lockSize).apply { gravity = Gravity.CENTER }
            )
        }

        // The switch is a preview of the OFF state: real thumb/track tokens, and
        // never a focusable dead control (the card is the one target).
        cardBinding.themeCardSwitch.apply {
            isClickable = false
            isFocusable = false
            thumbTintList = ColorStateList.valueOf(
                SwStyle.color(themed, R.color.tok_switch_thumb_off)
            )
            trackTintList = ColorStateList.valueOf(
                SwStyle.color(themed, R.color.tok_switch_track_off)
            )
        }

        // Selected: accent ring + check + "Current" (INVISIBLE, not GONE, so the
        // card keeps one height whether or not it is the current theme).
        val selected = def == current
        card.setBackgroundResource(
            if (selected) R.drawable.bg_theme_card_selected else R.drawable.bg_theme_card_preview
        )
        cardBinding.themeCardCurrentPill.visibility =
            if (selected) View.VISIBLE else View.INVISIBLE

        val spoken = buildList {
            add(primaryName)
            if (hindiName != primaryName) add(hindiName)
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
        fun render() {
            val checked = SwBrightness.current(this)
            for ((value, cell) in cells) {
                val on = value == checked
                cell.text = getString(SwBrightness.labelRes(value))
                cell.contentDescription = cell.text
                cell.isSelected = on
                cell.isClickable = true
                cell.isFocusable = true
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
