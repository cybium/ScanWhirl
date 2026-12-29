package com.scanwhirl.app.ui
import org.junit.Rule
import org.junit.rules.Timeout

import android.app.Application
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.view.View
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.store.DocFixtures
import com.scanwhirl.app.store.ScanRepository

import com.scanwhirl.app.ui.shell.ShellActivity
import com.scanwhirl.app.ui.stamp.StampEditorActivity
import com.scanwhirl.app.util.LegacyAccessPrefs
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * v2 UI: 07_reader_dock — Sign in the PDF reader opens the Pro Edit & sign suite, so a Free
 * build must get the Pro offer (the shell's Pro screen, EXTRA_OPEN_PRO), never the editor.
 * The editor itself refuses to open in Free as a backstop for any other caller.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class PdfViewerProGateTest {


    private lateinit var app: Application
    private lateinit var repo: ScanRepository
    private lateinit var defaultFactory: (ParcelFileDescriptor) -> PdfViewerActivity.PdfPages

    private class FakePages(override val pageCount: Int) : PdfViewerActivity.PdfPages {
        override fun render(index: Int, maxDim: Int) = null
        override fun close() = Unit
    }

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        repo = ScanRepository(app)
        defaultFactory = PdfViewerActivity.pagesFactory
        PdfViewerActivity.pagesFactory = { FakePages(2) }
        LegacyAccessPrefs.setPro(app, false)
        LegacyAccessPrefs.setTestOverride(app, null)

    }

    @After
    fun tearDown() {
        PdfViewerActivity.pagesFactory = defaultFactory
        LegacyAccessPrefs.setTestOverride(app, null)
        LegacyAccessPrefs.setPro(app, false)

    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun pollUntil(message: String, timeoutMs: Long = 15_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            idle()
            if (condition()) return
            Thread.sleep(20)
        }
        idle()
        assertTrue(message, condition())
    }

    @Test(timeout = 60_000)
    fun `Pro - the dock Sign still opens the stamp editor`() {
        LegacyAccessPrefs.setTestOverride(app, true)
        val id = DocFixtures.saved(repo, app, pages = 1, name = "Sign me")
        ActivityScenario.launch<PdfViewerActivity>(PdfViewerActivity.intent(app, id, "Sign me")).use { scenario ->
            scenario.onActivity { activity ->
                idle()
                pollUntil("the reader dock never bound") {
                    activity.findViewById<View>(R.id.readerDockPages)?.isShown == true
                }
                activity.findViewById<View>(R.id.readerDockSign).performClick()
                idle()
                pollUntil("the stamp editor never started") {
                    shadowOf(activity).peekNextStartedActivity() != null
                }
                val started = requireNotNull(shadowOf(activity).nextStartedActivity)
                assertEquals(
                    StampEditorActivity::class.java.name,
                    started.component?.className
                )
                assertEquals(
                    StampEditorActivity.TOOL_SIGN,
                    started.getStringExtra(StampEditorActivity.EXTRA_TOOL)
                )
            }
        }
    }

    // ---- the real editor, not just the outgoing intent ---------------------

    private fun editorIntent(id: String) = StampEditorActivity.intent(app, id, StampEditorActivity.TOOL_SIGN)

    @Test(timeout = 60_000)
    fun `default TEST_BUILD really creates the stamp editor`() {
        LegacyAccessPrefs.setPro(app, false)
        LegacyAccessPrefs.setTestOverride(app, null)
        val id = DocFixtures.saved(repo, app, pages = 1, name = "Sign me")
        ActivityScenario.launch<StampEditorActivity>(editorIntent(id)).use { scenario ->
            scenario.onActivity { activity ->
                idle()
                assertFalse("the editor stays open", activity.isFinishing)
                assertNotNull(
                    "the editor's canvas is really on screen",
                    activity.findViewById<View>(R.id.canvas)
                )
            }
        }
    }

    @Test(timeout = 60_000)
    fun `a recorded production purchase opens the editor and survives recreation`() {
        // Release rule: only the recorded purchase counts (no test override, no test-build default).

        LegacyAccessPrefs.setTestOverride(app, null)
        LegacyAccessPrefs.setPro(app, true)
        val id = DocFixtures.saved(repo, app, pages = 1, name = "Sign me")
        ActivityScenario.launch<StampEditorActivity>(editorIntent(id)).use { scenario ->
            scenario.onActivity { activity ->
                idle()
                assertFalse("a recorded purchase opens the editor", activity.isFinishing)
                assertNotNull(activity.findViewById<View>(R.id.canvas))
            }
            scenario.recreate()
            scenario.onActivity { activity ->
                idle()
                assertFalse("recreation keeps the editor of a paying user", activity.isFinishing)
                assertNotNull(activity.findViewById<View>(R.id.canvas))
            }
        }
    }

}
