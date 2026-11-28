package com.scanwhirl.app.ui.render

import android.app.Application
import android.content.Intent
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.store.DocFixtures
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.ui.result.ResultSpec
import com.scanwhirl.app.ui.shell.ShellActivity
import com.scanwhirl.app.ui.tools.RsFixtures
import com.scanwhirl.app.ui.tools.ToolResultActivity
import com.scanwhirl.app.util.ProGate
import org.junit.After
import org.junit.Assert.assertEquals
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

/**
 * W5b on the shared [RenderMatrix]: the result screens (PDF and image), Library with a
 * selection, the Pro offer (the CTA that used to sit under the lifted disc) and the shell
 * Tools hub. Before this, the only 320 dp evidence was an untracked test that laid out at
 * 384 dp and drew no shell; now every PNG is committed, gated and inspected by the
 * invariants.
 *
 * Harms covered: an S1 evidence gap (no small-screen result), an action under the Scan disc
 * (Pro CTA at 2.0), a clipped 16 dp action at the fold, and clipped titles/labels.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi")
class W5bScreensRenderTest {

    private lateinit var app: Application
    private lateinit var repo: ScanRepository
    private lateinit var pdfId: String
    private lateinit var imageFile: File

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        AppCompatDelegate.setApplicationLocales(LocaleListCompat.getEmptyLocaleList())
        ProGate.setPro(app, true)
        ProGate.setTestOverride(app, null)
        RuntimeEnvironment.setFontScale(1f)
        listOf("documents", "drafts", "vault2").forEach {
            File(app.filesDir, it).deleteRecursively()
        }
        repo = ScanRepository(app)
        pdfId = DocFixtures.saved(repo, app, 3, "Fictional statement")
        DocFixtures.saved(repo, app, 1, "Fictional receipt")
        // A realistic name with spaces: an unbroken 35-character fixture name would overflow
        // any 320 dp line at 200 % and hide the layout harm behind a test artefact.
        val seed = RsFixtures.jpeg("form-photo", 413, 531, app)
        imageFile = File(app.cacheDir, "Fictional form photo.jpg").apply {
            writeBytes(seed.readBytes())
        }
    }

    @After
    fun tearDown() {
        RuntimeEnvironment.setFontScale(1f)
        ProGate.setTestOverride(app, null)
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun await(what: String, timeoutMs: Long = 10_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            idle()
            if (condition()) return
            Thread.sleep(25)
        }
        idle()
        assertTrue("timed out waiting for $what", condition())
    }

    private fun pdfResult(): Intent = ToolResultActivity.intent(
        app,
        ResultSpec(
            toolId = "compress",
            docIds = listOf(pdfId),
            beforeBytes = 1_400_000L,
            targetBytes = 900_000L,
            receiptSourceId = pdfId,
            sourceKept = true,
            outputIdentity = "w5b-render:pdf"
        )
    )

    private fun imageResult(): Intent = ToolResultActivity.intent(
        app,
        ResultSpec(
            toolId = "form_ready",
            files = listOf(imageFile),
            mime = "image/jpeg",
            facts = ResultSpec.Facts(imageFile.length(), width = 413, height = 531),
            outputIdentity = "w5b-render:image"
        )
    )

    @Test(timeout = 240_000)
    fun `pdf result keeps its facts and one Share whole at 320 and 360 dp`() {
        val outcomes = RenderMatrix.render(
            screen = "w5b-result-pdf",
            primary = listOf(R.id.toolResultShare),
            texts = listOf(R.id.rsTitle, R.id.toolResultSummary, R.id.toolResultName),
            noSlivers = listOf(
                R.id.toolResultOpen, R.id.toolResultMore, R.id.toolResultShare
            ),
            launch = {
                Robolectric.buildActivity(ToolResultActivity::class.java, pdfResult()).setup()
            },
            prepare = { activity ->
                await("the first PDF page") {
                    activity.findViewById<ImageView>(R.id.ccAfterImage)?.drawable != null
                }
            }
        )
        assertEquals("nine variants", 9, outcomes.size)
        for (outcome in outcomes) {
            assertEquals(
                "${outcome.variant.name} renders at its own width",
                outcome.variant.widthDp.toFloat(), outcome.widthPx / outcome.density, 0.01f
            )
        }
    }

    @Test(timeout = 240_000)
    fun `image result never claims saved and keeps Save to phone whole at 320 and 360 dp`() {
        val outcomes = RenderMatrix.render(
            screen = "w5b-result-image",
            primaryTag = "result-primary",
            texts = listOf(R.id.rsTitle, R.id.toolResultSummary, R.id.toolResultName),
            noSlivers = listOf(
                R.id.toolResultOpen, R.id.toolResultShare, R.id.toolResultMore
            ),
            launch = {
                Robolectric.buildActivity(ToolResultActivity::class.java, imageResult()).setup()
            },
            prepare = { activity ->
                await("the image preview") {
                    activity.findViewById<ImageView>(R.id.toolResultPreview)?.drawable != null
                }
                val where = activity.findViewById<android.widget.TextView>(R.id.toolResultName)
                assertTrue(
                    "an export-only image result never says it is saved: '${where.text}'",
                    where.text.toString().startsWith(
                        activity.getString(R.string.rs_not_saved_yet)
                    )
                )
            }
        )
        assertEquals("nine variants", 9, outcomes.size)
    }

    @Test(timeout = 240_000)
    fun `library selection bar is whole and clear of the disc at 320 and 360 dp`() {
        RenderMatrix.render(
            screen = "w5b-library-selection",
            primary = listOf(R.id.swSelDone),
            texts = listOf(R.id.swSelCount, R.id.swSelDone),
            launch = {
                // The real shell: the Scan disc and the nav bar are part of this window.
                Robolectric.buildActivity(ShellActivity::class.java).setup()
            },
            prepare = { activity ->
                forceLayout(activity)
                val list = activity.findViewById<ViewGroup>(R.id.swDocList)
                await("two library cards") { list.childCount >= 2 }
                forceLayout(activity)
                list.getChildAt(0).performLongClick()
                idle()
                await("the selection bar") {
                    activity.findViewById<View>(R.id.swSelectionBar)?.isShown == true
                }
                // The bar reveals itself at the viewport top; give that pass time to run.
                idle()
                forceLayout(activity)
            }
        )
    }

    @Test(timeout = 240_000)
    fun `pro offer is reachable above the lifted disc at font 2 point 0`() {
        val atFirstPaint = RenderMatrix.render(
            screen = "w5b-pro",
            primary = listOf(R.id.swProMore),
            texts = listOf(R.id.swProMore),
            launch = { Robolectric.buildActivity(ShellActivity::class.java).setup() },
            prepare = { activity -> (activity as ShellActivity).showPro(); idle() }
        )
        assertEquals("nine variants", 9, atFirstPaint.size)

        // The proof that the covered CTA is now scrollable clear: the two 2.0 legs,
        // captured at the bottom of their scroll range.
        val scrolled = RenderMatrix.render(
            screen = "w5b-pro-scrolled",
            variants = listOf(
                RenderMatrix.Variant(360, 800, 2f, false),
                RenderMatrix.Variant(360, 800, 2f, true)
            ),
            primary = listOf(R.id.swProMore),
            texts = listOf(R.id.swProMore),
            scrollToEnd = true,
            launch = { Robolectric.buildActivity(ShellActivity::class.java).setup() },
            prepare = { activity -> (activity as ShellActivity).showPro(); idle() }
        )
        assertEquals("two scrolled font-2.0 legs", 2, scrolled.size)
    }

    @Test(timeout = 240_000)
    fun `tools hub labels and the scan disc stay whole at 320 and 360 dp`() {
        RenderMatrix.render(
            screen = "w5b-tools-hub",
            primary = listOf(R.id.swNavScan),
            texts = listOf(
                R.id.swNavLibrary, R.id.swNavTools, R.id.swNavVault, R.id.swNavMe
            ),
            launch = { Robolectric.buildActivity(ShellActivity::class.java).setup() },
            prepare = { activity ->
                (activity as ShellActivity).showTab(ShellActivity.Tab.TOOLS)
                idle()
            }
        )
    }

    private fun forceLayout(activity: android.app.Activity) {
        val root = activity.window.decorView
        val dm = activity.resources.displayMetrics
        repeat(2) {
            root.measure(
                View.MeasureSpec.makeMeasureSpec(dm.widthPixels, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(dm.heightPixels, View.MeasureSpec.EXACTLY)
            )
            root.layout(0, 0, dm.widthPixels, dm.heightPixels)
            idle()
        }
    }
}
