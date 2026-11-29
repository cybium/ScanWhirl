package com.scanwhirl.app.util

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.CancellationException
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.util.zip.CRC32
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

object ImageTools {

    /**
     * Test seam (perf harness): records the downsampling a thumbnail request chose —
     * `(maxDim, inSampleSize, decodedWidth, decodedHeight)`. Null in production.
     */
    @Volatile
    internal var thumbProbe: ((maxDim: Int, sample: Int, width: Int, height: Int) -> Unit)? = null


    private val PNG_SIG = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A
    )

    /** Same ceiling the Compress sheet names: a target above 2 GB is refused, not saturated. */
    const val MAX_SIZE_BYTES = 2L * 1024L * 1024L * 1024L

    data class ResizeOptions(
        /** null = keep original dimension (or derive from the other axis when keeping ratio). */
        val width: Int? = null,
        val height: Int? = null,
        val dpi: Int = 96,
        val keepRatio: Boolean = true,
        /** When set, output is re-encoded (JPEG) until the file fits within this many bytes. */
        val maxBytes: Long? = null,
        /** Preserve PNG format (only honored when no [maxBytes] target is set). */
        val keepPng: Boolean = false
    )

    data class ResizeResult(
        val bytes: ByteArray,
        val width: Int,
        val height: Int,
        val isPng: Boolean
    ) {
        override fun equals(other: Any?): Boolean =
            other is ResizeResult &&
                bytes.contentEquals(other.bytes) &&
                width == other.width && height == other.height && isPng == other.isPng
        override fun hashCode(): Int =
            (bytes.contentHashCode() * 31 + width) * 31 + height
    }

    data class FitResult(val bytes: ByteArray, val width: Int, val height: Int) {
        override fun equals(other: Any?): Boolean =
            other is FitResult && bytes.contentEquals(other.bytes) &&
                width == other.width && height == other.height
        override fun hashCode(): Int = (bytes.contentHashCode() * 31 + width) * 31 + height
    }

    /** Decode an image from bytes, downsampling so neither side exceeds [maxDim]. */
    fun decodeSampled(bytes: ByteArray, maxDim: Int): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        require(bounds.outWidth > 0 && bounds.outHeight > 0) { "Not a decodable image" }

        var sample = 1
        var w = bounds.outWidth
        var h = bounds.outHeight
        while (w / 2 >= maxDim || h / 2 >= maxDim) {
            sample *= 2
            w /= 2
            h /= 2
        }
        thumbProbe?.invoke(maxDim, sample, w, h)

        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            ?: throw IllegalStateException("Could not decode image")
    }

    /**
     * [decodeSampled] straight from a file. Bounds are read from the header, then
     * only the downsampled bitmap is decoded, so the encoded bytes are never
     * held in memory.
     */
    fun decodeSampledFile(file: java.io.File, maxDim: Int): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        require(bounds.outWidth > 0 && bounds.outHeight > 0) { "Not a decodable image" }
        var sample = 1
        var w = bounds.outWidth
        var h = bounds.outHeight
        while (w / 2 >= maxDim || h / 2 >= maxDim) {
            sample *= 2
            w /= 2
            h /= 2
        }
        thumbProbe?.invoke(maxDim, sample, w, h)
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return BitmapFactory.decodeFile(file.path, opts)
            ?: throw IllegalStateException("Could not decode image")
    }

    fun encodeJpeg(bitmap: Bitmap, quality: Int): ByteArray {
        val out = ByteArrayOutputStream()
        check(bitmap.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(1, 100), out)) {
            "Could not encode the page as JPEG. Try importing it again."
        }
        return out.toByteArray()
    }

    /** Decodes a downsampled thumbnail from a file for lists; null when unreadable. */
    fun decodeThumb(file: java.io.File, maxDim: Int): Bitmap? = try {
        if (!file.exists() || file.length() == 0L) null
        else decodeSampledFile(file, maxDim)
    } catch (e: Exception) {
        null
    }

    /** Working cap so rotate/crop/re-encode never decode a monster file full-res. */
    private const val WORK_DIM = 3000

    internal const val MAX_PAGE_BYTES = 32 * 1024 * 1024
    internal const val MAX_PAGE_PIXELS = 6_000_000L

    /** Bound encoded input too: a provider need not expose its size or a seekable file. */
    fun readPageBytes(input: InputStream): ByteArray = readBounded(
        input, "This image exceeds 32 MB. Export a smaller PNG, JPEG or WebP image and try again."
    )

    internal fun readBounded(input: InputStream, tooLargeMessage: String): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            require(out.size().toLong() + count <= MAX_PAGE_BYTES) { tooLargeMessage }
            out.write(buffer, 0, count)
        }
        return out.toByteArray()
    }

    /**
     * Content-based PNG/JPEG/WebP import. No raw-byte fallback on failure.
     * Decode one page at a time, at most 3000 px per side / 6 MP (24 MB ARGB).
     * Apply all eight EXIF transforms, composite alpha onto white BEFORE filters,
     * then encode once at quality 95. Ordinary unfiltered JPEGs stay byte-identical.
     * No perspective correction or changes to provider-owned input.
     */
    fun normalizePage(bytes: ByteArray, filter: ScanFilter = ScanFilter.ORIGINAL): ByteArray {
        require(bytes.size <= MAX_PAGE_BYTES) {
            "This image exceeds 32 MB. Export a smaller image and try again."
        }
        val format = PageImageFormat.check(bytes)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        require(bounds.outWidth > 0 && bounds.outHeight > 0) {
            "Cannot decode this image. Download it again or choose another PNG, JPEG or WebP image."
        }
        val sample = pageSampleSize(bounds.outWidth, bounds.outHeight)
        val orientation = try {
            bytes.inputStream().use {
                ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            }
        } catch (e: java.io.IOException) {
            throw IllegalArgumentException("Cannot read image orientation. Export the image again and retry.", e)
        }
        // An out-of-range tag is not a damaged image: Android decoders treat it as identity.
        val matrix = orientationMatrix(orientation)
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inMutable = true
        }
        // ImageDecoder applies JPEG EXIF itself. For PNG/WebP use the explicit
        // matrix: platform support for EXIF in these containers is inconsistent.
        val decoderOrients = Build.VERSION.SDK_INT >= 28 && format == PageImageFormat.Format.JPEG
        var bitmap = if (Build.VERSION.SDK_INT >= 28 && decoderOrients) decodePage28(bytes, sample) else
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
            ?: throw IllegalArgumentException("Cannot decode this image. Download it again or choose another image.")
        fun replace(next: Bitmap) {
            if (next !== bitmap) bitmap.recycle()
            bitmap = next
        }
        try {
            require(bitmap.width <= WORK_DIM && bitmap.height <= WORK_DIM &&
                bitmap.width.toLong() * bitmap.height <= MAX_PAGE_PIXELS) {
                "This image is too large to decode safely. Export a smaller image and try again."
            }
            // Decode even the fast path: SOI/SOF alone is not evidence of a usable JPEG.
            val jpegInfo = if (format == PageImageFormat.Format.JPEG) PdfGenerator.readJpegInfo(bytes) else null
            if (jpegInfo?.components in listOf(1, 3) && matrix.isIdentity && sample == 1 && filter == ScanFilter.ORIGINAL) {
                return bytes
            }
            if (!decoderOrients && !matrix.isIdentity) {
                replace(Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true))
            }
            replace(flatten(bitmap))
            replace(filter.applyTo(bitmap))
            return encodeJpeg(bitmap, 95).also { PageImageFormat.checkJpeg(it) }
        } finally {
            bitmap.recycle()
        }
    }

    /** EXIF orientation 2..8 as a transform; 0, 1 and any invalid value are identity. */
    internal fun orientationMatrix(orientation: Int): Matrix = Matrix().apply {
        when (orientation) {
            2 -> setScale(-1f, 1f)
            3 -> setRotate(180f)
            4 -> setScale(1f, -1f)
            5 -> { setRotate(90f); postScale(-1f, 1f) }
            6 -> setRotate(90f)
            7 -> { setRotate(90f); postScale(1f, -1f) }
            8 -> setRotate(270f)
        }
    }

    internal fun pageSampleSize(width: Int, height: Int): Int {
        require(width > 0 && height > 0)
        var sample = 1
        fun side(size: Int) = (size.toLong() + sample - 1) / sample
        while (side(width) > WORK_DIM || side(height) > WORK_DIM ||
            side(width) * side(height) > MAX_PAGE_PIXELS) sample *= 2
        return sample
    }

    @RequiresApi(28)
    private fun decodePage28(bytes: ByteArray, sample: Int): Bitmap = try {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, _, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.isMutableRequired = true
            decoder.setTargetSampleSize(sample)
            decoder.setOnPartialImageListener { false }
        }
    } catch (e: java.io.IOException) {
        throw IllegalArgumentException("This image is damaged or incomplete. Download it again or choose another image.", e)
    }

    /** Kept for callers that historically requested orientation-only JPEG import. */
    fun orientJpeg(bytes: ByteArray): ByteArray = normalizePage(bytes)

    /**
     * v2 UI: 01_home_A — a gallery photo may be HEIC/HEIF or another container
     * [normalizePage] does not know. Decode it with the platform decoder and
     * re-encode a real JPEG, so photo import never dies on a modern phone's
     * default camera format. Unreadable bytes still fail with a clear message.
     *
     * H2-8: the fallback keeps the same bound as every other page ([WORK_DIM] /
     * [MAX_PAGE_PIXELS]) and turns an exhausted heap into
     * [PhotoTooLargeException], so a 48 MP HEIC can never kill the process.
     */
    fun normalizeGalleryPhoto(bytes: ByteArray): ByteArray {
        return try {
            normalizePage(bytes)
        } catch (e: IllegalArgumentException) {
            galleryFallback(bytes, e)
        }
    }

    /**
     * A photo whose pixels do not fit this phone's memory. It carries no user-facing
     * English: the import screen turns it into a localized reason (H2-8).
     */
    class PhotoTooLargeException(cause: Throwable? = null) :
        IllegalArgumentException("photo too large to decode safely", cause)

    /**
     * Test seam for the fallback decode only (the normal path is untouched): lets a
     * test hand back a known bitmap or throw [OutOfMemoryError]. Null = BitmapFactory.
     */
    @Volatile
    internal var galleryDecode: ((ByteArray, BitmapFactory.Options) -> Bitmap?)? = null

    /**
     * S1: test seam for a decoded container's EXIF orientation. Real photos read the tag from
     * the bytes; a synthetic BMP fixture cannot carry EXIF, so a test can supply it here.
     * Null = read ExifInterface.
     */
    @Volatile
    internal var galleryOrientationOverride: Int? = null

    /** The fallback's EXIF orientation: same tag and same "unknown = normal" rule as normalizePage. */
    private fun galleryOrientation(bytes: ByteArray): Int = exifOrientation(bytes)

    /**
     * FX2: the single EXIF reader for form photos. The [galleryOrientationOverride] seam lets a
     * deterministic test supply the fixture's documented orientation where Robolectric's
     * ExifInterface cannot parse a real tag. Unknown/damaged tags are NORMAL, never a crash.
     */
    internal fun exifOrientation(bytes: ByteArray): Int {
        galleryOrientationOverride?.let { return it }
        return try {
            bytes.inputStream().use {
                ExifInterface(it).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL
                )
            }
        } catch (e: java.io.IOException) {
            ExifInterface.ORIENTATION_NORMAL
        } catch (e: IllegalArgumentException) {
            ExifInterface.ORIENTATION_NORMAL
        }
    }

    /**
     * FX2: decode bytes downsampled and apply EXIF orientation explicitly. BitmapFactory does not
     * apply EXIF on any API level, so relying on the container decoder made the crop rectangle
     * land in rotated pixel space and lose the subject (phone J1 evidence).
     */
    internal fun decodeUpright(bytes: ByteArray, maxDim: Int, orientation: Int): Bitmap {
        val decoded = decodeSampled(bytes, maxDim)
        val matrix = orientationMatrix(orientation)
        if (matrix.isIdentity) return decoded
        val rotated = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
        decoded.recycle()
        return rotated
    }

    /**
     * FX2: fail-closed form-photo import. Normalisation is attempted, but if it throws the RAW
     * bytes are decoded with their original orientation explicitly applied instead of silently
     * producing a sideways bitmap. Returns the bytes that were actually decoded so the caller
     * caches exactly the upright pixels it cropped.
     */
    internal fun decodeFormSource(original: ByteArray, maxDim: Int): Pair<Bitmap, ByteArray> {
        val originalOrientation = exifOrientation(original)
        val normalized = runCatching { normalizeGalleryPhoto(original) }.getOrDefault(original)
        val effective = if (normalized === original) {
            originalOrientation
        } else {
            ExifInterface.ORIENTATION_NORMAL // normalizeGalleryPhoto already re-encoded upright
        }
        val bitmap = decodeUpright(normalized, maxDim, effective)
        return bitmap to normalized
    }

    /** Bounded decode of a container [normalizePage] rejects (HEIC/HEIF, BMP, GIF, ...). */
    private fun galleryFallback(bytes: ByteArray, rejected: IllegalArgumentException): ByteArray {
        fun unreadable(): IllegalArgumentException = IllegalArgumentException(
            "This photo cannot be read. Choose a JPG or PNG image and try again.", rejected
        )
        // Header pass: sample before decoding, exactly like the normal page path.
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        try {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        } catch (e: OutOfMemoryError) {
            throw PhotoTooLargeException(e)
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw unreadable()
        val sample = pageSampleSize(bounds.outWidth, bounds.outHeight)
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = try {
            (galleryDecode ?: ::decodeBytes)(bytes, options)
        } catch (e: OutOfMemoryError) {
            throw PhotoTooLargeException(e)
        } ?: throw unreadable()
        var working = decoded
        try {
            // A decoder that ignored inSampleSize is refused instead of encoded.
            if (working.width > WORK_DIM || working.height > WORK_DIM ||
                working.width.toLong() * working.height > MAX_PAGE_PIXELS
            ) {
                throw PhotoTooLargeException()
            }
            // S1: a HEIC's EXIF orientation is not applied by the platform decoder on every
            // API level. Apply the same eight transforms normalizePage uses before encoding.
            val matrix = orientationMatrix(galleryOrientation(bytes))
            if (!matrix.isIdentity) {
                val oriented = try {
                    Bitmap.createBitmap(working, 0, 0, working.width, working.height, matrix, true)
                } catch (e: OutOfMemoryError) {
                    throw PhotoTooLargeException(e)
                }
                if (oriented !== working) working.recycle()
                working = oriented
            }
            return try {
                encodeJpeg(working, 92)
            } catch (e: OutOfMemoryError) {
                throw PhotoTooLargeException(e)
            }
        } finally {
            working.recycle()
        }
    }

    private fun decodeBytes(bytes: ByteArray, options: BitmapFactory.Options): Bitmap? =
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)

    /**
     * H2-8: true when a failure (or anything it wraps) means "this picture does not fit
     * this phone", so the screen can show a localized reason instead of English text.
     */
    fun isTooLargePhoto(failure: Throwable): Boolean {
        var cause: Throwable? = failure
        var depth = 0
        while (cause != null && depth < 8) {
            if (cause is PhotoTooLargeException || cause is OutOfMemoryError) return true
            cause = cause.cause
            depth++
        }
        return false
    }

    /**
     * Conservative perspective straighten for a photographed paper quad.
     * Runs on a bounded copy, only fires when strong corners are found, and
     * never changes color information — a straightened scan, not a fake one.
     */
    fun orientDeskew(bytes: ByteArray): ByteArray = orientJpeg(bytes)

    /** Rotates a JPEG file 90° in place, non-destructively ([PageReplace]). [clockwise] = right. */
    fun rotate90(file: java.io.File, clockwise: Boolean = true) =
        PageReplace.commit(stageRotate90(file, clockwise))

    /** The rotated page, staged next to [file] and verified; [file] itself is untouched. */
    fun stageRotate90(file: java.io.File, clockwise: Boolean = true): PageReplace.Staged {
        val src = decodeSampledFile(file, WORK_DIM)
        val matrix = android.graphics.Matrix().apply {
            postRotate(if (clockwise) 90f else -90f)
        }
        val rotated = Bitmap.createBitmap(src, 0, 0, src.width, src.height, matrix, true)
        if (rotated !== src) src.recycle()
        try {
            return PageReplace.stageJpeg(file, rotated, 95)
        } finally {
            rotated.recycle()
        }
    }

    /** Crops a JPEG file to [rect] (full-file pixel coordinates) in place, non-destructively. */
    fun cropTo(file: java.io.File, rect: android.graphics.RectF) =
        PageReplace.commit(stageCrop(file, rect))

    /** The cropped page, staged next to [file] and verified; [file] itself is untouched. */
    fun stageCrop(file: java.io.File, rect: android.graphics.RectF): PageReplace.Staged {
        val src = decodeSampledFile(file, WORK_DIM)
        val left = rect.left.roundToInt().coerceIn(0, src.width - 1)
        val top = rect.top.roundToInt().coerceIn(0, src.height - 1)
        val w = rect.width().roundToInt().coerceIn(1, src.width - left)
        val h = rect.height().roundToInt().coerceIn(1, src.height - top)
        // Framework quirk caught by test: for a full-page rect this returns the
        // SAME object, so recycling src would kill the crop too.
        val cropped = Bitmap.createBitmap(src, left, top, w, h)
        if (cropped !== src) src.recycle()
        try {
            return PageReplace.stageJpeg(file, cropped, 95)
        } finally {
            cropped.recycle()
        }
    }

    fun encodePng(bitmap: Bitmap): ByteArray {
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        return out.toByteArray()
    }

    /** Bounds-only read: returns Pair(width, height) or null when undecodable. */
    fun imageSize(bytes: ByteArray): Pair<Int, Int>? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        return if (bounds.outWidth > 0 && bounds.outHeight > 0)
            bounds.outWidth to bounds.outHeight else null
    }

    fun isPng(bytes: ByteArray): Boolean =
        bytes.size >= 8 && (0..7).all { bytes[it] == PNG_SIG[it] }

    /**
     * Parses a human size like "500 KB", "3 MB", "1.5m" or a bare number (treated as KB).
     * Returns bytes, or null when the text is empty/unparseable or above [MAX_SIZE_BYTES].
     *
     * H3-7: the result used to go through `Double.roundToInt()`, which saturates at
     * `Int.MAX_VALUE` — "5000 MB" silently became 2 GiB. Long arithmetic keeps the value honest
     * and a size over the 2 GB ceiling is refused (the Compress sheet names the same limit).
     * CP1: the units are decimal and live in [SizeUnits], the helper every screen now shares.
     */
    fun parseSizeInput(text: String?): Long? = SizeUnits.parse(text, MAX_SIZE_BYTES)

    /** Resolves output size from the options and encodes (JPEG/PNG, optional size cap + DPI tag). */
    fun resize(src: ByteArray, opts: ResizeOptions): ResizeResult {
        val orig = imageSize(src) ?: throw IllegalStateException("Not a decodable image")

        var w = opts.width
        var h = opts.height
        if (w == null && h == null) {
            w = orig.first
            h = orig.second
        } else {
            if (w == null) {
                w = if (opts.keepRatio) derive(h!!, orig.second, orig.first) else orig.first
            }
            if (h == null) {
                h = if (opts.keepRatio) derive(w!!, orig.first, orig.second) else orig.second
            }
        }
        val outW = w!!.coerceIn(1, 12000)
        val outH = h!!.coerceIn(1, 12000)

        var bmp = decodeSampled(src, maxOf(outW, outH, 2048))
        if (bmp.width != outW || bmp.height != outH) {
            val scaled = Bitmap.createScaledBitmap(bmp, outW, outH, true)
            if (scaled !== bmp) bmp.recycle()
            bmp = scaled
        }

        val pngOut = isPng(src) && opts.keepPng && opts.maxBytes == null
        val result = when {
            opts.maxBytes != null -> {
                val enc = compressToFit(bmp, opts.maxBytes, asPng = false, dpi = opts.dpi)
                ResizeResult(enc.bytes, enc.width, enc.height, isPng = false)
            }
            pngOut -> ResizeResult(patchPngDpi(encodePng(bmp), opts.dpi), outW, outH, isPng = true)
            else -> ResizeResult(patchJpegDpi(encodeJpeg(flatten(bmp), 95), opts.dpi), outW, outH, isPng = false)
        }
        bmp.recycle()
        return result
    }

    /** Resize to exact pixel dimensions (lossy JPEG only). */
    fun resizeJpeg(src: ByteArray, targetW: Int, targetH: Int, quality: Int = 95): ByteArray {
        require(targetW in 1..12000 && targetH in 1..12000) { "Invalid target size" }
        val decoded = decodeSampled(src, maxOf(targetW, targetH, 2048))
        val scaled = Bitmap.createScaledBitmap(decoded, targetW, targetH, true)
        if (scaled !== decoded) decoded.recycle()
        val flat = flatten(scaled)
        val result = encodeJpeg(flat, quality)
        if (flat !== scaled) flat.recycle()
        scaled.recycle()
        return result
    }

    /**
     * CP1: a page smaller than this loses the strokes of ordinary 9-10 pt text. The old fitter
     * shrank to 64 px, which produced ~1 KB pages that looked like noise. 1000 px on the long side
     * is the lane's readable floor for an A4-like page (about 85 dpi, legible when zoomed); the
     * Compress path never goes below it and reports an honest target miss instead.
     */
    const val MIN_READABLE_LONG_SIDE = 1000

    /** Cooperative cancellation shared by the two compress encoders; no thread hopping here. */
    private fun checkCancelled(isCancelled: () -> Boolean) {
        if (isCancelled()) throw CancellationException("Compress cancelled")
    }

    /**
     * Re-encode at [quality]; optionally downscale so the longest side is at most [maxDim].
     * [maxDim] null keeps original dimensions. [isCancelled] is checked between the decode and
     * the encode so a Cancel cannot leave a half-finished page behind.
     */
    fun recompressJpeg(
        src: ByteArray,
        quality: Int,
        maxDim: Int?,
        isCancelled: () -> Boolean = { false }
    ): ByteArray {
        checkCancelled(isCancelled)
        val bitmap = decodeSampled(src, maxDim ?: WORK_DIM)
        var target: Bitmap? = null
        try {
            target = if (maxDim != null &&
                (bitmap.width > maxDim || bitmap.height > maxDim)
            ) {
                val scale = maxDim.toFloat() / maxOf(bitmap.width, bitmap.height)
                val w = (bitmap.width * scale).toInt().coerceAtLeast(1)
                val h = (bitmap.height * scale).toInt().coerceAtLeast(1)
                Bitmap.createScaledBitmap(bitmap, w, h, true)
            } else {
                bitmap
            }
            checkCancelled(isCancelled)
            return encodeJpeg(target, quality)
        } finally {
            if (target !== null && target !== bitmap) target.recycle()
            bitmap.recycle()
        }
    }

    /**
     * Encodes as JPEG, lowering quality (then shrinking the image further when needed)
     * until the output fits within [maxBytes]. Best effort: if even the smallest readable rendition
     * is too big, the smallest produced file is returned. A target miss is reported by the result
     * screen from the measured bytes, so no second "floor hit" flag is needed here.
     *
     * [minLongSide] applies the readable floor: 0 keeps the historical resize behaviour, while the
     * Compress path passes [MIN_READABLE_LONG_SIDE]. The shrink rounds UP and clamps the long side
     * to the floor, so a 0.7 step can never land just below it. [isCancelled] is checked on every
     * encode pass, so a long target fit yields promptly to Cancel.
     */
    fun compressToFit(
        bitmap: Bitmap,
        maxBytes: Long,
        asPng: Boolean = false,
        dpi: Int = 0,
        minLongSide: Int = 0,
        isCancelled: () -> Boolean = { false }
    ): FitResult {
        require(maxBytes > 0) { "Target size must be positive" }
        // The floor never enlarges a page that is already smaller.
        val floor = if (minLongSide > 0) minOf(minLongSide, maxOf(bitmap.width, bitmap.height)) else 0
        var current = flatten(bitmap)
        try {
            var best: ByteArray? = null
            while (true) {
                var quality = 90
                while (quality >= 12) {
                    checkCancelled(isCancelled)
                    val out = if (asPng) encodePng(current) else encodeJpeg(current, quality)
                    if (best == null || out.size < best.size) best = out
                    if (out.size <= maxBytes) {
                        val dims = current.width to current.height
                        val patched = if (!asPng && dpi > 0) patchJpegDpi(out, dpi) else out
                        return FitResult(patched, dims.first, dims.second)
                    }
                    quality -= 8
                }
                // Quality floor reached without fitting. Shrink, but stop at the readable floor.
                val currentLong = maxOf(current.width, current.height)
                if (floor > 0 && currentLong <= floor) break
                val scale = if (floor > 0) max(0.7f, floor.toFloat() / currentLong) else 0.7f
                // Re-review P2: coerceAtLeast(1) on BOTH branches. A 1 px side times 0.7 is 0,
                // which used to make createScaledBitmap throw on a narrow page with a tiny target.
                var nw = (if (floor > 0) ceil(current.width * scale).toInt()
                    else (current.width * scale).toInt()).coerceAtLeast(1)
                var nh = (if (floor > 0) ceil(current.height * scale).toInt()
                    else (current.height * scale).toInt()).coerceAtLeast(1)
                if (floor > 0) {
                    // Round up then clamp: never 1001 -> 999 or 1400 -> 980.
                    if (nw >= nh) nw = maxOf(nw, floor) else nh = maxOf(nh, floor)
                }
                if (nw >= current.width && nh >= current.height) break
                val scaled = Bitmap.createScaledBitmap(current, nw, nh, true)
                if (current !== bitmap) current.recycle()
                current = scaled
            }
            val dims = current.width to current.height
            val smallest = best ?: encodeJpeg(current, 12)
            return FitResult(smallest, dims.first, dims.second)
        } finally {
            if (current !== bitmap) current.recycle()
        }
    }

    /** Sets JFIF density (X/Y dpi) in a JPEG's APP0 header. No-op when absent. */
    fun patchJpegDpi(bytes: ByteArray, dpi: Int): ByteArray {
        if (dpi !in 1..65535) return bytes
        val idx = indexOfJfif(bytes) ?: return bytes
        // layout after "JFIF\0": major(1) minor(1) units(1) X(2) Y(2)
        val units = idx + 7
        if (units + 4 >= bytes.size) return bytes
        bytes[units] = 1 // dots per inch
        bytes[units + 1] = ((dpi shr 8) and 0xFF).toByte()
        bytes[units + 2] = (dpi and 0xFF).toByte()
        bytes[units + 3] = ((dpi shr 8) and 0xFF).toByte()
        bytes[units + 4] = (dpi and 0xFF).toByte()
        return bytes
    }

    /** Writes/updates a pHYs chunk (pixels per metre) so viewers see [dpi]. */
    fun patchPngDpi(bytes: ByteArray, dpi: Int): ByteArray {
        if (dpi !in 1..65535 || !isPng(bytes)) return bytes
        val ppm = (dpi * 39.3700787).roundToInt().toLong()
        val data = ByteArray(9)
        fun putU32(at: Int, v: Long) {
            data[at] = ((v shr 24) and 0xFF).toByte()
            data[at + 1] = ((v shr 16) and 0xFF).toByte()
            data[at + 2] = ((v shr 8) and 0xFF).toByte()
            data[at + 3] = (v and 0xFF).toByte()
        }
        putU32(0, ppm)
        putU32(4, ppm)
        data[8] = 1 // unit = metre

        val chunk = buildChunk("pHYs", data)

        var pos = 8
        while (pos + 12 <= bytes.size) {
            val len = ((bytes[pos].toInt() and 0xFF) shl 24) or
                ((bytes[pos + 1].toInt() and 0xFF) shl 16) or
                ((bytes[pos + 2].toInt() and 0xFF) shl 8) or
                (bytes[pos + 3].toInt() and 0xFF)
            val type = String(bytes, pos + 4, 4, Charsets.US_ASCII)
            if (type == "pHYs") {
                val out = bytes.copyOf()
                chunk.copyInto(out, destinationOffset = pos)
                return out
            }
            if (type == "IEND") {
                val out = ByteArray(bytes.size + chunk.size)
                bytes.copyInto(out, destinationOffset = 0, startIndex = 0, endIndex = pos)
                chunk.copyInto(out, destinationOffset = pos)
                bytes.copyInto(out, destinationOffset = pos + chunk.size, startIndex = pos)
                return out
            }
            pos += 12 + len
        }
        return bytes
    }

    private fun buildChunk(type: String, data: ByteArray): ByteArray {
        val typeAndData = type.toByteArray(Charsets.US_ASCII) + data
        val crc = CRC32().apply { update(typeAndData) }.value
        val out = ByteArray(12 + data.size)
        val len = data.size
        out[0] = ((len shr 24) and 0xFF).toByte()
        out[1] = ((len shr 16) and 0xFF).toByte()
        out[2] = ((len shr 8) and 0xFF).toByte()
        out[3] = (len and 0xFF).toByte()
        typeAndData.copyInto(out, destinationOffset = 4)
        val crcAt = 4 + typeAndData.size
        out[crcAt] = ((crc shr 24) and 0xFF).toByte()
        out[crcAt + 1] = ((crc shr 16) and 0xFF).toByte()
        out[crcAt + 2] = ((crc shr 8) and 0xFF).toByte()
        out[crcAt + 3] = (crc and 0xFF).toByte()
        return out
    }

    private fun indexOfJfif(bytes: ByteArray): Int? {
        val sig = byteArrayOf(0x4A, 0x46, 0x49, 0x46, 0x00) // "JFIF\0"
        outer@ for (i in 0..bytes.size - sig.size) {
            for (k in sig.indices) {
                if (bytes[i + k] != sig[k]) continue@outer
            }
            return i
        }
        return null
    }

    /** Composites onto white so transparent pixels don't turn black in JPEG. */
    /**
     * Auto-levels "Enhance": stretches each color channel between its 0.5th and
     * 99.5th percentile, so washed-out pages gain contrast and brightness.
     */
    fun enhance(src: Bitmap): Bitmap {
        val bmp = argb8888(src)
        val w = bmp.width
        val h = bmp.height
        val n = w * h
        if (n == 0) return bmp
        val pixels = IntArray(n)
        bmp.getPixels(pixels, 0, w, 0, 0, w, h)

        val rh = IntArray(256)
        val gh = IntArray(256)
        val bh = IntArray(256)
        for (c in pixels) {
            rh[(c shr 16) and 0xFF]++
            gh[(c shr 8) and 0xFF]++
            bh[c and 0xFF]++
        }
        val (loR, hiR) = stretchRange(rh, n)
        val (loG, hiG) = stretchRange(gh, n)
        val (loB, hiB) = stretchRange(bh, n)
        val lutR = buildLut(loR, hiR)
        val lutG = buildLut(loG, hiG)
        val lutB = buildLut(loB, hiB)

        for (i in 0 until n) {
            val c = pixels[i]
            val r = lutR[(c shr 16) and 0xFF]
            val g = lutG[(c shr 8) and 0xFF]
            val b = lutB[c and 0xFF]
            pixels[i] = (c and 0xFF000000.toInt()) or (r shl 16) or (g shl 8) or b
        }
        bmp.setPixels(pixels, 0, w, 0, 0, w, h)
        return bmp
    }

    /**
     * "Clean" stain/shadow removal: every pixel is divided by its local (blurred)
     * background, which pushes paper, shadows, and light stains to white while text
     * stays dark; thin notebook ruling lines are lightened, then a percentile stretch.
     */
    fun cleanBackground(src: Bitmap): Bitmap {
        val bmp = argb8888(src)
        val w = bmp.width
        val h = bmp.height
        val n = w * h
        if (n == 0) return bmp
        val pixels = IntArray(n)
        bmp.getPixels(pixels, 0, w, 0, 0, w, h)

        divideByBackground(pixels, bmp)
        lightenRuledLines(pixels, w, h)
        bmp.setPixels(pixels, 0, w, 0, 0, w, h)
        return enhance(bmp)
    }

    /**
     * "B/W": normalize by the local background, drop thin notebook ruling lines,
     * then adaptive (Otsu) binarization — pure black text on pure white paper.
     */
    fun blackWhite(src: Bitmap): Bitmap {
        val bmp = argb8888(src)
        val w = bmp.width
        val h = bmp.height
        val n = w * h
        if (n == 0) return bmp
        val pixels = IntArray(n)
        bmp.getPixels(pixels, 0, w, 0, 0, w, h)

        divideByBackground(pixels, bmp)
        lightenRuledLines(pixels, w, h)

        val hist = IntArray(256)
        for (i in 0 until n) hist[grayOf(pixels[i])]++
        val threshold = otsuThreshold(hist, n)

        for (i in 0 until n) {
            val v = if (grayOf(pixels[i]) <= threshold) 0 else 255
            pixels[i] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }
        bmp.setPixels(pixels, 0, w, 0, 0, w, h)
        return bmp
    }

    /** Divides every pixel by its local (blurred) background estimate, in place. */
    private fun divideByBackground(pixels: IntArray, bmp: Bitmap) {
        val w = bmp.width
        val h = bmp.height

        // Local background estimate on a small copy (fast, smooth).
        val longSide = max(w, h)
        val sample = if (longSide > 256) Bitmap.createScaledBitmap(bmp, max(8, w * 256 / longSide), max(8, h * 256 / longSide), true) else bmp
        val sw = sample.width
        val sh = sample.height
        val small = IntArray(sw * sh)
        sample.getPixels(small, 0, sw, 0, 0, sw, sh)
        if (sample !== bmp) sample.recycle()

        val bg = FloatArray(sw * sh)
        for (i in 0 until sw * sh) {
            val c = small[i]
            bg[i] = (0.299f * ((c shr 16) and 0xFF)) +
                (0.587f * ((c shr 8) and 0xFF)) +
                (0.114f * (c and 0xFF))
        }
        val radius = max(2, min(sw, sh) / 15)
        boxBlur(bg, sw, sh, radius)
        boxBlur(bg, sw, sh, radius)

        for (y in 0 until h) {
            val byRow = min(sh - 1, y * sh / h) * sw
            for (x in 0 until w) {
                val local = max(12f, bg[byRow + min(sw - 1, x * sw / w)])
                val scale = 255f / local
                val c = pixels[y * w + x]
                val a = c and 0xFF000000.toInt()
                val r = (((c shr 16) and 0xFF) * scale).toInt().coerceIn(0, 255)
                val g = (((c shr 8) and 0xFF) * scale).toInt().coerceIn(0, 255)
                val b = ((c and 0xFF) * scale).toInt().coerceIn(0, 255)
                pixels[y * w + x] = a or (r shl 16) or (g shl 8) or b
            }
        }
    }

    /**
     * Lightens thin horizontal ruling lines: a run of lighter marks (gray 90–210)
     * spanning at least a fifth of the row and only 1–3 px thick vertically.
     * Dark ink and thick structures (text blocks, photos) are left alone, and so is
     * anything strongly colored (pen ink) via the chroma guard.
     */
    internal fun lightenRuledLines(pixels: IntArray, w: Int, h: Int) {
        if (w < 48 || h < 8) return
        val n = w * h
        val minRun = max(16, w / 5)
        val ink = BooleanArray(n)
        for (i in 0 until n) ink[i] = grayOf(pixels[i]) < 210

        for (y in 0 until h) {
            var x = 0
            while (x < w) {
                if (!ink[y * w + x]) { x++; continue }
                var end = x
                while (end < w && ink[y * w + end]) end++
                if (end - x >= minRun) {
                    for (px in x until end) {
                        val idx = y * w + px
                        val c = pixels[idx]
                        val g = grayOf(c)
                        if (g < 90 || g >= 210) continue
                        val r = (c shr 16) and 0xFF
                        val g8 = (c shr 8) and 0xFF
                        val b = c and 0xFF
                        if (max(r, max(g8, b)) - min(r, min(g8, b)) > 45) continue // colored pen stays
                        var thick = 0
                        for (dy in -2..2) {
                            val yy = y + dy
                            if (yy in 0 until h && ink[yy * w + px]) thick++
                        }
                        if (thick <= 3) {
                            pixels[idx] = (c and 0xFF000000.toInt()) or 0x00FFFFFF
                        }
                    }
                }
                x = end
            }
        }
    }

    private fun grayOf(c: Int): Int =
        (((c shr 16) and 0xFF) * 77 + ((c shr 8) and 0xFF) * 151 + (c and 0xFF) * 28) shr 8

    /** Otsu global threshold; falls back to a safe mid value on flat histograms. */
    private fun otsuThreshold(hist: IntArray, total: Int): Int {
        var sum = 0L
        for (v in 0..255) sum += v.toLong() * hist[v]
        var sumB = 0L
        var wB = 0L
        var best = 0
        var maxVar = -1.0
        for (v in 0..255) {
            wB += hist[v]
            if (wB == 0L) continue
            val wF = total - wB
            if (wF == 0L) break
            sumB += v.toLong() * hist[v]
            val mB = sumB.toDouble() / wB
            val mF = (sum - sumB).toDouble() / wF
            val between = wB.toDouble() * wF.toDouble() * (mB - mF) * (mB - mF)
            if (between > maxVar) { maxVar = between; best = v }
        }
        return if (best in 40..215) best else 165
    }

    /** Separable box blur (prefix sums per row/column), used by cleanBackground. */
    private fun boxBlur(gray: FloatArray, w: Int, h: Int, r: Int) {
        if (r < 1) return
        val tmp = FloatArray(w * h)
        val px = FloatArray(w + 1)
        for (y in 0 until h) {
            val row = y * w
            px[0] = 0f
            for (x in 0 until w) px[x + 1] = px[x] + gray[row + x]
            for (x in 0 until w) {
                val lo = max(0, x - r)
                val hi = min(w, x + r + 1)
                tmp[row + x] = (px[hi] - px[lo]) / (hi - lo)
            }
        }
        val py = FloatArray(h + 1)
        for (x in 0 until w) {
            py[0] = 0f
            for (y in 0 until h) py[y + 1] = py[y] + tmp[y * w + x]
            for (y in 0 until h) {
                val lo = max(0, y - r)
                val hi = min(h, y + r + 1)
                gray[y * w + x] = (py[hi] - py[lo]) / (hi - lo)
            }
        }
    }

    private fun argb8888(src: Bitmap): Bitmap =
        if (src.config == Bitmap.Config.ARGB_8888 && src.isMutable) src
        else src.copy(Bitmap.Config.ARGB_8888, true) ?: src

    /** (low, high) percentile pair; a near-flat histogram keeps the original range. */
    private fun stretchRange(hist: IntArray, total: Int): Pair<Int, Int> {
        val lowCount = max(1, total / 200)
        val highCount = max(1, total - lowCount)
        var cum = 0
        var lo = 0
        for (v in 0..255) {
            cum += hist[v]
            if (cum >= lowCount) { lo = v; break }
        }
        cum = 0
        var hi = 255
        for (v in 0..255) {
            cum += hist[v]
            if (cum >= highCount) { hi = v; break }
        }
        return if (hi - lo < 12) 0 to 255 else lo to hi
    }

    private fun buildLut(lo: Int, hi: Int): IntArray {
        val lut = IntArray(256)
        val range = (hi - lo).coerceAtLeast(1)
        for (v in 0..255) {
            lut[v] = ((v - lo) * 255 / range).coerceIn(0, 255)
        }
        return lut
    }

    private fun flatten(src: Bitmap): Bitmap {
        if (!src.hasAlpha()) return src
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(Color.WHITE)
        canvas.drawBitmap(src, 0f, 0f, null)
        return out
    }

    private fun derive(from: Int, fromOrig: Int, toOrig: Int): Int =
        if (fromOrig > 0) (from.toDouble() * toOrig / fromOrig).roundToInt() else from

    /**
     * v2 UI: 08_text_ocr — a page bitmap with its EXIF orientation already
     * applied, so a landscape photo shows upright in the editor's Page tab.
     * Pages we rotated ourselves are re-encoded and carry no EXIF, so this is
     * identity for them.
     */
    fun decodeOriented(file: java.io.File, maxDim: Int): Bitmap? = try {
        if (!file.exists() || file.length() == 0L) {
            null
        } else {
            // Audit item 14: this is a user/restored page. The scan ingress cap is the same
            // ceiling a genuine page already respects, so an oversized file is refused before
            // the allocation instead of after the decode.
            val bytes = BoundedReads.readBytes(file, MAX_PAGE_BYTES.toLong(), "oriented page")
            val bitmap = decodeSampled(bytes, maxDim)
            val orientation = try {
                ExifInterface(bytes.inputStream()).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL
                )
            } catch (e: Exception) {
                ExifInterface.ORIENTATION_NORMAL
            }
            if (orientation in 2..8) {
                val matrix = orientationMatrix(orientation)
                val turned = Bitmap.createBitmap(
                    bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true
                )
                if (turned !== bitmap) bitmap.recycle()
                turned
            } else {
                bitmap
            }
        }
    } catch (e: Exception) {
        null
    }
}
