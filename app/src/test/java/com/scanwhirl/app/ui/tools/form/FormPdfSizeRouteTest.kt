package com.scanwhirl.app.ui.tools.form

import android.app.Application
import android.os.Looper
import android.view.View
import android.widget.EditText
import android.widget.RadioGroup
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.store.DocFixtures
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.ui.DocumentViewerActivity
import com.scanwhirl.app.util.LegacyAccessPrefs
import com.scanwhirl.app.util.ResetDialogShadowsRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w320dp-h640dp-xhdpi")
class FormPdfSizeRouteTest {
    @get:Rule val resetDialogShadows = ResetDialogShadowsRule()

    @Test(timeout = 30_000)
    fun freeUserCanCheckOneBoundSavedPdfAndOpenExistingSetupWithoutCreatingCopy() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val repo = ScanRepository(app)
        val shown = DocFixtures.saved(repo, app, pages = 2, name = "Practice application")
        DocFixtures.saved(repo, app, pages = 1, name = "Different form")
        val pdf = checkNotNull(repo.getDocument(shown)).authoritativePdf
        val before = pdf.readBytes()
        val idsBefore = repo.listDocuments().map { it.id }.toSet()
        LegacyAccessPrefs.setTestOverride(app, false)
        try {
            ActivityScenario.launch<DocumentViewerActivity>(DocumentViewerActivity.intent(app, shown)).use { scenario ->
                scenario.onActivity { activity ->
                    await { activity.findViewById<TextView>(R.id.pageCount)?.text?.isNotEmpty() == true }
                    activity.findViewById<View>(R.id.btnMore).performClick()
                    val actions = checkNotNull(ShadowDialog.getLatestDialog())
                    assertEquals(null, actions.window?.decorView?.findViewWithTag<View>("docActions:form_size"))
                    assertTrue(actions.findViewById<View>(R.id.rowMoreCompress).performClick())
                    await { ShadowDialog.getLatestDialog()?.findViewById<View>(R.id.compressModeTarget) != null }
                    val compress = checkNotNull(ShadowDialog.getLatestDialog())
                    assertEquals("Practice application",
                        compress.findViewById<TextView>(R.id.compressSourceName).text.toString())
                    compress.findViewById<View>(R.id.compressModeTarget).performClick()
                    assertEquals("The user actually entered target-size mode", R.id.compressModeTarget,
                        compress.findViewById<RadioGroup>(R.id.compressModeGroup).checkedRadioButtonId)
                    val openCheck = checkNotNull(compress.window?.decorView
                        ?.findViewWithTag<View>("compress:check_form_size"))
                    await { openCheck.isShown }
                    assertTrue(openCheck.performClick())
                    val check = checkNotNull(ShadowDialog.getLatestDialog())
                    assertEquals(
                        activity.getString(R.string.muse_form_size_title),
                        check.findViewById<TextView>(R.id.swSheetTitle).text.toString()
                    )
                    check.findViewById<EditText>(R.id.swSheetInput).setText("१ B")
                    check.findViewById<View>(R.id.swSheetPrimary).performClick()
                    val expected = activity.getString(R.string.muse_form_size_exceeds, before.size.toLong(), 1L)
                    await { check.findViewById<TextView>(R.id.swSheetMessage).text.startsWith(expected) }
                    assertEquals(idsBefore, repo.listDocuments().map { it.id }.toSet())
                    assertTrue(before.contentEquals(pdf.readBytes()))
                    check.findViewById<View>(R.id.swSheetSecondary).performClick()
                    await { compress.findViewById<EditText>(R.id.editCompressTarget).text.toString() == "1 B" }
                    assertTrue("The existing Compress setup stays open", compress.isShowing)
                    assertEquals("1 B", compress.findViewById<EditText>(R.id.editCompressTarget).text.toString())
                    assertEquals(idsBefore, repo.listDocuments().map { it.id }.toSet())
                    assertTrue(before.contentEquals(pdf.readBytes()))
                    compress.dismiss()
                }
            }
        } finally {
            LegacyAccessPrefs.setTestOverride(app, null)
        }
    }

    private fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + 8_000_000_000L
        val looper = shadowOf(Looper.getMainLooper())
        while (System.nanoTime() < deadline) {
            looper.idle()
            if (condition()) return
            Thread.sleep(20)
        }
        looper.idle()
        assertTrue("Timed out waiting for the document action", condition())
    }
}
