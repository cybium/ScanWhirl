package com.scanwhirl.app.ui.tools

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.ScrollView
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.ui.kit.SwStyle
import com.scanwhirl.app.util.Prefs
import com.scanwhirl.app.util.ResetDialogShadowsRule
import com.scanwhirl.app.util.SecureView
import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class MuseFormPhotoProofTest {
    @get:Rule val dialogs = ResetDialogShadowsRule()
    private val app: Application = ApplicationProvider.getApplicationContext()

    @Test(timeout = 30_000)
    @Config(qualifiers = "w320dp-h568dp-xhdpi")
    fun smallWindowShowsRealPhotoAndTruthTogetherAndPreviewDoesNotSave() = withOutput { file ->
        val old = Prefs.blockDocScreenshots(app)
        Prefs.setBlockDocScreenshots(app, true)
        val original = file.readBytes()
        try {
            val controller = launch(file).setup()
            try {
                val activity = controller.get()
                val root = content(activity)
                val proof = activity.findViewById<View>(R.id.rsVisualHost)
                val photo = activity.findViewById<ImageView>(R.id.toolResultPreview)
                eventually {
                    proof.isShown && photo.isShown && photo.drawable is BitmapDrawable
                }
                // Enforce a 496dp app area as on the 568dp compact device after system chrome,
                // rather than granting the fixture the entire nominal screen for its controls.
                layout(activity, root, 320f, 496f)
                val body = generateSequence(proof.parent) { it.parent }.filterIsInstance<ScrollView>().first()
                val warning = root.findViewWithTag<TextView>("result-headline")
                val receipt = activity.findViewById<TextView>(R.id.toolResultName)
                val facts = activity.findViewById<TextView>(R.id.toolResultSummary)
                val share = activity.findViewById<View>(R.id.toolResultShare)
                val viewport = bounds(root, body)
                val unsaved = receipt.text.toString()
                assertTrue(warning.text.contains("20480"))
                assertTrue(facts.text.contains("200") && facts.text.contains("230"))
                assertTrue(unsaved.contains(file.name) && unsaved.contains("Not saved yet"))
                assertTrue("photo is inside the first viewport", viewport.contains(bounds(root, photo)))
                assertTrue("recognizable photo area, not a sliver", photo.height >= SwStyle.dp(activity, 64f))
                assertTrue("whole photo target is available without scrolling", viewport.contains(bounds(root, proof)))
                assertTrue("photo and receipt are side by side", bounds(root, receipt).right <= bounds(root, proof).left)
                val details = activity.findViewById<TextView>(R.id.rsMoreNote)
                val rename = activity.findViewById<TextView>(R.id.toolResultRename)
                for (action in listOf(details, rename)) {
                    assertTrue(action.isClickable && action.isFocusable && action.height >= SwStyle.dp(activity, 48f))
                    assertTrue(action.width >= SwStyle.dp(activity, 48f))
                    assertTrue(viewport.contains(bounds(root, action)))
                    assertTrue("the glyph belongs beside its own label",
                        action.compoundDrawablesRelative[0] != null && action.compoundDrawablesRelative[2] == null)
                }
                assertTrue("independent detail and rename actions have a full gutter",
                    bounds(root, rename).left - bounds(root, details).right >=
                        SwStyle.dp(activity, SwStyle.INDEPENDENT_ACTION_GAP_DP))
                val rail = activity.findViewById<View>(R.id.toolResultMore)
                assertEquals("rail begins at the Share inset", bounds(root, share).left, bounds(root, rail).left)
                assertEquals("rail ends at the Share inset", bounds(root, share).right, bounds(root, rail).right)
                val pager = rail.findViewById<View>(R.id.museResultRailPager)
                val scroller = rail.findViewById<android.widget.HorizontalScrollView>(R.id.swStripScroll)
                val finalAction = rail.findViewById<View>(R.id.toolResultUndo)
                val start = scroller.scrollX
                assertTrue(scroller.canScrollHorizontally(1))
                assertTrue(pager.performClick())
                val actions = requireNotNull(ShadowDialog.getLatestDialog())
                assertEquals(activity.getString(R.string.astra_file_actions),
                    actions.findViewById<TextView>(R.id.swSheetTitle).text)
                assertTrue("document sheet remains protected", SecureView.isSecure(actions.window))
                val remove = requireNotNull(actions.findViewById<TextView>(R.id.toolResultUndo))
                assertEquals(finalAction.contentDescription, remove.text)
                assertTrue(remove.isEnabled && remove.isClickable && remove.minimumHeight >= SwStyle.dp(activity, 48f))
                assertTrue(actions.findViewById<View>(R.id.swSheetClose).performClick())
                assertEquals("opening the menu neither scrolls nor runs a file operation", start, scroller.scrollX)
                scroller.scrollTo(finalAction.right, 0)
                val edge = Rect()
                val terminal = Rect()
                assertTrue(scroller.getGlobalVisibleRect(edge) && finalAction.getGlobalVisibleRect(terminal))
                assertTrue(edge.contains(terminal) && terminal.width() == finalAction.width &&
                    terminal.height() == finalAction.height)
                scroller.scrollTo(start, 0)
                assertTrue(details.performClick())
                val detailsSheet = requireNotNull(ShadowDialog.getLatestDialog())
                assertEquals(activity.getString(R.string.rs_details_title),
                    detailsSheet.findViewById<TextView>(R.id.swSheetTitle).text.toString())
                detailsSheet.dismiss()
                assertTrue(rename.performClick())
                val renameSheet = requireNotNull(ShadowDialog.getLatestDialog())
                assertEquals(activity.getString(R.string.rename),
                    renameSheet.findViewById<TextView>(R.id.swSheetTitle).text.toString())
                val proposed = renameSheet.findViewById<android.widget.EditText>(R.id.swNameInput)
                assertEquals(file.nameWithoutExtension, proposed.text.toString())
                proposed.setText("fictional name that must not be applied")
                assertTrue(renameSheet.findViewById<View>(R.id.swSheetSecondary).performClick())
                assertEquals("cancel the actual edit, not only the sheet", unsaved, receipt.text.toString())
                assertArrayEquals(original, file.readBytes())
                assertTrue(share.isClickable && share.height >= SwStyle.dp(activity, 56f))
                assertTrue(viewport.bottom <= bounds(root, share).top)
                assertTrue(SecureView.isSecure(activity.window))
                assertTrue(proof.performClick())
                val dialog = requireNotNull(ShadowDialog.getLatestDialog())
                assertTrue(dialog.isShowing && SecureView.isSecure(dialog.window))
                assertEquals(activity.getString(R.string.muse_form_photo_view),
                    dialog.findViewById<TextView>(R.id.swSheetTitle).text.toString())
                val actual = requireNotNull(dialog.findViewById<View>(R.id.swSheetRoot))
                val enlarged = outputImage(actual)
                val shown = (photo.drawable as BitmapDrawable).bitmap
                assertTrue("preview modal uses the same measured output image", shown.sameAs(enlarged))
                assertTrue("fictional proof contains blue pixels",
                    Color.blue(enlarged.getPixel(enlarged.width / 2, enlarged.height / 2)) > 175)
                assertTrue(dialog.findViewById<View>(R.id.swSheetSecondary).performClick())
                assertFalse(dialog.isShowing)
                assertEquals(unsaved, receipt.text.toString())
                assertTrue(share.isShown)
            } finally {
                controller.destroy()
            }
        } finally {
            Prefs.setBlockDocScreenshots(app, old)
        }
        assertArrayEquals(original, file.readBytes())
    }

    @Test(timeout = 30_000)
    @Config(qualifiers = "w411dp-h890dp-xhdpi")
    fun normalPortraitShowsLargerPaperWithoutPaintingActionOverPixels() = withOutput { file ->
        val controller = launch(file).setup()
        try {
            val activity = controller.get()
            val root = content(activity)
            val proof = activity.findViewById<View>(R.id.rsVisualHost)
            val photo = activity.findViewById<ImageView>(R.id.toolResultPreview)
            val open = activity.findViewById<TextView>(R.id.rsPreviewHint)
            eventually { proof.isShown && photo.isShown && photo.drawable is BitmapDrawable }
            layout(activity, root, 411f, 818f)
            val receipt = activity.findViewById<TextView>(R.id.toolResultName)
            assertTrue(bounds(root, receipt).bottom <= bounds(root, proof).top)
            assertTrue(bounds(root, open).bottom <= bounds(root, photo).top)
            assertEquals(activity.getString(R.string.muse_form_photo_view), open.text.toString())
            assertTrue("photo expands from the old 200dp stage", photo.height >= SwStyle.dp(activity, 248f))
            val body = generateSequence(proof.parent) { it.parent }.filterIsInstance<ScrollView>().first()
            assertTrue(bounds(root, body).contains(bounds(root, proof)))
        } finally {
            controller.destroy()
        }
    }

    private fun launch(file: File) = Robolectric.buildActivity(ToolResultActivity::class.java,
        ToolResultActivity.intent(
            app, "form_ready", files = listOf(file), mime = "image/jpeg",
            note = "200 × 230 px. Fictional output for a size check.",
            outcomeClass = "BELOW_MIN", formMinKb = 20
        ))

    private fun content(activity: ToolResultActivity): ViewGroup =
        activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as ViewGroup

    private fun layout(activity: ToolResultActivity, root: View, width: Float, height: Float) {
        val w = SwStyle.dp(activity, width)
        val h = SwStyle.dp(activity, height)
        root.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, w, h)
    }

    private fun bounds(root: ViewGroup, descendant: View): Rect =
        Rect(0, 0, descendant.width, descendant.height).also { root.offsetDescendantRectToMyCoords(descendant, it) }

    private fun outputImage(root: View): Bitmap =
        requireNotNull(includeChildren(root).filterIsInstance<ImageView>()
            .mapNotNull { (it.drawable as? BitmapDrawable)?.bitmap }
            .firstOrNull { it.width == 200 && it.height == 230 })

    private fun includeChildren(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (i in 0 until view.childCount) yieldAll(includeChildren(view.getChildAt(i)))
    }

    private fun eventually(condition: () -> Boolean) {
        val deadline = System.nanoTime() + 12_000_000_000L
        while (System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            Thread.sleep(8)
        }
        error("Actual output was never decoded")
    }

    private fun withOutput(exercise: (File) -> Unit) {
        val file = File.createTempFile("fictional-proof-", ".jpg", app.cacheDir)
        try {
            val bitmap = Bitmap.createBitmap(200, 230, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(0xff3b8ce1.toInt())
            try {
                file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it)) }
            } finally {
                bitmap.recycle()
            }
            exercise(file)
        } finally {
            file.delete()
        }
    }
}
