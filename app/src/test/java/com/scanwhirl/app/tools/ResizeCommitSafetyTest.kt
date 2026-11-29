package com.scanwhirl.app.tools

import android.app.Application
import androidx.appcompat.app.AppCompatActivity
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.store.SafePublish
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.ui.kit.SwProgress
import com.scanwhirl.app.util.ImportFixtures
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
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

    private class SimulatedProcessDeath : Error("simulated process death")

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

    private fun assertNoOutput(dir: File) {
        val residue = dir.listFiles().orEmpty().filter {
            it.isFile || it.name.startsWith(SafePublish.TEMP_PREFIX)
        }
        assertTrue("nothing may be published or staged: $residue", residue.isEmpty())
    }

    @Test
    fun `a cancel immediately before the resize rename publishes nothing`() {
        val controller = Robolectric.buildActivity(AppCompatActivity::class.java)
        try {
            val activity = controller.setup().get()
            val flow = ResizeFlow(activity, ScanRepository(app), host(activity))
            val result = ExactResize.process(
                ImportFixtures.image(width = 60, height = 40),
                ExactResize.Options(120, 80, ExactResize.Mode.CROP)
            )
            val dir = File(app.cacheDir, "documents/resize/run-${System.nanoTime()}").apply { mkdirs() }
            val out = File(dir, "exam_120x80.jpg")
            SafePublish.probe = { phase, _ ->
                if (phase == SafePublish.Phase.BEFORE_RENAME) {
                    throw CancellationException("cancelled at the resize commit")
                }
            }

            val failure = runBlocking { runCatching { flow.publishResized(out, result) } }

            assertTrue(failure.exceptionOrNull() is CancellationException)
            assertFalse("a cancelled resize must not be visible", out.exists())
            assertNoOutput(dir)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun `a kill at the resize rename publishes nothing and leaves no temp`() {
        val controller = Robolectric.buildActivity(AppCompatActivity::class.java)
        try {
            val activity = controller.setup().get()
            val flow = ResizeFlow(activity, ScanRepository(app), host(activity))
            val result = ExactResize.process(
                ImportFixtures.image(width = 60, height = 40),
                ExactResize.Options(120, 80, ExactResize.Mode.CROP)
            )
            val dir = File(app.cacheDir, "documents/resize/run-${System.nanoTime()}").apply { mkdirs() }
            val out = File(dir, "exam_120x80.jpg")
            SafePublish.probe = { phase, _ ->
                if (phase == SafePublish.Phase.BEFORE_RENAME) throw SimulatedProcessDeath()
            }

            val failure = runBlocking { runCatching { flow.publishResized(out, result) } }

            assertTrue(failure.exceptionOrNull() is SimulatedProcessDeath)
            assertFalse(out.exists())
            assertNoOutput(dir)
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
