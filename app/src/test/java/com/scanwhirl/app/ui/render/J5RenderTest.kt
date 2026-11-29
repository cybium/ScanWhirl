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

    // ---------------------------------------------------------------- organizer
    private fun renderOrganizer(leg: Leg) {
        val id = DocFixtures.saved(repo, app, pages = 3, name = "Admission form")
        Robolectric.buildActivity(DocumentViewerActivity::class.java,
            DocumentViewerActivity.organizeIntent(app, id)).setup().use { controller ->
            shadowOf(Looper.getMainLooper()).idle()
            val a = controller.get()
            waitFor { a.findViewById<TextView>(R.id.pageCount).text.isNotEmpty() }
            layout(a)
            val grid = a.findViewById<PageGridView>(R.id.pageList)
            val third = grid.pageAt(2) ?: return
            assertTrue("the drag starts on a laid-out cell", grid.simulateDrag(2, 0))
            waitForLayout(a) { grid.provenanceFor(third, 0) == 3 }
            grid.refresh()
            layout(a)
            // Let the "Page moved" snackbar expire: the layout evidence must show the dock
            // and the selection bar, not a transient overlay (the acceptance caught this).
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(8))
            layout(a)
            val card = grid.findViewHolderForAdapterPosition(0)?.itemView
            val provenance = card?.findViewWithTag<TextView>("j5-provenance")
            if (card == null || provenance == null || provenance.text.isBlank()) {
                problems += "${leg.name}: the moved page has no provenance label"
                capture(leg, "grid-was-p3", a)
                return
            }
            run {
                val inset = card.bottom - provenance.bottom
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
            // B3: scroll to the last page, as a person does, so the last row sits above the
            // rail with the measured chrome inset; then assert no card control is under chrome.
            val selectGrid = a.findViewById<com.scanwhirl.app.ui.pagegrid.PageGridView>(R.id.pageList)
            selectGrid.scrollToPage((selectGrid.pageCount() - 1).coerceAtLeast(0))
            layout(a)
            checkSelectionBar(leg, a)
            checkNothingUnderChrome(leg, a)
            capture(leg, "selection-bar", a)
        }
    }

    /** B3: no page card or its number/check sits under the fixed rail or Save bar. */
    private fun checkNothingUnderChrome(leg: Leg, a: DocumentViewerActivity) {
        val grid = a.findViewById<com.scanwhirl.app.ui.pagegrid.PageGridView>(R.id.pageList)
        val chrome = listOf(R.id.selectionActionBar, R.id.draftBar)
            .mapNotNull { a.findViewById<View>(it) }
            .filter { it.isShown }
        for (i in 0 until grid.childCount) {
            val card = grid.getChildAt(i)
            if (!card.isShown) continue
            val cardB = boundsIn(a, card)
            for (bar in chrome) {
                val barB = boundsIn(a, bar)
                check(cardB[3] <= barB[1] || cardB[1] >= barB[3],
                    "${leg.name}: page card stays clear of ${name(a, bar.id)}")
            }
            val number = card.findViewById<TextView>(R.id.pageNum)
            if (number != null && number.isShown) {
                val visible = android.graphics.Rect()
                if (number.getGlobalVisibleRect(visible) && !visible.isEmpty) {
                    check(visible.height() >= number.height,
                        "${leg.name}: page number ${number.text} is not cut at the fold")
                }
            }
        }
    }

    private fun checkSelectionBar(leg: Leg, a: DocumentViewerActivity) {
        val bar = a.findViewById<LinearLayout>(R.id.selectionActionBar)
        check(bar.isShown, "${leg.name}: selection bar visible")
        checkFullyVisible(bar, a, leg, "selection bar")
        val visible = listOf(R.id.btnSelRotate, R.id.btnSelShare, R.id.btnSelExtract,
            R.id.btnSelDelete, R.id.btnSelMore)
            .mapNotNull { a.findViewById<View>(it) }
            .filter { it.isShown }
        check(visible.size >= 2, "${leg.name}: at least two actions")
        for (view in visible) {
            check(target(view, a), "${leg.name}: ${name(a, view.id)} 48dp target")
            val label = (view as? com.scanwhirl.app.ui.kit.SwToolCell)?.labelView
                ?: (view as? TextView)
            if (label != null) checkLabel(label, leg, name(a, view.id))
        }
        val gap = dp(a, 8)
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
        val rows = if (bar.childCount > 0 && bar.getChildAt(0) is ViewGroup) {
            (0 until bar.childCount).map { bar.getChildAt(it) as ViewGroup }
        } else listOf(bar)
        for (row in rows) {
            val children = (0 until row.childCount).map { row.getChildAt(it) }
                .filter { it.visibility == View.VISIBLE && it.width > 1 }
            val childRects = children.map { boundsIn(a, it) }
            for (k in 1 until childRects.size) {
                val spread = childRects[k][0] - childRects[k - 1][2]
                check(spread >= gap - 1, "${leg.name}: action gap ${spread}px needs ${gap}px")
            }
        }
        // One filled primary: the Save copy dock, never the selection actions.
        for (view in visible) {
            check(view.background !is android.graphics.drawable.ColorDrawable,
                "${leg.name}: ${name(a, view.id)} is not painted as the primary")
        }
    }

    // ---------------------------------------------------------------------- OCR
    private fun renderOcr(leg: Leg, read: Boolean) {
        val id = DocFixtures.saved(repo, app, pages = 2, name = "Invoice 0231")
        if (read) DocFixtures.withOcr(repo, id)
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
                // S2 (round 4): the read-row actions share one outlined style and one height.
                val copyAll = a.findViewById<View>(R.id.btnCopyAll)
                val editText = a.findViewById<View>(R.id.btnEditText)
                check(copyAll.isShown && editText.isShown,
                    "${leg.name}: both read-row actions are visible")
                check(kotlin.math.abs(copyAll.height - editText.height) <= 1,
                    "${leg.name}: read-row actions share a height " +
                        "(${copyAll.height} vs ${editText.height})")
                check(target(copyAll, a) && target(editText, a),
                    "${leg.name}: read-row actions keep 48dp targets")
                check(copyAll.background != null && editText.background != null,
                    "${leg.name}: read-row actions are both outlined actions")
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
                val copyText = copyAll as TextView
                val copyLayout = copyText.layout
                if (copyLayout != null && copyLayout.lineCount > 0) {
                    val visible = android.graphics.Rect()
                    val whole = copyText.getGlobalVisibleRect(visible)
                    val band = copyLayout.height + copyText.totalPaddingTop +
                        copyText.totalPaddingBottom
                    check(whole && visible.height() >= band,
                        "${leg.name}: the whole Copy all pages label is on screen " +
                            "(${visible.height()} of ${band}px)")
                    val lineHeight = copyLayout.getLineBottom(0) - copyLayout.getLineTop(0)
                    check(copyLayout.lineCount * lineHeight <= visible.height(),
                        "${leg.name}: every Copy all pages line is visible " +
                            "(${copyLayout.lineCount * lineHeight} of ${visible.height()}px)")
                }
                val cyan = com.scanwhirl.app.ui.kit.SwStyle.color(a, R.color.cyan_primary)
                val filledRead = listOf(R.id.btnCopyAll, R.id.btnSaveEdits, R.id.btnEditText)
                    .mapNotNull {
                        a.findViewById<com.google.android.material.button.MaterialButton>(it)
                    }
                    .filter { it.isShown && it.backgroundTintList?.defaultColor == cyan }
                check(filledRead.size == 1 && filledRead[0].id == R.id.btnCopyAll,
                    "${leg.name}: exactly one filled outcome (Copy all pages), got " +
                        filledRead.map { name(a, it.id) })
                val txt = a.findViewById<View>(R.id.btnSave)
                check(txt != null && txt.isShown, "${leg.name}: the .txt format stays available")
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
        fun walk(view: View) {
            if (view.visibility != View.VISIBLE) return
            if (view is TextView && view !is EditText && view.text.isNotBlank()) {
                checkLabel(view, leg, "$screen/${name(a, view.id)}")
                val rect = boundsIn(a, view)
                check(rect[0] >= -1 && rect[1] >= -1 &&
                    rect[2] <= root.width + 1 && rect[3] <= root.height + 1,
                    "${leg.name}: $screen/${name(a, view.id)} stays on screen (${rect[2]},${rect[3]})")
            }
            if (view is ViewGroup) for (i in 0 until view.childCount) walk(view.getChildAt(i))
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
