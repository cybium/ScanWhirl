package com.scanwhirl.app.form1

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.view.View
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.ui.tools.form.FormReadyActivity
import com.scanwhirl.app.util.Durable
import com.scanwhirl.app.util.ExactKbEncoder
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * J1 S: a JPEG is published only when the whole file is on storage. Back during encode must not
 * recreate form1_out after onDestroy swept it, and a cancelled publish leaves no final file.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "en-w360dp-h800dp-xhdpi")
class J1AtomicPublishTest {

    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private val async = FormAsyncIdle()
    private val controllers = mutableListOf<ActivityController<FormReadyActivity>>()
    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    @Before
    fun setUp() {
        async.install()
        ExactKbEncoder.beforeEncode = null
    }

    @After
    fun tearDown() {
        controllers.forEach { it.pause().stop().destroy() }
        controllers.clear()
        ExactKbEncoder.beforeEncode = null
        async.reset()
    }

    private fun photo(): ByteArray {
        val bmp = Bitmap.createBitmap(600, 500, Bitmap.Config.ARGB_8888)
        try {
            Canvas(bmp).drawColor(Color.WHITE)
            return ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }.toByteArray()
        } finally {
            bmp.recycle()
        }
    }

    @Test(timeout = 30_000)
    fun `a cancelled atomic write publishes nothing and leaves no temp file`() {
        val target = File(app.cacheDir, "j1_atomic_cancel.jpg")
        target.delete()
        val tmp = File(target.parentFile, target.name + ".tmp")
        tmp.delete()
        assertThrows(CancellationException::class.java) {
            Durable.atomicWrite(target, byteArrayOf(1, 2, 3, 4)) { true }
        }
        assertFalse("cancelled publish must not leave the final name", target.exists())
        assertFalse("cancelled publish must not leave a temp file", tmp.exists())
    }

    @Test(timeout = 30_000)
    fun `an uncancelled atomic write publishes the exact bytes`() {
        val target = File(app.cacheDir, "j1_atomic_ok.jpg")
        target.delete()
        val bytes = byteArrayOf(9, 8, 7, 6, 5)
        Durable.atomicWrite(target, bytes) { false }
        assertTrue(target.isFile)
        assertTrue(target.readBytes().contentEquals(bytes))
        target.delete()
    }

    @Test(timeout = 30_000)
    fun `Back during encode never recreates form1_out after the sweep`() {
        val controller = Robolectric.buildActivity(FormReadyActivity::class.java).setup()
        controllers += controller
        val a = controller.get()
        idle()
        a.acceptPickedBytes(photo())
        assertTrue("photo never loaded",
            async.waitUntil(10_000) { a.hasImageForTest() && a.cropReadyForTest() })
        // The screen must be laid out for the crop frame (Apply refuses a zero rect).
        val root = a.findViewById<android.view.ViewGroup>(android.R.id.content)
            .getChildAt(0) as android.view.ViewGroup
        val dm = a.resources.displayMetrics
        root.measure(
            View.MeasureSpec.makeMeasureSpec(dm.widthPixels, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(dm.heightPixels, View.MeasureSpec.EXACTLY)
        )
        root.layout(0, 0, dm.widthPixels, dm.heightPixels)
        idle()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        ExactKbEncoder.beforeEncode = {
            entered.countDown()
            release.await(5, TimeUnit.SECONDS)
        }
        try {
            a.findViewById<View>(R.id.formReadyApply).performClick()
            async.idle() // Main is the injected test dispatcher; let the launch reach the encoder.
            assertTrue("the encoder never started", entered.await(5, TimeUnit.SECONDS))
            // onDestroy deletes form1_out while the worker is still in the encoder.
            controller.pause().stop().destroy()
            release.countDown()
            // After destroy the lifecycle must not be pumped again: the cancel continuation would
            // try to move a DESTROYED registry to STARTED. Wait on the worker's own volatile flag.
            val deadline = System.nanoTime() + 10_000_000_000L
            while (a.deferredBitmapRecyclesForTest != 1 && System.nanoTime() < deadline) {
                Thread.onSpinWait()
            }
            assertTrue("worker never finished", a.deferredBitmapRecyclesForTest == 1)
            val out = File(app.cacheDir, "form1_out")
            assertFalse("a destroyed screen must not recreate its output directory", out.exists())
        } finally {
            release.countDown()
            ExactKbEncoder.beforeEncode = null
        }
    }
}
