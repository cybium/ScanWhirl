package com.scanwhirl.app.ui.stamp

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import org.junit.Assert.assertEquals
import com.scanwhirl.app.R
import org.junit.Assert.assertTrue
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowDialog

/** Drives the real privacy review and filename controls; never grants a test-only save bypass. */
internal object J34TestFlow {
    const val COPY_NAME = "Reviewed fixture copy"

    fun all(view: View): List<View> = listOf(view) + if (view is ViewGroup)
        (0 until view.childCount).flatMap { all(view.getChildAt(it)) } else emptyList()

    /** Robolectric does not rasterise dialogs: paint the review page through its real onDraw. */
    fun drawReview() {
        val dialog = requireNotNull(ShadowDialog.getLatestDialog())
        val preview = all(dialog.window!!.decorView)
            .firstOrNull { it.tag == "review-page" } as? StampCanvasView ?: return
        preview.drawHiddenFrameForTest()
    }

    fun completeReview() {
        val dialog = requireNotNull(ShadowDialog.getLatestDialog())
        val root = dialog.window!!.decorView
        val next = requireNotNull(root.findViewById<View>(R.id.hideReviewNext))
        assertEquals(next.context.getString(R.string.stamp_next_page), next.contentDescription)
        // A page counts only after its rendered Hidden frame was presented for inspection.
        drawReview()
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(700))
        while (next.isEnabled) {
            next.performClick()
            drawReview()
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(700))
        }
        val check = all(root).first { it.tag == "review-checked" } as CheckBox
        assertTrue("acknowledgement requires every affected page", check.isEnabled)
        check.isChecked = true
        val save = dialog.findViewById<View>(R.id.swSheetPrimary)
        assertTrue("only a completed Hidden review enables Save", save.isEnabled)
        save.performClick()
    }

    fun confirmName(name: String = COPY_NAME) {
        val dialog = requireNotNull(ShadowDialog.getLatestDialog())
        val field = all(dialog.window!!.decorView).first { it.tag == "editor-copy-name" } as EditText
        field.setText(name)
        dialog.findViewById<View>(R.id.swSheetPrimary).performClick()
    }
}
