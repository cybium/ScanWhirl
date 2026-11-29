package com.scanwhirl.app.hardening1

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.os.Looper
import android.view.View
import android.widget.EditText
import android.widget.ImageView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.ui.tools.BusinessCardActivity
import com.scanwhirl.app.ui.tools.IdCardActivity
import com.scanwhirl.app.util.BoundedReads
import com.scanwhirl.app.util.ImageTools
import com.scanwhirl.app.util.ResetDialogShadowsRule
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream

/**
 * Audit item 14 / BUILD item 1: the blocking part of a screen's user-content work is off the main
 * thread. This is a StrictMode-style check with real probes: [BoundedReads.probe] fires inside
 * every capped file read and [ImageTools.thumbProbe] inside every sampled decode, so the test can
 * name the thread that actually did the work instead of trusting a dispatcher call by inspection.
 *
 * The harm: a restored multi-megabyte ID-card or business-card photo used to be read and decoded
 * on the UI thread during onCreate, so a rotation could stall the frame and a large file could ANR.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class UserContentOffMainTest {

    @get:Rule
    val resetDialogShadows = ResetDialogShadowsRule()

    private val app get() = ApplicationProvider.getApplicationContext<Application>()

    private val reads = java.util.Collections.synchronizedList(mutableListOf<String>())
    private val decodes = java.util.Collections.synchronizedList(mutableListOf<String>())
    private lateinit var mainName: String
    private var previousThumbProbe: ((Int, Int, Int, Int) -> Unit)? = null
    private var previousRecognizer: ((ByteArray) -> String)? = null

    @Before
    fun setUp() {
        mainName = Thread.currentThread().name
        BoundedReads.probe = { label, _ -> reads += "$label on ${Thread.currentThread().name}" }
        previousThumbProbe = ImageTools.thumbProbe
        previousRecognizer = BusinessCardActivity.recognizeForTest
        ImageTools.thumbProbe = { maxDim, _, _, _ ->
            decodes += "decode($maxDim) on ${Thread.currentThread().name}"
        }
    }

    @After
    fun tearDown() {
        BoundedReads.probe = null
        ImageTools.thumbProbe = previousThumbProbe
        BusinessCardActivity.recognizeForTest = previousRecognizer
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun waitUntil(timeoutMs: Long = 10_000, condition: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            idle()
            if (condition()) return true
            Thread.sleep(25)
        }
        idle()
        return condition()
    }

    private fun jpeg(): ByteArray {
        val bitmap = Bitmap.createBitmap(900, 560, Bitmap.Config.ARGB_8888)
        try {
            Canvas(bitmap).drawColor(Color.RED)
            return ByteArrayOutputStream().also {
                bitmap.compress(Bitmap.CompressFormat.JPEG, 92, it)
            }.toByteArray()
        } finally {
            bitmap.recycle()
        }
    }

    @Test
    fun `restoring the ID card photo reads and decodes off the main thread`() {
        ActivityScenario.launch(IdCardActivity::class.java).use { scenario ->
            scenario.onActivity { it.acceptCapture(IdCardActivity.Side.FRONT, jpeg()) }
            assertTrue("the capture wrote its cache copy", waitUntil {
                java.io.File(app.cacheDir, "id_card_state/front.jpg").let { it.isFile && it.length() > 0 }
            })
            // Measure only the restore path, not the capture-time write.
            reads.clear()
            decodes.clear()

            scenario.recreate()
            val preview = { activity: IdCardActivity ->
                activity.findViewById<ImageView>(R.id.toolIdCardFront)
            }
            assertTrue("the restored preview comes back", waitUntil {
                var shown = false
                scenario.onActivity { shown = preview(it)?.drawable is BitmapDrawable }
                shown
            })

            assertTrue("the restore really read the cached photo: $reads", reads.isNotEmpty())
            assertFalse("a user photo was read on the main thread: $reads", reads.any { it.endsWith(mainName) })
            assertTrue("the restore really decoded a preview: $decodes", decodes.isNotEmpty())
            assertFalse("a preview decoded on the main thread: $decodes", decodes.any { it.endsWith(mainName) })
        }
    }

    @Test
    fun `restoring the business card photo reads and decodes off the main thread`() {
        BusinessCardActivity.recognizeForTest = { "Rahul Sharma\nAcme" }
        ActivityScenario.launch(BusinessCardActivity::class.java).use { scenario ->
            scenario.onActivity { it.acceptCapture(jpeg()) }
            assertTrue("the form appears", waitUntil {
                var ready = false
                scenario.onActivity { ready = it.findViewById<EditText>(R.id.bcName) != null }
                ready
            })
            reads.clear()
            decodes.clear()

            scenario.recreate()
            val name = { activity: BusinessCardActivity ->
                activity.findViewById<EditText>(R.id.bcName)
            }
            assertTrue("the restored form comes back", waitUntil {
                var ready = false
                scenario.onActivity { ready = name(it) != null }
                ready
            })
            assertTrue("the restored card image is shown", waitUntil {
                var shown = false
                scenario.onActivity {
                    shown = it.findViewById<View>(R.id.bcPreview)?.visibility == View.VISIBLE &&
                        (it.findViewById<ImageView>(R.id.bcPreview)).drawable is BitmapDrawable
                }
                shown
            })

            assertTrue("the restore really read the cached card: $reads", reads.isNotEmpty())
            assertFalse("a user photo was read on the main thread: $reads", reads.any { it.endsWith(mainName) })
            assertTrue("the restore really decoded the card: $decodes", decodes.isNotEmpty())
            assertFalse("a card decoded on the main thread: $decodes", decodes.any { it.endsWith(mainName) })
        }
    }
}
