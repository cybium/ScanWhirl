package com.scanwhirl.app.ui.pagegrid

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.ui.DocumentViewerActivity
import com.scanwhirl.app.ui.kit.SwStyle
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import kotlin.math.max
import kotlin.math.min

/**
 * N3: the selection check overlays arbitrary page art (white, black and a saturated green
 * photo). It must carry an opaque face and a texture-independent ring/ink at >=3:1 in both
 * selected and unselected states, so a green page cannot swallow the mark.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-xhdpi")
class PageGridCheckContrastTest {

    private lateinit var app: Application
    private lateinit var repo: ScanRepository

    @Before fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        repo = ScanRepository(app)
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun waitFor(condition: () -> Boolean) {
        val until = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < until) {
            idle()
            if (condition()) return
            Thread.sleep(20)
        }
        assertTrue("the screen settles", condition())
    }

    private fun layout(a: Activity) {
        val dm = a.resources.displayMetrics
        val root = a.findViewById<ViewGroup>(android.R.id.content)
        repeat(2) {
            root.measure(
                View.MeasureSpec.makeMeasureSpec(dm.widthPixels, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(dm.heightPixels, View.MeasureSpec.EXACTLY)
            )
            root.layout(0, 0, dm.widthPixels, dm.heightPixels)
        }
        idle()
    }

    private fun page(file: File, color: Int) {
        val bitmap = Bitmap.createBitmap(120, 160, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(color)
        FileOutputStream(file).use { bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        bitmap.recycle()
    }

    @Test(timeout = 60_000)
    fun `selection check keeps 3 to 1 on white black and saturated page art`() {
        val dir = File(app.cacheDir, "check_contrast_${UUID.randomUUID()}").apply { mkdirs() }
        val pages = listOf(Color.WHITE, Color.BLACK, Color.rgb(0, 200, 0)).mapIndexed { i, color ->
            File(dir, "p$i.jpg").also { page(it, color) }
        }
        val id = runBlocking {
            repo.saveScan(pages.map { Uri.fromFile(it) }, null, "Check contrast").id
        }
        try {
            androidx.test.core.app.ActivityScenario.launch<DocumentViewerActivity>(
                DocumentViewerActivity.intent(app, id)
            ).use { scenario ->
                scenario.onActivity { activity ->
                    waitFor {
                        activity.findViewById<TextView>(R.id.pageCount).text.isNotEmpty()
                    }
                    layout(activity)
                    activity.findViewById<View>(R.id.ux130_l4_select_pages).performClick()
                    activity.toggleSelected(0)
                    val grid = activity.findViewById<PageGridView>(R.id.pageList)
                    grid.refresh()
                    layout(activity)
                    waitFor {
                        grid.childCount >= 1 &&
                            (0 until grid.childCount).all { index ->
                                grid.getChildAt(index).findViewById<ImageView>(R.id.pageThumb)
                                    ?.drawable is BitmapDrawable
                            }
                    }

                    val surface = SwStyle.color(activity, R.color.tok_surface)
                    val text = SwStyle.color(activity, R.color.tok_text_2)
                    val accent = SwStyle.color(activity, R.color.tok_accent)
                    val onAccent = SwStyle.color(activity, R.color.tok_on_accent)
                    assertTrue("unchecked ring >= 3:1 on its opaque face",
                        ratio(text, surface) >= 3.0)
                    assertTrue("checked ink >= 3:1 on its opaque face",
                        ratio(onAccent, accent) >= 3.0)

                    var checked = 0
                    var unchecked = 0
                    for (i in 0 until grid.childCount) {
                        val cell = grid.getChildAt(i) as? ViewGroup ?: continue
                        val check = cell.findViewById<ImageView>(R.id.checkSelect) ?: continue
                        val art = cell.findViewById<ImageView>(R.id.pageThumb)?.drawable
                        assertTrue("the page art is a real bitmap ($i)", art is BitmapDrawable)
                        assertTrue("the check has a laid-out target", check.width > 0 && check.height > 0)
                        val target = check.parent as View
                        assertEquals("20 dp visual", SwStyle.dp(activity, 20f), check.width)
                        assertEquals("48 dp touch target", SwStyle.dp(activity, 48f), target.width)
                        assertEquals("8 dp top inset", SwStyle.dp(activity, 8f), check.top)
                        assertEquals("8 dp end inset", SwStyle.dp(activity, 8f), target.width - check.right)
                        val face = Bitmap.createBitmap(check.width, check.height, Bitmap.Config.ARGB_8888)
                        check.draw(Canvas(face))
                        // 4 dp from the left edge is inside the ring, clear of the 18 dp glyph.
                        val x = (4 * activity.resources.displayMetrics.density).toInt()
                            .coerceIn(1, max(1, check.width - 2))
                        val pixel = face.getPixel(x, check.height / 2)
                        face.recycle()
                        assertEquals("the check face is opaque ($i)", 255, Color.alpha(pixel))
                        val selected = cell.isSelected
                        if (selected) {
                            assertEquals("the checked face is the accent fill ($i)", accent, pixel)
                            assertEquals(
                                "the checked ink is on-accent",
                                onAccent,
                                check.imageTintList?.defaultColor
                            )
                            checked++
                        } else {
                            assertEquals("the unchecked face is the surface ($i)", surface, pixel)
                            unchecked++
                        }
                    }
                    assertTrue("one selected page is covered", checked >= 1)
                    assertTrue("unselected pages are covered", unchecked >= 1)
                }
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun ratio(foreground: Int, background: Int): Double {
        val a = luminance(foreground)
        val b = luminance(background)
        return (max(a, b) + 0.05) / (min(a, b) + 0.05)
    }

    private fun luminance(color: Int): Double {
        fun channel(value: Int): Double {
            val c = value / 255.0
            return if (c <= 0.03928) c / 12.92 else Math.pow((c + 0.055) / 1.055, 2.4)
        }
        return 0.2126 * channel(Color.red(color)) +
            0.7152 * channel(Color.green(color)) +
            0.0722 * channel(Color.blue(color))
    }
}
