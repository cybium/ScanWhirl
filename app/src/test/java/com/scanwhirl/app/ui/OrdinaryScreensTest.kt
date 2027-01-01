package com.scanwhirl.app.ui

import android.app.Activity
import android.app.Application
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Looper
import android.view.View
import android.view.MotionEvent
import com.scanwhirl.app.ui.stamp.SelectionHandle
import com.scanwhirl.app.ui.stamp.StampCanvasView
import android.widget.TextView
import androidx.appcompat.app.AppCompatDelegate
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.store.DocFixtures
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.ui.shell.LibraryScreen
import com.scanwhirl.app.ui.shell.ShellActivity
import com.scanwhirl.app.ui.tools.ToolResultActivity
import com.scanwhirl.app.ui.tools.ToolSetupActivity
import com.scanwhirl.app.util.Prefs
import com.scanwhirl.app.util.PageStamp
import com.scanwhirl.app.util.StatusLine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class OrdinaryScreensTest {
    @Test fun englishLight() = exercise("en", false)
    @Test fun englishDark() = exercise("en", true)
    @Test fun hindiLight() = exercise("hi", false)
    @Test fun hindiDark() = exercise("hi", true)

    private fun exercise(language: String, dark: Boolean) {
        val mode = if (dark) "night" else "notnight"
        val dir = File("build/review/$language-$mode").apply { mkdirs() }
        val app = ApplicationProvider.getApplicationContext<Application>()
        val repo = ScanRepository(app)
        val oldIo = LibraryScreen.ioDispatcher
        val oldMode = AppCompatDelegate.getDefaultNightMode()
        val oldTheme = Prefs.themeMode(app)
        fun capture(a: Activity, name: String, id: Int) {
            val root = a.window.decorView
            val config = a.resources.configuration
            assertEquals(language, config.locales[0].language)
            assertEquals(1f, config.fontScale, 0.01f)
            assertEquals(dark, config.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES)
            val main = shadowOf(Looper.getMainLooper())
            val end = System.nanoTime() + 8_000_000_000L
            do {
                main.idleFor(Duration.ofMillis(50))
                if (a.findViewById<View>(id)?.isShown == true &&
                    (name != "viewer" || a.findViewById<androidx.recyclerview.widget.RecyclerView>(
                        R.id.pageList).adapter?.itemCount == 1)) break
                Thread.sleep(15)
            } while (System.nanoTime() < end)
            main.idleFor(Duration.ofMillis(500))
            root.measure(View.MeasureSpec.makeMeasureSpec(822, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1640, View.MeasureSpec.EXACTLY))
            root.layout(0, 0, 822, 1640)
            main.idleFor(Duration.ofMillis(200))
            root.measure(View.MeasureSpec.makeMeasureSpec(822, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1640, View.MeasureSpec.EXACTLY))
            root.layout(0, 0, 822, 1640)
            if (name == "viewer") {
                assertTrue(a.findViewById<TextView>(R.id.docName).text.isNotEmpty())
                assertEquals(1, a.findViewById<android.view.ViewGroup>(R.id.pageList).childCount)
            }
            val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
            root.draw(Canvas(bitmap))
            File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
            val view = requireNotNull(a.findViewById<View>(id)) { name }
            val bounds = Rect()
            assertTrue(name, view.getGlobalVisibleRect(bounds))
            assertEquals(name, view.height, bounds.height())
            assertEquals(name, view.width, bounds.width())
            File(dir, "bounds.txt").appendText("$name $bounds\n")
        }
        try {
            LibraryScreen.ioDispatcher = Dispatchers.Unconfined
            RuntimeEnvironment.setQualifiers("$language-w411dp-h820dp-$mode-xhdpi")
            RuntimeEnvironment.setFontScale(1f)
            Prefs.setThemeMode(app, if (dark) Prefs.THEME_DARK else Prefs.THEME_LIGHT)
            AppCompatDelegate.setDefaultNightMode(Prefs.nightMode(Prefs.themeMode(app)))
            File(dir, "bounds.txt").writeText("")
            Robolectric.buildActivity(ShellActivity::class.java).setup().use {
                capture(it.get(), "first", R.id.swEmptyImport)
                var cameraRequests = 0
                it.get().scanLauncher.cameraRequestForTest = { cameraRequests++ }
                val scan = it.get().findViewById<View>(R.id.swNavScan)
                assertTrue(scan.isShown && scan.performClick())
                assertEquals(1, cameraRequests)
                assertFalse(org.robolectric.shadows.ShadowDialog.getLatestDialog()?.isShowing == true)
            }
            fun savePaper(title: String, form: Boolean): String {
                val image = Bitmap.createBitmap(420, 600, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(image)
                val pen = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
                canvas.drawColor(if (form) 0xfff8faff.toInt() else 0xfffff9ea.toInt())
                pen.color = if (form) 0xff214678.toInt() else 0xff352c27.toInt()
                if (form) canvas.drawRect(0f, 0f, 420f, 92f, pen)
                pen.textSize = 30f
                if (form) pen.color = android.graphics.Color.WHITE
                canvas.drawText(title, 26f, 60f, pen)
                pen.color = 0xff253345.toInt()
                pen.textSize = 18f
                val lines = if (form && language == "hi") listOf("विषय", "नाम", "छात्र संख्या", "तारीख", "हस्ताक्षर")
                    else if (form) listOf("Course", "Name", "Student ID", "Date", "Signature")
                    else listOf("Item                         Amount", "Paper                        120.00",
                        "Pens                           45.00", "Total                         165.00")
                lines.forEachIndexed { i, line ->
                    val y = 140f + i * 78f
                    canvas.drawText(line, 26f, y, pen)
                    canvas.drawLine(26f, y + 20f, 390f, y + 20f, pen)
                }
                val file = File(app.cacheDir, "review-$form.jpg")
                file.outputStream().use { image.compress(Bitmap.CompressFormat.JPEG, 94, it) }
                image.recycle()
                return runBlocking { repo.saveScan(listOf(android.net.Uri.fromFile(file)), null, title) }.id
            }
            val receiptId = savePaper(if (language == "hi") "किताबों की रसीद" else "Stationery receipt", false)
            val formTitle = if (language == "hi") "परीक्षा पंजीकरण फ़ॉर्म" else "Exam registration"
            val formId = savePaper(formTitle, true)
            Robolectric.buildActivity(ShellActivity::class.java).setup().use {
                capture(it.get(), "library", R.id.swDocName)
                it.get().showTab(ShellActivity.Tab.TOOLS)
                capture(it.get(), "tools", R.id.swToolsSearch)
                it.get().showTab(ShellActivity.Tab.VAULT)
                capture(it.get(), "vault", R.id.swVaultAction)
                it.get().showTab(ShellActivity.Tab.ME)
                capture(it.get(), "me", R.id.swMeSettings)
                it.get().showTab(ShellActivity.Tab.LIBRARY)
                shadowOf(Looper.getMainLooper()).idle()
                var requests = 0
                it.get().scanLauncher.cameraRequestForTest = { requests++ }
                assertTrue(it.get().findViewById<View>(R.id.swNavScan).performClick())
                assertEquals(1, requests)
                assertFalse(org.robolectric.shadows.ShadowDialog.getLatestDialog()?.isShowing == true)
            }
            Robolectric.buildActivity(SettingsActivity::class.java, SettingsActivity.intent(app)).setup().use {
                capture(it.get(), "settings", R.id.rowLanguage)
            }
            val staging = File(app.cacheDir, "journey").apply { mkdirs() }
            File(app.cacheDir, "review-true.jpg").copyTo(File(staging, "p0.jpg"), overwrite = true)
            Robolectric.buildActivity(ScanReviewActivity::class.java,
                ScanReviewActivity.intent(app, staging.path, null, formTitle)).setup().use {
                capture(it.get(), "review", R.id.titleInput)
            }
            Robolectric.buildActivity(DocumentViewerActivity::class.java,
                DocumentViewerActivity.intent(app, formId)).setup().use {
                capture(it.get(), "viewer", R.id.bottomDock)
            }
            Robolectric.buildActivity(com.scanwhirl.app.ui.stamp.StampEditorActivity::class.java,
                com.scanwhirl.app.ui.stamp.StampEditorActivity.intent(app, formId)).setup().use {
                capture(it.get(), "editor", R.id.canvas)
                val screen = it.get()
                screen.editor.add(PageStamp.Mark.Text(
                    text = if (language == "hi") "गणित" else "Mathematics",
                    box = PageStamp.Box(.32f, .195f, .90f, .26f),
                    color = 0xff194596.toInt(), align = PageStamp.TextAlign.LEFT))
                screen.refresh()
                capture(screen, "annotated", R.id.saveCopy)
                val canvas = screen.findViewById<StampCanvasView>(R.id.canvas)
                fun text() = screen.editor.marks().single() as PageStamp.Mark.Text
                fun gesture(key: SelectionHandle, dx: Float, dy: Float, cancel: Boolean = false) {
                    val p = canvas.gripsForTest(0).getValue(key)
                    val start = android.os.SystemClock.uptimeMillis()
                    fun send(action: Int, t: Long, scale: Float) {
                        val event = MotionEvent.obtain(start, start + t, action,
                            p.x + dx * scale, p.y + dy * scale, 0)
                        try { assertTrue(canvas.dispatchTouchEvent(event)) } finally { event.recycle() }
                    }
                    send(MotionEvent.ACTION_DOWN, 0, 0f)
                    if (dx != 0f || dy != 0f) {
                        send(MotionEvent.ACTION_MOVE, 30, .5f)
                        send(MotionEvent.ACTION_MOVE, 60, 1f)
                    }
                    send(if (cancel) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP, 90, 1f)
                }
                val original = text()
                gesture(SelectionHandle.MOVE, -38f, 88f, cancel = true)
                assertEquals(original, text())
                gesture(SelectionHandle.MOVE, -38f, 88f)
                val moved = text()
                assertTrue(moved.box.left < original.box.left && moved.box.top > original.box.top)
                capture(screen, "moved", R.id.canvas)
                gesture(SelectionHandle.BOTTOM_RIGHT, 44f, 38f)
                val enlarged = text()
                assertTrue(enlarged.size > moved.size && enlarged.box.right > moved.box.right)
                capture(screen, "enlarged", R.id.canvas)
                gesture(SelectionHandle.ROTATE, 16f, 62f)
                val rotated = text()
                assertTrue(kotlin.math.abs(rotated.rotation) > 5f)
                capture(screen, "rotated", R.id.canvas)
                gesture(SelectionHandle.DELETE, 0f, 0f)
                assertTrue(screen.editor.isEmpty())
                capture(screen, "removed", R.id.canvas)
                for (prior in listOf(rotated, enlarged, moved, original)) {
                    assertTrue(screen.findViewById<View>(R.id.undo).performClick())
                    assertEquals(prior, text())
                }
                assertTrue(screen.findViewById<View>(R.id.selectionHint).performClick())
                assertNull(screen.editor.selected)
                assertEquals(original, text())
                capture(screen, "placed", R.id.canvas)
            }
            Robolectric.buildActivity(ToolSetupActivity::class.java, ToolSetupActivity.intent(app, "zip")).setup().use {
                capture(it.get(), "zip", R.id.toolSetupDocRow)
                val list = it.get().findViewById<android.view.ViewGroup>(R.id.toolSetupSource)
                val rows = (0 until list.childCount).map { i -> list.getChildAt(i) }
                assertEquals(2, rows.size)
                assertTrue(rows.all { row -> row.id == R.id.toolSetupDocRow })
                assertTrue(rows.last().performClick())
                val action = it.get().findViewById<TextView>(R.id.toolSetupRun)
                assertEquals(it.get().getString(R.string.tl14_zip_create), action.text.toString())
                assertTrue(action.isEnabled)
                assertEquals(it.get().getString(R.string.tl14_zip_selected, 2),
                    it.get().findViewById<TextView>(R.id.toolSetupSection).text.toString())
                capture(it.get(), "zip-selected", R.id.toolSetupRun)
                assertFalse("a PDF stem is available for the archive",
                    it.get().findViewById<View>(R.id.swNameHint).isShown)
            }
            val archive = File(app.cacheDir, "documents/tools/journey/$formTitle.zip")
            archive.parentFile!!.mkdirs()
            com.scanwhirl.app.util.ZipExporter.export(
                listOf(formId, receiptId).map { requireNotNull(repo.getDocument(it)) }, archive)
            java.util.zip.ZipFile(archive).use { assertEquals(2, it.size()) }
            val result = ToolResultActivity.intent(app, "zip", files = listOf(archive), mime = "application/zip",
                outputIdentity = ToolResultActivity.captureOutputIdentityBlocking(app, emptyList(), listOf(archive)))
            Robolectric.buildActivity(ToolResultActivity::class.java, result).setup().use {
                capture(it.get(), "export", R.id.toolResultName)
            }
            // Ask for one byte less than the smallest output of the same saved scan.
            val source = DocFixtures.saved(repo, app, 1, "Receipt 42")
            val before = requireNotNull(repo.getDocument(source)).pdfFile.length()
            val target = runBlocking { repo.compressScanToTarget(source, 1L) }.pdfFile.length() - 1L
            val copy = requireNotNull(runBlocking { repo.compressScanToTargetForResult(source, target) })
            val actual = copy.pdfFile.length()
            File(dir, "compression.txt").writeText("source=$before target=$target output=$actual over=${actual-target}")
            assertEquals(target + 1L, actual)
            assertEquals(StatusLine.formatBytes(target), StatusLine.formatBytes(actual))
            val intent = ToolResultActivity.intent(app, "compress", docIds = listOf(copy.id),
                targetBytes = target, beforeBytes = before, sourceKept = true, compressTargetMissed = true,
                outputIdentity = ToolResultActivity.captureOutputIdentityBlocking(app, listOf(copy.id), emptyList()))
            Robolectric.buildActivity(ToolResultActivity::class.java, intent).setup().use {
                val a = it.get()
                capture(a, "miss", R.id.rsChip)
                val chip = a.findViewById<TextView>(R.id.rsChip)
                assertEquals(a.getString(R.string.rs_exact_one_over, target), chip.text.toString().replace('\u00a0', ' '))
                val summary = a.findViewById<TextView>(R.id.toolResultSummary)
                assertTrue(summary.text.toString().replace('\u00a0', ' ').contains(a.getString(R.string.rs_bytes, actual)))
            }
        } finally {
            LibraryScreen.ioDispatcher = oldIo
            Prefs.setThemeMode(app, oldTheme)
            AppCompatDelegate.setDefaultNightMode(oldMode)
        }
    }
}
