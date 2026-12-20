package com.scanwhirl.app.ui.tools.form

import android.text.InputType
import android.view.View
import android.view.inputmethod.EditorInfo
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import com.scanwhirl.app.R
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.tools.CompressTarget
import com.scanwhirl.app.ui.kit.SwSheet
import com.scanwhirl.app.util.SecureView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A portal size comparison, not an export, PDF validation or promise of portal acceptance. */
internal object FormPdfSizeSheet {
    fun show(
        activity: AppCompatActivity,
        repo: ScanRepository,
        documentId: String,
        onCompressCopy: (Long) -> Unit
    ) {
        val intro = activity.getString(R.string.muse_form_size_intro)
        val sheet = SwSheet.builder(activity)
            .setTitle(R.string.muse_form_size_title)
            .setMessage(intro)
            .setInput(
                hint = activity.getString(R.string.muse_form_size_hint),
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            )
            .build()
        if (SecureView.isSecure(activity.window)) sheet.secure()
        val input = checkNotNull(sheet.inputView)
        input.setSingleLine()
        input.imeOptions = EditorInfo.IME_ACTION_DONE
        sheet.messageView.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        var lookup: Job? = null
        var lookupGeneration = 0

        fun checkSize() {
            if (lookup?.isActive == true) return
            input.error = null
            sheet.secondaryButton.isVisible = false
            val limit = when (val parsed = FormPdfSizeCheck.parseLimit(input.text.toString())) {
                CompressTarget.Result.Blank -> {
                    input.error = activity.getString(R.string.compress_target_required)
                    return
                }
                CompressTarget.Result.Invalid -> {
                    input.error = activity.getString(R.string.muse_form_size_invalid)
                    return
                }
                CompressTarget.Result.Zero -> {
                    input.error = activity.getString(R.string.compress_target_zero)
                    return
                }
                CompressTarget.Result.TooLarge -> {
                    input.error = activity.getString(R.string.compress_target_too_large)
                    return
                }
                is CompressTarget.Result.Bytes -> parsed.value
            }
            val generation = ++lookupGeneration
            sheet.setPrimaryEnabled(false)
            sheet.setMessage(R.string.muse_form_size_working)
            sheet.window?.let { WindowCompat.getInsetsController(it, input).hide(WindowInsetsCompat.Type.ime()) }
            lookup = activity.lifecycleScope.launch {
                try {
                    val measurement = withContext(Dispatchers.IO) {
                        // New handle each time: protection changes, Trash and renames are not
                        // read through the snapshot used to draw the Actions sheet.
                        val doc = runCatching { repo.getDocument(documentId) }.getOrNull()
                        FormPdfSizeCheck.measure(doc)
                    }
                    if (!sheet.isShowing || generation != lookupGeneration) return@launch
                    if (measurement == null) {
                        sheet.setMessage(R.string.muse_form_size_unavailable)
                    } else {
                        val text = activity.getString(
                            if (measurement.fits(limit)) R.string.muse_form_size_fits
                            else R.string.muse_form_size_exceeds,
                            measurement.bytes, limit
                        )
                        sheet.setMessage("$text\n\n$intro")
                        if (!measurement.fits(limit) && measurement.canCompress) {
                            sheet.setSecondary(R.string.muse_form_size_compress_copy) {
                                // Open existing setup only; that sheet has its own explicit submit.
                                onCompressCopy(limit)
                            }
                        }
                    }
                    sheet.messageView.post {
                        if (sheet.isShowing) {
                            val row = sheet.messageView
                            row.requestRectangleOnScreen(android.graphics.Rect(0, 0, row.width, row.height))
                        }
                    }
                } finally {
                    if (sheet.isShowing && generation == lookupGeneration) sheet.setPrimaryEnabled(true)
                }
            }
        }

        input.doAfterTextChanged {
            lookupGeneration++
            lookup?.cancel()
            input.error = null
            sheet.setPrimaryEnabled(true)
            sheet.setMessage(intro)
            sheet.secondaryButton.isVisible = false
        }
        input.setOnEditorActionListener { _, action, _ ->
            if (action != EditorInfo.IME_ACTION_DONE) false else {
                checkSize()
                true
            }
        }
        sheet.setOnDismissListener { lookup?.cancel() }
        sheet.setPrimaryStayOpen(R.string.muse_form_size_check) { checkSize() }
        sheet.show()
    }
}
