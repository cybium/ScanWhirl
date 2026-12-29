package com.scanwhirl.app.ui.shell

import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.store.DocFixtures
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.util.CategoryLabels
import com.scanwhirl.app.util.CategoryRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

/**
 * V111 (lead decision, round 4): the Library has ONE visible organisation system — folders.
 *
 * Categories are legacy data: they are never created or changed any more, but a user who
 * already has them keeps read-only filter chips in the folder chooser. A new user sees folders
 * only, and the document actions sheet has no category row for either user.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi")
class CategoryRetirementTest {

    private lateinit var app: Application
    private lateinit var repo: ScanRepository

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        com.scanwhirl.app.util.LegacyAccessPrefs.setPro(app, false)
        com.scanwhirl.app.util.LegacyAccessPrefs.setTestOverride(app, null)
        RuntimeEnvironment.setFontScale(1f)
        listOf("documents", "drafts", "vault2").forEach {
            java.io.File(app.filesDir, it).deleteRecursively()
        }
        repo = ScanRepository(app)
    }

    private fun idle() = shadowOf(android.os.Looper.getMainLooper()).idle()

    private fun waitFor(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 8_000
        while (System.currentTimeMillis() < deadline) {
            idle()
            if (condition()) return
            Thread.sleep(20)
        }
        idle()
        assertTrue("timed out waiting for $what", condition())
    }

    private fun seed(name: String, category: String?): String {
        val id = DocFixtures.saved(repo, app, pages = 1, name = name)
        if (category != null) repo.setCategory(id, category)
        return id
    }

    private fun textsIn(view: View): List<TextView> {
        val out = mutableListOf<TextView>()
        if (view is TextView) out += view
        if (view is ViewGroup) for (i in 0 until view.childCount) out += textsIn(view.getChildAt(i))
        return out
    }

    private fun openFolderChooser(activity: ShellActivity) {
        activity.findViewById<View>(R.id.swAllFolders).performClick()
        idle()
        waitFor("the folder chooser") { ShadowDialog.getLatestDialog()?.isShowing == true }
        idle()
    }

    @Test(timeout = 60_000)
    fun `a user with legacy categories keeps read-only filter chips`() {
        // An explicit choice that differs from the automatic name guess is real user data.
        seed("Electricity bill", CategoryRules.STUDY)
        seed("Lecture notes", CategoryRules.RECEIPTS)

        ActivityScenario.launch(ShellActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                idle()
                waitFor("the document list") {
                    activity.findViewById<ViewGroup>(R.id.swDocList).childCount >= 2
                }
                openFolderChooser(activity)
                val dialog = requireNotNull(ShadowDialog.getLatestDialog())
                val decor = dialog.window!!.decorView
                val heading = textsIn(decor).firstOrNull {
                    it.text.toString() == app.getString(R.string.rs_categories_legacy)
                }
                assertNotNull("the legacy-category caption is present", heading)
                assertTrue("the legacy-category caption is shown", heading!!.isShown)

                val chips = decor.findViewById<ViewGroup>(R.id.swChipRow)
                assertNotNull("the chip row is present", chips)
                assertTrue("the chips list the existing categories", chips!!.childCount >= 2)
                val labels = textsIn(chips).map { it.text.toString() }
                assertTrue(
                    "the Study filter is offered: $labels",
                    labels.any { it.contains(CategoryLabels.display(app, CategoryRules.STUDY)) }
                )
                // Tapping a legacy chip filters; it never edits the document.
                val before = repo.listDocuments().mapNotNull { it.category }.toSet()
                chips.getChildAt(1).performClick()
                idle()
                val after = repo.listDocuments().mapNotNull { it.category }.toSet()
                assertEquals("a legacy filter never rewrites category data", before, after)
            }
        }
    }

    @Test(timeout = 60_000)
    fun `a new user sees folders only`() {
        // Neutral names: the automatic guess stays "Unsorted", so nothing is category data.
        seed("Scan 1", null)
        seed("Scan 2", null)

        ActivityScenario.launch(ShellActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                idle()
                waitFor("the document list") {
                    activity.findViewById<ViewGroup>(R.id.swDocList).childCount >= 2
                }
                openFolderChooser(activity)
                val dialog = requireNotNull(ShadowDialog.getLatestDialog())
                val decor = dialog.window!!.decorView
                val heading = textsIn(decor).firstOrNull {
                    it.text.toString() == app.getString(R.string.rs_categories_legacy)
                }
                assertFalse(
                    "no category caption for a user with no category data",
                    heading?.isShown == true
                )
                val chips = decor.findViewById<ViewGroup>(R.id.swChipRow)
                assertNotNull("the chip host still exists for the layout", chips)
                assertEquals("no category chips", 0, chips!!.childCount)
                // Folders remain the one visible system.
                assertNotNull(
                    "the folder list is still there",
                    decor.findViewById<View>(R.id.swFolderRow)
                )
            }
        }
    }

    @Test(timeout = 60_000)
    fun `neither user is offered a way to create a category`() {
        seed("Lecture notes", CategoryRules.STUDY)
        seed("Electricity bill", null)
        ActivityScenario.launch(ShellActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                idle()
                waitFor("the document list") {
                    activity.findViewById<ViewGroup>(R.id.swDocList).childCount >= 2
                }
                val card = activity.findViewById<ViewGroup>(R.id.swDocList).getChildAt(0)
                card.findViewById<View>(R.id.swDocMore).performClick()
                idle()
                val decor = requireNotNull(ShadowDialog.getLatestDialog()).window!!.decorView
                assertEquals(
                    "no Set category row in the document actions sheet",
                    null,
                    decor.findViewById<View>(R.id.rowMoreMove)
                )
                val labels = textsIn(decor).map { it.text.toString() }
                assertFalse(
                    "no category label in the actions sheet: $labels",
                    labels.any { it.contains("category", ignoreCase = true) }
                )
            }
        }
    }
}
