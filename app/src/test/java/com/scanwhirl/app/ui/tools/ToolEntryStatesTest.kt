package com.scanwhirl.app.ui.tools
import com.scanwhirl.app.util.ResetDialogShadowsRule
import org.junit.Rule

import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.ui.kit.ToolRegistry
import com.scanwhirl.app.ui.kit.ToolStatus
import com.scanwhirl.app.ui.kit.launchTool
import com.scanwhirl.app.util.LegacyAccessPrefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowToast

/**
 * ATLAS-F2 verdict for the two screens the atlas rendered empty (030_business_card and
 * 031_photo_crop). Both are render limitations of that sweep, not missing actions:
 *
 *  - Business card opens its own capture sheet (a separate window) with a filled "Scan card"
 *    primary and "Pick from gallery" secondary. The atlas captures the activity decor, so the
 *    sheet is missing from 030's picture even though it owns the screen's only action.
 *  - Crop photo is a flow host: it is only ever opened with picked photos. With no sources it
 *    says so and leaves; it has no standalone screen to render, so 031 is a black frame.
 *
 * These tests pin those two facts so a later change cannot silently turn either into a
 * genuinely empty screen.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi")
class ToolEntryStatesTest {


    @get:Rule val resetDialogShadows = ResetDialogShadowsRule()
    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        LegacyAccessPrefs.setPro(app, false)
        LegacyAccessPrefs.setTestOverride(app, null)
    }

    @Test
    fun `Business card opens with a visible primary capture action`() {
        ActivityScenario.launch(BusinessCardActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val sheet = ShadowDialog.getLatestDialog()
                assertNotNull("Business card opens its capture sheet on entry", sheet)
                val sheetDialog = sheet!!
                assertTrue("the capture sheet is showing", sheetDialog.isShowing)
                val primary = sheetDialog.findViewById<TextView>(R.id.swSheetPrimary)
                assertNotNull("the capture sheet has a primary action", primary)
                val primaryView = primary!!
                assertTrue("the primary action is visible", primaryView.isVisible)
                assertEquals(
                    "the primary action starts the card scan",
                    activity.getString(R.string.tools_bc_scan),
                    primaryView.text.toString()
                )
                val secondary = sheetDialog.findViewById<TextView>(R.id.swSheetSecondary)
                assertNotNull("a gallery alternative is offered", secondary)
                assertEquals(
                    "the alternative picks from the gallery",
                    activity.getString(R.string.tools_id_pick_gallery),
                    secondary!!.text.toString()
                )
                sheetDialog.dismiss()
            }
        }
    }

    /**
     * LAUNCH DECISION 29 Nov: old doors keep working after the merge.
     *  - "split" and "extract" open the one Pages by range screen, in the matching mode.
     *  - "passport" opens Form photo with the passport preset extra.
     */
    @Test
    fun `old tool doors route to the merged screens`() {
        Robolectric.buildActivity(com.scanwhirl.app.ui.shell.ShellActivity::class.java).setup().use { controller ->
            val activity = controller.get()
            fun lastStarted(): android.content.Intent? =
                org.robolectric.Shadows.shadowOf(activity).nextStartedActivity

            activity.launchTool(ToolRegistry.byId("split")!!)
            val split = lastStarted()
            assertEquals(
                "the old Split door opens the merged setup screen",
                ToolSetupActivity::class.java.name, split?.component?.className
            )
            assertEquals("split", split?.let { ToolSetupActivity.toolIdOf(it) })

            activity.launchTool(ToolRegistry.byId("extract")!!)
            val extract = lastStarted()
            assertEquals(
                "the old Extract door opens the same merged setup screen",
                ToolSetupActivity::class.java.name, extract?.component?.className
            )
            assertEquals("extract", extract?.let { ToolSetupActivity.toolIdOf(it) })

            activity.launchTool(ToolRegistry.byId("passport")!!)
            val passport = lastStarted()
            assertEquals(
                "the old Passport door opens Form photo",
                com.scanwhirl.app.ui.tools.form.FormReadyActivity::class.java.name,
                passport?.component?.className
            )
            assertEquals(
                "and asks for the passport preset",
                "passport", passport?.getStringExtra("EXTRA_PRESET")
            )
        }
    }

    /**
     * LAUNCH DECISION 29 Nov: Batch rename is NOT in this launch. It must not appear as a
     * tile, a "Soon" badge or a disabled entry, so it is absent from the catalogue, the
     * grouped hub, the job rows and search. Its code stays defined and flagged off.
     */
    @Test
    fun `Batch rename is hidden from every visible list`() {
        assertEquals(34, ToolRegistry.all.size)
        assertEquals(34, ToolRegistry.shippingCount())
        assertTrue(
            "Batch rename has no catalogue entry",
            ToolRegistry.all.none { it.id == "batch_rename" }
        )
        assertEquals(
            "the dormant code is still defined and flagged off",
            ToolStatus.SOON,
            ToolRegistry.dormant.single { it.id == "batch_rename" }.status
        )
        assertTrue(
            "no hub group can render it",
            ToolRegistry.grouped().flatMap { it.second }.none { it.id == "batch_rename" }
        )
        assertTrue(
            "no job row can render it",
            ToolRegistry.jobs().flatMap { it.second }.none { it.id == "batch_rename" }
        )
        assertTrue(
            "a hidden entry is never a title search result",
            ToolRegistry.search(app, app.getString(R.string.tool_batch_rename))
                .none { it.id == "batch_rename" }
        )
        assertTrue(
            "a hidden entry is never a synonym hit",
            ToolRegistry.search(app, "rename").none { it.id == "batch_rename" }
        )
    }

    @Test
    fun `Crop photo with no picked photo says so and leaves instead of a blank screen`() {
        // The atlas opens this flow host directly, without the picked photos a real flow hands
        // it. That must stay an honest, immediate exit — never a blank interactive screen.
        val controller = Robolectric.buildActivity(PhotoCropFlowActivity::class.java).create()
        try {
            val activity = controller.get()
            assertTrue(
                "no sources: the crop flow finishes instead of showing an empty screen",
                activity.isFinishing
            )
            assertEquals(
                "the flow explains why it closed",
                app.getString(R.string.fixinsertcrop_crop_failed),
                ShadowToast.getTextOfLatestToast()?.toString()
            )
        } finally {
            runCatching { controller.destroy() }
        }
    }
}
