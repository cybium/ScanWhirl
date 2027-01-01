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
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inspector.WindowInspector
import android.view.inputmethod.InputMethodManager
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
                val first = activity.findViewById<ViewGroup>(R.id.swDocList)?.getChildAt(0)
                    ?: return@waitFor null
                if (!first.isShown || first.width <= 0 || first.height <= 0) return@waitFor null
                val rect = Rect()
                if (!first.getGlobalVisibleRect(rect) || rect.height() < first.height) {
                    first.requestRectangleOnScreen(Rect(0, 0, first.width, first.height), true)
                    return@waitFor null
                }
                first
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

        scenario("ocrLangChip", ocr) { activity ->
            click(activity, R.id.ocrLangChip)
            val title = activity.getString(R.string.ocr_lang_title)
            val panel = waitFor("OCR language options") { sheet(title, R.id.swSheetItems) }
            capture("ocrLangChip", activity) { sheet(title, R.id.swSheetItems)?.takeIf { it === panel } }
            val hindi = onMain {
                val items = panel.findViewById<ViewGroup>(R.id.swSheetItems)
                check(items.childCount == 3)
                val selected = (0 until items.childCount).single { items.getChildAt(it).isSelected }
                val current = com.scanwhirl.app.util.OcrLanguageSettings.get(activity)
                check(listOf("ENGLISH","ENGLISH_HINDI","HINDI")[selected] == current.name)
                val option = descendants(items).filterIsInstance<TextView>().single {
                    it.text.toString() == activity.getString(R.string.ocr_lang_hindi)
                }
                option.requestRectangleOnScreen(Rect(0, 0, option.width, option.height), true)
                option
            }
            capture("ocrLanguageHindi", activity) {
                val rect = Rect()
                panel.takeIf {
                    focusedWindow() === panel && !secure(panel) && hindi.getGlobalVisibleRect(rect) &&
                        rect.height() == hindi.height && rect.width() == hindi.width
                }
            }
        }
        dialog("btnTidyText", ocr, R.id.btnTidyText, R.string.ocr_tidy_text)
        dialog("btnSave", ocr, R.id.btnSave, R.string.ed14_save_text_title, R.id.swSheetPrimary)
        scenario("unsavedConfirm", ocr, diagnose = ::diagnoseUnsavedConfirm) { activity ->
            click(activity, R.id.btnEditText)
            capture("unsavedEditor", activity) {
                activityWindow(activity, R.id.editText)?.takeIf { hasControl(it, R.id.btnSaveEdits) }
            }
            val editedText = onMain {
                val field = activity.findViewById<EditText>(R.id.editText)
                val draft = field.text.toString() + " changed"
                field.setText(draft)
                check(activity.findViewById<View>(R.id.btnUndo).isEnabled) { "OCR did not record the edit" }
                checkNotNull(activity.getSystemService(InputMethodManager::class.java))
                    .hideSoftInputFromWindow(field.windowToken, 0)
                draft
            }
            // Finish editing preserves the draft. Back from read mode then prompts for the unsaved change.
            click(activity, R.id.btnEditText)
            var settledSince = 0L
            waitFor("OCR read mode with the unsaved draft and IME dismissed") {
                val root = activityWindow(activity, R.id.editText) ?: run {
                    settledSince = 0L
                    return@waitFor null
                }
                val field = root.findViewById<EditText>(R.id.editText)
                if (root.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) != false ||
                    root.findViewById<View>(R.id.btnSaveEdits).isShown ||
                    field.text.toString() != editedText) {
                    settledSince = 0L
                    return@waitFor null
                }
                val now = SystemClock.uptimeMillis()
                if (settledSince == 0L) settledSince = now
                Unit.takeIf { now - settledSince >= 600L }
            }

            val optionLabels = listOf(R.string.ux130_l4_save_as_txt, R.string.ux130_l4_discard_edits)
                .map { activity.getString(it) }
            // The header Back calls the same handler as system Back without routing through the IME.
            click(activity, R.id.swHeaderBack)
            capture("unsavedConfirm", activity) {
                val root = sheet(activity.getString(R.string.ocr_unsaved_title), R.id.swSheetPrimary)
                    ?: return@capture null
                val primary = root.findViewById<TextView>(R.id.swSheetPrimary)
                val secondary = root.findViewById<TextView>(R.id.swSheetSecondary) ?: return@capture null
                val items = root.findViewById<ViewGroup>(R.id.swSheetItems) ?: return@capture null
                root.takeIf {
                    root.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == false &&
                        primary.text.toString() == activity.getString(R.string.ocr_w5_save_edits) &&
                        visible(secondary) &&
                        secondary.text.toString() == activity.getString(R.string.ocr_w5_keep_editing) &&
                        items.childCount == optionLabels.size && optionLabels.indices.all { index ->
                            descendants(items.getChildAt(index)).filterIsInstance<TextView>().any { label ->
                                visible(label) && label.text.toString() == optionLabels[index]
                            }
                        }
                }
            }
        }

        dialog("toolMore", stamp, R.id.toolMore, R.string.j34_more)
        keyboardDialog("toolText", stamp, R.id.toolText, R.string.stamp_text_title)
        dialog("toolStamp", stamp, R.id.toolStamp, R.string.stamp_badge_title)
        keyboardDialog("toolWatermark", stamp, R.id.toolWatermark, R.string.stamp_watermark_title)
        keyboardDialog("toolDate", stamp, R.id.toolDate, R.string.j34_date)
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
        val diagnose = if (action == R.id.batchActionCompress) ::diagnoseCompression else null
        scenario(label, Intent(context, BatchActivity::class.java), diagnose = diagnose) { activity ->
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
            val picker = waitFor("original focused action picker") { menu() }
            val pickerTitle=activity.getString(R.string.tools_batch_action_title)
            val expectedEffect=activity.getString(R.string.tools_batch_action_note)+"\n"+activity.getString(R.string.tools_batch_action_effect)
            fun samePicker():View? = focusedWindow()?.takeIf { root ->
                root===picker && !secure(root) &&
                    root.findViewById<TextView>(R.id.swSheetTitle)?.let { it.isAttachedToWindow && it.isShown && it.text.toString()==pickerTitle }==true &&
                    root.findViewById<TextView>(R.id.swSheetMessage)?.let { it.isAttachedToWindow && it.isShown && it.text.toString()==expectedEffect }==true
            }
            val row=waitFor("named real batch action attached within original picker") {
                samePicker()?.findViewById<ViewGroup>(action)?.takeIf { v ->
                    v.isShown && v.isEnabled && v.isFocusable && v.isClickable &&
                        descendants(v).filterIsInstance<TextView>().any { it.text.toString()==activity.getString(title) }
                }
            }
            val word=onMain { descendants(row).filterIsInstance<TextView>().single { it.text.toString()==activity.getString(title) } }
            fun whole():Boolean {
                val r=Rect();val t=Rect();val l=word.layout?:return false
                return samePicker()?.findViewById<View>(action)===row && row.getGlobalVisibleRect(r) && r.width()==row.width &&
                    r.height()==row.height && word.getGlobalVisibleRect(t) && t.width()==word.width && t.height()==word.height &&
                    l.lineCount>0 && l.getLineEnd(l.lineCount-1)==word.text.length && (0 until l.lineCount).none { l.getEllipsisCount(it)>0 }
            }
            var scrolls=0
            if(!onMain { whole() }) {
                val viewport=waitFor("accessible scrolling ancestor of the selected Batch command") {
                    var v=row.parent
                    while(v!=null && v !is NestedScrollView && v !is android.widget.ScrollView) v=v.parent
                    (v as? View)?.takeIf { samePicker()===picker && visible(it) }
                }
                while(!onMain { whole() } && scrolls++<8) {
                    val previous=onMain { viewport.scrollY }
                    val accepted=onMain {
                        check(samePicker()===picker)
                        val p=IntArray(2);val v=IntArray(2);row.getLocationOnScreen(p);viewport.getLocationOnScreen(v)
                        val dir=if(p[1]<v[1]) -1 else 1
                        val command=if(dir==1) android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                        viewport.canScrollVertically(dir) && viewport.performAccessibilityAction(command,null)
                    }
                    if(!accepted)break
                    waitFor("accessible Batch scroll moved without changing dialog") { viewport.takeIf { samePicker()===picker && it.scrollY!=previous } }
                    Thread.sleep(350)
                }
            }
            onMain { check(whole()) { "Batch action "+context.resources.getResourceEntryName(action)+" is not fully accessible after scrolling" };log("BATCH_MENU_REACH "+label+" scrolls="+scrolls+" whole=true consequence=true") }
            if(scrolls>0) capture(label+"MenuScrolled",activity) { samePicker()?.takeIf { whole() } }
            clickInWindow(action,{samePicker()})
            if (protected) {
                waitFor("focused secure password sheet") {
                    val root = focusedWindow()?.takeIf { it !== activity.window.decorView && secure(it) }
                    // Identify the secure control without reading its contents or capturing the window.
                    root?.takeIf { it.findViewById<View>(control)?.let(::visible) == true }
                }
                log("PROTECTED $label FLAG_SECURE")
            } else {
                val optionsTitle = activity.getString(title)
                val options = waitFor("focused $label options") { sheet(optionsTitle, control) }
                capture(label, activity) {
                    sheet(optionsTitle, control)?.takeIf { it === options }
                }
                val scrolled = onMain {
                    check(sheet(optionsTitle, control) === options) { "Missing $label options before checking for overflow" }
                    descendants(options).filterIsInstance<NestedScrollView>()
                        .firstOrNull { visible(it) && it.canScrollVertically(1) }
                        ?.apply {
                            val child = getChildAt(0)
                            val margins = child.layoutParams as ViewGroup.MarginLayoutParams
                            val viewportHeight = height - paddingTop - paddingBottom
                            // NestedScrollView adds the viewport to the requested offset when clamping.
                            // An Int.MAX_VALUE offset overflows that addition.
                            val bottom = child.height + margins.topMargin + margins.bottomMargin - viewportHeight
                            scrollTo(scrollX, bottom)
                        }
                }
                if (scrolled != null) capture("${label}_end", activity) {
                    if (focusedWindow() !== options || secure(options) || !visible(scrolled) ||
                        scrolled.scrollY <= 0 || scrolled.canScrollVertically(1)
                    ) return@capture null

                    if (action != R.id.batchActionCompress) return@capture sheet(optionsTitle)
                    // The compression title scrolls with the body. Match its text in the same
                    // window and require the custom size field that the bottom scroll reveals.
                    val header = options.findViewById<TextView>(R.id.swSheetTitle) ?: return@capture null
                    val target = options.findViewById<EditText>(R.id.batchTarget)
                    options.takeIf {
                        header.isShown && header.text.toString() == optionsTitle &&
                            target != null && visible(target) &&
                            target.hint?.toString() == activity.getString(R.string.tools_pick_custom_size)
                    }
                }
                if (action == R.id.batchActionCompress) onMain {
                    check(focusedWindow() === options && !secure(options))
                    val field = options.findViewById<EditText>(R.id.batchTarget)
                    val rect = Rect()
                    check(field.getGlobalVisibleRect(rect) && rect.width() == field.width &&
                        rect.height() == field.height) { "Incomplete Batch size field" }
                    val example = activity.getString(R.string.tools_pick_custom_size)
                    check(field.hint.toString() == example && field.text.isEmpty())
                    val width = field.width - field.compoundPaddingLeft - field.compoundPaddingRight
                    val height = field.height - field.compoundPaddingTop - field.compoundPaddingBottom
                    if (field.paint.measureText(example) > width) {
                        check(field.maxLines >= 2 && height >= 2 * field.lineHeight - 2) {
                            "Batch size example needs wrapping: width=$width height=$height"
                        }
                    }
                    log("BATCH_HINT_OK width=$width height=$height")
                }
            }
        }
    }

    private fun dialog(label: String, intent: Intent, trigger: Int, title: Int, control: Int? = null) {
        scenario(label, intent) { activity ->
            click(activity, trigger)
            capture(label, activity) { sheet(activity.getString(title), control) }
        }
    }

    private fun keyboardDialog(label: String, intent: Intent, trigger: Int, title: Int) {
        scenario(label, intent) { activity ->
            click(activity, trigger)
            val expectedTitle = activity.getString(title)
            fun layout(): Pair<View, List<Rect>>? {
                val root = sheet(expectedTitle, R.id.stampTextInput) ?: return null
                if (root.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) != true) return null
                val panel = root.findViewById<View>(R.id.swSheetRoot) ?: return null
                val primary = root.findViewById<View>(R.id.swSheetPrimary) ?: return null
                val field = root.findViewById<EditText>(R.id.stampTextInput) ?: return null
                val tracked = listOf(root, panel, primary, field)
                if (!tracked.all(::visible)) return null
                return root to tracked.map { view ->
                    val position = IntArray(2)
                    view.getLocationOnScreen(position)
                    Rect(position[0], position[1], position[0] + view.width, position[1] + view.height)
                }
            }

            // IME visibility is reported before the sheet reaches its final screen position.
            var previous: Pair<View, List<Rect>>? = null
            var stableSince = 0L
            val settled = waitFor("$label sheet and keyboard to settle") {
                val current = layout()
                val now = SystemClock.uptimeMillis()
                if (current != previous) {
                    previous = current
                    stableSince = now
                }
                current?.takeIf { now - stableSince >= 400 }
            }
            capture(label, activity) { layout()?.takeIf { it == settled }?.first }
        }
    }

    private fun scenario(
        label: String,
        intent: Intent,
        diagnose: ((Activity) -> String)? = null,
        exercise: (Activity) -> Unit
    ) {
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
            val launched = activity
            if (diagnose != null && launched != null) {
                val details = runCatching {
                    onMain {
                        val secureActivity = launched.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0
                        if (secureActivity || WindowInspector.getGlobalWindowViews().any { visible(it) && secure(it) }) {
                            "withheld: secure window"
                        } else {
                            diagnose(launched)
                        }
                    }
                }.getOrElse { "unavailable: ${it.javaClass.simpleName}" }
                log("DIAGNOSTIC $label $details")
            }
        } finally {
            activity?.let { launched ->
                onMain { launched.finish() }
                waitFor("closed $label activity and its windows") {
                    Unit.takeIf { launched.isDestroyed && !launched.window.decorView.isAttachedToWindow }
                }
            }
        }
    }

    private fun diagnoseUnsavedConfirm(activity: Activity): String {
        val root = focusedWindow()
        val decor = activity.window.decorView
        val title = root?.findViewById<TextView>(R.id.swSheetTitle)
        val primary = root?.findViewById<TextView>(R.id.swSheetPrimary)
        val secondary = root?.findViewById<TextView>(R.id.swSheetSecondary)
        val items = root?.findViewById<ViewGroup>(R.id.swSheetItems)
        val options = listOf(R.string.ux130_l4_save_as_txt, R.string.ux130_l4_discard_edits)
        val rows = items?.let { list ->
            (0 until list.childCount).map { index ->
                val label = descendants(list.getChildAt(index)).filterIsInstance<TextView>().firstOrNull()
                val expected = options.getOrNull(index)?.let(activity::getString)
                "visible=${label?.let(::visible)} matches=${expected != null && label?.text?.toString() == expected}"
            }
        }
        return "focused=${root != null} activityFocused=${root === decor} finishing=${activity.isFinishing} " +
            "ime=${decor.rootWindowInsets?.isVisible(WindowInsets.Type.ime())} " +
            "editing=${decor.findViewById<View>(R.id.btnSaveEdits)?.isShown} " +
            "undoEnabled=${decor.findViewById<View>(R.id.btnUndo)?.isEnabled} " +
            "backVisible=${decor.findViewById<View>(R.id.swHeaderBack)?.let(::visible)} " +
            "titleVisible=${title?.let(::visible)} titleMatches=${title?.text?.toString() == activity.getString(R.string.ocr_unsaved_title)} " +
            "primaryVisible=${primary?.let(::visible)} primaryMatches=${primary?.text?.toString() == activity.getString(R.string.ocr_w5_save_edits)} " +
            "secondaryVisible=${secondary?.let(::visible)} secondaryMatches=${secondary?.text?.toString() == activity.getString(R.string.ocr_w5_keep_editing)} " +
            "rows=$rows"
    }

    private fun diagnoseCompression(activity: Activity): String {
        val root = focusedWindow()
        val title = root?.findViewById<TextView>(R.id.swSheetTitle)
        val scroll = root?.let { descendants(it).filterIsInstance<NestedScrollView>().firstOrNull() }
        val target = root?.findViewById<EditText>(R.id.batchTarget)
        val targetBounds = Rect()
        target?.getGlobalVisibleRect(targetBounds)
        return "focused=${root != null} activityFocused=${root === activity.window.decorView} " +
            "ime=${root?.rootWindowInsets?.isVisible(WindowInsets.Type.ime())} " +
            "titleShown=${title?.isShown} titleMatches=${title?.text?.toString() == activity.getString(R.string.tool_compress)} " +
            "scrollVisible=${scroll?.let(::visible)} scrollY=${scroll?.scrollY} canScrollDown=${scroll?.canScrollVertically(1)} " +
            "bodyHeight=${scroll?.getChildAt(0)?.height} viewportHeight=${scroll?.height} " +
            "targetVisible=${target?.let(::visible)} targetVisibleHeight=${targetBounds.height()} targetHeight=${target?.height} " +
            "hintMatches=${target?.hint?.toString() == activity.getString(R.string.tools_pick_custom_size)}"
    }

    private fun click(activity: Activity, id: Int) {
        if (activity is StampEditorActivity && id != R.id.stampToolRailPager) {
            waitFor("stamp tool rail") {
                activityWindow(activity)?.findViewById<View>(id)?.takeIf { it.width > 0 }
            }
            val label = onMain {
                val source = checkNotNull(activity.findViewById<View>(id))
                val bounds = Rect()
                val fullyShown = visible(source) && source.getGlobalVisibleRect(bounds) &&
                    bounds.width() == source.width && bounds.height() == source.height
                if (fullyShown) null else checkNotNull(source.contentDescription).toString()
            }
            if (label == null) {
                clickInWindow(id, { activityWindow(activity) })
                return
            }
            // Overflow now opens one titled action chooser; do not cycle invisible rail pages.
            clickInWindow(R.id.stampToolRailPager, { activityWindow(activity) })
            val title = activity.getString(R.string.astra_editing_tools)
            val chooser = waitFor("initially visible title of the editor action chooser") { sheet(title) }
            // The title is IN the scrollable body: once a real scroll exposes a bottom row, it may
            // leave the viewport. Retain the original window identity and attached named header.
            fun sameChooser(): View? = focusedWindow()?.takeIf {
                it === chooser && !secure(it) &&
                    it.findViewById<TextView>(R.id.swSheetTitle)?.let { h ->
                        h.isAttachedToWindow && h.isShown && h.text.toString() == title
                    } == true
            }
            val row = waitFor("named original action $label in the focused editor chooser") {
                sameChooser()?.findViewById<TextView>(id)?.takeIf {
                    it.isShown && it.width>0 && it.height>0 && it.isEnabled && it.isClickable && it.text.toString() == label
                }
            }
            fun whole():Boolean {
                val bounds = Rect()
                val t=row.layout ?: return false
                return sameChooser()?.findViewById<View>(id) === row && row.text.toString() == label &&
                    row.getGlobalVisibleRect(bounds) && bounds.width() == row.width && bounds.height() == row.height &&
                    t.lineCount>0 && t.getLineEnd(t.lineCount-1)==row.text.length &&
                    (0 until t.lineCount).none { t.getEllipsisCount(it)>0 }
            }
            if (!onMain { whole() }) {
                val scroll=waitFor("actual scrolling ancestor for the named action") {
                    var ancestor=row.parent
                    while(ancestor!=null && ancestor !is NestedScrollView && ancestor !is android.widget.ScrollView) ancestor=ancestor.parent
                    (ancestor as? View)?.takeIf { sameChooser() === chooser && visible(it) }
                }
                var steps=0
                while(!onMain { whole() } && steps++<8) {
                    val prior = onMain { scroll.scrollY }
                    val accepted=onMain {
                        check(sameChooser() === chooser)
                        val r=IntArray(2);val v=IntArray(2);row.getLocationOnScreen(r);scroll.getLocationOnScreen(v)
                        val dir=if(r[1]<v[1]) -1 else 1
                        val act=if(dir==1) android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                            else android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                        scroll.canScrollVertically(dir) && scroll.performAccessibilityAction(act,null)
                    }
                    if(!accepted) break
                    waitFor("chooser accepted a user scroll and moved") { scroll.takeIf { sameChooser() === chooser && scroll.scrollY != prior } }
                    Thread.sleep(350)
                }
            }
            onMain {
                val b=Rect();row.getGlobalVisibleRect(b)
                check(whole()) { "Unreachable original chooser row id=$id label=$label row=${row.width}x${row.height} visible=$b" }
                log("CHOOSER_ORIGINAL_OK id=$id row=${row.width}x${row.height} visible=$b titleAttached=true")
            }
            clickInWindow(id, { sameChooser() })
            return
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
        val original = waitFor("$label state", expectedWindow)
        val bitmap = checkNotNull((1..3).firstNotNullOfOrNull {
            // Allow the confirmed hierarchy to reach the compositor. Recheck after each wait.
            SystemClock.sleep(550)
            val ready = onMain {
                check(activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE == 0)
                check(WindowInspector.getGlobalWindowViews().none { visible(it) && secure(it) }) {
                    "$label has a visible secure window; screenshot withheld"
                }
                val configuration = activity.resources.configuration
                val night = configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
                val expectedNight = if (mode == "light") Configuration.UI_MODE_NIGHT_NO else Configuration.UI_MODE_NIGHT_YES
                check(configuration.locales[0].language == language) { "Expected locale $language, got ${configuration.locales[0]}" }
                check(night == expectedNight) { "Expected $mode, got uiMode=$night" }
                expectedWindow() === original
            }
            if (!ready) {
                check(label == "unsavedConfirm") { "$label state disappeared before capture" }
                log("TRANSIENT $label waiting for the same focused confirmation")
                return@firstNotNullOfOrNull null
            }
            runner.uiAutomation.takeScreenshot()
        }) { "Android returned no screenshot for $label" }
        try {
            val findings = onMain {
                val configuration = activity.resources.configuration
                val root = checkNotNull(expectedWindow()) { "$label state disappeared during capture" }
                check(root === original) { "$label window changed during capture" }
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
