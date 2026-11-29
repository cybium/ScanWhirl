package com.scanwhirl.app.ui.tools

import android.app.Application
import android.content.Intent
import android.os.Looper
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.store.DocFixtures
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.store.V2tResultReceiptStore
import com.scanwhirl.app.util.StatusLine
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * J2 — each test is named for the user harm it prevents, not for a round or a model.
 * The five harms here are the ones the approved spec calls out for Compress.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi")
class J2CompressHarmTest {

    private lateinit var app: Application
    private lateinit var repo: ScanRepository

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        repo = ScanRepository(app)
        app.getSharedPreferences("scanwhirl_prefs", 0).edit().clear().commit()
        ToolSetupActivity.compressBeforeRunForTest = null
        ToolSetupActivity.compressEstimateObserverForTest = null
        ToolSetupActivity.compressEstimateSamplePagesForTest = 0
        ToolSetupActivity.compressEstimateRecompressionsForTest = 0
    }

    @After
    fun tearDown() {
        ToolSetupActivity.compressBeforeRunForTest = null
        ToolSetupActivity.compressEstimateObserverForTest = null
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun pollUntil(timeoutMs: Long = 10_000, condition: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            idle()
            if (condition()) return true
            Thread.sleep(20)
        }
        idle()
        return condition()
    }

    private fun ready(scenario: ActivityScenario<ToolSetupActivity>, block: (ToolSetupActivity) -> Unit) {
        scenario.onActivity { activity ->
            assertTrue(
                "the library is listed before Compress is usable",
                pollUntil { activity.findViewById<View>(R.id.toolSetupDocName)?.isShown == true }
            )
            block(activity)
        }
    }

    private fun openSetup(block: (ActivityScenario<ToolSetupActivity>) -> Unit) {
        ActivityScenario.launch<ToolSetupActivity>(
            ToolSetupActivity.intent(app, "compress")
        ).use(block)
    }

    // ---- 1. two aims, but never both on one page ----------------------------

    @Test
    fun `both modes never show at once`() {
        DocFixtures.saved(repo, app, pages = 2, name = "J2 Physics notes")
        openSetup { scenario ->
            ready(scenario) { activity ->
                val quality = activity.window.decorView.findViewWithTag<View>(ToolSetupActivity.COMPRESS_MODE_QUALITY_TAG)
                val size = activity.window.decorView.findViewWithTag<View>(ToolSetupActivity.COMPRESS_MODE_SIZE_TAG)
                assertNotNull("the quality aim is offered", quality)
                assertNotNull("the size aim is offered", size)
                assertTrue("Balanced starts as the chosen aim", quality.isSelected)
                assertFalse("the size aim is not shown with it", size.isSelected)
                val qualityBlock = activity.window.decorView
                    .findViewWithTag<View>(ToolSetupActivity.COMPRESS_QUALITY_BLOCK_TAG)
                val sizeBlock = activity.window.decorView
                    .findViewWithTag<View>(ToolSetupActivity.COMPRESS_SIZE_BLOCK_TAG)
                assertNotNull("the quality panel exists", qualityBlock)
                assertNotNull("the size panel exists", sizeBlock)
                assertEquals(View.VISIBLE, qualityBlock.visibility)
                assertEquals(View.GONE, sizeBlock.visibility)

                size.performClick()
                idle()
                assertEquals(View.GONE, qualityBlock.visibility)
                assertEquals(View.VISIBLE, sizeBlock.visibility)
                assertTrue("the size aim is now selected", size.isSelected)
                assertFalse("the quality aim is deselected", quality.isSelected)

                // Each aim keeps its own choice across a switch.
                activity.findViewById<EditText>(R.id.toolSetupTarget).setText("1.5")
                activity.window.decorView.findViewWithTag<View>(ToolSetupActivity.COMPRESS_UNIT_MB_TAG)!!.performClick()
                quality.performClick()
                idle()
                size.performClick()
                idle()
                assertEquals("1.5 KB converts to 0.0015 MB", "0.0015",
                    activity.findViewById<EditText>(R.id.toolSetupTarget).text.toString())
                assertTrue(
                    "the unit survives the switch",
                    activity.window.decorView.findViewWithTag<View>(ToolSetupActivity.COMPRESS_UNIT_MB_TAG)!!.isSelected
                )
            }
        }
    }

    // ---- 2. an estimate is an estimate -------------------------------------

    @Test
    fun `estimate never presented as guaranteed`() {
        DocFixtures.saved(repo, app, pages = 2, name = "J2 Physics notes")
        openSetup { scenario ->
            ready(scenario) { activity ->
                val sizes = mutableListOf<TextView>()
                fun walk(v: View) {
                    if (v.id == R.id.toolSetupLevelSize && v is TextView) sizes += v
                    if (v is android.view.ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
                }
                walk(activity.findViewById(R.id.toolSetupLevels))
                assertEquals("one estimate slot per labelled level", 4, sizes.size)
                val pending = app.getString(R.string.ux130_l3_compress_estimate_pending)
                assertTrue(
                    "while measuring, an honest placeholder sits in place: $sizes",
                    pollUntil { sizes.all { it.text.toString() == pending || it.text.toString().contains("about") } }
                )
                assertTrue(
                    "every filled-in estimate keeps the word about: ${sizes.map { it.text }}",
                    pollUntil {
                        sizes.all {
                            val text = it.text.toString()
                            text == pending || text.startsWith("about ")
                        }
                    }
                )
                assertTrue(
                    "the estimates actually arrive",
                    pollUntil { sizes.all { it.text.toString().startsWith("about ") } }
                )
            }
        }
    }

    // ---- 2b. a cold open must not block every estimate ---------------------

    @Test(timeout = 60_000)
    fun `estimates fill in one by one from one sample page`() {
        DocFixtures.saved(repo, app, pages = 6, name = "J2 six-page cold open")
        val arrivals = mutableListOf<Triple<Int, Long, Long>>()
        val filledAtArrival = mutableListOf<Int>()
        var activityRef: ToolSetupActivity? = null
        ToolSetupActivity.compressEstimateObserverForTest = { index, bytes, elapsed ->
            arrivals += Triple(index, bytes, elapsed)
            filledAtArrival += activityRef?.let { countFilledEstimates(it) } ?: arrivals.size
        }
        ActivityScenario.launch<ToolSetupActivity>(
            ToolSetupActivity.intent(app, "compress")
        ).use { scenario ->
            scenario.onActivity { activityRef = it }
            ready(scenario) { activity ->
                val sizes = levelSizeViews(activity)
                assertEquals("four rows are visible at once", 4, sizes.size)
                assertTrue("all four estimates arrive",
                    pollUntil(30_000) { arrivals.size == 4 })
                assertEquals("each level reports once", setOf(0, 1, 2, 3),
                    arrivals.map { it.first }.toSet())
                assertEquals("one sample page, not two", 1,
                    ToolSetupActivity.compressEstimateSamplePagesForTest)
                assertEquals("four recompressions, not eight", 4,
                    ToolSetupActivity.compressEstimateRecompressionsForTest)
                assertEquals("each arrival paints exactly one more row",
                    listOf(1, 2, 3, 4), filledAtArrival)
                assertEquals("every row ends on about", 4,
                    sizes.count { it.text.startsWith("about ") })
                println(
                    "J2 estimate timing (6-page sample): " +
                        arrivals.joinToString { "level=${it.first} ${it.third}ms" }
                )
            }
        }
    }

    private fun levelSizeViews(activity: ToolSetupActivity): List<TextView> {
        val out = mutableListOf<TextView>()
        fun walk(v: View) {
            if (v.id == R.id.toolSetupLevelSize && v is TextView) out += v
            if (v is android.view.ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(activity.findViewById(R.id.toolSetupLevels))
        return out
    }

    private fun countFilledEstimates(activity: ToolSetupActivity): Int =
        levelSizeViews(activity).count { it.text.startsWith("about ") }

    // ---- 3. a missed target must not look like a success --------------------

    @Test
    fun `a missed target never claims success`() {
        val id = DocFixtures.saved(repo, app, pages = 1, name = "Miss me")
        val bytes = requireNotNull(repo.getDocument(id)).pdfFile.length()
        assertTrue("the fixture is bigger than the cap", bytes > 1_000L)
        ActivityScenario.launch<ToolResultActivity>(
            ToolResultActivity.intent(
                app, "compress", docIds = listOf(id), targetBytes = 1_000L,
                beforeBytes = bytes + 10L, compressTargetMissed = true,
                outcomeClass = "TARGET_MISSED",
                note = app.getString(R.string.cp1_compress_floor_miss, "1 KB", "2 KB")
            )
        ).use { scenario ->
            scenario.onActivity { activity ->
                idle()
                assertEquals(
                    "a miss is titled honestly",
                    app.getString(R.string.cp1_compress_header_missed),
                    activity.findViewById<TextView>(R.id.rsTitle).text.toString()
                )
                val hero = activity.findViewById<TextView>(R.id.toolResultSummary).text.toString()
                assertTrue(
                    "the closest achieved size is shown: $hero",
                    hero.contains(StatusLine.formatBytes(bytes))
                )
                val choose = activity.window.decorView.findViewWithTag<TextView>("result-choose-another")
                val successHeadline = activity.window.decorView.findViewWithTag<View>("result-headline")
                assertNotNull("the headline slot exists", successHeadline)
                assertEquals("no success headline is shown", View.GONE, successHeadline.visibility)
                assertEquals(
                    "Choose another size leads the miss",
                    com.scanwhirl.app.ui.kit.SwStyle.color(activity, R.color.sw_disc_ink),
                    choose.currentTextColor
                )
                assertFalse(
                    "Share waits until the copy is kept",
                    activity.findViewById<View>(R.id.toolResultShare).isShown
                )
                val keep = activity.window.decorView.findViewWithTag<TextView>("result-keep")
                assertNotNull("a usable missed copy can be kept", keep)
                assertEquals(
                    "the keep choice is named plainly",
                    app.getString(R.string.ux130_l3_compress_keep_copy),
                    keep.text.toString()
                )
                assertNotNull("the person can go back for another size", choose)
                assertEquals(
                    "the other-size choice is named plainly",
                    app.getString(R.string.ux130_l3_compress_choose_another),
                    choose.text.toString()
                )
            }
        }
    }

    @Test
    fun `choosing another size removes the missed copy`() {
        val source = DocFixtures.saved(repo, app, pages = 2, name = "Miss source")
        val copy = DocFixtures.saved(repo, app, pages = 1, name = "Missed copy")
        val bytes = requireNotNull(repo.getDocument(copy)).pdfFile.length()
        val identity = ToolResultActivity.captureOutputIdentityBlocking(app, listOf(copy), emptyList())
        assertNotNull("the producer recorded this copy", identity)
        ActivityScenario.launch<ToolResultActivity>(
            ToolResultActivity.intent(
                app, "compress", docIds = listOf(copy), targetBytes = 1_000L,
                beforeBytes = bytes + 10L, compressTargetMissed = true,
                outcomeClass = "TARGET_MISSED", receiptSourceId = source,
                outputIdentity = identity
            )
        ).use { scenario ->
            scenario.onActivity { activity ->
                idle()
                val choose = activity.window.decorView.findViewWithTag<View>("result-choose-another")
                assertNotNull("a miss offers another size", choose)
                choose.performClick()
            }
            pollUntil { repo.getDocument(copy) == null }
        }
        assertNull("going back for another size leaves no stray copy", repo.getDocument(copy))
        assertNotNull("the original document stays untouched", repo.getDocument(source))
    }

    @Test(timeout = 60_000)
    fun `keep this copy survives rotation`() {
        val source = DocFixtures.saved(repo, app, pages = 2, name = "Keep source")
        val copy = DocFixtures.saved(repo, app, pages = 1, name = "Keep copy")
        val bytes = requireNotNull(repo.getDocument(copy)).pdfFile.length()
        ActivityScenario.launch<ToolResultActivity>(
            ToolResultActivity.intent(
                app, "compress", docIds = listOf(copy), targetBytes = 1_000L,
                beforeBytes = bytes + 10L, compressTargetMissed = true,
                outcomeClass = "TARGET_MISSED", receiptSourceId = source
            )
        ).use { scenario ->
            scenario.onActivity { activity ->
                idle()
                activity.window.decorView.findViewWithTag<View>("result-keep")!!.performClick()
                idle()
                assertEquals("keeping changes the title", app.getString(R.string.tool_compress),
                    activity.findViewById<TextView>(R.id.rsTitle).text.toString())
            }
            scenario.recreate()
            scenario.onActivity { activity ->
                idle()
                assertEquals("rotation keeps the kept title", app.getString(R.string.tool_compress),
                    activity.findViewById<TextView>(R.id.rsTitle).text.toString())
                assertNull("the decision row is gone after keep",
                    activity.window.decorView.findViewWithTag<View>("result-keep"))
                assertTrue("the honest Above chip remains",
                    activity.findViewById<TextView>(R.id.rsChip).text.contains("Above"))
            }
        }
    }

    // ---- 4. no gain means no duplicate -------------------------------------

    @Test
    fun `no gain creates no duplicate`() {
        val before = repo.listDocuments().size
        V2tResultReceiptStore(app).save(
            V2tResultReceiptStore.Receipt(
                toolId = "compress", docIds = emptyList(), files = emptyList(),
                mime = "application/pdf", note = null, targetBytes = null, beforeBytes = 1_000L,
                outputIdentity = null, receiptSourceId = "source", sourceKept = true,
                chosenLocationName = null, documentsExistingName = null, undone = false,
                savedAt = System.currentTimeMillis(), outcomeClass = "NOT_SMALLER"
            )
        )
        ActivityScenario.launch<ToolResultActivity>(ToolResultActivity.intentLastResult(app)).use { scenario ->
            scenario.onActivity { activity ->
                idle()
                assertEquals(
                    "the no-gain result is named honestly",
                    app.getString(R.string.rs_not_smaller_title),
                    activity.findViewById<TextView>(R.id.rsTitle).text.toString()
                )
                assertNull(
                    "no removable copy exists on a no-gain result",
                    activity.findViewById<View>(R.id.toolResultUndo)
                )
                assertEquals(
                    "the receipt says no smaller copy was made, not that a copy was saved",
                    app.getString(R.string.rs_already_compact_msg),
                    activity.findViewById<TextView>(R.id.toolResultName).text.toString()
                )
            }
        }
        assertEquals("no duplicate was published", before, repo.listDocuments().size)
    }

    @Test(timeout = 90_000)
    fun `a real no-gain run publishes no duplicate`() {
        val id = DocFixtures.saved(repo, app, pages = 2, name = "J2 no-gain source")
        runBlocking {
            val first = repo.compressScanForResult(id, 65, 2000)
            assertNotNull("the first compression produced a copy", first)
            val second = repo.compressScanForResult(first!!.id, 80, null)
            assertNull("a higher-quality second pass must be rejected as no gain", second)
        }
        assertEquals("no duplicate was published", 2, repo.listDocuments().size)
    }

    // ---- 5. cancel publishes nothing ---------------------------------------

    @Test(timeout = 60_000)
    fun `cancel creates nothing`() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        ToolSetupActivity.compressBeforeRunForTest = {
            entered.countDown()
            release.await(10, TimeUnit.SECONDS)
            Unit
        }
        DocFixtures.saved(repo, app, pages = 2, name = "J2 Physics notes")
        val before = repo.listDocuments().size
        openSetup { scenario ->
            var started: Intent? = null
            scenario.onActivity { activity ->
                assertTrue(
                    "the library is listed before the run",
                    pollUntil { activity.findViewById<View>(R.id.toolSetupDocName)?.isShown == true }
                )
                activity.findViewById<View>(R.id.toolSetupRun).performClick()
            }
            assertTrue("the engine was reached", entered.await(10, TimeUnit.SECONDS))
            scenario.onActivity { activity ->
                val cancel = activity.window.decorView.findViewWithTag<View>(ToolSetupActivity.COMPRESS_CANCEL_TAG)
                assertNotNull("one safe Cancel is offered while staging", cancel)
                cancel.performClick()
                idle()
            }
            release.countDown()
            scenario.onActivity { activity ->
                assertTrue("cancel closes the overlay",
                    pollUntil { activity.findViewById<View>(R.id.toolSetupProgress)?.isShown != true })
                started = shadowOf(activity).peekNextStartedActivity()
            }
            assertNull("cancel opens no result", started)
        }
        assertEquals("cancel publishes no document", before, repo.listDocuments().size)
    }

    // ---- 6. a bad custom number blocks the start ----------------------------

    @Test
    fun `invalid custom size blocks start`() {
        DocFixtures.saved(repo, app, pages = 2, name = "J2 Physics notes")
        val before = repo.listDocuments().size
        openSetup { scenario ->
            scenario.onActivity { activity ->
                assertTrue(
                    "the library is listed before the run",
                    pollUntil { activity.findViewById<View>(R.id.toolSetupDocName)?.isShown == true }
                )
                activity.window.decorView.findViewWithTag<View>(ToolSetupActivity.COMPRESS_MODE_SIZE_TAG)!!.performClick()
                idle()
                activity.findViewById<EditText>(R.id.toolSetupTarget).setText("not a size")
                idle()
                activity.findViewById<View>(R.id.toolSetupRun).performClick()
                idle()
                val error = activity.window.decorView
                    .findViewWithTag<TextView>(ToolSetupActivity.COMPRESS_SIZE_ERROR_TAG)
                assertNotNull("one clear error is shown", error)
                assertTrue("the inline error is visible", error!!.isShown)
                assertEquals(
                    "the error names the field's problem",
                    app.getString(R.string.ux130_l3_compress_invalid_custom),
                    error!!.text.toString()
                )
                assertNull("nothing was started", shadowOf(activity).peekNextStartedActivity())
            }
        }
        assertEquals("no document was created", before, repo.listDocuments().size)
    }
}
