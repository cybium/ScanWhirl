package com.scanwhirl.app.ui.shell

import android.app.Application
import android.app.Dialog
import android.graphics.Rect
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ScrollView
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.store.DocFixtures
import com.scanwhirl.app.store.LibraryMeta
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.ui.kit.DocCard
import com.scanwhirl.app.ui.kit.SwDock
import com.scanwhirl.app.ui.kit.SwSheetActionRow
import com.scanwhirl.app.util.Prefs
import com.scanwhirl.app.util.LegacyAccessPrefs
import com.scanwhirl.app.util.ResetDialogShadowsRule
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "en-w411dp-h820dp-xhdpi")
class LibrarySelectionTagsRouteTest {
    @get:Rule val resetDialogShadows = ResetDialogShadowsRule()

    private val oldIo = LibraryScreen.ioDispatcher
    private val oldDebounce = LibraryScreen.searchDebounceMs
    private lateinit var app: Application
    private lateinit var repo: ScanRepository

    @Before fun setup() {
        app = ApplicationProvider.getApplicationContext()
        repo = ScanRepository(app)
        Prefs.setIndexBackfillDone(app, true)
        LegacyAccessPrefs.setPro(app, false)
        LibraryScreen.ioDispatcher = Dispatchers.Unconfined
        LibraryScreen.searchDebounceMs = 0L
    }

    @After fun teardown() {
        LegacyAccessPrefs.setTestOverride(app, null)
        LibraryScreen.ioDispatcher = oldIo
        LibraryScreen.searchDebounceMs = oldDebounce
    }

    @Test fun openingTagsWithLegacyFreeSettingsDoesNotChangeFiles() {
        LegacyAccessPrefs.setTestOverride(app, false)
        val first = save("Alpha")
        val second = save("Beta")
        repo.addTag(listOf(first), "archive")
        val firstBefore = sourceFiles(first)
        val secondBefore = sourceFiles(second)

        launch { a ->
            val search = a.findViewById<EditText>(R.id.swHomeSearch)
            search.setText("archive")
            layoutLibraryTagsWindow(a, a.window.decorView)
            assertEquals(listOf(first), cards(a).map { it.doc?.id })
            search.setText("")
            layoutLibraryTagsWindow(a, a.window.decorView)
            assertEquals(2, cards(a).size)

            select(a, first, second)
            val menu = openLibrarySelectionMore(a)
            assertTrue(findLibrarySelectionTags(a, menu).performClick())
            layoutLibraryTagsWindow(a, a.window.decorView)
            assertFalse(menu.isShowing)
            assertTrue(a.findViewById<View>(R.id.swProScreen) == null)
            assertTrue(org.robolectric.shadows.ShadowDialog.getLatestDialog()?.isShowing == true)
            assertEquals(listOf("archive"), repo.getDocument(first)!!.tags)
            assertTrue(repo.getDocument(second)!!.tags.isEmpty())
            assertSources(first, firstBefore)
            assertSources(second, secondBefore)
        }
    }

    @Test fun reusedUncheckedRowsAlsoEnterAndLeaveSelectionMode() {
        val first = save("Alpha")
        val second = save("Beta")
        val third = save("Gamma")
        launch { a ->
            val originalRows = listOf(first, second, third).associateWith { card(a, it) }
            fun checkRole(id: String, active: Boolean, checked: Boolean = false) {
                val row = card(a, id)
                assertSame("selection rebinds instead of replacing the document row", originalRows[id], row)
                val semantics = row.createAccessibilityNodeInfo()
                assertEquals(active, semantics.isCheckable)
                if (active) {
                    assertEquals("android.widget.CheckBox", semantics.className.toString())
                    assertEquals(checked, semantics.isChecked)
                } else {
                    assertNotEquals("android.widget.CheckBox", semantics.className.toString())
                }
                assertEquals(if (active) View.GONE else View.VISIBLE, row.moreButton.visibility)
                assertEquals(if (active && checked) View.VISIBLE else View.GONE,
                    row.findViewById<View>(R.id.swDocSelected).visibility)
            }

            for (id in originalRows.keys) checkRole(id, false)
            select(a, first)
            checkRole(first, true, true)
            checkRole(second, true)
            checkRole(third, true)

            assertTrue(card(a, second).performClick())
            layoutLibraryTagsWindow(a, a.window.decorView)
            checkRole(first, true, true)
            checkRole(second, true, true)
            checkRole(third, true)

            assertTrue(a.findViewById<View>(R.id.swSelDone).performClick())
            layoutLibraryTagsWindow(a, a.window.decorView)
            for (id in originalRows.keys) checkRole(id, false)
        }
        assertEquals(setOf(first, second, third), repo.listDocuments().map { it.id }.toSet())
    }

    @Test fun threeDocumentMenusStayWholeWhenDockClearanceChanges() {
        LegacyAccessPrefs.setTestOverride(app, true)
        listOf("Alpha", "Beta", "Gamma").forEach { save(it) }
        launch { a ->
            val rows = cards(a)
            assertEquals(3, rows.size)
            rows.forEach { assertFullLibraryTagsTarget(a, it.moreButton) }
        }
    }

    @Test fun proActualTagsActionPersistsTwoSelectedFilesWithoutTouchingAThird() {
        LegacyAccessPrefs.setTestOverride(app, true)
        val first = save("Alpha")
        val second = save("Beta")
        val other = save("Gamma")
        repo.setFolder(listOf(first), "Bills")
        repo.addTag(listOf(first), "tax")
        repo.addTag(listOf(first), "verified")
        val firstBefore = sourceFiles(first)
        val secondBefore = sourceFiles(second)
        val otherBefore = sourceFiles(other)

        launch { a ->
            select(a, first, second)
            val editor = openTags(a)
            assertFalse("tag on only one selected file is not checked on both", picked(editor, "tax").isSelected)
            assertTrue(editor.findViewById<View>(R.id.swSheetPrimary).performClick())
            val newTag = requireNotNull(ShadowDialog.getLatestDialog())
            assertEquals(a.getString(R.string.tags_new), dialogTitle(newTag))
            newTag.findViewById<EditText>(R.id.swSheetInput).setText("filed")
            assertTrue(newTag.findViewById<View>(R.id.swSheetPrimary).performClick())
            layoutLibraryTagsWindow(a, a.window.decorView)
            assertEquals(listOf("tax", "verified", "filed"), repo.getDocument(first)!!.tags)
            assertEquals(listOf("filed"), repo.getDocument(second)!!.tags)
            assertTrue(repo.getDocument(other)!!.tags.isEmpty())
        }

        launch { a ->
            val saved = card(a, first)
            val noTags = card(a, other)
            assertEquals("Alpha", saved.nameView.text.toString())
            assertFullLibraryTagsTarget(a, saved.moreButton)
            assertEquals(noTags.height, saved.height)
            assertTrue(saved.metaView.text.toString().endsWith("#tax\u00A0+2"))
            assertFalse(noTags.metaView.text.contains('#'))
            val metaLayout = requireNotNull(saved.metaView.layout)
            assertEquals(1, metaLayout.lineCount)
            assertEquals("the actual tag and exact count both fit in this modern test", 0,
                metaLayout.getEllipsisCount(0))

            select(a, first, second)
            val editor = openTags(a)
            assertTrue("common tag reopens checked after relaunch", picked(editor, "filed").isSelected)
            assertTrue(picked(editor, "filed").performClick())
            shadowOf(Looper.getMainLooper()).idle()
            val fresh = ScanRepository(app)
            assertEquals(listOf("tax", "verified"), fresh.getDocument(first)!!.tags)
            assertEquals("Bills", fresh.getDocument(first)!!.folder)
            assertTrue(fresh.getDocument(second)!!.tags.isEmpty())
            assertTrue(fresh.getDocument(other)!!.tags.isEmpty())
            assertSources(first, firstBefore)
            assertSources(second, secondBefore)
            assertSources(other, otherBefore)
        }
    }

    @Test fun freeSearchFindsOrdinaryTagsAndVisibleLockedTitleButNotLockedTags() {
        LegacyAccessPrefs.setTestOverride(app, false)
        val ordinary = save("Monthly Statement")
        val locked = DocFixtures.locked(repo, app, pages = 1)
        val lockedName = requireNotNull(repo.getDocument(locked)).name
        repo.addTag(listOf(ordinary), "Compass Orion")
        repo.addTag(listOf(locked), "Compass Lyra")
        assertEquals(listOf("Compass Lyra"), repo.getDocument(locked)!!.tags)

        launch { a ->
            val search = a.findViewById<EditText>(R.id.swHomeSearch)
            fun matches(query: String): List<String?> {
                search.setText(query)
                layoutLibraryTagsWindow(a, a.window.decorView)
                return cards(a).map { it.doc?.id }
            }

            assertEquals(setOf(ordinary, locked), matches("").toSet())
            assertEquals(listOf(ordinary), matches("monthly"))
            // Both stored tags contain Compass; the locked record must not match it.
            assertEquals(listOf(ordinary), matches("compass"))
            assertEquals(listOf(ordinary), matches("compass orion"))
            assertEquals(listOf(locked), matches(lockedName))
            assertTrue("a protected-only tag is not discoverable", matches("lyra").isEmpty())
        }
    }

    @Test fun oneFullRecordRejectsAddsToAllSelectedRecordsAndRestoresTheTrueCheck() {
        LegacyAccessPrefs.setTestOverride(app, true)
        val full = save("Full document")
        val room = save("Room left")
        val outside = save("Not selected")
        val maxTags = (1..LibraryMeta.MAX_TAGS).map { "sample tag $it" }
        repo.setTags(full, maxTags)
        repo.setTags(room, listOf("applicant"))
        repo.setTags(outside, listOf("accepted"))
        val limit = app.getString(R.string.library_tags_capacity, LibraryMeta.MAX_TAGS)

        launch { a ->
            // The file with room is selected first: even its write must be refused.
            select(a, room, full)
            val editor = openTags(a)
            val row = picked(editor, "accepted")
            assertFalse(row.isSelected)
            assertTrue(row.performClick())
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(editor.isShowing)
            val restored = picked(editor, "accepted")
            assertFalse("an add that was refused is not checked", restored.isSelected)
            assertFalse(restored.createAccessibilityNodeInfo().isChecked)
            acknowledgeCapacity(a, limit, editor)
            assertTrue("the user can return to the same tag list", editor.isShowing)
            assertFalse(picked(editor, "accepted").createAccessibilityNodeInfo().isChecked)
            assertEquals(maxTags, repo.getDocument(full)!!.tags)
            assertEquals(listOf("applicant"), repo.getDocument(room)!!.tags)
            assertEquals(listOf("accepted"), repo.getDocument(outside)!!.tags)

            assertTrue(editor.findViewById<View>(R.id.swSheetPrimary).performClick())
            val newTag = requireNotNull(ShadowDialog.getLatestDialog())
            newTag.findViewById<EditText>(R.id.swSheetInput).setText("new tag")
            assertTrue(newTag.findViewById<View>(R.id.swSheetPrimary).performClick())
            shadowOf(Looper.getMainLooper()).idle()
            acknowledgeCapacity(a, limit, newTag)
            assertEquals(maxTags, repo.getDocument(full)!!.tags)
            assertEquals(listOf("applicant"), repo.getDocument(room)!!.tags)
        }
    }

    @Test fun lockedRecordsDoNotSupplyPicksOrExposeTagMetadataAndMixedEditsAreDisabled() {
        LegacyAccessPrefs.setTestOverride(app, true)
        val ordinary = save("Alpha")
        val locked = DocFixtures.locked(repo, app, pages = 1)
        repo.addTag(listOf(ordinary), "public")
        repo.addTag(listOf(locked), "protected-fixture-tag")
        launch { a ->
            assertFalse(card(a, locked).metaView.text.contains("protected-fixture-tag"))
            assertFalse(card(a, locked).contentDescription.toString().contains("protected-fixture-tag"))
            select(a, ordinary)
            val editor = openTags(a)
            val items = editor.findViewById<ViewGroup>(R.id.swSheetItems)
            assertEquals(listOf("public"), (0 until items.childCount).map {
                items.getChildAt(it).contentDescription.toString()
            })
            assertTrue(editor.findViewById<View>(R.id.swSheetSecondary).performClick())
            layoutLibraryTagsWindow(a, a.window.decorView)
            assertTrue(card(a, locked).performClick())
            val menu = openLibrarySelectionMore(a)
            val tags = findLibrarySelectionTags(a, menu)
            assertFalse(tags.isEnabled)
            assertFalse(tags.isClickable)
            assertEquals(listOf("public"), repo.getDocument(ordinary)!!.tags)
            assertEquals(listOf("protected-fixture-tag"), repo.getDocument(locked)!!.tags)
        }
    }

    @Test fun removingTheSearchTagReconcilesSelectionBeforeOpeningTrash() {
        LegacyAccessPrefs.setTestOverride(app, true)
        val byName = save("Scopeprobe receipt")
        val tagOnly = save("Travel receipt")
        repo.addTag(listOf(byName, tagOnly), "scopeprobe")
        val nameBytes = sourceFiles(byName)
        val tagOnlyBytes = sourceFiles(tagOnly)

        launch { a ->
            val query = a.findViewById<EditText>(R.id.swHomeSearch)
            query.setText("scopeprobe")
            layoutLibraryTagsWindow(a, a.window.decorView)
            assertEquals(setOf(byName, tagOnly), cards(a).map { it.doc?.id }.toSet())

            select(a, tagOnly, byName)
            val tags = openTags(a)
            assertTrue(picked(tags, "scopeprobe").isSelected)
            assertTrue(picked(tags, "scopeprobe").performClick())
            closeTagsIfStillOpen(a, tags)

            assertEquals(listOf(byName), cards(a).map { it.doc?.id })
            assertEquals("scopeprobe", query.text.toString())
            val row = card(a, byName).createAccessibilityNodeInfo()
            assertTrue("the remaining matching document stays selected", row.isCheckable && row.isChecked)
            assertEquals(a.resources.getQuantityString(R.plurals.sel_count, 1, 1),
                a.findViewById<TextView>(R.id.swSelCount).text.toString())

            val confirm = openVisibleSelectionTrash(a)
            assertEquals(a.resources.getQuantityString(R.plurals.v2l_move_to_trash_title, 1, 1),
                dialogTitle(confirm))
            assertTrue(confirm.findViewById<View>(R.id.swSheetSecondary).performClick())
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse("Cancel returns without moving either document", confirm.isShowing)
        }
        assertTrue(repo.listTrash().isEmpty())
        assertTrue(repo.getDocument(byName)!!.tags.isEmpty())
        assertTrue(repo.getDocument(tagOnly)!!.tags.isEmpty())
        assertSources(byName, nameBytes)
        assertSources(tagOnly, tagOnlyBytes)
    }

    @Test fun removingTheOnlySearchMatchExitsSelectionWithoutClearingSearch() {
        LegacyAccessPrefs.setTestOverride(app, true)
        val tagOnly = save("Travel receipt")
        repo.addTag(listOf(tagOnly), "scopeonly")
        val original = sourceFiles(tagOnly)
        launch { a ->
            val query = a.findViewById<EditText>(R.id.swHomeSearch)
            query.setText("scopeonly")
            layoutLibraryTagsWindow(a, a.window.decorView)
            assertEquals(listOf(tagOnly), cards(a).map { it.doc?.id })

            select(a, tagOnly)
            val tags = openTags(a)
            assertTrue(picked(tags, "scopeonly").isSelected)
            assertTrue(picked(tags, "scopeonly").performClick())
            closeTagsIfStillOpen(a, tags)

            assertTrue("the result is now empty, but the document still exists", cards(a).isEmpty())
            assertEquals("scopeonly", query.text.toString())
            assertTrue("normal search returns when the selection empties", query.isShown)
            assertFalse(a.findViewById<View>(R.id.swSelectionBar).isShown)
            assertTrue(a.findViewById<View>(R.id.swNavLibrary).isShown)
        }
        assertTrue(repo.getDocument(tagOnly)!!.tags.isEmpty())
        assertTrue(repo.listTrash().isEmpty())
        assertSources(tagOnly, original)
    }

    @Test fun anOpenTrashConfirmationCannotOutliveItsExactSearchSelection() {
        val byName = save("Scopefresh receipt")
        val tagOnly = save("Travel receipt")
        repo.addTag(listOf(byName, tagOnly), "scopefresh")
        val nameBytes = sourceFiles(byName)
        val tagOnlyBytes = sourceFiles(tagOnly)

        launch { a ->
            val query = a.findViewById<EditText>(R.id.swHomeSearch)
            query.setText("scopefresh")
            layoutLibraryTagsWindow(a, a.window.decorView)
            assertEquals(setOf(byName, tagOnly), cards(a).map { it.doc?.id }.toSet())
            select(a, byName, tagOnly)

            val oldConfirm = openVisibleSelectionTrash(a)
            assertEquals(a.resources.getQuantityString(R.plurals.v2l_move_to_trash_title, 2, 2),
                dialogTitle(oldConfirm))
            val oldPrimary = oldConfirm.findViewById<View>(R.id.swSheetPrimary)
            assertTrue(oldPrimary.isShown && oldPrimary.isEnabled)

            // A different app-owned write can finish while the library is covered by the sheet.
            // Only remove the fictional tag; no Trash action is performed in this test.
            repo.removeTag(tagOnly, "scopefresh")
            selectedLibrary(a).reload()
            layoutLibraryTagsWindow(a, a.window.decorView)
            assertEquals(listOf(byName), cards(a).map { it.doc?.id })
            assertTrue("obsolete confirmation must close or visibly refuse its old action",
                !oldConfirm.isShowing || !oldPrimary.isEnabled)
        }
        assertTrue(repo.listTrash().isEmpty())
        assertSources(byName, nameBytes)
        assertSources(tagOnly, tagOnlyBytes)
    }

    @Test fun aFailedLibraryReadPreservesRowsAndDisablesOpenTrash() {
        val id = save("Visible receipt")
        val original = sourceFiles(id)
        launch { a ->
            select(a, id)
            val confirm = openVisibleSelectionTrash(a)
            val primary = confirm.findViewById<View>(R.id.swSheetPrimary)
            val oldProbe = ScanRepository.readProbe
            try {
                ScanRepository.readProbe = { throw IOException("Fictional unavailable library") }
                selectedLibrary(a).reload()
                layoutLibraryTagsWindow(a, a.window.decorView)

                assertEquals(listOf(id), cards(a).map { it.doc?.id })
                assertTrue(card(a, id).createAccessibilityNodeInfo().isChecked)
                assertEquals(a.resources.getQuantityString(R.plurals.sel_count, 1, 1),
                    a.findViewById<TextView>(R.id.swSelCount).text.toString())
                assertTrue("a failed read cannot leave an old destructive action enabled",
                    !confirm.isShowing || !primary.isEnabled)
            } finally {
                ScanRepository.readProbe = oldProbe
            }
            if (confirm.isShowing) assertTrue(confirm.findViewById<View>(R.id.swSheetSecondary).performClick())
        }
        assertTrue(repo.listTrash().isEmpty())
        assertSources(id, original)
    }

    @Test fun libraryRestoreRemainsQueuedAfterAFailedRead() {
        val id = save("Scoped receipt")
        launch { a ->
            val library = selectedLibrary(a)
            val query = a.findViewById<EditText>(R.id.swHomeSearch)
            query.setText("scoped")
            layoutLibraryTagsWindow(a, a.window.decorView)
            select(a, id)
            val snapshot = library.captureLibraryState()
            assertTrue(a.findViewById<View>(R.id.swSelDone).performClick())
            layoutLibraryTagsWindow(a, a.window.decorView)
            val restored = library.restoreAppliedCount
            val oldProbe = ScanRepository.readProbe
            try {
                ScanRepository.readProbe = { throw IOException("Fictional unavailable library") }
                library.reload()
                layoutLibraryTagsWindow(a, a.window.decorView)
                library.restoreLibraryState(snapshot)
                layoutLibraryTagsWindow(a, a.window.decorView)
                assertEquals("a failed read cannot consume a restore", restored, library.restoreAppliedCount)
                assertFalse(a.findViewById<View>(R.id.swSelectionBar).isShown)
            } finally {
                ScanRepository.readProbe = oldProbe
            }
            library.reload()
            layoutLibraryTagsWindow(a, a.window.decorView)
            assertEquals(restored + 1, library.restoreAppliedCount)
            assertTrue(a.findViewById<View>(R.id.swSelectionBar).isShown)
            assertEquals("scoped", query.text.toString())
            assertTrue(card(a, id).createAccessibilityNodeInfo().isChecked)
        }
        assertTrue(repo.listTrash().isEmpty())
    }

    private fun selectedLibrary(a: ShellActivity): LibraryScreen {
        val tabHost = a.findViewById<ViewGroup>(R.id.swTabContent)
        return (tabHost.getChildAt(0) as ScrollView).getChildAt(0) as LibraryScreen
    }

    private fun closeTagsIfStillOpen(a: ShellActivity, tags: Dialog) {
        layoutLibraryTagsWindow(a, a.window.decorView)
        if (tags.isShowing) {
            assertTrue(tags.findViewById<View>(R.id.swSheetSecondary).performClick())
            layoutLibraryTagsWindow(a, a.window.decorView)
        }
        assertFalse(tags.isShowing)
    }

    private fun openVisibleSelectionTrash(a: ShellActivity): Dialog {
        layoutLibraryTagsWindow(a, a.window.decorView)
        var parent: View? = a.findViewById<View>(R.id.cbSelMore)
        while (parent != null && parent !is SwDock) parent = parent.parent as? View
        val dock = requireNotNull(parent as? SwDock)
        val trash = requireNotNull(dock.actionTarget(3))
        assertEquals(a.getString(R.string.sh14_trash), trash.contentDescription.toString())
        assertTrue(trash.isClickable && trash.isEnabled)
        assertFullLibraryTagsTarget(a, trash)
        assertTrue(trash.performClick())
        shadowOf(Looper.getMainLooper()).idle()
        return requireNotNull(ShadowDialog.getLatestDialog()).also {
            assertTrue(it.isShowing)
            assertTrue(it.findViewById<View>(R.id.swSheetPrimary).isEnabled)
        }
    }

    private fun acknowledgeCapacity(a: ShellActivity, text: String, previous: Dialog) {
        val notice = requireNotNull(ShadowDialog.getLatestDialog())
        assertNotSame("a scrolled option list cannot hide the capacity receipt", previous, notice)
        assertTrue(notice.isShowing)
        layoutLibraryTagsWindow(a, requireNotNull(notice.window).decorView)
        val message = notice.findViewById<TextView>(R.id.swSheetMessage)
        val bounds = Rect()
        assertTrue(message.isShown && message.getGlobalVisibleRect(bounds))
        assertEquals(message.height, bounds.height())
        assertEquals(text, message.text.toString())
        val done = notice.findViewById<View>(R.id.swSheetPrimary)
        assertFullLibraryTagsTarget(a, done)
        assertTrue(done.performClick())
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(notice.isShowing)
    }

    private fun save(name: String) = DocFixtures.saved(repo, app, pages = 1, name = name)

    private fun sourceFiles(id: String): List<ByteArray> {
        val document = requireNotNull(repo.getDocument(id))
        return (listOf(requireNotNull(document.authoritativePdf)) + document.pageFiles).map { it.readBytes() }
    }

    private fun assertSources(id: String, original: List<ByteArray>) {
        val actual = sourceFiles(id)
        assertEquals(original.size, actual.size)
        for (i in original.indices) assertArrayEquals(original[i], actual[i])
    }

    private fun launch(action: (ShellActivity) -> Unit) {
        ActivityScenario.launch(ShellActivity::class.java).use { scenario ->
            scenario.onActivity { a ->
                layoutLibraryTagsWindow(a, a.window.decorView)
                action(a)
            }
        }
    }

    private fun cards(a: ShellActivity): List<DocCard> {
        val list = a.findViewById<ViewGroup>(R.id.swDocList)
        return (0 until list.childCount).map { list.getChildAt(it) as DocCard }
    }

    private fun card(a: ShellActivity, id: String) = cards(a).single { it.doc?.id == id }

    private fun select(a: ShellActivity, first: String, second: String? = null) {
        assertTrue(card(a, first).performLongClick())
        layoutLibraryTagsWindow(a, a.window.decorView)
        if (second != null) assertTrue(card(a, second).performClick())
        layoutLibraryTagsWindow(a, a.window.decorView)
        val count = if (second == null) 1 else 2
        assertEquals(a.resources.getQuantityString(R.plurals.sel_count, count, count),
            a.findViewById<TextView>(R.id.swSelCount).text.toString())
    }

    private fun openTags(a: ShellActivity): Dialog {
        val menu = openLibrarySelectionMore(a)
        assertTrue(findLibrarySelectionTags(a, menu).performClick())
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(menu.isShowing)
        val editor = requireNotNull(ShadowDialog.getLatestDialog())
        assertEquals(a.getString(R.string.tags_title), dialogTitle(editor))
        return editor
    }

    private fun picked(editor: Dialog, label: String): View {
        val items = editor.findViewById<ViewGroup>(R.id.swSheetItems)
        return (0 until items.childCount).map(items::getChildAt).single {
            it.contentDescription == label
        }
    }

    private fun dialogTitle(dialog: Dialog) =
        dialog.findViewById<TextView>(R.id.swSheetTitle).text.toString()
}

/** Drive the live visible 48dp+ dock action, never its former hidden delegate. */
internal fun openLibrarySelectionMore(a: ShellActivity): Dialog {
    layoutLibraryTagsWindow(a, a.window.decorView)
    val more = a.findViewById<View>(R.id.cbSelMore)
    assertEquals(a.getString(R.string.rs_more), more.contentDescription)
    assertTrue(more.isEnabled && more.isClickable)
    assertFullLibraryTagsTarget(a, more)
    assertTrue(more.performClick())
    shadowOf(Looper.getMainLooper()).idle()
    val menu = requireNotNull(ShadowDialog.getLatestDialog())
    assertTrue(menu.isShowing)
    assertEquals(a.getString(R.string.cb_more_actions),
        menu.findViewById<TextView>(R.id.swSheetTitle).text.toString())
    return menu
}

internal fun findLibrarySelectionTags(a: ShellActivity, menu: Dialog): SwSheetActionRow {
    layoutLibraryTagsWindow(a, requireNotNull(menu.window).decorView)
    val parent = menu.findViewById<ViewGroup>(R.id.swSheetCommands)
    val tags = (0 until parent.childCount).map(parent::getChildAt).filterIsInstance<SwSheetActionRow>()
        .single { it.labelView.text == a.getString(R.string.sel_tags) }
    assertFullLibraryTagsTarget(a, tags)
    assertTrue("complete localized command label", tags.labelView.isShown)
    return tags
}

private fun assertFullLibraryTagsTarget(a: ShellActivity, view: View) {
    val bounds = Rect()
    val min = kotlin.math.ceil(48 * a.resources.displayMetrics.density).toInt()
    assertTrue("target is attached and visibly inside its real parent", view.isShown &&
        view.getGlobalVisibleRect(bounds))
    assertEquals(view.width, bounds.width())
    assertEquals(view.height, bounds.height())
    assertTrue("whole 48dp minimum target: $bounds", bounds.width() >= min && bounds.height() >= min)
}

internal fun layoutLibraryTagsWindow(a: ShellActivity, root: View) {
    val dm = a.resources.displayMetrics
    val w = View.MeasureSpec.makeMeasureSpec(dm.widthPixels, View.MeasureSpec.EXACTLY)
    val h = View.MeasureSpec.makeMeasureSpec(dm.heightPixels, View.MeasureSpec.EXACTLY)
    repeat(3) {
        shadowOf(Looper.getMainLooper()).idle()
        root.measure(w, h)
        root.layout(0, 0, dm.widthPixels, dm.heightPixels)
    }
}
