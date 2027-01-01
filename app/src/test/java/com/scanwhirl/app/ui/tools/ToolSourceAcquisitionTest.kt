package com.scanwhirl.app.ui.tools

import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import com.scanwhirl.app.store.DocFixtures
import com.scanwhirl.app.store.ScanRepository
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ToolSourceAcquisitionTest {
    private fun awaitUi(check: () -> Boolean) {
        val end = System.nanoTime() + 12_000_000_000L
        while (System.nanoTime() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            if (check()) return
            Thread.sleep(15)
        }
        assertTrue(check())
    }

    @Test fun acquiredIdentitySurvivesRefreshAndDoesNotSwitchToLatestFile() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val repo = ScanRepository(app)
        val source = DocFixtures.saved(repo, app, 1, "Actual input")
        DocFixtures.saved(repo, app, 2, "Other newer file")
        ActivityScenario.launch<ToolSetupActivity>(ToolSetupActivity.intent(app, "to_word")).use { scenario ->
            scenario.onActivity { activity ->
                val root = activity.findViewById<ViewGroup>(android.R.id.content)
                awaitUi { activity.findViewById<EditText>(R.id.toolSetupName) != null }
                val field = activity.findViewById<EditText>(R.id.toolSetupName)
                field.setText("My application")
                activity.scanSaved(requireNotNull(repo.getDocument(source)), null)
                activity.refreshList() // The system can resume immediately after a result.
                awaitUi {
                    val row = root.findViewWithTag<ViewGroup>(source)
                    row?.findViewById<View>(R.id.toolSetupDocCheck)?.visibility == View.VISIBLE &&
                        root.findViewWithTag<ViewGroup>(source)?.isShown == true
                }
                assertEquals("My application", activity.findViewById<EditText>(R.id.toolSetupName).text.toString())
            }
            scenario.recreate()
            scenario.onActivity { activity ->
                awaitUi { activity.findViewById<EditText>(R.id.toolSetupName)?.text?.toString() == "My application" }
            }
        }
    }

    @Test fun anUnsuitablePopulatedLibraryCanAcquireAnotherFileWithoutLeavingWord() {
        val app=ApplicationProvider.getApplicationContext<Application>()
        val repo=ScanRepository(app)
        val preselected=DocFixtures.saved(repo,app,1,"Not the file I need")
        ActivityScenario.launch<ToolSetupActivity>(
            ToolSetupActivity.intent(app,"to_word",preselected)
        ).use { scenario -> scenario.onActivity { activity ->
            val root=activity.findViewById<ViewGroup>(android.R.id.content)
            awaitUi { root.findViewWithTag<View>(preselected)!=null }
            fun find(v: View, text: String): View? {
                if (v is TextView && v.text.toString()==text) return v
                if (v is ViewGroup) for(i in 0 until v.childCount) find(v.getChildAt(i),text)?.let { return it }
                return null
            }
            requireNotNull(find(root,activity.getString(R.string.tl14_change))).performClick()
            val another=requireNotNull(root.findViewWithTag<View>("tool-source-acquire-another"))
            assertTrue(another.isShown && another.performClick())
            val dlg=requireNotNull(org.robolectric.shadows.ShadowDialog.getLatestDialog())
            shadowOf(Looper.getMainLooper()).idle()
            val rows=requireNotNull(dlg.findViewById<ViewGroup>(R.id.swSheetCommands))
            assertEquals(3,rows.childCount)
            val pdf=requireNotNull(rows.findViewWithTag<View>("pdf"))
            assertTrue("command enabled",pdf.isEnabled && pdf.isClickable)
            assertTrue(pdf.performClick())
            val started=shadowOf(activity).nextStartedActivity
            assertEquals(android.content.Intent.ACTION_OPEN_DOCUMENT,started.action)
        } }
    }

    @Test fun emptyWordToolOffersSourcesInsteadOfUnusableForm() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        ActivityScenario.launch<ToolSetupActivity>(ToolSetupActivity.intent(app, "to_word")).use { scenario ->
            scenario.onActivity { activity ->
                val root = activity.findViewById<ViewGroup>(android.R.id.content)
                val deadline = System.nanoTime() + 8_000_000_000L
                while (root.findViewWithTag<View>("tool-source-camera") == null && System.nanoTime() < deadline) {
                    shadowOf(Looper.getMainLooper()).idle()
                    Thread.sleep(15)
                }
                for (tag in listOf("tool-source-camera", "tool-source-photos", "tool-source-pdf")) {
                    val source = requireNotNull(root.findViewWithTag<View>(tag)) { tag }
                    assertTrue(source.isEnabled && source.isShown)
                }
                assertFalse(activity.findViewById<View>(R.id.toolSetupRun).isShown)
                assertNull(root.findViewWithTag<TextView>(ToolSetupActivity.NAME_ERROR_TAG))
            }
        }
    }
}
