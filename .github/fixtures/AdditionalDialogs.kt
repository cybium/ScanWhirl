package com.scanwhirl.app.proof

import android.app.Activity
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.net.Uri
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inspector.WindowInspector
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.widget.NestedScrollView
import androidx.test.platform.app.InstrumentationRegistry
import com.scanwhirl.app.R
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.ui.OcrEditorActivity
import com.scanwhirl.app.ui.PdfViewerActivity
import com.scanwhirl.app.ui.shell.ShellActivity
import com.scanwhirl.app.ui.stamp.StampCanvasView
import com.scanwhirl.app.ui.stamp.StampEditorActivity
import com.scanwhirl.app.ui.tools.BatchActivity
import com.scanwhirl.app.util.AppLanguage
import com.scanwhirl.app.util.PageStamp
import com.scanwhirl.app.util.Prefs
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Test

/** Test-only fixture for the additional-dialog matrix, on a clean API 32 emulator. */
class AdditionalDialogs {
    private val runner = InstrumentationRegistry.getInstrumentation()
    private val context = runner.targetContext
    private val args = InstrumentationRegistry.getArguments()
    private val language = requireNotNull(args.getString("lang"))
    private val mode = requireNotNull(args.getString("mode"))
    private val requestedScale = requireNotNull(args.getString("requestedScale"))
    private val output = File(context.cacheDir, "additional-dialogs").apply { mkdirs() }
    private val report = File(output, "report.txt")
    private val failures = mutableListOf<String>()

    @Test
    fun inspect() {
        report.writeText("PROFILE $language $mode requestedScale=$requestedScale\n")
        onMain {
            Prefs.setThemeMode(context, mode)
            AppCompatDelegate.setDefaultNightMode(
                if (mode == "light") AppCompatDelegate.MODE_NIGHT_NO else AppCompatDelegate.MODE_NIGHT_YES
            )
            AppLanguage.apply(context, language)
        }
        val repository = ScanRepository(context)
        val pages = (1..3).map(::samplePage)
        val doc = runBlocking {
            repository.saveScan(pages, null, "Field notes 2026").also {
                repository.saveScan(pages.take(1), null, "Long document name for checking labels and navigation")
            }
        }
        repository.updateOcrPage(doc.id, doc.pageFiles.first().name, "Field notes 01\nSynthetic sample for visual review")
        val library = ShellActivity.intent(context)
        val reader = PdfViewerActivity.intent(context, doc.id, doc.name)
        val ocr = Intent(context, OcrEditorActivity::class.java).putExtra(OcrEditorActivity.EXTRA_DOC_ID, doc.id)
        val stamp = StampEditorActivity.intent(context, doc.id)

        dialog("swSort", library, R.id.swSort, R.string.sort_title)
        dialog("swQuickEdit", library, R.id.swQuickEdit, R.string.cb_quick_editor_title)
        dialog("swAllFolders", library, R.id.swAllFolders, R.string.folder_all_folders, R.id.swNewFolder)
        scenario("newFolder", library) { activity ->
            click(activity, R.id.swAllFolders)
            capture("foldersBeforeCreate", activity) { sheet(activity.getString(R.string.folder_all_folders), R.id.swNewFolder) }
            clickInWindow(R.id.swNewFolder, { sheet(activity.getString(R.string.folder_all_folders)) })
            capture("newFolder", activity) { sheet(activity.getString(R.string.folder_new), R.id.swSheetInput) }
        }
        scenario("selectionMore", library) { activity ->
            val row = waitFor("populated document list") {
                activity.findViewById<ViewGroup>(R.id.swDocList)?.getChildAt(0)?.takeIf(::visible)
            }
            onMain { check(row.performLongClick()) { "Document row rejected long-click" } }
            capture("selection", activity) { activityWindow(activity, R.id.cbSelMore) }
            click(activity, R.id.cbSelMore)
            capture("selectionMore", activity) { sheet(activity.getString(R.string.cb_more_actions)) }
        }
        scenario("searchNoResults", library) { activity ->
            waitFor("search input") { activity.findViewById<EditText>(R.id.swHomeSearch)?.takeIf(::visible) }
            val query = "NoMatchingDoc43"
            onMain { activity.findViewById<EditText>(R.id.swHomeSearch).setText(query) }
            capture("searchNoResults", activity) {
                val root = activityWindow(activity, R.id.swNoMatches)
                val result = root?.findViewById<TextView>(R.id.swNoMatches)
                root?.takeIf { result?.text?.toString() == activity.getString(R.string.home_no_match_for, query) }
            }
        }

        scenario("pdfPageIndicator", reader) { activity ->
            // The dock is bound after the document loads; the indicator exists before that.
            waitFor("initialized PDF reader") { activityWindow(activity, R.id.readerDockPages) }
            click(activity, R.id.pdfPageIndicator)
            capture("pdfPageIndicator", activity) { sheet(activity.getString(R.string.ux130_l4_go_to_page), R.id.swSheetInput) }
        }
        scenario("readerDockMore", reader) { activity ->
            click(activity, R.id.readerDockMore)
            capture("readerDockMore", activity) { sheet(doc.name, R.id.swSheetPrimary) }
        }
        scenario("readerDockPages", reader) { activity ->
            waitFor("reader with the page deck closed") {
                activityWindow(activity, R.id.readerDockPages)?.takeUnless {
                    it.findViewById<View>(R.id.readerStrip).isShown
                }
            }
            click(activity, R.id.readerDockPages)
            capture("readerDockPages", activity) {
                val root = activityWindow(activity, R.id.readerStrip)
                val tiles = root?.findViewById<ViewGroup>(R.id.readerStripPages)
                root?.takeIf {
                    tiles != null && tiles.childCount == pages.size && pages.indices.all { index ->
                        val tile = tiles.getChildAt(index) as? ImageView
                        tile != null && visible(tile) && tile.drawable != null && tile.isSelected == (index == 0)
                    }
                }
            }
        }

        dialog("ocrLangChip", ocr, R.id.ocrLangChip, R.string.ocr_lang_title)
        dialog("btnTidyText", ocr, R.id.btnTidyText, R.string.ocr_tidy_text)
        dialog("btnSave", ocr, R.id.btnSave, R.string.ed14_save_text_title, R.id.swSheetPrimary)
        scenario("unsavedConfirm", ocr) { activity ->
            click(activity, R.id.btnEditText)
            capture("unsavedEditor", activity) { activityWindow(activity, R.id.editText) }
            onMain { activity.findViewById<EditText>(R.id.editText).append(" changed") }
            val imeVisible = {
                activity.window.decorView.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true
            }
            if (onMain(imeVisible)) {
                runner.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                waitFor("IME dismissed") { Unit.takeUnless { imeVisible() } }
            }
            runner.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            capture("unsavedConfirm", activity) { sheet(activity.getString(R.string.ocr_unsaved_title), R.id.swSheetPrimary) }
        }

        dialog("toolMore", stamp, R.id.toolMore, R.string.j34_more)
        dialog("toolText", stamp, R.id.toolText, R.string.stamp_text_title, R.id.stampTextInput)
        dialog("toolStamp", stamp, R.id.toolStamp, R.string.stamp_badge_title)
        dialog("toolWatermark", stamp, R.id.toolWatermark, R.string.stamp_watermark_title, R.id.stampTextInput)
        dialog("toolDate", stamp, R.id.toolDate, R.string.j34_date, R.id.stampTextInput)
        dialog("toolSuggest", stamp, R.id.toolSuggest, R.string.find_title)
        dialog("toolSignature", stamp, R.id.toolSignature, R.string.stamp_signature_sheet_title, R.id.stampSignaturePad)
        scenario("toolPageNumbers", stamp) { activity ->
            val canvas = waitFor("stamp canvas before placement") {
                activity.findViewById<StampCanvasView>(R.id.canvas)?.takeIf(::visible)
            }
            onMain { check(canvas.marks.none { it is PageStamp.Mark.PageNumber }) }
            click(activity, R.id.toolPageNumbers)
            capture("toolPageNumbers", activity) {
                activityWindow(activity, R.id.canvas)?.takeIf {
                    canvas.marks.count { it is PageStamp.Mark.PageNumber } == 1 &&
                        it.findViewById<View>(R.id.undo).isEnabled
                }
            }
        }

        batch("batchActionCompress", R.id.batchActionCompress, R.string.tool_compress, R.id.batchLevelBest)
        batch("batchActionImages", R.id.batchActionImages, R.string.tool_pdf_to_images, R.id.batchFormatJpg)
        batch("batchActionProtect", R.id.batchActionProtect, R.string.tool_protect, R.id.batchPassword, protected = true)

        check(failures.isEmpty()) { failures.joinToString(prefix = "Additional dialog failures:\n", separator = "\n") }
        log("FINISHED")
    }

    private fun batch(label: String, action: Int, title: Int, control: Int, protected: Boolean = false) {
        scenario(label, Intent(context, BatchActivity::class.java)) { activity ->
            val selected = activity.resources.getString(R.string.tools_batch_count, 2, 2)
            waitFor("two batch source documents") {
                val count = activity.findViewById<TextView>(R.id.batchCount)
                Unit.takeIf { count?.text?.toString() == activity.resources.getString(R.string.tools_batch_count, 0, 2) }
            }
            click(activity, R.id.batchSelectAll)
            capture("${label}Selection", activity) {
                val root = activityWindow(activity, R.id.batchContinue)
                root?.takeIf { it.findViewById<TextView>(R.id.batchCount)?.text?.toString() == selected }
            }
            click(activity, R.id.batchContinue)
            val menu = { sheet(activity.getString(R.string.tools_batch_action_title)) }
            capture("${label}Menu", activity, menu)
            clickInWindow(action, menu, reveal = true)
            if (protected) {
                waitFor("focused secure password sheet") {
                    val root = focusedWindow()?.takeIf { it !== activity.window.decorView && secure(it) }
                    // Identify the secure control without reading its contents or capturing the window.
                    root?.takeIf { it.findViewById<View>(control)?.let(::visible) == true }
                }
                log("PROTECTED $label FLAG_SECURE")
            } else {
                val options = { sheet(activity.getString(title)) }
                capture(label, activity) {
                    options()?.takeIf { it.findViewById<View>(control)?.let(::visible) == true }
                }
                val moved = onMain {
                    val root = options() ?: error("Missing $label options before checking for overflow")
                    val scroll = descendants(root).filterIsInstance<NestedScrollView>()
                        .firstOrNull { visible(it) && it.canScrollVertically(1) }
                    scroll?.scrollTo(0, Int.MAX_VALUE)
                    scroll != null
                }
                if (moved) capture("${label}_end", activity, options)
            }
        }
    }

    private fun dialog(label: String, intent: Intent, trigger: Int, title: Int, control: Int? = null) {
        scenario(label, intent) { activity ->
            click(activity, trigger)
            capture(label, activity) { sheet(activity.getString(title), control) }
        }
    }

    private fun scenario(label: String, intent: Intent, exercise: (Activity) -> Unit) {
        var activity: Activity? = null
        try {
            val launched = runner.startActivitySync(Intent(intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            activity = launched
            waitFor("focused ${launched.javaClass.simpleName}") {
                Unit.takeIf { activityWindow(launched) != null }
            }
            exercise(launched)
        } catch (error: Exception) {
            val message = "$label: ${error.javaClass.simpleName}: ${error.message}"
            failures += message
            log("PROBLEM $message")
        } finally {
            activity?.let { launched ->
                onMain { launched.finish() }
                waitFor("closed $label activity and its windows") {
                    Unit.takeIf { launched.isDestroyed && !launched.window.decorView.isAttachedToWindow }
                }
            }
        }
    }

    private fun click(activity: Activity, id: Int) {
        if (activity is StampEditorActivity && id != R.id.stampToolRailPager) {
            waitFor("stamp tool rail") {
                activityWindow(activity)?.findViewById<View>(id)?.takeIf { it.width > 0 }
            }
            repeat(10) {
                val shown = onMain {
                    val tool = activity.findViewById<View>(id)
                    val bounds = Rect()
                    visible(tool) && tool.getGlobalVisibleRect(bounds) && bounds.width() >= tool.width
                }
                if (shown) {
                    clickInWindow(id, { activityWindow(activity) })
                    return
                }
                clickInWindow(R.id.stampToolRailPager, { activityWindow(activity) })
                runner.waitForIdleSync()
            }
            error("Stamp tool ${activity.resources.getResourceEntryName(id)} never reached a visible rail page")
        }
        clickInWindow(id, { activityWindow(activity) }, reveal = true)
    }

    private fun clickInWindow(id: Int, window: () -> View?, reveal: Boolean = false) {
        val name = context.resources.getResourceEntryName(id)
        if (reveal) {
            val target = waitFor("$name attached to the focused window") {
                window()?.findViewById<View>(id)?.takeIf { it.isShown && it.width > 0 && it.height > 0 }
            }
            onMain {
                if (!visible(target)) target.requestRectangleOnScreen(Rect(0, 0, target.width, target.height), true)
            }
        }
        waitFor("$name visible and enabled in the focused window") {
            val view = window()?.findViewById<View>(id)
            view?.takeIf { visible(it) && it.isEnabled }
        }.let { target -> onMain { check(target.performClick()) { "$name rejected click" } } }
    }

    private fun activityWindow(activity: Activity, control: Int? = null): View? {
        return focusedWindow()?.takeIf { it === activity.window.decorView && hasControl(it, control) }
    }

    private fun sheet(title: String, control: Int? = null): View? {
        val root = focusedWindow()?.takeUnless(::secure) ?: return null
        val header = root.findViewById<TextView>(R.id.swSheetTitle) ?: return null
        return root.takeIf {
            visible(header) && header.text.toString() == title && hasControl(it, control)
        }
    }

    private fun hasControl(root: View, control: Int?) =
        control == null || root.findViewById<View>(control)?.let(::visible) == true

    private fun focusedWindow() = WindowInspector.getGlobalWindowViews().singleOrNull {
        it.hasWindowFocus() && visible(it)
    }

    private fun secure(root: View): Boolean =
        ((root.layoutParams as? WindowManager.LayoutParams)?.flags ?: 0) and
            WindowManager.LayoutParams.FLAG_SECURE != 0

    private fun visible(view: View) = view.isAttachedToWindow && view.isShown && view.getGlobalVisibleRect(Rect())

    private fun capture(label: String, activity: Activity, expectedWindow: () -> View?) {
        waitFor("$label state", expectedWindow)
        val bitmap = checkNotNull((1..3).firstNotNullOfOrNull {
            // Allow the confirmed hierarchy to reach the compositor. Recheck after each wait.
            SystemClock.sleep(550)
            onMain {
                checkNotNull(expectedWindow()) { "$label state disappeared before capture" }
                check(activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE == 0)
                check(WindowInspector.getGlobalWindowViews().none { visible(it) && secure(it) }) {
                    "$label has a visible secure window; screenshot withheld"
                }
                val configuration = activity.resources.configuration
                val night = configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
                val expectedNight = if (mode == "light") Configuration.UI_MODE_NIGHT_NO else Configuration.UI_MODE_NIGHT_YES
                check(configuration.locales[0].language == language) { "Expected locale $language, got ${configuration.locales[0]}" }
                check(night == expectedNight) { "Expected $mode, got uiMode=$night" }
            }
            runner.uiAutomation.takeScreenshot()
        }) { "Android returned no screenshot for $label" }
        try {
            val findings = onMain {
                val configuration = activity.resources.configuration
                val root = checkNotNull(expectedWindow()) { "$label state disappeared during capture" }
                check(activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE == 0 && !secure(root))
                buildList {
                    val imeVisible = root.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true
                    add("FRAME $label ${activity.javaClass.simpleName} language=$language mode=$mode effectiveScale=${configuration.fontScale} ime=$imeVisible")
                    val primary = root.findViewById<View>(R.id.swSheetPrimary)
                    if (primary != null && primary.isShown && !visible(primary)) {
                        add("CHECK $label primary_not_visible ime=$imeVisible")
                    }
                    for (text in descendants(root).filterIsInstance<TextView>()) {
                        if (!visible(text) || text.text.isNullOrBlank()) continue
                        val layout = text.layout ?: continue
                        val ellipsis = (0 until layout.lineCount).any { layout.getEllipsisCount(it) > 0 }
                        val tall = layout.height > text.height - text.compoundPaddingTop - text.compoundPaddingBottom + 3
                        val wide = (0 until layout.lineCount).any { layout.getLineWidth(it) > layout.width + 4 }
                        if (ellipsis || tall || wide) {
                            val excerpt = text.text.toString().take(60).replace('\n', ' ')
                            add("CHECK $label ellipsis=$ellipsis height=$tall width=$wide $excerpt")
                        }
                    }
                }
            }
            File(output, "$label.png").outputStream().use {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) { "Could not encode $label" }
            }
            findings.forEach(::log)
        } finally {
            bitmap.recycle()
        }
    }

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
        }
    }

    private fun samplePage(index: Int): Uri {
        val file = File(context.cacheDir, "dialog-sample-$index.jpg")
        val bitmap = Bitmap.createBitmap(640, 880, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(12, 66, 84)
            textSize = 38f
        }
        canvas.drawText("Field notes / 0$index", 45f, 86f, ink)
        ink.textSize = 23f
        canvas.drawText("Synthetic sample for visual review", 45f, 146f, ink)
        for (line in 0..13) canvas.drawRect(45f, 190f + line * 42, 550f - line % 3 * 55, 195f + line * 42, ink)
        file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it)) }
        bitmap.recycle()
        return Uri.fromFile(file)
    }

    private fun log(line: String) = report.appendText("$line\n")

    private fun <T : Any> waitFor(description: String, read: () -> T?): T {
        val deadline = SystemClock.uptimeMillis() + 6_000
        while (SystemClock.uptimeMillis() < deadline) {
            onMain(read)?.let { return it }
            SystemClock.sleep(100)
        }
        error("Timed out waiting for $description")
    }

    private fun <T> onMain(block: () -> T): T {
        var result: Result<T>? = null
        runner.runOnMainSync { result = runCatching(block) }
        return checkNotNull(result).getOrThrow()
    }
}
