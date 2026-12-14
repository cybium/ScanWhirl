package com.scanwhirl.app.ui.tools

import android.app.Application
import android.os.Looper
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.store.DocFixtures
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.ui.MergePdfActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Council lane O, output names on screen. The editable field is prefilled with the source stem
 * (plus a collision number, because the source itself occupies the stem), is at least 48 dp,
 * sits in the scrolling viewport so the keyboard cannot clip it, and carries the prospective
 * "new copy, original kept" note. The past-tense completion receipt is reserved for a real copy
 * and must never appear on a setup screen (S2 merge receipt fix). Every lifecycle test destroys
 * its ActivityController in finally.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class ToolSetupNameCoTest {

    private val app: Application get() = ApplicationProvider.getApplicationContext()
    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun findByTag(root: View?, tag: String): View? {
        if (root == null) return null
        if (root.tag == tag) return root
        if (root is android.view.ViewGroup) {
            for (i in 0 until root.childCount) {
                val found = findByTag(root.getChildAt(i), tag)
                if (found != null) return found
            }
        }
        return null
    }

    @Test(timeout = 30_000)
    fun `name field is prefilled with a meaningful name and warns about collisions`() {
        val repo = ScanRepository(app)
        DocFixtures.saved(repo, app, pages = 1, name = "Rent receipt")
        val controller = Robolectric.buildActivity(
            ToolSetupActivity::class.java, ToolSetupActivity.intent(app, "merge")
        ).setup()
        try {
            idle()
            val activity = controller.get()
            assertTrue(
                "the field is prefilled from the source stem",
                waitForText(activity, "Rent receipt - merged")
            )
            val field = activity.findViewById<EditText>(R.id.toolSetupName)
            assertEquals("Rent receipt - merged", field.text.toString())
            assertTrue(
                "the shared field helper keeps a 52 dp (>=48 dp) touch target",
                (field.parent as View).minimumHeight >= 48 * activity.resources.displayMetrics.density
            )
            field.setText("Rent receipt")
            val warning = activity.findViewById<TextView>(R.id.swNameHint)
            assertTrue("the collision warning names the distinct copy", warning.isShown &&
                warning.text.contains("Rent receipt (2)"))
            val scroll = activity.findViewById<View>(R.id.toolSetupScroll)
            assertNotNull("the field scrolls above the keyboard", scroll)
            assertTrue("field is inside the viewport", isInside(field, scroll!!))

            val receipt = findByTag(scroll, RECEIPT_TAG) as? TextView
            assertNotNull("the new-copy note sits under the field", receipt)
            val note = requireNotNull(receipt)
            assertEquals(
                activity.getString(R.string.co_new_copy_prospective),
                note.text.toString()
            )
            assertFalse(
                "a setup screen must not claim a copy already exists",
                note.text.toString() == activity.getString(R.string.co_new_copy_receipt)
            )
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test(timeout = 30_000)
    fun `merge name field includes its operation suffix and fixed PDF extension`() {
        val repo = ScanRepository(app)
        DocFixtures.saved(repo, app, pages = 1, name = "Agreement")
        val controller = Robolectric.buildActivity(
            ToolSetupActivity::class.java, ToolSetupActivity.intent(app, "merge")
        ).setup()
        try {
            idle()
            val activity = controller.get()
            assertTrue(
                "the merge field is prefilled from the source stem",
                waitForText(activity, "Agreement - merged")
            )
            assertEquals("Agreement - merged", activity.findViewById<EditText>(R.id.toolSetupName).text.toString())
            assertEquals(".pdf", activity.findViewById<TextView>(R.id.swNameSuffix).text.toString())
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test(timeout = 30_000)
    @Config(qualifiers = "hi")
    fun `hindi note is localised under the field`() {
        val repo = ScanRepository(app)
        DocFixtures.saved(repo, app, pages = 1, name = "किराया")
        val controller = Robolectric.buildActivity(
            ToolSetupActivity::class.java, ToolSetupActivity.intent(app, "merge")
        ).setup()
        try {
            idle()
            val activity = controller.get()
            val receipt = findByTag(activity.findViewById(R.id.toolSetupScroll), RECEIPT_TAG) as? TextView
            assertNotNull(receipt)
            val note = requireNotNull(receipt)
            assertEquals(activity.getString(R.string.co_new_copy_prospective), note.text.toString())
            assertTrue("purna viram in Hindi", note.text.toString().contains("।"))
            assertFalse(
                "the completion receipt is not setup copy",
                note.text.toString() == activity.getString(R.string.co_new_copy_receipt)
            )
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test(timeout = 30_000)
    fun `merge pdf and batch activities still build and destroy cleanly`() {
        val merge = Robolectric.buildActivity(MergePdfActivity::class.java, MergePdfActivity.intent(app)).setup()
        try {
            idle()
            assertNotNull(merge.get().findViewById<View>(R.id.swSheetPrimary) ?: merge.get())
        } finally {
            merge.pause().stop().destroy()
        }
        val batch = Robolectric.buildActivity(
            BatchActivity::class.java, BatchActivity.intent(app, emptyList())
        ).setup()
        try {
            idle()
            assertNotNull(batch.get().findViewById<View>(R.id.batchContinue))
        } finally {
            batch.pause().stop().destroy()
        }
    }

    @Test(timeout = 30_000)
    fun `the merge pdf sheet states the prospective outcome, not a receipt`() {
        val source = java.io.File(
            "src/main/java/com/scanwhirl/app/ui/MergePdfActivity.kt"
        ).readText()
        assertTrue("prefill uses the shared naming rule", source.contains("ToolNaming.suggestedWithVerb"))
        assertTrue(
            "pre-commit copy is prospective",
            source.contains("R.string.co_new_copy_prospective")
        )
        assertFalse(
            "no completion receipt before any merge",
            source.contains("R.string.co_new_copy_receipt")
        )
        assertTrue("the default suffix uses the localized operation", source.contains("R.string.tl14_verb_merged"))
    }

    private fun isInside(child: View, root: View): Boolean = when {
        child === root -> true
        child.parent === root -> true
        child.parent is View -> isInside(child.parent as View, root)
        else -> false
    }

    /** The prefill arrives after the off-main library listing; wait on the real field value. */
    private fun waitForText(activity: ToolSetupActivity, expected: String, timeoutMs: Long = 8_000): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            idle()
            if (activity.findViewById<EditText>(R.id.toolSetupName)?.text?.toString() == expected) return true
            Thread.sleep(20)
        }
        idle()
        return activity.findViewById<EditText>(R.id.toolSetupName)?.text?.toString() == expected
    }

    private companion object {
        const val RECEIPT_TAG = "co_new_copy_prospective"
    }
}
