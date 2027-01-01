package com.scanwhirl.app.ui.tools

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.store.DocFixtures
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.ui.kit.SwStyle
import com.scanwhirl.app.ui.kit.SwToolStrip
import com.scanwhirl.app.ui.tools.form.FormReadyActivity
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.text.NumberFormat
import java.util.zip.ZipFile

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h914dp-xhdpi")
class ResultClarityContractTest {
    private fun waitFor(description: String, condition: () -> Boolean) {
        val limit = System.nanoTime() + 10_000_000_000L
        while (System.nanoTime() < limit) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            Thread.sleep(20)
        }
        assertTrue(description, condition())
    }

    @Test
    fun plainReceiptShowsWholeFirstPageWithoutTheSecondTextOverlay() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val repo = ScanRepository(app)
        val id = DocFixtures.saved(repo, app, pages = 3, name = "Synthetic ledger")
        ActivityScenario.launch<ToolResultActivity>(
            ToolResultActivity.intent(app, "merge", docIds = listOf(id))
        ).use { scenario ->
            scenario.onActivity { activity ->
                val proof = activity.findViewById<View>(R.id.rsVisualHost)
                waitFor("real thumbnail made interactive") { proof.isShown && proof.isClickable &&
                    !proof.contentDescription.isNullOrBlank() &&
                    activity.findViewById<android.widget.ImageView>(R.id.toolResultPreview).drawable != null }
                assertFalse("nothing painted over the page", activity.findViewById<View>(R.id.rsPreviewHint).isShown)
                assertTrue("use available height rather than 248dp on this tall profile",
                    proof.layoutParams.height > SwStyle.dp(activity,248f))
            }
        }
    }

    @Test
    fun wholeActionRailRejectsContainedVerticalDragButAcceptsTapAndHorizontalScroll() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val activity = controller.get()
            var saves = 0
            val strip = SwToolStrip.chips(activity, listOf(
                SwToolStrip.ChipItem(R.drawable.ic_sym_folder_open,
                    activity.getString(R.string.tl14_save_to_documents)) { saves++ },
                SwToolStrip.ChipItem(null, activity.getString(R.string.tools_result_choose_location)),
                SwToolStrip.ChipItem(null, activity.getString(R.string.tl14_remove_copy))
            )).apply { enableActionPaging(wholeActions = true) }
            activity.setContentView(strip)
            strip.measure(
                View.MeasureSpec.makeMeasureSpec(SwStyle.dp(activity, 320f), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(SwStyle.dp(activity, 160f), View.MeasureSpec.AT_MOST)
            )
            strip.layout(0, 0, strip.measuredWidth, strip.measuredHeight)
            val rail = strip.findViewById<HorizontalScrollView>(R.id.swStripScroll)
            val save = strip.findViewById<ViewGroup>(R.id.swStripContent).getChildAt(0)
            assertTrue(rail.canScrollHorizontally(1))
            val x = (save.left + save.right) / 2f
            val firstY = save.bottom - SwStyle.dp(activity, 9f).toFloat()
            val lastY = firstY - SwStyle.dp(activity, 30f)
            assertTrue(lastY > save.top && firstY < save.bottom && x < rail.width)
            val host = rail.parent as ViewGroup
            var down = 1_000L
            fun event(action: Int, dx: Float, y: Float, elapsed: Long) {
                val motion = MotionEvent.obtain(
                    down, down + elapsed, action, rail.left + x + dx, rail.top + y, 0
                )
                try { host.dispatchTouchEvent(motion) } finally { motion.recycle() }
            }
            event(MotionEvent.ACTION_DOWN, 0f, firstY, 0)
            event(MotionEvent.ACTION_MOVE, 0f, lastY, 32)
            event(MotionEvent.ACTION_UP, 0f, lastY, 64)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("a contained vertical drag never activates Save", 0, saves)

            down += 100
            event(MotionEvent.ACTION_DOWN, 0f, firstY, 0)
            event(MotionEvent.ACTION_UP, 0f, firstY, 40)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("a stationary tap remains a real Save click", 1, saves)

            down += 100
            event(MotionEvent.ACTION_DOWN, 0f, firstY, 0)
            event(MotionEvent.ACTION_MOVE, -SwStyle.dp(activity, 20f).toFloat(), firstY, 24)
            event(MotionEvent.ACTION_MOVE, -SwStyle.dp(activity, 48f).toFloat(), firstY, 48)
            assertTrue("the scroller still receives an ordinary horizontal drag", rail.scrollX > 0)
            event(MotionEvent.ACTION_UP, -SwStyle.dp(activity, 48f).toFloat(), firstY, 72)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("horizontal drag does not activate Save either", 1, saves)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun wholeActionPagesKeepCanonicalChipsAndNoPartialFirstOrPagedLabel() {
        checkWholePages()
    }

    @Test
    @Config(qualifiers = "hi-w320dp-h568dp-xhdpi")
    fun HindiActionPagesAtTheExistingAppFontCapStayWhole() {
        org.robolectric.RuntimeEnvironment.setFontScale(1.3f)
        try {
            checkWholePages(hindi = true)
        } finally {
            org.robolectric.RuntimeEnvironment.setFontScale(1f)
        }
    }

    private fun checkWholePages(hindi: Boolean = false) {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val a = controller.get()
            if (hindi) assertEquals("hi", a.resources.configuration.locales[0].language)
            val resIds = listOf(
                R.string.tools_result_open,
                R.string.tl14_save_to_documents,
                R.string.tools_result_choose_location,
                R.string.tools_result_library,
                R.string.tl14_compress_this_copy,
                R.string.tl14_protect_this_copy,
                R.string.rs_adjust,
                R.string.tl14_remove_copy
            )
            var invoked = 0
            val actions = resIds.map {
                SwToolStrip.ChipItem(R.drawable.ic_sym_folder_open, a.getString(it)) { invoked++ }
            }
            val strip = SwToolStrip.chips(a, actions).apply { enableActionPaging(wholeActions = true) }
            a.setContentView(strip)
            val rail = strip.findViewById<HorizontalScrollView>(R.id.swStripScroll)
            val content = strip.findViewById<ViewGroup>(R.id.swStripContent)
            val pager = strip.findViewById<View>(R.id.museResultRailPager)
            val cue = pager.findViewById<TextView>(R.id.museResultRailCue)
            val position = pager.findViewById<TextView>(R.id.museResultRailPosition)
            for (width in listOf(320f, 411f)) {
                rail.scrollTo(0, 0)
                val widthSpec = View.MeasureSpec.makeMeasureSpec(SwStyle.dp(a, width), View.MeasureSpec.EXACTLY)
                val heightSpec = View.MeasureSpec.makeMeasureSpec(SwStyle.dp(a, 160f), View.MeasureSpec.AT_MOST)
                fun measureFrame() {
                    strip.measure(widthSpec, heightSpec)
                    strip.layout(0, 0, strip.measuredWidth, strip.measuredHeight)
                }
                repeat(4) {
                    measureFrame()
                    strip.refresh()
                }
                // Refresh lays out the next pager text on Android's next frame.
                // Give both live labels that traversal at the same width and height constraints.
                cue.requestLayout()
                position.requestLayout()
                measureFrame()
                val hit = SwStyle.dp(a, 48f)
                assertEquals("horizontal page geometry is not narrowed", strip.width - hit, rail.width)
                assertEquals(hit, pager.width)
                assertTrue(pager.height >= hit && pager.isFocusable)
                assertTrue("the two labels do not overlap", cue.bottom <= position.top)
                for (label in listOf(cue, position)) {
                    val textLayout = checkNotNull(label.layout) { "No measured layout for " + a.resources.getResourceEntryName(label.id) + ": " + label.text }
                    assertEquals(label.text.length, textLayout.getLineEnd(textLayout.lineCount - 1))
                    assertTrue("full line height for ${label.text}",
                        textLayout.height + label.totalPaddingTop + label.totalPaddingBottom <= label.height)
                    assertTrue(label.top >= 0 && label.bottom <= pager.height)
                }
                assertEquals(if (hindi) "और" else "More", cue.text.toString())
                assertEquals(8, content.childCount)
                val seen = linkedSetOf<Int>()
                var advances = 0
                while (true) {
                    val left = rail.scrollX
                    val right = left + rail.width
                    var shown = 0
                    repeat(content.childCount) { i ->
                        val cell = content.getChildAt(i)
                        if (cell.right > left && cell.left < right) {
                            assertTrue("chip $i is physically wholly on the pager-selected page",
                                cell.left >= left && cell.right <= right)
                            assertTrue(cell.width >= hit && cell.height >= hit)
                            assertTrue("a chip isn't repeated between pages", seen.add(i))
                            val text = cell.findViewById<TextView>(R.id.swStripLabel)
                            val layout = checkNotNull(text.layout)
                            assertEquals(a.getString(resIds[i]), text.text.toString())
                            assertEquals(text.text.length, layout.getLineEnd(layout.lineCount - 1))
                            shown++
                        }
                    }
                    assertTrue(shown > 0)
                    assertEquals(View.GONE, strip.findViewById<View>(R.id.swStripFade).visibility)
                    if (!rail.canScrollHorizontally(1)) break
                    assertTrue(advances++ < 8 && pager.performClick())
                    strip.refresh()
                }
                assertEquals((0..7).toList(), seen.toList())
                assertEquals(if (hindi) "शुरू" else "Start", cue.text.toString())
                assertEquals(a.getString(R.string.page_indicator, advances + 1, advances + 1),
                    position.text.toString())
                assertTrue(pager.performClick())
                strip.refresh()
                assertEquals(0, rail.scrollX)
                assertEquals(0, invoked)
            }
        } finally {
            controller.destroy()
        }
    }

    @Test(timeout = 55_000)
    fun setupSuffixMatchesTheActualImageOrArchiveProducedForEachMode() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val repo = ScanRepository(app)
        for (pages in listOf(1, 2)) {
            val id = DocFixtures.saved(repo, app, pages = pages, name = "Fictional source $pages")
            val authority = checkNotNull(repo.getDocument(id)).authoritativePdf
            val original = authority.readBytes()
            for (png in listOf(false, true)) {
                val imageSuffix = if (png) ".png" else ".jpg"
                val suffix = imageSuffix + if (pages == 1) "" else ".zip"
                val mime = if (pages != 1) "application/zip" else if (png) "image/png" else "image/jpeg"
                ActivityScenario.launch<ToolSetupActivity>(
                    ToolSetupActivity.intent(app, "pdf_to_images", id)
                ).use { scenario ->
                    scenario.onActivity { a ->
                        waitFor("source-dependent suffix appears") {
                            a.findViewById<TextView>(R.id.swNameSuffix)?.text?.toString() ==
                                (if (pages == 1) ".jpg" else ".jpg.zip")
                        }
                        a.findViewById<EditText>(R.id.toolSetupName).setText("Fictional images $pages")
                        if (png) assertTrue(a.findViewById<View>(R.id.toolSetupFormatPng).performClick())
                        assertEquals(suffix, a.findViewById<TextView>(R.id.swNameSuffix).text.toString())
                        assertEquals("Fictional images $pages",
                            a.findViewById<EditText>(R.id.toolSetupName).text.toString())
                    }
                    if (png && pages == 2) scenario.recreate()
                    scenario.onActivity { a ->
                        waitFor("the exact suffix and author name survive source/format or recreation") {
                            a.findViewById<TextView>(R.id.swNameSuffix)?.text?.toString() == suffix &&
                                a.findViewById<EditText>(R.id.toolSetupName)?.text?.toString() == "Fictional images $pages"
                        }
                        val launch = shadowOf(a)
                        assertTrue(a.findViewById<View>(R.id.toolSetupRun).performClick())
                        waitFor("the genuine image export opened Result") {
                            launch.peekNextStartedActivity()?.component?.className == ToolResultActivity::class.java.name
                        }
                        val intent = checkNotNull(launch.nextStartedActivity)
                        assertEquals(mime, intent.getStringExtra("mime"))
                        val output = File(checkNotNull(intent.getStringArrayListExtra("files")).single())
                        assertEquals("Fictional images $pages$suffix", output.name)
                        if (pages > 1) {
                            ZipFile(output).use { zip ->
                                assertEquals(listOf("page_001$imageSuffix", "page_002$imageSuffix"),
                                    zip.entries().toList().map { it.name })
                                zip.entries().toList().forEach { entry ->
                                    zip.getInputStream(entry).use { input ->
                                        assertEquals(if (png) 0x89 else 0xff, input.read())
                                    }
                                }
                            }
                        } else {
                            output.inputStream().use { assertEquals(if (png) 0x89 else 0xff, it.read()) }
                        }
                    }
                }
                assertArrayEquals(original, authority.readBytes())
            }
        }
    }

    @Test
    fun widerLabelWrapsAndLayoutReflowAlignsTheExistingLogicalPage() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val a = controller.get()
            val title = "Choose an entirely different location for this finished document"
            val strip = SwToolStrip.chips(a, List(6) {
                SwToolStrip.ChipItem(R.drawable.ic_sym_folder_open, title)
            }).apply {
                // Keep keyboard focus outside the action cells for this geometry scenario.
                descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                enableActionPaging(wholeActions = true)
            }
            a.setContentView(strip)
            val rail = strip.findViewById<HorizontalScrollView>(R.id.swStripScroll)
            val content = strip.findViewById<ViewGroup>(R.id.swStripContent)
            fun layout(widthDp: Float) {
                repeat(3) {
                    strip.measure(
                        View.MeasureSpec.makeMeasureSpec(SwStyle.dp(a, widthDp), View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(SwStyle.dp(a, 160f), View.MeasureSpec.AT_MOST)
                    )
                    strip.layout(0, 0, strip.measuredWidth, strip.measuredHeight)
                    strip.refresh()
                }
            }

            layout(411f)
            val action = content.getChildAt(0)
            val text = action.findViewById<TextView>(R.id.swStripLabel)
            val label = checkNotNull(text.layout)
            assertTrue("wide chip wraps instead of forcing a one-line crop", label.lineCount > 1)
            assertEquals(title.length, label.getLineEnd(label.lineCount - 1))
            assertTrue(action.right <= rail.width && text.bottom <= action.height)
            val scrolled = rail.width + SwStyle.dp(a, 17f)
            rail.scrollTo(scrolled, 0)
            layout(411f)
            assertEquals("unchanged layout does not cancel manual scrolling", scrolled, rail.scrollX)
            layout(320f)
            assertEquals("changed layout aligns the next logical page", rail.width, rail.scrollX)
            assertEquals(rail.scrollX, content.getChildAt(1).left)
            assertTrue(content.getChildAt(1).right <= 2 * rail.width)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun liveFormBoundsExplainTheInterpretedIntervalWithoutChangingFields() {
        checkFormBounds()
    }

    @Test
    @Config(qualifiers = "hi-w320dp-h568dp-xhdpi")
    fun liveFormBoundsUseTheActualHindiResource() {
        checkFormBounds(hindi = true)
    }

    private fun checkFormBounds(hindi: Boolean = false) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        ActivityScenario.launch<FormReadyActivity>(FormReadyActivity.intent(app)).use { scenario ->
            scenario.onActivity { a ->
                if (hindi) assertEquals("hi", a.resources.configuration.locales[0].language)
                a.useBitmapForTest(Bitmap.createBitmap(200, 230, Bitmap.Config.ARGB_8888), "fictional-photo.jpg")
                val min = a.findViewById<EditText>(R.id.formReadyMinKb)
                val max = a.findViewById<EditText>(R.id.formReadyMaxKb)
                val info = a.findViewById<TextView>(R.id.formReadyKbInfo)
                val error = a.findViewById<TextView>(R.id.formReadyBandError)
                val make = a.findViewById<View>(R.id.formReadyApply)
                min.setText("20")
                max.setText("50")
                val numbers = NumberFormat.getIntegerInstance(a.resources.configuration.locales[0])
                val first = numbers.format(20_480)
                val last = numbers.format(50_000)
                val expected = if (hindi) "$first से $last बाइट" else "$first to $last bytes"
                assertEquals(expected, info.text.toString())
                assertTrue(info.isClickable && info.isFocusable && info.minimumHeight >= SwStyle.dp(a, 48f))
                assertTrue("valid size limits with a photo enable Make", make.isShown && make.isEnabled)
                assertFalse(error.isShown)

                max.setText("20")
                assertFalse("an empty interpreted interval disables Make", make.isEnabled)
                assertTrue(error.isShown)
                assertEquals(
                    if (hindi) "कोई आकार इन सीमाओं में नहीं है। अधिकतम सीमा बढ़ाएँ।" else "No size fits. Raise the maximum.",
                    error.text.toString()
                )
                assertEquals(a.getString(R.string.form1_kb_info_title), info.text.toString())
                // Even a programmatic performClick must not start the encoder with invalid bounds.
                make.performClick()
                assertFalse(make.isEnabled)
                assertFalse(a.ioFinishedForTest)
                assertEquals(null, a.lastOutputForTest())

                max.setText("21")
                assertTrue("raising just the upper bound restores Make", make.isEnabled)
                assertFalse(error.isShown)
                max.setText("19")
                assertFalse(make.isEnabled)
                assertTrue(error.isShown)
                assertEquals(a.getString(R.string.form1_kb_max_below_min, 20), error.text.toString())
                assertEquals(a.getString(R.string.form1_kb_info_title), info.text.toString())
                assertFalse(info.text.toString().contains(first))
            }
        }
    }
}
