package com.scanwhirl.app.submissionproof

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import androidx.annotation.RequiresApi
import com.scanwhirl.app.util.ImageTools
import com.scanwhirl.app.util.Sha256
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import java.io.Closeable
import java.io.InputStream
import java.util.UUID
import kotlin.math.max
import kotlin.math.roundToInt

/** Worker-only lifetime. Committed camera groups and checked output never have a disk path. */
internal class PacketVolatileCamera(private val context: Context) : Closeable {
    private data class Checked(val token: PacketPreview, val bytes: ByteArray)
    private val sources = mutableMapOf<PacketFixture, List<ByteArray>>()
    private var checked: Checked? = null
    private var closed = false

    fun seal(source: PacketFixture, input: List<() -> InputStream>, running: () -> Unit): List<PacketPage> {
        check(!closed && source !in sources)
        require(input.size in 1..PacketCameraIntake.MAX_GROUP_PAGES)
        val staged = ArrayList<ByteArray>(input.size)
        try {
            for (open in input) {
                running()
                staged.add(open().use { PacketCameraIntake.uprightRaster(it, running) })
            }
            val pages = staged.indices.map { PacketPage(source, it) }
            running()
            sources[source] = staged
            return pages
        } catch (e: Throwable) {
            staged.forEach { it.fill(0) }
            throw e
        }
    }

    /** Only rollback of a newly committed, not-yet-published input. */
    fun discard(source: PacketFixture) {
        check(!closed && checked == null)
        sources.remove(source)?.forEach { it.fill(0) }
    }

    fun build(selection: List<PacketPage>, limit: Long, running: () -> Unit): PacketPreview {
        check(!closed)
        dropPreview()
        val order = selection.toList()
        if (order.size !in 2..4 || order.distinct().size != order.size ||
            order.map { it.fixture }.toSet().size != 2 ||
            order.any { sources[it.fixture]?.getOrNull(it.index) == null }) {
            throw PacketProofWorkspace.BadSelection()
        }
        require(limit in 1..PacketSizeRule.MAXIMUM_BYTES)
        running()
        PDFBoxResourceLoader.init(context.applicationContext)
        val pdf = BoundedFolioBytes(MAX_PACKET_BYTES, running).use { output ->
            PDDocument(MemoryUsageSetting.setupMainMemoryOnly(MAX_PDF_SCRATCH_BYTES)).use { document ->
                for (slot in order) {
                    running()
                    val image = JPEGFactory.createFromByteArray(document, raster(slot))
                    // Preserve aspect ratio; this camera path makes no physical DPI claim.
                    val scale = 612f / max(image.width, image.height)
                    val area = PDRectangle(image.width * scale, image.height * scale)
                    val page = PDPage(area)
                    document.addPage(page)
                    PDPageContentStream(document, page).use { painter ->
                        painter.drawImage(image, 0f, 0f, area.width, area.height)
                    }
                }
                running()
                document.save(output.sink)
            }
            output.copy()
        }
        try {
            running()
            check(pdf.isNotEmpty())
            val token = PacketPreview(UUID.randomUUID().toString(), order, pdf.size.toLong(), limit, Sha256.of(pdf))
            running()
            checked = Checked(token, pdf)
            return token
        } catch (e: Throwable) {
            pdf.fill(0)
            throw e
        }
    }

    fun renderSource(page: PacketPage, width: Float, height: Float, running: () -> Unit): Bitmap {
        running()
        val bitmap = ImageTools.decodeSampled(raster(page), max(width, height).toInt())
        try {
            running()
            val scale = minOf(1f, width / bitmap.width, height / bitmap.height)
            if (scale == 1f) return bitmap
            val scaled = Bitmap.createScaledBitmap(bitmap, (bitmap.width * scale).roundToInt().coerceAtLeast(1),
                (bitmap.height * scale).roundToInt().coerceAtLeast(1), true)
            if (scaled !== bitmap) bitmap.recycle()
            return scaled
        } catch (e: Throwable) {
            bitmap.recycle()
            throw e
        }
    }

    fun render(proof: PacketPreview, index: Int, running: () -> Unit): Bitmap {
        val bytes = checkedBytes(proof, index)
        val fd = VolatileFolioPdf.open(bytes, running)
        return renderFolioPdf(fd, proof.pages.size, index, checkRunning = running)
    }

    private fun checkedBytes(proof: PacketPreview, index: Int): ByteArray {
        val current = checked ?: throw PacketProofWorkspace.StalePreview()
        if (current.token !== proof || index !in proof.pages.indices) throw PacketProofWorkspace.StalePreview()
        check(current.bytes.size.toLong() == proof.bytes && Sha256.of(current.bytes) == proof.sha256)
        return current.bytes
    }

    private fun raster(page: PacketPage): ByteArray =
        sources[page.fixture]?.getOrNull(page.index) ?: throw PacketProofWorkspace.BadSelection()

    internal fun outputForTest(proof: PacketPreview): ByteArray = checkedBytes(proof, 0).copyOf()
    internal fun containsForTest(source: PacketFixture): Boolean = source in sources

    fun dropPreview() {
        checked?.bytes?.fill(0)
        checked = null
    }

    fun disposed(): Boolean = closed && sources.isEmpty() && checked == null

    override fun close() {
        dropPreview()
        sources.values.forEach { pages -> pages.forEach { it.fill(0) } }
        sources.clear()
        closed = true
    }

    private companion object {
        const val MAX_PACKET_BYTES = 8_000_000
        const val MAX_PDF_SCRATCH_BYTES = 16_000_000L
    }
}

/** PdfRenderer needs seeking. There is deliberately no named-file fallback. */
internal object VolatileFolioPdf {
    fun available(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        return try {
            openAnonymous(byteArrayOf(1), {}).use { it.statSize == 1L }
        } catch (_: Exception) { false }
    }

    fun open(bytes: ByteArray, running: () -> Unit): ParcelFileDescriptor {
        check(Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
        return openAnonymous(bytes, running)
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun openAnonymous(bytes: ByteArray, running: () -> Unit): ParcelFileDescriptor {
        val raw = Os.memfd_create("folio-preview", OsConstants.MFD_CLOEXEC)
        var duplicate: ParcelFileDescriptor? = null
        try {
            var offset = 0
            while (offset < bytes.size) {
                running()
                val written = Os.write(raw, bytes, offset, minOf(128 * 1024, bytes.size - offset))
                check(written > 0)
                offset += written
            }
            val info = Os.fstat(raw)
            check(info.st_nlink == 0L && info.st_size == bytes.size.toLong())
            check(Os.lseek(raw, 0L, OsConstants.SEEK_SET) == 0L)
            running()
            return ParcelFileDescriptor.dup(raw).also { duplicate = it }
        } finally {
            try {
                Os.close(raw)
            } catch (e: Exception) {
                // Do not retry a Unix close on a descriptor number that may have been released.
                runCatching { duplicate?.close() }
                throw e
            }
        }
    }
}
