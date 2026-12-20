package com.scanwhirl.app.submissionproof

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import com.scanwhirl.app.pdf.engine.PdfBoxEngine
import com.scanwhirl.app.pdf.engine.PdfEngine
import com.scanwhirl.app.pdf.engine.PdfEngineBudgets
import com.scanwhirl.app.util.PdfGenerator
import com.scanwhirl.app.util.Sha256
import java.io.Closeable
import java.io.File
import java.math.BigDecimal
import java.util.UUID
import java.util.concurrent.CancellationException
import kotlin.math.min
import kotlin.math.roundToInt

internal enum class PacketFixture(val marker: String) { APPLICATION("A"), DECLARATION("B") }

internal data class PacketPage(val fixture: PacketFixture, val index: Int) {
    val marker get() = "${fixture.marker}${index + 1}"
}

internal class PacketPreview internal constructor(
    internal val generation: String,
    val pages: List<PacketPage>,
    val bytes: Long,
    val limit: Long,
    internal val sha256: String
) {
    val fitsLimit get() = PacketSizeRule.fits(bytes, limit)
}

internal enum class PacketLimitUnit(val factor: Long) {
    BYTES(1), KILOBYTES(1_000), MEGABYTES(1_000_000)
}

internal object PacketSizeRule {
    const val MAXIMUM_BYTES = 20_000_000L

    fun fits(actual: Long, limit: Long): Boolean =
        actual > 0 && limit in 1..MAXIMUM_BYTES && actual <= limit

    fun parse(raw: String, unit: PacketLimitUnit = PacketLimitUnit.BYTES): Long? {
        val trimmed = raw.trim()
        if (trimmed.length !in 1..14) return null
        val ascii = StringBuilder(trimmed.length)
        for (c in trimmed) {
            if (c == '.' && unit != PacketLimitUnit.BYTES) ascii.append(c)
            else {
                val digit = Character.digit(c, 10)
                if (digit !in 0..9) return null
                ascii.append(digit)
            }
        }
        val normalized = ascii.toString()
        if (!normalized.matches(Regex("[0-9]+(\\.[0-9]+)?"))) return null
        return try {
            BigDecimal(normalized).multiply(BigDecimal.valueOf(unit.factor)).longValueExact()
                .takeIf { it in 1..MAXIMUM_BYTES }
        } catch (_: ArithmeticException) { null }
    }
}

/**
 * Prototype authority, not a Library intake. A session is either two synthetic fixtures or only
 * fresh scans from two dedicated camera launches. The recipe accepts neither paths nor Library IDs.
 * Capture cannot overwrite a sealed source, and is never mixed with synthetic pages.
 *
 * All operations except cancelBuild() run on a single owner worker. Nothing is indexed, published,
 * exported or shared. Sealed sources are never passed as write destinations.
 */
internal class PacketProofWorkspace(
    private val context: Context,
    private val cameraTrial: Boolean = false,
    /** Private test seam: cancel after the first completed real run, not a simulated copy. */
    private val afterCopiedRunForTest: ((Int) -> Unit)? = null
) : Closeable {
    private data class FixtureCommit(val pdf: File, val bytes: Long, val sha: String, val pageCount: Int)

    internal class StaleFixture : IllegalStateException("A source no longer matches its private commit")
    internal class BadSelection : IllegalArgumentException("Choose distinct known pages from both sealed sources")
    internal class StalePreview : IllegalStateException("The private preview is no longer current")

    private val volatileCamera = if (cameraTrial) PacketVolatileCamera(context) else null
    // These named files are reserved exclusively for the default, fictional test fixtures.
    private val fixtureDir = if (cameraTrial) null else File(context.cacheDir, "packet-proof-${UUID.randomUUID()}")
        .also { check(it.mkdir()) }
    private val dir: File get() = requireNotNull(fixtureDir)
    private val fixtures = mutableMapOf<PacketFixture, FixtureCommit>()
    private var last: PacketPreview? = null
    private var closed = false
    @Volatile private var cancelled = false
    @Volatile private var activeEngine: PdfEngine? = null

    fun prepare() {
        check(!cameraTrial && !closed && fixtures.isEmpty())
        try {
            for (source in PacketFixture.entries) {
                checkRunning()
                val pdf = File(dir, "${source.marker}-fixture.pdf")
                val images = (0..1).map { index -> makeFixtureImage(PacketPage(source, index)) }
                try {
                    // The existing streamed, atomic raster writer commits the fictional original.
                    PdfGenerator.imagesToPdf(images, pdf)
                } finally {
                    images.forEach { it.delete() }
                }
                check(pdf.isFile && pdf.length() in 1..MAX_FIXTURE_BYTES)
                fixtures[source] = FixtureCommit(pdf, pdf.length(), Sha256.of(pdf), 2)
            }
            checkRunning()
        } catch (e: Throwable) {
            close()
            throw e
        }
    }

    // Camera-result streams and completed groups are owned only by the serialized worker.
    fun sealCameraGroup(
        source: PacketFixture,
        inputPages: List<() -> java.io.InputStream>,
        cancelledByCaller: () -> Boolean = { false }
    ): List<PacketPage> = requireNotNull(volatileCamera).seal(source, inputPages) {
        checkRunning()
        if (cancelledByCaller()) throw CancellationException("Private capture cancelled")
    }

    fun discardCameraGroup(source: PacketFixture) = requireNotNull(volatileCamera).discard(source)

    fun build(pages: List<PacketPage>, limit: Long): PacketPreview {
        check(!closed)
        volatileCamera?.let { return it.build(pages, limit, ::checkRunning) }
        // A failing retry must never leave an earlier private preview offered as proof.
        dropPreview()
        val plan = pages.toList()
        if (plan.size !in 2..4 || plan.distinct().size != plan.size ||
            plan.map { it.fixture }.toSet().size != 2 ||
            plan.any { it.index !in 0 until (fixtures[it.fixture]?.pageCount ?: 0) }) {
            throw BadSelection()
        }
        require(limit in 1..PacketSizeRule.MAXIMUM_BYTES)
        checkRunning()
        checkInputs()
        // Runs, final output and engine work can coexist. Fail without staging in
        // the low-space case rather than consuming the rest of the cache.
        check(dir.usableSpace >= 32_000_000L)
        val operation = File(dir, UUID.randomUUID().toString()).also { check(it.mkdir()) }
        try {
            val out = File(operation, "packet.pdf")
            PdfBoxEngine(context, File(operation, "engine"), budgets()).use { engine ->
                activeEngine = engine
                checkRunning()
                val groups = contiguousRuns(plan)
                // Destination files are all new and owned. Grouping only adjacent runs preserves
                // A -> B -> A; grouping by a map of source IDs would silently reorder the packet.
                val runs = groups.mapIndexed { index, run ->
                    checkRunning()
                    val sealed = requireNotNull(fixtures[run.first().fixture])
                    val source = engine.open(sealed.pdf)
                    check(source.pageCount == sealed.pageCount)
                    val staged = engine.copyPages(source, run.map { it.index }.toIntArray(),
                        File(operation, "run-${index + 1}.pdf").path).file
                    afterCopiedRunForTest?.invoke(index)
                    staged
                }
                checkRunning()
                val result = engine.merge(runs, out.path)
                check(result.file.canonicalFile == out.canonicalFile)
                check(engine.open(out).pageCount == plan.size)
                runs.forEach { it.delete() }
            }
            checkRunning()
            checkInputs()
            val bytes = out.length()
            check(bytes in 1..MAX_PACKET_BYTES)
            val proof = PacketPreview(operation.name, plan, bytes, limit, Sha256.of(out))
            checkRunning()
            last = proof
            return proof
        } catch (e: Throwable) {
            operation.deleteRecursively()
            throw e
        } finally {
            activeEngine = null
        }
    }

    fun render(proof: PacketPreview, index: Int): Bitmap {
        checkRunning()
        volatileCamera?.let { return it.render(proof, index, ::checkRunning) }
        if (last !== proof || index !in proof.pages.indices) throw StalePreview()
        try {
            checkInputs()
        } catch (stale: StaleFixture) {
            dropPreview()
            throw stale
        }
        val pdf = File(File(dir, proof.generation), "packet.pdf")
        if (!pdf.isFile || pdf.length() != proof.bytes || Sha256.of(pdf) != proof.sha256) {
            dropPreview()
            throw StalePreview()
        }
        return renderPdf(pdf, proof.pages.size, index)
    }

    /** The selected folio shows the actual sealed input page before an output exists. */
    fun renderSource(page: PacketPage): Bitmap = renderSourceAt(page, 680f, 920f)

    /** A real, small decoded source, never a cached claim about an output PDF. */
    fun renderSourceThumbnail(page: PacketPage): Bitmap = renderSourceAt(page, 80f, 108f)

    private fun renderSourceAt(page: PacketPage, maxWidth: Float, maxHeight: Float): Bitmap {
        volatileCamera?.let { return it.renderSource(page, maxWidth, maxHeight, ::checkRunning) }
        val sealed = fixtures[page.fixture] ?: throw BadSelection()
        if (page.index !in 0 until sealed.pageCount) throw BadSelection()
        try {
            checkInputs()
        } catch (stale: StaleFixture) {
            dropPreview()
            throw stale
        }
        return renderPdf(sealed.pdf, sealed.pageCount, page.index, maxWidth, maxHeight)
    }

    private fun renderPdf(pdf: File, expectedPageCount: Int, index: Int,
                          maxWidth: Float = 680f, maxHeight: Float = 920f): Bitmap {
        val fd = ParcelFileDescriptor.open(pdf, ParcelFileDescriptor.MODE_READ_ONLY)
        return renderFolioPdf(fd, expectedPageCount, index, maxWidth, maxHeight, ::checkRunning)
    }

    /** Request cancellation without touching files still held by the worker. */
    fun cancelBuild() {
        cancelled = true
        activeEngine?.cancel()
    }

    /** Called on the worker before accepting a new explicit operation. */
    fun clearCancellation() {
        check(!closed)
        cancelled = false
    }

    fun dropPreview() {
        volatileCamera?.let { it.dropPreview(); return }
        val old = last ?: return
        last = null
        File(dir, old.generation).deleteRecursively()
    }

    private fun checkInputs() {
        if (fixtures.size != PacketFixture.entries.size) throw StaleFixture()
        for (source in fixtures.values) {
            checkRunning()
            if (!source.pdf.isFile || source.pdf.canonicalFile.parentFile != dir.canonicalFile ||
                source.pdf.length() != source.bytes || Sha256.of(source.pdf) != source.sha) {
                throw StaleFixture()
            }
        }
    }

    private fun checkRunning() {
        if (closed || cancelled) throw CancellationException("Private packet proof cancelled")
    }

    internal fun sourceForTest(fixture: PacketFixture): File = requireNotNull(fixtures[fixture]).pdf
    internal fun directoryForTest(): File = dir
    internal fun outputForTest(proof: PacketPreview): File {
        check(last === proof)
        return File(File(dir, proof.generation), "packet.pdf")
    }

    internal fun cameraOutputForTest(proof: PacketPreview): ByteArray = requireNotNull(volatileCamera).outputForTest(proof)
    internal fun cameraSourcePresentForTest(source: PacketFixture): Boolean =
        requireNotNull(volatileCamera).containsForTest(source)

    internal fun isDisposed(): Boolean =
        closed && (volatileCamera?.disposed() ?: (fixtureDir?.exists() == false))

    override fun close() {
        cancelBuild()
        closed = true
        last = null
        fixtures.clear()
        volatileCamera?.close()
        fixtureDir?.deleteRecursively()
    }

    private fun makeFixtureImage(page: PacketPage): File {
        val jpeg = File(dir, "${page.marker}.jpg")
        val bitmap = Bitmap.createBitmap(640, 860, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            canvas.drawColor(Color.WHITE)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            paint.color = swatch(page)
            canvas.drawRect(52f, 58f, 588f, 224f, paint)
            paint.color = Color.BLACK
            paint.textSize = 74f
            paint.typeface = Typeface.DEFAULT_BOLD
            canvas.drawText(page.marker, 56f, 327f, paint)
            paint.typeface = Typeface.MONOSPACE
            paint.textSize = 26f
            canvas.drawText("SYNTHETIC PRACTICE PAGE", 56f, 410f, paint)
            paint.textSize = 17f
            canvas.drawText("Verification token: ${page.marker}-731", 56f, 727f, paint)
            jpeg.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 92, it)) }
            return jpeg
        } finally {
            bitmap.recycle()
        }
    }

    companion object {
        private const val MAX_FIXTURE_BYTES = 1_000_000L
        private const val MAX_PACKET_BYTES = 8_000_000L

        private fun budgets() = PdfEngineBudgets(maxInputBytes = MAX_PACKET_BYTES,
            maxOutputBytes = MAX_PACKET_BYTES, maxPages = 4, maxRenderPixels = 2_000_000L,
            wallTimeMs = 10_000L)

        internal fun replaceSlot(plan: List<PacketPage>, slot: Int, next: PacketPage): List<PacketPage> {
            require(slot in plan.indices && next.index in 0..1)
            require(plan.withIndex().none { it.index != slot && it.value == next })
            return plan.toMutableList().apply { this[slot] = next }.toList()
        }

        internal fun contiguousRuns(pages: List<PacketPage>): List<List<PacketPage>> {
            val runs = mutableListOf<MutableList<PacketPage>>()
            for (page in pages) {
                val adjacent = runs.lastOrNull()
                if (adjacent == null || adjacent.first().fixture != page.fixture) {
                    runs.add(mutableListOf(page))
                } else {
                    adjacent.add(page)
                }
            }
            return runs
        }

        internal fun swatch(page: PacketPage): Int = Color.parseColor(when (page.fixture to page.index) {
            PacketFixture.APPLICATION to 0 -> "#A52921"
            PacketFixture.APPLICATION to 1 -> "#086178"
            PacketFixture.DECLARATION to 0 -> "#28359A"
            PacketFixture.DECLARATION to 1 -> "#642477"
            else -> error("Unknown fictional page")
        })
    }
}


/** Takes ownership of the supplied seekable descriptor, including on constructor failure. */
internal fun renderFolioPdf(
    fd: ParcelFileDescriptor,
    expectedPageCount: Int,
    index: Int,
    maxWidth: Float = 680f,
    maxHeight: Float = 920f,
    checkRunning: () -> Unit
): Bitmap {
    val renderer = try { PdfRenderer(fd) } catch (e: Throwable) { fd.close(); throw e }
    return renderer.use { actual ->
        check(actual.pageCount == expectedPageCount)
        actual.openPage(index).use { page ->
            val scale = min(maxWidth / page.width, maxHeight / page.height)
            val bitmap = Bitmap.createBitmap((page.width * scale).roundToInt().coerceAtLeast(1),
                (page.height * scale).roundToInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(Color.WHITE)
                page.render(bitmap, null, Matrix().apply { setScale(scale, scale) },
                    PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                checkRunning()
                bitmap
            } catch (e: Throwable) {
                bitmap.recycle()
                throw e
            }
        }
    }
}
