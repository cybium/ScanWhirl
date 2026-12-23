package com.scanwhirl.app.ux130.l3

import android.app.Application
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.ui.MergePdfActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * L3-04 — accessible external merge and batch options.
 *
 * RED on base: no lane move actions/position string, no lane ids, 40dp merge
 * controls, drag-only reorder. GREEN when 48dp controls and named earlier/later
 * actions exist and the batch summary scrolls inside a bounded height.
 */
class L3_04_MergeBatchAccessibilityTest {

    @Test
    fun `EN and HI carry the merge reorder wording with parity`() {
        val en = L3Resources.en()
        val hi = L3Resources.hi()
        assertEquals(
            "lane string names match",
            en.keys.filter { !it.contains('[') }.toSet(),
            hi.keys.filter { !it.contains('[') }.toSet()
        )
        assertEquals("Move earlier", en["ux130_l3_merge_move_earlier"])
        assertEquals("Move later", en["ux130_l3_merge_move_later"])
        assertEquals("File %1\$d of %2\$d", en["ux130_l3_merge_file_position"])
        assertEquals("पहले ले जाएँ", hi["ux130_l3_merge_move_earlier"])
        assertEquals("बाद में ले जाएँ", hi["ux130_l3_merge_move_later"])
        assertTrue(
            "Hindi keeps both format arguments",
            hi["ux130_l3_merge_file_position"].orEmpty().contains("%1\$d") &&
                hi["ux130_l3_merge_file_position"].orEmpty().contains("%2\$d")
        )
    }

    @Test
    fun `lane ids exist for the two named merge actions`() {
        val ids = L3Resources.ids()
        assertTrue("missing move-earlier id", "ux130_l3_merge_move_earlier" in ids)
        assertTrue("missing move-later id", "ux130_l3_merge_move_later" in ids)
    }

    @Test
    fun `merge item controls are 48dp and reorder has named actions`() {
        val item = java.io.File("src/main/res/layout/item_merge_pdf.xml").readText()
        assertTrue("drag handle must be 48dp", item.contains("android:layout_width=\"48dp\""))
        assertTrue("preview and remove must be 48dp", item.contains("android:layout_height=\"48dp\""))
        assertTrue("move earlier button exists", item.contains("@+id/ux130_l3_merge_move_earlier"))
        assertTrue("move later button exists", item.contains("@+id/ux130_l3_merge_move_later"))
        assertTrue("position label exists", item.contains("@+id/ux130_l3_merge_position"))

        val activity = java.io.File("src/main/res/layout/activity_merge_pdf.xml").readText()
        assertTrue("dock buttons clear 48dp", activity.contains("android:minHeight=\"48dp\""))

        val code = java.io.File("src/main/java/com/scanwhirl/app/ui/MergePdfActivity.kt").readText()
        assertTrue("earlier action is wired", code.contains("ux130_l3_merge_move_earlier"))
        assertTrue("later action is wired", code.contains("ux130_l3_merge_move_later"))
        assertTrue("position is spoken", code.contains("ux130_l3_merge_file_position"))
    }

    @Test
    fun `batch chips wrap at 48dp with selected state and a bounded summary`() {
        val code = java.io.File("src/main/java/com/scanwhirl/app/ui/tools/BatchActivity.kt").readText()
        assertTrue("chips are 48dp", code.contains("SwStyle.dp(this@BatchActivity, 48f)"))
        assertTrue("chips expose checked state", code.contains("AccessibilityNodeInfo"))
        assertTrue("summary scrolls independently", code.contains("NestedScrollView"))
        assertTrue("summary is capped at half the screen", code.contains("SUMMARY_MAX_HEIGHT"))
        assertTrue("Share all stays in the sheet footer", code.contains("R.string.tools_batch_share_all"))
    }
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class MergePositionUiTest {
    private val app: Application get() = ApplicationProvider.getApplicationContext()
    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    @After
    fun resetLocale() {
        RuntimeEnvironment.setQualifiers("en-w360dp-h800dp-xhdpi")
    }

    @Test(timeout = 60_000)
    fun `move and remove rebind the position labels of every affected row`() {
        for (locale in listOf("en", "hi-rIN")) {
            RuntimeEnvironment.setQualifiers("$locale-w360dp-h800dp-xhdpi")
            val names = arrayListOf("A.pdf", "B.pdf", "C.pdf")
            val state = Bundle().apply {
                putStringArrayList("co_merge_picked_name", names)
                putStringArrayList("co_merge_picked_uri", ArrayList(names.map { "content://l3/$it" }))
            }
            val controller = Robolectric.buildActivity(
                MergePdfActivity::class.java, MergePdfActivity.intent(app)
            ).setup(state)
            try {
                idle()
                val activity = controller.get()
                val list = activity.findViewById<RecyclerView>(R.id.mergeList)
                list.itemAnimator = null
                layout(list)
                assertRows(activity, list, names)
                // A keyboard/assistive route can't invoke an impossible endpoint action.
                row(list, 0).findViewById<View>(R.id.ux130_l3_merge_move_earlier).performClick()
                row(list, 2).findViewById<View>(R.id.ux130_l3_merge_move_later).performClick()
                assertRows(activity, list, names)

                // Named action, the TalkBack/keyboard reorder path: A moves later.
                row(list, 0).findViewById<View>(R.id.ux130_l3_merge_move_later).performClick()
                idle()
                layout(list)
                assertRows(activity, list, listOf("B.pdf", "A.pdf", "C.pdf"))

                // Preview still opens the moved row's own PDF, not its neighbour's.
                shadowOf(activity).clearNextStartedActivities()
                row(list, 1).findViewById<View>(R.id.btnPreview).performClick()
                val preview = requireNotNull(shadowOf(activity).nextStartedActivity)
                assertEquals("content://l3/A.pdf", preview.data.toString())

                row(list, 1).findViewById<View>(R.id.ux130_l3_merge_move_earlier).performClick()
                idle()
                layout(list)
                assertRows(activity, list, names)
                row(list, 0).findViewById<View>(R.id.ux130_l3_merge_move_later).performClick()
                idle()
                layout(list)
                assertRows(activity, list, listOf("B.pdf", "A.pdf", "C.pdf"))

                // Removing the middle row must refresh the earlier row's denominator too.
                row(list, 1).findViewById<View>(R.id.btnRemove).performClick()
                idle()
                layout(list)
                assertRows(activity, list, listOf("B.pdf", "C.pdf"))
                row(list, 1).findViewById<View>(R.id.btnRemove).performClick()
                idle()
                layout(list)
                assertRows(activity, list, listOf("B.pdf"))
            } finally {
                controller.pause().stop().destroy()
            }
        }
    }

    private fun layout(list: RecyclerView) {
        list.measure(
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY)
        )
        list.layout(0, 0, 1080, 1920)
    }

    private fun row(list: RecyclerView, position: Int): View =
        requireNotNull(list.findViewHolderForAdapterPosition(position)) {
            "row $position is laid out"
        }.itemView

    private fun assertRows(activity: MergePdfActivity, list: RecyclerView, names: List<String>) {
        assertEquals("adapter count", names.size, requireNotNull(list.adapter).itemCount)
        for (position in names.indices) {
            val itemView = row(list, position)
            assertEquals(
                "row $position file",
                names[position],
                itemView.findViewById<TextView>(R.id.pdfName).text.toString()
            )
            val where = activity.getString(
                R.string.ux130_l3_merge_file_position, position + 1, names.size
            )
            assertEquals(
                "row $position position",
                where,
                itemView.findViewById<TextView>(R.id.ux130_l3_merge_position).text.toString()
            )
            assertMoveState(itemView.findViewById(R.id.ux130_l3_merge_move_earlier), position > 0)
            assertMoveState(itemView.findViewById(R.id.ux130_l3_merge_move_later), position < names.lastIndex)
            assertEquals(
                "row $position move-earlier TalkBack",
                "${activity.getString(R.string.ux130_l3_merge_move_earlier)}, $where",
                itemView.findViewById<View>(R.id.ux130_l3_merge_move_earlier)
                    .contentDescription?.toString()
            )
            assertEquals(
                "row $position move-later TalkBack",
                "${activity.getString(R.string.ux130_l3_merge_move_later)}, $where",
                itemView.findViewById<View>(R.id.ux130_l3_merge_move_later)
                    .contentDescription?.toString()
            )
        }
    }
    private fun assertMoveState(view: View, enabled: Boolean) {
        assertEquals(enabled, view.isEnabled)
        assertEquals(enabled, view.isClickable)
        assertEquals(enabled, view.isFocusable)
        assertEquals(if (enabled) 1f else 0.38f, view.alpha, 0f)
        assertEquals((48 * view.resources.displayMetrics.density).toInt(), view.width)
    }
}
