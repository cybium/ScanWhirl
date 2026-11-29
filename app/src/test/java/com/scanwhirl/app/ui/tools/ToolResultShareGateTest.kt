package com.scanwhirl.app.ui.tools

import android.app.Application
import android.os.Looper
import android.widget.TextView
import android.view.View
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.store.DocFixtures
import com.scanwhirl.app.store.ExportAuthorization
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.ui.result.ResultSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Sharegate on the result screen: a Vaulted document's Share/Open/Save is refused by
 * [ExportAuthorization] and the refusal is a VISIBLE, localized line on the screen - never a
 * silent no-op and never a share sheet.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class ToolResultShareGateTest {

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val repo: ScanRepository get() = ScanRepository(app)

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    @Test(timeout = 60_000)
    fun `a vaulted document's result share is refused with a visible message`() {
        val id = DocFixtures.saved(repo, app, pages = 1, name = "Vaulted result")
        repo.setVaulted(id, true)
        val controller = Robolectric.buildActivity(
            ToolResultActivity::class.java,
            ToolResultActivity.intent(app, ResultSpec("compress", docIds = listOf(id)))
        ).setup()
        try {
            idle()
            val activity = controller.get()
            activity.findViewById<View>(R.id.toolResultShare).performClick()
            idle()
            val error = activity.findViewById<TextView>(R.id.toolResultError)
            assertTrue("the refusal is on screen", error.isShown)
            assertEquals(
                "the refusal names the vaulted document",
                ExportAuthorization.message(activity, ExportAuthorization.Refusal.VAULTED),
                error.text.toString()
            )
        } finally {
            controller.destroy()
        }
    }
}
