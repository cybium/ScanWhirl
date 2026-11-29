package com.scanwhirl.app.ui.kit

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.view.View
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import java.io.File
import java.io.FileOutputStream

/**
 * The kit's render matrix: one component screen across 320/360dp, font 1.0/2.0, light/dark and
 * Hindi. Every render is laid out at the variant's exact width, drawn to a PNG under
 * `build/test-results/testDebugUnitTest/kit-renders/` (uploaded by the gate's artifact glob) and
 * checked by [KitUiInvariants]. No device or emulator is involved.
 */
object KitRenderMatrix {

    const val HEIGHT_DP = 800

    data class Variant(
        val widthDp: Int,
        val fontScale: Float,
        val dark: Boolean,
        val hindi: Boolean = false
    ) {
        val name: String
            get() = buildString {
                append(widthDp).append("dp-")
                append(if (fontScale >= 1.5f) "font200" else "font100")
                append(if (dark) "-dark" else "-light")
                if (hindi) append("-hi")
            }

        val qualifiers: String
            get() = (if (hindi) "hi-rIN" else "en-rUS") +
                "-w${widthDp}dp-h${HEIGHT_DP}dp-" +
                (if (dark) "night" else "notnight") + "-xhdpi"
    }

    val STANDARD: List<Variant> = buildList {
        for (width in listOf(320, 360)) {
            for (font in listOf(1f, 2f)) {
                for (dark in listOf(false, true)) add(Variant(width, font, dark))
            }
        }
        for (width in listOf(320, 360)) {
            for (font in listOf(1f, 2f)) add(Variant(width, font, false, hindi = true))
        }
    }

    data class Outcome(val variant: Variant, val file: File, val report: KitUiInvariants.Report)

    fun render(
        screen: String,
        variants: List<Variant> = STANDARD,
        heightDp: Int = HEIGHT_DP,
        content: (Activity) -> View,
        options: (Activity, View) -> KitUiInvariants.Options
    ): List<Outcome> {
        val out = mutableListOf<Outcome>()
        try {
            for (variant in variants) {
                RuntimeEnvironment.setQualifiers(variant.qualifiers)
                RuntimeEnvironment.setFontScale(variant.fontScale)
                val controller: ActivityController<Activity> =
                    Robolectric.buildActivity(Activity::class.java).setup()
                try {
                    val activity = controller.get()
                    val root = content(activity)
                    activity.setContentView(root)
                    root.background = root.background ?: androidx.core.content.ContextCompat.getDrawable(
                        activity, R.color.tok_bg
                    )
                    idle()
                    layout(root, variant, activity, heightDp)
                    val bitmap = draw(root)
                    val file = save(screen, variant, bitmap)
                    val report = KitUiInvariants.check(
                        root, bitmap, variant.name, options(activity, root)
                    )
                    out += Outcome(variant, file, report)
                    root.background = null
                } finally {
                    controller.destroy()
                }
            }
        } finally {
            RuntimeEnvironment.setFontScale(1f)
            RuntimeEnvironment.setQualifiers("en-rUS-w360dp-h800dp-notnight-xhdpi")
        }
        if (System.getenv("CI") != null) publishContactSheet(screen, out)
        return out
    }

    /**
     * CI evidence: one contact sheet per component (all 12 variants) printed into the JUnit XML,
     * because the lane gate's artifact glob does not carry the individual PNGs. The sheet is also
     * written under `gate-result/` for runners that publish that tree.
     */
    private fun publishContactSheet(screen: String, outcomes: List<Outcome>) {
        if (outcomes.isEmpty()) return
        val thumbW = 160
        val pad = 8
        val cols = 6
        val rows = (outcomes.size + cols - 1) / cols
        val cellH = outcomes.maxOf { outcome ->
            val bmp = android.graphics.BitmapFactory.decodeFile(outcome.file.path) ?: return@maxOf 1
            (thumbW.toFloat() * bmp.height / bmp.width).toInt().also { bmp.recycle() }
        }
        val sheet = Bitmap.createBitmap(
            cols * (thumbW + pad) + pad,
            rows * (cellH + pad) + pad,
            Bitmap.Config.ARGB_8888
        )
        val canvas = Canvas(sheet)
        canvas.drawColor(Color.WHITE)
        outcomes.forEachIndexed { index, outcome ->
            val bmp = android.graphics.BitmapFactory.decodeFile(outcome.file.path) ?: return@forEachIndexed
            val scaled = Bitmap.createScaledBitmap(bmp, thumbW, cellH, true)
            val x = pad + (index % cols) * (thumbW + pad)
            val y = pad + (index / cols) * (cellH + pad)
            canvas.drawBitmap(scaled, x.toFloat(), y.toFloat(), null)
            bmp.recycle()
            if (scaled !== bmp) scaled.recycle()
        }
        val dir = File("gate-result/kit-renders-sheets").apply { mkdirs() }
        val file = File(dir, "$screen.png")
        FileOutputStream(file).use { sheet.compress(Bitmap.CompressFormat.PNG, 90, it) }
        val bytes = java.io.ByteArrayOutputStream()
        sheet.compress(Bitmap.CompressFormat.PNG, 90, bytes)
        sheet.recycle()
        val b64 = android.util.Base64.encodeToString(bytes.toByteArray(), android.util.Base64.NO_WRAP)
        println("KIT_SHEET_BEGIN $screen ${outcomes.joinToString(",") { it.variant.name }}")
        b64.chunked(200).forEach { println("KIT_SHEET $it") }
        println("KIT_SHEET_END $screen")
    }

    fun idle() {
        shadowOf(Looper.getMainLooper()).idle()
    }

    fun layout(root: View, variant: Variant, activity: Activity, heightDp: Int = HEIGHT_DP) {
        val density = activity.resources.displayMetrics.density
        val w = (variant.widthDp * density).toInt()
        val h = (heightDp * density).toInt()
        root.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)
        )
        root.layout(0, 0, w, h)
        idle()
    }

    private fun draw(root: View): Bitmap {
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(
            androidx.core.content.ContextCompat.getColor(
                ApplicationProvider.getApplicationContext(), R.color.tok_bg
            )
        )
        root.draw(canvas)
        return bitmap
    }

    private fun save(screen: String, variant: Variant, bitmap: Bitmap): File {
        // The Gradle test task's working directory differs between the local mirror and CI;
        // write to both candidate roots so the gate's `app/build/test-results/**` glob always
        // publishes the PNG evidence.
        val gradleRoots = listOf(
            File("build/test-results/testDebugUnitTest/kit-renders/$screen"),
            File("app/build/test-results/testDebugUnitTest/kit-renders/$screen")
        )
        val roots = if (System.getenv("CI") == null) {
            gradleRoots
        } else {
            // The lane gate publishes `gate-result/**`; keep the PNG evidence downloadable even
            // when the runner's test task uses a different working directory.
            gradleRoots + File("gate-result/kit-renders/$screen")
        }
        var first: File? = null
        for (dir in roots) {
            dir.mkdirs()
            val file = File(dir, "${variant.name}.png")
            FileOutputStream(file).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            if (first == null) first = file
        }
        return first ?: error("no render root")
    }
}
