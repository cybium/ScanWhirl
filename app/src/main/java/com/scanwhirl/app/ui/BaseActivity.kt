package com.scanwhirl.app.ui

import android.content.Context
import android.content.res.Configuration
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import com.scanwhirl.app.R
import com.scanwhirl.app.ui.kit.SwStyle
import com.scanwhirl.app.ui.kit.SwThemeDef
import com.scanwhirl.app.util.Prefs
import com.scanwhirl.app.util.TextSizePrefs

/**
 * Base activity: applies font overlays before inflation and gives every screen the same
 * plain ink background as Home (M08 — the star-field backdrop made Settings, the
 * document screen and the editors look like a different app).
 */
abstract class BaseActivity : AppCompatActivity() {

    /** U1: the def id this instance applied in [onCreate] (null until then). */
    private var appliedThemeId: String? = null

    /** U1: true once this instance asked for a theme recreate - never ask twice. */
    private var themeRecreateIssued = false

    /**
     * Lane Z (council §8): apply the in-app text-size multiplier before the
     * decor view is inflated, for every screen in the app (all activities extend
     * this base — including ShellActivity). Default keeps the phone's own scale.
     *
     * 1.3.1 fontcap fallback: [TextSizePrefs.effectiveFontScale] also clamps the result to
     * [com.scanwhirl.app.util.FontScaleCap.MAX_FONT_SCALE] (130 %). This one wrap is therefore
     * the app-wide cap: every activity, and every dialog/sheet inflated from its context,
     * sees at most 130 %. Only `fontScale` is copied into the new Configuration — density,
     * screen size and locale are left exactly as the phone reported them.
     *
     * This is the only ShellActivity-side change lane Z makes: it lives here in
     * the shared base and never touches ShellActivity.onCreate (lane fixsh owns it).
     */
    override fun attachBaseContext(newBase: Context) {
        val effective = TextSizePrefs.effectiveFontScale(newBase)
        val base = if (effective == TextSizePrefs.systemFontScale(newBase)) {
            newBase
        } else {
            val config = Configuration(newBase.resources.configuration)
            config.fontScale = effective
            newBase.createConfigurationContext(config)
        }
        super.attachBaseContext(base)
    }

    /**
     * v2 UI: 01_home_A — the one bridge for [com.scanwhirl.app.tools.launchGalleryCrop]:
     * every BaseActivity screen can open the gallery auto-crop without registering
     * its own activity result.
     */
    private val galleryCropLauncher = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        val uris = if (result.resultCode == RESULT_OK && result.data != null) {
            com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult
                .fromActivityResultIntent(result.data)
                ?.pages.orEmpty().mapNotNull { it.imageUri }
        } else {
            emptyList()
        }
        if (uris.isNotEmpty()) {
            com.scanwhirl.app.tools.GalleryCrop.deliver(this, uris)
        } else {
            com.scanwhirl.app.tools.GalleryCrop.cancel(this)
        }
    }

    private val manualCropPhotos = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.GetMultipleContents()
    ) { uris ->
        com.scanwhirl.app.tools.GalleryCrop.deliverFallback(this, uris)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Muse-P1: the stored theme overlay first - setTheme must precede any content
        // inflation, and it must precede the font overlay below so a Serif/Mono choice
        // still wins the font family (setTheme applies styles cumulatively: the later
        // style's chain overrides).
        com.scanwhirl.app.ui.kit.SwThemeApplier.apply(this)
        // U1: remember which def this instance actually wears; onResume compares it
        // against the stored choice so a theme picked on another screen repaints here.
        appliedThemeId = SwThemeDef.current(this).id
        VaultAppLifecycle.install(application)
        when (Prefs.fontStyle(this)) {
            Prefs.FONT_SERIF -> setTheme(R.style.Theme_ScanWhirl_Serif)
            Prefs.FONT_MONO -> setTheme(R.style.Theme_ScanWhirl_Mono)
        }
        super.onCreate(savedInstanceState)
        com.scanwhirl.app.tools.GalleryCrop.register(
            this,
            com.scanwhirl.app.tools.GalleryCrop.Host(
                startScanner = { sender ->
                    galleryCropLauncher.launch(
                        androidx.activity.result.IntentSenderRequest.Builder(sender).build()
                    )
                },
                pickPhotos = { manualCropPhotos.launch("image/*") }
            )
        )
        // S1 defect 2: a gallery-crop result may arrive on this recreated instance. Re-attach
        // the saved request so the pages are not silently dropped after a rotation.
        com.scanwhirl.app.tools.GalleryCrop.restoreState(this, savedInstanceState)
        // Edge-to-edge on every Android version; screens then pad themselves via
        // View.applySystemBarsPadding() so the result is identical everywhere.
        WindowCompat.setDecorFitsSystemWindows(window, false)
        // Muse-P1 (slot G1): the window behind every screen follows the def overlay
        // (tok_bg -> swTokBg), not the static rv_bg palette.
        window.setBackgroundDrawable(ColorDrawable(SwStyle.color(this, R.color.tok_bg)))
    }

    /**
     * U1 LIVE repaint: [onCreate] applies the stored def once, so an activity that was
     * already alive when the theme changed on another screen (the gallery) would keep
     * the old palette forever - the owner saw exactly that ("only the menus change").
     * Every resume compares the stored choice with the def this instance wears and
     * recreates into it. One recreate per instance: a screen that already recreated
     * itself for the same change (the gallery, via [recreateForThemeChange]) must not
     * be recreated a second time by this check.
     */
    override fun onResume() {
        super.onResume()
        if (!themeRecreateIssued && !isFinishing && !isDestroyed &&
            SwThemeDef.current(this).id != appliedThemeId
        ) {
            themeRecreateIssued = true
            recreate()
        }
    }

    /**
     * U1: recreate for a theme change this screen itself just applied. Marks the
     * recreate as issued so [onResume]'s staleness check does not queue a second one.
     */
    protected fun recreateForThemeChange() {
        themeRecreateIssued = true
        recreate()
    }

    /** S1 defect 2: keep the pending gallery-crop request across a configuration change. */
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        com.scanwhirl.app.tools.GalleryCrop.saveState(this, outState)
    }

    /** v2 UI: 74_motion — every drill-in uses the kit screen transition. */
    override fun startActivity(intent: android.content.Intent) {
        super.startActivity(intent)
        com.scanwhirl.app.ui.kit.SwMotion.drillIn(this)
    }

    override fun onDestroy() {
        // C04: the gallery-crop bridge is process-wide; a destroyed screen must not stay in it
        // (its Host/Pending lambdas capture this activity).
        com.scanwhirl.app.tools.GalleryCrop.unregister(this)
        super.onDestroy()
    }
}
