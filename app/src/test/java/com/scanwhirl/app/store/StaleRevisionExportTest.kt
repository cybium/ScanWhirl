package com.scanwhirl.app.store

import android.app.Activity
import android.app.Application
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.model.ScanDocument
import com.scanwhirl.app.util.ShareUtils
import com.scanwhirl.app.util.WorkIdle
import com.scanwhirl.app.util.awaitShareChooser
import org.junit.After
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
 * A document snapshot is a promise about the bytes the person saw. Once the
 * revision changed, that snapshot may not be shared, zipped or saved.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class StaleRevisionExportTest {

    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private val repo get() = ScanRepository(app)

    @Before fun resetProvider() {
        WorkIdle.install()
        val cache = androidx.core.content.FileProvider::class.java.getDeclaredField("sCache")
        cache.isAccessible = true
        (cache.get(null) as MutableMap<*, *>).clear()
    }

    @After fun resetSeams() = WorkIdle.reset()

    private fun staleSnapshot(): Pair<ScanDocument, ScanDocument> {
        val id = DocFixtures.saved(repo, app, pages = 2, name = "Stale export")
        val old = requireNotNull(repo.getDocument(id))
        val meta = File(old.pdfFile.parentFile, "meta.txt")
        meta.appendText("\n")
        meta.setLastModified(old.revision + 10_000L)
        return old to requireNotNull(repo.getDocument(id))
    }

    private fun startShare(doc: ScanDocument): Intent? {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        return try {
            ShareUtils.share(controller.get(), doc)
            WorkIdle.drain()
            shadowOf(controller.get()).nextStartedActivity
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun `a stale snapshot never starts a share`() {
        val (old, fresh) = staleSnapshot()
        assertTrue(fresh.revision > old.revision)
        assertNull("a stale snapshot must not start a chooser", startShare(old))

        val decision = ExportAuthorization.authorize(
            old, old.revision, ExportAuthorization.Route.SHARE
        )
        assertTrue(decision is ExportAuthorization.Decision.Refused)
        assertTrue(
            (decision as ExportAuthorization.Decision.Refused).reason ==
                ExportAuthorization.Refusal.STALE_REVISION
        )
    }

    @Test
    fun `a fresh snapshot after the change still shares`() {
        val (_, fresh) = staleSnapshot()
        assertNotNull("the success control must still start a chooser", startShare(fresh))
    }

    @Test
    fun `stale selected pages never leave`() {
        val (old, _) = staleSnapshot()
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            ShareUtils.shareImages(
                controller.get(), old.pageFiles, old.name, old, old.revision
            )
            WorkIdle.drain()
            assertNull(shadowOf(controller.get()).nextStartedActivity)
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
