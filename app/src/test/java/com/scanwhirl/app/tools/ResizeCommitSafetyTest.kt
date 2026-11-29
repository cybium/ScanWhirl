package com.scanwhirl.app.tools

import android.app.Application
import android.os.Looper
import androidx.appcompat.app.AppCompatActivity
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.store.SafePublish
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.ui.kit.SwProgress
import com.scanwhirl.app.util.ImportFixtures
import kotlinx.coroutines.CancellationException
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Release audit #12: Resize used to write the human-named JPEG directly, then read it back to
 * report dimensions. A cancel at the commit could leave a half-written final image. The output is
 * now staged, decoded and size-checked, fsynced and only then renamed.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class ResizeCommitSafetyTest {

    private val app = ApplicationProvider.getApplicationContext<Application>()

    @Before
    fun setUp() {
        File(app.cacheDir, "documents").deleteRecursively()
        SafePublish.resetForTests()
    }

    @After
    fun tearDown() {
        SafePublish.resetForTests()
        File(app.cacheDir, "documents").deleteRecursively()
    }

    private fun host(activity: AppCompatActivity) = object : HomeHost {
        override fun refreshList() = Unit
        override fun showProgress(titleRes: Int) = SwProgress.show(activity, "test")
        override fun toast(res: Int, duration: Int) = Unit
        override fun toast(message: CharSequence, duration: Int) = Unit
    }

    @Test
    fun `a cancel immediately before the resize rename publishes nothing`() {
        val controller = Robolectric.buildActivity(AppCompatActivity::class.java)
        try {
            val activity = controller.setup().get()
            val flow = ResizeFlow(activity, ScanRepository(app), host(activity))
            val committed = java.util.concurrent.CountDownLatch(1)
            flow.afterPublishForTest = { committed.countDown() }
            SafePublish.probe = { phase, _ ->
                if (phase == SafePublish.Phase.BEFORE_RENAME) {
                    throw CancellationException("cancelled at the resize commit")
                }
            }

            val job = flow.doResize(
                ImportFixtures.image(width = 60, height = 40),
                "exam.jpg",
                ExactResize.Options(120, 80, ExactResize.Mode.CROP)
            )
            // Robolectric's main looper is paused: start the coroutine to its IO suspension.
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(
                "the resize worker reached its commit boundary",
                committed.await(10, java.util.concurrent.TimeUnit.SECONDS)
            )
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue("the worker was cancelled", job.isCancelled)
            val root = File(app.cacheDir, "documents/resize")
            val residue = root.walkTopDown().filter { it.isFile }.toList()
            assertTrue("no resized image may be published: $residue", residue.isEmpty())
            assertTrue(
                "no private temp may survive",
                residue.none { it.name.startsWith(SafePublish.TEMP_PREFIX) }
            )
            assertFalse(
                "a cancelled resize must not open a result",
                shadowOf(activity).peekNextStartedActivity() != null
            )
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
