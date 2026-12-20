package com.scanwhirl.app.submissionproof

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Looper
import android.system.Os
import java.io.ByteArrayOutputStream
import kotlin.math.abs

/**
 * Same-app instrumentation only. Fictional RGB/JPEG input never enters a camera or the Library.
 * Reads actual Android PdfRenderer pixels from the camera backend, not screenshots or UI labels.
 */
internal class VolatileFolioNativeProbe(private val context: Context) {
    data class Result(val realOutputPagesChecked: Int, val openAnonymousLinks: Long, val outputBytes: Long)
    var stage: String = "anonymous capability"
        private set

    fun run(): Result {
        check(Looper.myLooper() != Looper.getMainLooper())
        check(VolatileFolioPdf.available())
        val cacheBefore = packetEntries()
        val a = PacketFixture.APPLICATION
        val b = PacketFixture.DECLARATION
        val first = Pattern(Color.rgb(156, 31, 40), Color.rgb(253, 212, 64))
        val second = Pattern(Color.rgb(11, 94, 117), Color.rgb(253, 212, 64))
        val third = Pattern(Color.rgb(45, 67, 155), Color.rgb(253, 212, 64))
        val fourth = Pattern(Color.rgb(102, 46, 133), Color.rgb(253, 212, 64))
        val owner = PacketProofWorkspace(context, cameraTrial = true)
        val result = owner.use { workspace ->
            stage = "fictional source staging"
            val scanA = workspace.sealCameraGroup(a, listOf({ jpeg(first).inputStream() },
                { jpeg(second).inputStream() }))
            val scanB = workspace.sealCameraGroup(b, listOf({ jpeg(third).inputStream() },
                { jpeg(fourth).inputStream() }))
            check(scanA.size == 2 && scanB.size == 2)
            check(packetEntries() == cacheBefore)
            assertRaster(workspace.renderSource(scanA[1]), second)

            stage = "first actual output render and size"
            val original = workspace.build(listOf(scanA[1], scanB[0], scanA[0]), 2_000_000)
            check(original.fitsLimit && original.bytes > 1)
            assertRaster(workspace.render(original, 0), second)
            check(!PacketSizeRule.fits(original.bytes, original.bytes - 1))
            check(PacketSizeRule.fits(original.bytes, original.bytes))
            check(PacketSizeRule.fits(original.bytes, original.bytes + 1))

            stage = "repaired actual output render"
            val chosen = PacketProofWorkspace.replaceSlot(listOf(scanB[0], scanA[1], scanA[0]), 1, scanB[1])
            val repaired = workspace.build(chosen, 1)
            check(repaired.pages == listOf(scanB[0], scanB[1], scanA[0]) && !repaired.fitsLimit)
            refuseStale { workspace.render(original, 0) }
            listOf(third, fourth, first).forEachIndexed { i, expected ->
                assertRaster(workspace.render(repaired, i), expected)
            }

            stage = "reused native descriptor and close ownership"
            // This byte snapshot is copied only in this instrumentation, and is still fictional.
            val bytes = workspace.cameraOutputForTest(repaired)
            try {
                val fd = VolatileFolioPdf.open(bytes, {})
                val raw = fd.fileDescriptor
                val links: Long
                try {
                    val info = Os.fstat(raw)
                    links = info.st_nlink
                    check(links == 0L && info.st_size == repaired.bytes)
                    check(packetEntries() == cacheBefore)
                    assertRaster(renderFolioPdf(fd, 3, 1, checkRunning = {}), fourth)
                    check(!raw.valid())
                } finally {
                    // renderFolioPdf takes ownership; close here only if validation failed before handoff.
                    if (raw.valid()) fd.close()
                }
                Result(realOutputPagesChecked = 5, openAnonymousLinks = links, outputBytes = repaired.bytes)
            } finally { bytes.fill(0) }
        }
        stage = "memory workspace disposal"
        check(owner.isDisposed())
        check(packetEntries() == cacheBefore)
        return result
    }

    private fun refuseStale(render: () -> Bitmap) {
        try {
            render().recycle()
            error("Stale preview remained renderable")
        } catch (_: PacketProofWorkspace.StalePreview) {
            // The actual old object, not a made-up malformed token, was refused.
        }
    }

    private fun packetEntries(): Set<String> =
        requireNotNull(context.cacheDir.list()).filter { it.startsWith("packet-") }.toSet()

    private data class Pattern(val base: Int, val topLeft: Int)

    private fun jpeg(pattern: Pattern): ByteArray {
        val image = Bitmap.createBitmap(120, 160, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(image)
            canvas.drawColor(pattern.base)
            canvas.drawRect(9f, 14f, 41f, 45f, Paint().apply { color = pattern.topLeft })
            val buffer = ByteArrayOutputStream()
            check(image.compress(Bitmap.CompressFormat.JPEG, 95, buffer))
            return buffer.toByteArray()
        } finally { image.recycle() }
    }

    private fun assertRaster(image: Bitmap, expected: Pattern) {
        try {
            check(image.width in 90..680 && image.height in 120..920)
            check(closeColor(image.getPixel(image.width / 2, image.height / 2), expected.base))
            check(closeColor(image.getPixel(image.width / 5, image.height / 6), expected.topLeft))
        } finally { image.recycle() }
    }

    private fun closeColor(actual: Int, expected: Int): Boolean =
        listOf(0, 8, 16).all { shift ->
            abs((actual shr shift and 0xff) - (expected shr shift and 0xff)) <= 24
        }
}
