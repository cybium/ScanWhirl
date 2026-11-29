package com.scanwhirl.app.ui.render

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.scanwhirl.app.ui.kit.SwStyle
import com.scanwhirl.app.util.FontScaleCap
import com.scanwhirl.app.util.TextSizePrefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import java.io.File
import java.io.FileOutputStream
import java.time.Duration

/**
 * One screen, every look. A lane adds a screen in about ten lines:
 *
 * ```
 * RenderMatrix.render(
 *     screen = "vault-empty",
 *     primary = listOf(R.id.vaultSetup),
 *     actions = listOf(R.id.vaultSetup),
 * ) { v -> Robolectric.buildActivity(VaultActivity::class.java).setup() }
 * ```
 *
 * It lays the REAL activity window out at the variant's exact width, renders it to a PNG, and
 * runs the fail-closed [UiInvariants] on the rendered pixels. Text is auto-discovered, the
 * sliver check always runs and the primary is required, so a screen cannot pass by declaring
 * nothing.
 *
 * Variants are 320 and 360 dp wide, font 1.0 and 2.0, light and dark, plus Hindi at 320 and
 * 360 dp in both sizes.
 */
object RenderMatrix {

    const val STATUS_BAR_DP = 24f
    const val NAV_BAR_DP = 24f

    data class Variant(
        val widthDp: Int,
        val heightDp: Int,
        val fontScale: Float,
        val dark: Boolean,
        val locale: String = "en-rUS"
    ) {
        val name: String
            get() = buildString {
                append(widthDp).append("dp-")
                append(
                    when {
                        fontScale >= 1.9f -> "font200"
                        fontScale >= 1.25f -> "font130"
                        else -> "font100"
                    }
                )
                append(if (dark) "-dark" else "-light")
                if (locale.startsWith("hi")) append("-hi")
            }

        val qualifiers: String
            get() = "$locale-w${widthDp}dp-h${heightDp}dp-" +
                (if (dark) "night" else "notnight") + "-xhdpi"
    }

    val STANDARD: List<Variant> = buildList {
        for (width in listOf(320, 360)) {
            val height = if (width == 320) 640 else 800
            // EN at 1.0 / 1.3 / 2.0 light and 1.0 / 2.0 dark.
            for (font in listOf(1f, 1.3f, 2f)) add(Variant(width, height, font, false))
            for (font in listOf(1f, 2f)) add(Variant(width, height, font, true))
        }
        for (width in listOf(320, 360)) {
            val height = if (width == 320) 640 else 800
            // Hindi at 1.0 / 1.3 / 2.0: the U5 nav proof.
            for (font in listOf(1f, 1.3f, 2f)) add(Variant(width, height, font, false, "hi-rIN"))
        }
    }

    data class Outcome(
        val variant: Variant,
        val file: File,
        val widthPx: Int,
        val heightPx: Int,
        val density: Float,
        val report: UiInvariants.Report
    )

    /**
     * Renders [screen] across [variants]. [launch] must create and set up the activity for a
     * variant; [prepare] seeds/opens the state for that variant before measuring.
     *
     * [primary] is required (a non-empty list, or the screen fails). [texts] defaults to every
     * visible TextView. [actions] are the controls whose first paint must not be a sliver; the
     * primary is always included. [scrollToEnd] captures a second look after every ScrollView on
     * the screen is scrolled to its end.
     */
    fun render(
        screen: String,
        variants: List<Variant> = STANDARD,
        primary: List<Int> = emptyList(),
        primaryTag: String? = null,
        texts: List<Int>? = null,
        actions: List<Int> = emptyList(),
        occluders: List<Int> = emptyList(),
        minFilledPrimaries: Int = 0,
        maxFilledPrimaries: Int = 1,
        scrollToEnd: Boolean = false,
        contrast: Boolean = true,
        launch: (Variant) -> ActivityController<out Activity>,
        prepare: (Activity) -> Unit = {}
    ): List<Outcome> {
        val roots = outputRoots()
        val manifests = mutableListOf<String>()
        val outcomes = mutableListOf<Outcome>()
        try {
            for (variant in variants) {
                RuntimeEnvironment.setQualifiers(variant.qualifiers)
                RuntimeEnvironment.setFontScale(variant.fontScale)
                resetSharedState(RuntimeEnvironment.getApplication())
                val controller = launch(variant)
                try {
                    val activity = controller.get()
                    prepare(activity)
                    idle(Duration.ZERO)
                    val outcome = capture(
                        activity, screen, variant, roots, primary, primaryTag, texts, actions,
                        occluders, minFilledPrimaries, maxFilledPrimaries, scrollToEnd, contrast,
                        manifests
                    )
                    outcomes += outcome
                } finally {
                    controller.destroy()
                }
            }
        } finally {
            RuntimeEnvironment.setFontScale(1f)
            RuntimeEnvironment.setQualifiers("en-rUS-w360dp-h800dp-notnight-xhdpi")
        }
        for (root in roots) {
            val dir = File(root, screen).apply { mkdirs() }
            File(dir, "manifest.txt").writeText(manifests.joinToString("\n") + "\n")
        }
        return outcomes
    }

    private fun capture(
        activity: Activity,
        screen: String,
        variant: Variant,
        roots: List<File>,
        primary: List<Int>,
        primaryTag: String?,
        texts: List<Int>?,
        actions: List<Int>,
        occluders: List<Int>,
        minFilledPrimaries: Int,
        maxFilledPrimaries: Int,
        scrollToEnd: Boolean,
        contrast: Boolean,
        manifests: MutableList<String>
    ): Outcome {
        idle(Duration.ZERO)
        val root = activity.window.decorView
        val dm = activity.resources.displayMetrics
        val density = dm.density
        // 1.3.1 fontcap fallback: the harness still asks Robolectric for the variant's real
        // system scale (2.0 included); the app must clamp it to the effective value below.
        // The 2.0 variants stay in STANDARD on purpose: they prove the cap on every screen.
        assertEquals(
            "$screen ${variant.name}: the harness did not request font ${variant.fontScale}",
            variant.fontScale,
            RuntimeEnvironment.getApplication().resources.configuration.fontScale,
            0.001f
        )
        assertEquals(
            "$screen ${variant.name}: effective font scale must be " +
                "min(${variant.fontScale}, ${FontScaleCap.MAX_FONT_SCALE})",
            FontScaleCap.apply(variant.fontScale),
            activity.resources.configuration.fontScale,
            0.001f
        )
        assertEquals(
            "$screen ${variant.name}: the configuration is not ${variant.widthDp}dp wide",
            variant.widthDp, activity.resources.configuration.screenWidthDp
        )
        val widthPx = dm.widthPixels
        val heightPx = dm.heightPixels
        assertEquals(
            "$screen ${variant.name}: ${variant.widthDp}dp at ${density}x is " +
                "${(variant.widthDp * density).toInt()}px, not ${widthPx}px",
            (variant.widthDp * density).toInt(), widthPx
        )

        layout(root, widthPx, heightPx)
        // Entry animations (the shell, the Pro hero) start on the first pre-draw; let them
        // finish so the PNG and the pixel checks see the settled state.
        idle(Duration.ofSeconds(2))
        dispatchInsets(root, density)
        layout(root, widthPx, heightPx)
        assertEquals(
            "$screen ${variant.name}: the rendered root is not ${variant.widthDp}dp wide",
            variant.widthDp.toFloat(), root.width / density, 0.01f
        )

        val primaryViews = primary.mapNotNull { id ->
            activity.findViewById<View>(id) ?: throw AssertionError(
                "$screen ${variant.name}: primary view $id is not in the tree"
            )
        }.toMutableList()
        if (primaryTag != null) {
            val tagged = root.findViewWithTag<View>(primaryTag)
                ?: throw AssertionError("$screen ${variant.name}: no view tagged '$primaryTag'")
            primaryViews += tagged
        }
        val textViews = texts?.map { id ->
            activity.findViewById<View>(id) ?: throw AssertionError(
                "$screen ${variant.name}: text view $id is not in the tree"
            )
        }
        val actionViews = actions.map { id ->
            activity.findViewById<View>(id) ?: throw AssertionError(
                "$screen ${variant.name}: action $id is not in the tree"
            )
        }
        val occluderViews = occluders.mapNotNull { id -> activity.findViewById<View>(id) }
        val disc = activity.findViewById<View>(com.scanwhirl.app.R.id.swNavScan)
        val navPill = activity.findViewById<View>(com.scanwhirl.app.R.id.swShellNav)
        val chrome = listOfNotNull(disc, navPill)
        val chromeHost = disc?.parent as? View

        if (scrollToEnd) {
            // Scroll AFTER the final layout: ScrollView.onLayout re-clamps the offset, so a
            // scroll followed by a layout silently snapped back to the top (the round-5
            // "scrolled" render was a first-paint frame with a sliver at the fold).
            layout(root, widthPx, heightPx)
            scrollEveryContainer(root)
        }

        idle(Duration.ZERO)
        val bitmap = render(root, widthPx, heightPx, activity)
        for (outputRoot in roots) {
            val dir = File(outputRoot, screen).apply { mkdirs() }
            val png = File(dir, variant.name + ".png")
            assertNotNull(
                "$screen ${variant.name}: PNG not written",
                FileOutputStream(png).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            )
            if (png.length() < 1_000L) {
                throw AssertionError("$screen ${variant.name}: empty render ${png.name}")
            }
        }

        val report = UiInvariants.check(
            activity = activity,
            root = root,
            bitmap = bitmap,
            variant = "${screen}/${variant.name}",
            options = UiInvariants.Options(
                primary = primaryViews,
                texts = textViews,
                actions = actionViews,
                occluders = chrome + occluderViews,
                chrome = chrome,
                chromeHost = chromeHost,
                bottomInsetPx = dp(density, NAV_BAR_DP),
                minFilledPrimaries = minFilledPrimaries,
                maxFilledPrimaries = maxFilledPrimaries,
                checkContrast = contrast
            )
        )
        bitmap.recycle()

        val file = File(File(roots.first(), screen), variant.name + ".png")
        manifests += buildString {
            append(variant.name)
            append('\t').append(widthPx).append('x').append(heightPx).append("px")
            append('\t').append("font=").append(variant.fontScale)
            append('\t').append("effectiveFont=").append(FontScaleCap.apply(variant.fontScale))
            append('\t').append(if (variant.dark) "dark" else "light")
            append('\t').append(variant.locale)
            if (scrollToEnd) append("\tscrolled-to-end")
            append('\t').append(file.name)
            append('\t').append(report.notes.joinToString("; "))
        }
        return Outcome(variant, file, widthPx, heightPx, density, report)
    }

    private fun render(root: View, w: Int, h: Int, activity: Activity): Bitmap {
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(UiInvariants.backgroundWindowColor(activity))
        root.draw(canvas)
        return bitmap
    }

    private fun layout(root: View, w: Int, h: Int) {
        repeat(3) {
            // Dirty the whole tree: a TextView that wrapped at an earlier width must rebuild
            // its Layout for the final one, or a clipped line would be a stale-measure ghost.
            dirtyTree(root)
            root.measure(
                View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)
            )
            root.layout(0, 0, w, h)
            idle(Duration.ZERO)
        }
    }

    private fun dirtyTree(view: View) {
        view.forceLayout()
        if (view is ViewGroup) for (i in 0 until view.childCount) dirtyTree(view.getChildAt(i))
    }

    /** Real system-bar insets, so `applySystemBarsPadding` reserves the nav bar. */
    private fun dispatchInsets(root: View, density: Float) {
        ViewCompat.dispatchApplyWindowInsets(
            root,
            WindowInsetsCompat.Builder()
                .setInsets(
                    WindowInsetsCompat.Type.systemBars(),
                    Insets.of(0, dp(density, STATUS_BAR_DP), 0, dp(density, NAV_BAR_DP))
                )
                .build()
        )
        idle(Duration.ZERO)
    }

    /** scrollToEnd: every real scroll container of the screen, not the primary's ancestors. */
    private fun scrollEveryContainer(root: View) {
        val containers = mutableListOf<ScrollView>()
        fun collect(view: View) {
            if (view is ScrollView) containers += view
            if (view is ViewGroup) for (i in 0 until view.childCount) collect(view.getChildAt(i))
        }
        collect(root)
        for (scroll in containers) {
            if (scroll.childCount == 0) continue
            val child = scroll.getChildAt(0)
            scroll.scrollTo(0, (child.height - scroll.height).coerceAtLeast(0))
        }
        idle(Duration.ZERO)
    }

    private fun idle(duration: Duration) {
        val looper = shadowOf(Looper.getMainLooper())
        if (duration.isZero) looper.idle() else looper.idleFor(duration)
    }

    private fun dp(density: Float, value: Float): Int = (value * density).toInt()

    /**
     * Robolectric keeps one Application for a whole test method, so a variant inherits whatever
     * the previous test (or variant) left behind: a night-mode delegate, themed colour caches and
     * cached/mutated drawables all leak. Production never changes configuration under a live
     * process, so this is a harness artefact — but it made the same commit render differently.
     * Reset all of it before every variant; the determinism test pins the result.
     */
    private fun resetSharedState(context: android.content.Context) {
        runCatching {
            androidx.appcompat.app.AppCompatDelegate.setDefaultNightMode(
                androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            )
        }
        // The matrix pins the system-scale cap, not a carry-over in-app text-size choice.
        TextSizePrefs.setMode(context, TextSizePrefs.MODE_DEFAULT)
        clearResourceCaches(context)
    }

    private fun clearResourceCaches(context: android.content.Context) {
        val resources = context.resources
        val targets = mutableListOf<Any>(resources)
        runCatching {
            val impl = android.content.res.Resources::class.java
                .getDeclaredField("mResourcesImpl").apply { isAccessible = true }
                .get(resources)
            if (impl != null) targets += impl
        }
        for (target in targets) {
            val caches = target.javaClass.declaredFields.filter { field ->
                val name = field.name.lowercase()
                (name.contains("color") || name.contains("drawable")) && name.endsWith("cache")
            }
            for (field in caches) {
                field.isAccessible = true
                val cache = field.get(target) ?: continue
                runCatching { cache.javaClass.getMethod("clear").invoke(cache) }
                    .recoverCatching { cache.javaClass.getMethod("evictAll").invoke(cache) }
            }
        }
    }

    private fun outputRoots(): List<File> {
        val here = File(System.getProperty("user.dir") ?: ".")
        var repo = here
        for (i in 0 until 6) {
            if (File(repo, "settings.gradle.kts").exists() || File(repo, ".git").exists()) break
            repo = repo.parentFile ?: break
        }
        return listOf(
            File(here, "build/renders"),
            File(repo, "gate-result/renders")
        ).distinctBy { it.absolutePath }
    }
}
