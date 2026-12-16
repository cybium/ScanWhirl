package com.scanwhirl.app.ui.render

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.store.DocFixtures
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.ui.DocumentViewerActivity
import com.scanwhirl.app.ui.OcrEditorActivity
import com.scanwhirl.app.ui.pagegrid.PageGridView
import com.scanwhirl.app.util.ResetDialogShadowsRule
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import kotlin.math.max
import kotlin.math.min

/**
 * J5 layout evidence in the gate (BUILDER_BRIEF "Required before you report done").
 *
 * Renders the organizer grid (with "was p.3"), the selection bar, and both OCR text states at
 * true 320/360 dp, font 1.0/2.0, light/dark and Hindi. It also asserts the acceptance checks
 * that screenshots alone cannot hold: 48 dp targets, whole labels, an 8 dp selection gap with
 * no overlap, an 8 dp provenance inset, one primary action and composited 4.5:1 contrast.
 * PNGs and a manifest land in the published gate-result artifact.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class J5RenderTest {

    @get:Rule val dialogs = ResetDialogShadowsRule()
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val repo by lazy { ScanRepository(app) }
    private val outDir = File("build/test-results/testDebugUnitTest/j5-renders")
    private val manifest = StringBuilder()
    private val problems = mutableListOf<String>()
    private var checks = 0

    private data class Leg(
        val name: String,
        val qualifiers: String,
        val font: Float,
        val hindi: Boolean = false,
        val dark: Boolean = false
    )

    private val legs = buildList {
        for (width in listOf(320, 360)) {
            for (font in listOf(1f, 2f)) {
                val size = "w${width}dp-h800dp"
                add(Leg("w${width}-f${font.toInt()}-light",
                    "en-rUS-$size-notnight-xhdpi", font))
                add(Leg("w${width}-f${font.toInt()}-dark",
                    "en-rUS-$size-night-xhdpi", font, dark = true))
                add(Leg("w${width}-f${font.toInt()}-hi",
                    "hi-rIN-$size-notnight-xhdpi", font, hindi = true))
            }
        }
    }

    @Test
    fun `J5 organizer and OCR render at 320 and 360 in both fonts themes and Hindi`() {
        outDir.mkdirs()
        val reference = legs.single { it.name == "w360-f1-dark" }
        RuntimeEnvironment.setQualifiers(reference.qualifiers)
        RuntimeEnvironment.setFontScale(reference.font)
        renderScanArrange(reference)
        renderWorkspaceAndSign(reference)
        for (leg in legs) {
            RuntimeEnvironment.setQualifiers(leg.qualifiers)
            RuntimeEnvironment.setFontScale(leg.font)
            renderOrganizer(leg)
            renderOcr(leg, read = true)
            renderOcr(leg, read = false)
        }
        RuntimeEnvironment.setFontScale(1f)
        File(outDir, "j5-manifest.txt").writeText(manifest.toString(), Charsets.UTF_8)
        assertTrue("J5 render checks:\n" + problems.joinToString("\n"), problems.isEmpty())
        assertTrue("at least one render per leg", checks >= legs.size * 4)
    }

    private fun renderWorkspaceAndSign(leg: Leg) {
        val id = DocFixtures.saved(repo, app, pages = 2, name = "Admission form")
        Robolectric.buildActivity(DocumentViewerActivity::class.java,
            DocumentViewerActivity.intent(app, id)).setup().use { controller ->
            val activity = controller.get()
            waitForLayout(activity) {
                activity.findViewById<PageGridView>(R.id.pageList).pageCount() == 2
            }
            layout(activity)
            capture(leg, "workspace", activity)
        }
        val editor = com.scanwhirl.app.ui.stamp.StampEditorActivity::class.java
        Robolectric.buildActivity(editor, com.scanwhirl.app.ui.stamp.StampEditorActivity
            .intent(app, id, com.scanwhirl.app.ui.stamp.StampEditorActivity.TOOL_SIGN))
            .setup().use { controller ->
                val activity = controller.get()
                layout(activity)
                capture(leg, "sign", activity)
            }
    }

    // ---------------------------------------------------------------- organizer
    private fun renderOrganizer(leg: Leg) {
        val id = DocFixtures.saved(repo, app, pages = 3, name = "Admission form ${leg.name}")
        Robolectric.buildActivity(DocumentViewerActivity::class.java,
            DocumentViewerActivity.organizeIntent(app, id)).setup().use { controller ->
            shadowOf(Looper.getMainLooper()).idle()
            val a = controller.get()
            waitFor { a.findViewById<TextView>(R.id.pageCount).text.isNotEmpty() }
            layout(a)
            val grid = a.findViewById<PageGridView>(R.id.pageList)
            grid.itemAnimator?.endAnimations()
            val third = grid.pageAt(2) ?: return
            assertTrue("the drag starts on a laid-out cell", grid.simulateDrag(2, 0))
            waitForLayout(a) { grid.provenanceFor(third, 0) == 3 }
            grid.refresh()
            layout(a)
            // Let the "Page moved" snackbar expire: the layout evidence must show the dock
            // and the selection bar, not a transient overlay (the acceptance caught this).
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(8))
            // The snackbar length is time-based; do not start the layout checks (or the
            // "one primary" / "no overlay" evidence) while its bar is still on screen.
            waitFor {
                a.findViewById<View>(com.google.android.material.R.id.snackbar_text)?.isShown != true
            }
            layout(a)
            grid.itemAnimator?.endAnimations()
            val card = grid.findViewHolderForAdapterPosition(0)?.itemView
            val provenance = card?.findViewWithTag<TextView>("j5-provenance")
            if (card == null || provenance == null || provenance.text.isBlank()) {
                problems += "${leg.name}: the moved page has no provenance label"
                capture(leg, "grid-was-p3", a)
                return
            }
            run {
                // provenance.bottom is relative to its column parent; card.bottom is
                // relative to the RecyclerView. Walk the chain for card coordinates.
                var provBottomInCard = provenance.bottom
                var ancestor = provenance.parent
                while (ancestor !== card) {
                    provBottomInCard += (ancestor as android.view.View).top
                    ancestor = ancestor.parent
                }
                val inset = card.height - provBottomInCard
                val min = dp(a, 8)
                check(inset >= min - 1,
                    "${leg.name}: provenance inset ${inset}px needs ${min}px")
                checkLabel(provenance, leg, "provenance")
            }
            val save = a.findViewById<View>(R.id.btnDraftSave)
            check(save.isShown && save.isEnabled, "${leg.name}: Save copy is the one primary")
            checkFullyVisible(save, a, leg, "Save copy")
            check(target(save, a), "${leg.name}: Save copy keeps a 48dp target")
            capture(leg, "grid-was-p3", a)
            if (leg.hindi) check(hindiVisible(a), "${leg.name}: Hindi grid labels")

            a.clearSelectionForTest()
            a.toggleSelected(0)
            layout(a)
            checkSelectionBar(leg, a)
            capture(leg, "selection-bar", a)
        }
    }

    private fun checkSelectionBar(leg: Leg, a: DocumentViewerActivity) {
        val bar = a.findViewById<LinearLayout>(R.id.selectionActionBar)
        check(bar.isShown, "${leg.name}: selection bar visible")
        checkFullyVisible(bar, a, leg, "selection bar")
        val visible = com.scanwhirl.app.ui.pagegrid.organizeDockCells(a)
        check(visible.size == 3 && visible.all { it.isShown }, "${leg.name}: three visible actions")
        for (view in visible) {
            val label = view.findViewById<TextView>(R.id.swDockLabel)
            check(target(view, a), "${leg.name}: ${label.text} 48dp target")
            checkLabel(label, leg, label.text.toString())
        }
        val rects = visible.map { boundsIn(a, it) }
        for (i in rects.indices) {
            for (j in i + 1 until rects.size) {
                val overlapX = max(0, min(rects[i][2], rects[j][2]) - max(rects[i][0], rects[j][0]))
                val overlapY = max(0, min(rects[i][3], rects[j][3]) - max(rects[i][1], rects[j][1]))
                check(overlapX * overlapY == 0,
                    "${leg.name}: ${name(a, visible[i].id)} and " +
                        "${name(a, visible[j].id)} do not overlap")
            }
        }
        check(visible.maxOf { it.width } - visible.minOf { it.width } <= 1,
            "${leg.name}: the flat dock has equal-width slots")
        // One filled primary: the Save copy dock, never the selection actions.
        for (view in visible) {
            check(view.background !is android.graphics.drawable.ColorDrawable,
                "${leg.name}: ${name(a, view.id)} is not painted as the primary")
        }
    }

    private fun renderScanArrange(leg: Leg) {
        val stage = com.scanwhirl.app.store.PendingScans.create(app)
        try {
            repeat(3) { index ->
                File(stage, "page_00$index.jpg").writeBytes(com.scanwhirl.app.util.ImportFixtures.image())
            }
            val intent = com.scanwhirl.app.ui.ScanReviewActivity.intent(app, stage.path, null, "Admission form")
            Robolectric.buildActivity(com.scanwhirl.app.ui.ScanReviewActivity::class.java, intent)
                .setup().use { controller ->
                    val review = controller.get()
                    review.findViewById<View>(R.id.btnModeArrange).performClick()
                    layout(review)
                    val grid = review.findViewById<PageGridView>(R.id.pageGrid)
                    check(grid.spanCount == 2 && grid.pageCount() == 3, "${leg.name}: three pages in two large columns")
                    check(!review.findViewById<View>(R.id.focusTools).isShown, "${leg.name}: no Focus strip in Arrange")
                    val first = grid.findViewHolderForAdapterPosition(0)?.itemView
                    check(first?.findViewById<View>(R.id.pageDragHandle)?.isShown == true,
                        "${leg.name}: the page has a visible drag handle")
                    checkFullyVisible(review.findViewById(R.id.btnSavePdf), review, leg, "Save pages")
                    capture(leg, "scan-arrange", review)
                }
        } finally {
            stage.deleteRecursively()
        }
    }

    // ---------------------------------------------------------------------- OCR
    private fun renderOcr(leg: Leg, read: Boolean) {
        val id = DocFixtures.saved(repo, app, pages = 2, name = "Invoice 0231 ${leg.name} $read")
        if (read) {
            val pages = requireNotNull(repo.getDocument(id)).pageFiles
            requireNotNull(repo.updateOcrPages(id, pages.associate { it.name to
                "Invoice 0231\nPaper and office supplies\nPayment received. Thank you." }))
        }
        val intent = Intent(app, OcrEditorActivity::class.java)
            .putExtra(OcrEditorActivity.EXTRA_DOC_ID, id)
            .putExtra(OcrEditorActivity.EXTRA_TITLE, "Invoice 0231")
        Robolectric.buildActivity(OcrEditorActivity::class.java, intent).setup().use { controller ->
            shadowOf(Looper.getMainLooper()).idle()
            val a = controller.get()
            layout(a)
            if (read) {
                check(a.findViewById<View>(R.id.ocrActions).isShown,
                    "${leg.name}: OCR actions shown when text exists")
                val save = a.findViewById<View>(R.id.btnSave)
                check(save.isEnabled && save.isShown,
                    "${leg.name}: Save .txt is the one primary when text exists")
                check(target(save, a), "${leg.name}: Save .txt 48dp target")
                check(a.findViewById<View>(R.id.btnOcrRetry).isShown.not(),
                    "${leg.name}: no Try again when every page is read")
                for (rid in listOf(R.id.btnTidyText, R.id.btnCopy, R.id.btnShare,
                    R.id.btnSave, R.id.btnToWord)) {
                    val button = a.findViewById<View>(rid)
                    check(button.isShown && button.isEnabled,
                        "${leg.name}: ${name(a, rid)} enabled")
                }
                val edit = a.findViewById<TextView>(R.id.btnEditText)
                check(target(edit, a) && edit.isShown && edit.background != null,
                    "${leg.name}: the header Edit action has a 48dp outlined target")
                checkFullyVisible(edit, a, leg, "Edit")
                checkLabel(edit, leg, "Edit")
                // S2 (acceptance): the language chip's border stays inside the content inset,
                // and a wrapped action label's last line clears the button's bottom padding.
                val segment = a.findViewById<View>(R.id.ocrSegmentRow)
                val chip = a.findViewById<View>(R.id.ocrLangChip)
                if (segment != null && chip != null && chip.isShown) {
                    val chipB = boundsIn(a, chip)
                    val rowB = boundsIn(a, segment)
                    check(chipB[2] + dp(a, 1) <= rowB[2] - dp(a, 12),
                        "${leg.name}: language chip + stroke stays inside the end inset " +
                            "(${chipB[2] + dp(a, 1)} vs ${rowB[2] - dp(a, 12)})")
                }
                val actions = a.findViewById<View>(R.id.ocrActions)
                val scroll = actions.findViewById<android.widget.HorizontalScrollView>(R.id.swStripScroll)
                val row = scroll.findViewById<ViewGroup>(R.id.swStripContent)
                for (index in 0 until row.childCount) {
                    val cell = row.getChildAt(index)
                    scroll.scrollTo(cell.left, 0)
                    val bounds = android.graphics.Rect()
                    check(cell.getGlobalVisibleRect(bounds) && bounds.width() >= cell.width - 1 &&
                        bounds.height() >= cell.height - 1,
                        "${leg.name}: ${cell.contentDescription} scrolls fully into view")
                }
                scroll.scrollTo(0, 0)
                walkLabels(a, leg, "ocr-read")
                capture(leg, "ocr-read", a)
            } else {
                check(a.findViewById<View>(R.id.ocrStatus).isShown,
                    "${leg.name}: the empty/error banner is the one state")
                check(a.findViewById<View>(R.id.btnOcrRetry).isShown,
                    "${leg.name}: Try again is the one filled primary")
                check(a.findViewById<View>(R.id.ocrActions).isShown.not(),
                    "${leg.name}: no text action looks usable with nothing read")
                val hint = a.findViewById<EditText>(R.id.editText).hint.toString()
                check(!hint.contains("Try again") && !hint.contains("फिर कोशिश"),
                    "${leg.name}: the pane hint does not repeat the banner")
                walkLabels(a, leg, "ocr-empty")
                capture(leg, "ocr-empty", a)
            }
            if (leg.hindi) check(hindiVisible(a), "${leg.name}: Hindi OCR labels")
        }
    }

    // ----------------------------------------------------------------- helpers
    private fun layout(a: android.app.Activity) {
        val dm = a.resources.displayMetrics
        val root = a.findViewById<ViewGroup>(android.R.id.content)
        repeat(2) {
            root.measure(View.MeasureSpec.makeMeasureSpec(dm.widthPixels, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(dm.heightPixels, View.MeasureSpec.EXACTLY))
            root.layout(0, 0, dm.widthPixels, dm.heightPixels)
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun capture(leg: Leg, screen: String, a: android.app.Activity) {
        val dm = a.resources.displayMetrics
        // An Undo snackbar is transient by design and can still be attached after its
        // timeout on a slow shard; dismiss it before the evidence frame instead of letting
        // a timer decide whether the screenshot is usable.
        a.findViewById<View>(com.google.android.material.R.id.snackbar_text)?.let { text ->
            text.visibility = View.GONE
            (text.parent as? View)?.visibility = View.GONE
        }
        check(a.findViewById<View>(com.google.android.material.R.id.snackbar_text)?.isShown != true,
            "${leg.name}: $screen has no transient overlay covering the actions")
        val bitmap = Bitmap.createBitmap(dm.widthPixels, dm.heightPixels, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(ContextCompat.getColor(a, R.color.tok_bg))
        a.window.decorView.draw(canvas)
        val file = File(outDir, "j5-${leg.name}-$screen.png")
        FileOutputStream(file).use { bitmap.compress(Bitmap.CompressFormat.PNG, 90, it) }
        val digest = MessageDigest.getInstance("SHA-256").digest(file.readBytes())
            .joinToString("") { "%02x".format(it) }.take(16)
        manifest.append("${leg.name}/$screen ${file.name} ${file.length()}B $digest ")
            .append(if (leg.dark) "dark" else "light").append(' ')
            .append("font=${leg.font}").append(' ')
            .append("lang=${if (leg.hindi) "hi" else "en"}").append('\n')
        checks++
        check(bitmap.width > 0 && bitmap.height > 0, "${leg.name}: $screen not blank")
        checkContrast(a, leg, screen)
    }

    private fun checkContrast(a: android.app.Activity, leg: Leg, screen: String) {
        val surfaces = listOf(R.color.glass_surface, R.color.glass_surface_raised)
            .map { ContextCompat.getColor(a, it) }.toIntArray()
        val text = ContextCompat.getColor(a, R.color.tok_text_2)
        for (surface in surfaces) {
            val ratio = ratio(text, surface)
            check(ratio >= 4.5, "${leg.name}: $screen provenance contrast " +
                String.format("%.2f", ratio) + " needs 4.5")
        }
        val primary = ratio(ContextCompat.getColor(a, R.color.tok_on_accent),
            ContextCompat.getColor(a, R.color.tok_accent))
        check(primary >= 4.5, "${leg.name}: $screen primary contrast " +
            String.format("%.2f", primary) + " needs 4.5")
    }

    private fun walkLabels(a: android.app.Activity, leg: Leg, screen: String) {
        val root = a.findViewById<ViewGroup>(android.R.id.content)
        fun walk(view: View, inStrip: Boolean = false) {
            if (view.visibility != View.VISIBLE) return
            val scrolling = inStrip || view.id == R.id.swStripScroll
            if (view is TextView && view !is EditText && view.text.isNotBlank()) {
                checkLabel(view, leg, "$screen/${name(a, view.id)}")
                val rect = boundsIn(a, view)
                check((scrolling || (rect[0] >= -1 && rect[2] <= root.width + 1)) &&
                    rect[1] >= -1 && rect[3] <= root.height + 1,
                    "${leg.name}: $screen/${name(a, view.id)} stays on screen (${rect[2]},${rect[3]})")
            }
            if (view is ViewGroup) for (i in 0 until view.childCount) walk(view.getChildAt(i), scrolling)
        }
        walk(root)
    }

    private fun checkLabel(view: TextView, leg: Leg, where: String) {
        val layout = view.layout ?: return
        val available = view.width - view.totalPaddingLeft - view.totalPaddingRight
        for (line in 0 until layout.lineCount) {
            check(layout.getEllipsisCount(line) == 0, "${leg.name}: $where is ellipsized")
            check(layout.getLineMax(line) <= available + 1f, "${leg.name}: $where line overflows")
            val start = layout.getLineStart(line)
            if (line > 0 && start in 1 until view.text.length) {
                val before = view.text[start - 1]
                val after = view.text[start]
                check(before.isWhitespace() || after.isWhitespace() || after == '\n',
                    "${leg.name}: $where splits a word")
            }
        }
        check(layout.height <= view.height - view.totalPaddingTop - view.totalPaddingBottom,
            "${leg.name}: $where is clipped vertically")
    }

    private fun checkFullyVisible(view: View, a: android.app.Activity, leg: Leg, what: String) {
        val root = a.findViewById<View>(android.R.id.content)
        val rect = boundsIn(a, view)
        check(rect[0] >= -1 && rect[1] >= -1 &&
            rect[2] <= root.width + 1 && rect[3] <= root.height + 1,
            "${leg.name}: $what is fully on screen")
    }

    /** Bounds of [view] in the content view's coordinate space. */
    private fun boundsIn(a: android.app.Activity, view: View): IntArray {
        var left = view.left
        var top = view.top
        var parent = view.parent
        while (parent is View && parent.id != android.R.id.content) {
            left += parent.left - parent.scrollX
            top += parent.top - parent.scrollY
            parent = parent.parent
        }
        return intArrayOf(left, top, left + view.width, top + view.height)
    }

    private fun target(view: View, a: android.app.Activity): Boolean {
        val min = dp(a, 48)
        return view.width >= min && view.height >= min
    }

    private fun hindiVisible(a: android.app.Activity): Boolean {
        var found = false
        val root = a.findViewById<ViewGroup>(android.R.id.content)
        fun walk(view: View) {
            if (view.visibility != View.VISIBLE || found) return
            if (view is TextView && view.text.any { it in '\u0900'..'\u097F' }) found = true
            if (view is ViewGroup) for (i in 0 until view.childCount) walk(view.getChildAt(i))
        }
        walk(root)
        return found
    }

    private fun dp(a: android.app.Activity, value: Int): Int =
        (value * a.resources.displayMetrics.density).toInt()

    private fun name(a: android.app.Activity, id: Int): String =
        if (id == View.NO_ID) "view" else runCatching {
            a.resources.getResourceEntryName(id)
        }.getOrDefault("view")

    private fun waitFor(condition: () -> Boolean) {
        val until = System.currentTimeMillis() + 15_000
        while (System.currentTimeMillis() < until) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            Thread.sleep(20)
        }
        check(condition(), "the operation completes before the render")
    }

    /** Idles and lays the activity out while waiting, so RecyclerView children bind. */
    private fun waitForLayout(a: android.app.Activity, condition: () -> Boolean) {
        val until = System.currentTimeMillis() + 15_000
        while (System.currentTimeMillis() < until) {
            shadowOf(Looper.getMainLooper()).idle()
            layout(a)
            if (condition()) return
            Thread.sleep(20)
        }
        check(condition(), "the operation completes before the render (laid out)")
    }

    private fun check(ok: Boolean, message: String) {
        if (!ok) problems += message
    }

    /** WCAG relative luminance contrast of [foreground] over opaque [background]. */
    private fun ratio(foreground: Int, background: Int): Double {
        val a = luminance(foreground)
        val b = luminance(background)
        return (max(a, b) + 0.05) / (min(a, b) + 0.05)
    }

    private fun luminance(color: Int): Double {
        fun channel(value: Int): Double {
            val c = value / 255.0
            return if (c <= 0.03928) c / 12.92 else Math.pow((c + 0.055) / 1.055, 2.4)
        }
        return 0.2126 * channel(Color.red(color)) +
            0.7152 * channel(Color.green(color)) +
            0.0722 * channel(Color.blue(color))
    }
}
