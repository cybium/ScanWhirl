package com.scanwhirl.app.ui.tools

import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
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
