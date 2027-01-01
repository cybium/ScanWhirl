package com.scanwhirl.app.ui

import android.content.Context
import android.os.Parcel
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

    @Test fun smallChangeDoesNotRequireDiskAndLargeChangeSignalsWriteFailure() {
        val dir = root
        dir.writeText("Occupied synthetic path")
        try {
            val token = OcrEditCheckpoint.save(dir, "doc", mapOf("p" to "before"), mapOf("p" to "after"))!!
            assertEquals("before" to "after", OcrEditCheckpoint.restore(dir, "doc", token)["p"])
            assertTrue(runCatching { OcrEditCheckpoint.save(dir, "doc", emptyMap(), mapOf("p" to "x".repeat(64000))) }.isFailure)
        } finally { dir.delete() }
    }
}
