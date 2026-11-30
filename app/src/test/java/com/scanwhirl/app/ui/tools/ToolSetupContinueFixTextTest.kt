package com.scanwhirl.app.ui.tools

import android.app.Activity
import android.os.Looper
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.store.DocFixtures
import com.scanwhirl.app.store.ScanRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * H13 (found on device, 1.2.2): Merge with one document showed a Continue button that
 * looked ready and did nothing (the message existed only after the tap). The button is
 * now visibly disabled until two documents are picked, and enabled at two.
 *
 * ET2: the combined Pages screen follows the same rule for its real facts - a selected
 * document plus a range the parser accepts. No document, a blank range or an out-of-range
 * page keeps Continue greyed and non-clickable instead of answering with an error.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class ToolSetupContinueFixTextTest {

    private val app = ApplicationProvider.getApplicationContext<android.app.Application>()
    private val repo = ScanRepository(app)

    @Before
    fun seed() {
        DocFixtures.saved(repo, app, pages = 1, name = "First document")
        DocFixtures.saved(repo, app, pages = 1, name = "Second document")
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun waitUntil(timeoutMs: Long = 8_000, condition: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            idle()
            if (condition()) return true
            Thread.sleep(25)
        }
        idle()
        return condition()
    }

    private fun rows(activity: Activity): List<View> {
        val host = activity.findViewById<LinearLayout>(R.id.toolSetupSource)
        return (0 until host.childCount).map { host.getChildAt(it) }
            .filter { it.id == R.id.toolSetupDocRow }
    }

    private fun assertDisabledFace(activity: Activity, run: View) {
        val face = run.background.current as android.graphics.drawable.GradientDrawable
        assertEquals("disabled Continue uses the neutral opaque face",
            activity.getColor(R.color.tok_surface_3), face.color?.defaultColor)
        assertEquals("disabled Continue uses secondary ink",
            activity.getColor(R.color.tok_text_2), (run as android.widget.TextView).currentTextColor)
        assertEquals("the face is not translucent cyan", 1f, run.alpha, 0.01f)
    }

    @Test
    fun `merge Continue is visibly disabled until two documents are picked`() {
        ActivityScenario.launch<ToolSetupActivity>(ToolSetupActivity.intent(app, "merge")).use { scenario ->
            scenario.onActivity { activity ->
                assertTrue(
                    "the library is listed; rows=${rows(activity).size}",
                    waitUntil { rows(activity).size >= 2 }
                )
                val run = activity.findViewById<View>(R.id.toolSetupRun)
                assertFalse("one document is not enough for Merge", run.isEnabled)
                assertFalse("a disabled Continue is not clickable", run.isClickable)
                assertDisabledFace(activity, run)

                rows(activity)[1].performClick()
                idle()
                val ready = activity.findViewById<View>(R.id.toolSetupRun)
                assertTrue("two documents enable Continue", ready.isEnabled)
                assertTrue("the enabled Continue is clickable again", ready.isClickable)
                assertEquals("the button returns to full strength", 1f, ready.alpha, 0.01f)
            }
        }
    }

    @Test
    fun `Pages Continue follows the selected source and a valid range`() {
        ActivityScenario.launch<ToolSetupActivity>(ToolSetupActivity.intent(app, "split")).use { scenario ->
            scenario.onActivity { activity ->
                assertTrue("the library is listed", waitUntil { rows(activity).isNotEmpty() })
                val run = activity.findViewById<View>(R.id.toolSetupRun)
                // ET2: the source is selected, but the range is still blank.
                assertFalse("a blank range is not ready", run.isEnabled)
                assertFalse("a blank range is not clickable", run.isClickable)
                assertDisabledFace(activity, run)

                val ranges = activity.findViewById<EditText>(R.id.toolSetupRanges)
                ranges.setText("9")
                idle()
                assertFalse(
                    "a page outside the document keeps Continue disabled",
                    run.isEnabled
                )

                ranges.setText("1")
                idle()
                assertTrue("one document and a valid range are enough", run.isEnabled)
                assertTrue("the enabled Continue is clickable", run.isClickable)
                assertEquals("the button returns to full strength", 1f, run.alpha, 0.01f)
            }
        }
    }
}
