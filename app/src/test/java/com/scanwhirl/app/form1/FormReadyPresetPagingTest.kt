package com.scanwhirl.app.form1

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import com.scanwhirl.app.R
import com.scanwhirl.app.ui.kit.SwStyle
import com.scanwhirl.app.ui.kit.SwToolStrip
import com.scanwhirl.app.ui.tools.form.FormReadyActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "en-w411dp-h800dp-xhdpi")
class FormReadyPresetPagingTest {

    private val presets = listOf(
        R.id.formReadyPresetPhoto to R.string.form1_preset_photo,
        R.id.formReadyPresetSignature to R.string.form1_preset_signature,
        R.id.formReadyPresetThumb to R.string.form1_preset_thumb,
        R.id.formReadyPresetDeclaration to R.string.form1_preset_declaration,
        R.id.formReadyPresetPassport to R.string.form1_preset_passport,
        R.id.formReadyPresetCustom to R.string.form1_preset_custom
    )

    @Test(timeout = 45_000)
    fun presetPagerExposesSixWholeChoicesAndOnlyTheRadioTapChangesTheRecipe() {
        val profiles = listOf(Triple("en", 411, 800), Triple("hi", 411, 800), Triple("en", 320, 568))
        try {
            for ((locale, width, height) in profiles) {
                RuntimeEnvironment.setQualifiers("$locale-w" + width + "dp-h" + height + "dp-xhdpi")
                RuntimeEnvironment.setFontScale(1f)
                val controller = Robolectric.buildActivity(FormReadyActivity::class.java).setup()
                try {
                    val a = controller.get()
                    assertEquals("real localized resources", locale, a.resources.configuration.locales[0].language)
                    val strip = a.findViewById<SwToolStrip>(R.id.swToolStrip)
                    val rail = strip.findViewById<HorizontalScrollView>(R.id.swStripScroll)
                    val row = rail.findViewById<ViewGroup>(R.id.swStripContent)
                    val pager = strip.findViewById<View>(R.id.museResultRailPager)
                    val target = SwStyle.dp(a, 48f)
                    layOut(a, strip, width, height)

                    assertTrue("signature starts with a whole visible label",
                        visiblePage(a, rail, row).contains(R.id.formReadyPresetSignature))
                    assertTrue(a.findViewById<View>(R.id.formReadyPresetSignature).performClick())
                    layOut(a, strip, width, height)
                    assertEquals("a distinct non-Custom starting recipe", "signature", a.currentSpecIdForTest())
                    assertEquals(listOf(140, 60, 10, 20, 200), recipe(a))
                    assertRadioStates(a, R.id.formReadyPresetSignature)
                    val framingAndOutput = actionStates(a)
                    assertTrue(pager.isShown && pager.isEnabled && pager.isClickable && pager.isFocusable)
                    assertTrue(pager.width >= target && pager.height >= target)
                    val position = pager.findViewById<TextView>(R.id.museResultRailPosition)
                    val first = position.text.toString()
                    assertTrue(first.startsWith("1 / "))
                    assertEquals(a.getString(R.string.muse_next_actions), pager.contentDescription)

                    val reached = linkedSetOf<Int>()
                    for (i in presets.indices) {
                        reached.addAll(visiblePage(a, rail, row))
                        if (!rail.canScrollHorizontally(1)) break
                        val before = rail.scrollX
                        val previousPosition = position.text.toString()
                        assertTrue(pager.performClick())
                        assertTrue("each actual paging tap advances", rail.scrollX > before)
                        assertTrue("the visible shelf position changes", position.text.toString() != previousPosition)
                        assertEquals("signature", a.currentSpecIdForTest())
                        assertEquals(listOf(140, 60, 10, 20, 200), recipe(a))
                        assertEquals(framingAndOutput, actionStates(a))
                    }
                    assertTrue("end of the measured strip", !rail.canScrollHorizontally(1))
                    assertEquals("six existing choices, in their original order", presets.map { it.first }, reached.toList())
                    assertTrue(visiblePage(a, rail, row).contains(R.id.formReadyPresetCustom))
                    assertEquals(a.getString(R.string.muse_first_actions), pager.contentDescription)
                    assertTrue(pager.performClick())
                    assertEquals("Start returns to the first choices", 0, rail.scrollX)
                    assertEquals(first, position.text.toString())
                    assertEquals("signature", a.currentSpecIdForTest())
                    assertRadioStates(a, R.id.formReadyPresetSignature)
                    assertEquals(framingAndOutput, actionStates(a))
                    assertNull(a.lastOutputForTest())
                    assertNull(shadowOf(a).nextStartedActivity)

                    repeat(presets.size) {
                        if (rail.canScrollHorizontally(1)) assertTrue(pager.performClick())
                    }
                    assertTrue("terminal Custom is fully actionable",
                        visiblePage(a, rail, row).contains(R.id.formReadyPresetCustom))
                    assertTrue(a.findViewById<View>(R.id.formReadyPresetCustom).performClick())
                    layOut(a, strip, width, height)
                    assertEquals("custom", a.currentSpecIdForTest())
                    assertEquals("Custom changes dimensions and its matching size band",
                        listOf(200, 230, 20, 50, 200), recipe(a))
                    val readout = a.findViewById<TextView>(R.id.formReadyReadout).text.toString()
                    assertEquals(a.getString(R.string.form1_readout, 200, 230), readout.replace('\u00a0', ' '))
                    assertTrue("the selected chip stays in view after rebinding",
                        visiblePage(a, rail, row).contains(R.id.formReadyPresetCustom))
                    assertRadioStates(a, R.id.formReadyPresetCustom)
                    assertEquals("the rail never started photo picking, Crop or Make", framingAndOutput, actionStates(a))
                    assertNull(a.lastOutputForTest())
                    assertNull(shadowOf(a).nextStartedActivity)
                } finally {
                    controller.pause().stop().destroy()
                }
            }
        } finally {
            RuntimeEnvironment.setQualifiers("en-w411dp-h800dp-xhdpi")
            RuntimeEnvironment.setFontScale(1f)
        }
    }

    private fun layOut(a: FormReadyActivity, strip: SwToolStrip, width: Int, height: Int) {
        val root = a.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
        val widthPx = SwStyle.dp(a, width.toFloat())
        val heightPx = SwStyle.dp(a, height.toFloat())
        repeat(4) {
            shadowOf(Looper.getMainLooper()).idle()
            root.measure(View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(heightPx, View.MeasureSpec.EXACTLY))
            root.layout(0, 0, widthPx, heightPx)
            strip.refresh()
        }
    }

    private fun visiblePage(a: FormReadyActivity, rail: HorizontalScrollView, row: ViewGroup): List<Int> {
        assertEquals("the same six real chips, not duplicated actions", presets.map { it.first },
            (0 until row.childCount).map { row.getChildAt(it).id })
        val left = rail.scrollX
        val right = left + rail.width
        val safe = SwStyle.dp(a, 48f)
        return presets.mapNotNull { (id, copy) ->
            val chip = row.findViewById<View>(id)
            if (chip.right <= left || chip.left >= right) return@mapNotNull null
            assertTrue("settled viewport must not show a partially tappable choice",
                chip.left >= left && chip.right <= right)
            assertTrue(chip.isClickable && chip.isEnabled && chip.isFocusable)
            assertTrue("whole touch target for " + a.getString(copy), chip.width >= safe && chip.height >= safe)
            val label = chip.findViewById<TextView>(R.id.swStripLabel)
            assertEquals(a.getString(copy), label.text.toString())
            val layout = requireNotNull(label.layout)
            val last = layout.lineCount - 1
            assertTrue(last >= 0)
            assertTrue("complete rendered label for " + label.text,
                (0..last).all { layout.getEllipsisCount(it) == 0 } &&
                    layout.getLineEnd(last) == label.text.length &&
                    label.left >= 0 && label.right <= chip.width &&
                    label.top >= 0 && label.bottom <= chip.height)
            id
        }.also { assertTrue("each page contains an actual preset", it.isNotEmpty()) }
    }

    private fun assertRadioStates(a: FormReadyActivity, chosen: Int) {
        for ((id, word) in presets) {
            val chip = a.findViewById<View>(id)
            val info = AccessibilityNodeInfoCompat.obtain(chip)
            ViewCompat.onInitializeAccessibilityNodeInfo(chip, info)
            assertEquals("android.widget.RadioButton", info.className.toString())
            assertTrue(info.isCheckable)
            assertEquals("sole radio owner: " + a.getString(word), id == chosen, info.isChecked)
            assertEquals("paint state follows the same owner", id == chosen, chip.isSelected)
        }
    }

    private fun recipe(a: FormReadyActivity): List<Int> = listOf(
        a.currentWidthPxForTest(), a.currentHeightPxForTest(), a.currentMinKbForTest(),
        a.currentMaxKbForTest(), a.currentDpiForTest()
    )

    private fun actionStates(a: FormReadyActivity): List<Triple<String, Int, Boolean>> =
        listOf(R.id.formReadyPick, R.id.formReadyCropButton, R.id.formReadyApply).map { id ->
            val action = a.findViewById<TextView>(id)
            Triple(action.text.toString(), action.visibility, action.isEnabled)
        }
}
