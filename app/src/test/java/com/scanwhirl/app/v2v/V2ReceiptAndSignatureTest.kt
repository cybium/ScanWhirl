package com.scanwhirl.app.v2v
import com.scanwhirl.app.util.ResetDialogShadowsRule
import org.junit.Rule

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.store.DocFixtures
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.ui.stamp.StampEditorActivity
import com.scanwhirl.app.ui.stamp.StampSaveRunner
import com.scanwhirl.app.util.PageStamp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowDialog
import java.io.File

/** V2V V2: persistent redaction receipt with a named Trash route, and a
 *  one-step undoable "apply signature to all pages" action. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class V2ReceiptAndSignatureTest {


    @get:Rule val resetDialogShadows = ResetDialogShadowsRule()
    private val app: Application get() = ApplicationProvider.getApplicationContext()
    private val repo get() = ScanRepository(app)

    private fun controller(id: String): ActivityController<StampEditorActivity> =
        Robolectric.buildActivity(
            StampEditorActivity::class.java,
            Intent(app, StampEditorActivity::class.java)
                .putExtra(StampEditorActivity.EXTRA_DOC_ID, id)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )

    @Test(timeout = 30_000)
    fun `redaction save shows a persistent receipt naming the copy and the retained original`() {
        val id = DocFixtures.saved(repo, app, pages = 1, name = "V2 receipt")
        val controller = controller(id)
        try {
            val screen = controller.setup().get()
            val copy = repo.getDocument(id)!!
            screen.deliverSaveForTest(Result.success(copy), R.string.c1_redacted_label)
            val sheet = ShadowDialog.getLatestDialog()
            assertNotNull("a persistent receipt sheet must be shown", sheet)
            assertTrue("the receipt must stay up, not vanish", sheet.isShowing)
            val message = sheet.findViewById<TextView>(R.id.swSheetMessage).text.toString()
            assertTrue("receipt must name the new copy: $message", message.contains(copy.name))
            assertTrue("receipt must state the original still has the information: $message",
                message.contains(app.getString(R.string.cdf1_redact_receipt_body, copy.name)))
            assertFalse("the screen must stay open behind the receipt", screen.isFinishing)
            val labels = (sheet.window?.decorView
                ?: sheet.findViewById<View>(android.R.id.content)).texts()
            assertTrue("original management lives behind More: $labels",
                labels.any { it == app.getString(R.string.j34_more) })
            StampSaveRunner.consume(id)
        } finally {
            controller.destroy()
        }
    }

    @Test(timeout = 30_000)
    fun `redaction receipt keeps primary safe and offers an undoable confirmed Trash route`() {
        val id = DocFixtures.saved(repo, app, pages = 1, name = "V2 trash receipt")
        val controller = controller(id)
        try {
            val screen = controller.setup().get()
            screen.deliverSaveForTest(Result.success(repo.getDocument(id)!!), R.string.c1_redacted_label)
            val receipt = ShadowDialog.getLatestDialog()
            val primary = receipt.findViewById<TextView>(R.id.swSheetPrimary).text.toString()
            val secondary = receipt.findViewById<TextView>(R.id.swSheetSecondary).text.toString()
            assertEquals("Keep original must be the primary", app.getString(R.string.v2v_keep_original), primary)
            assertEquals("original management lives behind More", app.getString(R.string.j34_more), secondary)

            receipt.findViewById<View>(R.id.swSheetSecondary).performClick()
            shadowOf(android.os.Looper.getMainLooper()).idle()
            val more = ShadowDialog.getLatestDialog()!!
            clickLabelled(more.window!!.decorView,
                app.getString(R.string.v2v_move_original_to_trash))
            var confirm: android.app.Dialog? = null
            val confirmDeadline = System.currentTimeMillis() + 4000L
            while (System.currentTimeMillis() < confirmDeadline) {
                shadowOf(android.os.Looper.getMainLooper()).idle()
                val candidate = ShadowDialog.getLatestDialog()
                val title = candidate?.findViewById<TextView>(R.id.swSheetTitle)?.text?.toString()
                if (title == app.getString(R.string.v2v_trash_original_confirm)) {
                    confirm = candidate
                    break
                }
                Thread.sleep(20)
            }
            assertNotNull("a confirm sheet must appear before any deletion", confirm)
            val confirmed = requireNotNull(confirm)
            assertTrue("original still exists before confirmation", repo.getDocument(id) != null)
            assertEquals("confirm also keeps Keep primary", app.getString(R.string.v2v_keep_original),
                confirmed.findViewById<TextView>(R.id.swSheetPrimary).text.toString())

            confirmed.findViewById<View>(R.id.swSheetSecondary).performClick()
            val deadline = System.currentTimeMillis() + 8000L
            while (repo.getDocument(id) != null && System.currentTimeMillis() < deadline) {
                shadowOf(android.os.Looper.getMainLooper()).idle()
                Thread.sleep(10)
            }
            assertTrue("the original must be in Trash after confirmation", repo.getDocument(id) == null)
            // E1 (UI restore): Undo no longer sits in the editor's bottom bar. The safety net is
            // the snackbar's own Undo action, so wait for that bar and prove the action exists.
            var barTexts = emptyList<String>()
            val undoDeadline = System.currentTimeMillis() + 8000L
            while (app.getString(R.string.undo) !in barTexts &&
                System.currentTimeMillis() < undoDeadline
            ) {
                shadowOf(android.os.Looper.getMainLooper()).idle()
                val texts = mutableListOf<String>()
                fun walkText(view: View) {
                    if (view is TextView) view.text?.toString()?.let(texts::add)
                    if (view is ViewGroup) for (i in 0 until view.childCount) {
                        walkText(view.getChildAt(i))
                    }
                }
                screen.window?.decorView?.let { walkText(it) }
                barTexts = texts
                if (app.getString(R.string.undo) !in barTexts) Thread.sleep(10)
            }
            assertTrue("the Trash route must offer Undo: $barTexts",
                barTexts.any { it == app.getString(R.string.undo) })
            StampSaveRunner.consume(id)
        } finally {
            shadowOf(android.os.Looper.getMainLooper()).idle()
            controller.destroy()
        }
    }

    @Test(timeout = 30_000)
    fun `signature wording says all pages everywhere`() {
        val en = java.io.File("src/main/res/values/strings_copydiet_fx1.xml").readText(Charsets.UTF_8)
        assertTrue("EN must say all pages",
            en.contains("<string name=\"cdf1_apply_signature\">Sign all pages</string>"))
        assertFalse("EN must not claim selected pages", en.contains("selected pages"))
        com.scanwhirl.app.store.SignatureStore(app).save("Fictional signature",
            listOf(PageStamp.Stroke(listOf(PageStamp.Point(.1f, .1f), PageStamp.Point(.8f, .7f)))))
        val id = DocFixtures.saved(repo, app, pages = 2)
        val controller = controller(id)
        try {
            val screen = controller.setup().get()
            val more = screen.findViewById<View>(R.id.toolMore)
            assertTrue(more.isShown && more.performClick())
            val root = requireNotNull(ShadowDialog.getLatestDialog()).window!!.decorView
            val label = app.getString(R.string.cdf1_apply_signature)
            assertEquals("the More sheet offers Sign all pages once", 1, root.texts().count { it == label })
            clickLabelled(root, label)
            val next = requireNotNull(ShadowDialog.getLatestDialog())
            assertTrue("the action opens an all-pages sheet",
                next.window!!.decorView.texts().any { it == label })
        } finally {
            controller.destroy()
        }
    }

    @Test(timeout = 30_000)
    fun `apply signature to all pages places marks with one-step undo`() {
        val id = DocFixtures.saved(repo, app, pages = 3, name = "V2 signature")
        val controller = controller(id)
        try {
            val screen = controller.setup().get()
            val bmp = Bitmap.createBitmap(40, 20, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(Color.RED)
            val file = File(app.cacheDir, "v2v_signature_${System.nanoTime()}.png")
            file.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            assertTrue(screen.editor.marks().isEmpty())
            screen.applySignatureToAllForTest(file)
            for (page in 0 until 3) {
                val pics = screen.editor.marks(page).filterIsInstance<PageStamp.Mark.Picture>()
                assertEquals("one signature on page $page", 1, pics.size)
            }
            assertTrue("undo must be available in one step", screen.editor.canUndo)
            screen.editor.undo()
            assertTrue("undo restores the empty document", screen.editor.marks().isEmpty())
        } finally {
            controller.destroy()
        }
    }

    private fun View.texts(): List<String> {
        val out = mutableListOf<String>()
        fun walk(v: View) {
            if (v is TextView) v.text?.toString()?.let { out += it }
            if (v is android.view.ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(this)
        return out
    }

    private fun clickLabelled(root: android.view.View, text: String) {
        val label = com.scanwhirl.app.ui.stamp.J34TestFlow.all(root)
            .filterIsInstance<TextView>().first { it.text.toString() == text }
        var view: android.view.View? = label
        while (view != null && !view.isClickable) view = view.parent as? android.view.View
        (view ?: label).performClick()
    }
}
