package com.scanwhirl.app.util.pdfengine

import android.graphics.Bitmap
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.graphics.PDXObject
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Collections
import java.util.IdentityHashMap
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * The digital image pass behind [PdfBoxDigitalEngine.compressImages].
 *
 * It only ever replaces reachable image XObjects in the resource dictionaries that
 * name them. Page content streams, fonts, vectors, annotations and the page tree are
 * untouched, so text and vector drawing cannot be rasterised by this pass.
 *
 * Safety rules, in the order they are applied:
 *  - An image that is itself a mask, or that carries any `/SMask`, `/Mask` or `/Matte`,
 *    is left byte-identical. Transparency, stencils and colour-key masks therefore keep
 *    working.
 *  - Only 8-bit `/DeviceRGB` and `/DeviceGray` continuous-tone images with a single
 *    `/DCTDecode` or `/FlateDecode` filter are candidates. Indexed, ICC, CMYK, JPX,
 *    JBIG2, CCITT, raw and multi-filter images are skipped rather than guessed.
 *  - Tiny images are skipped: re-encoding a logo or an icon cannot pay for the new
 *    JPEG header and only adds artefacts.
 *  - The same image object referenced by several pages/forms is encoded ONCE and the
 *    one replacement is put in every resource dictionary that named it, so shared
 *    content stays shared.
 *  - Downsampling is opportunistic: the longest side is capped, never enlarged.
 *
 * Every skip is counted, never silently treated as a successful compression.
 */
internal object PdfImageCompressor {

    data class Stats(val examined: Int, val encoded: Int, val skipped: Int)

    private const val MIN_IMAGE_SIDE = 64
    private const val MIN_IMAGE_BYTES = 8 * 1024
    private const val MAX_FORM_DEPTH = 32

    private class Occurrence(
        val resources: PDResources,
        val name: COSName,
        val image: PDImageXObject
    )

    fun compress(
        doc: PDDocument,
        policy: PdfImageCompressionPolicy,
        caps: DigitalPdfCaps,
        checkCancelled: () -> Unit,
        checkDeadline: () -> Unit
    ): Stats {
        val occurrences = ArrayList<Occurrence>()
        val maskObjects = Collections.newSetFromMap(IdentityHashMap<COSBase, Boolean>())
        val visited = Collections.newSetFromMap(IdentityHashMap<COSDictionary, Boolean>())
        for (page in doc.pages) {
            checkCancelled()
            collect(page.resources, occurrences, maskObjects, visited, checkCancelled, 0)
        }

        val replacements = IdentityHashMap<COSBase, PDImageXObject>()
        var examined = 0
        var encoded = 0
        var skipped = 0
        for (occurrence in occurrences) {
            checkCancelled()
            checkDeadline()
            val key = occurrence.image.cosObject
            val reused = replacements[key]
            if (reused != null) {
                occurrence.resources.put(occurrence.name, reused)
                continue
            }
            examined++
            val replacement = if (isCandidate(occurrence.image, maskObjects, caps)) {
                reencode(doc, occurrence.image, policy, caps)
            } else null
            if (replacement == null) {
                skipped++
            } else {
                replacements[key] = replacement
                occurrence.resources.put(occurrence.name, replacement)
                encoded++
            }
        }
        return Stats(examined, encoded, skipped)
    }

    private fun collect(
        resources: PDResources?,
        out: MutableList<Occurrence>,
        masks: MutableSet<COSBase>,
        visited: MutableSet<COSDictionary>,
        checkCancelled: () -> Unit,
        depth: Int
    ) {
        if (resources == null || depth > MAX_FORM_DEPTH) return
        if (!visited.add(resources.cosObject)) return
        for (name in resources.xObjectNames) {
            checkCancelled()
            val object0: PDXObject = try {
                resources.getXObject(name)
            } catch (_: Exception) {
                continue
            }
            when (object0) {
                is PDImageXObject -> {
                    out += Occurrence(resources, name, object0)
                    val cos = object0.cosObject
                    addMask(cos.getDictionaryObject(COSName.SMASK), masks)
                    addMask(cos.getDictionaryObject(COSName.MASK), masks)
                }
                is PDFormXObject ->
                    collect(object0.resources, out, masks, visited, checkCancelled, depth + 1)
                else -> Unit
            }
        }
    }

    private fun addMask(value: COSBase?, masks: MutableSet<COSBase>) {
        if (value is COSStream) masks += value
    }

    private fun isCandidate(
        image: PDImageXObject,
        masks: Set<COSBase>,
        caps: DigitalPdfCaps
    ): Boolean {
        val cos = image.cosObject
        if (cos.containsKey(COSName.SMASK) || cos.containsKey(COSName.MASK) ||
            cos.containsKey(COSName.getPDFName("Matte"))) return false
        // A /Decode array can invert or remap samples; decoding to a bitmap and writing a
        // plain JPEG would silently drop that mapping.
        if (cos.containsKey(COSName.DECODE)) return false
        if (cos.getBoolean(COSName.getPDFName("ImageMask"), false)) return false
        if (masks.contains(cos)) return false
        if (cos.getInt(COSName.BITS_PER_COMPONENT, 0) != 8) return false
        val width = cos.getInt(COSName.WIDTH, 0)
        val height = cos.getInt(COSName.HEIGHT, 0)
        if (width < MIN_IMAGE_SIDE || height < MIN_IMAGE_SIDE) return false
        if (width.toLong() * height.toLong() > caps.maxImagePixels) return false
        // A full ARGB decode must also fit the bitmap budget; the declaration alone is not enough.
        if (width.toLong() * height.toLong() * 4L > caps.maxImageBitmapBytes) return false
        if (cos.getInt(COSName.LENGTH, 0) < MIN_IMAGE_BYTES) return false
        val filters = filtersOf(cos)
        if (filters.isEmpty()) return false
        if (filters.any { it != COSName.DCT_DECODE && it != COSName.FLATE_DECODE }) return false
        val colorSpace = cos.getDictionaryObject(COSName.COLORSPACE)
        return colorSpace === COSName.DEVICERGB || colorSpace === COSName.DEVICEGRAY
    }

    private fun filtersOf(stream: COSStream): List<COSName> {
        val filter = stream.getDictionaryObject(COSName.FILTER) ?: return emptyList()
        return when (filter) {
            is COSName -> listOf(filter)
            is COSArray -> (0 until filter.size()).mapNotNull {
                filter.getObject(it) as? COSName
            }
            else -> emptyList()
        }
    }

    /**
     * Decodes, optionally downsamples and JPEG-encodes one image. Returns null when the
     * decode is unsupported or the result would not be a valid JPEG; the original image
     * then stays in the document untouched.
     */
    private fun reencode(
        doc: PDDocument,
        image: PDImageXObject,
        policy: PdfImageCompressionPolicy,
        caps: DigitalPdfCaps
    ): PDImageXObject? {
        val decoded: Bitmap = try {
            // getOpaqueImage() is the uncached decode (getImage() returns a SoftReference-
            // cached bitmap that PDFBox may hand to a later renderer; never recycle that).
            image.getOpaqueImage()
        } catch (_: Exception) {
            return null
        } ?: return null
        var scaled: Bitmap? = null
        try {
            if (decoded.hasAlpha()) return null
            val longest = max(decoded.width, decoded.height)
            val target = if (longest > policy.maxImageSide) {
                val scale = policy.maxImageSide.toFloat() / longest
                val width = max(1, (decoded.width * scale).roundToInt())
                val height = max(1, (decoded.height * scale).roundToInt())
                Bitmap.createScaledBitmap(decoded, width, height, true).also { scaled = it }
            } else decoded
            val jpeg = ByteArrayOutputStream()
            if (!target.compress(Bitmap.CompressFormat.JPEG, policy.quality, jpeg)) return null
            val bytes = jpeg.toByteArray()
            if (bytes.isEmpty() || bytes.size.toLong() > caps.maxCompressedImageBytes) return null
            return JPEGFactory.createFromStream(doc, ByteArrayInputStream(bytes))
        } catch (_: Exception) {
            return null
        } finally {
            if (scaled != null && scaled !== decoded) scaled.recycle()
            decoded.recycle()
        }
    }
}
