package com.scanwhirl.app.ui.render

import android.app.Application
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Looper
import androidx.core.graphics.ColorUtils
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.ui.shell.ShellActivity
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The renders must be byte-identical for the same commit, in any order. Round 3's dark and light
 * renders of the SAME binary differed in the Scan disc's ink (white vs near-black) because
 * shared resource state leaked between variants (a themed colour cache, a cached/mutated
 * drawable, a night-mode delegate). This test renders one variant, renders the opposite theme in
 * between, and renders the first variant again — both orders — and requires identical bytes.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w320dp-h640dp-xhdpi")
class RenderDeterminismTest {

    private val app: Application = ApplicationProvider.getApplicationContext()

    private class Shot(val bytes: ByteArray, val discInk: Int)

    private fun render(dark: Boolean, name: String): Shot {
        val outcome = RenderMatrix.render(
            screen = "determinism-$name",
            variants = listOf(RenderMatrix.Variant(320, 640, 1f, dark)),
            primary = listOf(R.id.swNavScan),
            launch = { Robolectric.buildActivity(ShellActivity::class.java).setup() },
            prepare = { activity ->
                (activity as ShellActivity).showTab(ShellActivity.Tab.TOOLS)
                shadowOf(Looper.getMainLooper()).idle()
            }
        ).single()
        return Shot(outcome.file.readBytes(), discInk(outcome))
    }

    /** The disc's rendered ink, sampled from the PNG (never from a resource lookup). */
    private fun discInk(outcome: RenderMatrix.Outcome): Int {
        val bitmap = BitmapFactory.decodeFile(outcome.file.path)
        val counts = HashMap<Int, Int>()
        val cx = bitmap.width / 2
        for (y in (bitmap.height * 0.86f).toInt() until (bitmap.height * 0.90f).toInt()) {
            for (x in cx - 40 until cx + 40) {
                if (x < 0 || x >= bitmap.width || y < 0 || y >= bitmap.height) continue
                val c = bitmap.getPixel(x, y)
                counts[c] = (counts[c] ?: 0) + 1
            }
        }
        bitmap.recycle()
        val sorted = counts.entries.sortedByDescending { it.value }
        val face = sorted.firstOrNull()?.key ?: Color.TRANSPARENT
        return sorted.drop(1).maxByOrNull { ColorUtils.calculateContrast(it.key, face) }?.key
            ?: Color.TRANSPARENT
    }

    @Test(timeout = 600_000)
    fun `light renders identically after a dark render`() {
        val first = render(dark = false, name = "a")
        render(dark = true, name = "b")
        val second = render(dark = false, name = "c")
        assertArrayEquals(
            "the light render must not depend on what ran before it",
            first.bytes, second.bytes
        )
        assertEquals("the disc ink must match the light face", first.discInk, second.discInk)
    }

    @Test(timeout = 600_000)
    fun `dark renders identically after a light render`() {
        val first = render(dark = true, name = "a")
        render(dark = false, name = "b")
        val second = render(dark = true, name = "c")
        assertArrayEquals(
            "the dark render must not depend on what ran before it",
            first.bytes, second.bytes
        )
        assertEquals("the disc ink must match the dark face", first.discInk, second.discInk)
    }
}
