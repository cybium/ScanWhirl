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
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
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
 *     texts = listOf(R.id.vaultTitle),
 * ) { v -> Robolectric.buildActivity(VaultActivity::class.java).setup() }
 * ```
 *
 * It lays the REAL activity window out at the variant's exact width (320/360 dp), renders it
 * to a PNG, runs [UiInvariants], and writes `build/renders/<screen>/<variant>.png` plus a
 * `manifest.txt`; the same files are copied to `gate-result/renders/<screen>/` so the gate
 * artifact publishes them. Robolectric only: no emulator, no atlas wait, no device.
 *
 * Variants are 320 and 360 dp wide, font 1.0 and 2.0, light and dark, plus Hindi at 360/1.0.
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
                append(if (fontScale >= 1.5f) "font200" else "font100")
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
            for (font in listOf(1f, 2f)) {
                for (dark in listOf(false, true)) add(Variant(width, height, font, dark))
            }
        }
        add(Variant(360, 800, 1f, false, "hi-rIN"))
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
     * [primary] / [primaryTag] name the one action that must be reachable and clear;
     * [texts] are title/label ids that must be whole. [scrollToEnd] captures the state after
     * scrolling the primary's scroll parent to its end (for "reachable, not covered" proof).
     */
    fun render(
        screen: String,
        variants: List<Variant> = STANDARD,
        primary: List<Int> = emptyList(),
        primaryTag: String? = null,
        texts: List<Int> = emptyList(),
        noSlivers: List<Int> = emptyList(),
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
                clearColorStateListCache(RuntimeEnvironment.getApplication())
                val controller = launch(variant)
                clearColorStateListCache(controller.get())
                try {
                    val activity = controller.get()
                    prepare(activity)
                    idle(Duration.ZERO)
                    val outcome = capture(activity, screen, variant, roots, primary, primaryTag, texts,
                        noSlivers, maxFilledPrimaries, scrollToEnd, contrast, manifests)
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
        texts: List<Int>,
        noSlivers: List<Int>,
        maxFilledPrimaries: Int,
        scrollToEnd: Boolean,
        contrast: Boolean,
        manifests: MutableList<String>
    ): Outcome {
        idle(Duration.ZERO)
        val root = activity.window.decorView
        val dm = activity.resources.displayMetrics
        val density = dm.density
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
        // finish so the PNG and the contrast check see the settled state.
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
                ?: throw AssertionError(
                    "$screen ${variant.name}: no view tagged '$primaryTag'"
                )
            primaryViews += tagged
        }
        val textViews = texts.map { id ->
            activity.findViewById<View>(id) ?: throw AssertionError(
                "$screen ${variant.name}: text view $id is not in the tree"
            )
        }
        val sliverViews = noSlivers.map { id ->
            activity.findViewById<View>(id) ?: throw AssertionError(
                "$screen ${variant.name}: action $id is not in the tree"
            )
        }
        val disc = activity.findViewById<View>(com.scanwhirl.app.R.id.swNavScan)
        val navPill = activity.findViewById<View>(com.scanwhirl.app.R.id.swShellNav)
        val chrome = listOfNotNull(disc, navPill)
        val chromeHost = disc?.parent as? View

        if (scrollToEnd) {
            primaryViews.firstOrNull()?.let { revealToEnd(root, it) }
            layout(root, widthPx, heightPx)
        }

        idle(Duration.ZERO)
        // Draw the first paint (or the requested scrolled state) BEFORE the invariants run,
        // so a failure still ships the PNG that shows it.
        val bitmap = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(UiInvariants.backgroundWindowColor(activity))
        root.draw(canvas)
        for (outputRoot in roots) {
            val dir = File(outputRoot, screen).apply { mkdirs() }
            val png = File(dir, variant.name + ".png")
            assertNotNull("$screen ${variant.name}: PNG not written",
                FileOutputStream(png).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) })
            if (png.length() < 1_000L) {
                throw AssertionError("$screen ${variant.name}: empty render ${png.name}")
            }
        }
        bitmap.recycle()

        val report = UiInvariants.check(
            activity = activity,
            root = root,
            variant = "${screen}/${variant.name}",
            primary = primaryViews,
            texts = textViews,
            noSlivers = sliverViews,
            chrome = chrome,
            chromeHost = chromeHost,
            // The dock's themed ink is checked in its own fresh-environment test
            // (ScanDiscContrastTest): inside one multi-variant loop Robolectric serves the
            // previous variant's themed ColorStateList, which would be a false red.
            contrastExempt = disc,
            bottomInsetPx = dp(density, NAV_BAR_DP),
            filledColors = listOf(SwStyle.color(activity, com.scanwhirl.app.R.color.cyan_primary)),
            maxFilledPrimaries = maxFilledPrimaries,
            contrast = contrast,
            fontScale = variant.fontScale
        )

        val file = File(File(roots.first(), screen), variant.name + ".png")
        manifests += buildString {
            append(variant.name)
            append('\t').append(widthPx).append('x').append(heightPx).append("px")
            append('\t').append("font=").append(variant.fontScale)
            append('\t').append(if (variant.dark) "dark" else "light")
            append('\t').append(variant.locale)
            if (scrollToEnd) append("\tscrolled-to-end")
            append('\t').append(file.name)
            append('\t').append(report.notes.joinToString("; "))
        }
        return Outcome(variant, file, widthPx, heightPx, density, report)
    }

    private fun layout(root: View, w: Int, h: Int) {
        repeat(3) {
            root.measure(
                View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)
            )
            root.layout(0, 0, w, h)
            idle(Duration.ZERO)
        }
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

    private fun revealToEnd(root: View, view: View) {
        var ancestor: View? = view.parent as? View
        while (ancestor != null) {
            if (ancestor is ScrollView) {
                if (ancestor.childCount > 0) {
                    val child = ancestor.getChildAt(0)
                    ancestor.scrollTo(0, (child.height - ancestor.height).coerceAtLeast(0))
                }
                idle(Duration.ZERO)
                return
            }
            ancestor = ancestor.parent as? View
        }
    }

    private fun idle(duration: Duration) {
        val looper = shadowOf(Looper.getMainLooper())
        if (duration.isZero) looper.idle() else looper.idleFor(duration)
    }

    private fun dp(density: Float, value: Float): Int = (value * density).toInt()

    /**
     * Robolectric keeps one Application for a whole test method, so changing the qualifiers
     * between variants leaves the old themed ColorStateLists in `Resources`' cache: the Scan
     * disc kept light ink on a dark (bright cyan) face. Production never changes configuration
     * under a live process, so this is a harness artefact; clearing the cache before a variant
     * makes every colour resolve against that variant's real configuration.
     */
    private fun clearColorStateListCache(context: android.content.Context) {
        val resources = context.resources
        val targets = mutableListOf<Any>(resources)
        runCatching {
            val impl = android.content.res.Resources::class.java
                .getDeclaredField("mResourcesImpl").apply { isAccessible = true }
                .get(resources)
            if (impl != null) targets += impl
        }
        for (target in targets) {
            val caches = target.javaClass.declaredFields.filter {
                it.name.contains("color", ignoreCase = true) &&
                    it.name.endsWith("Cache", ignoreCase = true)
            }
            for (field in caches) {
                field.isAccessible = true
                val cache = field.get(target) ?: continue
                // The concrete caches are hidden types (LongSparseLongArray etc.); all of
                // them expose clear().
                runCatching { cache.javaClass.getMethod("clear").invoke(cache) }
            }
        }
    }

    /**
     * `build/renders` in the Gradle module (the lead's path) and `gate-result/renders` at the
     * repo root (what `actions/upload-artifact` publishes). Test workers sometimes start at
     * the repo root, so both candidates are resolved by walking up.
     */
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

    /** True when [child] sits under [parent] (used by lanes that assert their own structure). */
    fun isUnder(child: View, parent: ViewGroup): Boolean {
        var p: View? = child
        while (p != null) {
            if (p === parent) return true
            p = p.parent as? View
        }
        return false
    }
}
