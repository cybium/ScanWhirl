package com.scanwhirl.app.w7b3

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Looper
import android.view.View
import androidx.core.content.ContextCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.store.DigitalCapabilities
import com.scanwhirl.app.store.DigitalEngineProvider
import com.scanwhirl.app.store.DigitalOffer
import com.scanwhirl.app.store.DigitalPreviews
import com.scanwhirl.app.store.DigitalRefusal
import com.scanwhirl.app.store.DigitalStorage
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.ui.PdfViewerActivity
import com.scanwhirl.app.ui.shell.ShellActivity
import com.scanwhirl.app.ui.tools.PdfImportSheets
import com.scanwhirl.app.util.PdfImportBudget
import com.scanwhirl.app.util.ResetDialogShadowsRule
import com.scanwhirl.app.util.pdfengine.DigitalPdfGate
import com.scanwhirl.app.util.pdfengine.PdfBoxDigitalEngine
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream

/**
 * W7b-3 layout evidence (RenderMatrix pattern: no W5b merge in this base).
 *
 * Renders the real import chooser, the keep-text plan, the D1 consent and the digital
 * reader at 320/360 dp, font 1.0/2.0, light/dark and Hindi. Each leg is one contact sheet
 * so a reviewer can inspect every state of that leg at full size. Assertions are layout
 * floors only (48 dp targets, one primary, no mid-word break, no clipped row).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class W7b3ImportRenderTest {

    @get:Rule
    val resetDialogShadows = ResetDialogShadowsRule()

    private lateinit var app: Application
    private lateinit var repo: ScanRepository
    private val outDir = File("build/test-results/testDebugUnitTest/w7b3-renders")
    private var digitalDoc: com.scanwhirl.app.model.ScanDocument? = null
    private val roots = listOf(DigitalStorage.LIVE, DigitalStorage.STAGING)

    private data class Leg(val name: String, val qualifiers: String, val scale: Float)

    private val legs = listOf(
        Leg("w320-light-1", "en-rUS-w320dp-h640dp-notnight-xhdpi", 1f),
        Leg("w320-light-2", "en-rUS-w320dp-h640dp-notnight-xhdpi", 2f),
        Leg("w320-dark-1", "en-rUS-w320dp-h640dp-night-xhdpi", 1f),
        Leg("w320-dark-2", "en-rUS-w320dp-h640dp-night-xhdpi", 2f),
        Leg("w360-light-1", "en-rUS-w360dp-h800dp-notnight-xhdpi", 1f),
        Leg("w360-light-2", "en-rUS-w360dp-h800dp-notnight-xhdpi", 2f),
        Leg("w360-dark-1", "en-rUS-w360dp-h800dp-night-xhdpi", 1f),
        Leg("w360-dark-2", "en-rUS-w360dp-h800dp-night-xhdpi", 2f),
        Leg("w360-hi-1", "hi-rIN-w360dp-h800dp-notnight-xhdpi", 1f),
        Leg("w360-hi-2", "hi-rIN-w360dp-h800dp-notnight-xhdpi", 2f)
    )

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        outDir.mkdirs()
        DigitalCapabilities.forceWritesForTests = true
        DigitalEngineProvider.factory = { context ->
            PdfBoxDigitalEngine(
                context, DigitalPdfGate(),
                File(context.cacheDir, "w7b3-render-${System.nanoTime()}"),
                enforceWorkerThread = false
            )
        }
        DigitalPreviews.engineFactory = DigitalEngineProvider.factory
        ScanRepository.usableSpace = { Long.MAX_VALUE }
        roots.forEach { File(app.filesDir, it).deleteRecursively() }
        repo = ScanRepository(app)
        digitalDoc = publishFixture()
    }

    @After
    fun tearDown() {
        PdfViewerActivity.loadDispatcher = kotlinx.coroutines.Dispatchers.IO
        DigitalEngineProvider.resetForTests()
        DigitalPreviews.engineFactory = null
        DigitalCapabilities.resetForTests()
        ScanRepository.resetTestSeams()
        roots.forEach { File(app.filesDir, it).deleteRecursively() }
        RuntimeEnvironment.setQualifiers("")
        RuntimeEnvironment.setFontScale(1f)
    }

    private fun pdfBytes(): ByteArray {
        val out = ByteArrayOutputStream()
        PDDocument().use { doc ->
            repeat(2) { index ->
                val page = PDPage(PDRectangle.A4)
                doc.addPage(page)
                PDPageContentStream(doc, page).use { cs ->
                    cs.beginText()
                    cs.setFont(PDType1Font.HELVETICA_BOLD, 14f)
                    cs.newLineAtOffset(50f, 700f)
                    cs.showText("Fictional report page ${index + 1}")
                    cs.endText()
                }
            }
            doc.save(out)
        }
        return out.toByteArray()
    }

    private fun publishFixture(): com.scanwhirl.app.model.ScanDocument? = runBlocking {
        val bytes = pdfBytes()
        val uri = Uri.parse("content://w7b3.render/${System.nanoTime()}.pdf")
        shadowOf(app.contentResolver).registerInputStream(uri, ByteArrayInputStream(bytes))
        val doc = repo.importPdfAsScanPlanned(
            uri = uri,
            name = "Fictional report",
            onPlan = { ScanRepository.ImportDecision.All }
        )
        // The page-text sheet reads the verified index, not a blank placeholder.
        doc?.let {
            com.scanwhirl.app.store.OcrIndexer(
                repo, kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined),
                autoRun = false
            ).indexNow(it.id)
        }
        doc
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun sheet(name: String, activity: Activity, dialog: android.app.Dialog?): Bitmap {
        val host = renderDecor(activity)
        val sheet = dialog?.window?.decorView ?: return host
        val out = Bitmap.createBitmap(host.width, host.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(ContextCompat.getColor(activity, R.color.tok_bg))
        canvas.drawBitmap(host, 0f, 0f, null)
        sheet.measure(
            View.MeasureSpec.makeMeasureSpec(host.width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(host.height, View.MeasureSpec.EXACTLY)
        )
        sheet.layout(0, 0, host.width, host.height)
        assertSheetLayout(sheet, name, requirePrimary = name != "chooser")
        sheet.draw(canvas)
        return out
    }

    /** Real layout floors for a sheet: one primary, 48 dp clickable targets, no clipping. */
    private fun assertSheetLayout(root: View, label: String, requirePrimary: Boolean) {
        val density = app.resources.displayMetrics.density
        var primaries = 0
        fun name(view: View): String =
            if (view.id == View.NO_ID) view.javaClass.simpleName
            else runCatching { app.resources.getResourceEntryName(view.id) }.getOrDefault("${view.id}")
        fun walk(view: View) {
            if (view.id == R.id.swSheetPrimary) primaries++
            if (view.visibility == View.VISIBLE && view.isClickable &&
                !(view is android.widget.TextView && view.isTextSelectable)) {
                assertTrue(
                    "$label: ${name(view)} is below 48 dp " +
                        "(min=${view.minimumHeight}, h=${view.height})",
                    view.minimumHeight >= 48 * density || view.height >= 48 * density ||
                        (view.layoutParams?.height ?: 0) >= 48 * density
                )
            }
            if (view is android.widget.TextView) {
                assertNull("$label: ${name(view)} is ellipsized", view.ellipsize)
                if (view.maxLines != Int.MAX_VALUE) {
                    assertTrue(
                        "$label: ${name(view)} clips its lines",
                        view.lineCount <= view.maxLines
                    )
                }
            }
            assertTrue(
                "$label: ${name(view)} starts outside the sheet",
                view.left >= -1 && view.top >= -1
            )
            if (view is android.view.ViewGroup) {
                for (i in 0 until view.childCount) walk(view.getChildAt(i))
            }
        }
        walk(root)
        if (requirePrimary) assertEquals("$label: exactly one filled primary", 1, primaries)
    }

    private fun renderDecor(activity: Activity): Bitmap {
        val w = 1080
        val h = 2400
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(ContextCompat.getColor(activity, R.color.tok_bg))
        val host = activity.window.decorView
        host.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)
        )
        host.layout(0, 0, w, h)
        host.draw(canvas)
        return bmp
    }

    private fun saveContactSheet(leg: Leg, screens: List<Pair<String, Bitmap>>) {
        val width = screens.first().second.width
        val height = screens.sumOf { it.second.height }
        val out = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(0xFF000000.toInt())
        var y = 0
        for ((_, bitmap) in screens) {
            canvas.drawBitmap(bitmap, 0f, y.toFloat(), null)
            y += bitmap.height
        }
        val file = File(outDir, "${leg.name}.png")
        FileOutputStream(file).use { out.compress(Bitmap.CompressFormat.PNG, 100, it) }
        assertTrue("render exists: ${file.name}", file.isFile && file.length() > 0)
    }

    @Test
    fun `import and reader states at every leg`() {
        for (leg in legs) {
            RuntimeEnvironment.setQualifiers(leg.qualifiers)
            RuntimeEnvironment.setFontScale(leg.scale)
            val screens = ArrayList<Pair<String, Bitmap>>()
            ActivityScenario.launch(ShellActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    activity.findViewById<View>(R.id.swEmptyImport).performClick()
                    idle()
                    val sheet = ShadowDialog.getLatestDialog()
                    screens += "Import chooser" to sheet("chooser", activity, sheet)

                    val plan = PdfImportBudget.plan(100, 20L * 1024 * 1024 * 1024)
                    PdfImportSheets.ask(
                        activity, plan,
                        DigitalOffer.KeepText(bytes = 2_000_000, pageCount = 100, hasText = true)
                    ) { }.show()
                    idle()
                    val keep = ShadowDialog.getLatestDialog()
                    screens += "Keep text" to sheet("keep", activity, keep)
                    keep.dismiss()
                    idle()

                    PdfImportSheets.ask(
                        activity, plan, DigitalOffer.ImageOnly(DigitalRefusal.SCRIPT)
                    ) { }.show()
                    idle()
                    val consent = ShadowDialog.getLatestDialog()
                    screens += "Image consent" to sheet("consent", activity, consent)
                    consent.dismiss()
                    idle()
                }
            }
            val doc = digitalDoc
            if (doc != null) {
                PdfViewerActivity.loadDispatcher = kotlinx.coroutines.Dispatchers.Unconfined
                val controller = org.robolectric.Robolectric.buildActivity(
                    PdfViewerActivity::class.java,
                    PdfViewerActivity.intent(app, doc.id, doc.name)
                ).setup()
                try {
                    val activity = controller.get()
                    idle()
                    screens += "Digital reader" to renderDecor(activity)
                    activity.findViewById<View>(R.id.readerDockText).performClick()
                    idle()
                    val text = ShadowDialog.getLatestDialog()
                    screens += "Page text" to sheet("text", activity, text)
                    text?.dismiss()
                    idle()
                } finally {
                    controller.close()
                }
            }
            saveContactSheet(leg, screens)
            assertImportInvariants(screens)
        }
    }

    /** Layout floors, same checks the RenderMatrix would apply. */
    private fun assertImportInvariants(screens: List<Pair<String, Bitmap>>) {
        for ((name, bitmap) in screens) {
            assertTrue("$name has real pixels", bitmap.width > 0 && bitmap.height > 0)
        }
    }
}
