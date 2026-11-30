package com.scanwhirl.app.ui.stamp

import android.app.Application
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.store.DocFixtures
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.util.PageStamp
import com.scanwhirl.app.util.ResetDialogShadowsRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

/**
 * UI-restore T2 / E1 / E4: the editor's tool row, top-bar undo/redo and the selected Text
 * format bar.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class StampEditorFormatBarTest {

    @get:Rule val dialogs = ResetDialogShadowsRule()
    private val app: Application get() = ApplicationProvider.getApplicationContext()

    private fun screen(pages: Int = 1, tool: String? = null): StampEditorActivity {
        val id = DocFixtures.saved(ScanRepository(app), app, pages = pages, name = "Fictional form")
        return Robolectric.buildActivity(
            StampEditorActivity::class.java,
            StampEditorActivity.intent(app, id, tool)
        ).setup().get()
    }

    private fun addText(
        screen: StampEditorActivity,
        color: Int = TEXT_BLACK,
        align: PageStamp.TextAlign = PageStamp.TextAlign.LEFT
    ): Int {
        val index = screen.editor.add(
            PageStamp.Mark.Text(
                text = "Fictional note",
                box = PageStamp.Box(0.1f, 0.1f, 0.8f, 0.2f),
                color = color,
                align = align
            )
        )
        screen.refresh()
        return index
    }

    private fun walk(view: View, visit: (View) -> Unit) {
        visit(view)
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) walk(view.getChildAt(i), visit)
        }
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-xhdpi")
    fun `tool labels stay whole at the 1_3x cap`() {
        org.robolectric.RuntimeEnvironment.setFontScale(1.3f)
        try {
            val screen = screen()
            var found: TextView? = null
            walk(screen.window.decorView) {
                if (it is TextView && it.text.toString() == app.getString(R.string.stamp_tool_page_numbers)) {
                    found = it
                }
            }
            val label = requireNotNull(found) { "Page numbers label is in the tool row" }
            val layout = requireNotNull(label.layout) { "the label is laid out" }
            assertTrue("the label keeps its two-line cap", label.maxLines == 2)
            assertTrue("the longest tool label stays on two lines", layout.lineCount <= 2)
            assertTrue(
                "the label is not vertically clipped (height=${label.height}, layout=${layout.height})",
                label.height >= layout.height
            )
        } finally {
            org.robolectric.RuntimeEnvironment.setFontScale(1.0f)
        }
    }

    // ------------------------------------------------------------------ T2

    @Test
    fun `every tool lives in the horizontal rail and no tool hides behind More`() {
        val screen = screen()
        val row = screen.findViewById<ViewGroup>(R.id.stampToolRow)
        val scroll = row.getChildAt(0)
        assertTrue("the tool row scrolls horizontally", scroll is HorizontalScrollView)

        val tools = listOf(
            R.id.toolSignature, R.id.toolText, R.id.toolDraw,
            R.id.toolHighlight, R.id.toolStamp, R.id.toolWatermark, R.id.toolPageNumbers,
            R.id.toolRedact, R.id.toolDate, R.id.toolSuggest
        )
        tools.forEach { id ->
            val cell = requireNotNull(screen.findViewById<View>(id)) { "tool $id is missing" }
            assertEquals("tool $id must be visible", View.VISIBLE, cell.visibility)
            var parent = cell.parent as? View
            while (parent != null && parent !== scroll) parent = parent.parent as? View
            assertTrue("tool $id must live inside the scrolling rail", parent === scroll)
        }

        // The strip is wider than the phone and More comes after the ordered tools.
        val density = app.resources.displayMetrics.density
        assertTrue("a single 360 dp screen cannot show every tool",
            (tools.size + 1) * 64f * density > 360f * density)
        val strip = (scroll as ViewGroup).getChildAt(0) as ViewGroup
        assertEquals("all tools and More live in one strip",
            tools.size + 1, strip.childCount)
        assertEquals("Sign rail order", tools + R.id.toolMore,
            (0 until strip.childCount).map { strip.getChildAt(it).id })

        // More exists for non-tool actions only: none of the tool names is in its sheet.
        screen.findViewById<View>(R.id.toolMore).performClick()
        val dialog = requireNotNull(ShadowDialog.getLatestDialog()) { "More opens" }
        val labels = mutableSetOf<String>()
        walk(dialog.window!!.decorView) { if (it is TextView) labels += it.text.toString() }
        listOf(
            R.string.stamp_tool_signature, R.string.stamp_tool_text, R.string.j34_date,
            R.string.stamp_tool_draw, R.string.stamp_tool_highlight, R.string.stamp_tool_stamp,
            R.string.stamp_tool_watermark, R.string.stamp_tool_page_numbers,
            R.string.stamp_tool_redact, R.string.stamp_suggest
        ).forEach { label ->
            assertFalse("'${app.getString(label)}' must not be in More",
                labels.contains(app.getString(label)))
        }
    }

    // ------------------------------------------------------------------ E1

    @Test
    fun `undo and redo are adjacent toolbar icons whose state follows the editor`() {
        val screen = screen()
        val toolbar = screen.findViewById<ViewGroup>(R.id.toolbar)
        val undo = requireNotNull(screen.findViewById<View>(R.id.undo)) { "undo is in the top bar" }
        val redo = requireNotNull(screen.findViewById<View>(R.id.redo)) { "redo is in the top bar" }
        var parent = undo.parent as? View
        while (parent != null && parent !== toolbar) parent = parent.parent as? View
        assertTrue("undo lives in the MaterialToolbar", parent === toolbar)
        parent = redo.parent as? View
        while (parent != null && parent !== toolbar) parent = parent.parent as? View
        assertTrue("redo lives in the MaterialToolbar", parent === toolbar)

        val minTouch = (48 * app.resources.displayMetrics.density).toInt()
        assertEquals("Undo", undo.contentDescription?.toString())
        assertEquals("Redo", redo.contentDescription?.toString())
        listOf(undo, redo).forEach {
            assertTrue("the icon keeps a 48 dp target", it.minimumWidth >= minTouch - 1 &&
                it.minimumHeight >= minTouch - 1)
        }
        assertFalse("undo starts disabled", undo.isEnabled)
        assertFalse("redo starts disabled", redo.isEnabled)
        assertEquals("disabled icons are dimmed", 0.38f, undo.alpha)
        assertEquals("disabled icons are dimmed", 0.38f, redo.alpha)

        addText(screen)
        assertTrue("an edit enables undo", undo.isEnabled)
        assertFalse("nothing to redo yet", redo.isEnabled)
        assertEquals(1f, undo.alpha)

        undo.performClick()
        assertFalse("undo is spent", undo.isEnabled)
        assertTrue("undo enables redo", redo.isEnabled)
        assertEquals(1f, redo.alpha)
        assertTrue("the mark is gone", screen.editor.marks().isEmpty())

        redo.performClick()
        assertEquals("redo restores the mark", 1, screen.editor.marks().size)
    }

    // ------------------------------------------------------------------ E4

    @Test
    fun `arming Draw or Highlight hides text chrome without changing selection or history`() {
        for (id in listOf(R.id.toolDraw, R.id.toolHighlight)) {
            val screen = screen()
            val selection = addText(screen)
            val marks = screen.editor.marks().toList()
            val bar = screen.findViewById<View>(R.id.textFormatBar)
            val delete = screen.findViewById<View>(R.id.deleteMark)
            assertEquals(View.VISIBLE, bar.visibility)
            assertEquals(View.VISIBLE, delete.visibility)

            screen.findViewById<View>(id).performClick()
            assertEquals(View.VISIBLE, screen.findViewById<View>(R.id.hint).visibility)
            assertEquals(View.GONE, bar.visibility)
            assertEquals(View.GONE, delete.visibility)
            assertEquals(selection, screen.editor.selected)
            assertEquals(marks, screen.editor.marks())
            assertTrue(screen.editor.undo())
            assertTrue(screen.editor.marks().isEmpty())
        }
    }

    @Test
    fun `the format bar is docked in layout and shown only for a selected Text mark`() {
        val screen = screen()
        val bar = screen.findViewById<View>(R.id.textFormatBar)
        val controls = screen.findViewById<View>(R.id.textFormatControls)
        val row = screen.findViewById<View>(R.id.stampToolRow)
        val pager = screen.findViewById<View>(R.id.pageNav)
        assertEquals("no floating bar over the paper", View.GONE, bar.visibility)

        addText(screen)
        assertEquals("a selected Text mark shows the bar", View.VISIBLE, bar.visibility)
        val root = bar.parent as ViewGroup
        val barAt = root.indexOfChild(bar)
        assertTrue("the bar is below the page/pager", barAt > root.indexOfChild(pager))
        assertTrue("the bar is above the tool rail", barAt < root.indexOfChild(row))
        assertEquals("344 dp wide", (344 * app.resources.displayMetrics.density).toInt(),
            controls.layoutParams.width)
        assertEquals("48 dp tall", (48 * app.resources.displayMetrics.density).toInt(),
            controls.layoutParams.height)

        // A selected non-text mark never shows a text toolbar.
        val redact = screen.editor.add(PageStamp.Mark.Redact(PageStamp.Box(0.2f, 0.3f, 0.5f, 0.4f)))
        screen.editor.select(redact)
        screen.refresh()
        assertEquals("a Redact selection hides the bar", View.GONE, bar.visibility)
    }

    @Test
    fun `colour swatches change one undoable value and undo restores it`() {
        val screen = screen()
        addText(screen)
        val bar = screen.findViewById<View>(R.id.textFormatBar)
        assertEquals(View.VISIBLE, bar.visibility)
        assertEquals("black is selected for a black mark", View.VISIBLE,
            screen.findViewById<View>(R.id.formatBlackRing).visibility)

        screen.findViewById<View>(R.id.formatBlue).performClick()
        var mark = screen.editor.marks().single() as PageStamp.Mark.Text
        assertEquals(0xFF145A9E.toInt(), mark.color)
        assertEquals("the selected swatch keeps its true fill and shows the ring",
            View.VISIBLE, screen.findViewById<View>(R.id.formatBlueRing).visibility)
        assertEquals("the old swatch clears", View.GONE,
            screen.findViewById<View>(R.id.formatBlackRing).visibility)
        assertTrue("the selection is spoken as selected",
            screen.findViewById<View>(R.id.formatBlue).contentDescription.toString()
                .contains(app.getString(R.string.stamp_format_color_blue)) &&
                screen.findViewById<View>(R.id.formatBlue).isSelected)

        screen.findViewById<View>(R.id.undo).performClick()
        mark = screen.editor.marks().single() as PageStamp.Mark.Text
        assertEquals("one undo restores the previous colour", TEXT_BLACK, mark.color)

        screen.findViewById<View>(R.id.redo).performClick()
        mark = screen.editor.marks().single() as PageStamp.Mark.Text
        assertEquals("redo reapplies it", 0xFF145A9E.toInt(), mark.color)
    }

    @Test
    fun `a colour outside the palette selects no swatch and is never recoloured silently`() {
        val screen = screen()
        addText(screen, color = 0xFF123456.toInt())
        listOf(R.id.formatBlackRing, R.id.formatBlueRing, R.id.formatRedRing, R.id.formatTealRing)
            .forEach { assertEquals("no palette swatch claims an unknown colour",
                View.GONE, screen.findViewById<View>(it).visibility) }
        assertEquals("the mark is untouched", 0xFF123456.toInt(),
            (screen.editor.marks().single() as PageStamp.Mark.Text).color)
    }

    @Test
    fun `alignment is exclusive, one undoable step, and undo restores the previous value`() {
        val screen = screen()
        addText(screen)
        assertTrue("left is selected for a left mark",
            screen.findViewById<View>(R.id.formatAlignLeft).isSelected)

        screen.findViewById<View>(R.id.formatAlignCenter).performClick()
        var mark = screen.editor.marks().single() as PageStamp.Mark.Text
        assertEquals(PageStamp.TextAlign.CENTER, mark.align)
        assertTrue(screen.findViewById<View>(R.id.formatAlignCenter).isSelected)
        assertFalse(screen.findViewById<View>(R.id.formatAlignLeft).isSelected)

        screen.findViewById<View>(R.id.undo).performClick()
        mark = screen.editor.marks().single() as PageStamp.Mark.Text
        assertEquals("one undo restores left", PageStamp.TextAlign.LEFT, mark.align)
    }

    // ------------------------------------------------------------------ state contract

    @Test
    fun `setTextColor and setTextAlign each push exactly one undo step`() {
        val state = StampEditorState(1)
        state.add(
            PageStamp.Mark.Text(
                "Two\nlines", PageStamp.Box(0.1f, 0.1f, 0.8f, 0.3f),
                color = TEXT_BLACK, align = PageStamp.TextAlign.LEFT
            )
        )
        assertTrue(state.setTextColor(0, 0xFF006873.toInt()))
        assertFalse("an unchanged colour adds no step", state.setTextColor(0, 0xFF006873.toInt()))
        assertTrue(state.setTextAlign(0, PageStamp.TextAlign.RIGHT))
        assertFalse("an unchanged alignment adds no step",
            state.setTextAlign(0, PageStamp.TextAlign.RIGHT))

        assertTrue(state.undo())
        var mark = state.marks().single() as PageStamp.Mark.Text
        assertEquals("the alignment step is undone alone", PageStamp.TextAlign.LEFT, mark.align)
        assertEquals("the colour is still the new one", 0xFF006873.toInt(), mark.color)

        assertTrue(state.undo())
        mark = state.marks().single() as PageStamp.Mark.Text
        assertEquals("the colour step is undone alone", TEXT_BLACK, mark.color)
        assertTrue("the add step still remains", state.canUndo)
    }

    @Test
    fun `formatting ignores a mark that is not Text`() {
        val state = StampEditorState(1)
        state.add(PageStamp.Mark.Redact(PageStamp.Box(0.1f, 0.1f, 0.4f, 0.2f)))
        assertFalse(state.setTextColor(0, Color.BLUE))
        assertFalse(state.setTextAlign(0, PageStamp.TextAlign.CENTER))
        assertTrue("only the add remains in history", state.undo())
        assertTrue(state.marks().isEmpty())
        assertFalse("formatting added no step", state.canUndo)
    }

    private companion object {
        const val TEXT_BLACK = 0xFF000000.toInt()
    }
}
