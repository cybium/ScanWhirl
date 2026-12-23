package com.scanwhirl.app.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Rect
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.store.DocFixtures
import com.scanwhirl.app.store.ScanRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Owner QA run 1 (022/023_crop_panel): a preset must reshape the frame, the frame must have
 * draggable corner + edge handles, the preset row must scroll to its last chip, and the page
 * toolbar must be hidden while cropping.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class CropPanelTest {

    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private val repo get() = ScanRepository(app)

    private fun cropView(): CropView = CropView(app).apply {
        setImage(Bitmap.createBitmap(400, 600, Bitmap.Config.ARGB_8888))
        measure(
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY)
        )
        layout(0, 0, 1080, 1920)
    }

    private fun drag(view: CropView, fromIndex: Int, dx: Float, dy: Float) {
        val points = view.handlePoints()
        val x = points[fromIndex * 2]
        val y = points[fromIndex * 2 + 1]
        view.onTouchEvent(MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, x, y, 0))
        view.onTouchEvent(MotionEvent.obtain(0, 0, MotionEvent.ACTION_MOVE, x + dx, y + dy, 0))
        view.onTouchEvent(MotionEvent.obtain(0, 0, MotionEvent.ACTION_UP, x + dx, y + dy, 0))
    }

    @Test
    fun `a preset reshapes the frame to its aspect ratio and stays inside the image`() {
        val view = cropView()
        val ratio = 85.6f / 54f
        view.aspectRatio = ratio

        val crop = view.getCropRect()
        assertEquals("preset must change the frame", ratio, crop.width() / crop.height(), 0.02f)
        assertTrue(crop.left >= 0f && crop.top >= 0f)
        assertTrue(crop.right <= 400f && crop.bottom <= 600f)
    }

    @Test
    fun `corner and edge handles both move the frame`() {
        val view = cropView()
        val before = view.getCropRect()

        // Top-right corner (index 1) dragged in.
        drag(view, 1, -140f, 120f)
        val afterCorner = view.getCropRect()
        assertTrue("corner handle must move the frame", afterCorner.right < before.right - 1f)

        // Right edge (index 5) dragged left.
        drag(view, 5, -120f, 0f)
        val afterEdge = view.getCropRect()
        assertTrue("edge handle must move the frame", afterEdge.right < afterCorner.right - 1f)
    }

    @Test
    fun `a preset keeps its aspect while a handle is dragged`() {
        val view = cropView()
        val ratio = 35f / 45f
        view.aspectRatio = ratio
        drag(view, 0, 90f, 90f)
        val crop = view.getCropRect()
        assertEquals(ratio, crop.width() / crop.height(), 0.03f)
    }

    @Test
    fun `all eight handles are laid out inside the view`() {
        val view = cropView()
        val points = view.handlePoints()
        assertEquals("4 corners + 4 edges", 16, points.size)
        for (i in 0 until 8) {
            val x = points[i * 2]
            val y = points[i * 2 + 1]
            assertTrue("handle $i x=$x", x in 0f..1080f)
            assertTrue("handle $i y=$y", y in 0f..1920f)
        }
    }

    @Test
    fun `editor opt in keeps complete crop handles on modern and compact width`() {
        for (widthDp in listOf(411, 320)) {
            val view = CropView(app)
            val density = view.resources.displayMetrics.density
            val width = (widthDp * density).roundToInt()
            val height = (440 * density).roundToInt()
            val leftSystem = (29 * density).roundToInt()
            val rightSystem = (14 * density).roundToInt()
            view.layout(0, 0, width, height)
            view.setImage(Bitmap.createBitmap(640, 480, Bitmap.Config.ARGB_8888))

            // Other CropView callers retain the full-bleed fit.
            assertEquals(0f, view.handlePoints()[0], .01f)
            val before = view.getCropRect()
            view.keepPageHandlesInside(leftSystem, rightSystem)
            val radius = 24f * density
            val pos = view.handlePoints()
            assertTrue(pos[0] >= leftSystem + 8f * density - .01f)
            assertTrue(width - pos[2] >= radius - .01f)
            assertEquals(before, view.getCropRect())
            for (index in 0 until 8) {
                val bounds = Rect()
                checkNotNull(view.nodeForVirtualViewForTest(index + 1)).getBoundsInParent(bounds)
                assertTrue("handle ${index + 1}: $bounds", bounds.left >= 0 && bounds.top >= 0 &&
                    bounds.right <= width && bounds.bottom <= height)
                // Parent bounds round float coordinates to pixels.
                val minimum = ceil(48f * density).toInt() - 1
                assertTrue(bounds.width() >= minimum && bounds.height() >= minimum)
            }
        }
    }

    @Test
    fun `editor crop gutter keeps mapping and does not reset crop on system layout changes`() {
        val view = CropView(app)
        val density = view.resources.displayMetrics.density
        val width = (320 * density).roundToInt()
        val height = (280 * density).roundToInt()
        view.keepPageHandlesInside(0, 0)
        view.layout(0, 0, width, height)
        view.setImage(Bitmap.createBitmap(640, 480, Bitmap.Config.ARGB_8888))
        val handles = view.handlePoints()
        val deltaX = 36f * density
        val deltaY = 28f * density
        val mappedX = deltaX * 640 / (handles[2] - handles[0])
        val mappedY = deltaY * 480 / (handles[5] - handles[1])
        drag(view, 0, deltaX, deltaY)
        val drawn = view.getCropRect()
        assertEquals(mappedX, drawn.left, .05f)
        assertEquals(mappedY, drawn.top, .05f)
        assertEquals(640f, drawn.right, .01f)
        assertEquals(480f, drawn.bottom, .01f)

        view.keepPageHandlesInside((33 * density).roundToInt(), 0)
        view.layout(0, 0, width + (37 * density).roundToInt(), height)
        assertEquals(drawn, view.getCropRect())
    }

    @Test
    fun `editor crop keeps a compact strip usable and a small existing frame expandable`() {
        val view = CropView(app)
        val density = view.resources.displayMetrics.density
        val width = (320 * density).roundToInt()
        val height = (280 * density).roundToInt()
        view.keepPageHandlesInside(0, 0)
        view.layout(0, 0, width, height)
        view.setImage(Bitmap.createBitmap(640, 100, Bitmap.Config.ARGB_8888))
        // Full width is 50dp tall; a 24dp side gutter would give this strip just 42.5dp.
        assertEquals(0f, view.handlePoints()[0], .01f)
        val afterOpen = view.getCropRect()
        drag(view, 0, 30f * density, 8f * density)
        val afterDrag = view.getCropRect()
        assertTrue(afterDrag.left > afterOpen.left && afterDrag.top >= afterOpen.top)
        assertTrue(afterDrag.right == 640f && afterDrag.bottom == 100f)

        view.setImage(Bitmap.createBitmap(640, 480, Bitmap.Config.ARGB_8888))
        view.setCropRect(RectF(6f, 6f, 9f, 20f))
        view.keepPageHandlesInside((33 * density).roundToInt(), 0)
        drag(view, 0, -2f * density, -2f * density)
        assertTrue(view.getCropRect().left < 6f && view.getCropRect().top < 6f)
        assertEquals(9f, view.getCropRect().right, .01f)
        assertEquals(20f, view.getCropRect().bottom, .01f)
        val narrow = view.getCropRect()
        val points = view.handlePoints()
        val dx = 8f * density
        val expectedRight = narrow.right + dx * narrow.width() / (points[2] - points[0])
        drag(view, 5, dx, 0f)
        assertEquals(expectedRight, view.getCropRect().right, .05f)
        assertEquals(narrow.left, view.getCropRect().left, .01f)
    }

    @Test
    fun `crop mode hides the page toolbar and shows only cancel and apply`() {
        val id = DocFixtures.saved(repo, app, pages = 1)
        ActivityScenario.launch<PageViewerActivity>(PageViewerActivity.intent(app, id, 0)).use { scenario ->
            scenario.onActivity { it.findViewById<View>(R.id.btnCrop)!!.performClick() }
            var open = false
            assertTrue("crop overlay opens", pollUntil {
                scenario.onActivity {
                    open = it.findViewById<View>(R.id.cropOverlay)!!.visibility == View.VISIBLE
                }
                open
            })
            scenario.onActivity { activity ->
                assertEquals(View.GONE, activity.findViewById<View>(R.id.pageDock).visibility)
                assertEquals(View.GONE, activity.findViewById<View>(R.id.btnClose).visibility)
                assertEquals(View.GONE, activity.findViewById<View>(R.id.pageIndicator).visibility)
                assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.btnCancelCrop).visibility)
                assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.btnApplyCrop).visibility)
            }
            scenario.onActivity { it.findViewById<View>(R.id.btnCancelCrop)!!.performClick() }
            scenario.onActivity { activity ->
                assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.pageDock).visibility)
                assertEquals(View.GONE, activity.findViewById<View>(R.id.cropOverlay).visibility)
            }
        }
    }

    @Test
    fun `picking a preset chip reshapes the shown frame and the row scrolls to the end`() {
        val id = DocFixtures.saved(repo, app, pages = 1)
        ActivityScenario.launch<PageViewerActivity>(PageViewerActivity.intent(app, id, 0)).use { scenario ->
            scenario.onActivity { it.findViewById<View>(R.id.btnCrop)!!.performClick() }
            var ready = false
            assertTrue("crop page decodes", pollUntil {
                scenario.onActivity {
                    val crop = it.findViewById<CropView>(R.id.cropView)
                    ready = crop.visibility == View.VISIBLE && crop.getCropRect().width() > 0f
                }
                ready
            })

            scenario.onActivity { activity ->
                activity.findViewById<View>(R.id.chipCropIdCard)!!.performClick()
                val crop = activity.findViewById<CropView>(R.id.cropView).getCropRect()
                assertEquals(85.6f / 54f, crop.width() / crop.height(), 0.02f)

                val presets = activity.findViewById<android.widget.HorizontalScrollView>(R.id.cropPresets)
                presets.measure(
                    View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.AT_MOST)
                )
                presets.layout(0, 0, 1080, presets.measuredHeight)
                assertTrue("end padding keeps the last chip clear", presets.paddingEnd > 0)
                assertFalse("end padding is drawn", presets.clipToPadding)
            }
        }
    }

    private fun pollUntil(timeoutMs: Long = 12_000, condition: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            shadowOf(android.os.Looper.getMainLooper()).idle()
            if (condition()) return true
            Thread.sleep(25)
        }
        shadowOf(android.os.Looper.getMainLooper()).idle()
        return condition()
    }
}
