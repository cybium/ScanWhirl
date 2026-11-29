package com.scanwhirl.app.ui.render

import android.app.Application
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.ui.result.ResultSpec
import com.scanwhirl.app.ui.shell.ShellActivity
import com.scanwhirl.app.ui.tools.ToolResultActivity
import com.scanwhirl.app.ui.tools.form.FormReadyActivity
import com.scanwhirl.app.util.ProGate
import kotlinx.coroutines.runBlocking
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
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * W5b on the shared, fail-closed [RenderMatrix]: the result screens (PDF and image), Library
 * with a selection, the empty Library, the Pro offer in both entitlement states and the shell
 * Tools hub, at 320 and 360 dp, font 1.0 and 2.0, light and dark, plus Hindi at both widths
 * and both sizes.
 *
 * Fixtures are representative: the PDF is a NEW copy of a different source page (so the receipt
 * says "original kept"), the image carries an Adjust intent, and both previews are real text
 * pages rather than a colour block.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi")
class W5bScreensRenderTest {

    private lateinit var app: Application
    private lateinit var repo: ScanRepository
    private lateinit var sourceDoc: String
    private lateinit var copyDoc: String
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
        sourceDoc = saveDocument("Fictional statement", "Statement")
        copyDoc = saveDocument("Fictional statement (2)", "Statement")
        imageFile = textPage("form photo", "Fictional form photo")
    }

    @After
    fun tearDown() {
        RuntimeEnvironment.setFontScale(1f)
        ProGate.setTestOverride(app, null)
        ProGate.setPro(app, true)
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

    /** A white page with real text, so the preview is a document, not a colour block. */
    private fun textPage(name: String, title: String): File {
        val bitmap = Bitmap.createBitmap(1000, 1414, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.WHITE)
        val canvas = Canvas(bitmap)
        val ink = Paint().apply {
            color = 0xFF13252A.toInt()
            isAntiAlias = true
        }
        ink.textSize = 54f
        ink.isFakeBoldText = true
        canvas.drawText(title, 90f, 200f, ink)
        ink.textSize = 34f
        ink.isFakeBoldText = false
        listOf(
            "Self-authored ScanWhirl fixture",
            "Page one of a fictional statement",
            "Amount 1,204.00  ·  Date 27 Nov 2026"
        ).forEachIndexed { index, line ->
            canvas.drawText(line, 90f, 300f + index * 62f, ink)
        }
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 92, out)
        bitmap.recycle()
        return File(app.cacheDir, "$name.jpg").apply { writeBytes(out.toByteArray()) }
    }

    private fun saveDocument(title: String, page: String): String = runBlocking {
        val pages = (1..3).map { index ->
            Uri.fromFile(textPage("${page.lowercase().replace(' ', '-')}-$index", title))
        }
        repo.saveScan(pages, null, title).id
    }

    private fun pdfResult(): Intent = ToolResultActivity.intent(
        app,
        ResultSpec(
            toolId = "compress",
            docIds = listOf(copyDoc),
            beforeBytes = 1_400_000L,
            targetBytes = 900_000L,
            receiptSourceId = sourceDoc,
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
            facts = ResultSpec.Facts(imageFile.length(), width = 1000, height = 1414),
            adjustIntent = Intent(app, FormReadyActivity::class.java).putExtra("render", "adjust"),
            outputIdentity = "w5b-render:image"
        )
    )

    private val resultActions = listOf(
        R.id.toolResultOpen, R.id.toolResultShare, R.id.toolResultMore
    )

    @Test(timeout = 600_000)
    fun `pdf result keeps its facts, one Share and a whole where-line at every look`() {
        val outcomes = RenderMatrix.render(
            screen = "w5b-result-pdf",
            primary = listOf(R.id.toolResultShare),
            actions = resultActions,
            occluders = listOf(R.id.rsBottomBar),
            minFilledPrimaries = 1,
            launch = {
                Robolectric.buildActivity(ToolResultActivity::class.java, pdfResult()).setup()
            },
            prepare = { activity ->
                await("the first PDF page") {
                    activity.findViewById<ImageView>(R.id.ccAfterImage)?.drawable != null
                }
            }
        )
        assertEquals("every standard variant", RenderMatrix.STANDARD.size, outcomes.size)
        for (outcome in outcomes) {
            assertEquals(
                "${outcome.variant.name} renders at its own width",
                outcome.variant.widthDp.toFloat(), outcome.widthPx / outcome.density, 0.01f
            )
        }
    }

    @Test(timeout = 600_000)
    fun `image result never claims saved and keeps Save to phone whole at every look`() {
        val outcomes = RenderMatrix.render(
            screen = "w5b-result-image",
            primaryTag = "result-primary",
            actions = resultActions,
            occluders = listOf(R.id.rsBottomBar),
            minFilledPrimaries = 1,
            launch = {
                Robolectric.buildActivity(ToolResultActivity::class.java, imageResult()).setup()
            },
            prepare = { activity ->
                await("the image preview") {
                    activity.findViewById<ImageView>(R.id.toolResultPreview)?.drawable != null
                }
                // S1 (round 5): a real output must be SHOWN, not just decoded — the host's
                // visibility used to be decided before the decode and stayed GONE.
                await("the proof host visible") {
                    activity.findViewById<View>(R.id.rsVisualHost)?.isShown == true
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
        assertEquals("every standard variant", RenderMatrix.STANDARD.size, outcomes.size)
    }

    @Test(timeout = 600_000)
    fun `result screens keep every action reachable after scrolling`() {
        RenderMatrix.render(
            screen = "w5b-result-pdf-scrolled",
            primary = listOf(R.id.toolResultShare),
            actions = resultActions,
            occluders = listOf(R.id.rsBottomBar),
            minFilledPrimaries = 1,
            scrollToEnd = true,
            launch = {
                Robolectric.buildActivity(ToolResultActivity::class.java, pdfResult()).setup()
            },
            prepare = { activity ->
                await("the PDF page") {
                    activity.findViewById<ImageView>(R.id.ccAfterImage)?.drawable != null
                }
            }
        )
        RenderMatrix.render(
            screen = "w5b-result-image-scrolled",
            primaryTag = "result-primary",
            actions = resultActions,
            occluders = listOf(R.id.rsBottomBar),
            minFilledPrimaries = 1,
            scrollToEnd = true,
            launch = {
                Robolectric.buildActivity(ToolResultActivity::class.java, imageResult()).setup()
            },
            prepare = { activity ->
                await("the image preview") {
                    activity.findViewById<ImageView>(R.id.toolResultPreview)?.drawable != null
                }
            }
        )
    }

    @Test(timeout = 600_000)
    fun `library selection bar is whole and clear of the disc at every look`() {
        RenderMatrix.render(
            screen = "w5b-library-selection",
            primary = listOf(R.id.swSelDone),
            actions = listOf(R.id.swSelDone, R.id.cbSelMore),
            occluders = listOf(R.id.swSelectionBar),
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
                idle()
                forceLayout(activity)
            }
        )
    }

    @Test(timeout = 600_000)
    fun `empty library keeps one filled action and no empty header at every look`() {
        File(app.filesDir, "documents").deleteRecursively()
        RenderMatrix.render(
            screen = "w5b-library-empty",
            primary = listOf(R.id.swEmptyScan),
            actions = listOf(R.id.swEmptyScan),
            minFilledPrimaries = 1,
            launch = { Robolectric.buildActivity(ShellActivity::class.java).setup() },
            prepare = { activity ->
                forceLayout(activity)
                await("the empty state") {
                    activity.findViewById<View>(R.id.swEmptyScan)?.isShown == true
                }
            }
        )
    }

    @Test(timeout = 600_000)
    fun `pro offer keeps its CTA whole and clear of the disc in both states`() {
        for ((screen, pro) in listOf("w5b-pro" to true, "w5b-pro-free" to false)) {
            RenderMatrix.render(
                screen = screen,
                // PR1: without a Play price there is no Get Pro surface; the page's only filled
                // action is the counted "All 15 Pro tools" row. Name it as the primary in both
                // states so the gate still checks the real CTA against the Scan disc.
                primary = listOf(R.id.swProMore),
                actions = listOf(R.id.swProMore),
                // The offer page paints the CTA link and (when free) the Unlock action; both
                // are intentional, so this screen allows at most those two. The result screens
                // keep the strict one-filled-primary contract.
                minFilledPrimaries = 0,
                maxFilledPrimaries = 2,
                launch = { Robolectric.buildActivity(ShellActivity::class.java).setup() },
                prepare = { activity ->
                    ProGate.setPro(app, pro)
                    ProGate.setTestOverride(app, if (pro) null else false)
                    (activity as ShellActivity).showPro()
                    idle()
                }
            )
        }
        ProGate.setPro(app, true)
        ProGate.setTestOverride(app, null)
    }

    @Test(timeout = 600_000)
    fun `tools hub keeps its labels and the scan disc whole at every look`() {
        RenderMatrix.render(
            screen = "w5b-tools-hub",
            primary = listOf(R.id.swNavScan),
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

    @Test(timeout = 600_000)
    fun `library control band is whole at every look`() {
        // The normal library with documents: the All folders / Newest / count band visible
        // (the selection render hides it). 320 dp Hindi 130 % is the cell that wrapped.
        RenderMatrix.render(
            screen = "w5b-library",
            primary = listOf(R.id.swHomeSearch),
            launch = { Robolectric.buildActivity(ShellActivity::class.java).setup() },
            prepare = { activity ->
                forceLayout(activity)
                val list = activity.findViewById<ViewGroup>(R.id.swDocList)
                await("two library cards") { list.childCount >= 2 }
                forceLayout(activity)
            }
        )
    }

}
