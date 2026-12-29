package com.scanwhirl.app.ui.tools

import android.app.Application
import android.os.Looper
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.store.DocFixtures
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.util.LegacyAccessPrefs
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * R1 negative control (POLISH1 acceptance): the merged Pages screen preselects a mode for each
 * old door, but the visible choice is what runs. For every door × both modes this drives the real
 * activity and asserts the real output shape:
 *  - "Separate files" -> one published document per range span;
 *  - "One new PDF" -> exactly one published document holding every chosen page.
 * A door that ignored the control (the pre-acceptance S1) fails one of these six runs.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi")
class ToolSetupPagesByRangeOutcomeTest {

    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private val repo get() = ScanRepository(app)

    private lateinit var sourceId: String

    private val doors = listOf("pages_by_range", "split", "extract")

    @Before
    fun setUp() {
        LegacyAccessPrefs.setTestOverride(app, true)
        sourceId = DocFixtures.saved(repo, app, pages = 4, name = "Range source")
    }

    @After
    fun tearDown() {
        LegacyAccessPrefs.setTestOverride(app, null)
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    /** Bounded poll of the real end state (the write runs on Dispatchers.IO). */
    private fun waitUntil(timeoutMs: Long = 10_000, condition: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            idle()
            if (condition()) return true
            Thread.sleep(25)
        }
        idle()
        return condition()
    }

    private fun rows(activity: ToolSetupActivity): List<LinearLayout> {
        val host = activity.findViewById<LinearLayout>(R.id.toolSetupSource) ?: return emptyList()
        return (0 until host.childCount).mapNotNull { host.getChildAt(it) as? LinearLayout }
    }

    private fun segment(control: com.scanwhirl.app.ui.kit.SwSegmentedControl, id: String): View =
        (0 until control.childCount).map { control.getChildAt(it) }.first { it.tag == id }

    private fun runDoor(door: String, separate: Boolean) {
        val before = repo.listDocuments().map { it.id }.toSet()
        ActivityScenario.launch<ToolSetupActivity>(ToolSetupActivity.intent(app, door)).use { scenario ->
            scenario.onActivity { activity ->
                idle()
                assertTrue("$door lists its source", waitUntil { rows(activity).any { it.tag == sourceId } })
                rows(activity).first { it.tag == sourceId }.performClick()
                idle()
                activity.findViewById<EditText>(R.id.toolSetupRanges).setText("1-2, 4")
                idle()

                val mode = activity.findViewById<com.scanwhirl.app.ui.kit.SwSegmentedControl>(R.id.toolSetupRangeMode)
                // The door only preselects; the merged entry defaults to one PDF, Split to
                // separate files, Extract to one PDF.
                val preset = if (door == "split") "separate" else "one"
                assertEquals("$door preselects its historical outcome", preset, mode.selectedId)
                // The person can choose the other one; the run must honour it.
                val wanted = if (separate) "separate" else "one"
                segment(mode, wanted).performClick()
                idle()
                assertEquals("$door: chosen outcome is visibly selected", wanted, mode.selectedId)

                activity.findViewById<View>(R.id.toolSetupRun).performClick()
                idle()
                assertTrue(
                    "$door (separate=$separate) produced output",
                    waitUntil {
                        repo.listDocuments().count { it.id !in before } >= if (separate) 2 else 1
                    }
                )
            }
        }
        val created = repo.listDocuments().filter { it.id !in before }
        if (separate) {
            assertEquals("$door separate files: one part per range", 2, created.size)
            assertEquals(
                "$door separate files: each part is its own range",
                listOf(2, 1), created.map { it.pageCount }.sortedDescending()
            )
        } else {
            assertEquals("$door one new PDF: exactly one output", 1, created.size)
            assertEquals(
                "$door one new PDF: keeps every chosen page",
                3, created.single().pageCount
            )
        }
    }

    @Test(timeout = 120_000)
    fun `every door honours Separate files`() {
        for (door in doors) runDoor(door, separate = true)
    }

    @Test(timeout = 120_000)
    fun `every door honours One new PDF`() {
        for (door in doors) runDoor(door, separate = false)
    }
}
