package com.scanwhirl.app.ui.kit

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Behavioural contract for the C1-C8 kit components: geometry, semantics and state, independent
 * of any one screen. Layout evidence and pixel checks live in [KitRenderTest].
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class KitComponentContractTest {

    @After
    fun tearDown() {
        RuntimeEnvironment.setFontScale(1f)
        RuntimeEnvironment.setQualifiers("en-rUS-w360dp-h800dp-notnight-xhdpi")
    }

    private fun activity(
        qualifiers: String = "en-rUS-w320dp-h800dp-notnight-xhdpi",
        scale: Float = 1f
    ): Activity {
        RuntimeEnvironment.setQualifiers(qualifiers)
        RuntimeEnvironment.setFontScale(scale)
        return Robolectric.buildActivity(Activity::class.java).setup().get()
    }

    private fun layout(root: View, widthDp: Int = 320, heightDp: Int = 0) {
        val density = root.resources.displayMetrics.density
        val hSpec = if (heightDp <= 0) {
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        } else {
            View.MeasureSpec.makeMeasureSpec((heightDp * density).toInt(), View.MeasureSpec.EXACTLY)
        }
        root.measure(
            View.MeasureSpec.makeMeasureSpec((widthDp * density).toInt(), View.MeasureSpec.EXACTLY),
            hSpec
        )
        root.layout(0, 0, root.measuredWidth, root.measuredHeight)
    }

    private fun dp(view: View, value: Float): Int = SwStyle.dp(view.context, value)

    private fun node(view: View): AccessibilityNodeInfoCompat {
        val info = AccessibilityNodeInfoCompat.obtain()
        ViewCompat.onInitializeAccessibilityNodeInfo(view, info)
        return info
    }

    // ---- C1 ------------------------------------------------------------------------------

    @Test
    fun c1PrimaryBarReservesSpaceAndNeverCoversContent() {
        val activity = activity()
        val root = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val content = View(activity)
        root.addView(content, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))
        val bar = SwPrimaryBar(activity).apply { setPrimary("Save to phone") }
        root.addView(bar)
        layout(root, 320, 640)
        assertEquals("the dock ends at the screen edge", root.height, bar.bottom)
        assertTrue("content ends above the dock", content.bottom <= bar.top)
        assertEquals("one 56dp+ commit", true, bar.primaryButton.height >= dp(bar, 56f))
    }

    @Test
    fun c1PrimaryBarRespectsNavigationAndImeInsetsOnce() {
        val activity = activity()
        val root = LinearLayout(activity)
        val bar = SwPrimaryBar(activity).apply { setPrimary("Save") }
        root.addView(bar)
        layout(root, 320, 640)
        val before = bar.paddingBottom
        bar.padForInsets(root)
        val nav = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, dp(bar, 30f)))
            .build()
        ViewCompat.dispatchApplyWindowInsets(root, nav)
        assertEquals("base 8dp plus the 30dp nav inset", before + dp(bar, 30f), bar.paddingBottom)
        val again = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, dp(bar, 30f)))
            .build()
        ViewCompat.dispatchApplyWindowInsets(root, again)
        assertEquals("the inset is never stacked twice", before + dp(bar, 30f), bar.paddingBottom)
    }

    @Test
    fun c1WorkingStateBlocksASecondSubmitAndDisabledIsReal() {
        val activity = activity()
        var fired = 0
        val bar = SwPrimaryBar(activity).apply { setPrimary("Save", onClick = { fired++ }) }
        bar.primaryButton.performClick()
        assertEquals(1, fired)
        bar.setWorking("Saving…")
        assertTrue(bar.isWorking)
        bar.primaryButton.performClick()
        assertEquals("working must not double-submit", 1, fired)
        bar.setActionEnabled(false)
        assertFalse(bar.primaryButton.isEnabled)
        assertFalse(bar.primaryButton.isClickable)
    }

    // ---- C2 ------------------------------------------------------------------------------

    @Test
    fun c2ToolRailKeepsArmedToolAndMoreAt320Font2() {
        val activity = activity("hi-rIN-w320dp-h800dp-notnight-xhdpi", 2f)
        val rail = SwEditorToolRail(activity).apply {
            setTools(
                listOf(
                    SwEditorToolRail.EditorTool("hide", "Hide box", R.drawable.ic_sw_private, checkable = true, checked = true),
                    SwEditorToolRail.EditorTool("select", "Select", R.drawable.ic_sw_checkbox_on),
                    SwEditorToolRail.EditorTool("find", "Find", R.drawable.ic_sw_search_pages)
                )
            )
        }
        layout(rail, 320, 120)
        val ids = rail.visibleTools().map { it.id }
        assertTrue("the armed tool survives: $ids", ids.contains("hide"))
        assertTrue("More is always visible: $ids", rail.moreButton!!.visibility == View.VISIBLE)
        assertTrue("More is last", rail.getChildAt(rail.childCount - 1) === rail.moreButton)
        assertTrue("More is inside the screen", rail.moreButton!!.right <= rail.width)
        assertEquals("More is labelled", "और", (rail.moreButton as SwToolCell).labelView.text.toString())
        val widths = (0 until rail.childCount)
            .map { rail.getChildAt(it) }
            .filter { it.visibility == View.VISIBLE }
            .map { it.width }
            .distinct()
        assertEquals("one equal cell width per rail: $widths", 1, widths.size)
        val cell = rail.getChildAt(0) as SwToolCell
        assertTrue("armed check is visible", cell.checkView.visibility == View.VISIBLE)
        cell.isPressed = true
        assertTrue("a pressed armed cell keeps its check", cell.checkView.visibility == View.VISIBLE)
        val info = node(cell)
        assertTrue(info.isCheckable)
        assertTrue(info.isChecked)
    }

    @Test
    fun c2ToolRailSpendsAnExactWidthEvenly() {
        val activity = activity()
        val rail = SwEditorToolRail(activity).apply {
            setTools(
                listOf(
                    SwEditorToolRail.EditorTool("sign", "Sign", R.drawable.ic_sym_signature),
                    SwEditorToolRail.EditorTool("text", "Text", R.drawable.ic_sym_text_fields),
                    SwEditorToolRail.EditorTool("date", "Date", R.drawable.ic_sym_calendar)
                )
            )
        }
        layout(rail, 360, 120)
        val visible = (0 until rail.childCount).map { rail.getChildAt(it) }
            .filter { it.visibility == View.VISIBLE }
        val widths = visible.map { it.width }.distinct()
        assertEquals("one equal cell width per rail: $widths", 1, widths.size)
        // N9: the Sign controls must not stop two-thirds in and leave a lopsided void.
        val last = visible.last()
        val trailing = rail.width - rail.paddingRight
        assertTrue(
            "the cells spend the full rail width (${last.right} of $trailing)",
            last.right <= trailing && last.right >= trailing - visible.size
        )
    }

    @Test
    fun c2ToolRailReportsOverflowInsteadOfScrolling() {
        val activity = activity()
        val rail = SwEditorToolRail(activity).apply {
            setTools(
                listOf(
                    SwEditorToolRail.EditorTool("one", "Hide box", R.drawable.ic_sw_private, checkable = true, checked = true),
                    SwEditorToolRail.EditorTool("two", "Select", R.drawable.ic_sw_checkbox_on),
                    SwEditorToolRail.EditorTool("three", "Find", R.drawable.ic_sw_search_pages),
                    SwEditorToolRail.EditorTool("four", "Zoom", R.drawable.ic_sym_aspect_ratio)
                )
            )
        }
        layout(rail, 320, 120)
        assertTrue("the rail overflows rather than clipping", rail.hasOverflow)
        assertTrue("More records what it must offer", rail.overflowTools().isNotEmpty())
        assertTrue("no horizontal scroll container", rail !is android.widget.HorizontalScrollView)
    }

    // ---- C3 ------------------------------------------------------------------------------

    @Test
    fun c3PagerIsBoundedAndSpeaksThePageAndDisabledArrows() {
        val activity = activity()
        val pager = SwPagePager(activity).apply { bind(1, 6) }
        val host = FrameLayout(activity).apply { addView(pager) }
        layout(host, 320, 200)
        pager.measure(
            View.MeasureSpec.makeMeasureSpec(dp(pager, 320f), View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        assertTrue("bounded pager: ${pager.measuredWidth}", pager.measuredWidth <= dp(pager, 244f))
        assertTrue("nominal minimum: ${pager.measuredWidth}", pager.measuredWidth >= dp(pager, 160f))
        assertEquals("1 / 6", pager.counterView.text.toString())
        assertEquals("Page 1 of 6", pager.counterView.contentDescription.toString())
        assertFalse("first page has no back", pager.previousButton.isEnabled)
        assertTrue("first page can go forward", pager.nextButton.isEnabled)
        assertEquals("arrows keep 48dp", dp(pager, 48f), pager.nextButton.width)
        assertEquals("disabled arrow keeps its position", dp(pager, 48f), pager.previousButton.width)
    }

    @Test
    fun c3CounterIsTextUnlessThereIsARealOptionalJumpAction() {
        val activity = activity()
        val pager = SwPagePager(activity).apply { bind(1, 6) }
        // Framework nodes populate their default roles only after the views attach to a window.
        activity.setContentView(pager)
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        val counters = listOf(
            pager.counterView,
            pager.findViewById<android.widget.TextView>(R.id.swPagerCounterStacked)
        )
        assertTrue("both counter variants have a real window", counters.all { it.isAttachedToWindow })
        val clickAction = AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_CLICK.id
        fun passive() {
            for (counter in counters) {
                assertFalse("a text counter is not an action", counter.isClickable)
                assertFalse(counter.isFocusable)
                assertFalse(counter.hasOnClickListeners())
                val info = node(counter)
                assertEquals("android.widget.TextView", info.className?.toString())
                assertFalse(info.isClickable)
                assertFalse(info.actionList.any { it.id == clickAction })
            }
        }
        passive()

        var jumps = 0
        pager.onJump = { jumps++ }
        pager.bind(3, 6)
        for (counter in counters) {
            assertTrue(counter.isClickable)
            assertTrue(counter.isFocusable)
            assertTrue(counter.hasOnClickListeners())
            val info = node(counter)
            assertEquals("android.widget.Button", info.className?.toString())
            assertTrue(info.isClickable)
            assertTrue(info.actionList.any { it.id == clickAction })
            assertEquals(
                "Page 3 of 6, " + activity.getString(R.string.kit_page_jump),
                counter.contentDescription.toString()
            )
            assertTrue(counter.performClick())
        }
        assertEquals(2, jumps)

        pager.onJump = null
        passive()
        for (counter in counters) {
            assertEquals("Page 3 of 6", counter.contentDescription.toString())
            assertFalse(counter.performClick())
        }
        assertEquals(2, jumps)
    }

    @Test
    fun c3LongLocalizedCounterStacksAboveTheSameArrows() {
        val activity = activity("hi-rIN-w320dp-h800dp-notnight-xhdpi", 2f)
        val pager = SwPagePager(activity).apply {
            setCounter("जाँचने के लिए 1 / 2", "जाँचने के लिए 1 / 2")
        }
        pager.measure(
            View.MeasureSpec.makeMeasureSpec(dp(pager, 320f), View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        assertTrue("never wider than 244dp", pager.measuredWidth <= dp(pager, 244f))
        assertTrue("two-row fallback grows vertically", pager.measuredHeight > dp(pager, 56f))
        assertTrue(pager.findViewById<View>(R.id.swPagerCounterStacked).visibility == View.VISIBLE)
        assertEquals(
            "the full count is never cropped",
            "जाँचने के लिए 1 / 2",
            pager.findViewById<android.widget.TextView>(R.id.swPagerCounterStacked).text.toString()
        )
    }

    @Test
    fun c3SinglePageHidesInteractivePager() {
        val activity = activity()
        val pager = SwPagePager(activity).apply { bind(1, 1) }
        assertEquals(View.GONE, pager.visibility)
    }

    // ---- C4 ------------------------------------------------------------------------------

    private fun sheet(activity: Activity): SwSheet = SwSheet.builder(activity)
        .setTitle("More")
        .setCommands(
            listOf(
                SwSheetCommandGroup(
                    "Edit",
                    listOf(
                        SwSheetCommand("rename", "Rename copy", R.drawable.ic_sym_drive_file_rename),
                        SwSheetCommand("rotate", "Rotate page", R.drawable.ic_sw_rotate)
                    )
                ),
                SwSheetCommandGroup(
                    "Page & zoom",
                    listOf(
                        SwSheetCommand("fit", "Fit to width", R.drawable.ic_sym_aspect_ratio),
                        SwSheetCommand("disabled", "Not available", null, enabled = false)
                    )
                ),
                SwSheetCommandGroup(
                    null,
                    listOf(SwSheetCommand("trash", "Move to Trash", R.drawable.ic_sw_delete, destructive = true))
                )
            )
        ) {}
        .build()

    private fun rowsIn(root: View): List<SwSheetActionRow> {
        val out = mutableListOf<SwSheetActionRow>()
        KitUiInvariants.walk(root) { if (it is SwSheetActionRow) out += it }
        return out
    }

    @Test
    fun c4SheetCommandsAreGroupedScrollableAndSingleChoice() {
        val activity = activity()
        val sheet = sheet(activity)
        layout(sheet.view, 360, 800)
        val rows = rowsIn(sheet.view)
        assertEquals(5, rows.size)
        assertTrue("a real 56dp command row", rows.all { it.height >= dp(it, 56f) })
        assertTrue("one close exit", sheet.closeButton.visibility == View.VISIBLE)
        assertNotNull("one body viewport", sheet.view.findViewById<View>(R.id.swSheetCommands))
        var picked: String? = null
        val choosing = SwSheet.builder(activity)
            .setTitle("Page")
            .setCommands(
                listOf(
                    SwSheetCommandGroup(
                        "Choose",
                        listOf(
                            SwSheetCommand("p1", "Page 1", checked = true),
                            SwSheetCommand("p2", "Page 2", checked = false)
                        )
                    )
                )
            ) { picked = it }
            .build()
        layout(choosing.view, 320, 600)
        val choices = rowsIn(choosing.view)
        choices[1].performClick()
        assertEquals("p2", picked)
        assertFalse("one-of: the first choice clears", choices[0].isChecked)
        assertTrue("one-of: the tapped choice is ON", choices[1].isChecked)
        val info = node(choices[1])
        assertEquals(android.widget.RadioButton::class.java.name, info.className.toString())
        assertTrue(info.isChecked)
    }

    @Test
    fun c4DestructiveAndDisabledRowsKeepTheirMeaning() {
        val activity = activity()
        val sheet = sheet(activity)
        layout(sheet.view, 320, 800)
        val rows = rowsIn(sheet.view)
        val trash = rows.first { it.tag == "trash" }
        assertEquals(SwStyle.color(activity, R.color.tok_danger), trash.labelView.currentTextColor)
        val disabled = rows.first { it.tag == "disabled" }
        assertFalse(disabled.isClickable)
        disabled.performClick()
        val command = sheet.view.findViewWithTag<View>("trash")
        assertNotNull(command)
    }

    // ---- C5 ------------------------------------------------------------------------------

    @Test
    fun c5ChoiceChipLooksAndSpeaksChecked() {
        val activity = activity()
        val chip = SwChip(activity).apply { bindChoice(null, "PDF only", false) }
        layout(chip, 200)
        assertTrue("48dp target", chip.height >= dp(chip, 48f))
        var info = node(chip)
        assertEquals(android.widget.CheckBox::class.java.name, info.className.toString())
        assertTrue(info.isCheckable)
        assertFalse(info.isChecked)
        val offBackground = chip.background
        chip.setChecked(true)
        info = node(chip)
        assertTrue(info.isChecked)
        assertNotEquals("ON changes the actual surface", offBackground, chip.background)
        assertEquals(View.VISIBLE, chip.findViewById<View>(R.id.swChipCheck).visibility)
        assertTrue(
            "the spoken state names selection",
            chip.contentDescription.toString().contains("selected")
        )
        chip.bind(null, "PDF only")
        info = node(chip)
        assertEquals(android.widget.Button::class.java.name, info.className.toString())
        assertFalse("an action chip is not a choice", info.isCheckable)
    }

    @Test
    fun c5SegmentsAreOneRequiredChoiceWithRadioSemantics() {
        val activity = activity()
        val segmented = SwSegmentedControl(activity).apply {
            setSegments(
                listOf(
                    SwSegmentedControl.Segment("range", "Range"),
                    SwSegmentedControl.Segment("exact", "Exact")
                ),
                "range"
            )
        }
        layout(segmented, 320, 80)
        assertEquals("range", segmented.selectedId)
        val range = segmented.getChildAt(0)
        val exact = segmented.getChildAt(2)
        val info = node(range)
        assertEquals(android.widget.RadioButton::class.java.name, info.className.toString())
        assertTrue(info.isChecked)
        exact.performClick()
        assertEquals("exact", segmented.selectedId)
        assertFalse(node(range).isChecked)
        assertTrue(node(exact).isChecked)
    }

    @Test
    fun c5LongHindiSegmentsJoinVertically() {
        val activity = activity("hi-rIN-w320dp-h800dp-notnight-xhdpi", 2f)
        val segmented = SwSegmentedControl(activity).apply {
            setSegments(
                listOf(
                    SwSegmentedControl.Segment("whole", "पूरी तस्वीर"),
                    SwSegmentedControl.Segment("exact", "सटीक आकार")
                ),
                "whole"
            )
        }
        layout(segmented, 320, 200)
        val children = (0 until segmented.childCount)
            .map { segmented.getChildAt(it) }
            .filter { it.visibility == View.VISIBLE }
        val tops = children.map { it.top }.distinct()
        assertTrue("peer modes join vertically when labels cannot share: tops=$tops", tops.size > 1)
        assertTrue("the whole count/labels stay whole",
            children.filterIsInstance<ViewGroup>().all { group ->
                (0 until group.childCount).map { group.getChildAt(it) }
                    .filterIsInstance<android.widget.TextView>()
                    .none { it.layout?.getEllipsisCount(0) ?: 0 > 0 }
            })
    }

    // ---- C6 ------------------------------------------------------------------------------

    @Test
    fun c6OutcomeFactsReceiptAndProofShareOneHierarchy() {
        val activity = activity()
        val outcome = SwOutcomeBlock(activity).apply {
            bind("Photo ready", "Inside your range.", R.drawable.ic_sym_check_circle, SwTone.OK)
        }
        layout(outcome, 320)
        assertEquals(SwType.RESULT_TITLE_SP, outcome.titleView.textSize / activity.resources.displayMetrics.scaledDensity, 0.1f)
        assertTrue(outcome.titleView.text.toString() == "Photo ready")

        val facts = SwFactsBlock(activity).apply {
            setFacts(
                listOf(
                    SwFactsBlock.Fact.comparison("Size", "18.6 KB", "42 KB"),
                    SwFactsBlock.Fact("Format", "JPEG")
                )
            )
        }
        layout(facts, 320)
        val comparison = (facts.getChildAt(0) as ViewGroup).getChildAt(2) as android.widget.TextView
        assertTrue("measurements stay together", comparison.text.contains('\u00A0'))
        assertTrue(comparison.text.contains("→"))

        val receipt = SwReceiptBlock(activity).apply {
            bind("Saved to Library", "Form photo · 29 Nov 2026")
            setAction("Open") {}
        }
        layout(receipt, 320)
        assertEquals("a 48dp entry", true, receipt.actionView.height >= dp(receipt, 48f))

        val preview = SwPreviewCard(activity).apply {
            setSingle(null, "Saved copy, page 1")
            setExpandable(true, inPlace = true)
        }
        layout(preview, 320)
        val collapsed = preview.height
        preview.performClick()
        layout(preview, 320)
        assertTrue(
            "expanding grows the proof (collapsed=$collapsed now=${preview.height}, " +
                "clickable=${preview.isClickable}, expanded=${preview.isExpanded})",
            preview.height > collapsed
        )
        assertTrue(preview.toggle.text.toString().contains("Collapse"))
        assertTrue(preview.contentDescription.toString().startsWith("Collapse"))
    }

    // ---- C7 ------------------------------------------------------------------------------

    @Test
    fun c7RowsShareOneGridAndOneTrailingControl() {
        val activity = activity()
        val titleOnly = SwSettingRow(activity).apply {
            bind(R.drawable.ic_sw_settings, "Appearance")
        }
        layout(titleOnly, 320)
        assertTrue(titleOnly.height >= dp(titleOnly, 56f))

        val withSubtitle = SwSettingRow(activity).apply {
            bind(R.drawable.ic_sw_settings, "Appearance", "Theme, text size and language")
        }
        layout(withSubtitle, 320)
        assertTrue(withSubtitle.height >= dp(withSubtitle, 64f))
        assertEquals(
            "icon, title and chevron share one grid",
            titleOnly.paddingLeft,
            withSubtitle.paddingLeft
        )

        var toggled: Boolean? = null
        val switchRow = SwSettingRow(activity).apply {
            bind(
                R.drawable.ic_sw_saved, "Save copies automatically",
                trailing = SwSettingRow.Trailing.SWITCH, checked = false
            )
            onSwitchChanged = { toggled = it }
        }
        layout(switchRow, 320, 80)
        assertEquals(View.VISIBLE, switchRow.switchView.visibility)
        assertEquals(View.GONE, switchRow.chevronView.visibility)
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, switchRow.switchView.importantForAccessibility)
        switchRow.performClick()
        assertEquals(true, toggled)
        assertTrue(switchRow.switchView.isChecked)

        val radio = SwSettingRow(activity).apply {
            bind(
                R.drawable.ic_sw_private, "Hidden pages",
                trailing = SwSettingRow.Trailing.RADIO, checked = true
            )
        }
        layout(radio, 320, 80)
        val info = node(radio)
        assertEquals(android.widget.RadioButton::class.java.name, info.className.toString())
        assertTrue(info.isChecked)

        val disabled = SwSettingRow(activity).apply {
            bind(R.drawable.ic_sw_private, "Delete from Trash", enabled = false)
        }
        layout(disabled, 320, 80)
        assertFalse(disabled.isClickable)
        assertEquals("no chevron on a dead destination", View.GONE, disabled.chevronView.visibility)
        assertEquals(
            "a visible chevron uses the functional token",
            SwStyle.color(activity, R.color.tok_chevron),
            (SwSettingRow(activity).apply {
                bind(R.drawable.ic_sw_settings, "About")
            }).also { layout(it, 320, 80) }.chevronView.imageTintList!!.defaultColor
        )
    }

    // ---- C8 ------------------------------------------------------------------------------

    @Test
    fun c8BannersAreInFlowPassiveAndSemantic() {
        val activity = activity()
        val banner = SwHelperBanner(activity)
        layout(banner, 320, 100)
        banner.bind("Drag over what you want to hide.", SwHelperBanner.Kind.NEUTRAL)
        layout(banner, 320, 100)
        assertFalse(banner.isClickable)
        assertFalse(banner.isFocusable)
        assertEquals(
            View.ACCESSIBILITY_LIVE_REGION_NONE,
            banner.accessibilityLiveRegion
        )
        assertEquals(SwType.BODY_SP, banner.textView.textSize / activity.resources.displayMetrics.scaledDensity, 0.1f)

        banner.bind("Couldn't read text on these pages.", SwHelperBanner.Kind.ERROR)
        layout(banner, 320, 100)
        assertEquals(
            View.ACCESSIBILITY_LIVE_REGION_POLITE,
            banner.accessibilityLiveRegion
        )
        assertEquals(
            SwStyle.color(activity, R.color.tok_danger_soft),
            (banner.background as android.graphics.drawable.GradientDrawable).color?.defaultColor
        )
    }

    @Test
    fun c8LongHindiInstructionWrapsWithoutClipping() {
        val activity = activity("hi-rIN-w320dp-h800dp-notnight-xhdpi", 2f)
        val banner = SwHelperBanner(activity).apply {
            bind(
                "हाइड करने के लिए जिस हिस्से को छिपाना है उस पर उँगली घुमाएँ।",
                SwHelperBanner.Kind.NEUTRAL
            )
        }
        layout(banner, 320, 300)
        assertTrue("grows vertically", banner.height > dp(banner, 48f))
        val layout = banner.textView.layout
        assertTrue("whole words only", layout.lineCount >= 2)
        assertTrue("no ellipsis", (0 until layout.lineCount).all { layout.getEllipsisCount(it) == 0 })
    }
}
