package com.scanwhirl.app.ui

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.store.DocFixtures
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.ui.kit.SwStyle
import com.scanwhirl.app.ui.kit.SwThemeDef
import com.scanwhirl.app.ui.pagegrid.PageGridView
import com.scanwhirl.app.ui.shell.ShellActivity
import com.scanwhirl.app.util.Prefs
import com.scanwhirl.app.util.LegacyAccessPrefs
import com.scanwhirl.app.util.ResetDialogShadowsRule
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Rule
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
 * Kind: VISUAL-GATE | Screen: settings/theme-matrix | Round: Muse-P1-THEME-MATRIX
 *
 * Muse-P1 multi-screen theme proof matrix: every [SwThemeDef] (all 10) x {light, dark} x the
 * four real screens the owner judges a theme on - Library, Tools, Settings and the document
 * Viewer - rendered by launching the REAL activity through the stored-pref path
 * ([com.scanwhirl.app.ui.kit.SwThemeApplier.apply] runs in BaseActivity.onCreate and reads
 * [Prefs.themeId] plus the resource night flag).
 *
 * Launch recipes (each copied minimally from the existing render fleet):
 * - Library: `ShellActivity` home, W5b's library launch; ready signal is the doc list
 *   [R.id.swDocList] holding at least one card after [forceLayout].
 * - Tools: `ShellActivity` tools hub, W5b's navigation (`showTab(Tab.TOOLS)`); ready signal is
 *   the hub's search field [R.id.swToolsSearch] being shown.
 * - Settings: `SettingsActivity` top, W5d's ActivityScenario launch; no click needed.
 * - Viewer: `DocumentViewerActivity` workspace on a saved 2-page fixture
 *   ([DocFixtures.saved]), J5's workspace leg; ready signal is [PageGridView.pageCount] == 2
 *   on [R.id.pageList].
 *
 * Each leg writes `gate-result/renders/theme-matrix/<def-id>/<light|dark>/<screen>.png` (and
 * the local `build/renders` mirror), appends one manifest row (def, mode, screen, px size) and
 * asserts the PNG is over 1 KB and has at least one pixel that is not the background. Every
 * def except Signature and Auto must also differ from Signature's render of the same
 * (mode, screen) by at least 1% of sampled pixels - the guard against a screen that ignores
 * the theme (Auto is dynamic-colour, so it equals Signature under Robolectric).
 *
 * Structure: four @Test methods, one per screen, each looping the 10 defs x 2 modes and
 * asserting its own 20 PNGs; [theWholeMatrixIsExactlyEightyRenders] then asserts the complete
 * 10 x 2 x 4 = 80 PNG matrix once all four screens have run (a single-method targeted run
 * still asserts its own 20).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi")
class ThemeScreenMatrixRenderTest {

    @get:Rule
    val dialogs = ResetDialogShadowsRule()

    private lateinit var app: Application
    private lateinit var repo: ScanRepository
    private var docId: String = ""

    /**
     * Signature's render per mode: the static-palette baseline every other def must repaint
     * away from. One copy per mode, recycled in [tearDown].
     */
    private val signatureRenders = HashMap<Mode, Bitmap>()

    private enum class Screen(val id: String) {
        LIBRARY("library"),
        TOOLS("tools"),
        SETTINGS("settings"),
        VIEWER("viewer")
    }

    private enum class Mode(val id: String, val night: Boolean) {
        LIGHT("light", false),
        DARK("dark", true)
    }

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        app.getSharedPreferences("scanwhirl_prefs", 0).edit().clear().commit()
        AppCompatDelegate.setApplicationLocales(LocaleListCompat.getEmptyLocaleList())
        LegacyAccessPrefs.setPro(app, true)
        LegacyAccessPrefs.setTestOverride(app, null)
        RuntimeEnvironment.setFontScale(1f)
        RuntimeEnvironment.setQualifiers(BASE_QUALIFIERS)
        listOf("documents", "drafts", "vault2").forEach {
            File(app.filesDir, it).deleteRecursively()
        }
        repo = ScanRepository(app)
        docId = DocFixtures.saved(repo, app, pages = 2, name = "Admission form")
    }

    @After
    fun tearDown() {
        signatureRenders.values.forEach { it.recycle() }
        signatureRenders.clear()
        Prefs.setThemeId(app, SwThemeDef.SIGNATURE.id)
        Prefs.setThemeMode(app, Prefs.THEME_DARK)
        RuntimeEnvironment.setFontScale(1f)
        RuntimeEnvironment.setQualifiers(BASE_QUALIFIERS)
        LegacyAccessPrefs.setTestOverride(app, null)
        LegacyAccessPrefs.setPro(app, true)
    }

    // ---------------------------------------------------------------- screens

    @Test(timeout = 600_000)
    fun `library home renders every theme in light and dark`() {
        forEachLook { def, mode ->
            Robolectric.buildActivity(ShellActivity::class.java).setup().use { controller ->
                val activity = controller.get()
                forceLayout(activity)
                val list = activity.findViewById<ViewGroup>(R.id.swDocList)
                waitForLayout(activity) { list.childCount >= 1 }
                forceLayout(activity)
                capture(Screen.LIBRARY, def, mode, activity)
            }
        }
        assertScreenComplete(Screen.LIBRARY)
    }

    @Test(timeout = 600_000)
    fun `tools hub renders every theme in light and dark`() {
        forEachLook { def, mode ->
            Robolectric.buildActivity(ShellActivity::class.java).setup().use { controller ->
                val activity = controller.get()
                (activity as ShellActivity).showTab(ShellActivity.Tab.TOOLS)
                idle()
                waitForLayout(activity) {
                    activity.findViewById<View>(R.id.swToolsSearch)?.isShown == true
                }
                forceLayout(activity)
                capture(Screen.TOOLS, def, mode, activity)
            }
        }
        assertScreenComplete(Screen.TOOLS)
    }

    @Test(timeout = 600_000)
    fun `settings top renders every theme in light and dark`() {
        forEachLook { def, mode ->
            ActivityScenario.launch(SettingsActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    idle()
                    forceLayout(activity)
                    capture(Screen.SETTINGS, def, mode, activity)
                }
            }
        }
        assertScreenComplete(Screen.SETTINGS)
    }

    @Test(timeout = 600_000)
    fun `viewer workspace renders every theme in light and dark`() {
        forEachLook { def, mode ->
            Robolectric.buildActivity(
                DocumentViewerActivity::class.java,
                DocumentViewerActivity.intent(app, docId)
            ).setup().use { controller ->
                val activity = controller.get()
                waitForLayout(activity) {
                    activity.findViewById<PageGridView>(R.id.pageList)?.pageCount() == 2
                }
                forceLayout(activity)
                capture(Screen.VIEWER, def, mode, activity)
            }
        }
        assertScreenComplete(Screen.VIEWER)
    }

    // ------------------------------------------------------------------ legs

    /**
     * The stored-pref path per leg: the def id and the matching brightness pref are written
     * before the launch (SwThemeApplier reads them in onCreate; the night qualifier selects
     * the def's light or night style member), then the exact 360x800 dp phone config.
     */
    private fun forEachLook(block: (SwThemeDef, Mode) -> Unit) {
        for (def in SwThemeDef.entries) {
            for (mode in Mode.entries) {
                Prefs.setThemeId(app, def.id)
                Prefs.setThemeMode(
                    app, if (mode.night) Prefs.THEME_DARK else Prefs.THEME_LIGHT
                )
                RuntimeEnvironment.setQualifiers(
                    "en-rUS-w360dp-h800dp-${if (mode.night) "night" else "notnight"}-xhdpi"
                )
                RuntimeEnvironment.setFontScale(1f)
                block(def, mode)
            }
        }
    }

    private fun capture(screen: Screen, def: SwThemeDef, mode: Mode, activity: Activity) {
        val leg = "${def.id}/${mode.id}/${screen.id}"
        assertEquals("$leg resolves the stored def", def, SwThemeDef.current(activity))
        val dm = activity.resources.displayMetrics
        val bitmap = Bitmap.createBitmap(dm.widthPixels, dm.heightPixels, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        // The def's own background (swTokBg), not the default token: a dark palette must
        // not make "anything is non-background" trivially true.
        val background = SwStyle.color(activity, R.color.tok_bg)
        canvas.drawColor(background)
        activity.window.decorView.draw(canvas)

        val colours = HashSet<Int>()
        var offBackground = false
        for (y in 0 until bitmap.height step 8) {
            for (x in 0 until bitmap.width step 8) {
                val pixel = bitmap.getPixel(x, y)
                colours += pixel
                if (pixel != background) offBackground = true
            }
        }

        val written = mutableListOf<File>()
        for (root in outputRoots()) {
            val dir = File(root, "theme-matrix/${def.id}/${mode.id}").apply { mkdirs() }
            val file = File(dir, "${screen.id}.png")
            FileOutputStream(file).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            written += file
        }
        for (root in outputRoots()) {
            File(root, "theme-matrix").mkdirs()
            File(root, "theme-matrix/manifest.txt").appendText(
                "${def.id}\t${mode.id}\t${screen.id}\t" +
                    "${dm.widthPixels}x${dm.heightPixels}px\n"
            )
        }

        // Muse-P1 (slot G1) guard: painting the canvas with the def's background is not
        // enough - the screen itself must repaint. Every curated def has to differ from
        // Signature on the same (mode, screen). Auto is excluded: its dynamic colour is
        // per-device wallpaper state (API 31+), not a static palette, so under Robolectric
        // it renders exactly like its Signature base (same reason as its AA badge).
        if (def == SwThemeDef.SIGNATURE) {
            signatureRenders[mode]?.recycle()
            signatureRenders[mode] = bitmap.copy(Bitmap.Config.ARGB_8888, false)
        } else if (!def.isDynamic) {
            val signature = signatureRenders[mode]
            if (signature == null) {
                assertTrue("${def.id} ${mode.id} ${screen.id}: Signature renders first", false)
            } else {
                assertDiffersFromSignature(def, mode, screen, bitmap, signature)
            }
        }
        bitmap.recycle()

        for (file in written) {
            assertTrue("$leg: ${file.path} is under 1 KB", file.length() > 1_000L)
        }
        assertTrue(
            "$leg drew only the background (${colours.size} sampled colours)",
            offBackground
        )
    }

    /**
     * The lead's audit method: sample every 4th pixel and call a pixel different when the
     * sum of the per-channel |delta| over R/G/B is above 12. At least 1% of the samples must
     * differ, so a screen that resolves none of the def's attrs fails even though the canvas
     * behind it was painted with the def's own background.
     */
    private fun assertDiffersFromSignature(
        def: SwThemeDef,
        mode: Mode,
        screen: Screen,
        bitmap: Bitmap,
        signature: Bitmap
    ) {
        var sampled = 0
        var differing = 0
        for (y in 0 until bitmap.height step 4) {
            for (x in 0 until bitmap.width step 4) {
                sampled++
                val pixel = bitmap.getPixel(x, y)
                val base = signature.getPixel(x, y)
                val delta = kotlin.math.abs(Color.red(pixel) - Color.red(base)) +
                    kotlin.math.abs(Color.green(pixel) - Color.green(base)) +
                    kotlin.math.abs(Color.blue(pixel) - Color.blue(base))
                if (delta > 12) differing++
            }
        }
        assertTrue(
            "${def.id} ${mode.id} ${screen.id} rendered identically to Signature - " +
                "the screen ignores the theme",
            differing * 100 >= sampled
        )
    }

    private fun assertScreenComplete(screen: Screen) {
        val root = File(outputRoots().first(), "theme-matrix")
        assertEquals(
            "${screen.id}: 10 defs x 2 modes PNGs",
            20, countPngs(root) { it.name == "${screen.id}.png" }
        )
    }

    // --------------------------------------------------------------- helpers

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun exactly(px: Int) =
        View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY)

    private fun forceLayout(activity: Activity) {
        val root = activity.window.decorView
        val dm = activity.resources.displayMetrics
        repeat(2) {
            root.measure(exactly(dm.widthPixels), exactly(dm.heightPixels))
            root.layout(0, 0, dm.widthPixels, dm.heightPixels)
            idle()
        }
    }

    /** Idles and lays the activity out while waiting, so children bind (J5's helper). */
    private fun waitForLayout(activity: Activity, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 15_000
        while (System.currentTimeMillis() < deadline) {
            idle()
            forceLayout(activity)
            if (condition()) return
            Thread.sleep(20)
        }
        assertTrue("the screen is ready before the render", condition())
    }

    companion object {
        private const val BASE_QUALIFIERS = "en-rUS-w360dp-h800dp-notnight-xhdpi"

        /**
         * The same two output roots the render fleet uses: the module's local
         * `build/renders` mirror and the repo-root `gate-result/renders` the gate uploads.
         */
        private fun outputRoots(): List<File> {
            val here = File(System.getProperty("user.dir") ?: ".")
            var repo = here
            for (i in 0 until 6) {
                if (File(repo, "settings.gradle.kts").exists() || File(repo, ".git").exists()) break
                repo = repo.parentFile ?: break
            }
            return listOf(File(here, "build/renders"), File(repo, "gate-result/renders"))
                .distinctBy { it.absolutePath }
        }

        private fun countPngs(root: File, match: (File) -> Boolean): Int =
            if (!root.isDirectory) 0
            else root.walkTopDown().count { it.isFile && it.extension == "png" && match(it) }

        /** One clean matrix per class run, so repeated runs cannot accumulate PNGs. */
        @JvmStatic
        @BeforeClass
        fun cleanMatrixOutput() {
            for (root in outputRoots()) File(root, "theme-matrix").deleteRecursively()
        }

        /**
         * The whole-matrix count: runs once after all four screen methods. Skipped for a
         * partial targeted run (each screen method already asserted its own 20); when all
         * four screens ran, the matrix must be exactly 10 x 2 x 4 = 80 PNGs and the manifest
         * is sorted for a stable artifact.
         */
        @JvmStatic
        @AfterClass
        fun theWholeMatrixIsExactlyEightyRenders() {
            val root = File(outputRoots().first(), "theme-matrix")
            for (out in outputRoots()) {
                val manifest = File(out, "theme-matrix/manifest.txt")
                if (!manifest.isFile) continue
                val rows = manifest.readLines().filter { it.isNotBlank() }.sorted()
                manifest.writeText(rows.joinToString("\n", postfix = "\n"))
            }
            val complete = Screen.entries.all { screen ->
                countPngs(root) { it.name == "${screen.id}.png" } == 20
            }
            if (!complete) return
            assertEquals(
                "10 defs x 2 modes x 4 screens PNGs",
                80, countPngs(root) { true }
            )
        }
    }
}
