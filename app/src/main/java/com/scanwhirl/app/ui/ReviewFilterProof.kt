package com.scanwhirl.app.ui

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.isVisible
import com.scanwhirl.app.R
import com.scanwhirl.app.ui.kit.SwSheet
import com.scanwhirl.app.ui.kit.SwStyle
import com.scanwhirl.app.ui.kit.SwType
import com.scanwhirl.app.util.ImageTools
import com.scanwhirl.app.util.Prefs
import com.scanwhirl.app.util.ScanFilter
import com.scanwhirl.app.util.SecureView
import java.io.File
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException

/** A read-only inspection of one staged page until the owner explicitly applies the chosen look. */
internal class ReviewFilterProof(
    private val host: Activity,
    private val pageNumber: Int,
    private val initial: ScanFilter,
    private val worker: Executor,
    private val decode: (ScanFilter) -> Bitmap?,
    private val sourceIsCurrent: () -> Boolean,
    private val apply: (ScanFilter) -> Unit,
    private val finished: () -> Unit
) {
    companion object {
        /** Decode one bounded raster from the actual unfiltered staging source. */
        fun decodePage(file: File, target: Int, filter: ScanFilter): Bitmap? {
            var bmp = ImageTools.decodeThumb(file, target) ?: return null
            val longest = maxOf(bmp.width, bmp.height)
            if (longest > target * 5 / 4) {
                val k = target.toFloat() / longest
                val scaled = Bitmap.createScaledBitmap(
                    bmp, (bmp.width * k).toInt().coerceAtLeast(1), (bmp.height * k).toInt().coerceAtLeast(1), true
                )
                if (scaled !== bmp) bmp.recycle()
                bmp = scaled
            }
            if (filter == ScanFilter.ORIGINAL) return bmp
            val filtered = filter.applyTo(bmp)
            if (filtered !== bmp) bmp.recycle()
            return filtered
        }
    }

    private val match = ViewGroup.LayoutParams.MATCH_PARENT
    private val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
    private fun dp(value: Float) = SwStyle.dp(host, value)
    private var selected = initial
    private var showOriginal = false
    private var raw: Bitmap? = null
    private var filtered: Bitmap? = null
    private var failed = false
    @Volatile private var ticket = 0
    private var closed = false
    private lateinit var sheet: SwSheet

    private val picture = ImageView(host).apply {
        id = R.id.museFilterProofImage
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        scaleType = ImageView.ScaleType.FIT_CENTER
    }
    private val loading = ProgressBar(host).apply {
        contentDescription = host.getString(R.string.review_page_loading)
    }
    private val unavailable = SwStyle.text(host, SwType.BODY_SP, SwStyle.color(host, R.color.tok_text)).apply {
        text = host.getString(R.string.review_page_unreadable)
        gravity = Gravity.CENTER
        setPadding(dp(16f), dp(16f), dp(16f), dp(16f))
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val compare = SwStyle.quietAction(host, SwStyle.text(
        host, SwType.BODY_SP, SwStyle.color(host, R.color.tok_text), bold = true
    )).apply {
        id = R.id.museFilterProofCompare
        gravity = Gravity.CENTER
        setOnClickListener {
            if (selected == ScanFilter.ORIGINAL) return@setOnClickListener
            showOriginal = !showOriginal
            showSelection()
        }
    }
    private val choices = linkedMapOf<ScanFilter, TextView>()

    fun show() {
        val body = LinearLayout(host).apply { orientation = LinearLayout.VERTICAL }
        val compact = host.resources.configuration.screenWidthDp < 360 ||
            host.resources.configuration.screenHeightDp < 600
        body.addView(FrameLayout(host).apply {
            background = SwStyle.rounded(host, SwStyle.color(host, R.color.sw_cc_canvas), 12f)
            setPadding(dp(8f), dp(8f), dp(8f), dp(8f))
            addView(picture, FrameLayout.LayoutParams(match, match))
            addView(loading, FrameLayout.LayoutParams(dp(28f), dp(28f), Gravity.CENTER))
            addView(unavailable, FrameLayout.LayoutParams(match, wrap, Gravity.CENTER))
        }, LinearLayout.LayoutParams(match, dp(if (compact) 172f else 248f)))
        body.addView(compare, LinearLayout.LayoutParams(match, wrap).apply { topMargin = dp(8f) })
        body.addView(LinearLayout(host).apply {
            id = R.id.museFilterProofChoices
            orientation = LinearLayout.VERTICAL
            ScanFilter.uiFilters.chunked(3).forEach { filters ->
                addView(LinearLayout(host).apply {
                    orientation = LinearLayout.HORIZONTAL
                    filters.forEachIndexed { i, filter ->
                        addView(choice(filter), LinearLayout.LayoutParams(0, wrap, 1f).apply {
                            if (i > 0) marginStart = dp(6f)
                        })
                    }
                }, LinearLayout.LayoutParams(match, wrap).apply { topMargin = dp(6f) })
            }
        }, LinearLayout.LayoutParams(match, wrap))

        sheet = SwSheet.builder(host)
            .setTitle(host.getString(R.string.muse_filter_proof_title, pageNumber))
            .setContent(body)
            .setSecondary(android.R.string.cancel)
            .setPrimaryStayOpen(R.string.muse_filter_proof_apply) {
                if (canApply() && sourceIsCurrent()) {
                    apply(selected)
                    close()
                } else if (!sourceIsCurrent()) {
                    close()
                }
            }
            .build()
            .setOnDismissListener {
                dispose()
                finished()
            }
        if (SecureView.isSecure(host.window) || Prefs.blockDocScreenshots(host)) sheet.secure()
        update()
        sheet.show()
        showSelection()
    }

    private fun choice(filter: ScanFilter): TextView = SwStyle.text(
        host, SwType.SMALL_SP, SwStyle.color(host, R.color.tok_text), bold = true
    ).apply {
        tag = filter.id
        text = host.getString(if (filter == ScanFilter.ORIGINAL) R.string.muse_filter_proof_original else filter.labelRes)
        gravity = Gravity.CENTER
        minimumHeight = dp(48f)
        isFocusable = true
        isClickable = true
        includeFontPadding = true
        setPadding(dp(6f), dp(6f), dp(6f), dp(6f))
        ViewCompat.setAccessibilityDelegate(this, object : AccessibilityDelegateCompat() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfoCompat) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = android.widget.RadioButton::class.java.name
                info.isCheckable = true
                info.isChecked = host.isSelected
            }
        })
        setOnFocusChangeListener { v, focused ->
            v.foreground = if (focused) SwStyle.focusOutline(host, 10f) else SwStyle.pressRipple(host, 10f)
        }
        foreground = SwStyle.pressRipple(host, 10f)
        setOnClickListener {
            if (selected == filter && !showOriginal && !failed) return@setOnClickListener
            if (selected != filter) filtered = null
            selected = filter
            showOriginal = false
            showSelection()
        }
        choices[filter] = this
    }

    private fun canApply(): Boolean =
        !closed && !showOriginal && selected != initial && (if (selected == ScanFilter.ORIGINAL) raw != null else filtered != null)

    private fun update() {
        val lookingAt = if (showOriginal) ScanFilter.ORIGINAL else selected
        val bitmap = if (lookingAt == ScanFilter.ORIGINAL) raw else filtered
        picture.setImageBitmap(bitmap)
        picture.contentDescription = if (bitmap == null) null else host.getString(
            R.string.muse_filter_proof_shown,
            host.getString(if (lookingAt == ScanFilter.ORIGINAL) R.string.muse_filter_proof_original else lookingAt.labelRes)
        )
        picture.importantForAccessibility = if (bitmap != null) {
            View.IMPORTANT_FOR_ACCESSIBILITY_YES
        } else {
            View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        loading.isVisible = bitmap == null && !failed
        unavailable.isVisible = bitmap == null && failed
        val canCompare = selected != ScanFilter.ORIGINAL
        compare.isEnabled = canCompare
        compare.isFocusable = canCompare
        compare.isClickable = canCompare
        compare.alpha = if (canCompare) 1f else 0.68f
        compare.setText(when {
            !canCompare -> R.string.muse_filter_proof_original
            showOriginal -> R.string.muse_filter_proof_show_filter
            else -> R.string.muse_filter_proof_show_original
        })
        choices.forEach { (filter, view) ->
            view.isSelected = selected == filter
            view.background = SwStyle.rounded(host, SwStyle.color(host, R.color.tok_surface_2), 10f,
                stroke = SwStyle.color(host, if (view.isSelected) R.color.tok_accent else R.color.tok_hairline_functional),
                strokeDp = if (view.isSelected) 2f else 1f)
            view.setTypeface(view.typeface, if (view.isSelected) Typeface.BOLD else Typeface.NORMAL)
        }
        sheet.setPrimaryEnabled(canApply())
    }

    private fun showSelection() {
        if (!sourceIsCurrent()) {
            close()
            return
        }
        val requested = if (showOriginal) ScanFilter.ORIGINAL else selected
        val token = ++ticket
        failed = false
        update()
        if (if (requested == ScanFilter.ORIGINAL) raw != null else filtered != null) return
        try {
            worker.execute {
                // Skip superseded queued work before obtaining its raster. A result that was
                // already running can only appear under the exact same selection.
                if (ticket != token) return@execute
                val decoded = try {
                    decode(requested)
                } catch (_: Exception) {
                    null
                } catch (_: OutOfMemoryError) {
                    null
                }
                host.runOnUiThread {
                    if (ticket != token || closed || !sheet.isShowing || host.isDestroyed) {
                        decoded?.recycle() // Never attached to a drawable.
                        return@runOnUiThread
                    }
                    if (!sourceIsCurrent()) {
                        decoded?.recycle()
                        close()
                        return@runOnUiThread
                    }
                    if (requested == ScanFilter.ORIGINAL) raw = decoded else filtered = decoded
                    failed = decoded == null
                    update()
                }
            }
        } catch (_: RejectedExecutionException) {
            failed = true
            update()
        }
    }

    fun close() {
        dispose()
        if (::sheet.isInitialized && sheet.isShowing) sheet.dismiss()
    }

    private fun dispose() {
        if (closed) return
        closed = true
        ticket++
        picture.setImageDrawable(null)
        // These might still be referenced by an in-flight hardware draw. Drop ownership
        // rather than manually recycling a raster that was attached to the window.
        filtered = null
        raw = null
    }
}
