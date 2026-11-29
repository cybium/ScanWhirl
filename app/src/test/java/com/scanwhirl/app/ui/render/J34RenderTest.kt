package com.scanwhirl.app.ui.render

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.store.DocFixtures
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.ui.stamp.J34TestFlow
import com.scanwhirl.app.ui.stamp.StampCanvasView
import com.scanwhirl.app.ui.stamp.StampEditorActivity
import com.scanwhirl.app.util.PageStamp
import com.scanwhirl.app.util.ResetDialogShadowsRule
import java.time.Duration
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

/**
 * RC 1.3.1 design evidence for J3/J4 on the shared, fail-closed [RenderMatrix]:
 *
 *  - the Sign editor and the Hide editor,
 *  - the J4 review in Hidden (visited + acknowledged) and Original,
 *  - the J4 More sheet.
 *
 * Every screen is rendered at 320/360 dp, font 1.0/1.3/2.0, light/dark, plus Hindi at both
 * widths and all three sizes. PNGs land under `gate-result/renders/j34-*` and every look runs
 * the standard [UiInvariants] (whole text, no fold sliver, clear of chrome, one filled primary).
 *
 * TEST-ONLY: it rehosts the real [com.scanwhirl.app.ui.kit.SwSheet] root in the activity so a
 * modal sheet can be captured by the shared harness. No product code is changed by this file.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi")
class J34RenderTest {

    @get:Rule val dialogs = ResetDialogShadowsRule()
    private val app: Application get() = ApplicationProvider.getApplicationContext()

    /** 320/360 x 1.0/1.3/2.0 x light/dark, plus Hindi at both widths and all three sizes. */
    private val variants = buildList {
        for (width in listOf(320, 360)) {
            val height = if (width == 320) 640 else 800
            for (font in listOf(1f, 1.3f, 2f)) {
                for (dark in listOf(false, true)) {
                    add(RenderMatrix.Variant(width, height, font, dark))
                }
            }
        }
        for (width in listOf(320, 360)) {
            val height = if (width == 320) 640 else 800
            for (font in listOf(1f, 1.3f, 2f)) {
                add(RenderMatrix.Variant(width, height, font, false, "hi-rIN"))
            }
        }
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun launch(tool: String, variant: RenderMatrix.Variant): ActivityController<StampEditorActivity> {
        val repo = ScanRepository(app)
        val id = DocFixtures.saved(repo, app, pages = 1, name = "J34 ${tool} ${variant.name}")
        return Robolectric.buildActivity(
            StampEditorActivity::class.java,
            StampEditorActivity.intent(app, id, tool)
        ).setup()
    }

    private fun StampEditorActivity.addSignMark() {
        editor.add(PageStamp.Mark.Text("Fictional signature", PageStamp.Box(.18f, .62f, .78f, .72f)))
        refresh()
    }

    private fun StampEditorActivity.addHideBoxes() {
        editor.add(PageStamp.Mark.Redact(PageStamp.Box(.06f, .15f, .94f, .20f)))
        editor.add(PageStamp.Mark.Redact(PageStamp.Box(.06f, .21f, .94f, .25f)))
        refresh()
    }

    /**
     * Rehost the real sheet root as the activity content so the shared harness can lay it out,
     * draw it and run the standard invariants on the sheet's own text and controls.
     */
    private fun rehost(activity: Activity, sheetRoot: View) {
        (sheetRoot.parent as? ViewGroup)?.removeView(sheetRoot)
        activity.setContentView(
            sheetRoot,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        idle()
    }

    private fun sheetRoot(): View {
        val dialog = requireNotNull(ShadowDialog.getLatestDialog()) { "no sheet dialog" }
        return requireNotNull(dialog.findViewById<View>(R.id.swSheetRoot)) { "no sheet root" }
    }

    private fun StampEditorActivity.openReviewed(hidden: Boolean) {
        editor.add(PageStamp.Mark.Redact(PageStamp.Box(.06f, .15f, .94f, .22f)))
        refresh()
        openReview()
        val root = sheetRoot()
        if (hidden) {
            val preview = J34TestFlow.all(root).first { it.tag == "review-page" } as StampCanvasView
            preview.drawHiddenFrameForTest()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(700))
            val check = J34TestFlow.all(root).first { it.tag == "review-checked" } as CheckBox
            check.isChecked = true
            idle()
            assertTrue("the reviewed Hidden page enables Save",
                root.findViewById<View>(R.id.swSheetPrimary).isEnabled)
        } else {
            J34TestFlow.all(root).first { it.tag == "review-original" }.performClick()
            idle()
        }
        rehost(this, root)
    }

    @Test(timeout = 900_000)
    fun `J3 sign and J4 hide render at every look`() {
        RenderMatrix.render(
            screen = "j34-sign",
            variants = variants,
            primary = listOf(R.id.saveCopy),
            actions = listOf(R.id.saveCopy, R.id.toolMore, R.id.undo, R.id.redo),
            minFilledPrimaries = 1,
            launch = { v -> launch(StampEditorActivity.TOOL_SIGN, v) },
            prepare = { (it as StampEditorActivity).addSignMark() }
        )
        RenderMatrix.render(
            screen = "j34-hide",
            variants = variants,
            primary = listOf(R.id.saveCopy),
            actions = listOf(R.id.saveCopy, R.id.toolMore, R.id.undo, R.id.redo),
            minFilledPrimaries = 1,
            launch = { v -> launch(StampEditorActivity.TOOL_REDACT, v) },
            prepare = { (it as StampEditorActivity).addHideBoxes() }
        )
    }

    @Test(timeout = 900_000)
    fun `J4 review renders Hidden and Original at every look`() {
        RenderMatrix.render(
            screen = "j34-review-hidden",
            variants = variants,
            primary = listOf(R.id.swSheetPrimary),
            actions = listOf(R.id.swSheetPrimary),
            minFilledPrimaries = 1,
            bottomInsetDp = 0f,
            launch = { v -> launch(StampEditorActivity.TOOL_REDACT, v) },
            prepare = { (it as StampEditorActivity).openReviewed(hidden = true) }
        )
        RenderMatrix.render(
            screen = "j34-review-original",
            variants = variants,
            primary = listOf(R.id.swSheetPrimary),
            actions = listOf(R.id.swSheetPrimary),
            minFilledPrimaries = 0,
            bottomInsetDp = 0f,
            launch = { v -> launch(StampEditorActivity.TOOL_REDACT, v) },
            prepare = { (it as StampEditorActivity).openReviewed(hidden = false) }
        )
    }

    @Test(timeout = 900_000)
    fun `J4 More sheet renders at every look`() {
        RenderMatrix.render(
            screen = "j34-more",
            variants = variants,
            primary = listOf(R.id.swSheetClose),
            actions = listOf(R.id.swSheetClose),
            minFilledPrimaries = 0,
            bottomInsetDp = 0f,
            launch = { v -> launch(StampEditorActivity.TOOL_REDACT, v) },
            prepare = { activity ->
                activity.findViewById<View>(R.id.toolMore).performClick()
                idle()
                rehost(activity, sheetRoot())
            }
        )
    }
}
