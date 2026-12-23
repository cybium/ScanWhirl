package com.scanwhirl.app.ui.tools

import android.app.Application
import android.content.Intent
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.store.DocFixtures
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.ui.result.ResultSpec
import com.scanwhirl.app.util.Prefs
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "en-w411dp-h914dp-xhdpi")
class CompressLimitRecoveryTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val repo = ScanRepository(app)

    private fun fixture(label: String): String = DocFixtures.saved(repo, app, pages = 1, name = label)
    private fun file(id: String) = requireNotNull(repo.getDocument(id)).pdfFile
    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun waitFor(condition: () -> Boolean) {
        val deadline = System.nanoTime() + 10_000_000_000L
        do {
            idle()
            if (condition()) return
            Thread.sleep(20)
        } while (System.nanoTime() < deadline)
        assertTrue("requested state did not settle", condition())
    }

    private fun spec(source: String, output: String, cap: Long): ResultSpec {
        Prefs.setAutoCopyToDocuments(app, false)
        val retry = requireNotNull(CompressLimitRetry.forSource(requireNotNull(repo.getDocument(source)), cap))
        return ResultSpec("compress", docIds = listOf(output), targetBytes = cap,
            receiptSourceId = source, compressLimitRetry = retry.intent(app),
            outputIdentity = requireNotNull(ToolResultActivity.captureOutputIdentityBlocking(
                app, listOf(output), emptyList()
            )))
    }

    @Test fun `actual fit equality and miss bind the correct primary and one safe Share`() {
        val source = fixture("Named original")
        val output = fixture("Measured output")
        val size = file(output).length()
        assertTrue(size > 1L)
        for (cap in listOf(size + 1, size, size - 1)) {
            ActivityScenario.launch<ToolResultActivity>(ToolResultActivity.intent(app, spec(source, output, cap))).use {
                it.onActivity { a ->
                    val bar = a.findViewById<ViewGroup>(R.id.rsBottomBar)
                    val primary = bar.findViewWithTag<View>("result-primary")
                    val share = bar.findViewById<View>(R.id.toolResultShare)
                    assertEquals(if (size > cap) R.id.rsAdjustLimit else R.id.toolResultShare, primary.id)
                    assertNotNull(share)
                    assertTrue(share.isClickable && share.isEnabled)
                    if (size > cap) {
                        assertNotSame(primary, share)
                        assertEquals(a.getString(R.string.rs_adjust_limit), (primary as TextView).text.toString())
                        val controls = bar.findViewById<ViewGroup>(R.id.swStripContent)
                        assertSame("Share stays on the leading action page", share, controls.getChildAt(0))
                        assertNotNull(bar.findViewById<View>(R.id.toolResultOpen))
                    }
                }
            }
        }
    }

    @Test fun `opening recovery holds the source and exact cap without making another file`() {
        val source = fixture("Intended original")
        val output = fixture("Over-limit result")
        val decoy = fixture("Unrelated latest")
        val cap = 1L
        val inventories = repo.listDocuments().map { it.id }.toSet()
        val fingerprints = listOf(source, output, decoy).associateWith { file(it).readBytes() }
        var setup: Intent? = null

        ActivityScenario.launch<ToolResultActivity>(ToolResultActivity.intent(app, spec(source, output, cap))).use {
            it.onActivity { a ->
                shadowOf(a).clearNextStartedActivities()
                assertTrue(a.findViewById<View>(R.id.rsAdjustLimit).performClick())
                waitFor { shadowOf(a).peekNextStartedActivity() != null }
                setup = shadowOf(a).nextStartedActivity
                val bound = requireNotNull(CompressLimitRetry.read(app, setup))
                assertEquals(source, bound.sourceId)
                assertEquals(cap, bound.cap)
                assertFalse("the result stays behind the setup", a.isFinishing)
            }
        }
        ActivityScenario.launch<ToolSetupActivity>(requireNotNull(setup)).use {
            it.onActivity { a ->
                waitFor { a.findViewById<TextView>(R.id.toolSetupDocName)?.text?.toString() == "Intended original" }
                val input = a.findViewById<EditText>(R.id.toolSetupTarget)
                assertEquals("1 B", input.text.toString())
                assertTrue(input.isEnabled)
                input.setText("145999 B")
                assertEquals("145999 B", input.text.toString())
            }
        }
        assertEquals(inventories, repo.listDocuments().map { it.id }.toSet())
        fingerprints.forEach { (id, contents) -> assertArrayEquals(contents, file(id).readBytes()) }
    }

    @Test fun `stale retry setup never falls back to newest file and cannot submit`() {
        val source = fixture("Former original")
        fixture("Never choose this by fallback")
        val retry = requireNotNull(CompressLimitRetry.forSource(requireNotNull(repo.getDocument(source)), 146_000L))
            .let { it.copy(revision = it.revision + 1) }
        ActivityScenario.launch<ToolSetupActivity>(retry.intent(app)).use {
            it.onActivity { a ->
                waitFor {
                    val container = a.findViewById<ViewGroup>(R.id.toolSetupSource)
                    (container.getChildAt(0) as? TextView)?.text?.toString() ==
                        a.getString(R.string.rs_adjust_source_unavailable)
                }
                assertNull(a.findViewById<View>(R.id.toolSetupDocName))
                val name = a.findViewById<EditText>(R.id.toolSetupName)
                name.setText("New name cannot authorize another original")
                assertFalse(a.findViewById<View>(R.id.toolSetupRun).isEnabled)
            }
        }
    }

    @Test fun `replacement output and unbound results do not authorize recovery`() {
        val source = fixture("Old source")
        val output = fixture("Changed output")
        val original = spec(source, output, 1L)
        ActivityScenario.launch<ToolResultActivity>(ToolResultActivity.intent(app, original.copy(
            receiptSourceId = output
        ))).use {
            it.onActivity { a ->
                assertNull(a.findViewById<View>(R.id.rsAdjustLimit))
                assertEquals(R.id.toolResultShare, a.findViewWithTagCompat().id)
            }
        }
        ActivityScenario.launch<ToolResultActivity>(ToolResultActivity.intent(app, original)).use {
            it.onActivity { a ->
                shadowOf(a).clearNextStartedActivities()
                file(output).appendBytes(byteArrayOf(10))
                val action = a.findViewById<View>(R.id.rsAdjustLimit)
                assertTrue(action.performClick())
                waitFor { a.findViewById<View>(R.id.toolResultError).isShown }
                assertFalse("refused recovery stays inert", action.isEnabled)
                assertNull("no setup starts for a changed result", shadowOf(a).peekNextStartedActivity())
            }
        }
    }

    private fun ToolResultActivity.findViewWithTagCompat(): View =
        findViewById<ViewGroup>(R.id.rsBottomBar).findViewWithTag("result-primary")
}
