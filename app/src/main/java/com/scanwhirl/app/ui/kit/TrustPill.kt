package com.scanwhirl.app.ui.kit

import android.content.Context
import android.content.res.ColorStateList
import android.util.TypedValue
import androidx.appcompat.widget.AppCompatTextView
import androidx.core.graphics.ColorUtils
import com.scanwhirl.app.R

/**
 * v2 UI: 01_home_A / 06_pro — the one green promise pill: "Private · No ads".
 *
 * UI-identity (I6): every screen shows the same shield-check, the same theme's trust
 * green and the same words. The camera scanner, QR reader and English text reader run
 * in Google Play services and may fetch themselves once, so the copy promises privacy
 * and no ads; it never claims the app never touches a network (D-11, 2026-11-20).
 */
class TrustPill(context: Context) : AppCompatTextView(context) {

    init {
        // GPT design spec §2: 12sp medium label in a 26dp pill, 8dp side padding.
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        typeface = SwType.medium(context)
        maxLines = 1
        // Never split a word; a host that cannot fit the pill puts it on its own line.
        ellipsize = android.text.TextUtils.TruncateAt.END
        hyphenationFrequency = android.text.Layout.HYPHENATION_FREQUENCY_NONE
        // I6: the 26dp visible pill from the design spec, 12sp medium label.
        minimumHeight = SwStyle.dp(context, 26f)
        // W5a-2: the pills share rows with titles; cap the label at 13dp so a large system
        // font can never make a header row wider than the phone (12sp = 12dp at 100 %).
        val density = resources.displayMetrics.density
        val scaled = resources.displayMetrics.scaledDensity
        setTextSize(TypedValue.COMPLEX_UNIT_PX, minOf(12f * scaled, 13f * density))
        setTextColor(SwStyle.color(context, R.color.ok_green))
        val ink = SwStyle.color(context, R.color.ok_green)
        background = SwStyle.pill(
            context,
            ink,
            SwStyle.color(context, R.color.ok_green_soft),
            // 1.3.0 keyline: the same trust green at 25% (shipped dark #4038EF7D).
            ColorUtils.setAlphaComponent(ink, 0x40)
        )
        val padH = SwStyle.dp(context, 8f)
        val padV = SwStyle.dp(context, 4f)
        setPadding(padH, padV, padH, padV)
        compoundDrawablePadding = SwStyle.dp(context, 4f)
        includeFontPadding = false
    }

    fun set(iconRes: Int, text: CharSequence) {
        this.text = text
        // Size the icon BEFORE handing it to the TextView so it sits centred on the
        // label baseline instead of in the top-left of a larger slot.
        val size = SwStyle.dp(context, 12f)
        val icon = androidx.appcompat.content.res.AppCompatResources.getDrawable(context, iconRes)?.mutate()
        icon?.setBounds(0, 0, size, size)
        setCompoundDrawablesRelative(icon, null, null, null)
        compoundDrawableTintList = ColorStateList.valueOf(SwStyle.color(context, R.color.ok_green))
        gravity = android.view.Gravity.CENTER_VERTICAL
    }

    companion object {
        // I6: every screen-header pill (Tools, Vault, Me) is the same promise with the same
        // glyph (Vault's shield-check), so no header can drift to a different wording.
        private fun privateNoAds(context: Context): TrustPill = TrustPill(context).apply {
            set(R.drawable.ic_sym_verified_user, context.getString(R.string.trust_offline_no_ads))
        }

        fun offlineNoAds(context: Context): TrustPill = privateNoAds(context)

        fun allOffline(context: Context): TrustPill = privateNoAds(context)

        // Legacy single-fact styles. Screen headers and Pro use the shared private/no-ads pill.
        fun noAds(context: Context): TrustPill = TrustPill(context).apply {
            set(R.drawable.ic_sym_block, context.getString(R.string.trust_no_ads))
        }

        fun noAccount(context: Context): TrustPill = TrustPill(context).apply {
            set(R.drawable.ic_sym_person_off, context.getString(R.string.trust_no_account))
        }

        fun offline(context: Context): TrustPill = TrustPill(context).apply {
            set(R.drawable.ic_sym_wifi_off, context.getString(R.string.trust_offline))
        }
    }
}
