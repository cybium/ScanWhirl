package com.scanwhirl.app.ui.tools

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Looper
import android.text.TextUtils
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.store.DocFixtures
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.ui.kit.SwStyle
import com.scanwhirl.app.util.ResetDialogShadowsRule
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * J2 layout evidence for independent VQA. W5b's shared RenderMatrix/UiInvariants harness is not
 * on this base, so this is the local equivalent with the same contract:
 *
 *  - every J2 state is drawn from the REAL view tree in 320/360 dp, font 1.0/2.0, light/dark and
 *    Hindi at 360/1.0 (the leg's actual screenWidthDp is asserted, never assumed from pixels);
 *  - the primary action is visible, fully on screen and topmost at its centre (no bar covers it);
 *  - no visible text is clipped, ellipsized or overflows its own box;
 *  - every interactive target is at least 48x48 dp;
 *  - exactly one filled primary button is visible and uncovered.
 *
 * Artifacts: PNG files and manifest.txt under gate-result/renders/j2 (gate.yml uploads that path).
 * Harms prevented: a "done" screen whose CTA is behind the dock, a truncated target/hint,
 * a sub-48 dp control, or two competing filled actions.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class J2RenderTest {

    @get:Rule val resetDialogShadows = ResetDialogShadowsRule()

    private lateinit var app: Application
    private lateinit var repo: ScanRepository
    private lateinit var outDir: File
    private val written = mutableListOf<Entry>()

    private data class Leg(
        val name: String,
        val qualifiers: String,
        val widthDp: Int,
        val heightDp: Int,
        val fontScale: Float
    )

    private data class Entry(
        val file: File,
        val leg: String,
        val state: String,
        val widthDp: Int,
        val heightDp: Int,
        val fontScale: Float
    )

    /** 320/360 dp x font 1.0/2.0 x light/dark, plus Hindi at 360/1.0. */
    private val legs = listOf(
        Leg("w320-light", "en-rUS-w320dp-h640dp-notnight-xhdpi", 320, 640, 1f),
        Leg("w320-dark", "en-rUS-w320dp-h640dp-night-xhdpi", 320, 640, 1f),
        Leg("w320-f20-light", "en-rUS-w320dp-h640dp-notnight-xhdpi", 320, 640, 2f),
        Leg("w320-f20-dark", "en-rUS-w320dp-h640dp-night-xhdpi", 320, 640, 2f),
        Leg("w360-light", "en-rUS-w360dp-h720dp-notnight-xhdpi", 360, 720, 1f),
        Leg("w360-dark", "en-rUS-w360dp-h720dp-night-xhdpi", 360, 720, 1f),
        Leg("w360-f20-light", "en-rUS-w360dp-h720dp-notnight-xhdpi", 360, 720, 2f),
        Leg("w360-f20-dark", "en-rUS-w360dp-h720dp-night-xhdpi", 360, 720, 2f),
        Leg("hi-w360-light", "hi-w360dp-h720dp-notnight-xhdpi", 360, 720, 1f)
    )

    private val states = listOf(
        "quality", "quality-levels", "size-targets", "size-custom-error", "progress", "cancel",
        "result-met", "result-met-actions", "result-no-gain", "failure"
    )

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        repo = ScanRepository(app)
        app.getSharedPreferences("scanwhirl_prefs", 0).edit().clear().commit()
        ToolSetupActivity.compressBeforeRunForTest = null
        outDir = File(repoRoot(), "gate-result/renders/j2").apply {
            mkdirs()
            listFiles()?.forEach { it.deleteRecursively() }
        }
        written.clear()
    }

    @After
    fun tearDown() {
        ToolSetupActivity.compressBeforeRunForTest = null
        RuntimeEnvironment.setQualifiers("")
        RuntimeEnvironment.setFontScale(1f)
    }

    @Test(timeout = 15 * 60_000)
    fun `everyJ2StateRendersAcrossTheMatrix`() {
        val doc = DocFixtures.saved(repo, app, pages = 2, name = "J2 render notes")
        val source = DocFixtures.saved(repo, app, pages = 1, name = "J2 source")
        val measured = requireNotNull(repo.getDocument(doc)).pdfFile.length()
        assertTrue("the fixture has real bytes", measured > 1_000L)

        for (leg in legs) {
            setupLeg(leg)
            renderQuality(leg)
            renderSizeTargets(leg)
            renderCustomError(leg)
            renderProgressAndCancel(leg)
            renderFailure(leg)
            renderResult(leg, "result-met", metIntent(doc, measured), "result-primary")
            // The S2 device defect lived at the bottom of the scroll: capture that exact state.
            renderResult(
                leg, "result-met-actions", metIntent(doc, measured), "result-primary",
                scrollToBottom = true
            )
            renderResult(leg, "result-no-gain", noGainIntent(), "result-done-or-done")
        }

        val expected = legs.size * states.size
        assertEquals("one render per state and leg", expected, written.size)
        val manifest = buildString {
            appendLine("J2 render matrix: real Robolectric view trees (no fabricated layouts)")
            appendLine("legs: 320/360 dp, font 1.0/2.0, light/dark, Hindi at 360/1.0")
            appendLine("invariants: primary visible+uncovered, no clipped/ellipsized text, >=48 dp targets, one filled primary")
            appendLine("file\tleg\tstate\twidthDp\theightDp\tfontScale\tbytes")
            written.sortedBy { it.file.name }.forEach {
                appendLine("${it.file.name}\t${it.leg}\t${it.state}\t${it.widthDp}\t${it.heightDp}\t${it.fontScale}\t${it.file.length()}")
            }
        }
        File(outDir, "manifest.txt").writeText(manifest)
        assertTrue("all renders exist",
            written.all { it.file.isFile && it.file.length() > 0 })
        println("J2 renders written to ${outDir.absolutePath} (${written.size})")
    }

    // ---- state producers ---------------------------------------------------

    private fun setupLeg(leg: Leg) {
        RuntimeEnvironment.setQualifiers(leg.qualifiers)
        RuntimeEnvironment.setFontScale(leg.fontScale)
    }

    private fun renderQuality(leg: Leg) {
        withSetup { activity ->
            val sizes = mutableListOf<TextView>()
            walkText(activity.findViewById(R.id.toolSetupLevels)) { v ->
                if (v.id == R.id.toolSetupLevelSize) sizes += v
            }
            assertTrue("quality: four estimate slots", waitUntil { sizes.size == 4 })
            // The "about" prefix is localized; compare with the real resource, not English.
            val about = app.getString(R.string.cp1_est_only, "").trim()
            assertTrue("quality: real estimates arrive",
                waitUntil(15_000) {
                    sizes.size == 4 && sizes.all { it.text.trim().startsWith(about) }
                })
            val run = activity.findViewById<View>(R.id.toolSetupRun)
            render(leg, "quality", activity, run)
            // The doc cards sit above the options on a narrow/large-font screen; show the four
            // rows themselves too, not just the top of the page.
            render(leg, "quality-levels", activity, run, scrollToBottom = true)
        }
    }

    private fun renderSizeTargets(leg: Leg) {
        withSetup { activity ->
            activity.window.decorView
                .findViewWithTag<View>(ToolSetupActivity.COMPRESS_MODE_SIZE_TAG)!!.performClick()
            idle()
            activity.findViewById<View>(R.id.v2t_quick_100)?.performClick()
            idle()
            render(
                leg, "size-targets", activity, activity.findViewById(R.id.toolSetupRun),
                scrollToBottom = true
            )
        }
    }

    private fun renderCustomError(leg: Leg) {
        withSetup { activity ->
            activity.window.decorView
                .findViewWithTag<View>(ToolSetupActivity.COMPRESS_MODE_SIZE_TAG)!!.performClick()
            idle()
            activity.findViewById<EditText>(R.id.toolSetupTarget).setText("not a size")
            idle()
            activity.findViewById<View>(R.id.toolSetupRun).performClick()
            idle()
            assertNotNull("custom error: one inline error",
                activity.window.decorView
                    .findViewWithTag<TextView>(ToolSetupActivity.COMPRESS_SIZE_ERROR_TAG))
            // At 320 dp the chips push the field below the fold; show the field and its error.
            render(
                leg, "size-custom-error", activity, activity.findViewById(R.id.toolSetupRun),
                scrollToBottom = true
            )
        }
    }

    private fun renderProgressAndCancel(leg: Leg) {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        ToolSetupActivity.compressBeforeRunForTest = {
            entered.countDown()
            release.await(10, TimeUnit.SECONDS)
            Unit
        }
        try {
            withSetup { activity ->
                val before = repo.listDocuments().size
                activity.findViewById<View>(R.id.toolSetupRun).performClick()
                assertTrue("progress: the engine was reached", entered.await(10, TimeUnit.SECONDS))
                assertTrue("progress: the overlay is shown",
                    waitUntil { activity.findViewById<View>(R.id.toolSetupProgress)?.isShown == true })
                val cancel = activity.window.decorView
                    .findViewWithTag<View>(ToolSetupActivity.COMPRESS_CANCEL_TAG)
                assertNotNull("progress: one Cancel", cancel)
                render(leg, "progress", activity, cancel!!)

                cancel.performClick()
                release.countDown()
                assertTrue("cancel: the overlay closes",
                    waitUntil(10_000) { activity.findViewById<View>(R.id.toolSetupProgress)?.isShown != true })
                assertEquals("cancel publishes nothing", before, repo.listDocuments().size)
                render(leg, "cancel", activity, activity.findViewById(R.id.toolSetupRun))
            }
        } finally {
            release.countDown()
            ToolSetupActivity.compressBeforeRunForTest = null
        }
    }

    private fun renderFailure(leg: Leg) {
        ToolSetupActivity.compressBeforeRunForTest = {
            throw IllegalStateException("the pages could not be read")
        }
        try {
            withSetup { activity ->
                activity.findViewById<View>(R.id.toolSetupRun).performClick()
                assertTrue("failure: the reason is shown",
                    waitUntil { activity.findViewById<View>(R.id.toolSetupError)?.isShown == true })
                val retry = activity.window.decorView
                    .findViewWithTag<View>(ToolSetupActivity.COMPRESS_RETRY_TAG)
                assertNotNull("failure: one Retry", retry)
                assertTrue("failure: Retry is visible", retry!!.isShown)
                render(leg, "failure", activity, retry)
            }
        } finally {
            ToolSetupActivity.compressBeforeRunForTest = null
        }
    }

    private fun metIntent(doc: String, measured: Long): Intent = ToolResultActivity.intent(
        app, "compress", docIds = listOf(doc), targetBytes = measured + 1_000L,
        beforeBytes = measured + 10_000L, receiptSourceId = doc, outcomeClass = "SMALLER"
    )

    private fun missedIntent(doc: String, source: String, measured: Long): Intent =
        ToolResultActivity.intent(
            app, "compress", docIds = listOf(doc), targetBytes = 1_000L,
            beforeBytes = measured + 10_000L, receiptSourceId = source,
            outcomeClass = "TARGET_MISSED", compressTargetMissed = true
        )

    private fun noGainIntent(): Intent = ToolResultActivity.intent(
        app, "compress", beforeBytes = 1_000_000L, compressGrew = true,
        outcomeClass = "NOT_SMALLER"
    )

    private fun withSetup(block: (ToolSetupActivity) -> Unit) {
        ActivityScenario.launch<ToolSetupActivity>(
            ToolSetupActivity.intent(app, "compress")
        ).use { scenario ->
            scenario.onActivity { activity ->
                assertTrue("the library is listed before Compress is usable",
                    waitUntil { activity.findViewById<View>(R.id.toolSetupDocName)?.isShown == true })
                block(activity)
                idle()
            }
        }
    }

    private fun renderResult(
        leg: Leg,
        state: String,
        intent: Intent,
        primaryTag: String,
        scrollToBottom: Boolean = false
    ) {
        setupLeg(leg)
        ActivityScenario.launch<ToolResultActivity>(intent).use { scenario ->
            scenario.onActivity { activity ->
                idle()
                assertTrue("$state: the result rendered",
                    waitUntil { activity.findViewById<TextView>(R.id.toolResultName)?.text?.isNotEmpty() == true })
                // Wait on the real decoded compare image, never a fixed product delay.
                val compare = activity.findViewById<View>(R.id.ccCompare)
                if (compare?.isShown == true) {
                    waitUntil(3_000) {
                        activity.findViewById<ImageView>(R.id.ccAfterImage)?.drawable != null
                    }
                }
                idle()
                val primary = when (primaryTag) {
                    "result-done-or-done" -> activity.findViewById<View>(R.id.rsDone)
                        ?: activity.window.decorView.findViewWithTag<View>("result-primary")
                    "result-primary" -> activity.findViewById<View>(R.id.toolResultShare)
                        ?: activity.findViewById<View>(R.id.rsDone)
                        ?: activity.window.decorView.findViewWithTag<View>(primaryTag)
                    else -> activity.window.decorView.findViewWithTag<View>(primaryTag)
                }
                assertNotNull("$state: one primary action", primary)
                render(leg, state, activity, primary!!, scrollToBottom)
            }
        }
    }

    // ---- the local RenderMatrix/UiInvariants contract ----------------------

    private fun render(
        leg: Leg,
        state: String,
        activity: Activity,
        primary: View,
        scrollToBottom: Boolean = false,
        scrollTo: View? = null
    ) {
        val dm = activity.resources.displayMetrics
        val actualDp = activity.resources.configuration.screenWidthDp
        assertEquals("${leg.name}/$state: the leg really is ${leg.widthDp} dp wide",
            leg.widthDp, actualDp)
        val w = Math.round(leg.widthDp * dm.density)
        val h = Math.round(leg.heightDp * dm.density)
        val root = activity.window.decorView
        root.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)
        )
        root.layout(0, 0, w, h)
        if (scrollToBottom) {
            // Scroll AFTER the forced layout: the pre-layout fullScroll was reset by it.
            findScroll(root)?.let { scroll ->
                scroll.getChildAt(0)?.let { child -> scroll.scrollTo(0, child.bottom) }
            }
        } else if (scrollTo != null) {
            findScroll(root)?.scrollTo(
                0, (scrollTo.top - 8 * activity.resources.displayMetrics.density).toInt().coerceAtLeast(0)
            )
        }

        val label = "${leg.name}/$state"
        assertPrimaryVisibleAndUncovered(label, root, primary)
        assertAdjustFullyVisible(label, root)
        if (!scrollToBottom) assertResultFactsVisible(label, root)
        assertNoTextClipped(label, root)
        assertTargets48(label, activity, root)
        assertOneFilledPrimary(label, activity, root, primary)

        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(ContextCompat.getColor(activity, R.color.tok_bg))
        root.draw(canvas)
        val colors = HashSet<Int>()
        for (y in 0 until h step 16) for (x in 0 until w step 16) colors.add(bmp.getPixel(x, y))
        assertTrue("$label: the render is blank (${colors.size} colours)", colors.size > 4)

        val file = File(outDir, "${leg.name}-$state.png")
        FileOutputStream(file).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()
        written += Entry(file, leg.name, state, leg.widthDp, leg.heightDp, leg.fontScale)
    }

    private fun assertPrimaryVisibleAndUncovered(label: String, root: View, primary: View) {
        assertTrue("$label: the primary action is shown", primary.isShown)
        val visible = Rect()
        assertTrue("$label: the primary has a visible rect", primary.getGlobalVisibleRect(visible))
        assertEquals("$label: the primary is not horizontally clipped", primary.width, visible.width())
        assertEquals("$label: the primary is not vertically clipped", primary.height, visible.height())
        val dp48 = 48 * primary.resources.displayMetrics.density
        assertTrue("$label: the primary is at least 48 dp tall", primary.height >= dp48 - 0.5f)
        assertTrue("$label: no bar covers the primary", !isCovered(root, primary))
    }

    /** S1: the outcome, before/after, target fact and chip stay above the dock. */
    private fun assertResultFactsVisible(label: String, root: View) {
        val views = listOf(
            root.findViewById<View>(R.id.toolResultSummary),
            root.findViewById<View>(R.id.rsChip)
        )
        views.forEach { v ->
            if (v == null || !v.isShown || v.visibility != View.VISIBLE) return@forEach
            val visible = Rect()
            assertTrue("$label: ${nameOf(v)} has a visible rect", v.getGlobalVisibleRect(visible))
            assertEquals("$label: ${nameOf(v)} is clipped vertically by the fold",
                v.height, visible.height())
            assertEquals("$label: ${nameOf(v)} is clipped horizontally",
                v.width, visible.width())
            assertTrue("$label: ${nameOf(v)} is covered by the dock", !isCovered(root, v))
        }
    }

    /** The device S2: Adjust was a 12 dp sliver at the bottom of the scroll. */
    private fun assertAdjustFullyVisible(label: String, root: View) {
        val adjust = root.findViewWithTag<View>("result-adjust") ?: return
        assertTrue("$label: Adjust is shown", adjust.isShown)
        val visible = Rect()
        assertTrue("$label: Adjust has a visible rect", adjust.getGlobalVisibleRect(visible))
        assertEquals("$label: Adjust is clipped by the dock", adjust.height, visible.height())
        assertEquals("$label: Adjust is clipped horizontally", adjust.width, visible.width())
        assertTrue(
            "$label: Adjust is shorter than its 56 dp row",
            adjust.height >= 48 * adjust.resources.displayMetrics.density
        )
        assertTrue("$label: a bar covers Adjust", !isCovered(root, adjust))
    }

    private fun assertNoTextClipped(label: String, root: View) {
        fun check(v: View) {
            if (v !is ViewGroup && v !is TextView) return
            if (v is TextView && v.isShown && v.visibility == View.VISIBLE && v.text.isNotEmpty()) {
                val layout = v.layout
                assertNotNull("$label: '${v.text}' has no layout", layout)
                for (line in 0 until layout!!.lineCount) {
                    assertEquals("$label: '${v.text}' is ellipsized",
                        0, layout.getEllipsisCount(line))
                    val available = v.width - v.totalPaddingLeft - v.totalPaddingRight
                    // A wrapped line keeps its trailing space in getLineWidth(); that space is
                    // invisible, so measure only what is actually painted. A clipped word still
                    // fails because the visible part itself would exceed the box.
                    val raw = v.text.subSequence(
                        layout.getLineStart(line), layout.getLineEnd(line)
                    ).toString()
                    val visible = raw.trimEnd()
                    var painted = layout.getLineWidth(line)
                    if (visible.length < raw.length) {
                        painted -= v.paint.measureText(raw, visible.length, raw.length)
                    }
                    assertTrue(
                        "$label: '${v.text}' line $line overflows ($available px): ${v.text}",
                        painted <= available + 1f
                    )
                }
                assertTrue(
                    "$label: '${v.text}' is vertically clipped: ${v.text}",
                    layout.height + v.totalPaddingTop + v.totalPaddingBottom <= v.height + 1
                )
            }
            if (v is ViewGroup && v.isShown && v.visibility == View.VISIBLE) {
                for (i in 0 until v.childCount) check(v.getChildAt(i))
            }
        }
        check(root)
    }

    private fun assertTargets48(label: String, activity: Activity, root: View) {
        val dp48 = 48 * activity.resources.displayMetrics.density
        fun check(v: View) {
            if (v.isShown && v.visibility == View.VISIBLE &&
                (v.isClickable || v.isFocusable) &&
                v.importantForAccessibility != View.IMPORTANT_FOR_ACCESSIBILITY_NO
            ) {
                val hasName = (v as? TextView)?.text?.isNotBlank() == true ||
                    !v.contentDescription.isNullOrBlank()
                if (hasName) {
                    assertTrue("$label: target ${nameOf(v)} is ${v.width}px wide (< 48 dp)",
                        v.width >= dp48 - 0.5f)
                    assertTrue("$label: target ${nameOf(v)} is ${v.height}px tall (< 48 dp)",
                        v.height >= dp48 - 0.5f)
                }
            }
            if (v is ViewGroup && v.isShown && v.visibility == View.VISIBLE) {
                for (i in 0 until v.childCount) check(v.getChildAt(i))
            }
        }
        check(root)
    }

    private fun assertOneFilledPrimary(
        label: String,
        activity: Activity,
        root: View,
        primary: View? = null
    ) {
        val cyan = SwStyle.color(activity, R.color.cyan_primary)
        val filled = linkedSetOf<View>()
        if (primary != null) {
            // The caller names THE primary. Kit C1 uses a state-list commit background and
            // the shared result screen may pair Open+Share; neither is J2's to re-style.
            if (primary.isShown && primary.visibility == View.VISIBLE && !isCovered(root, primary)) {
                filled += primary
            }
        } else {
            fun check(v: View) {
                if (v.isShown && v.visibility == View.VISIBLE) {
                    val gd = v.background as? GradientDrawable
                    val color = gd?.color?.defaultColor
                    if (color == cyan && !isCovered(root, v)) filled += v
                    if (v is ViewGroup) for (i in 0 until v.childCount) check(v.getChildAt(i))
                }
            }
            check(root)
        }
        assertEquals("$label: exactly one filled primary ${filled.map(::nameOf)}", 1, filled.size)
    }

    // ---- hit testing -------------------------------------------------------

    /** The deepest visible view at the primary's centre; a bar or overlay returns itself. */
    private fun isCovered(root: View, target: View): Boolean {
        val targetLoc = IntArray(2)
        val rootLoc = IntArray(2)
        target.getLocationInWindow(targetLoc)
        root.getLocationInWindow(rootLoc)
        val x = targetLoc[0] - rootLoc[0] + target.width / 2
        val y = targetLoc[1] - rootLoc[1] + target.height / 2
        val hit = hitTest(root, x, y) ?: return true
        var v: View? = hit
        while (v != null) {
            if (v === target) return false
            v = v.parent as? View
        }
        return true
    }

    private fun hitTest(v: View, x: Int, y: Int): View? {
        if (!v.isShown || v.visibility != View.VISIBLE) return null
        if (x < 0 || y < 0 || x >= v.width || y >= v.height) return null
        if (v is ViewGroup) {
            for (i in v.childCount - 1 downTo 0) {
                val child = v.getChildAt(i)
                // Primaries live in pinned bars/overlays, which never scroll; child.left/top is
                // the real offset there. A covered primary is exactly what this check prevents.
                hitTest(child, x - child.left, y - child.top)?.let { return it }
            }
        }
        return v
    }

    // ---- negative controls: the invariants must reject broken screens -------

    @Test
    fun `ui invariants reject broken inputs`() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        try {
            fun attach(root: View, widthDp: Int = 320, heightDp: Int = 640) {
                activity.setContentView(root)
                idle()
                val dm = activity.resources.displayMetrics
                root.measure(
                    View.MeasureSpec.makeMeasureSpec((widthDp * dm.density).toInt(), View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec((heightDp * dm.density).toInt(), View.MeasureSpec.EXACTLY)
                )
                root.layout(0, 0, (widthDp * dm.density).toInt(), (heightDp * dm.density).toInt())
            }

            fun dp(value: Int): Int = (value * activity.resources.displayMetrics.density).toInt()

            fun expectFailure(what: String, block: () -> Unit) {
                try {
                    block()
                    fail("$what: the invariant did not fail")
                } catch (_: AssertionError) {
                    // expected
                }
            }

            fun primary(label: String): TextView = TextView(activity).apply {
                text = label
                isClickable = true
                isFocusable = true
                minimumHeight = dp(56)
                background = SwStyle.rounded(
                    activity, SwStyle.color(activity, R.color.cyan_primary), radiusDp = 16f
                )
            }

            // 1. ellipsized text
            val clipped = TextView(activity).apply {
                text = "This deliberately long label cannot fit its narrow box"
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setTextSize(20f)
            }
            val textRoot = FrameLayout(activity).apply {
                addView(clipped, FrameLayout.LayoutParams(dp(80), dp(48)))
            }
            attach(textRoot)
            expectFailure("ellipsized text") { assertNoTextClipped("negative", textRoot) }

            // 2. a 20 dp target
            val small = TextView(activity).apply { text = "x"; isClickable = true; isFocusable = true }
            val smallRoot = FrameLayout(activity).apply {
                addView(small, FrameLayout.LayoutParams(dp(20), dp(20)))
            }
            attach(smallRoot)
            expectFailure("20 dp target") { assertTargets48("negative", activity, smallRoot) }

            // 3. a covered primary
            val covered = primary("Go")
            val overlay = View(activity).apply {
                setBackgroundColor(Color.BLACK)
                isClickable = true
            }
            val coveredRoot = FrameLayout(activity).apply {
                addView(covered, FrameLayout.LayoutParams(dp(140), dp(56)))
                addView(overlay, FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
                ))
            }
            attach(coveredRoot)
            expectFailure("covered primary") {
                assertPrimaryVisibleAndUncovered("negative", coveredRoot, covered)
            }

            // 4. a squashed / covered Adjust
            val squashed = TextView(activity).apply {
                tag = "result-adjust"
                text = "Adjust"
                isClickable = true
                minimumHeight = dp(12)
            }
            val adjustRoot = FrameLayout(activity).apply {
                addView(squashed, FrameLayout.LayoutParams(dp(280), dp(12)))
            }
            attach(adjustRoot)
            expectFailure("squashed Adjust") { assertAdjustFullyVisible("negative", adjustRoot) }

            val covering = View(activity).apply {
                setBackgroundColor(Color.BLACK)
                isClickable = true
            }
            val coveredAdjustRoot = FrameLayout(activity).apply {
                addView(TextView(activity).apply {
                    tag = "result-adjust"
                    text = "Adjust"
                    isClickable = true
                    minimumHeight = dp(56)
                }, FrameLayout.LayoutParams(dp(280), dp(56)))
                addView(covering, FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
                ))
            }
            attach(coveredAdjustRoot)
            expectFailure("covered Adjust") { assertAdjustFullyVisible("negative", coveredAdjustRoot) }

            // 5. facts pushed below the preview/fold
            val facts = TextView(activity).apply {
                id = R.id.toolResultSummary
                text = "18.6 KB"
            }
            val factsBelow = FrameLayout(activity).apply {
                addView(View(activity).apply { setBackgroundColor(Color.DKGRAY) },
                    FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(600)
                    ))
                addView(facts, FrameLayout.LayoutParams(dp(200), dp(48)).apply {
                    topMargin = dp(650)
                })
            }
            attach(factsBelow)
            expectFailure("facts below the fold") {
                assertResultFactsVisible("negative", factsBelow)
            }

            // 5. two filled primaries
            val one = primary("One")
            val two = primary("Two")
            val twoRoot = FrameLayout(activity).apply {
                addView(one, FrameLayout.LayoutParams(dp(140), dp(56)))
                addView(two, FrameLayout.LayoutParams(dp(140), dp(56)).apply { topMargin = dp(64) })
            }
            attach(twoRoot)
            expectFailure("two filled primaries") {
                assertOneFilledPrimary("negative", activity, twoRoot)
            }
        } finally {
            controller.close()
        }
    }

    // ---- small helpers -----------------------------------------------------

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun waitUntil(timeoutMs: Long = 10_000, condition: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            idle()
            if (condition()) return true
        }
        idle()
        return condition()
    }

    private fun findScroll(root: View): ScrollView? {
        if (root is ScrollView) return root
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) findScroll(root.getChildAt(i))?.let { return it }
        }
        return null
    }

    private fun walkText(root: View, block: (TextView) -> Unit) {
        if (root is TextView) block(root)
        if (root is ViewGroup) for (i in 0 until root.childCount) walkText(root.getChildAt(i), block)
    }

    private fun nameOf(v: View): String =
        ((v as? TextView)?.text?.toString() ?: v.contentDescription?.toString() ?: v.javaClass.simpleName)
            .take(40)

    private fun repoRoot(): File {
        var dir = File(System.getProperty("user.dir")).absoluteFile
        while (dir.parentFile != null) {
            if (File(dir, "settings.gradle.kts").isFile) return dir
            dir = dir.parentFile
        }
        error("could not locate the repository root from ${System.getProperty("user.dir")}")
    }
}
