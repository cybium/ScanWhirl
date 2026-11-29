package com.scanwhirl.app.form1

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.ui.result.ResultSpec
import com.scanwhirl.app.ui.tools.ToolResultActivity
import com.scanwhirl.app.ui.tools.form.FormReadyActivity
import com.scanwhirl.app.util.FormPresets
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * J1 layout evidence in the gate, following the shared RenderMatrix/UiInvariants contract that W5b
 * owns: true 320 and 360 dp, font 1.0 and 2.0, light and dark, Hindi. Draws the REAL view tree,
 * publishes PNGs to `gate-result/renders/j1/`, and fails on the harms J1 had: content under the
 * pinned bar, clipped text, sub-48 dp targets, more than one filled primary.
 *
 * When W5b's `RenderMatrix` lands, this class swaps its local matrix for that one; the variants,
 * the PNG paths and the assertions are the same.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class J1RenderMatrixTest {

    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private val controllers = mutableListOf<ActivityController<out Activity>>()
    private fun idle() = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

    data class Variant(
        val widthDp: Int,
        val heightDp: Int,
        val fontScale: Float,
        val dark: Boolean,
        val locale: String = "en-rUS"
    ) {
        val name: String = buildString {
            append(widthDp).append("dp-")
            append(if (fontScale >= 1.5f) "font200" else "font100")
            append(if (dark) "-dark" else "-light")
            if (locale.startsWith("hi")) append("-hi")
        }
        val qualifiers: String =
            "$locale-w${widthDp}dp-h${heightDp}dp-${if (dark) "night" else "notnight"}-xhdpi"
    }

    private val variants: List<Variant> = buildList {
        for (width in listOf(320, 360)) {
            val height = if (width == 320) 640 else 800
            for (font in listOf(1f, 2f)) for (dark in listOf(false, true)) {
                add(Variant(width, height, font, dark))
            }
        }
        add(Variant(360, 800, 1f, false, "hi-rIN"))
        add(Variant(320, 640, 2f, false, "hi-rIN"))
    }

    private val written = mutableListOf<File>()

    @Before
    fun setUp() {
        written.clear()
        outRoots().forEach { File(it, "j1").mkdirs() }
    }

    @After
    fun tearDown() {
        controllers.forEach { it.pause().stop().destroy() }
        controllers.clear()
        RuntimeEnvironment.setFontScale(1f)
        RuntimeEnvironment.setQualifiers("en-rUS-w360dp-h800dp-notnight-xhdpi")
    }

    private fun photo(): Bitmap {
        val bmp = Bitmap.createBitmap(600, 500, Bitmap.Config.ARGB_8888)
        Canvas(bmp).drawColor(Color.rgb(230, 214, 196))
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        paint.color = Color.rgb(40, 30, 25)
        Canvas(bmp).drawCircle(300f, 220f, 110f, paint)
        return bmp
    }

    private fun layout(activity: Activity) {
        val root = activity.window.decorView
        val dm = activity.resources.displayMetrics
        repeat(3) {
            root.measure(
                View.MeasureSpec.makeMeasureSpec(dm.widthPixels, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(dm.heightPixels, View.MeasureSpec.EXACTLY)
            )
            root.layout(0, 0, dm.widthPixels, dm.heightPixels)
            idle()
        }
        ViewCompat.dispatchApplyWindowInsets(root, WindowInsetsCompat.Builder().setInsets(
            WindowInsetsCompat.Type.systemBars(),
            Insets.of(0, dp(24f), 0, dp(24f))
        ).build())
        idle()
        root.measure(
            View.MeasureSpec.makeMeasureSpec(dm.widthPixels, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(dm.heightPixels, View.MeasureSpec.EXACTLY)
        )
        root.layout(0, 0, dm.widthPixels, dm.heightPixels)
        idle()
    }

    private fun dp(value: Float): Int = (value * app.resources.displayMetrics.density).toInt()

    private fun capture(activity: Activity, screen: String, variant: Variant) {
        val root = activity.window.decorView
        val bmp = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.BLACK)
        root.draw(canvas)
        for (rootDir in outRoots()) {
            val dir = File(File(rootDir, "j1"), screen).apply { mkdirs() }
            val file = File(dir, variant.name + ".png")
            FileOutputStream(file).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            assertTrue("${file.path} is empty", file.length() > 1_000L)
            written += file
            File(File(rootDir, "j1"), "manifest.txt").appendText(
                "$screen/${variant.name}\t${root.width}x${root.height}px\tfont=${variant.fontScale}" +
                    "\t${if (variant.dark) "dark" else "light"}\t${variant.locale}\n"
            )
        }
        // Not blank: at least a handful of colours in the real screen.
        val colours = HashSet<Int>()
        for (y in 0 until bmp.height step 16) for (x in 0 until bmp.width step 16) {
            colours += bmp.getPixel(x, y)
        }
        bmp.recycle()
        assertTrue("$screen/${variant.name} rendered blank", colours.size > 4)
    }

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

    private fun rectIn(root: View, view: View): android.graphics.Rect {
        val a = IntArray(2); val b = IntArray(2)
        view.getLocationOnScreen(a); root.getLocationOnScreen(b)
        val l = a[0] - b[0]; val t = a[1] - b[1]
        return android.graphics.Rect(l, t, l + view.width, t + view.height)
    }

    /** Scrolls the form to [view] and proves it is fully inside the scroll viewport. */
    private fun assertReachable(a: FormReadyActivity, id: Int, label: String) {
        val found = a.findViewById<View>(id)
        assertNotNull("$label ($id) is not in the tree", found)
        val view = found ?: throw AssertionError("$label ($id) is not in the tree")
        val host = a.findViewById<View>(R.id.formReadyApplyBar).parent as ViewGroup
        val foundScroll = findScroll(host)
        assertNotNull("no scroll view above $label", foundScroll)
        val scrollView = foundScroll ?: throw AssertionError("no scroll view above $label")
        if (!isDescendant(view, scrollView)) {
            // Pinned controls are outside the scroll by design; they must be whole in the window.
            val root = a.window.decorView
            val r = rectIn(root, view)
            assertTrue(
                "$label must be fully visible in the window ($r in ${root.width}x${root.height})",
                r.top >= 0 && r.bottom <= root.height && r.height() > 0
            )
            return
        }
        assertInViewport(a, scrollView, view, label)
    }

    /**
     * Scrolls the content so [view] is whole inside the viewport. `getLocationOnScreen` does not
     * subtract a ScrollView's scroll offset, so the offset is computed from the layout chain.
     */
    private fun assertInViewport(a: Activity, scroll: ScrollView, view: View, label: String) {
        val top = contentTopOf(scroll, view)
        val maxScroll = ((scroll.getChildAt(0)?.height ?: 0) - scroll.height).coerceAtLeast(0)
        val target = (top - scroll.height / 4).coerceIn(0, maxScroll)
        scroll.scrollTo(0, target)
        idle(); layout(a)
        val y = top - scroll.scrollY
        assertTrue(
            "$label must be whole inside the ${scroll.height}px viewport " +
                "(y $y, height ${view.height}, scroll ${scroll.scrollY}/$maxScroll)",
            y >= 0 && y + view.height <= scroll.height + 1 && view.height > 0
        )
    }

    private fun contentTopOf(scroll: ScrollView, view: View): Int {
        var top = 0
        var p: View? = view
        while (p != null && p !== scroll) {
            top += p.top
            p = p.parent as? View
        }
        return top
    }

    private fun isDescendant(view: View, ancestor: View): Boolean {
        var p: View? = view
        while (p != null) {
            if (p === ancestor) return true
            p = p.parent as? View
        }
        return false
    }

    private fun findScroll(v: View): ScrollView? {
        if (v is ScrollView) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) findScroll(v.getChildAt(i))?.let { return it }
        return null
    }

    @Test(timeout = 120_000)
    fun `form screens at 320 and 360 dp never put content under the pinned bar`() {
        for (variant in variants) {
            RuntimeEnvironment.setQualifiers(variant.qualifiers)
            RuntimeEnvironment.setFontScale(variant.fontScale)
            // Passport is merged into Form photo: the door preselects its 35 x 45 mm rule set.
            val passportController = Robolectric.buildActivity(
                FormReadyActivity::class.java,
                FormReadyActivity.intent(app).putExtra(
                    FormReadyActivity.EXTRA_PRESET, FormReadyActivity.PRESET_PASSPORT
                )
            ).setup()
            controllers += passportController
            val passport = passportController.get()
            idle(); layout(passport)
            assertEquals("${variant.name}: passport preset must be chosen", "passport",
                passport.currentSpecIdForTest())
            assertEquals(413, passport.currentWidthPxForTest())
            assertEquals(531, passport.currentHeightPxForTest())
            assertEquals(300, passport.currentDpiForTest())
            assertNoClipping(passport, variant, "passport")
            assertTouchTargets(passport, variant, "passport")
            assertOneFilledPrimary(passport, variant, "passport")
            capture(passport, "form-passport", variant)

            val controller = Robolectric.buildActivity(FormReadyActivity::class.java).setup()
            controllers += controller
            val a = controller.get()
            idle()
            layout(a)

            val bar = a.findViewById<View>(R.id.formReadyApplyBar)
            val foundScroll = findScroll(a.window.decorView)
            assertNotNull("form has no ScrollView", foundScroll)
            val scroll = foundScroll ?: throw AssertionError("form has no ScrollView")
            // One primary on the rules screen; selected chips must never share the filled cyan.
            assertEquals("${variant.name}: rules must offer one Choose photo", View.VISIBLE,
                a.findViewById<View>(R.id.formReadyPick).visibility)
            assertOneFilledPrimary(a, variant, "rules")

            a.useBitmapForTest(photo(), "fictional portrait.png")
            idle()
            layout(a)
            assertEquals("${variant.name}: a picked photo must show the honest preview", View.VISIBLE,
                a.findViewById<View>(R.id.formReadyFitPreview).visibility)
            // The viewport and the bar are siblings: the bar can never sit on a row.
            val scrollRect = rectIn(a.window.decorView, scroll)
            val barRect = rectIn(a.window.decorView, bar)
            assertTrue(
                "${variant.name}: the pinned bar $barRect overlaps the viewport $scrollRect",
                barRect.top >= scrollRect.bottom - 1
            )
            assertEquals(
                "${variant.name}: the bar must take its height out of the viewport",
                scrollRect.bottom, barRect.top
            )
            assertNoClipping(a, variant, "picked")
            assertTouchTargets(a, variant, "picked")
            assertOneFilledPrimary(a, variant, "picked")
            // At 2.0 font these were below the fold or under the bar; they must stay reachable.
            for ((id, label) in listOf(
                R.id.formReadyDpi100 to "DPI 100",
                R.id.formReadyDpi200 to "DPI 200",
                R.id.formReadyDpi300 to "DPI 300",
                R.id.formReadySavePreset to "Save preset",
                R.id.formReadyUsePreset to "Load preset",
                R.id.formReadyFitPreview to "post-pick preview"
            )) assertReachable(a, id, label)
            capture(a, "form-picked", variant)

            // Range: the whole-photo rules and their real output; Save stays reachable.
            a.findViewById<View>(R.id.formReadyModeRange).performClick()
            idle(); layout(a)
            assertNoClipping(a, variant, "range")
            assertBodyContrast(a, variant, "range")
            for ((id, label) in listOf(
                R.id.formReadyMinWidth to "Min width",
                R.id.formReadyMaxWidth to "Max width",
                R.id.formReadyMinHeight to "Min height",
                R.id.formReadyMaxHeight to "Max height",
                R.id.formReadyApply to "Make file"
            )) assertReachable(a, id, label)
            // Min/Max pairs share one baseline, or stack at 320 dp/2.0 where a Hindi label
            // needs three lines at half width.
            val stacked = variant.widthDp <= 320 || variant.fontScale >= 1.5f
            for ((left, right) in listOf(
                R.id.formReadyMinWidth to R.id.formReadyMaxWidth,
                R.id.formReadyMinHeight to R.id.formReadyMaxHeight
            )) {
                val l = rectIn(a.window.decorView, a.findViewById<View>(left))
                val r = rectIn(a.window.decorView, a.findViewById<View>(right))
                if (stacked) {
                    assertTrue(
                        "${variant.name}: ${name(a.findViewById(left))} and ${
                            name(a.findViewById(right))} must be stacked ($l vs $r)",
                        l.top < r.top || r.top < l.top
                    )
                } else {
                    assertTrue(
                        "${variant.name}: ${name(a.findViewById(left))} and ${
                            name(a.findViewById(right))} sit on different baselines ($l vs $r)",
                        abs(l.top - r.top) <= 1
                    )
                }
            }
            capture(a, "form-range", variant)

            // Crop: one explicit step with Apply/Cancel, and the entry action is gone.
            a.findViewById<View>(R.id.formReadyCropButton).performClick()
            idle(); layout(a)
            assertEquals("${variant.name}: crop must hide the entry action", View.GONE,
                a.findViewById<View>(R.id.formReadyCropButton).visibility)
            assertEquals("${variant.name}: crop must offer Apply", View.VISIBLE,
                a.findViewById<View>(R.id.formReadyCropApply).visibility)
            assertEquals("${variant.name}: crop must show one dismissal", View.VISIBLE,
                a.findViewById<View>(R.id.formReadyCropCancel).visibility)
            assertNoClipping(a, variant, "crop")
            assertTouchTargets(a, variant, "crop")
            assertInViewport(a, scroll, a.findViewById(R.id.formReadyCrop), "crop editor")
            capture(a, "form-crop", variant)
            // Apply crop confirms the frame and returns to the honest preview.
            a.findViewById<View>(R.id.formReadyCropApply).performClick()
            idle(); layout(a)
            assertEquals("${variant.name}: Apply crop must close the editor", View.GONE,
                a.findViewById<View>(R.id.formReadyCrop).visibility)
            assertEquals("${variant.name}: the applied crop must show the preview", View.VISIBLE,
                a.findViewById<View>(R.id.formReadyFitPreview).visibility)
            assertEquals("${variant.name}: an applied crop can still be cancelled", View.VISIBLE,
                a.findViewById<View>(R.id.formReadyCropCancel).visibility)
            assertInViewport(a, scroll, a.findViewById(R.id.formReadyFitPreview), "applied crop")
            capture(a, "form-crop-applied", variant)
        }
        assertTrue("no renders written", written.isNotEmpty())
    }

    @Test(timeout = 120_000)
    fun `live preview bars are at least three to one against the backdrop in dark and light`() {
        for (dark in listOf(true, false)) {
            RuntimeEnvironment.setQualifiers(
                "en-rUS-w360dp-h800dp-${if (dark) "night" else "notnight"}-xhdpi"
            )
            RuntimeEnvironment.setFontScale(1f)
            val controller = Robolectric.buildActivity(FormReadyActivity::class.java).setup()
            controllers += controller
            val a = controller.get()
            idle()
            a.useBitmapForTest(photo())
            // Exact 200 x 230 against a 600 x 500 source: the preview MUST show white bars.
            idle(); layout(a)
            val preview = a.findViewById<View>(R.id.formReadyFitPreview)
            val bmp = Bitmap.createBitmap(
                preview.width.coerceAtLeast(1), preview.height.coerceAtLeast(1),
                Bitmap.Config.ARGB_8888
            )
            preview.draw(Canvas(bmp))
            val pageBar = bmp.getPixel(bmp.width / 2, 2)
            val backdrop = bmp.getPixel(2, bmp.height / 2)
            bmp.recycle()
            assertEquals(
                "${if (dark) "dark" else "light"}: the preview page must be the encoder's white",
                Color.WHITE, pageBar
            )
            val ratio = contrast(pageBar, backdrop)
            assertTrue(
                "${if (dark) "dark" else "light"} preview bars ${hex(pageBar)} on " +
                    "backdrop ${hex(backdrop)} are ${"%.2f".format(ratio)}:1, under 3:1",
                ratio >= 3.0
            )
        }
    }

    @Test(timeout = 120_000)
    fun `J1 result at 320 dp and font 2 keeps one primary and a reachable Share`() {
        for (variant in variants.filter { it.widthDp == 320 || it.fontScale >= 1.5f }) {
            RuntimeEnvironment.setQualifiers(variant.qualifiers)
            RuntimeEnvironment.setFontScale(variant.fontScale)
            val file = File(app.cacheDir, "j1-render-${variant.name}.jpg").apply {
                FileOutputStream(this).use { out ->
                    val bmp = Bitmap.createBitmap(200, 230, Bitmap.Config.ARGB_8888)
                    bmp.eraseColor(Color.WHITE)
                    bmp.compress(Bitmap.CompressFormat.JPEG, 90, out)
                    bmp.recycle()
                }
            }
            val bytes = file.length()
            val sizeText = FormPresets.formatKb(bytes)
            val band = app.getString(R.string.form1_band_short, 20, 50)
            // Real production strings and the fixture's real measured size: no stale copy.
            val intent = ToolResultActivity.intent(app, ResultSpec(
                "form_ready", files = listOf(file), mime = "image/jpeg",
                note = app.getString(R.string.form1_result_hero, 200, 230, sizeText) + "\n" +
                    app.getString(R.string.form1_result_band_bad, sizeText, band, 200) + "\n" +
                    app.getString(R.string.form1_result_under, sizeText),
                statusLine = app.getString(R.string.form1_result_under_face, sizeText, band, 200),
                sourceKept = true,
                facts = ResultSpec.Facts(bytes = bytes, width = 200, height = 230)
            ))
            val controller = Robolectric.buildActivity(ToolResultActivity::class.java, intent).setup()
            controllers += controller
            val a = controller.get()
            idle(); layout(a)
            assertEquals("${variant.name}: J1 result needs one filled primary", 1,
                shownFilledPrimaries(a))
            assertNoClipping(a, variant, "result")
            assertTouchTargets(a, variant, "result")
            val share = a.findViewById<View>(R.id.toolResultShare)
            assertNotNull("${variant.name}: Share is missing", share)
            // W5b's result may keep secondary actions behind More; open it before measuring.
            a.findViewById<View>(R.id.toolResultMore)?.performClick()
            idle(); layout(a)
            val foundScroll = findScroll(a.window.decorView)
            assertNotNull("${variant.name}: result has no scroll view", foundScroll)
            val scroll = foundScroll ?: throw AssertionError("${variant.name}: no scroll view")
            val root = a.window.decorView
            val foundBar = a.findViewById<View>(R.id.rsBottomBar)
            assertNotNull("${variant.name}: result has no pinned dock", foundBar)
            val bottomBar = foundBar ?: throw AssertionError("${variant.name}: no pinned dock")
            val scrollRect = rectIn(root, scroll)
            val barRect = rectIn(root, bottomBar)
            assertTrue(
                "${variant.name}: the result dock $barRect overlaps the viewport $scrollRect",
                barRect.top >= scrollRect.bottom - 1
            )
            // W5b's result keeps Share in the scrolling secondary group; assert it is whole after
            // scrolling there (or pinned, if a later result change moves it into the dock).
            if (isDescendant(share!!, bottomBar)) {
                val shareRect = rectIn(root, share)
                assertTrue(
                    "${variant.name}: pinned Share must be whole ($shareRect)",
                    shareRect.top >= 0 && shareRect.bottom <= root.height && shareRect.height() > 0
                )
            } else {
                assertInViewport(a, scroll, share, "Share")
            }
            // The pinned primary is never under the system nav bar or the scroll content.
            val primary = a.window.decorView.findViewWithTag<View>("result-primary")
            assertNotNull("${variant.name}: result primary missing", primary)
            assertTrue("${variant.name}: primary must be 48dp+", primary!!.height >= dp(48f))
            capture(a, "result", variant)
        }
    }

    @Test(timeout = 30_000)
    fun `V006 form photo glyph has one concentric lens hole, not a detached half disc`() {
        val tile = Color.rgb(0, 120, 132) // the tool tile behind the white glyph
        val drawable = androidx.appcompat.content.res.AppCompatResources
            .getDrawable(app, R.drawable.ic_sym_photo_camera)!!
        val size = 96
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(tile)
        drawable.setBounds(0, 0, size, size)
        drawable.draw(canvas)
        // The lens is cut out of the white body, so it shows the tile. Find those pixels in the
        // lower half of the glyph and prove the hole is a single centred circle.
        var count = 0; var sx = 0; var sy = 0
        var minX = size; var maxX = -1; var minY = size; var maxY = -1
        // The whole lens disc lives inside y 24..72; stay inside the camera body so the
        // transparent corners outside the glyph cannot bias the centre.
        for (y in 24 until 72) for (x in 24 until 72) {
            val p = bmp.getPixel(x, y)
            if (abs(Color.red(p) - Color.red(tile)) <= 6 &&
                abs(Color.green(p) - Color.green(tile)) <= 6 &&
                abs(Color.blue(p) - Color.blue(tile)) <= 6
            ) {
                count++; sx += x; sy += y
                minX = minOf(minX, x); maxX = maxOf(maxX, x)
                minY = minOf(minY, y); maxY = maxOf(maxY, y)
            }
        }
        bmp.recycle()
        assertTrue("the camera glyph has no lens hole", count > 150)
        val cx = sx.toDouble() / count
        val cy = sy.toDouble() / count
        // The body path's lens hole is centred at (12, 12) of the 24 grid, i.e. (48, 48) at 96 px.
        assertTrue("lens centroid x $cx is not 48", abs(cx - 48.0) <= 2.5)
        assertTrue("lens centroid y $cy is not 48 (detached half disc)", abs(cy - 48.0) <= 2.5)
        assertTrue(
            "lens hole is not circular: ${maxX - minX + 1} x ${maxY - minY + 1}",
            abs((maxX - minX) - (maxY - minY)) <= 3
        )
    }

    // ---- invariants (the shared UiInvariants contract, J1-local until W5b lands) ---------------

    private fun assertNoClipping(a: Activity, variant: Variant, screen: String) {
        val root = a.window.decorView
        walk(root) { v ->
            if (!v.isShown || v !is TextView || v.text.isNullOrEmpty()) return@walk
            val layout = v.layout ?: return@walk
            for (line in 0 until layout.lineCount) {
                assertTrue(
                    "$screen/${variant.name}: ${name(v)} ellipsizes line $line: '${v.text}'",
                    layout.getEllipsisCount(line) == 0
                )
                val room = v.width - v.totalPaddingLeft - v.totalPaddingRight
                // getLineMax excludes trailing whitespace (a line may end in a space at a wrap
                // point); getLineWidth counts it and would fail a line whose glyphs all fit.
                assertTrue(
                    "$screen/${variant.name}: ${name(v)} line $line is " +
                        "${layout.getLineMax(line)}px in ${room}px",
                    room <= 0 || layout.getLineMax(line) <= room + 1f
                )
            }
            val last = layout.lineCount - 1
            val text = v.text.toString().trimEnd()
            assertTrue(
                "$screen/${variant.name}: ${name(v)} drops the end of '$text'",
                layout.getEllipsisCount(last) > 0 || layout.getLineVisibleEnd(last) >= text.length
            )
            // Declaration / Declaratio-n: a break with letters on both sides and no space or
            // hyphen is a mid-word split, not a wrap. The saved filename is one long token and
            // must break somewhere; product copy is what this guards.
            val entryName = runCatching { v.resources.getResourceEntryName(v.id) }.getOrNull()
            if (entryName != "toolResultName" && entryName != "rsMoreLocation") {
                for (line in 1 until layout.lineCount) {
                val start = layout.getLineStart(line)
                if (start in 1 until text.length) {
                    val before = text[start - 1]
                    val after = text[start]
                    if (!before.isWhitespace() && !after.isWhitespace() &&
                        before != '-' && before != '\u00B7' && before.isLetter() && after.isLetter()
                    ) {
                        assertTrue(
                            "$screen/${variant.name}: ${name(v)} breaks '${text.substring(
                                (start - 8).coerceAtLeast(0), (start + 8).coerceAtMost(text.length)
                            )}' mid-word at line $line",
                            false
                        )
                    }
                }
            }
            }
            val needed = layout.height + v.totalPaddingTop + v.totalPaddingBottom
            assertTrue(
                "$screen/${variant.name}: ${name(v)} is ${v.height}px tall but needs ${needed}px",
                v.height + 1 >= needed
            )
        }
    }

    private fun assertTouchTargets(a: Activity, variant: Variant, screen: String) {
        val min = dp(48f)
        walk(a.window.decorView) { v ->
            if (!v.isShown || !v.isClickable) return@walk
            assertTrue(
                "$screen/${variant.name}: ${name(v)} tap target ${v.width}x${v.height}px " +
                    "is under 48dp",
                v.width + 1 >= min && v.height + 1 >= min
            )
        }
    }

    private fun assertOneFilledPrimary(a: Activity, variant: Variant, screen: String) {
        val count = shownFilledPrimaries(a)
        assertTrue("$screen/${variant.name}: $count filled primaries, at most 1 allowed", count <= 1)
    }

    private fun shownFilledPrimaries(a: Activity): Int {
        val cyan = androidx.core.content.ContextCompat.getColor(a, R.color.cyan_primary)
        var count = 0
        walk(a.window.decorView) { v ->
            if (!v.isShown || !v.isClickable) return@walk
            val c = when (val d = v.background) {
                is android.graphics.drawable.ColorDrawable -> d.color
                is android.graphics.drawable.GradientDrawable -> d.color?.defaultColor
                else -> null
            }
            // Only an OPAQUE fill reads as a primary. Dark-theme accent-soft is the accent RGB at
            // 14% alpha; comparing RGB alone made every selected chip look like a filled CTA.
            if (c != null && Color.alpha(c) == 255 &&
                abs(Color.red(c) - Color.red(cyan)) <= 2 &&
                abs(Color.green(c) - Color.green(cyan)) <= 2 &&
                abs(Color.blue(c) - Color.blue(cyan)) <= 2
            ) count++
        }
        return count
    }

    /** Text contrast over its real background, composited (never raw colour contrast). */
    private fun assertBodyContrast(a: Activity, variant: Variant, screen: String) {
        val window = androidx.core.content.ContextCompat.getColor(a, R.color.rv_bg)
        walk(a.window.decorView) { v ->
            if (!v.isShown || v !is TextView || v.text.isNullOrEmpty()) return@walk
            var bg = window
            // Ancestors are BEHIND the view: composite from the window down, so the view's own
            // fill is the last (topmost) layer. Going child-to-root made a cyan button read as
            // the window colour and produced a false 1.09:1.
            val chain = mutableListOf<View>()
            var p: View? = v
            while (p != null) {
                chain += p
                p = p.parent as? View
            }
            for (i in chain.indices.reversed()) {
                val drawable = chain[i].background ?: continue
                val c = backgroundColour(drawable)
                // A background this check cannot resolve (a photo, an unknown state list)
                // has no honest composited answer: skip it rather than invent a false pass.
                if (c == null) return@walk
                if (Color.alpha(c) > 0) bg = androidx.core.graphics.ColorUtils.compositeColors(c, bg)
            }
            val fg = androidx.core.graphics.ColorUtils.compositeColors(v.currentTextColor, bg)
            val ratio = androidx.core.graphics.ColorUtils.calculateContrast(fg, bg)
            assertTrue(
                "$screen/${variant.name}: ${name(v)} '${v.text}' is " +
                    "${"%.2f".format(ratio)}:1 over ${hex(bg)}",
                ratio >= 4.5
            )
        }
    }

    private fun backgroundColour(drawable: android.graphics.drawable.Drawable?): Int? = when (drawable) {
        null -> null
        is android.graphics.drawable.ColorDrawable -> drawable.color
        is android.graphics.drawable.GradientDrawable -> drawable.color?.defaultColor
        is android.graphics.drawable.RippleDrawable -> backgroundColour(drawable.getDrawable(0))
        is android.graphics.drawable.LayerDrawable ->
            (0 until drawable.numberOfLayers)
                .asSequence()
                .mapNotNull { backgroundColour(drawable.getDrawable(it)) }
                .firstOrNull { Color.alpha(it) > 0 }
        is android.graphics.drawable.InsetDrawable -> backgroundColour(drawable.drawable)
        else -> null
    }

    private fun walk(view: View, action: (View) -> Unit) {
        action(view)
        if (view is ViewGroup) for (i in 0 until view.childCount) walk(view.getChildAt(i), action)
    }

    private fun name(v: View): String = runCatching {
        v.resources.getResourceEntryName(v.id)
    }.getOrElse { v.javaClass.simpleName }

    private fun hex(c: Int): String = String.format("#%08X", c)

    private fun contrast(a: Int, b: Int): Double {
        val la = luminance(a); val lb = luminance(b)
        return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
    }

    private fun luminance(c: Int): Double {
        fun ch(v: Int): Double {
            val s = v / 255.0
            return if (s <= 0.03928) s / 12.92 else Math.pow((s + 0.055) / 1.055, 2.4)
        }
        return 0.2126 * ch(Color.red(c)) + 0.7152 * ch(Color.green(c)) + 0.0722 * ch(Color.blue(c))
    }
}
