package com.scanwhirl.app.submissionproof

import android.app.Instrumentation
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.SystemClock
import android.view.View
import android.view.WindowManager
import android.view.inspector.WindowInspector
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import androidx.annotation.RequiresApi
import com.scanwhirl.app.R
import java.io.ByteArrayOutputStream
import java.text.NumberFormat
import java.text.ParsePosition

/**
 * Tests actual callbacks in our own empty test Activity and its protected sheet.
 * No pixels captured, no system camera input, and no physical keyboard claim.
 */
@RequiresApi(30)
internal class VolatileFolioSizeUiProbe(
    private val host: Instrumentation,
    private val screen: SubmissionPacketProofActivity
) {
    var stage = "fictional draft initialization"
        private set

    fun run() {
        waitFor { screen.installSizeFlowFixtureIfReady() }
        waitFor { control(screen.findViewById(R.id.packetFolioBuild)) && hasPaper() }
        val draft = onUi {
            checkSecure(screen.window.attributes.flags)
            check(screen.findViewById<View>(R.id.packetFolioLimit)?.isShown == false)
            receipt(R.id.packetFolioSource) to receipt(R.id.packetFolioPosition)
        }

        stage = "opening first size sheet"
        openLimitSheet()
        onUi {
            val root = requireNotNull(sizeSheet())
            check(sheetTitle(root) == screen.getString(R.string.packet_folio_size_limit))
            root.findViewById<EditText>(R.id.packetFolioRecheckLimit).setText("123")
            click(root.findViewById(R.id.swSheetSecondary))
        }
        waitFor { sizeSheet() == null }
        onUi {
            check(draft.first == receipt(R.id.packetFolioSource) && draft.second == receipt(R.id.packetFolioPosition))
            check(hasPaper())
        }

        stage = "canceled draft and invalid cap"
        openLimitSheet()
        onUi {
            val root = requireNotNull(sizeSheet())
            val field = root.findViewById<EditText>(R.id.packetFolioRecheckLimit)
            check(field.text.isEmpty())
            val unit = root.findViewById<TextView>(R.id.packetFolioRecheckUnit)
            check(unit.text.toString() == screen.getString(R.string.packet_folio_unit_kb))
            field.setText("0.0001") // 0.1 byte at this unit: reject, never round or build.
            click(root.findViewById(R.id.swSheetPrimary))
            check(sizeSheet() === root && field.error != null)
            check(draft.first == receipt(R.id.packetFolioSource))
        }

        stage = "valid exact cap and actual result"
        onUi {
            val root = requireNotNull(sizeSheet())
            root.findViewById<EditText>(R.id.packetFolioRecheckLimit).setText("2000")
            click(root.findViewById(R.id.swSheetPrimary))
        }
        waitFor {
            sizeSheet() == null && hasPaper() &&
                receipt(R.id.packetFolioStatus) == screen.getString(R.string.packet_folio_fit_short)
        }
        onUi {
            val numbers = NumberFormat.getIntegerInstance(screen.resources.configuration.locales[0])
            val actualMarker = "{actual}"
            val format = screen.getString(R.string.packet_folio_exact_sizes, actualMarker, numbers.format(2_000_000))
            val (prefix, suffix) = format.split(actualMarker, limit = 2)
            val displayed = receipt(R.id.packetFolioExactSizes)
            check(displayed.startsWith(prefix) && displayed.endsWith(suffix))
            val actualText = displayed.removePrefix(prefix).removeSuffix(suffix)
            val parsedAt = ParsePosition(0)
            val actual = requireNotNull(numbers.parse(actualText, parsedAt)).toLong()
            check(parsedAt.index == actualText.length && actual in 2L..2_000_000L)
            check(draft.first == receipt(R.id.packetFolioSource))
            check(receipt(R.id.packetFolioPosition) == screen.getString(R.string.packet_folio_output_page, 1, 2))
            check(control(screen.findViewById(R.id.packetFolioChangeLimit)))
        }
    }

    private fun openLimitSheet() {
        onUi { click(screen.findViewById(R.id.packetFolioBuild)) }
        waitFor {
            val root = sizeSheet() ?: return@waitFor false
            val flags = (root.layoutParams as? WindowManager.LayoutParams)?.flags ?: return@waitFor false
            checkSecure(flags)
            root.hasWindowFocus() &&
                control(root.findViewById(R.id.swSheetPrimary)) &&
                control(root.findViewById(R.id.swSheetSecondary)) &&
                hasTouchArea(root.findViewById(R.id.packetFolioRecheckLimit)) &&
                control(root.findViewById(R.id.packetFolioRecheckUnit))
        }
    }

    private fun waitFor(predicate: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 12_000L
        while (SystemClock.elapsedRealtime() < deadline) {
            if (onUi(predicate)) return
            SystemClock.sleep(100L)
        }
        error("Timed out waiting for the exact size-flow state")
    }

    private fun <T> onUi(block: () -> T): T {
        var result: Result<T>? = null
        host.runOnMainSync { result = runCatching(block) }
        return requireNotNull(result).getOrThrow()
    }

    private fun sizeSheet(): View? = WindowInspector.getGlobalWindowViews().singleOrNull { root ->
        root.findViewById<EditText>(R.id.packetFolioRecheckLimit)?.isShown == true
    }

    private fun sheetTitle(root: View): String =
        root.findViewById<TextView>(R.id.swSheetTitle).text.toString()

    private fun receipt(id: Int): String = screen.findViewById<TextView>(id)?.text?.toString().orEmpty()
    private fun hasPaper() = screen.findViewById<ImageView>(R.id.packetFolioPaper)?.drawable != null
    private fun checkSecure(flags: Int) = check(flags and WindowManager.LayoutParams.FLAG_SECURE != 0)

    private fun hasTouchArea(view: View?): Boolean {
        if (view == null || !view.isShown || !view.isEnabled) return false
        val visible = Rect()
        val min = (48f * view.resources.displayMetrics.density + 0.5f).toInt()
        return view.getGlobalVisibleRect(visible) && visible.height() >= min && visible.width() >= min &&
            visible.height() == view.height && visible.width() == view.width
    }

    private fun control(view: View?): Boolean = view?.isClickable == true && view.isFocusable && hasTouchArea(view)
    private fun click(view: View?) {
        check(control(view) && requireNotNull(view).performClick())
    }

    companion object {
        internal fun generatedJpeg(color: Int): ByteArray {
            val paper = Bitmap.createBitmap(120, 160, Bitmap.Config.ARGB_8888)
            try {
                paper.eraseColor(color)
                val bytes = ByteArrayOutputStream()
                check(paper.compress(Bitmap.CompressFormat.JPEG, 95, bytes))
                return bytes.toByteArray()
            } finally { paper.recycle() }
        }
    }
}
