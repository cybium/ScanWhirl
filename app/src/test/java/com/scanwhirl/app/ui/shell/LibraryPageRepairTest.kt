package com.scanwhirl.app.ui.shell

import android.app.Application
import android.view.View
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.model.ScanDocument
import com.scanwhirl.app.store.DocFixtures
import com.scanwhirl.app.store.PageRepairStatus
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.ui.TrashActions
import com.scanwhirl.app.ui.kit.SwStyle
import com.scanwhirl.app.ui.kit.SwTool
import com.scanwhirl.app.ui.kit.ToolHost
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "en-w412dp-h915dp-xhdpi")
class LibraryPageRepairTest {
    private val app get() = ApplicationProvider.getApplicationContext<Application>()

    @Test fun oneOrdinaryLibraryActionOffersActualNameAndPageAndClearsWhenHidden() {
        val repo = ScanRepository(app)
        val id = DocFixtures.saved(repo, app, pages = 4, name = "Fictional assignment")
        val status = PageRepairStatus(id, "Fictional assignment", "page-key-4", 3, false)
        val opened = mutableListOf<PageRepairStatus>()
        val library = LibraryScreen(app, object : ToolHost {
            override fun open(tool: SwTool) = Unit
            override fun comingSoon(tool: SwTool) = Unit
        }, repo, object : LibraryScreen.Callbacks {
            override fun onScan() = Unit
            override fun onCreatePhotos() = Unit
            override fun onCreateImport() = Unit
            override fun onCreateIdCard() = Unit
            override fun onAllTools() = Unit
            override fun onOpenDoc(doc: ScanDocument) = Unit
            override fun onContinuePageRepair(status: PageRepairStatus) { opened += status }
            override fun onShareDoc(doc: ScanDocument) = Unit
            override fun onMoreDoc(doc: ScanDocument) = Unit
            override fun onShareDocs(docs: List<ScanDocument>) = Unit
            override fun onProRequired() = Unit
            override fun onMovedToTrash(moved: TrashActions.Moved) = Unit
        })
        library.reload()
        val row = library.findViewById<View>(R.id.prooflineContinuePageRepair)
        assertEquals(View.GONE, row.visibility)
        assertNull(row.contentDescription)
        library.bindRecentPageRepair(status)
        assertEquals(View.GONE, row.visibility) // Non-Library context cannot keep an offer.
        library.setPageRepairEnabled(true)
        assertEquals(View.GONE, row.visibility) // Nor can enabling revive an old status.
        library.bindRecentPageRepair(status.copy(name = "Wrong file"))
        assertEquals(View.GONE, row.visibility)
        library.bindRecentPageRepair(status)
        val width = SwStyle.dp(app, 412f)
        library.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), 0)
        library.layout(0, 0, width, library.measuredHeight)
        assertEquals(View.VISIBLE, row.visibility)
        assertTrue(row.isEnabled && row.isClickable && row.isFocusable)
        assertTrue(row.width >= SwStyle.dp(app, 48f) && row.height >= SwStyle.dp(app, 48f))
        assertEquals("Fictional assignment", row.findViewById<TextView>(R.id.prooflinePageRepairName).text.toString())
        assertEquals(app.getString(R.string.proofline_page_repair_position, 4),
            row.findViewById<TextView>(R.id.prooflinePageRepairPosition).text.toString())
        assertTrue(row.performClick())
        assertEquals(listOf(status), opened)

        library.searchInput.setText("assignment")
        assertEquals(View.GONE, row.visibility)
        assertNull(row.contentDescription)
        row.performClick()
        assertEquals(1, opened.size)
        library.searchInput.setText("")
        assertEquals(View.VISIBLE, row.visibility)
        library.setPageRepairEnabled(false)
        assertEquals(View.GONE, row.visibility)
        assertNull(row.contentDescription)
        assertEquals("", row.findViewById<TextView>(R.id.prooflinePageRepairName).text.toString())
        assertEquals("", row.findViewById<TextView>(R.id.prooflinePageRepairPosition).text.toString())
    }

    @Test fun ordinaryOwnershipGateRejectsProtectedChangedAndOutOfRangeBindings() {
        val repo = ScanRepository(app)
        val id = DocFixtures.saved(repo, app, pages = 2, name = "Lab notes")
        val doc = repo.listDocuments().single { it.id == id }
        val status = PageRepairStatus(id, doc.name, "page-key-2", 1, true)
        assertTrue(LibraryPageRepairView.matchesDocument(status, doc))
        assertFalse(LibraryPageRepairView.matchesDocument(status, doc.copy(isLocked = true)))
        assertFalse(LibraryPageRepairView.matchesDocument(status, doc.copy(isVaulted = true)))
        assertFalse(LibraryPageRepairView.matchesDocument(status, doc.copy(id = "different")))
        assertFalse(LibraryPageRepairView.matchesDocument(status, doc.copy(name = "Renamed")))
        assertFalse(LibraryPageRepairView.matchesDocument(status.copy(index = -1), doc))
        assertFalse(LibraryPageRepairView.matchesDocument(status.copy(index = 2), doc))
    }
}