package com.scanwhirl.app.proof

import android.app.Activity
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.ScrollView
import androidx.appcompat.app.AppCompatDelegate
import androidx.test.platform.app.InstrumentationRegistry
import com.scanwhirl.app.R
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.ui.DocumentViewerActivity
import com.scanwhirl.app.ui.PageViewerActivity
import com.scanwhirl.app.ui.shell.ShellActivity
import com.scanwhirl.app.ui.tools.ToolResultActivity
import com.scanwhirl.app.util.AppLanguage
import com.scanwhirl.app.util.Prefs
import com.scanwhirl.app.util.TextSizePrefs
import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.io.File
import java.util.Locale
import kotlin.math.ceil

/** CI-only probe; never include in production sources, and never run against personal documents. */
class AstraPerformance {
    private val runner = InstrumentationRegistry.getInstrumentation()
    private val ctx = runner.targetContext
    private val args = InstrumentationRegistry.getArguments()
    private val out = File(ctx.cacheDir, "astra-performance")
    private val data = mutableListOf<Sample>()
    private val failures = mutableListOf<String>()

    private data class Sample(val stage: String, val repetition: Int, val ms: Double, val ok: Boolean)

    private fun main(block: () -> Unit) = runner.runOnMainSync { block() }
    private fun fmt(ms: Double) = String.format(Locale.US, "%.3f", ms)
    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(runner.uiAutomation.executeShellCommand(command))
            .bufferedReader().use { it.readText() }
    private fun record(stage: String, rep: Int, start: Long, ok: Boolean) {
        val sample = Sample(stage, rep, (System.nanoTime() - start) / 1_000_000.0, ok)
        data += sample
        File(out, "samples.csv").appendText(listOf(stage, rep.toString(), fmt(sample.ms),
            if (ok) "OBSERVED" else "TIMEOUT_OR_ERROR").joinToString(",") + "\n")
        if (!ok) failures += stage + "#" + rep
    }

    private fun ready(condition: () -> Boolean): Boolean {
        // Bounded 40ms observation interval; app thread is never blocked waiting on itself.
        // The observed time includes probe/scheduler overhead, not actual presentation time.
        val until = SystemClock.uptimeMillis() + 10_000
        do {
            var done = false
            main { done = condition() }
            if (done) return true
            SystemClock.sleep(40)
        } while (SystemClock.uptimeMillis() < until)
        return false
    }

    private fun visible(view: View?): Boolean {
        if (view == null || !view.isShown || !view.isLaidOut || view.width <= 0 || view.height <= 0) return false
        val r = Rect()
        return view.getGlobalVisibleRect(r) && r.width() > 0 && r.height() > 0
    }

    private fun bitmap(root: View, id: Int): Boolean {
        if (root.id == id && root is ImageView && visible(root) && root.drawable is BitmapDrawable) return true
        return root is ViewGroup && (0 until root.childCount).any { bitmap(root.getChildAt(it), id) }
    }

    private fun libraryReady(a: Activity): Boolean =
        visible(a.findViewById<View>(R.id.swDocList)) &&
            bitmap(a.window.decorView, R.id.swDocThumb) && tabSettled(a)

    private fun tabSettled(a: Activity): Boolean {
        val host = a.findViewById<View>(R.id.swTabContent) ?: return false
        return host.alpha == 1f && host.scaleX == 1f && host.scaleY == 1f &&
            host.getTag(R.id.swTabTransition) == null
    }

    private fun close(a: Activity?) {
        if (a != null) main { if (!a.isDestroyed && !a.isFinishing) a.finish() }
        SystemClock.sleep(220)
    }

    private fun launch(stage: String, rep: Int, intent: Intent, condition: (Activity) -> Boolean): Activity? {
        var a: Activity? = null
        val start = System.nanoTime()
        try {
            a = runner.startActivitySync(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            val current = requireNotNull(a)
            record(stage, rep, start, ready { !current.isDestroyed && condition(current) })
            return current
        } catch (e: Exception) {
            record(stage, rep, start, false)
            File(out, "errors.txt").appendText(stage + "#" + rep + " " + e.javaClass.simpleName + "\n")
            close(a)
            return null
        }
    }

    private fun tap(stage: String, rep: Int, a: Activity, id: Int, condition: () -> Boolean) {
        val start = System.nanoTime()
        try {
            var clicked = false
            main {
                val control = a.findViewById<View>(id)
                clicked = control != null && visible(control) && control.isEnabled && control.performClick()
            }
            record(stage, rep, start, clicked && ready(condition))
        } catch (e: Exception) {
            record(stage, rep, start, false)
            File(out, "errors.txt").appendText(stage + "#" + rep + " " + e.javaClass.simpleName + "\n")
        }
    }

    private fun syntheticPage(index: Int): File {
        val file = File(out, "fixture-page-" + index + ".jpg")
        val bm = Bitmap.createBitmap(640, 880, Bitmap.Config.ARGB_8888)
        try {
            val c = Canvas(bm)
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            c.drawColor(Color.rgb(248, 246, 238))
            p.color = Color.rgb(168, 181, 177)
            p.strokeWidth = 1f
            for (y in 64..840 step 28) c.drawLine(20f, y.toFloat(), 620f, y.toFloat(), p)
            p.color = Color.rgb(30, 45, 70)
            p.textSize = 26f
            c.drawText("Synthetic notebook " + index, 32f, 62f, p)
            p.textSize = 18f
            for (i in 0 until 24) {
                val y = (98 + i * 28).toFloat()
                c.drawText("Eq. " + i + ": x + " + (index + i) + " = " + (i * 2 + index), 38f, y, p)
            }
            file.outputStream().use { check(bm.compress(Bitmap.CompressFormat.JPEG, 90, it)) }
        } finally {
            bm.recycle()
        }
        return file
    }

    private fun summary() {
        val csv = File(out, "quantiles.csv")
        csv.writeText("stage,attempted,observed,p50_ms_nearest_rank,p90_ms_nearest_rank,max_ms\n")
        for ((stage, rows) in data.groupBy { it.stage }) {
            val ok = rows.filter { it.ok }.map { it.ms }.sorted()
            fun q(p: Double): String = if (ok.isEmpty()) "" else fmt(ok[(ceil(p * ok.size).toInt() - 1).coerceIn(0, ok.lastIndex)])
            csv.appendText(listOf(stage, rows.size.toString(), ok.size.toString(), q(.5), q(.9),
                ok.lastOrNull()?.let { fmt(it) }.orEmpty()).joinToString(",") + "\n")
        }
    }

    @Test fun run() {
        // Use only an explicitly authorized fresh CI emulator. Never clear or overwrite data here.
        check(args.getString("perfOptIn") == "scanwhirl-synthetic-only")
        val sha = requireNotNull(args.getString("appSha"))
        check(sha.matches(Regex("[0-9a-f]{40}")))
        check(ctx.packageName == "com.scanwhirl.app")
        check(ctx.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
        check(shell("getprop ro.kernel.qemu").trim() == "1" ||
            Build.HARDWARE.contains("ranchu", ignoreCase = true) ||
            Build.HARDWARE.contains("goldfish", ignoreCase = true)) { "Not an emulator" }
        val repo = ScanRepository(ctx)
        check(repo.listDocuments(includeVaulted = true).isEmpty() && repo.listTrash().isEmpty()) {
            "Expected a fresh synthetic-only database, refusing to run"
        }
        check(!out.exists()) { "Fresh run required; no previous evidence will be removed" }
        check(out.mkdirs())
        File(out, "samples.csv").writeText("stage,repetition,elapsed_observed_ms,status\n")
        File(out, "metadata.txt").writeText(
            "app_sha=" + sha + "\napi=" + Build.VERSION.SDK_INT + "\nfingerprint=" + Build.FINGERPRINT +
            "\nabi=" + Build.SUPPORTED_ABIS.joinToString(",") + "\n" +
            "display=" + shell("wm size").trim().replace("\n", ";") + "\n" +
            "density=" + shell("wm density").trim().replace("\n", ";") + "\n" +
            "system_scale=" + shell("settings get system font_scale").trim() + "\n" +
            "locale=en; theme=light; synthetic docs=8 x two 640x880 JPEG pages, same inputs per document\n" +
            "five repeats per warm UI stage; first populated launch separate; 40ms readiness observation interval\n" +
            "receipt=already saved synthetic PDF shown through merge result activity, NOT merge compute\n" +
            "frame stats=warm populated tab loop, performClick and semantic settle, not equivalent to old cold/offline empty UIAutomator loop\n" +
            "debug hosted emulator; no real-device predictions; actual elapsed includes instrumentation overhead\n"
        )
        main {
            Prefs.setThemeMode(ctx, Prefs.THEME_LIGHT)
            Prefs.setAutoCopyToDocuments(ctx, false)
            Prefs.setMakeSearchable(ctx, false)
            TextSizePrefs.setMode(ctx, TextSizePrefs.MODE_DEFAULT)
            AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_NO)
            AppLanguage.apply(ctx, "en")
        }
        try {
            val pages = (1..2).map { syntheticPage(it) }
            val ids = (1..8).map { index ->
                val start = System.nanoTime()
                val doc = runBlocking { repo.saveScan(pages.map { Uri.fromFile(it) }, null, "Synthetic perf " + index) }
                check(doc.pageCount == 2)
                record("save_two_page_pdf", index, start, true)
                doc.id
            }
            check(repo.listDocuments().size == 8)
            File(out, "metadata.txt").appendText("input_bytes=" + pages.joinToString(",") { it.length().toString() } + "\n")
            var home = launch("first_populated_home", 1, ShellActivity.intent(ctx), ::libraryReady)
            home?.let { a ->
                val conf = a.resources.configuration
                File(out, "metadata.txt").appendText(
                    "actual_font_scale=" + conf.fontScale + "\nactual_width_dp=" + conf.screenWidthDp +
                    "\nactual_height_dp=" + conf.screenHeightDp + "\nactual_locale=" + conf.locales[0].language +
                    "\nactual_night=" + (conf.uiMode and 48) + "\n")
                check(conf.fontScale == 1.0f && conf.locales[0].language == "en" && (conf.uiMode and 48) == 16)
            }
            close(home)
            for (rep in 1..5) {
                home = launch("warm_home_thumbnail", rep, ShellActivity.intent(ctx), ::libraryReady)
                if (rep != 5) close(home)
            }
            val a = requireNotNull(home) { "Could not establish populated Library" }
            check(ready { libraryReady(a) })
            shell("dumpsys gfxinfo " + ctx.packageName + " reset")
            for (rep in 1..5) {
                tap("library_to_tools", rep, a, R.id.swNavTools) {
                    visible(a.findViewById<View>(R.id.swToolsSearch)) && tabSettled(a)
                }
                tap("tools_to_library", rep, a, R.id.swNavLibrary) { libraryReady(a) }
            }
            File(out, "warm-tab-frames.txt").writeText(shell("dumpsys gfxinfo " + ctx.packageName + " framestats"))
            File(out, "library-meminfo.txt").writeText(shell("dumpsys meminfo " + ctx.packageName))
            val host = a.findViewById<ViewGroup>(R.id.swTabContent)
            val scroll = host.getChildAt(0) as? ScrollView
            if (scroll != null) {
                for (rep in 1..5) {
                    var end = 0
                    main {
                        scroll.scrollTo(0, 0)
                        end = (scroll.getChildAt(0).height - scroll.height).coerceAtLeast(0)
                    }
                    SystemClock.sleep(80)
                    val start = System.nanoTime()
                    main { if (end > 0) scroll.smoothScrollTo(0, end) }
                    record("library_smooth_to_end", rep, start, end > 0 && ready { scroll.scrollY >= end - 3 })
                }
            } else {
                // Report a changed scroll implementation as unsupported by this fixture, not a zero.
                File(out, "errors.txt").appendText("library_smooth_to_end unsupported ScrollView\n")
                failures += "library_smooth_to_end#unsupported"
            }
            close(a)
            for (rep in 1..5) {
                close(launch("document_grid_thumb", rep, DocumentViewerActivity.intent(ctx, ids[0])) { v ->
                    bitmap(v.window.decorView, R.id.pageThumb)
                })
                close(launch("page_editor_image", rep, PageViewerActivity.intent(ctx, ids[0], 0)) { v ->
                    bitmap(v.window.decorView, R.id.pageImage)
                })
                close(launch("saved_receipt_preview", rep, ToolResultActivity.intent(ctx, "merge", listOf(ids[0]))) { v ->
                    bitmap(v.window.decorView, R.id.toolResultPreview)
                })
            }
            File(out, "after-journeys-meminfo.txt").writeText(shell("dumpsys meminfo " + ctx.packageName))
        } finally {
            summary()
            File(out, "metadata.txt").appendText("failures=" + failures.joinToString(",") + "\n")
            File(out, "metadata.txt").appendText("PROBE_FINISHED\n")
        }
        check(failures.isEmpty()) { "Incomplete performance observations: " + failures }
    }
}
