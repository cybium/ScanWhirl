package com.scanwhirl.app.icons

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.graphics.RectF
import androidx.annotation.DrawableRes
import androidx.core.content.ContextCompat
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.ui.kit.ProoflineFrame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ProoflineAssetTest {

    @Test
    fun `task glyphs share the viewport, ink and stroke contract`() {
        val folder = findDrawableSource()
        val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        val files = folder.listFiles { file -> file.name.startsWith("ic_proofline_") }.orEmpty()
        assertEquals("This is the exact public glyph family", icons.keys, files.map { it.nameWithoutExtension }.toSet())

        val signatures = mutableSetOf<List<String>>()
        files.forEach { file ->
            val xml = factory.newDocumentBuilder().parse(file)
            val vector = xml.documentElement
            assertEquals(file.name, "vector", vector.tagName)
            for (dimension in listOf("width", "height")) {
                assertEquals(file.name, "24dp", vector.getAttributeNS(ANDROID_NS, dimension))
            }
            for (dimension in listOf("viewportWidth", "viewportHeight")) {
                assertEquals(file.name, "24", vector.getAttributeNS(ANDROID_NS, dimension))
            }
            assertEquals(file.name, 0, vector.getElementsByTagName("group").length)
            val paths = vector.getElementsByTagName("path")
            assertEquals(file.name, if (file.nameWithoutExtension == "ic_proofline_hide") 2 else 1, paths.length)
            val data = (0 until paths.length).map { index ->
                val path = paths.item(index) as org.w3c.dom.Element
                val geometry = path.getAttributeNS(ANDROID_NS, "pathData")
                assertTrue(file.name, geometry.isNotBlank())
                if (index == 0) {
                    assertEquals(file.name, "#00000000", path.getAttributeNS(ANDROID_NS, "fillColor"))
                    assertEquals(file.name, "#FFFFFFFF", path.getAttributeNS(ANDROID_NS, "strokeColor"))
                    assertEquals(file.name, "1.8", path.getAttributeNS(ANDROID_NS, "strokeWidth"))
                    assertEquals(file.name, "round", path.getAttributeNS(ANDROID_NS, "strokeLineCap"))
                    assertEquals(file.name, "round", path.getAttributeNS(ANDROID_NS, "strokeLineJoin"))
                } else {
                    // Redaction is intentionally opaque. All other glyphs use stroke only.
                    assertEquals(file.name, "#FFFFFFFF", path.getAttributeNS(ANDROID_NS, "fillColor"))
                    assertFalse(file.name, path.hasAttributeNS(ANDROID_NS, "strokeColor"))
                }
                geometry
            }
            assertTrue("${file.name}: reuses another task outline", signatures.add(data))
        }
    }

    @Test
    fun `every symbol renders with clearance and distinct intent at task size`() {
        val masks = mutableListOf<List<Boolean>>()
        icons.forEach { (name, res) ->
            for (size in listOf(20, 24)) {
                val raster = raster(res, size)
                val mask = pixels(raster).map { Color.alpha(it) > 32 }
                assertTrue("$name at $size px is visible", mask.count { it } >= size * 2)
                assertTrue("$name at $size px is not cropped", (0 until size).none { p ->
                    mask[p] || mask[(size - 1) * size + p] || mask[p * size] || mask[p * size + size - 1]
                })
                if (size == 20) masks += mask
                raster.recycle()
            }
        }

        // Not merely distinct XML: no two outlines may collapse to the same small silhouette.
        for (first in masks.indices) {
            for (second in first + 1 until masks.size) {
                val delta = masks[first].zip(masks[second]).count { (a, b) -> a != b }
                assertTrue("${icons.keys.elementAt(first)} vs ${icons.keys.elementAt(second)} differs by $delta px", delta >= 12)
            }
        }
    }

    @Test
    fun `empty art keeps its tonal layers and a clear outside margin`() {
        val art = raster(R.drawable.ill_proofline_scan_aperture, 112)
        val opacity = pixels(art).map(Color::alpha)
        assertTrue(opacity.count { it >= 190 } >= 50)
        assertTrue(opacity.count { it in 20..180 } >= 100)
        assertTrue((0 until 112).none { i ->
            opacity[i] > 0 || opacity[111 * 112 + i] > 0 ||
                opacity[i * 112] > 0 || opacity[i * 112 + 111] > 0
        })
        art.recycle()
    }

    @Test
    fun `registration accent never paints document pixels or an edge to edge viewport`() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val side = 260
        val art = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(art)
        val viewport = RectF(0f, 0f, side.toFloat(), side.toFloat())
        val paper = RectF(54f, 54f, 206f, 206f)
        val frame = ProoflineFrame(context, Color.BLUE)
        frame.draw(canvas, paper, viewport)
        val all = pixels(art)
        assertTrue(all.any { Color.alpha(it) > 0 })
        val inkHits = all.indices.filter { i -> Color.alpha(all[i]) > 0 }
        val page = Rect(54, 54, 206, 206)
        assertTrue("Paint must stay completely outside the document", inkHits.none { i ->
            page.contains(i % side, i / side)
        })
        art.eraseColor(Color.TRANSPARENT)
        frame.draw(canvas, RectF(0f, 54f, 206f, 206f), viewport)
        assertTrue("An edge-to-edge paper must stay unadorned", pixels(art).all { Color.alpha(it) == 0 })
        art.recycle()
    }

    private fun raster(@DrawableRes id: Int, size: Int): Bitmap {
        val context: Context = ApplicationProvider.getApplicationContext()
        val drawable = requireNotNull(ContextCompat.getDrawable(context, id)).mutate()
        drawable.setTint(Color.BLUE)
        drawable.setBounds(0, 0, size, size)
        return Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).also { drawable.draw(Canvas(it)) }
    }

    private fun pixels(bitmap: Bitmap): IntArray = IntArray(bitmap.width * bitmap.height).also {
        bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
    }

    private fun findDrawableSource(): File {
        var base = File(System.getProperty("user.dir") ?: ".")
        repeat(10) {
            listOf(File(base, "src/main/res/drawable"), File(base, "app/src/main/res/drawable"))
                .firstOrNull(File::isDirectory)?.let { return it }
            base = base.parentFile ?: error("Cannot locate app drawable resources")
        }
        error("Cannot locate app drawable resources")
    }

    private companion object {
        private const val ANDROID_NS = "http://schemas.android.com/apk/res/android"
        private val icons = linkedMapOf(
            "ic_proofline_scan" to R.drawable.ic_proofline_scan,
            "ic_proofline_library" to R.drawable.ic_proofline_library,
            "ic_proofline_tools" to R.drawable.ic_proofline_tools,
            "ic_proofline_import" to R.drawable.ic_proofline_import,
            "ic_proofline_crop" to R.drawable.ic_proofline_crop,
            "ic_proofline_arrange" to R.drawable.ic_proofline_arrange,
            "ic_proofline_add" to R.drawable.ic_proofline_add,
            "ic_proofline_replace" to R.drawable.ic_proofline_replace,
            "ic_proofline_compare" to R.drawable.ic_proofline_compare,
            "ic_proofline_inspect" to R.drawable.ic_proofline_inspect,
            "ic_proofline_size" to R.drawable.ic_proofline_size,
            "ic_proofline_split" to R.drawable.ic_proofline_split,
            "ic_proofline_merge" to R.drawable.ic_proofline_merge,
            "ic_proofline_protect" to R.drawable.ic_proofline_protect,
            "ic_proofline_hide" to R.drawable.ic_proofline_hide,
            "ic_proofline_vault" to R.drawable.ic_proofline_vault
        )
    }
}
