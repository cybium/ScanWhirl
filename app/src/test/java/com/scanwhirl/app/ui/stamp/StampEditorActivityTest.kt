package com.scanwhirl.app.ui.stamp
import com.scanwhirl.app.util.ResetDialogShadowsRule
import org.junit.Rule

import android.app.Application
import android.content.Intent
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.model.OcrLine
import com.scanwhirl.app.model.OcrPage
import com.scanwhirl.app.store.DocFixtures
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.util.PageStamp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

/**
 * L5 Phase B: the Stamp editor screen. The engine is covered by PageStampTest; here the
 * screen's contract: the page strip, the tool row (no dead button), the armed draw modes,
 * undo/redo, Suggest and the "Save as new copy" action.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class StampEditorActivityTest {


    @get:Rule val resetDialogShadows = ResetDialogShadowsRule()
    private val context: Application
        get() = ApplicationProvider.getApplicationContext()

    private val repo get() = ScanRepository(context)

    private fun activity(id: String, tool: String? = null): StampEditorActivity {
        val intent = Intent(context, StampEditorActivity::class.java)
            .putExtra(StampEditorActivity.EXTRA_DOC_ID, id)
            .putExtra(StampEditorActivity.EXTRA_TOOL, tool)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return Robolectric.buildActivity(StampEditorActivity::class.java, intent).setup().get()
    }

    @Test
    fun `the page strip moves through the document`() {
        val id = DocFixtures.saved(repo, context, pages = 2)
        val screen = activity(id)

        assertEquals(2, screen.editor.pageCount)
        val counter = screen.findViewById<TextView>(R.id.pageIndicator)
        assertEquals("1 / 2", counter.text.toString())
        assertEquals(screen.getString(R.string.kit_page_of, 1, 2), counter.contentDescription.toString())
        assertFalse("Stamp's count is not a Go to page button", counter.isClickable)
        assertTrue(screen.findViewById<android.view.View>(R.id.nextPage).isEnabled)
        assertFalse(screen.findViewById<android.view.View>(R.id.prevPage).isEnabled)

        screen.findViewById<android.view.View>(R.id.nextPage).performClick()
        assertEquals(1, screen.editor.currentPage)
        assertEquals("2 / 2", counter.text.toString())
        assertFalse(counter.isClickable)

        screen.findViewById<android.view.View>(R.id.prevPage).performClick()
        assertEquals(0, screen.editor.currentPage)
    }

    @Test
    fun `every tool button is wired and armed modes are real`() {
        val id = DocFixtures.saved(repo, context, pages = 1)
        val screen = activity(id)
        val tools = listOf(
            R.id.toolSignature, R.id.toolText, R.id.toolDraw, R.id.toolHighlight,
            R.id.toolWatermark, R.id.toolPageNumbers, R.id.toolStamp, R.id.toolRedact,
            R.id.toolSuggest
        )
        tools.forEach { toolId ->
            val button = screen.findViewById<android.view.View>(toolId)
            assertTrue("tool $toolId must be enabled", button.isEnabled)
            assertTrue("tool $toolId must do something", button.hasOnClickListeners())
        }

        val sign = screen.findViewById<android.view.View>(R.id.toolSignature)
        val signIcon = sign.findViewById<ImageView>(R.id.swStripIcon)
        assertEquals(R.drawable.ic_library_quick_sign, shadowOf(signIcon.drawable).createdFromResId)
        assertEquals(screen.getString(R.string.ed14_sign),
            sign.findViewById<TextView>(R.id.swStripLabel).text.toString())

        screen.findViewById<android.view.View>(R.id.toolDraw).performClick()
        assertEquals(StampCanvasView.Tool.DRAW, screen.findViewById<StampCanvasView>(R.id.canvas).tool)
        assertEquals(android.view.View.VISIBLE, screen.findViewById<android.view.View>(R.id.hint).visibility)

        screen.findViewById<android.view.View>(R.id.toolRedact).performClick()
        assertEquals(StampCanvasView.Tool.REDACT, screen.findViewById<StampCanvasView>(R.id.canvas).tool)
    }

    @Test
    fun `a redaction box becomes a mark and undo redo step through it`() {
        val id = DocFixtures.saved(repo, context, pages = 1)
        val screen = activity(id)
        val canvas = screen.findViewById<StampCanvasView>(R.id.canvas)
        screen.findViewById<android.view.View>(R.id.toolRedact).performClick()

        canvas.listener?.onBox(
            StampCanvasView.Tool.REDACT,
            PageStamp.Box(0.1f, 0.1f, 0.6f, 0.3f)
        )

        assertEquals(1, screen.editor.marks().size)
        assertTrue(screen.editor.marks().single() is PageStamp.Mark.Redact)
        assertTrue("save is available", screen.findViewById<android.view.View>(R.id.saveCopy).isEnabled)
        assertTrue("delete is available", screen.findViewById<android.view.View>(R.id.deleteMark).isEnabled)

        screen.findViewById<android.view.View>(R.id.undo).performClick()
        assertTrue(screen.editor.marks().isEmpty())
        assertFalse(screen.findViewById<android.view.View>(R.id.saveCopy).isEnabled)

        screen.findViewById<android.view.View>(R.id.redo).performClick()
        assertEquals(1, screen.editor.marks().size)
    }

    @Test
    fun `a redaction requires check before saving without a premature permanence claim`() {
        val id = DocFixtures.saved(repo, context, pages = 1)
        val screen = activity(id)
        val canvas = screen.findViewById<StampCanvasView>(R.id.canvas)
        screen.findViewById<android.view.View>(R.id.toolRedact).performClick()
        canvas.listener?.onBox(
            StampCanvasView.Tool.REDACT,
            PageStamp.Box(0.1f, 0.1f, 0.6f, 0.3f)
        )
        val before = repo.listDocuments().size

        screen.findViewById<android.view.View>(R.id.saveCopy).performClick()

        val sheet = requireNotNull(ShadowDialog.getLatestDialog()) { "a review sheet opens" }
        assertEquals(context.getString(R.string.j34_check_title),
            sheet.findViewById<TextView>(R.id.swSheetTitle).text.toString())
        assertFalse("unchecked review cannot save", sheet.findViewById<android.view.View>(R.id.swSheetPrimary).isEnabled)
        assertEquals(
            "nothing is written before the user confirms",
            before,
            repo.listDocuments().size
        )
    }

    @Test
    fun `page numbers apply to every page as one undo step`() {
        val id = DocFixtures.saved(repo, context, pages = 3)
        val screen = activity(id)
        screen.findViewById<android.view.View>(R.id.toolPageNumbers).performClick()

        for (page in 0 until 3) assertEquals(1, screen.editor.marks(page).size)
        assertTrue(screen.editor.marks(0).single() is PageStamp.Mark.PageNumber)

        screen.findViewById<android.view.View>(R.id.undo).performClick()
        for (page in 0 until 3) assertTrue(screen.editor.marks(page).isEmpty())
    }

    @Test
    fun `text sheet adds the typed text`() {
        val id = DocFixtures.saved(repo, context, pages = 1)
        val screen = activity(id)
        screen.findViewById<android.view.View>(R.id.toolText).performClick()

        val sheet = requireNotNull(ShadowDialog.getLatestDialog()) { "a text sheet opens" }
        val input = sheet.findViewById<EditText>(R.id.stampTextInput)!!
        input.setText("SELF-ATTESTED")
        sheet.findViewById<android.view.View>(R.id.swSheetPrimary)!!.performClick()

        val mark = screen.editor.marks().single() as PageStamp.Mark.Text
        assertEquals("SELF-ATTESTED", mark.text)
    }

    @Test
    fun `suggest opens candidate search without applying uninspected boxes`() {
        val id = DocFixtures.saved(repo, context, pages = 1)
        val doc = requireNotNull(repo.getDocument(id))
        val page = doc.pageFiles.single()
        val (width, height) = com.scanwhirl.app.util.PageReplace.bounds(page)!!
        repo.ocrStore.putPage(
            id,
            page.name,
            "Aadhaar 1234 5678 9012",
            OcrPage(width, height, listOf(OcrLine("Aadhaar 1234 5678 9012", 10, 10, width - 10, 40)))
        )

        val screen = activity(id)
        screen.findViewById<android.view.View>(R.id.toolSuggest).performClick()

        assertTrue("search never auto-applies candidates", screen.editor.marks().isEmpty())
        val sheet = requireNotNull(ShadowDialog.getLatestDialog())
        assertEquals(context.getString(R.string.find_title),
            sheet.findViewById<TextView>(R.id.swSheetTitle).text.toString())
    }

    @Test
    fun `the requested tool is armed on launch`() {
        val id = DocFixtures.saved(repo, context, pages = 1)
        val screen = activity(id, StampEditorActivity.TOOL_HIGHLIGHT)
        assertEquals(
            StampCanvasView.Tool.HIGHLIGHT,
            screen.findViewById<StampCanvasView>(R.id.canvas).tool
        )
    }

    @Test
    fun `the first back with unsaved marks asks to discard`() {
        val id = DocFixtures.saved(repo, context, pages = 1)
        val screen = activity(id)
        screen.editor.add(PageStamp.Mark.Redact(PageStamp.Box(0.1f, 0.1f, 0.5f, 0.3f)))

        screen.onBackPressedDispatcher.onBackPressed()

        val sheet = requireNotNull(ShadowDialog.getLatestDialog()) { "the prompt must open on the first Back" }
        assertEquals(
            context.getString(R.string.j34_save_changes),
            sheet.findViewById<TextView>(R.id.swSheetTitle)?.text?.toString()
        )
        assertFalse("the editor must stay open behind the prompt", screen.isFinishing)
    }

    @Test
    fun `back with no marks closes at once`() {
        val id = DocFixtures.saved(repo, context, pages = 1)
        val screen = activity(id)

        screen.onBackPressedDispatcher.onBackPressed()

        assertTrue("no marks: Back closes the editor", screen.isFinishing)
        assertNull("no prompt without edits", ShadowDialog.getLatestDialog())
    }

    @Test
    fun `the stamp tool row is a horizontal scroll strip with every tool`() {
        val id = DocFixtures.saved(repo, context, pages = 1)
        val screen = activity(id)
        val row = screen.findViewById<android.widget.LinearLayout>(R.id.stampToolRow)
        // T2: 1.3.0's horizontal row replaces the old Sign/Text/Date + More rail.
        assertEquals(
            "the tool row spans the editor",
            android.view.ViewGroup.LayoutParams.MATCH_PARENT, row.layoutParams.width
        )
        val scroll = requireNotNull(row.findViewById<android.widget.HorizontalScrollView>(R.id.swStripScroll))
        val tools = listOf(
            R.id.toolSignature, R.id.toolText, R.id.toolDate, R.id.toolDraw,
            R.id.toolHighlight, R.id.toolStamp, R.id.toolWatermark, R.id.toolPageNumbers,
            R.id.toolRedact, R.id.toolSuggest
        )
        val minTouch = (android.util.TypedValue.applyDimension(
            android.util.TypedValue.COMPLEX_UNIT_DIP, 48f, context.resources.displayMetrics
        )).toInt()
        val density = context.resources.displayMetrics.density
        tools.forEach { toolId ->
            val cell = requireNotNull(screen.findViewById<android.view.View>(toolId)) {
                "tool $toolId must be in the row"
            }
            assertTrue("tool $toolId must be inside the scroll strip", isInside(cell, scroll))
            assertEquals("tool $toolId must be visible", android.view.View.VISIBLE, cell.visibility)
            assertEquals("every tool keeps the same 72 dp cell",
                (72 * density).toInt(), cell.layoutParams.width)
            assertTrue("tool $toolId keeps a 48 dp target", cell.minimumHeight >= minTouch - 1)
        }
        // More still exists, but only for non-tool actions.
        assertNotNull("More is available for non-tool actions",
            screen.findViewById<android.view.View>(R.id.toolMore))
        val child = scroll.findViewById<android.view.ViewGroup>(R.id.swStripContent)
        assertEquals("all tools and More live in one strip", tools.size + 1, child.childCount)
    }

    private fun isInside(child: android.view.View, ancestor: android.view.View): Boolean {
        var parent = child.parent as? android.view.View
        while (parent != null) {
            if (parent === ancestor) return true
            parent = parent.parent as? android.view.View
        }
        return false
    }

    @Test
    fun `a locked document is refused`() {
        val id = DocFixtures.locked(repo, context)
        val screen = activity(id)
        assertTrue("the editor must close on a protected document", screen.isFinishing)
    }
    @Test
    fun drawnMarksKeepTheirExactGeometry() {
        val id = DocFixtures.saved(repo, context, pages = 2)
        val screen = activity(id)
        val canvas = screen.findViewById<StampCanvasView>(R.id.canvas)
        val seed = PageStamp.Mark.Text("Fixture", PageStamp.Box(0.1f, 0.05f, 0.4f, 0.09f))
        screen.editor.add(seed)
        val first = PageStamp.Box(0.1f, 0.2f, 0.4f, 0.25f)
        val second = PageStamp.Box(0.8f, 0.8f, 0.98f, 0.99f)
        val highlight = PageStamp.Box(0.2f, 0.4f, 0.6f, 0.45f)
        val strokes = listOf(PageStamp.Stroke(listOf(PageStamp.Point(0.01f, 0.9f), PageStamp.Point(0.99f, 0.92f))))
        canvas.listener!!.onBox(StampCanvasView.Tool.REDACT, first)
        canvas.listener!!.onBox(StampCanvasView.Tool.REDACT, second)
        canvas.listener!!.onBox(StampCanvasView.Tool.HIGHLIGHT, highlight)
        canvas.listener!!.onFreehand(strokes)
        val expected = listOf(seed, PageStamp.Mark.Redact(first), PageStamp.Mark.Redact(second),
            PageStamp.Mark.Highlight(highlight), PageStamp.Mark.Freehand(strokes))
        assertEquals(expected, screen.editor.marks())
        screen.findViewById<android.view.View>(R.id.undo).performClick()
        assertEquals(expected.dropLast(1), screen.editor.marks())
        screen.findViewById<android.view.View>(R.id.redo).performClick()
        assertEquals(expected, screen.editor.marks())
        screen.findViewById<android.view.View>(R.id.nextPage).performClick()
        canvas.listener!!.onBox(StampCanvasView.Tool.REDACT, second)
        assertEquals(listOf(PageStamp.Mark.Redact(second)), screen.editor.marks())
        val source = requireNotNull(repo.getDocument(id))
        val originalPdf = source.pdfFile.readBytes()
        val originalPages = source.pageFiles.map { it.readBytes() }
        val copy = kotlinx.coroutines.runBlocking { repo.stampDocument(id, screen.editor.edits(), null) }
        for ((pageIndex, boxes) in listOf(listOf(first, second), listOf(second)).withIndex()) {
            val bitmap = requireNotNull(android.graphics.BitmapFactory.decodeFile(copy.pageFiles[pageIndex].path))
            try {
                for (box in boxes) {
                    val color = bitmap.getPixel(((box.left + box.right) * bitmap.width / 2).toInt(),
                        ((box.top + box.bottom) * bitmap.height / 2).toInt())
                    assertTrue("the saved pixel at the drawn center is black",
                        android.graphics.Color.red(color) < 20 &&
                            android.graphics.Color.green(color) < 20 && android.graphics.Color.blue(color) < 20)
                }
                val outside = bitmap.getPixel((bitmap.width * 0.15f).toInt(), (bitmap.height * 0.65f).toInt())
                assertTrue("adjacent unmarked quadrant remains blue", android.graphics.Color.blue(outside) > 150)
            } finally { bitmap.recycle() }
        }
        assertTrue(originalPdf.contentEquals(source.pdfFile.readBytes()))
        source.pageFiles.forEachIndexed { i, file -> assertTrue(originalPages[i].contentEquals(file.readBytes())) }
    }

}
