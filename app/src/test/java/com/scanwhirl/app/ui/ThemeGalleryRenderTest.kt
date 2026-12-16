package com.scanwhirl.app.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.ui.kit.SwStyle
import com.scanwhirl.app.ui.kit.SwThemeApplier
import com.scanwhirl.app.ui.kit.SwThemeDef
import com.scanwhirl.app.util.Prefs
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream

/**
 * Kind: VISUAL-GATE | Screen: settings/theme-gallery | Round: Muse-P1-GALLERY-RENDER
 *
 * Muse-P1 gallery pixel evidence: the theme gallery shot as the CURRENT theme in
 * dark and light, then once per theme through the stored-pref path, plus the
 * 320dp and 200% font legs. Each capture is a real 360dp (or 320dp) phone frame
 * drawn from the activity's decor view; PNGs and a manifest land in
 * `gate-result/renders/theme-gallery/` (and the local `build/renders` mirror), and
 * every one asserts non-empty bytes and that no card label is ellipsized.
 *
 * Why Prefs + a real launch, not a ContextThemeWrapper, is the honest way to
 * shoot a non-current theme: [com.scanwhirl.app.ui.kit.SwThemeApplier.apply] runs
 * in BaseActivity.onCreate before `setContentView` and reads `Prefs.themeId`.
 * A wrapper around a hand-inflated layout would bypass exactly that wiring - it
 * could pass while the applier picks the wrong light/night member, forgets the
 * def, or leaves the gallery's own header/brightness row on the old theme. The
 * preview cards already inflate under their own per-def overlays inside the
 * gallery; the page chrome around them is what only a real launch proves. So
 * each leg writes the pref, launches [ThemeGalleryActivity] and shoots what the
 * app actually shows.
 *
 * The 200% font leg is the app's honest maximum: BaseActivity caps the effective
 * scale at 130% ([com.scanwhirl.app.util.FontScaleCap]), and the card labels must
 * wrap inside that cap - never ellipsize or clip (TextFitRules + an explicit
 * per-line ellipsis check).
 *
 * Gallery production code is deliberately untouched here: a render defect this
 * class finds is evidence for the lead to moderate, not a licence to retheme.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi")
class ThemeGalleryRenderTest {

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val problems = mutableListOf<String>()
    private var captures = 0

    /** One rendered gallery state: file name, device qualifiers, font and stored theme. */
    private data class Leg(
        val name: String,
        val qualifiers: String,
        val font: Float,
        val themeId: String,
        val night: Boolean
    )

    @Before
    fun setUp() {
        app.getSharedPreferences("scanwhirl_prefs", 0).edit().clear().commit()
        RuntimeEnvironment.setFontScale(1f)
        problems.clear()
        captures = 0
    }

    @After
    fun tearDown() {
        RuntimeEnvironment.setFontScale(1f)
        RuntimeEnvironment.setQualifiers("en-rUS-w360dp-h800dp-notnight-xhdpi")
    }

    // ---- the capture set ---------------------------------------------------

    @Test
    fun `Signature gallery renders dark and light at 360dp`() {
        for (night in listOf(true, false)) {
            render(
                Leg(
                    name = "360dp-font100-${if (night) "dark" else "light"}",
                    qualifiers = qualifiers(360, night),
                    font = 1f,
                    themeId = SwThemeDef.SIGNATURE.id,
                    night = night
                )
            )
        }
        assertNoProblems()
        assertTrue("both Signature frames were written", captures == 2)
    }

    @Test
    fun `every theme renders through the stored pref at 360dp`() {
        // The 8 other curated defs, light member (their night member is the
        // AMOLED leg below; every card still shows its own night palette there).
        val others = SwThemeDef.entries.filter { !it.isDynamic && it != SwThemeDef.SIGNATURE }
        assertTrue("the slate has 8 curated defs besides Signature", others.size == 8)
        for (def in others) {
            render(
                Leg(
                    name = "def-${def.id}",
                    qualifiers = qualifiers(360, night = false),
                    font = 1f,
                    themeId = def.id,
                    night = false
                )
            )
        }
        // AMOLED night: the explicitly requested dark member of a curated def.
        render(
            Leg(
                name = "def-amoled-night",
                qualifiers = qualifiers(360, night = true),
                font = 1f,
                themeId = SwThemeDef.AMOLED.id,
                night = true
            )
        )
        // Auto light: dynamic colour starts from Signature and cannot be
        // statically gated, so the PNG is the honest evidence of what it shows.
        render(
            Leg(
                name = "def-auto",
                qualifiers = qualifiers(360, night = false),
                font = 1f,
                themeId = SwThemeDef.AUTO.id,
                night = false
            )
        )
        assertNoProblems()
        assertTrue("10 theme frames were written", captures == 10)
    }

    @Test
    fun `Signature gallery wraps at 320dp and 200 percent font`() {
        render(
            Leg(
                name = "320dp-font100-dark",
                qualifiers = qualifiers(320, night = true),
                font = 1f,
                themeId = SwThemeDef.SIGNATURE.id,
                night = true
            )
        )
        render(
            Leg(
                name = "360dp-font200-dark",
                qualifiers = qualifiers(360, night = true),
                font = 2f,
                themeId = SwThemeDef.SIGNATURE.id,
                night = true
            )
        )
        assertNoProblems()
        assertTrue("both variant frames were written", captures == 2)
    }

    // ---- render one leg ----------------------------------------------------

    private fun qualifiers(widthDp: Int, night: Boolean): String =
        "en-rUS-w${widthDp}dp-h800dp-${if (night) "night" else "notnight"}-xhdpi"

    private fun render(leg: Leg) {
        RuntimeEnvironment.setQualifiers(leg.qualifiers)
        RuntimeEnvironment.setFontScale(leg.font)
        // The production path: BaseActivity reads these in onCreate.
        Prefs.setThemeId(app, leg.themeId)
        Prefs.setThemeMode(app, if (leg.night) Prefs.THEME_DARK else Prefs.THEME_LIGHT)
        Robolectric.buildActivity(ThemeGalleryActivity::class.java).setup().use { controller ->
            shadowOf(Looper.getMainLooper()).idle()
            val activity = controller.get()
            layout(activity)
            val expected = SwThemeDef.byId(leg.themeId)
            expect(
                SwThemeDef.current(activity) == expected, leg,
                "the screen resolves the stored def (${SwThemeDef.current(activity).id})"
            )
            // The chrome, not just the pref: the activity's accent is the stored
            // def's, resolved through the same overlay a wrapper would name.
            val expectedAccent = SwStyle.color(
                ContextThemeWrapper(activity, SwThemeApplier.styleFor(expected, leg.night)),
                R.color.tok_accent
            )
            expect(
                SwStyle.color(activity, R.color.tok_accent) == expectedAccent, leg,
                "the page chrome resolves ${expected.id}'s accent"
            )
            assertCardLabels(activity, leg)
            capture(activity, leg)
        }
    }

    private fun layout(a: ThemeGalleryActivity) {
        val dm = a.resources.displayMetrics
        val decor = a.window.decorView
        repeat(3) {
            decor.measure(
                View.MeasureSpec.makeMeasureSpec(dm.widthPixels, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(dm.heightPixels, View.MeasureSpec.EXACTLY)
            )
            decor.layout(0, 0, dm.widthPixels, dm.heightPixels)
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    /**
     * Every card label must be whole: TextFitRules (the shared reading rules) on
     * each card, plus an explicit walk of all its TextViews asserting zero
     * ellipsized lines and that a multi-line label is never held at maxLines 1.
     */
    private fun assertCardLabels(a: ThemeGalleryActivity, leg: Leg) {
        val cards = allViews(a.window.decorView).filter { it.id == R.id.themeCardRoot }
        expect(cards.size == SwThemeDef.entries.size, leg,
            "one card per def (${cards.size}/${SwThemeDef.entries.size})")
        for (card in cards) {
            val def = card.tag?.toString().orEmpty()
            for (problem in TextFitRules.problems(card, "card $def")) {
                problems += "${leg.name}: $problem"
            }
            for (text in allViews(card).filterIsInstance<TextView>()) {
                if (!text.isShown || text.text.isNullOrEmpty()) continue
                val layout = text.layout ?: continue
                for (line in 0 until layout.lineCount) {
                    expect(layout.getEllipsisCount(line) == 0, leg,
                        "card $def ${name(text)} line $line is ellipsized")
                }
                if (layout.lineCount > 1) {
                    expect(text.maxLines != 1, leg,
                        "card $def ${name(text)} wraps to ${layout.lineCount} lines " +
                            "but maxLines is 1")
                }
            }
        }
    }

    // ---- evidence files ----------------------------------------------------

    private fun capture(a: ThemeGalleryActivity, leg: Leg) {
        val root = a.window.decorView
        assertTrue("${leg.name} is laid out", root.width > 0 && root.height > 0)
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(ContextCompat.getColor(a, R.color.tok_bg))
        root.draw(canvas)
        for (rootDir in outRoots()) {
            val dir = File(rootDir, "theme-gallery").apply { mkdirs() }
            val file = File(dir, leg.name + ".png")
            FileOutputStream(file).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            assertTrue("${file.path} is empty", file.length() > 1_000L)
            File(dir, "manifest.txt").appendText(
                "${leg.name}\t${root.width}x${root.height}px\ttheme=${leg.themeId}" +
                    "\t${if (leg.night) "night" else "light"}\tfont=${leg.font}" +
                    "\teffectiveFont=${a.resources.configuration.fontScale}\n"
            )
        }
        // Not one flat fill: a real screen has many colours (the J1 blank proof).
        val colours = HashSet<Int>()
        for (y in 0 until bitmap.height step 16) for (x in 0 until bitmap.width step 16) {
            colours += bitmap.getPixel(x, y)
        }
        bitmap.recycle()
        assertTrue("${leg.name} rendered blank", colours.size > 4)
        captures++
    }

    /** The same two output roots the render fleet uses, so the gate artifact carries the PNGs. */
    private fun outRoots(): List<File> {
        val here = File(System.getProperty("user.dir") ?: ".")
        var repo = here
        for (i in 0 until 6) {
            if (File(repo, "settings.gradle.kts").exists() || File(repo, ".git").exists()) break
            repo = repo.parentFile ?: break
        }
        return listOf(File(here, "build/renders"), File(repo, "gate-result/renders"))
            .distinctBy { it.absolutePath }
    }

    // ---- small helpers -----------------------------------------------------

    private fun allViews(v: View, out: MutableList<View> = mutableListOf()): MutableList<View> {
        out += v
        if (v is ViewGroup) for (i in 0 until v.childCount) allViews(v.getChildAt(i), out)
        return out
    }

    private fun name(v: View): String = runCatching {
        v.resources.getResourceEntryName(v.id)
    }.getOrElse { v.javaClass.simpleName }

    private fun expect(ok: Boolean, leg: Leg, message: String) {
        if (!ok) problems += "${leg.name}: $message"
    }

    private fun assertNoProblems() {
        assertTrue(
            "Theme gallery render checks:\n" + problems.joinToString("\n"),
            problems.isEmpty()
        )
    }
}
