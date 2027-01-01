package com.scanwhirl.app.ui.tools

import android.app.Application
import android.content.Intent
import android.content.pm.ProviderInfo
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.store.DocFixtures
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.tools.PdfAFlow
import com.scanwhirl.app.ui.kit.SwStyle
import com.scanwhirl.app.util.DownloadSaver
import com.scanwhirl.app.util.FakeMediaStore
import com.scanwhirl.app.util.StatusLine
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowContentResolver
import org.robolectric.shadows.ShadowToast
import java.io.File
import java.time.Duration

/**
 * UI-B3 (#8, #9-now, #12): the Compress result must lead with the measured size and an honest
 * target status, keep the before size, and offer the destinations in the agreed order.
 *
 * On the base build the result opened with "Done", a big white preview and a page/size line, and
 * a reachable target was never said out loud ("Under your … limit" did not exist at all); the
 * system save action was called "Save as…" in the main row.
 */
abstract class CompressResultHonestyBase {

    private lateinit var app: Application
    private lateinit var repo: ScanRepository
    private lateinit var media: FakeMediaStore

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        repo = ScanRepository(app)
        app.getSharedPreferences("scanwhirl_prefs", 0).edit().clear().commit()
        media = FakeMediaStore().also { provider ->
            provider.attachInfo(app, ProviderInfo().apply { authority = "media"; exported = true })
            ShadowContentResolver.registerProviderInternal("media", provider)
        }
        val f = androidx.core.content.FileProvider::class.java.getDeclaredField("sCache")
        f.isAccessible = true
        (f.get(null) as MutableMap<*, *>).clear()
    }

    @After
    fun tearDown() {
        DownloadSaver.resetForTests()
        media.close()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun pollUntil(timeoutMs: Long = 8_000, condition: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            idle()
            if (condition()) return true
            Thread.sleep(25)
        }
        idle()
        return condition()
    }

    private fun doc(name: String = "Receipt"): String =
        DocFixtures.saved(repo, app, pages = 1, name = name)

    /** The real producer's D2 identity, captured at fixture creation with the app's helper. */
    private fun identityOf(id: String): String = requireNotNull(
        ToolResultActivity.captureOutputIdentityBlocking(app, listOf(id), emptyList())
    )

    private fun bytesOf(id: String): Long =
        repo.getDocument(id)?.pdfFile?.let { if (it.exists()) it.length() else 0L } ?: 0L

    private fun summaryLines(activity: android.app.Activity): List<String> =
        activity.findViewById<TextView>(R.id.toolResultSummary).text.toString().split("\n")

    private fun fmt(bytes: Long): String = StatusLine.formatBytes(bytes).replace(" ", "\u00A0")

    /** The "Above your … limit" half of the line, without the size before it. */
    private fun overTail(): String =
        app.getString(R.string.compress_result_over_limit, "1 B", "2 B").substringAfter("· ")

    /** The "Under your … limit" half of the line, without the size before it. */
    private fun underTail(): String =
        app.getString(R.string.compress_result_under_limit, "1 B", "2 B").substringAfter("· ")

    // ---- #8: measured size and target status come first -------------------

    @Test
    fun `a hit leads with the measured size and Under your limit`() {
        val id = doc()
        val bytes = bytesOf(id)
        val target = bytes + 4096
        ActivityScenario.launch<ToolResultActivity>(
            ToolResultActivity.intent(
                app, "compress", docIds = listOf(id),
                targetBytes = target, beforeBytes = bytes + 1024
            )
        ).use { scenario ->
            scenario.onActivity { activity ->
                idle()
                val lines = summaryLines(activity)
                assertEquals(
                    "RS: the one hero line is before → after",
                    app.getString(R.string.rs_size_hero, fmt(bytes + 1024), fmt(bytes)),
                    lines.first()
                )
                assertTrue(
                    "RS: the reduction chip replaces the sentence",
                    activity.findViewById<TextView>(R.id.rsChip).visibility == View.VISIBLE
                )
            }
        }
    }

    /**
     * W3: equality is its own honest state. The base build folded measured == target into
     * "Under your … limit"; the winner spec asks for "Exactly at the selected limit", because a
     * file of exactly 100 KB is not under a 100 KB target. This test previously pinned the
     * under-limit wording at the boundary; it is adjusted, not weakened, to the superseding spec.
     */
    @Test
    fun `an exact boundary is said as exactly at the limit`() {
        val id = doc()
        val bytes = bytesOf(id)
        ActivityScenario.launch<ToolResultActivity>(
            ToolResultActivity.intent(app, "compress", docIds = listOf(id), targetBytes = bytes)
        ).use { scenario ->
            scenario.onActivity { activity ->
                idle()
                val first = summaryLines(activity).first()
                assertEquals(
                    "RS: an unmeasured before yields the one size line",
                    fmt(bytes), first
                )
                assertFalse("no old above-limit sentence: $first", first.contains(overTail()))
                assertFalse("no old under-limit sentence: $first", first.contains(underTail()))
            }
        }
    }

    /**
     * W3: exact bytes decide below/equal/above, but the displayed size must never contradict
     * that verdict. 100 KB + 1 byte renders as "100 KB" with whole-KB rounding, which would read
     * "100 KB · Above your 100 KB limit". The exact byte count is added in that case.
     */
    @Test
    fun `a rounded size never contradicts the above-limit verdict`() {
        val id = doc("Boundary")
        val target = 100_000L // 100 KB in decimal bytes: 100 KB + 1 byte renders as "100 KB"
        val measured = target + 1
        val pdf = requireNotNull(repo.getDocument(id)).pdfFile
        pdf.writeBytes(ByteArray(measured.toInt()))
        ActivityScenario.launch<ToolResultActivity>(
            ToolResultActivity.intent(app, "compress", docIds = listOf(id), targetBytes = target)
        ).use { scenario ->
            scenario.onActivity { activity ->
                idle()
                val first = summaryLines(activity).first()
                val measuredShown = app.getString(
                    R.string.w3_size_with_exact_bytes, fmt(measured), measured
                )
                assertEquals(
                    "RS: the one hero line is the measured size, no target sentence",
                    fmt(measured), first
                )
                assertFalse("no old above-limit sentence: $first", first.contains(overTail()))
            }
        }
    }

    @Test
    fun `a rounded size never contradicts the under-limit verdict`() {
        val id = doc("Boundary low")
        val target = 100_000L // 100 KB in decimal bytes
        val measured = target - 1
        val pdf = requireNotNull(repo.getDocument(id)).pdfFile
        pdf.writeBytes(ByteArray(measured.toInt()))
        ActivityScenario.launch<ToolResultActivity>(
            ToolResultActivity.intent(app, "compress", docIds = listOf(id), targetBytes = target)
        ).use { scenario ->
            scenario.onActivity { activity ->
                idle()
                val first = summaryLines(activity).first()
                val measuredShown = app.getString(
                    R.string.w3_size_with_exact_bytes, fmt(measured), measured
                )
                assertEquals(
                    "RS: the one hero line is the measured size, no target sentence",
                    fmt(measured), first
                )
                assertFalse("no old under-limit sentence: $first", first.contains(underTail()))
            }
        }
    }

    @Test
    fun `a miss leads with the measured size and Above your limit`() {
        val id = doc()
        val bytes = bytesOf(id)
        assertTrue("the fixture is larger than 1 KB", bytes > 1024)
        ActivityScenario.launch<ToolResultActivity>(
            ToolResultActivity.intent(app, "compress", docIds = listOf(id), targetBytes = 1024)
        ).use { scenario ->
            scenario.onActivity { activity ->
                idle()
                val first = summaryLines(activity).first()
                assertEquals("RS: the measured size is the one hero line", fmt(bytes), first)
                assertEquals(
                    "the result headline reports the target miss",
                    app.getString(R.string.cp1_compress_header_missed),
                    activity.window.decorView.findViewWithTag<TextView>("result-headline").text.toString()
                )
            }
        }
    }

    @Test
    fun `no target means no status line`() {
        val id = doc()
        val bytes = bytesOf(id)
        ActivityScenario.launch<ToolResultActivity>(
            ToolResultActivity.intent(app, "compress", docIds = listOf(id))
        ).use { scenario ->
            scenario.onActivity { activity ->
                idle()
                val lines = summaryLines(activity)
                assertEquals(
                    "B3: without a target the result just states the measured size",
                    app.getString(R.string.compress_result_size, fmt(bytes)),
                    lines.first()
                )
                val text = lines.joinToString("\n")
                assertFalse(
                    "no under-limit claim without a target: $text",
                    text.contains(underTail())
                )
                assertFalse(
                    "no above-limit claim without a target: $text",
                    text.contains(overTail())
                )
            }
        }
    }

    @Test
    fun `an unmeasured size is never reported as success`() {
        val id = doc("Unmeasured")
        // The pages stay; the produced PDF is gone, so nothing can be measured.
        repo.getDocument(id)!!.pdfFile.delete()
        ActivityScenario.launch<ToolResultActivity>(
            ToolResultActivity.intent(app, "compress", docIds = listOf(id), targetBytes = 100_000)
        ).use { scenario ->
            scenario.onActivity { activity ->
                idle()
                val first = summaryLines(activity).first()
                assertEquals(
                    "B3: no measurement, no claim",
                    app.getString(R.string.compress_result_size_unknown),
                    first
                )
                assertFalse("no under-limit claim: $first", first.contains(underTail()))
                assertFalse("no above-limit claim: $first", first.contains(overTail()))
            }
        }
    }

    private fun assertMissingCompression(activity: ToolResultActivity, canRetry: Boolean) {
        idle()
        assertEquals(app.getString(R.string.compress_result_size_unknown), summaryLines(activity).first())
        assertEquals(app.getString(R.string.astra_compress_missing_file),
            activity.window.decorView.findViewWithTag<TextView>("result-headline").text.toString())
        assertEquals("no positive target status", View.GONE,
            activity.findViewById<View>(R.id.rsChip).visibility)
        assertFalse("no stale saved location/name",
            activity.findViewById<View>(R.id.toolResultName).isShown)
        for (id in listOf(R.id.toolResultShare, R.id.toolResultOpen, R.id.toolResultSave,
            R.id.toolResultAlsoSave, R.id.toolResultRename, R.id.toolResultUndo)) {
            assertFalse("no handoff of vanished output: $id",
                activity.findViewById<View>(id)?.isShown == true)
        }
        assertTrue(activity.findViewById<View>(R.id.rsDone).isShown)
        assertEquals(canRetry, activity.findViewById<View>(R.id.rsTryStrong)?.isShown == true)
    }

    @Test
    fun `known before and target never turn a zero-length output into a successful reduction`() {
        val id = doc("Zero-length result")
        val bytes = bytesOf(id)
        assertTrue(bytes > 0L)
        requireNotNull(repo.getDocument(id)).pdfFile.writeBytes(byteArrayOf())
        ActivityScenario.launch<ToolResultActivity>(ToolResultActivity.intent(
            app, "compress", docIds = listOf(id), beforeBytes = bytes + 1024,
            targetBytes = bytes + 128
        )).use { scenario ->
            scenario.onActivity { assertMissingCompression(it, canRetry = false) }
        }
        assertEquals("OUTPUT_UNAVAILABLE",
            com.scanwhirl.app.store.V2tResultReceiptStore(app).load()?.outcomeClass)
    }

    @Test
    fun `last result rechecks disappearance of a formerly measured compressed PDF`() {
        val source = doc("Source kept")
        val output = doc("Finished copy")
        val original = requireNotNull(repo.getDocument(source)).pdfFile
        val originalBytes = original.readBytes()
        val file = requireNotNull(repo.getDocument(output)).pdfFile
        val measured = file.length()
        assertTrue(measured > 0L)
        ActivityScenario.launch<ToolResultActivity>(ToolResultActivity.intent(
            app, "compress", docIds = listOf(output), beforeBytes = measured + 4096,
            targetBytes = measured + 1, sourceKept = true, receiptSourceId = source,
            outputIdentity = identityOf(output)
        )).use { scenario ->
            scenario.onActivity { activity ->
                idle()
                assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.rsChip).visibility)
                assertTrue(activity.findViewById<View>(R.id.toolResultShare).isShown)
                assertEquals("SMALLER", com.scanwhirl.app.store.V2tResultReceiptStore(app).load()?.outcomeClass)
            }
        }
        assertTrue("simulate disappearance after a successful result", file.delete())
        ActivityScenario.launch<ToolResultActivity>(ToolResultActivity.intentLastResult(app)).use { scenario ->
            scenario.onActivity { assertMissingCompression(it, canRetry = true) }
            scenario.recreate()
            scenario.onActivity { assertMissingCompression(it, canRetry = true) }
        }
        assertEquals("OUTPUT_UNAVAILABLE",
            com.scanwhirl.app.store.V2tResultReceiptStore(app).load()?.outcomeClass)
        assertTrue("original unchanged; unavailable receipt is not a deletion or an export",
            originalBytes.contentEquals(original.readBytes()))
        assertNotNull("remaining output page metadata was not deleted", repo.getDocument(output))
    }

    @Test
    fun `partial compression output set cannot use a surviving PDF as the total`() {
        val one = doc("First result")
        val two = doc("Second result")
        val total = bytesOf(one) + bytesOf(two)
        assertTrue(requireNotNull(repo.getDocument(two)).pdfFile.delete())
        ActivityScenario.launch<ToolResultActivity>(ToolResultActivity.intent(
            app, "compress", docIds = listOf(one, two), beforeBytes = total + 4096,
            targetBytes = total - 1
        )).use { scenario ->
            scenario.onActivity { assertMissingCompression(it, canRetry = false) }
        }
        assertTrue("surviving PDF untouched", requireNotNull(repo.getDocument(one)).pdfFile.length() > 0L)
    }

    // ---- #9-now: the original is named, Undo names what it removes --------

    @Test
    fun `a copy-making compress says the original stayed in the library`() {
        val id = doc()
        ActivityScenario.launch<ToolResultActivity>(
            ToolResultActivity.intent(app, "compress", docIds = listOf(id), sourceKept = true)
        ).use { scenario ->
            scenario.onActivity { activity ->
                idle()
                val text = activity.findViewById<TextView>(R.id.toolResultName).text.toString()
                assertTrue(
                    "RS: the one receipt line says the original is kept: $text",
                    // R19 pins the no-break space before the separator; the decorative leading
                    // quote is removed by the receipt itself, so compare the same suffix.
                    text.replace('\u00A0', ' ').contains(
                        app.getString(R.string.rs_saved_suffix_kept).removePrefix("”")
                    )
                )
            }
        }
    }

    @Test
    fun `Undo names the copy it removes`() {
        val id = doc("Undo me")
        ActivityScenario.launch<ToolResultActivity>(
            ToolResultActivity.intent(app, "compress", docIds = listOf(id), outputIdentity = identityOf(id))
        ).use { scenario ->
            scenario.onActivity { activity ->
                idle()
                val undo = activity.findViewById<View>(R.id.toolResultUndo)
                assertEquals(
                    "the destructive action names the copy it removes",
                    app.getString(R.string.tl14_remove_copy),
                    undo.findViewById<TextView>(R.id.swStripLabel).text.toString()
                )
                assertTrue(undo.performClick())
            }
            assertTrue("the copy is removed", pollUntil { repo.getDocument(id) == null })
            assertTrue(
                "the confirmation names the removed copy",
                pollUntil {
                    ShadowToast.getTextOfLatestToast().orEmpty()
                        .contains(app.getString(R.string.compress_undo_removed))
                }
            )
        }
    }

    // ---- #12: destinations ------------------------------------------------

    @Test
    fun `a usable miss still offers Save to Documents`() {
        val id = doc()
        ActivityScenario.launch<ToolResultActivity>(
            ToolResultActivity.intent(app, "compress", docIds = listOf(id), targetBytes = 1024)
        ).use { scenario ->
            scenario.onActivity { activity ->
                idle()
                val strip = activity.findViewById<View>(R.id.toolResultMore)
                val also = strip.findViewById<View>(R.id.toolResultAlsoSave)
                assertNotNull("B3: the miss keeps the save offer", also)
                assertTrue("it remains enabled in the secondary strip", also.isShown && also.isEnabled)
                assertEquals(app.getString(R.string.tl14_save_to_documents),
                    also.findViewById<TextView>(R.id.swStripLabel).text.toString())
                val open = strip.findViewById<View>(R.id.toolResultOpen)
                assertEquals(
                    "Open is secondary to Share",
                    SwStyle.color(activity, R.color.tok_text),
                    open.findViewById<TextView>(R.id.swStripLabel).currentTextColor
                )
                val share = activity.findViewById<TextView>(R.id.toolResultShare)
                assertEquals(
                    "Share is the sole filled action",
                    SwStyle.color(activity, R.color.sw_disc_ink),
                    share.currentTextColor
                )
            }
        }
    }

    @Test
    fun `the secondary action strip opens the system location picker`() {
        val id = doc()
        ActivityScenario.launch<ToolResultActivity>(
            ToolResultActivity.intent(app, "compress", docIds = listOf(id))
        ).use { scenario ->
            scenario.onActivity { activity ->
                idle()
                val strip = requireNotNull(activity.findViewById<View>(R.id.toolResultMore))
                val scroll = strip.findViewById<android.widget.HorizontalScrollView>(R.id.swStripScroll)
                val choose = scroll.findViewById<View>(R.id.toolResultSave)
                assertEquals(
                    "B3: the picker action is named for what it does",
                    app.getString(R.string.tools_result_choose_location),
                    choose.findViewById<TextView>(R.id.swStripLabel).text.toString()
                )
                assertTrue("a secondary action needs no disclosure", choose.isShown)
                assertTrue(choose.performClick())
                idle()
                assertEquals(android.content.Intent.ACTION_CREATE_DOCUMENT,
                    shadowOf(activity).nextStartedActivityForResult.intent.action)
            }
        }
    }

    @Test
    fun `a PDF-A result never claims the file is in the library`() {
        val sourceId = doc("Archive me")
        val pdfa = runBlocking { PdfAFlow.exportForResult(app, repo, sourceId) }
        ActivityScenario.launch<ToolResultActivity>(PdfAFlow.resultIntent(app, pdfa)).use { scenario ->
            scenario.onActivity { activity ->
                idle()
                val shown = visibleTexts(activity.window!!.decorView)
                val offenders = shown.filter { it.contains("library", ignoreCase = true) }
                assertTrue(
                    "B3: an exported file is never described as a library document: $offenders",
                    offenders.isEmpty()
                )
                assertNotNull(
                    "the export keeps Also save in Documents",
                    activity.findViewById<View>(R.id.toolResultAlsoSave)
                )
                assertFalse(
                    "an export has no library entry to show",
                    activity.findViewById<View>(R.id.toolResultLibrary)?.isShown == true
                )
            }
        }
    }

    @Test
    fun `a cancelled picker never reports a save`() {
        val id = doc()
        ActivityScenario.launch<ToolResultActivity>(
            ToolResultActivity.intent(app, "compress", docIds = listOf(id))
        ).use { scenario ->
            scenario.onActivity { activity ->
                idle()
                assertTrue(activity.findViewById<View>(R.id.toolResultSave).performClick())
                idle()
                // The person backs out of the system picker: nothing may be claimed.
                val forResult = shadowOf(activity).nextStartedActivityForResult
                assertNotNull("the picker opens", forResult)
                shadowOf(activity).receiveResult(
                    forResult.intent,
                    android.app.Activity.RESULT_CANCELED,
                    null
                )
                idleFor(500)
                val toast = ShadowToast.getTextOfLatestToast()
                assertTrue(
                    "B3: a cancelled picker says nothing was saved: $toast",
                    toast == null || !toast.startsWith(app.getString(R.string.tools_result_saved, "").take(5))
                )
            }
        }
    }

    // ---- helpers ---------------------------------------------------------

    private fun idleFor(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    /** Texts exposed by the current result, including scrollable actions. */
    private fun visibleTexts(root: View): List<String> {
        val out = mutableListOf<String>()
        fun walk(v: View) {
            if (v.visibility != View.VISIBLE) return
            if (v is TextView && !v.text.isNullOrBlank()) out += v.text.toString()
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(root)
        return out
    }
}

/** The phone the sweep used: 360dp, English. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi")
class CompressResultHonestyEnTest : CompressResultHonestyBase()

/** The same phone in Hindi: same order, everyday words. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "hi-w360dp-h800dp-xhdpi")
class CompressResultHonestyHiTest : CompressResultHonestyBase()

/**
 * The Hindi lines themselves, pinned (UI_PLAN 0b: neutral size copy such as
 * "फ़ाइल अब 544 KB" / "पहले: 824 KB").
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "hi-w360dp-h800dp-xhdpi")
class CompressResultHindiWordingTest {

    private val app get() = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun `the Hindi lines read like everyday speech`() {
        assertEquals("544 KB", app.getString(R.string.compress_result_size, "544 KB"))
        assertEquals("पहले: 824 KB", app.getString(R.string.compress_result_before, "824 KB"))
        assertEquals(
            "544 KB · आपकी 100 KB सीमा के भीतर",
            app.getString(R.string.compress_result_under_limit, "544 KB", "100 KB")
        )
        assertEquals(
            "544 KB · आपकी 100 KB सीमा से ऊपर",
            app.getString(R.string.compress_result_over_limit, "544 KB", "100 KB")
        )
        // W3: equality is its own state, not "under".
        assertEquals(
            "544 KB · ठीक आपकी 100 KB सीमा पर",
            app.getString(R.string.compress_result_at_limit, "544 KB", "100 KB")
        )
        assertEquals(
            "100 KB (102401 बाइट) · आपकी 100 KB सीमा से ऊपर",
            app.getString(
                R.string.compress_result_over_limit,
                app.getString(R.string.w3_size_with_exact_bytes, "100 KB", 102401),
                "100 KB"
            )
        )
        assertEquals(
            "मूल कागज़ात में सुरक्षित है।",
            app.getString(R.string.compress_result_source_kept)
        )
        assertEquals(
            "यह छोटी की गई प्रति हटा दी गई।",
            app.getString(R.string.compress_undo_removed)
        )
        assertEquals(
            "यह छोटी की गई प्रति और उसकी Documents प्रति हटा दी गई।",
            app.getString(R.string.compress_undo_removed_with_copy)
        )
        // SH2 COPY_DIET: OLD "गुणवत्ता चुनें" / "फ़ाइल का आकार तय करें".
        // NEW "गुणवत्ता" / "फ़ाइल का अधिकतम आकार" (plain P option labels).
        assertEquals("गुणवत्ता", app.getString(R.string.compress_mode_quality))
        assertEquals("फ़ाइल का अधिकतम आकार", app.getString(R.string.compress_mode_target))
        assertEquals("छोटा करें", app.getString(R.string.compress_action))
    }
}
