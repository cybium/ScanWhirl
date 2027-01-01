package com.scanwhirl.app.ui.shell

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.store.DocFixtures
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.ui.DocumentViewerActivity
import com.scanwhirl.app.ui.kit.ToolTile
import com.scanwhirl.app.util.Prefs
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [24], qualifiers = "w320dp-h568dp-xhdpi")
class MuseCompactLibraryTest {
    private lateinit var app: Application
    private val originalIo = LibraryScreen.ioDispatcher

    @Before fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        RuntimeEnvironment.setFontScale(1f)
        Prefs.resetQuickTools(app)
        Prefs.setIndexBackfillDone(app, true)
        LibraryScreen.ioDispatcher = Dispatchers.Unconfined
    }

    @After fun tearDown() {
        LibraryScreen.ioDispatcher = originalIo
        RuntimeEnvironment.setFontScale(1f)
        Prefs.resetQuickTools(app)
    }

    private fun launch(widthDp: Int = 320, heightDp: Int = 496, check: (ShellActivity) -> Unit) {
        ActivityScenario.launch(ShellActivity::class.java).use { scenario ->
            scenario.onActivity { a ->
                val root = a.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
                val density = a.resources.displayMetrics.density
                // Compact portrait with 24dp status + 48dp system navigation reserved.
                // Compare the document to the actual app dock, never an XML pixel coordinate.
                val w = (widthDp * density).toInt()
                val h = (heightDp * density).toInt()
                repeat(3) {
                    shadowOf(Looper.getMainLooper()).idle()
                    root.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
                    root.layout(0, 0, w, h)
                }
                check(a)
            }
        }
    }

    private fun onFirstScreen(a: ShellActivity, v: View) {
        val box = Rect()
        assertTrue("must be visible before scrolling", v.getGlobalVisibleRect(box))
        assertTrue("must have readable bounds", v.width > 0 && v.height > 0)
        assertEquals("left/right clipped", v.width, box.width())
        assertEquals("top/bottom clipped", v.height, box.height())
        val dock = Rect()
        assertTrue(a.findViewById<View>(R.id.swShellNav).getGlobalVisibleRect(dock))
        assertTrue("first-screen content must clear the real dock: $box vs $dock", box.bottom <= dock.top)
    }

    @Test
    @Config(sdk = [35], qualifiers = "en-w320dp-h568dp-xhdpi")
    fun `enlarged English header leaves the document name visible`() {
        RuntimeEnvironment.setFontScale(1.3f)
        DocFixtures.saved(ScanRepository(app), app, pages = 1, name = "Receipt 42")
        launch(heightDp = 528) { a ->
            val mark = a.findViewById<View>(R.id.swBrandMark)
            val language = a.findViewById<TextView>(R.id.swLanguageChip)
            val title = a.findViewById<ViewGroup>(R.id.swDocList).getChildAt(0)
                .findViewById<TextView>(R.id.swDocName)
            val logo = Rect()
            val action = Rect()
            assertTrue(mark.getGlobalVisibleRect(logo) && language.getGlobalVisibleRect(action))
            assertTrue("header actions share the logo row", logo.centerY() in action.top..action.bottom)
            onFirstScreen(a, language)
            onFirstScreen(a, title)
        }
    }

    private fun proveQuickLabelsFit(cells: List<ToolTile>) {
        cells.forEach { cell ->
            val label = cell.labelView
            val layout = requireNotNull(label.layout)
            val value = label.text.toString()
            assertEquals("no clipped characters in $value", value.length, layout.getLineEnd(layout.lineCount - 1))
            for (line in 0 until layout.lineCount) {
                assertEquals("no ellipsis in $value", 0, layout.getEllipsisCount(line))
                assertTrue("$value stays inside its measured cell",
                    layout.getLineMax(line) <= label.width - label.totalPaddingLeft - label.totalPaddingRight + 1f)
                // A line may wrap at a space, never through the middle of a word.
                val end = layout.getLineEnd(line)
                if (line < layout.lineCount - 1 && end > 0 && end < value.length) {
                    assertTrue("mid-word wrap in '$value' at $end",
                        value[end - 1].isWhitespace() || value[end].isWhitespace())
                }
            }
            assertTrue(cell.width >= 48 * cell.resources.displayMetrics.density)
            assertTrue(cell.height >= 48 * cell.resources.displayMetrics.density)
        }
    }

    private fun proveIndependentShelfActions(a: ShellActivity) {
        val catalogue = a.findViewById<View>(R.id.swQuickImport)
        val customize = a.findViewById<TextView>(R.id.swQuickEdit)
        onFirstScreen(a, catalogue)
        onFirstScreen(a, customize)
        assertEquals("exact inline row", catalogue.parent, customize.parent)
        val firstChild = (customize.parent as ViewGroup).getChildAt(0)
        val label = if (firstChild === catalogue) {
            val shelf = a.findViewById<View>(R.id.swQuickRow)
            val rail = Rect().also { assertTrue(shelf.getGlobalVisibleRect(it)) }
            val tools = Rect().also { assertTrue(catalogue.getGlobalVisibleRect(it)) }
            assertTrue("one row, no overlap", tools.centerY() in rail.top..rail.bottom && rail.right <= tools.left)
            (catalogue as ViewGroup).getChildAt(1) as TextView
        } else firstChild as TextView
        onFirstScreen(a, label)
        val layout = requireNotNull(label.layout)
        assertTrue("the utility label is whole",
            layout.lineCount > 0 && layout.getLineEnd(layout.lineCount - 1) == label.text.length)
        val first = Rect()
        val second = Rect()
        assertTrue(catalogue.getGlobalVisibleRect(first) && customize.getGlobalVisibleRect(second))
        val min = com.scanwhirl.app.ui.kit.SwStyle.dp(a, 48f)
        assertTrue(catalogue.isClickable && catalogue.isFocusable && first.width() >= min && first.height() >= min)
        assertTrue(customize.isClickable && customize.isFocusable && second.width() >= min && second.height() >= min)
        val gap = maxOf(second.left - first.right, first.left - second.right)
        assertTrue("the independent outlines do not touch: $first, $second",
            gap >= com.scanwhirl.app.ui.kit.SwStyle.dp(a, com.scanwhirl.app.ui.kit.SwStyle.INDEPENDENT_ACTION_GAP_DP))
        assertEquals(a.getString(R.string.edit), customize.text.toString())
        assertEquals(a.getString(R.string.cb_customize_desc), customize.contentDescription.toString())
    }

    private fun proveDocumentFirst() {
        val name = if (app.resources.configuration.locales[0].language == "hi") "रसीद 42" else "Receipt 42"
        val id = DocFixtures.saved(ScanRepository(app), app, pages = 1, name = name)
        launch { a ->
            val card = a.findViewById<ViewGroup>(R.id.swDocList).getChildAt(0)
            val title = card.findViewById<TextView>(R.id.swDocName)
            assertEquals(name, title.text.toString())
            onFirstScreen(a, title)
            val scrolling = a.findViewById<HorizontalScrollView>(R.id.swQuickRow)
            val strip = scrolling.getChildAt(0) as LinearLayout
            val cells = (0 until strip.childCount).map { strip.getChildAt(it) as ToolTile }
            assertEquals(Prefs.DEFAULT_QUICK_TOOLS, cells.map { it.tool!!.id })
            cells.forEach { onFirstScreen(a, it) }
            proveQuickLabelsFit(cells)
            proveIndependentShelfActions(a)
            assertTrue(card.performClick())
            val opened = shadowOf(a).nextStartedActivity
            assertNotNull("open the visible item's real viewer", opened)
            assertEquals(DocumentViewerActivity::class.java.name, opened.component!!.className)
            assertEquals(id, opened.getStringExtra(DocumentViewerActivity.EXTRA_DOC_ID))
        }
    }

    @Test fun fileNameAndFourShortcutsFitBeforeScrolling() = proveDocumentFirst()

    @Test @Config(qualifiers = "hi-w320dp-h568dp-xhdpi")
    fun hindiFileNameAndFourShortcutsFitBeforeScrolling() = proveDocumentFirst()

    @Test fun largerTextAndCustomOrderStayReachableWithoutASecondRow() {
        val custom = listOf("read_text", "to_word", "protect", "merge", "compress", "sign")
        Prefs.setQuickTools(app, custom)
        DocFixtures.saved(ScanRepository(app), app, pages = 1, name = "Sample")
        RuntimeEnvironment.setFontScale(2f)
        launch { a ->
            val row = a.findViewById<HorizontalScrollView>(R.id.swQuickRow)
            val strip = row.getChildAt(0) as LinearLayout
            val cells = (0 until strip.childCount).map { strip.getChildAt(it) }
            assertEquals(LinearLayout.HORIZONTAL, strip.orientation)
            assertEquals(custom, cells.filterIsInstance<ToolTile>().map { it.tool!!.id })
            assertEquals(com.scanwhirl.app.util.FontScaleCap.apply(2f),
                a.resources.configuration.fontScale, 0.001f)
            proveQuickLabelsFit(cells.filterIsInstance<ToolTile>())
            onFirstScreen(a, a.findViewById(R.id.swQuickImport))
            onFirstScreen(a, a.findViewById(R.id.swQuickEdit))
            assertEquals(1, cells.map { it.top }.distinct().size)
            val last = cells.last()
            assertTrue("an overflowing shelf has more to the right", row.canScrollHorizontally(1))
            row.scrollTo(strip.width, 0)
            val rect = Rect()
            assertTrue("last shortcut is reachable", last.getGlobalVisibleRect(rect))
            assertEquals("last shortcut fully inside shelf", last.width, rect.width())
            assertTrue(a.findViewById<View>(R.id.swNavTools).performClick())
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(a.findViewById<View>(R.id.swToolsBody).isShown)
        }
    }

    @Test @Config(sdk = [35], qualifiers = "en-w360dp-h740dp-xhdpi")
    fun normalEnglishHasFullQuickLabelsAndSeparateUtilityActions() = proveModernLibraryAt(360)

    @Test @Config(sdk = [35], qualifiers = "hi-w360dp-h740dp-xhdpi")
    fun normalHindiHasFullQuickLabelsAndSeparateUtilityActions() = proveModernLibraryAt(360)

    private fun revealShortcuts(a: ShellActivity) {
        val toggle = a.findViewById<View>(R.id.quickDisclosure)
        onFirstScreen(a, toggle)
        assertFalse(a.findViewById<View>(R.id.swQuickRow).isShown)
        assertTrue(toggle.performClick())
        val root = a.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
        shadowOf(Looper.getMainLooper()).idle()
        root.measure(View.MeasureSpec.makeMeasureSpec(root.width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(root.height, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, root.measuredWidth, root.measuredHeight)
        assertTrue(a.findViewById<View>(R.id.swQuickRow).isShown)
    }

    private fun proveModernLibraryAt(width: Int) {
        DocFixtures.saved(ScanRepository(app), app, pages = 1, name = "Filed note")
        launch(width, 740) { a ->
            revealShortcuts(a)
            val shelf = a.findViewById<HorizontalScrollView>(R.id.swQuickRow)
            val strip = shelf.getChildAt(0) as LinearLayout
            val cells = (0 until strip.childCount).map { strip.getChildAt(it) }.filterIsInstance<ToolTile>()
            proveQuickLabelsFit(cells)
            cells.forEach { onFirstScreen(a, it) }
            proveIndependentShelfActions(a)
            assertTrue(shelf.isScrollbarFadingEnabled)
        }
    }

    @Test @Config(sdk = [35], qualifiers = "en-w411dp-h820dp-xhdpi")
    fun modernLibraryKeepsDefaultCommandsAndARealFileAboveTheDock() = proveModernLibrary()

    @Test @Config(sdk = [35], qualifiers = "hi-rIN-w411dp-h820dp-xhdpi")
    fun modernHindiLibraryKeepsPurposefulCommandsAndARealFileAboveTheDock() = proveModernLibrary()

    private fun proveModernLibrary() {
        val id = DocFixtures.saved(ScanRepository(app), app, pages = 2, name = "Filed receipt")
        launch(411, 740) { a ->
            revealShortcuts(a)
            val shelf = a.findViewById<HorizontalScrollView>(R.id.swQuickRow)
            val row = shelf.getChildAt(0) as LinearLayout
            val density = a.resources.displayMetrics.density
            assertEquals(LinearLayout.HORIZONTAL, row.orientation)
            assertTrue("compact command rail, not document-sized tiles: ${shelf.height / density}dp",
                shelf.height <= 72 * density)
            val cells = (0 until row.childCount).map { row.getChildAt(it) }.filterIsInstance<ToolTile>()
            assertEquals(Prefs.DEFAULT_QUICK_TOOLS, cells.map { it.tool!!.id })
            proveQuickLabelsFit(cells)
            for (cell in cells) {
                onFirstScreen(a, cell)
                assertTrue(cell.width >= 48 * density && cell.height >= 48 * density)
                onFirstScreen(a, cell.labelView)
                val glyph = cell.iconView
                onFirstScreen(a, glyph)
                val paper = paintedBounds(glyph)
                assertTrue("the command artwork is substantial without growing its shelf: ${cell.tool!!.id}, $paper",
                    paper.width() >= 24 * density && paper.height() >= 24 * density)
            }
            val customize = a.findViewById<TextView>(R.id.swQuickEdit)
            assertEquals(a.getString(R.string.cb_customize_desc), customize.contentDescription)
            onFirstScreen(a, customize)
            assertTrue(customize.isFocusable && customize.isClickable && customize.width >= 48 * density)
            val catalogue = a.findViewById<View>(R.id.swQuickImport)
            // The catalogue and edit actions are always on screen, independent of the
            // horizontally scrolling personalized commands.
            onFirstScreen(a, catalogue)
            assertTrue(catalogue.isClickable && catalogue.isFocusable && catalogue.width >= 48 * density)
            onFirstScreen(a, customize)
            assertTrue("scroll indicators disappear while idle", shelf.isScrollbarFadingEnabled)

            val card = a.findViewById<ViewGroup>(R.id.swDocList).getChildAt(0)
            assertEquals("Filed receipt", card.findViewById<TextView>(R.id.swDocName).text.toString())
            onFirstScreen(a, card)
            val more = card.findViewById<View>(R.id.swDocMore)
            onFirstScreen(a, more)
            assertTrue("More remains a full target", more.width >= 48 * density && more.height >= 48 * density)
            val search = Rect().also {
                assertTrue(a.findViewById<View>(R.id.swHomeSearch).getGlobalVisibleRect(it))
            }
            val firstPaper = Rect().also { assertTrue(card.getGlobalVisibleRect(it)) }
            assertTrue("search to first document: ${(firstPaper.top - search.bottom) / density}dp",
                firstPaper.top - search.bottom <= 140 * density)
            assertTrue(card.performClick())
            val intent = requireNotNull(shadowOf(a).nextStartedActivity)
            assertEquals(id, intent.getStringExtra(DocumentViewerActivity.EXTRA_DOC_ID))
        }
    }

    @Test @Config(sdk = [35], qualifiers = "en-w411dp-h820dp-xhdpi")
    fun modernCustomCommandsScrollInSavedOrderWithoutGrowingIntoRows() {
        val custom = listOf("merge", "compress", "sign", "protect", "read_text", "to_word",
            "resize", "split", "extract", "form_ready", "pdf_to_images", "long_image")
        Prefs.setQuickTools(app, custom)
        DocFixtures.saved(ScanRepository(app), app, pages = 1, name = "Fictional saved page")
        launch(411, 740) { a ->
            val shelf = a.findViewById<HorizontalScrollView>(R.id.swQuickRow)
            val row = shelf.getChildAt(0) as LinearLayout
            val cells = (0 until row.childCount).map { row.getChildAt(it) }.filterIsInstance<ToolTile>()
            assertEquals(custom, cells.map { it.tool!!.id })
            val card = a.findViewById<ViewGroup>(R.id.swDocList).getChildAt(0)
            onFirstScreen(a, card)
            assertEquals(listOf(cells.first().top), cells.map { it.top }.distinct())
            assertTrue(shelf.canScrollHorizontally(1))
            assertTrue("overflow is signalled without a permanent scrollbar trough",
                shelf.isHorizontalFadingEdgeEnabled && shelf.isHorizontalScrollBarEnabled &&
                    shelf.isScrollbarFadingEnabled)
            onFirstScreen(a, a.findViewById(R.id.swQuickImport))
            onFirstScreen(a, a.findViewById(R.id.swQuickEdit))
            shelf.scrollTo(row.width, 0)
            onFirstScreen(a, cells.last())
            onFirstScreen(a, a.findViewById(R.id.swQuickImport))
            onFirstScreen(a, a.findViewById(R.id.swQuickEdit))
            onFirstScreen(a, card)
        }
    }

    private fun paintedBounds(icon: ImageView): Rect {
        val bitmap = Bitmap.createBitmap(icon.width, icon.height, Bitmap.Config.ARGB_8888)
        val coverage = Rect()
        try {
            icon.draw(Canvas(bitmap))
            for (y in 0 until bitmap.height) {
                for (x in 0 until bitmap.width) {
                    if ((bitmap.getPixel(x, y) ushr 24) >= 64) coverage.union(x, y, x + 1, y + 1)
                }
            }
            return coverage
        } finally {
            bitmap.recycle()
        }
    }

    @Test fun emptyLibraryKeepsScanAndImportInsteadOfQuickTools() {
        launch { a ->
            assertTrue(a.findViewById<View>(R.id.swHomeEmpty).isShown)
            assertFalse("there are no documents to search", a.findViewById<View>(R.id.swHomeSearch).isShown)
            assertFalse(a.findViewById<View>(R.id.swQuickRow).isShown)
            assertTrue(a.findViewById<View>(R.id.swNavScan).isShown)
            onFirstScreen(a, a.findViewById(R.id.swEmptyImport))
            assertNull(a.findViewById<View>(R.id.swEmptyTrust))
            onFirstScreen(a, a.findViewById(R.id.captureEnhance))
            onFirstScreen(a, a.findViewById(R.id.captureSearchable))
        }
    }

    @Test @Config(sdk = [35], qualifiers = "en-w320dp-h568dp-xhdpi")
    fun compactCaptureControlsChangeRealPreferences() {
        launch { a ->
            val enhance = a.findViewById<android.widget.CompoundButton>(R.id.captureEnhance)
            val search = a.findViewById<android.widget.CompoundButton>(R.id.captureSearchable)
            val before = Prefs.autoEnhanceScan(a)
            val searchable = Prefs.makeSearchable(a)
            enhance.performClick()
            search.performClick()
            assertEquals(!before, Prefs.autoEnhanceScan(a))
            assertEquals(!searchable, Prefs.makeSearchable(a))
            enhance.performClick()
            search.performClick()
        }
    }
}
