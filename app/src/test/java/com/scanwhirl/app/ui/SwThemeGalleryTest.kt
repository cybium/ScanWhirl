package com.scanwhirl.app.ui

import android.app.Application
import android.graphics.Rect
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.View
import android.view.ViewGroup
import android.widget.RadioButton
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatDelegate
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.ui.kit.SwContrast
import com.scanwhirl.app.ui.kit.SwStyle
import com.scanwhirl.app.ui.kit.SwThemeApplier
import com.scanwhirl.app.ui.kit.SwThemeDef
import com.scanwhirl.app.util.Prefs
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Kind: VISUAL-GATE | Screen: settings/theme-gallery | Round: Muse-P1-GALLERY
 *
 * Muse-P1 B2 gate (SLOT-step1d brief): the theme gallery is a real screen and
 * every promise on it holds.
 *  - allTenCards: one card per SwThemeDef, in slate order, each showing its
 *    English AND its Hindi name (the bilingual picker convention).
 *  - badges: every curated def carries a non-empty T1-derived badge, the
 *    runtime minimum never drops below AA (T1 is the authority), Auto says
 *    "Uses your wallpaper" and has NO AA badge.
 *  - tapAndUndo: tapping a non-current card writes Prefs.themeId and recreates;
 *    the recreated screen's Undo restores the previous def.
 *  - targets: every tappable view is a real control with a listener and a
 *    48dp box (the Settings rows keep theirs too).
 *  - font200: at 320dp and 200% font (capped at 130% by the app) no card label
 *    is ellipsized, clipped or broken inside a word (TextFitRules).
 *  - hindi: the hi qualifier resolves the Hindi slate names and gallery labels.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi")
class SwThemeGalleryTest {

    private lateinit var app: Application
    private var controller: ActivityController<ThemeGalleryActivity>? = null

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        app.getSharedPreferences("scanwhirl_prefs", 0).edit().clear().commit()
        RuntimeEnvironment.setFontScale(1f)
    }

    @After
    fun tearDown() {
        runCatching { controller?.close() }
        controller = null
        RuntimeEnvironment.setFontScale(1f)
        RuntimeEnvironment.setQualifiers("en-rUS-w360dp-h800dp-xhdpi")
    }

    // ---- helpers -----------------------------------------------------------

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun launch(): ThemeGalleryActivity {
        controller = Robolectric.buildActivity(ThemeGalleryActivity::class.java).setup()
        idle()
        return controller!!.get()
    }

    private fun allViews(v: View, out: MutableList<View> = mutableListOf()): MutableList<View> {
        out += v
        if (v is ViewGroup) for (i in 0 until v.childCount) allViews(v.getChildAt(i), out)
        return out
    }

    private fun cards(root: View): List<View> =
        allViews(root).filter { it.id == R.id.themeCardRoot }

    private fun card(activity: ThemeGalleryActivity, def: SwThemeDef): View =
        cards(activity.window.decorView).firstOrNull { it.tag == def.id }
            ?: error("no gallery card for ${def.id}")

    private fun texts(root: View): List<String> =
        allViews(root).filterIsInstance<TextView>().map { it.text.toString() }

    private fun layout(activity: ThemeGalleryActivity, widthDp: Int = 360, heightDp: Int = 800) {
        val density = activity.resources.displayMetrics.density
        val w = (widthDp * density).toInt()
        val h = (heightDp * density).toInt()
        val decor = activity.window.decorView
        repeat(3) {
            decor.measure(
                View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)
            )
            decor.layout(0, 0, w, h)
        }
        idle()
    }

    // ---- (a) every def, in both languages, under its own overlay ----------

    @Test
    fun allTenCardsShowEnglishAndHindiNames() {
        // Deliberately NOT Signature: a card must show its def, never the
        // currently selected theme.
        Prefs.setThemeId(app, SwThemeDef.FOREST.id)
        val activity = launch()
        val found = cards(activity.window.decorView)
        assertEquals(
            "one card per def, in slate order",
            SwThemeDef.entries.map { it.id }, found.map { it.tag }
        )
        for (def in SwThemeDef.entries) {
            val card = card(activity, def)
            val words = texts(card)
            assertTrue(
                "${def.id} shows its English name",
                words.contains(activity.getString(def.nameRes))
            )
            assertTrue(
                "${def.id} shows its Hindi name",
                words.contains(activity.getString(def.hindiNameRes))
            )
            // The wrapper proof: this card resolves ITS def's accent, while the
            // screen around it resolves the current (Forest) one.
            val expected = SwStyle.color(
                ContextThemeWrapper(
                    app, SwThemeApplier.styleFor(def, SwThemeApplier.isNight(activity))
                ),
                R.color.tok_accent
            )
            assertEquals(
                "${def.id} previews its own accent",
                expected, SwStyle.color(card.context, R.color.tok_accent)
            )
        }
        assertEquals(
            "the screen itself is Forest",
            SwStyle.color(
                ContextThemeWrapper(app, SwThemeDef.FOREST.lightStyleRes), R.color.tok_accent
            ),
            SwStyle.color(activity, R.color.tok_accent)
        )
        assertNotEquals(
            "Signature's card is not painted with the current theme",
            SwStyle.color(activity, R.color.tok_accent),
            SwStyle.color(card(activity, SwThemeDef.SIGNATURE).context, R.color.tok_accent)
        )
    }

    // ---- (b) honest badges ------------------------------------------------

    @Test
    fun curatedCardsCarryTheirAaBadgeAndAutoNamesTheWallpaper() {
        val activity = launch()
        for (def in SwThemeDef.entries) {
            val badge = card(activity, def).findViewById<TextView>(R.id.themeCardBadge)
            assertNotNull("${def.id} has a badge view", badge)
            assertTrue("${def.id} badge is never empty", badge!!.text.isNotBlank())
            if (def.isDynamic) {
                assertEquals(
                    "Auto names the wallpaper",
                    activity.getString(R.string.theme_gallery_auto_wallpaper),
                    badge.text.toString()
                )
                assertFalse(
                    "Auto never claims AA (dynamic cannot be statically gated)",
                    badge.text.toString().startsWith("AA")
                )
                assertNull("Auto has no computed badge", SwContrast.badge(activity, def))
            } else {
                val level = SwContrast.badge(activity, def)
                assertNotNull("${def.id} is curated and badged", level)
                assertEquals(
                    "${def.id} shows its measured level",
                    activity.getString(level!!.labelRes), badge.text.toString()
                )
                val lowest = SwContrast.minimumRatio(activity, def)
                assertTrue(
                    "${def.id} minimum pair ratio ${"%.2f".format(lowest)} must clear AA " +
                        "(the T1 gate is the authority; this catches a drifted pair list)",
                    lowest >= SwContrast.AA_BODY
                )
                assertEquals(SwContrast.Badge.AA, level)
            }
        }
        // The audited pair list is the T1 text set (9 ink x surface + 10 accent/status +
        // 5 category + the scrim composite).
        assertEquals(25, SwContrast.TEXT_PAIRS.size)
        assertEquals("the pairs are unique", 25, SwContrast.TEXT_PAIRS.toSet().size)
    }

    // ---- (c) tap applies + recreates ---------------------------------------

    @Test
    fun tappingANonCurrentCardStoresItAndRecreates() {
        Prefs.setThemeId(app, SwThemeDef.SIGNATURE.id)
        val before = launch()
        val target = card(before, SwThemeDef.MIDNIGHT)
        target.performClick()
        assertEquals(SwThemeDef.MIDNIGHT.id, Prefs.themeId(app))
        idle()
        val after = controller!!.get()
        assertNotSame("the screen was recreated", before, after)
        assertEquals(
            "the recreated screen marks Midnight current",
            View.VISIBLE,
            card(after, SwThemeDef.MIDNIGHT).findViewById<View>(R.id.themeCardCurrentPill).visibility
        )
        assertEquals(
            "and leaves Signature unmarked",
            View.INVISIBLE,
            card(after, SwThemeDef.SIGNATURE).findViewById<View>(R.id.themeCardCurrentPill).visibility
        )
        // Tapping the current card is a no-op (no rewrite, no second recreate).
        val stored = Prefs.themeId(app)
        card(after, SwThemeDef.MIDNIGHT).performClick()
        idle()
        assertEquals(stored, Prefs.themeId(app))
        assertEquals(after, controller!!.get())
    }

    // ---- (d2) the Pro-locked Gold Leaf card --------------------------------

    @Test
    fun aLockedProThemeOpensTheOfferInsteadOfApplying() {
        com.scanwhirl.app.util.ProGate.setTestOverride(app, false)
        Prefs.setThemeId(app, SwThemeDef.SIGNATURE.id)
        val activity = launch()
        card(activity, SwThemeDef.AMBER).performClick()
        idle()
        assertEquals(
            "a locked palette is never stored",
            SwThemeDef.SIGNATURE.id, Prefs.themeId(app)
        )
        val started = requireNotNull(shadowOf(activity).nextStartedActivity) {
            "the Pro offer opens"
        }
        assertEquals(
            com.scanwhirl.app.ui.shell.ShellActivity::class.java.name,
            started.component?.className
        )
        assertTrue(
            "the offer is the Pro screen",
            started.getBooleanExtra(
                com.scanwhirl.app.ui.shell.ShellActivity.EXTRA_OPEN_PRO, false
            )
        )
    }

    @Test
    fun aProUserCanApplyTheGoldTheme() {
        // Pro in both configurations: a recorded purchase (release rule) and the
        // test-build preview override.
        com.scanwhirl.app.util.ProGate.setPro(app, true)
        com.scanwhirl.app.util.ProGate.setTestOverride(app, true)
        Prefs.setThemeId(app, SwThemeDef.SIGNATURE.id)
        val before = launch()
        card(before, SwThemeDef.AMBER).performClick()
        idle() // the theme change recreates the activity; drain it while it is still alive
        assertEquals(SwThemeDef.AMBER.id, Prefs.themeId(app))
    }

    // ---- (d) undo restores the previous def ---------------------------------

    @Test
    fun undoRestoresThePreviousTheme() {
        Prefs.setThemeId(app, SwThemeDef.FOREST.id)
        val before = launch()
        card(before, SwThemeDef.ROSE).performClick()
        assertEquals(SwThemeDef.ROSE.id, Prefs.themeId(app))
        idle()
        val after = controller!!.get()
        assertNotSame(before, after)
        val action = after.findViewById<TextView>(
            com.google.android.material.R.id.snackbar_action
        )
        assertNotNull("the recreated screen offers Undo", action)
        assertEquals(after.getString(R.string.undo), action!!.text.toString())
        action.performClick()
        assertEquals("Undo restores the previous def", SwThemeDef.FOREST.id, Prefs.themeId(app))
        idle()
    }

    // ---- (e) every tappable is a real 48dp control -------------------------

    @Test
    fun everyTappableCardOrRowIsA48dpControl() {
        val activity = launch()
        layout(activity)
        val min = (48 * activity.resources.displayMetrics.density).toInt()
        val tappable = allViews(activity.window.decorView)
            .filter { it.isClickable && it.isShown }
        assertEquals(
            "10 cards + 3 brightness segments + the back button",
            14, tappable.size
        )
        for (v in tappable) {
            val name = if (v.id == View.NO_ID) {
                v.javaClass.simpleName
            } else {
                activity.resources.getResourceEntryName(v.id)
            }
            assertTrue("$name has a click listener (no dead button)", shadowOf(v).onClickListener != null)
            assertTrue("$name is at least 48dp tall (${v.height}px < $min)", v.height >= min)
        }

        // The Settings entry keeps its own 48dp row, and the brightness row stays.
        androidx.test.core.app.ActivityScenario
            .launch(SettingsActivity::class.java).use { scenario ->
                scenario.onActivity { settings ->
                    settings.window.decorView.measure(
                        View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(2400, View.MeasureSpec.EXACTLY)
                    )
                    settings.window.decorView.layout(0, 0, 1080, 2400)
                    for (id in listOf(R.id.rowThemeGallery, R.id.rowTheme)) {
                        val row = settings.findViewById<View>(id)
                        assertNotNull("Settings row $id exists", row)
                        assertTrue("Settings row $id is 48dp+", row!!.height >= min)
                        assertTrue("Settings row $id is tappable", row.isClickable)
                    }
                    assertTrue(
                        "the gallery row carries the current def name",
                        settings.findViewById<TextView>(R.id.subThemeGallery).text
                            .toString().isNotBlank()
                    )
                }
            }
    }

    @Test
    @Config(qualifiers = "en-rUS-w412dp-h840dp-xhdpi")
    fun modernFirstViewportShowsTheThreeModesOneSampleAndThreePaletteRows() {
        Prefs.setThemeId(app, SwThemeDef.FOREST.id)
        val a = launch()
        layout(a, widthDp = 412, heightDp = 840)
        val modeBounds = assertModeTargets(a)
        val sample = a.findViewById<View>(R.id.themeGalleryProof)
        val sampleBounds = assertEntireView(sample)
        assertTrue(modeBounds.all { it.bottom <= sampleBounds.top })
        assertEquals(
            a.getString(SwThemeDef.FOREST.nameRes),
            a.findViewById<TextView>(R.id.themeGalleryCurrentName).text.toString()
        )
        assertEquals(1, allViews(a.window.decorView).count { it.id == R.id.themeGallerySamplePaper })
        assertFalse(sample.isClickable)
        assertTrue(allViews(sample).none { it.isClickable })

        val slate = cards(a.window.decorView)
        slate.take(6).forEach { assertTrue(assertEntireView(it).top >= sampleBounds.bottom) }
        val retiredButtons = setOf(
            a.getString(R.string.theme_gallery_sample_action),
            a.getString(R.string.theme_gallery_sample_danger)
        )
        assertTrue(slate.none { card -> texts(card).any { it in retiredButtons } })
    }

    @Test
    @Config(qualifiers = "en-rUS-w320dp-h568dp-xhdpi")
    fun compactWrappedModeStaysInsideTheTrackWithoutLosingItsTouchTarget() {
        RuntimeEnvironment.setFontScale(2f)
        val a = launch()
        layout(a, widthDp = 320, heightDp = 568)
        assertEquals("en", a.resources.configuration.locales[0].language)
        assertEquals(1.3f, a.resources.configuration.fontScale, 0.01f)

        val track = a.findViewById<android.widget.LinearLayout>(R.id.themeBrightnessRow)
        val system = a.findViewById<TextView>(R.id.themeBrightnessSystem)
        assertEquals(a.getString(R.string.theme_system), system.text.toString())
        assertFalse("Center the measured cells, not their text baselines", track.isBaselineAligned)
        assertTrue("Exercise the wrapped System label", system.layout.lineCount >= 2)
        val trackBounds = assertEntireView(track)
        val cells = assertModeTargets(a)
        for (cell in cells) {
            assertTrue("Whole mode respects the track's vertical padding",
                cell.top >= trackBounds.top + track.paddingTop &&
                    cell.bottom <= trackBounds.bottom - track.paddingBottom)
        }
        cells.zipWithNext().forEach { (left, right) ->
            assertTrue("Modes do not cover each other", left.right <= right.left)
        }
        val failures = TextFitRules.problems(track, "compact English Appearance modes")
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    @Config(qualifiers = "hi-rIN-w320dp-h568dp-xhdpi")
    fun compactHindiModeAndSampleStayWholeAndTheLastPaletteIsReachable() {
        RuntimeEnvironment.setFontScale(2f)
        Prefs.setThemeId(app, SwThemeDef.AUTO.id)
        val a = launch()
        layout(a, widthDp = 320, heightDp = 568)
        assertEquals("hi", a.resources.configuration.locales[0].language)
        val proof = a.findViewById<View>(R.id.themeGalleryProof)
        assertModeTargets(a)
        assertEntireView(proof)
        val firstFailures = TextFitRules.problems(proof, "compact Hindi sample")
        assertTrue(firstFailures.joinToString("\n"), firstFailures.isEmpty())
        val autoFailures = TextFitRules.problems(card(a, SwThemeDef.AUTO), "compact Hindi Auto")
        assertTrue(autoFailures.joinToString("\n"), autoFailures.isEmpty())
        val scroll = a.findViewById<ScrollView>(R.id.themeGalleryScroll)
        assertTrue(scroll.canScrollVertically(1))
        scroll.isSmoothScrollingEnabled = false
        assertTrue(scroll.fullScroll(View.FOCUS_DOWN))
        idle()
        assertEntireView(cards(a.window.decorView).last())
    }

    @Test
    @Config(qualifiers = "en-rUS-w412dp-h840dp-xhdpi")
    fun choosingDarkAndThenAPaletteChangesOnlyEachOwnSetting() {
        val oldDelegate = AppCompatDelegate.getDefaultNightMode()
        try {
            Prefs.setThemeId(app, SwThemeDef.FOREST.id)
            val initial = launch()
            assertTrue(initial.findViewById<View>(R.id.themeBrightnessDark).performClick())
            idle()
            val dark = controller!!.get()
            assertEquals(Prefs.THEME_DARK, Prefs.themeMode(app))
            assertEquals(SwThemeDef.FOREST.id, Prefs.themeId(app))
            assertTrue(dark.findViewById<View>(R.id.themeBrightnessDark).isSelected)
            assertTrue(card(dark, SwThemeDef.ROSE).performClick())
            idle()
            val rose = controller!!.get()
            assertEquals(SwThemeDef.ROSE.id, Prefs.themeId(app))
            assertEquals(Prefs.THEME_DARK, Prefs.themeMode(app))
            assertTrue(rose.findViewById<View>(R.id.themeBrightnessDark).isSelected)
            assertEquals(rose.getString(SwThemeDef.ROSE.nameRes),
                rose.findViewById<TextView>(R.id.themeGalleryCurrentName).text.toString())
        } finally {
            controller?.close()
            controller = null
            AppCompatDelegate.setDefaultNightMode(oldDelegate)
        }
    }

    private fun assertModeTargets(a: ThemeGalleryActivity): List<Rect> {
        val min = (48 * a.resources.displayMetrics.density).toInt()
        val ids = listOf(R.id.themeBrightnessSystem, R.id.themeBrightnessLight, R.id.themeBrightnessDark)
        val cells = ids.map { a.findViewById<View>(it) }
        assertEquals(1, cells.count { it.isSelected })
        return cells.map { cell ->
            val visible = assertEntireView(cell)
            assertTrue(cell.isClickable && cell.isFocusable && cell.width >= min && cell.height >= min)
            val node = cell.createAccessibilityNodeInfo()
            assertEquals(RadioButton::class.java.name, node.className)
            assertTrue(node.isCheckable)
            assertEquals(cell.isSelected, node.isChecked)
            visible
        }
    }

    private fun assertEntireView(view: View): Rect = Rect().also {
        assertTrue("visible target ${view.id}", view.getGlobalVisibleRect(it))
        assertEquals("full visible width for ${view.id}", view.width, it.width())
        assertEquals("full visible height for ${view.id}", view.height, it.height())
    }

    @Test
    @Config(qualifiers = "en-rUS-w412dp-h840dp-xhdpi")
    fun modernSettingsOpensTheExistingPaletteGalleryFromNearTheAppearanceHeading() {
        androidx.test.core.app.ActivityScenario.launch(SettingsActivity::class.java).use { scenario ->
            scenario.onActivity { settings ->
                val heading = settings.findViewById<View>(R.id.settingsAppearanceHeading)
                val palette = settings.findViewById<View>(R.id.settingsPaletteCard)
                val column = heading.parent as ViewGroup
                assertEquals(column.indexOfChild(heading) + 1, column.indexOfChild(palette))
                val row = settings.findViewById<View>(R.id.rowThemeGallery)
                assertTrue(row.isFocusable && row.isClickable)
                assertTrue(row.contentDescription.toString().startsWith(
                    settings.getString(R.string.muse_clarity_palette_entry) + ", "
                ))
                assertTrue(row.performClick())
                assertEquals(ThemeGalleryActivity::class.java.name,
                    shadowOf(settings).nextStartedActivity?.component?.className)
            }
        }
    }

    // ---- (f) 200% font: no clipped card label ------------------------------

    @Test
    fun cardLabelsStayWholeAtTwoHundredPercentFontOn320dp() {
        RuntimeEnvironment.setFontScale(2f)
        val activity = launch()
        layout(activity, widthDp = 320)
        // The app caps at 130% in BaseActivity; the labels still must fit.
        assertTrue(
            "font scale is capped for the screen",
            activity.resources.configuration.fontScale <= 1.3f
        )
        for (def in SwThemeDef.entries) {
            val problems = TextFitRules.problems(card(activity, def), "card ${def.id}")
            assertTrue(problems.joinToString("\n"), problems.isEmpty())
        }
    }

    // ---- (g) the Hindi qualifier -------------------------------------------

    @Test
    @Config(qualifiers = "hi-rIN-w360dp-h800dp-xhdpi")
    fun hindiNamesAndLabelsResolveInTheHiQualifier() {
        assertEquals("सिग्नेचर टील", app.getString(R.string.theme_def_signature))
        assertEquals("मौजूदा", app.getString(R.string.theme_gallery_current))
        assertEquals("चमक", app.getString(R.string.theme_gallery_brightness))
        assertEquals("चमक", app.getString(R.string.settings_brightness))
        assertEquals("AA", app.getString(R.string.theme_gallery_badge_aa))
        for (key in listOf(
            R.string.theme_gallery_title,
            R.string.theme_gallery_subtitle,
            R.string.theme_gallery_auto_wallpaper,
            R.string.theme_gallery_sample_name,
            R.string.theme_gallery_sample_action,
            R.string.theme_gallery_sample_danger,
            R.string.theme_gallery_applied,
            R.string.theme_gallery_badge_aa_large,
            R.string.theme_gallery_badge_low
        )) {
            val hindi = app.getString(key)
            assertNotEquals(
                "Hindi missing for ${app.resources.getResourceEntryName(key)}",
                english(key), hindi
            )
        }

        val activity = launch()
        val names = texts(card(activity, SwThemeDef.SIGNATURE))
        assertTrue("the Hindi slate name is visible", names.contains("सिग्नेचर टील"))
        assertEquals(
            "no duplicate bilingual line in a Hindi UI",
            View.GONE,
            card(activity, SwThemeDef.SIGNATURE)
                .findViewById<View>(R.id.themeCardNameHi).visibility
        )
        assertEquals(
            "the brightness segments speak Hindi",
            "फ़ोन जैसा",
            activity.findViewById<TextView>(R.id.themeBrightnessSystem).text.toString()
        )
    }

    /** The English value of [key], read through an English configuration context. */
    private fun english(key: Int): String {
        val config = android.content.res.Configuration(app.resources.configuration)
        config.setLocale(java.util.Locale.ENGLISH)
        return app.createConfigurationContext(config).getString(key)
    }
}
