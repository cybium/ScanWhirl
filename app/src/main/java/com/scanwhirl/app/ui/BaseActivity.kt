package com.scanwhirl.app.ui

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import com.scanwhirl.app.R
import com.scanwhirl.app.util.Prefs
import com.scanwhirl.app.util.TextSizePrefs

/**
 * Base activity: applies font overlays before inflation and gives every screen the same
 * plain ink background as Home (M08 — the star-field backdrop made Settings, the
 * document screen and the editors look like a different app).
 */
abstract class BaseActivity : AppCompatActivity() {

    /** The capped scale this instance applied in [attachBaseContext]. */
    private var appliedFontScale = 1f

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
            val wrapped = newBase.createConfigurationContext(config)
            // Keep DisplayMetrics in lockstep with the Configuration. Some Resources copies
            // retain the base scaledDensity after only fontScale changes; text would then
            // still be measured at the phone's 200 % while layouts read the capped 130 %.
            // Only scaledDensity (density × fontScale) is derived here; density is untouched.
            wrapped.resources.displayMetrics.scaledDensity =
                wrapped.resources.displayMetrics.density * effective
            wrapped
        }
        appliedFontScale = effective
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
        VaultAppLifecycle.install(application)
        when (Prefs.fontStyle(this)) {
            Prefs.FONT_SERIF -> setTheme(R.style.Theme_ScanWhirl_Serif)
            Prefs.FONT_MONO -> setTheme(R.style.Theme_ScanWhirl_Mono)
        }
        super.onCreate(savedInstanceState)
        // AppCompat may wrap the base context again for theme/locale, so sync the derived
        // scaledDensity on the Activity's own Resources after that wrapper exists. Views
        // inflated from here on (and every sheet/dialog built from this Activity) then see
        // the same 130 % the layouts read from configuration.fontScale.
        resources.displayMetrics.scaledDensity = resources.displayMetrics.density * appliedFontScale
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
        window.setBackgroundDrawableResource(R.color.rv_bg)
    }

    /**
     * 1.3.1 fontcap: every consumer of this Activity's resources (views, sheets, dialogs)
     * must use the same scaledDensity the capped Configuration promises. Resources copies
     * can retain the phone's 200 % metric even after fontScale is 1.3; syncing on access
     * keeps text measurement and layout in lockstep without touching density.
     */
    override fun getResources(): Resources {
        val resources = super.getResources()
        val expected = resources.displayMetrics.density * appliedFontScale
        if (kotlin.math.abs(resources.displayMetrics.scaledDensity - expected) > 0.01f) {
            resources.displayMetrics.scaledDensity = expected
        }
        return resources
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
