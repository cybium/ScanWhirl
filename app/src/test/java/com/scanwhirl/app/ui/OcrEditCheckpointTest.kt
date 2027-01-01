package com.scanwhirl.app.ui

import android.content.Context
import android.os.Parcel
import android.os.Bundle
import android.os.Looper
import android.widget.EditText
import com.scanwhirl.app.R
import com.scanwhirl.app.util.Durable
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class OcrEditCheckpointTest {
    private val root get() = File(ApplicationProvider.getApplicationContext<Context>().noBackupFilesDir, UUID.randomUUID().toString())

    @Test fun largeCorrectionReturnsBoundedStateAndRestoresOnlyTouchedPage() {
        val dir = root
        val saved = "पन्ना note ".repeat(60000)
        val changed = saved + "corrected"
        val old = mapOf("p0" to saved, "p1" to saved)
        try {
            assertNull(OcrEditCheckpoint.save(dir, "synthetic", old, old))
            val token = OcrEditCheckpoint.save(dir, "synthetic", old, old + ("p1" to changed))!!
            val parcel = Parcel.obtain()
            val restored = try {
                parcel.writeBundle(token)
                assertTrue("bounded Activity state", parcel.dataSize() < 4096)
                parcel.setDataPosition(0)
                parcel.readBundle(javaClass.classLoader)!!
            } finally { parcel.recycle() }
            assertEquals(mapOf("p1" to (saved to changed)), OcrEditCheckpoint.restore(dir, "synthetic", restored))
            assertTrue(runCatching { OcrEditCheckpoint.restore(dir, "other", restored) }.isFailure)
            OcrEditCheckpoint.discard(dir, restored)
            assertTrue(runCatching { OcrEditCheckpoint.restore(dir, "synthetic", restored) }.isFailure)
        } finally { dir.deleteRecursively() }
    }

    @Test fun activityRecreationRetainsLargeLastMomentEditAndKeepsTempSourceUntouched() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val src = File.createTempFile("ocr-recreate-", ".txt", ctx.cacheDir)
        src.writeText("saved source")
        val intent = android.content.Intent(ctx, OcrEditorActivity::class.java)
            .putExtra(OcrEditorActivity.EXTRA_TEXT_PATH, src.path)
        val userText = "note पाठ ".repeat(7000)
        try {
            androidx.test.core.app.ActivityScenario.launch<OcrEditorActivity>(intent).use { scene ->
                scene.onActivity { a ->
                    val entry = a.findViewById<android.widget.EditText>(com.scanwhirl.app.R.id.editText)
                    assertFalse("no second automatic text parcel", entry.isSaveEnabled)
                    entry.setText(userText)
                }
                scene.recreate()
                scene.onActivity { a ->
                    assertEquals(userText, a.findViewById<android.widget.EditText>(com.scanwhirl.app.R.id.editText).text.toString())
                    assertEquals("saved source", src.readText())
                }
            }
        } finally { src.delete() }
    }

    @Test fun smallChangeDoesNotRequireDiskAndLargeChangeSignalsWriteFailure() {
        val dir = root
        dir.writeText("Occupied synthetic path")
        try {
            val token = OcrEditCheckpoint.save(dir, "doc", mapOf("p" to "before"), mapOf("p" to "after"))!!
            assertEquals("before" to "after", OcrEditCheckpoint.restore(dir, "doc", token)["p"])
            assertTrue(runCatching { OcrEditCheckpoint.save(dir, "doc", emptyMap(), mapOf("p" to "x".repeat(64000))) }.isFailure)
        } finally { dir.delete() }
    }

    @Test fun immediateSaveAndColdRestoreReturnWhileDraftSyncIsBlocked() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val src = File.createTempFile("draft-cold-", ".txt", ctx.cacheDir).apply { writeText("original") }
        val intent = android.content.Intent(ctx, OcrEditorActivity::class.java)
            .putExtra(OcrEditorActivity.EXTRA_TEXT_PATH, src.path)
        val changed = "corrected पाठ ".repeat(5000)
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val state = Bundle()
        val originalSync = Durable.beforeFileSync
        try {
            Durable.beforeFileSync = { file ->
                if (file.parentFile?.name == "ocr-editor-drafts") {
                    check(Thread.currentThread() !== Looper.getMainLooper().thread)
                    started.countDown()
                    check(release.await(15, TimeUnit.SECONDS))
                }
            }
            val old = Robolectric.buildActivity(OcrEditorActivity::class.java, intent).setup()
            old.get().findViewById<EditText>(R.id.editText).setText(changed)
            old.saveInstanceState(state).pause().stop().destroy()
            assertTrue(started.await(5, TimeUnit.SECONDS))
            val id = requireNotNull(state.getBundle(OcrEditCheckpoint.STATE)?.getString("id"))
            val file = File(ctx.noBackupFilesDir, "ocr-editor-drafts/$id")
            assertFalse(file.exists())
            Robolectric.buildActivity(OcrEditorActivity::class.java, intent).setup(state).use { next ->
                val entry = next.get().findViewById<EditText>(R.id.editText)
                assertFalse("edits unavailable until authenticated", entry.isShown)
                val again = Bundle()
                next.saveInstanceState(again)
                assertEquals(id, again.getBundle(OcrEditCheckpoint.STATE)?.getString("id"))
                release.countDown()
                val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(8)
                while (!entry.isShown && System.nanoTime() < end) {
                    shadowOf(Looper.getMainLooper()).idle()
                    Thread.sleep(10)
                }
                assertTrue(file.isFile)
                assertTrue(entry.isShown)
                assertEquals(changed, entry.text.toString())
                assertEquals("original", src.readText())
            }
        } finally {
            release.countDown()
            Durable.beforeFileSync = originalSync
            src.delete()
        }
    }
}
