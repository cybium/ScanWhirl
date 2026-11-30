package com.scanwhirl.app.ui.stamp

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.RectF
import android.view.MotionEvent
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.util.PageStamp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * E3 / E2 / E5 on the canvas: a rotated mark's selection chrome and touch targets follow the
 * mark, the X deletes on a completed tap only, and an unrotated mark keeps its old geometry.
 *
 * The marks are drawn by PageStamp with `Canvas.rotate(degrees, boxCentre)`, so the canvas has
 * to inverse-rotate every touch about that same pivot before comparing it with a handle.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class StampCanvasRotationTest {

    private lateinit var app: Application
    private var density = 1f

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        density = app.resources.displayMetrics.density
    }

    private fun dp(value: Float): Float = value * density

    private class Recorder : StampCanvasView.Listener {
        val deletes = mutableListOf<Int>()
        val selections = mutableListOf<Int?>()
        var moves = 0
        var resizes = 0
        var rotations = 0
        val boxes = mutableListOf<PageStamp.Box>()
        override fun onSelect(index: Int?) { selections += index }
        override fun onMove(index: Int, dx: Float, dy: Float) { moves++ }
        override fun onResize(index: Int, box: PageStamp.Box) { resizes++; boxes += box }
        override fun onRotate(index: Int, degrees: Float) { rotations++ }
        override fun onFreehand(strokes: List<PageStamp.Stroke>) {}
        override fun onBox(tool: StampCanvasView.Tool, box: PageStamp.Box) {}
        override fun onDelete(index: Int) { deletes += index }
    }

    private fun canvas(
        marks: List<PageStamp.Mark>,
        selected: Int? = 0
    ): Pair<StampCanvasView, Recorder> {
        val view = StampCanvasView(app)
        val recorder = Recorder()
        view.listener = recorder
        view.layout(0, 0, 600, 900)
        view.pageBitmap = Bitmap.createBitmap(200, 300, Bitmap.Config.ARGB_8888)
        view.marks = marks
        view.selectedIndex = selected
        view.tool = StampCanvasView.Tool.SELECT
        return view to recorder
    }

    private fun touch(view: StampCanvasView, action: Int, time: Long, x: Float, y: Float) {
        view.onTouchEvent(MotionEvent.obtain(0L, time, action, x, y, 0))
    }

    private fun drag(view: StampCanvasView, from: PointF, dx: Float, dy: Float) {
        touch(view, MotionEvent.ACTION_DOWN, 0L, from.x, from.y)
        touch(view, MotionEvent.ACTION_MOVE, 10L, from.x + dx, from.y + dy)
        touch(view, MotionEvent.ACTION_UP, 20L, from.x + dx, from.y + dy)
    }

    private fun rotated(view: StampCanvasView, rect: RectF, x: Float, y: Float, degrees: Float) =
        rotatePoint(x, y, rect.centerX(), rect.centerY(), degrees)

    private fun textBox() = PageStamp.Box(0.2f, 0.2f, 0.6f, 0.35f)

    @Test
    fun `a 90 degree corner is resized at its rotated position and not at the unrotated one`() {
        val box = textBox()
        val rotatedMark = PageStamp.Mark.Text("ROTATED", box, rotation = 90f)
        val (rotatedView, rotatedRecorder) = canvas(listOf(rotatedMark))
        val rotatedRect = rotatedView.selectionRectForTest(0)!!

        // The top-left handle now sits where the rotation put it.
        val corner = rotated(rotatedView, rotatedRect, rotatedRect.left, rotatedRect.top, 90f)
        // Pull it away from the centre: the box must grow along its own local axes.
        drag(rotatedView, corner, dp(40f), -dp(40f))

        assertTrue("the rotated corner must resize", rotatedRecorder.resizes > 0)
        assertEquals("a resize is not a move", 0, rotatedRecorder.moves)
        val grown = rotatedRecorder.boxes.last()
        assertTrue(
            "the box grows along its own x axis",
            grown.right - grown.left > box.right - box.left + 0.001f
        )
        assertTrue(
            "the box grows along its own y axis",
            grown.bottom - grown.top > box.bottom - box.top + 0.001f
        )
        // The opposite (bottom-right) corner stays put in the mark's local frame.
        assertEquals(box.right, grown.right, 0.001f)
        assertEquals(box.bottom, grown.bottom, 0.001f)

        // The same screen point that used to be the unrotated corner is outside the mark now.
        val (plainView, plainRecorder) = canvas(listOf(rotatedMark))
        val plainRect = plainView.selectionRectForTest(0)!!
        drag(plainView, PointF(plainRect.left, plainRect.top), dp(40f), dp(40f))
        assertEquals("the unrotated corner must not resize", 0, plainRecorder.resizes)
        assertEquals("and it must not move the rotated mark", 0, plainRecorder.moves)
    }

    @Test
    fun `a rotated mark is hit only where it is drawn`() {
        val box = textBox()
        val flat = PageStamp.Mark.Text("FLAT", box)
        val (flatView, flatRecorder) = canvas(listOf(flat))
        val flatRect = flatView.selectionRectForTest(0)!!
        touch(flatView, MotionEvent.ACTION_DOWN, 0L, flatRect.centerX(), flatRect.centerY())
        touch(flatView, MotionEvent.ACTION_UP, 10L, flatRect.centerX(), flatRect.centerY())
        assertEquals("an unrotated mark selects from its body", listOf<Int?>(0), flatRecorder.selections)

        val turned = PageStamp.Mark.Text("TURNED", box, rotation = 90f)
        val (turnedView, turnedRecorder) = canvas(listOf(turned))
        val turnedRect = turnedView.selectionRectForTest(0)!!
        // Inside the unrotated body, but outside the tall box the rotation produces.
        val stale = PointF(turnedRect.left + dp(10f), turnedRect.top + dp(10f))
        touch(turnedView, MotionEvent.ACTION_DOWN, 0L, stale.x, stale.y)
        touch(turnedView, MotionEvent.ACTION_UP, 10L, stale.x, stale.y)
        assertEquals(
            "the old axis-aligned body must not select the rotated mark",
            listOf<Int?>(null), turnedRecorder.selections
        )
    }

    @Test
    fun `a completed tap on the X deletes exactly once`() {
        val (view, recorder) = canvas(listOf(PageStamp.Mark.Text("DELETE ME", textBox())))
        val rect = view.selectionRectForTest(0)!!

        touch(view, MotionEvent.ACTION_DOWN, 0L, rect.right, rect.top)
        touch(view, MotionEvent.ACTION_UP, 10L, rect.right, rect.top)

        assertEquals("one tap, one delete", listOf(0), recorder.deletes)
        assertEquals("the X is not a resize", 0, recorder.resizes)
        assertEquals("pointer-down must not delete early", 1, recorder.deletes.size)
    }

    @Test
    fun `the X follows the rotation but the tap still deletes`() {
        val (view, recorder) = canvas(
            listOf(PageStamp.Mark.Text("ROTATED X", textBox(), rotation = 90f))
        )
        val rect = view.selectionRectForTest(0)!!
        val x = rotated(view, rect, rect.right, rect.top, 90f)

        touch(view, MotionEvent.ACTION_DOWN, 0L, x.x, x.y)
        touch(view, MotionEvent.ACTION_UP, 10L, x.x, x.y)
        assertEquals("the rotated X deletes", listOf(0), recorder.deletes)

        // The unrotated corner position is not the X any more.
        val (staleView, staleRecorder) = canvas(
            listOf(PageStamp.Mark.Text("ROTATED X", textBox(), rotation = 90f))
        )
        val staleRect = staleView.selectionRectForTest(0)!!
        touch(staleView, MotionEvent.ACTION_DOWN, 0L, staleRect.right, staleRect.top)
        touch(staleView, MotionEvent.ACTION_UP, 10L, staleRect.right, staleRect.top)
        assertTrue("the old corner must not delete", staleRecorder.deletes.isEmpty())
    }

    @Test
    fun `a drag that starts on the X never deletes or moves`() {
        val (view, recorder) = canvas(listOf(PageStamp.Mark.Text("HOLD", textBox())))
        val rect = view.selectionRectForTest(0)!!
        drag(view, PointF(rect.right, rect.top), -dp(30f), dp(30f))
        assertTrue("a drag is not a delete", recorder.deletes.isEmpty())
        assertEquals("and it must not move the mark", 0, recorder.moves)
        assertEquals("and it must not resize", 0, recorder.resizes)
    }

    @Test
    fun `a freehand mark shows the X and its tap deletes`() {
        val ink = PageStamp.Mark.Freehand(
            listOf(
                PageStamp.Stroke(
                    listOf(PageStamp.Point(0.3f, 0.3f), PageStamp.Point(0.7f, 0.6f))
                )
            )
        )
        val (view, recorder) = canvas(listOf(ink))
        val rect = view.selectionRectForTest(0)!!
        touch(view, MotionEvent.ACTION_DOWN, 0L, rect.right, rect.top)
        touch(view, MotionEvent.ACTION_UP, 10L, rect.right, rect.top)
        assertEquals("freehand is deletable from the X", listOf(0), recorder.deletes)
    }

    @Test
    fun `a selected footer number has a visible tap-to-delete X and no resize handles`() {
        val (view, recorder) = canvas(listOf(PageStamp.Mark.PageNumber()))
        val rect = view.selectionRectForTest(0)!!
        val image = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(image))
        assertEquals(0xFF0E1316.toInt(), image.getPixel(
            (rect.right + dp(5f)).toInt(), rect.top.toInt()
        ))
        touch(view, MotionEvent.ACTION_DOWN, 0L, rect.right, rect.top)
        assertTrue(recorder.deletes.isEmpty())
        touch(view, MotionEvent.ACTION_UP, 10L, rect.right, rect.top)
        assertEquals(listOf(0), recorder.deletes)
        drag(view, PointF(rect.left - dp(24f), rect.top), -dp(30f), -dp(30f))
        assertEquals(0, recorder.resizes)
        assertEquals(0, recorder.moves)
    }

    @Test @Config(qualifiers = "mdpi")
    fun `the outer trace lights up dark artwork and leaves white paper unchanged`() {
        val (view, _) = canvas(listOf(PageStamp.Mark.Text("note", textBox())))
        view.pageBitmap = Bitmap.createBitmap(200, 300, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.WHITE)
            Canvas(this).drawRect(80f, 0f, 200f, 300f, Paint().apply { color = 0xFF163B5E.toInt() })
        }
        view.tool = StampCanvasView.Tool.DRAW
        val rect = view.selectionRectForTest(0)!!
        val image = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(image))
        val y = rect.top.toInt() - 2
        val white = image.getPixel(160, y)
        val dark = image.getPixel(320, y)
        assertEquals(Color.WHITE, white)
        assertTrue("white trace increases luminance over the navy edge", Color.red(dark) > 0x16)
        assertEquals("no tint inside the guide", 0xFF163B5E.toInt(), image.getPixel(320, y + 8))
    }

    @Test @Config(qualifiers = "mdpi")
    fun `an edge-bound rotate knob stays whole and responds at its visible anchor`() {
        val mark = PageStamp.Mark.Text("top", PageStamp.Box(0.2f, 0f, 0.6f, 0.15f))
        val (view, recorder) = canvas(listOf(mark))
        val rect = view.selectionRectForTest(0)!!
        val image = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(image))
        val anchor = PointF(rect.centerX(), rect.bottom + dp(12f))
        assertEquals(0xFF006873.toInt(), image.getPixel(anchor.x.toInt(), anchor.y.toInt()))
        drag(view, anchor, dp(42f), 0f)
        assertTrue("the re-anchored knob rotates the mark", recorder.rotations > 0)
    }

    @Test
    fun `an unrotated mark keeps its axis-aligned handles`() {
        val (view, recorder) = canvas(listOf(PageStamp.Mark.Text("PLAIN", textBox())))
        val rect = view.selectionRectForTest(0)!!
        drag(view, PointF(rect.left + dp(15f), rect.top + dp(15f)), -dp(30f), -dp(30f))
        assertTrue("the top-left corner still resizes", recorder.resizes > 0)
        assertEquals(0, recorder.moves)

        // A touch outside the 48 dp region is not a handle: it grabs the mark's body instead.
        val (bodyView, bodyRecorder) = canvas(listOf(PageStamp.Mark.Text("PLAIN", textBox())))
        val bodyRect = bodyView.selectionRectForTest(0)!!
        drag(bodyView, PointF(bodyRect.left + dp(30f), bodyRect.top + dp(30f)), dp(20f), dp(20f))
        assertEquals("outside the handle region nothing resizes", 0, bodyRecorder.resizes)
        assertTrue("the body still moves", bodyRecorder.moves > 0)
    }

    @Test
    fun `the handle hit helper rotates with the mark`() {
        val rect = RectF(100f, 100f, 300f, 200f)
        val centreX = rect.centerX()
        val centreY = rect.centerY()

        fun hitAtScreen(x: Float, y: Float, degrees: Float): SelectionHandle {
            val local = rotatePoint(x, y, centreX, centreY, -degrees)
            return selectionHandleAt(
                rect, local.x, local.y, touchRadius = 24f, knobOffset = 12f,
                resizable = true, rotatable = true
            )
        }

        val rotatedCorner = rotatePoint(rect.left, rect.top, centreX, centreY, 90f)
        assertEquals(SelectionHandle.TOP_LEFT, hitAtScreen(rotatedCorner.x, rotatedCorner.y, 90f))
        assertEquals(
            "the unrotated corner is not a handle once the mark turns",
            SelectionHandle.NONE, hitAtScreen(rect.left, rect.top, 90f)
        )
        assertEquals(
            "without rotation the same corner is the handle",
            SelectionHandle.TOP_LEFT, hitAtScreen(rect.left, rect.top, 0f)
        )
        assertEquals(
            "the X wins at the local top-end corner",
            SelectionHandle.DELETE, hitAtScreen(rect.right, rect.top, 0f)
        )
    }

    @Test
    fun `rotatePoint uses the same pivot and sign as Canvas rotate`() {
        val p = rotatePoint(10f, 0f, 0f, 0f, 90f)
        assertEquals(0f, p.x, 0.001f)
        assertEquals(10f, p.y, 0.001f)
        val back = rotatePoint(p.x, p.y, 0f, 0f, -90f)
        assertEquals(10f, back.x, 0.001f)
        assertEquals(0f, back.y, 0.001f)
        val still = rotatePoint(3f, 7f, 100f, 100f, 0f)
        assertEquals(3f, still.x, 0.001f)
        assertEquals(7f, still.y, 0.001f)
    }
}
