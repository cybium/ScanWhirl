package com.scanwhirl.app.ui.render

import android.app.Application
import android.graphics.Rect
import android.view.View
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Negative control for the OCR read-row clip assertion: the same band/line metric the render
 * uses must report a label as clipped when the viewport cuts its last line, and as whole when
 * the viewport contains it. (The render feeds the real `getGlobalVisibleRect`.)
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ReadLabelClipTest {

    private fun wholeLabelVisible(label: TextView, viewport: Rect): Boolean {
        val layout = label.layout ?: return false
        val band = layout.height + label.totalPaddingTop + label.totalPaddingBottom
        val lineHeight = if (layout.lineCount > 0) {
            layout.getLineBottom(0) - layout.getLineTop(0)
        } else 0
        return viewport.height() >= band && layout.lineCount * lineHeight <= viewport.height()
    }

    private fun label(application: Application): TextView {
        val view = TextView(application).apply {
            text = "Copy all pages"
            textSize = 26f
            setPadding(24, 4, 24, 4)
            maxLines = 3
        }
        view.measure(
            View.MeasureSpec.makeMeasureSpec(280, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        return view
    }

    @Test
    fun `a viewport that cuts the last line is caught`() {
        val application = ApplicationProvider.getApplicationContext<Application>()
        val view = label(application)
        val clipped = Rect(0, 0, view.width, view.height / 2)
        assertFalse(wholeLabelVisible(view, clipped))
    }

    @Test
    fun `a viewport that contains the label is whole`() {
        val application = ApplicationProvider.getApplicationContext<Application>()
        val view = label(application)
        val whole = Rect(0, 0, view.width, view.height)
        assertTrue(wholeLabelVisible(view, whole))
    }
}
