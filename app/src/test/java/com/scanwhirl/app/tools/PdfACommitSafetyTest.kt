package com.scanwhirl.app.tools

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.store.DocFixtures
import com.scanwhirl.app.store.SafePublish
import com.scanwhirl.app.store.ScanRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Release audit #12: the PDF/A producer must stage, verify, sync and only then rename. A cancel
 * at the commit leaves neither a PDF/A-looking file nor a private temp.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class PdfACommitSafetyTest {

    private lateinit var app: Application
    private lateinit var repo: ScanRepository

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        repo = ScanRepository(app)
        File(app.cacheDir, "pdfa").deleteRecursively()
        SafePublish.resetForTests()
    }

    @After
    fun tearDown() {
        SafePublish.resetForTests()
        File(app.cacheDir, "pdfa").deleteRecursively()
    }

    @Test
    fun `a cancel immediately before the PDF-A rename publishes nothing`() = runBlocking {
        val id = DocFixtures.saved(repo, app, pages = 1, name = "Fictional Archive")
        SafePublish.probe = { phase, _ ->
            if (phase == SafePublish.Phase.BEFORE_RENAME) {
                throw CancellationException("cancelled at the PDF/A commit")
            }
        }

        val failure = runCatching { PdfAExport(app, repo).export(id) }.exceptionOrNull()

        assertTrue(failure is CancellationException)
        val pdfa = File(app.cacheDir, "pdfa")
        val published = pdfa.listFiles().orEmpty()
        assertTrue("no PDF/A file may be published: $published", published.none { it.isFile })
        assertTrue("no temp may survive: $published", published.none {
            it.name.startsWith(SafePublish.TEMP_PREFIX)
        })
        assertTrue("the source document is untouched", repo.getDocument(id) != null)
    }

    @Test
    fun `a cancel at the PDF-A share copy commit publishes no share file`() = runBlocking {
        val id = DocFixtures.saved(repo, app, pages = 1, name = "Fictional Share Copy")
        var commits = 0
        SafePublish.probe = { phase, _ ->
            if (phase == SafePublish.Phase.BEFORE_RENAME && ++commits == 2) {
                throw CancellationException("cancelled at the share-copy commit")
            }
        }

        val failure = runCatching { PdfAFlow.exportForResult(app, repo, id) }.exceptionOrNull()

        assertTrue(failure is CancellationException)
        val shareFiles = File(app.cacheDir, "documents/share")
            .walkTopDown().filter { it.isFile }.toList()
        assertTrue("no share copy may be published: $shareFiles", shareFiles.isEmpty())
        assertTrue("the source document is untouched", repo.getDocument(id) != null)
    }
}
