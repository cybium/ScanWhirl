package com.scanwhirl.app.ui.tools

import android.app.Application
import android.app.Dialog
import android.os.Looper
import android.view.View
import android.widget.EditText
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.store.DocFixtures
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.tools.CompressLimitPresetStore
import com.scanwhirl.app.ui.DocumentViewerActivity
import com.scanwhirl.app.util.ResetDialogShadowsRule
import com.scanwhirl.app.util.Sha256
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

/** Targeted mounted test: existing More → Compress, actual Save/Use/Forget, never submit. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-w360dp-h800dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CompressSavedLimitRouteTest {
    @get:Rule val dialogs = ResetDialogShadowsRule()
    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private val repo get() = ScanRepository(app)
    private val store get() = CompressLimitPresetStore(app)

    @Before fun resetPreset() {
        store.load()?.let { assertTrue(store.forget(it)) }
    }

    @Test fun savingAndReusingCustomBytesOnlyFillsTheCurrentSheet() {
        val a = DocFixtures.saved(repo, app, pages = 1, name = "Fictional first")
        val b = DocFixtures.saved(repo, app, pages = 1, name = "Fictional second")
        val before = pdfs()
        open(a) { _, setup ->
            val target = setup.findViewById<EditText>(R.id.editCompressTarget)!!
            target.setText("175123 B")
            val menu = limits(setup)
            assertNotNull(menu.window?.decorView?.findViewWithTag<View>("compress:preset_save"))
            menu.dismiss()
            assertNull(store.load())
            assertEquals("175123 B", target.text.toString())
            assertTrue(setup.isShowing)
            val reopened = limits(setup)
            command(reopened, "compress:preset_save")
            await { store.load() == 175123L }
            assertEquals("175123 B", target.text.toString())
            assertTrue(setup.isShowing)
        }
        open(b) { _, setup ->
            val target = setup.findViewById<EditText>(R.id.editCompressTarget)!!
            assertEquals("", target.text.toString())
            command(limits(setup), "compress:preset_use")
            await { target.text.toString() == "175123 B" }
            assertTrue(setup.isShowing)
            assertEquals("175123 B", target.text.toString())
            command(limits(setup), "compress:preset_forget")
            await { store.load() == null }
            assertEquals("175123 B", target.text.toString())
            assertTrue(setup.isShowing)
        }
        assertEquals(before, pdfs())
    }

    private fun pdfs() = repo.listDocuments().associate { it.id to Sha256.of(it.pdfFile) }

    private fun open(id: String, block: (DocumentViewerActivity, Dialog) -> Unit) {
        ActivityScenario.launch<DocumentViewerActivity>(
            DocumentViewerActivity.intent(app, id)
        ).use { scenario ->
            scenario.onActivity { activity ->
                await { activity.findViewById<View>(R.id.pageCount)?.isShown == true }
                assertTrue(activity.findViewById<View>(R.id.btnMore).performClick())
                await { ShadowDialog.getLatestDialog()?.findViewById<View>(R.id.rowMoreCompress) != null }
                val more = ShadowDialog.getLatestDialog()
                assertTrue(more.findViewById<View>(R.id.rowMoreCompress)!!.performClick())
                await { ShadowDialog.getLatestDialog()?.findViewById<View>(R.id.editCompressTarget) != null }
                val setup = ShadowDialog.getLatestDialog()
                setup.findViewById<View>(R.id.compressModeTarget)!!.performClick()
                await { setup.findViewById<View>(R.id.compressRememberedLimit)?.isShown == true }
                val action = setup.findViewById<View>(R.id.compressRememberedLimit)!!
                assertTrue(action.isClickable && action.isFocusable)
                assertTrue(action.minimumHeight >= (48f * activity.resources.displayMetrics.density).toInt())
                block(activity, setup)
                setup.dismiss()
            }
        }
    }

    private fun limits(setup: Dialog): Dialog {
        assertTrue(setup.findViewById<View>(R.id.compressRememberedLimit)!!.performClick())
        await {
            val top = ShadowDialog.getLatestDialog()
            top != null && top !== setup && top.isShowing &&
                top.findViewById<View>(R.id.swSheetCommands) != null
        }
        return ShadowDialog.getLatestDialog()
    }

    private fun command(menu: Dialog, tag: String) {
        val row = menu.window?.decorView?.findViewWithTag<View>(tag)
        assertNotNull(row)
        assertTrue(row!!.isEnabled && row.performClick())
    }

    private fun await(ready: () -> Boolean) {
        val until = System.nanoTime() + 10_000_000_000L
        while (System.nanoTime() < until) {
            shadowOf(Looper.getMainLooper()).idle()
            if (ready()) return
            Thread.sleep(15)
        }
        assertTrue("Expected native-shaped route never became ready", ready())
    }
}
