package com.scanwhirl.app.ui.shell

import android.app.Application
import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.model.ScanDocument
import com.scanwhirl.app.store.DocFixtures
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.ui.TrashActions
import com.scanwhirl.app.ui.kit.SwStyle
import com.scanwhirl.app.ui.kit.SwTool
import com.scanwhirl.app.ui.kit.ToolHost
import com.scanwhirl.app.ui.kit.ToolJob
import org.junit.Assert.assertEquals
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
class OverhaulShellTest {
    private val app get() = ApplicationProvider.getApplicationContext<Application>()

    private val host = object : ToolHost {
        override fun open(tool: SwTool) = error("Unexpected legacy launch: ${tool.id}")
        override fun comingSoon(tool: SwTool) = error("Unexpected placeholder: ${tool.id}")
    }

    @Test fun packetEntryRequiresRealCallbackAndDoesNotDuplicateSearchRoutes() {
        val hub = ToolsHubScreen(app, host)
        assertNull(hub.findViewById<View>(R.id.prooflinePreparePacketAction))
        val readyIds = ToolsHubScreen.tiles(hub).map { it.tool?.id }
        var launches = 0
        hub.setPacketEntry { launches++ }
        layout(hub, app)
        val group = requireNotNull(ToolsHubScreen.cardTagged(hub, ToolJob.ORGANISE))
        val packet = requireNotNull(group.findViewById<View>(R.id.prooflinePreparePacketAction))
        assertTrue(packet.isEnabled && packet.isClickable && packet.isFocusable)
        val dp48 = SwStyle.dp(app, 48f)
        assertTrue(packet.width >= dp48 && packet.height >= dp48)
        assertEquals(readyIds, ToolsHubScreen.tiles(hub).map { it.tool?.id })
        assertTrue(packet.performClick())
        assertEquals(1, launches)

        hub.searchInput.setText("extract")
        assertNull(hub.findViewById<View>(R.id.prooflinePreparePacketAction))
        assertEquals(1, ToolsHubScreen.tiles(hub).count { it.tool?.id == "pages_by_range" })
        assertTrue(ToolsHubScreen.tiles(hub).none { it.tool?.id in setOf("split", "extract") })
        hub.clearSearch()
        assertTrue(hub.findViewById<View>(R.id.prooflinePreparePacketAction).isClickable)
        hub.setPacketEntry(null)
        assertNull(hub.findViewById<View>(R.id.prooflinePreparePacketAction))
        packet.performClick()
        assertEquals("a stale view cannot launch now", 1, launches)
    }

    @Test fun emptyOpticCannotCoverQueryOrRealRecordAndBothStartsRemainActions() {
        val repo = ScanRepository(app)
        var scans = 0
        var imports = 0
        var opened: ScanDocument? = null
        val library = LibraryScreen(app, host, repo, object : LibraryScreen.Callbacks {
            override fun onScan() { scans++ }
            override fun onCreatePhotos() = Unit
            override fun onCreateImport() { imports++ }
            override fun onCreateIdCard() = Unit
            override fun onAllTools() = Unit
            override fun onOpenDoc(doc: ScanDocument) { opened = doc }
            override fun onShareDoc(doc: ScanDocument) = Unit
            override fun onMoreDoc(doc: ScanDocument) = Unit
            override fun onShareDocs(docs: List<ScanDocument>) = Unit
            override fun onProRequired() = Unit
            override fun onMovedToTrash(moved: TrashActions.Moved) = Unit
        })
        library.reload()
        layout(library, app)
        val empty = library.findViewById<View>(R.id.swHomeEmpty)
        val artwork = requireNotNull(empty.findViewById<ImageView>(R.id.prooflineEmptyAperture))
        assertEquals(View.VISIBLE, empty.visibility)
        assertTrue(artwork.width >= SwStyle.dp(app, 120f) && artwork.height >= SwStyle.dp(app, 80f))
        assertTrue("the modern cover uses a wide frame without adding vertical bulk",
            artwork.width >= SwStyle.dp(app, 270f) && artwork.height <= SwStyle.dp(app, 112f))
        assertNull("a global tint would flatten the paper and both palette inks", artwork.imageTintList)
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, artwork.importantForAccessibility)
        assertEquals(app.getString(R.string.proofline_empty_title),
            empty.findViewById<TextView>(R.id.swEmptyTitle).text.toString())
        val scan = empty.findViewById<View>(R.id.swEmptyScan)
        val bringFile = empty.findViewById<View>(R.id.swEmptyImport)
        for (start in listOf(scan, bringFile)) {
            assertTrue(start.isClickable && start.isFocusable)
            assertTrue(start.width >= SwStyle.dp(app, 48f) && start.height >= SwStyle.dp(app, 48f))
            assertTrue(start.performClick())
        }
        assertEquals(1, scans)
        assertEquals(1, imports)

        library.searchInput.setText("missing fictional record")
        assertEquals(View.GONE, empty.visibility)
        assertEquals(View.VISIBLE, library.findViewById<View>(R.id.swNoMatches).visibility)
        library.searchInput.setText("")
        assertEquals(View.VISIBLE, empty.visibility)

        val id = DocFixtures.saved(repo, app, pages = 1, name = "Proofline sample")
        library.reload()
        layout(library, app)
        assertEquals(View.GONE, empty.visibility)
        val card = library.findViewById<ViewGroup>(R.id.swDocList).getChildAt(0)
        assertEquals("Proofline sample", card.findViewById<TextView>(R.id.swDocName).text.toString())
        assertTrue(card.findViewById<View>(R.id.swDocMore).isClickable)
        assertTrue(card.performClick())
        assertEquals(id, opened?.id)
    }

    private fun layout(view: View, context: Context) {
        val width = SwStyle.dp(context, 412f)
        view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), 0)
        view.layout(0, 0, width, view.measuredHeight)
    }
}