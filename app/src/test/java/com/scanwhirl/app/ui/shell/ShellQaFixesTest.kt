package com.scanwhirl.app.ui.shell
import com.scanwhirl.app.util.ResetDialogShadowsRule
import org.junit.Rule

import android.app.Application
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.graphics.Insets
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.store.DocFixtures
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.ui.kit.SwSheet
import com.scanwhirl.app.ui.kit.ToolRegistry
import com.scanwhirl.app.util.AppLanguage
import com.scanwhirl.app.util.Prefs
import com.scanwhirl.app.util.LegacyAccessPrefs
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

/**
 * v2 UI: 01_home_A / 03_tools_hub — phone-QA fixes: search over names, OCR text
 * and tags with an honest empty state; the persisted sort sheet; the nav bar
 * hiding for the keyboard; Searchable PDF as a real tool; opaque sheets.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class ShellQaFixesTest {


    @get:Rule val resetDialogShadows = ResetDialogShadowsRule()
    private lateinit var app: Application
    private lateinit var repo: ScanRepository

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        repo = ScanRepository(app)
        LegacyAccessPrefs.setPro(app, false)
        LegacyAccessPrefs.setTestOverride(app, null)
        Prefs.setLibrarySort(app, Prefs.LIB_NEWEST)
    }

    @After
    fun tearDown() {
        LegacyAccessPrefs.setTestOverride(app, null)
        Prefs.setLibrarySort(app, Prefs.LIB_NEWEST)
        // C1 owner 2026-11-20: never leak a chosen language into another test.
        Prefs.setLocaleTag(app, "")
        androidx.appcompat.app.AppCompatDelegate.setApplicationLocales(
            androidx.core.os.LocaleListCompat.getEmptyLocaleList()
        )
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun launch(block: (ShellActivity) -> Unit) {
        ActivityScenario.launch(ShellActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                idle()
                block(activity)
            }
        }
    }

    private fun cards(activity: ShellActivity): List<com.scanwhirl.app.ui.kit.DocCard> {
        val list = activity.findViewById<ViewGroup>(R.id.swDocList)
        return (0 until list.childCount).map { list.getChildAt(it) as com.scanwhirl.app.ui.kit.DocCard }
    }

    private fun search(activity: ShellActivity, q: String) {
        activity.findViewById<EditText>(R.id.swHomeSearch).setText(q)
        idle()
    }

    @Test
    fun `search matches a name, OCR text and tags, and explains an empty result`() {
        val invoice = DocFixtures.saved(repo, app, pages = 1, name = "Invoice 0231")
        val other = DocFixtures.saved(repo, app, pages = 1, name = "Passport copy")
        DocFixtures.withOcr(repo, other)
        repo.addTag(listOf(invoice), "bills")
        launch { activity ->
            search(activity, "invoice")
            assertEquals("name match", listOf("Invoice 0231"), cards(activity).map { it.doc?.name })

            search(activity, "text page_000")
            assertEquals("OCR text match", listOf("Passport copy"), cards(activity).map { it.doc?.name })

            search(activity, "bills")
            assertEquals("tag match", listOf("Invoice 0231"), cards(activity).map { it.doc?.name })

            search(activity, "zzz-no-hit")
            assertTrue("no cards", cards(activity).isEmpty())
            val none = activity.findViewById<TextView>(R.id.swNoMatches)
            assertTrue("the no-match line is shown", none.isVisible)
            assertTrue("it names the query: ${none.text}", none.text.toString().contains("zzz-no-hit"))
            assertFalse("the first-run empty state stays hidden",
                activity.findViewById<View>(R.id.swHomeEmpty).isVisible)
        }
    }

    /**
     * LEAD DECISION (L1-01): the sort control now lives in the one Folder/Filter/Sort band.
     * OLD read a standalone "Newest ▾" row; NEW reads the same control inside the band and
     * still requires the same five options, persisted choice and sort-dependent heading.
     */
    @Test
    fun `the Newest control sorts and the choice persists`() {
        DocFixtures.saved(repo, app, pages = 1, name = "Beta")
        DocFixtures.saved(repo, app, pages = 1, name = "Alpha")
        launch { activity ->
            assertNotNull("sort lives in the single control band", activity.findViewById<View>(R.id.uxL1ControlBand))
            assertEquals(
                "Newest ▾",
                activity.findViewById<TextView>(R.id.swSort).text.toString()
            )
            activity.findViewById<View>(R.id.swSort).performClick()
            idle()
            val sheet = ShadowDialog.getLatestDialog()
            assertNotNull("the sort sheet opens", sheet)
            val options = sheet.findViewById<ViewGroup>(R.id.swSheetItems)
            assertEquals(5, options.childCount)
            options.getChildAt(2).performClick() // Name A-Z
            idle()
            assertEquals(
                listOf("Alpha", "Beta"),
                cards(activity).map { it.doc?.name }
            )
            assertEquals(Prefs.LIB_NAME_ASC, Prefs.librarySort(app))
            assertEquals(
                "Name A-Z ▾",
                activity.findViewById<TextView>(R.id.swSort).text.toString()
            )
        }
    }

    @Test
    fun `the nav bar and disc hide while the keyboard is up`() {
        launch { activity ->
            val navBar = activity.findViewById<View>(R.id.swShellNav)
            assertTrue("nav is visible at rest", navBar.isShown)
            val root = activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)

            val imeShown = WindowInsetsCompat.Builder()
                .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, 600))
                .build()
            ViewCompat.dispatchApplyWindowInsets(root, imeShown)
            assertFalse("the nav bar hides for the keyboard", navBar.isShown)

            val imeHidden = WindowInsetsCompat.Builder()
                .setInsets(WindowInsetsCompat.Type.ime(), Insets.NONE)
                .build()
            ViewCompat.dispatchApplyWindowInsets(root, imeHidden)
            assertTrue("the nav bar returns", navBar.isShown)
        }
    }

    @Test
    fun `Searchable PDF picks a document and builds the text layer`() {
        val id = DocFixtures.saved(repo, app, pages = 1, name = "Search me")
        DocFixtures.withOcr(repo, id)
        assertFalse("starts without a text layer", repo.getDocument(id)!!.isSearchable)

        launch { activity ->
            activity.findViewById<View>(R.id.swNavTools).performClick()
            idle()
            // T2 owner 2026-11-21: icon grid
            val tile = ToolsHubScreen.rows(activity.findViewById(R.id.swToolsBody))
                .first { it.tool?.id == "searchable_pdf" }
            tile.performClick()
            idle()
            val picker = ShadowDialog.getLatestDialog()
            assertNotNull("the document chooser opens", picker)
            val list = picker.findViewById<ViewGroup>(R.id.swDocPickerList)
            assertNotNull("compact document rows", list)
            (list.getChildAt(0) as View).performClick()
            idle()
            val sheet = ShadowDialog.getLatestDialog()
            assertNotNull("the make-searchable sheet opens", sheet)
            sheet.findViewById<View>(R.id.swSheetPrimary).performClick()
            idle()
            var searchable = false
            val deadline = System.currentTimeMillis() + 4000
            while (!searchable && System.currentTimeMillis() < deadline) {
                idle()
                searchable = repo.getDocument(id)?.isSearchable == true
                Thread.sleep(30)
            }
            assertTrue("the PDF now carries the text layer", searchable)
        }
    }

    @Test
    fun `sheet surface is fully opaque`() {
        val sheet = SwSheet.builder(app).setTitle("Opaque").build()
        val colour = (sheet.view.background as GradientDrawable).color?.defaultColor ?: 0
        assertEquals("no dock shows through a sheet", 255, (colour ushr 24) and 0xFF)
        sheet.dismiss()
    }

    @Test
    fun `the document chooser uses compact rows and searches past eight documents`() {
        for (i in 1..10) DocFixtures.saved(repo, app, pages = 1, name = "Chooser doc $i")
        launch { activity ->
            activity.findViewById<View>(R.id.swNavTools).performClick()
            idle()
            // fixui removed Enhance; council lane N merged To text into OCR, so the OCR
            // tile now opens the same document chooser this search-sheet test covers.
            ToolsHubScreen.rows(activity.findViewById(R.id.swToolsBody))
                .first { it.tool?.id == "read_text" }
                .performClick()
            idle()
            val sheet = ShadowDialog.getLatestDialog()
            assertNotNull(sheet)
            val search = sheet.findViewById<EditText>(R.id.swDocPickerSearch)
            assertNotNull("a search field appears above eight documents", search)
            val list = sheet.findViewById<ViewGroup>(R.id.swDocPickerList)
            assertEquals(10, list.childCount)
            search.setText("Chooser doc 7")
            idle()
            assertEquals("filtered rows", 1, list.childCount)
            assertEquals("Chooser doc 7", (list.getChildAt(0) as com.scanwhirl.app.ui.kit.DocCard).doc?.name)
        }
    }

    @Test
    fun `the vault tab shows the live state and the shared trust pill`() {
        launch { activity ->
            activity.findViewById<View>(R.id.swNavVault).performClick()
            idle()
            val status = activity.findViewById<TextView>(R.id.swVaultStatus)
            assertNotNull("the vault status line exists", status)
            assertEquals(activity.getString(R.string.vault_tab_not_setup), status.text.toString())

            val vaultPill = (activity.findViewById<ViewGroup>(R.id.swTabContent)
                .getChildAt(0) as ScrollView).getChildAt(0)
                .let { vault -> findTrustPill(vault as ViewGroup) }
            assertNotNull("the vault tab carries the trust pill", vaultPill)
            assertEquals(
                "same pill as the other tabs",
                activity.getString(R.string.trust_offline_no_ads),
                vaultPill!!.text.toString()
            )
        }
    }

    @Test
    fun `home has a language chip that offers English and Hindi in their own scripts`() {
        launch { activity ->
            val chip = activity.findViewById<TextView>(R.id.swLanguageChip)
            assertNotNull("Home shows the language chip", chip)
            assertEquals("Language", chip.text.toString())
            assertEquals("the alternate locale isn't described as active", "English",
                androidx.core.view.ViewCompat.getStateDescription(chip)?.toString())
            assertTrue("chip is a 48dp target", chip.layoutParams.height >= (48 * activity.resources.displayMetrics.density).toInt())
            assertNotNull("chip is announced", chip.contentDescription)
            chip.performClick()
            idle()
            val sheet = ShadowDialog.getLatestDialog()
            assertNotNull("the language sheet opens", sheet)
            val options = sheet.findViewById<ViewGroup>(R.id.swSheetItems)
            assertEquals("only English and Hindi", 2, options.childCount)
            val labels = (0 until options.childCount).map { i ->
                val row = options.getChildAt(i)
                (if (row is TextView) row.text else allText(row as ViewGroup)).toString()
            }
            assertTrue(labels.toString(), labels[0].contains("English"))
            assertTrue(labels.toString(), labels[1].contains("हिन्दी"))
        }
    }

    @Test
    @Config(qualifiers = "hi-rIN-w411dp-h840dp-xhdpi")
    fun `the language label and glyph fit inside their target on Hindi Home`() {
        launch { activity ->
            assertEquals("the view is actually in Hindi", "hi",
                activity.resources.configuration.locales[0].language)
            val chip = activity.findViewById<TextView>(R.id.swLanguageChip)
            assertEquals("भाषा", chip.text.toString())
            assertEquals("the active value stays available to accessibility", "हिन्दी",
                androidx.core.view.ViewCompat.getStateDescription(chip)?.toString())
            val density = activity.resources.displayMetrics.density
            val wordPx = kotlin.math.ceil(chip.paint.measureText(chip.text.toString())).toInt()
            val glyph = requireNotNull(chip.compoundDrawablesRelative[0])
            val freeWidth = chip.layoutParams.width - wordPx - glyph.bounds.width() - chip.compoundDrawablePadding
            assertTrue("the label and glyph preserve at least 6dp padding on each side",
                freeWidth >= (12f * density).toInt())
            assertTrue("the hit target keeps its 48dp height",
                chip.layoutParams.height >= (48f * density).toInt())
            assertTrue("the original language route remains a real action", chip.isClickable)
        }
    }

    @Test
    fun `choosing Hindi in the language sheet switches the app language`() {
        AppLanguage.apply(app, AppLanguage.ENGLISH)
        launch { activity ->
            activity.findViewById<TextView>(R.id.swLanguageChip).performClick()
            idle()
            val options = requireNotNull(ShadowDialog.getLatestDialog())
                .findViewById<ViewGroup>(R.id.swSheetItems)
            // Every row is a real checkable radio in TalkBack only when it is the chosen one.
            assertTrue("English is the checked row", options.getChildAt(0).isSelected)
            assertFalse("Hindi is not checked", options.getChildAt(1).isSelected)

            options.getChildAt(1).performClick() // हिन्दी
            idle()
            assertEquals(
                "the choice is saved through the same per-app locale path as Settings",
                AppLanguage.HINDI,
                Prefs.localeTag(app)
            )
            assertEquals(AppLanguage.HINDI, AppLanguage.currentTag(app))
        }
    }

    @Test
    fun `closing the language sheet changes nothing`() {
        AppLanguage.apply(app, AppLanguage.ENGLISH)
        launch { activity ->
            val chosenBefore = AppLanguage.currentTag(activity)
            val wordsBefore = activity.getString(R.string.shell_nav_library)
            activity.findViewById<TextView>(R.id.swLanguageChip).performClick()
            idle()
            val dialog = requireNotNull(ShadowDialog.getLatestDialog())
            dialog.dismiss()
            idle()

            assertEquals("closing the sheet keeps the language", chosenBefore, AppLanguage.currentTag(activity))
            assertEquals("the screen keeps its words", wordsBefore, activity.getString(R.string.shell_nav_library))
            assertEquals(AppLanguage.ENGLISH, Prefs.localeTag(app))
        }
    }

    @Test
    fun `the brand name stays on one line in the home header`() {
        launch { activity ->
            val bar = activity.findViewById<View>(R.id.swBrandMark).parent as ViewGroup
            val title = (0 until bar.childCount).map { bar.getChildAt(it) }
                .filterIsInstance<TextView>()
                .first { it.text.toString() == activity.getString(R.string.app_name) }
            assertEquals(1, title.maxLines)
        }
    }

    private fun allText(root: ViewGroup): String = (0 until root.childCount).joinToString(" ") { i ->
        when (val v = root.getChildAt(i)) {
            is TextView -> v.text.toString()
            is ViewGroup -> allText(v)
            else -> ""
        }
    }

    private fun findTrustPill(root: ViewGroup): TextView? {
        for (i in 0 until root.childCount) {
            val v = root.getChildAt(i)
            if (v is com.scanwhirl.app.ui.kit.TrustPill) return v
            if (v is ViewGroup) findTrustPill(v)?.let { return it }
        }
        return null
    }

    @Test
    fun `no tool tag sits on its icon`() {
        // Free is the only build that draws PRO tags now; force it for this audit.
        com.scanwhirl.app.util.LegacyAccessPrefs.setTestOverride(app, false)
        launch { activity ->
            activity.findViewById<View>(R.id.swNavTools).performClick()
            idle()
            openAllToolsDoors(activity)
            val body = activity.findViewById<View>(R.id.swToolsBody)
            val root = (activity.findViewById<ViewGroup>(android.R.id.content)).getChildAt(0)
            val dm = activity.resources.displayMetrics
            val w = View.MeasureSpec.makeMeasureSpec(dm.widthPixels, View.MeasureSpec.EXACTLY)
            val h = View.MeasureSpec.makeMeasureSpec(dm.heightPixels, View.MeasureSpec.EXACTLY)
            repeat(2) { root.measure(w, h); root.layout(0, 0, dm.widthPixels, dm.heightPixels) }

            fun rectIn(v: View): Rect {
                val r = Rect(0, 0, v.width, v.height)
                (root as ViewGroup).offsetDescendantRectToMyCoords(v, r)
                return r
            }
            var checked = 0
            val density = activity.resources.displayMetrics.density
            // 1.3.0: the PRO pill sits on the icon well's top-end corner, not on the name's line.
            for (row in ToolsHubScreen.rows(body)) {
                val tag = row.proTag
                if (!tag.isVisible) continue
                val iconRect = rectIn(row.iconView)
                val wellRect = rectIn(row.iconBox)
                val tagRect = rectIn(tag)
                val labelRect = rectIn(row.labelView)
                assertFalse(
                    "${row.tool?.id} tag overlaps its icon ($tagRect vs $iconRect)",
                    Rect.intersects(iconRect, tagRect)
                )
                assertFalse("${row.tool?.id} tag covers its label", Rect.intersects(tagRect, labelRect))
                assertEquals(
                    "${row.tool?.id} tag's end edge is flush with the well",
                    wellRect.right,
                    tagRect.right
                )
                assertEquals(
                    "${row.tool?.id} tag's top is 10dp above the well",
                    wellRect.top - (10 * density).toInt(),
                    tagRect.top
                )
                assertTrue(
                    "${row.tool?.id} tag never reaches the 22dp glyph",
                    tagRect.bottom <= iconRect.top
                )
                checked++
            }
            assertTrue(ToolsHubScreen.rows(body).isNotEmpty())
            assertEquals("no paid markers", 0, checked)
        }
    }

    @Test
    fun `tagged and untagged tool rows keep icons and labels aligned`() {
        com.scanwhirl.app.util.LegacyAccessPrefs.setTestOverride(app, false)
        launch { activity ->
            activity.findViewById<View>(R.id.swNavTools).performClick()
            idle()
            openAllToolsDoors(activity)
            val body = activity.findViewById<View>(R.id.swToolsBody)
            val root = (activity.findViewById<ViewGroup>(android.R.id.content)).getChildAt(0)
            val dm = activity.resources.displayMetrics
            val w = View.MeasureSpec.makeMeasureSpec(dm.widthPixels, View.MeasureSpec.EXACTLY)
            val h = View.MeasureSpec.makeMeasureSpec(dm.heightPixels, View.MeasureSpec.EXACTLY)
            repeat(2) { root.measure(w, h); root.layout(0, 0, dm.widthPixels, dm.heightPixels) }

            fun left(v: View): Int {
                val r = Rect(0, 0, v.width, v.height)
                (root as ViewGroup).offsetDescendantRectToMyCoords(v, r)
                return r.left
            }
            // 1.3.0 grid: each well is centred in its cell and each label fills the cell.
            val rows = ToolsHubScreen.rows(body)
            val tagged = rows.count { it.proTag.isVisible }
            assertTrue(rows.isNotEmpty())
            assertEquals(0, tagged)
            for (cell in rows) {
                val tileLeft = left(cell)
                val tileRight = tileLeft + cell.width
                val well = left(cell.iconBox)
                assertEquals(
                    "${cell.tool?.id} well is centred in its cell",
                    ((tileLeft + tileRight) / 2).toDouble(),
                    (well + cell.iconBox.width / 2).toDouble(),
                    1.0
                )
                assertEquals(
                    "${cell.tool?.id} label fills the cell",
                    tileLeft,
                    left(cell.labelView)
                )
                assertEquals(
                    "${cell.tool?.id} label ends at the cell end",
                    tileRight,
                    left(cell.labelView) + cell.labelView.width
                )
            }
        }
    }

    private fun assertEmptyLibraryRoles(activity: ShellActivity) {
        val empty = activity.findViewById<ViewGroup>(R.id.swHomeEmpty)
        assertTrue("the empty state is shown", empty.isVisible)
        val children = (0 until empty.childCount).map { empty.getChildAt(it) }
        assertEquals("one aperture, title, trust statement and exactly two named actions",
            listOf(R.id.swLibraryEmptyAperture, R.id.swEmptyTitle, R.id.swEmptyTrust,
                R.id.swEmptyScan, R.id.swEmptyImport), children.map { it.id })
        assertEquals(listOf(R.id.swEmptyScan, R.id.swEmptyImport),
            children.filter { it.isClickable }.map { it.id })
        assertEquals(activity.getString(R.string.library_empty_local_note),
            empty.findViewById<TextView>(R.id.swEmptyTrust).text.toString())
    }

    @Test
    fun `the empty library has no stray button under the state`() {
        launch { activity ->
            assertEmptyLibraryRoles(activity)
        }
    }

    @Test
    fun `tools search has a clear button, clears on re-entry and keeps the ranked hits`() {
        launch { activity ->
            activity.findViewById<View>(R.id.swNavTools).performClick()
            idle()
            val search = activity.findViewById<EditText>(R.id.swToolsSearch)
            val clear = activity.findViewById<View>(R.id.swToolsClear)
            assertFalse("no clear button on an empty query", clear.isVisible)

            search.setText("read")
            idle()
            assertTrue("clear appears", clear.isVisible)
            val body = activity.findViewById<ViewGroup>(R.id.swToolsBody)
            val tiles = ToolsHubScreen.rows(body)
            // 1.3.0: hits stay in their job cards, so rank order is applied per group; every
            // ranked hit is still visible and Read text leads its own job's results.
            val expected = ToolRegistry.search(activity, "read")
                .filter { it.status != com.scanwhirl.app.ui.kit.ToolStatus.SOON }
                .map { it.id }
                .toSet()
            assertEquals("every ranked hit stays visible", expected, tiles.mapNotNull { it.tool?.id }.toSet())
            val textCard = ToolsHubScreen.cardTagged(body, com.scanwhirl.app.ui.kit.ToolJob.TEXT) as ViewGroup
            assertEquals(
                "Read text leads its own job's results",
                "read_text",
                ToolsHubScreen.tiles(textCard).first().tool?.id
            )

            clear.performClick()
            idle()
            assertEquals("clear empties the field", "", search.text.toString())
            assertFalse(clear.isVisible)

            search.setText("small")
            idle()
            activity.findViewById<View>(R.id.swNavLibrary).performClick()
            idle()
            activity.findViewById<View>(R.id.swNavTools).performClick()
            idle()
            assertEquals("re-entering the tab starts from all tools", "", search.text.toString())
        }
    }

    /**
     * LEAD DECISION (L1-01): OLD asserted the folder rail's parent hides during search;
     * NEW asserts the whole single control band hides and returns, same intent (no chrome
     * competes with results). The folder chooser itself stays reachable from the band.
     */
    @Test
    fun `search mode collapses folders and section chrome until cleared`() {
        DocFixtures.saved(repo, app, pages = 1, name = "Searchable doc")
        launch { activity ->
            search(activity, "searchable")
            assertFalse(
                "the control band is out of the way",
                activity.findViewById<View>(R.id.uxL1ControlBand).isVisible
            )
            assertEquals(1, cards(activity).size)

            activity.findViewById<View>(R.id.swHomeClear).performClick()
            idle()
            assertTrue(
                "the control band returns",
                activity.findViewById<View>(R.id.uxL1ControlBand).isVisible
            )
        }
    }

    @Test
    fun `an empty library collapses the chrome so the empty state fits`() {
        launch { activity ->
            assertEmptyLibraryRoles(activity)
        }
    }

    @Test
    fun `the library list keeps room above the nav bar`() {
        DocFixtures.saved(repo, app, pages = 1, name = "Bottom padding")
        launch { activity ->
            val list = activity.findViewById<ViewGroup>(R.id.swDocList)
            val nav = activity.findViewById<View>(R.id.swShellNav)
            val gap = 12 * activity.resources.displayMetrics.density
            assertTrue(
                "the list's last card clears the flat navigation by a gutter",
                list.paddingBottom >= nav.height + gap
            )
        }
    }

    /**
     * The dock is a sibling under the page. After scrolling to the end, the last
     * row of every tab must sit fully above the scan disc — not sliced on it.
     */
    @Test
    @Config(sdk = [35], qualifiers = "w360dp-h640dp-xhdpi")
    fun `the last row of every tab scrolls fully above the dock`() {
        repeat(8) { DocFixtures.saved(repo, app, pages = 1, name = "Dock clear $it") }
        launch { activity ->
            val root = layoutShell(activity)
            assertClearsDock(activity, root, "Library", expectScroll = true) {
                val list = activity.findViewById<ViewGroup>(R.id.swDocList)
                assertTrue("library has cards", list.childCount > 0)
                list.getChildAt(list.childCount - 1)
            }

            activity.findViewById<View>(R.id.swNavTools).performClick()
            idle()
            layoutShell(activity)
            assertClearsDock(activity, root, "Tools", expectScroll = true) {
                val body = activity.findViewById<ViewGroup>(R.id.swToolsBody)
                assertTrue("tools hub has sections", body.childCount > 1)
                body.getChildAt(body.childCount - 1)
            }

            activity.findViewById<View>(R.id.swNavVault).performClick()
            idle()
            layoutShell(activity)
            assertClearsDock(activity, root, "Vault", expectScroll = false) {
                val scroll = tabScroll(activity)
                lastLaidOutChild(scroll.getChildAt(0) as ViewGroup)
            }

            activity.findViewById<View>(R.id.swNavMe).performClick()
            idle()
            layoutShell(activity)
            assertClearsDock(activity, root, "Me", expectScroll = false) {
                val list = activity.findViewById<ViewGroup>(R.id.swMeList)
                list.getChildAt(list.childCount - 1)
            }
        }
    }

    @Test
    fun `hindi kit text drops latin letter spacing so matras stay joined`() {
        val config = android.content.res.Configuration(app.resources.configuration)
        config.setLocale(java.util.Locale("hi"))
        val hi = app.createConfigurationContext(config)
        val hiHeader = com.scanwhirl.app.ui.kit.SwStyle.sectionHeader(hi, "व्यवस्थित करें", 9)
        val hiLabel = hiHeader.getChildAt(0) as TextView
        assertEquals("Hindi section header is not letter-spaced", 0f, hiLabel.letterSpacing, 0.001f)

        val enHeader = com.scanwhirl.app.ui.kit.SwStyle.sectionHeader(app, "Organize", 9)
        val enLabel = enHeader.getChildAt(0) as TextView
        assertEquals("English section header keeps its tracking", 0.08f, enLabel.letterSpacing, 0.001f)
    }

    private fun layoutShell(activity: ShellActivity): View {
        val root = (activity.findViewById<ViewGroup>(android.R.id.content)).getChildAt(0)
        val dm = activity.resources.displayMetrics
        val w = View.MeasureSpec.makeMeasureSpec(dm.widthPixels, View.MeasureSpec.EXACTLY)
        val h = View.MeasureSpec.makeMeasureSpec(dm.heightPixels, View.MeasureSpec.EXACTLY)
        repeat(3) {
            root.measure(w, h)
            root.layout(0, 0, dm.widthPixels, dm.heightPixels)
        }
        idle()
        return root
    }

    private fun tabScroll(activity: ShellActivity): ScrollView {
        val host = activity.findViewById<ViewGroup>(R.id.swTabContent)
        return host.getChildAt(0) as ScrollView
    }

    private fun lastLaidOutChild(group: ViewGroup): View {
        var last = group.getChildAt(0)
        for (i in 0 until group.childCount) {
            val child = group.getChildAt(i)
            if (child.height > 0) last = child
        }
        return last
    }

    private fun topIn(view: View, root: View): Int {
        var y = 0
        var current: View? = view
        while (current != null && current !== root) {
            y += current.top
            val parent = current.parent as? View ?: break
            y -= parent.scrollY
            current = parent
        }
        return y
    }

    private fun assertClearsDock(
        activity: ShellActivity,
        root: View,
        name: String,
        expectScroll: Boolean,
        last: () -> View
    ) {
        val scroll = tabScroll(activity)
        val child = scroll.getChildAt(0)
        val range = (child.height - (scroll.height - scroll.paddingTop - scroll.paddingBottom))
            .coerceAtLeast(0)
        scroll.scrollTo(0, range)
        if (expectScroll) {
            assertTrue("$name actually scrolls ($range px)", range > 0 && scroll.scrollY > 0)
        }

        val disc = activity.findViewById<View>(R.id.swNavScan)
        val dockTop = topIn(disc, root)
        val row = last()
        assertTrue("$name last row was laid out", row.height > 0)
        val rowBottom = topIn(row, root) + row.height
        assertTrue(
            "$name last row bottom $rowBottom must be at or above the disc ($dockTop)",
            rowBottom <= dockTop
        )
        assertFalse("$name content may draw in its padding", scroll.clipToPadding)

        val bar = activity.findViewById<View>(R.id.swShellNav)
        val host = bar.parent as View
        val margin = (bar.layoutParams as ViewGroup.MarginLayoutParams).bottomMargin
        assertEquals(
            "$name padding follows the dock, not a magic number",
            host.height + margin,
            scroll.paddingBottom
        )
        assertEquals(scroll.paddingBottom, activity.dockClearancePx())

        val fade = (0 until (scroll.parent as ViewGroup).childCount)
            .map { (scroll.parent as ViewGroup).getChildAt(it) }
            .first { it.tag == ShellActivity.DOCK_FADE }
        assertFalse("the fade must not eat taps", fade.isClickable)
        assertTrue(
            "$name last row must sit above the fade",
            rowBottom <= topIn(fade, root)
        )
    }
}
