package com.scanwhirl.app.tools

import android.graphics.RectF
import android.net.Uri
import android.text.Editable
import android.text.TextWatcher
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.scanwhirl.app.R
import com.scanwhirl.app.databinding.DialogResizeBinding
import com.scanwhirl.app.store.SafePublish
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.ui.CropView
import com.scanwhirl.app.ui.ExportResultActivity
import com.scanwhirl.app.util.BoundedCopy
import com.scanwhirl.app.util.FormCrop
import com.scanwhirl.app.util.ImageTools
import com.scanwhirl.app.util.SizeUnits
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * Resize tool. The launchers stay in the Activity (they must register before
 * STARTED); this class owns the dialog and the work.
 *
 * FF-R: width x height is now an exact canvas. Crop is the default and uses a
 * movable aspect-locked frame; the alternative aspect-fits the whole picture on
 * white bars. Both preserve the subject's shape. A byte target only changes JPEG
 * quality and an unmet target is reported, never hidden by shrinking pixels.
 * Resize is exact-canvas image preparation, not compression: a valid output is
 * kept at the requested pixels even when its JPEG is larger than the source.
 */
class ResizeFlow(
    private val activity: AppCompatActivity,
    private val repo: ScanRepository,
    private val host: HomeHost,
    /** Injectable so a cancellation test can block an in-flight compute. */
    private val compute: (ByteArray, ExactResize.Options) -> ExactResize.Result =
        { bytes, opts -> ExactResize.process(bytes, opts) }
) {

    fun start(uri: Uri) {
        activity.lifecycleScope.launch {
            try {
                val name = withContext(Dispatchers.IO) { repo.displayNameOf(uri) ?: "image" }
                val copy = FlowUtil.copyPickedImage(activity, uri, name)
                val bytes = try {
                    withContext(Dispatchers.IO) { copy.readBytes() }
                } finally {
                    BoundedCopy.release(copy)
                }
                // EXIF rotation belongs to the source space the crop frame works in.
                val size = try {
                    ExactResize.normalizedSize(bytes)
                } catch (e: IllegalArgumentException) {
                    null
                }
                if (size == null) {
                    failWith(R.string.f8_reason_not_image)
                    return@launch
                }
                showResizeDialog(bytes, size.first, size.second, name)
            } catch (e: BoundedCopy.Refused) {
                val reason = if (e.result == BoundedCopy.Result.TOO_LARGE ||
                    e.result == BoundedCopy.Result.NO_SPACE
                ) R.string.f8_reason_too_large else R.string.f8_reason_unreadable
                failWith(reason)
            } catch (e: ExactResize.TooLargeException) {
                failWith(R.string.f8_reason_too_large)
            } catch (e: OutOfMemoryError) {
                failWith(R.string.f8_reason_too_large)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failWith(R.string.f8_reason_unreadable)
            }
        }
    }

    private fun failWith(@StringRes reason: Int) {
        Toast.makeText(
            activity,
            activity.getString(R.string.resize_failed, activity.getString(reason)),
            Toast.LENGTH_LONG
        ).show()
    }

    private suspend fun showResizeDialog(bytes: ByteArray, origW: Int, origH: Int, name: String) {
        val b = DialogResizeBinding.inflate(activity.layoutInflater)
        b.fileInfo.text = activity.getString(
            R.string.resize_file_info, name, SizeUnits.format(bytes.size.toLong()), origW, origH
        )
        b.editWidth.setText(FlowUtil.intText(origW))
        b.editHeight.setText(FlowUtil.intText(origH))

        // 1.4.0 naming flow B: one editable output name with a fixed .jpg suffix.
        val existingSet = runCatching {
            repo.listDocuments(includeVaulted = true).map { it.name }.toSet()
        }.getOrDefault(emptySet())
        val existingNames = { existingSet }
        val nameField = com.scanwhirl.app.ui.kit.SwNameField.create(
            activity,
            initial = com.scanwhirl.app.ui.tools.ToolNaming.suggestedWithVerb(
                name,
                activity.getString(R.string.tl14_verb_edited),
                existingNames()
            ),
            suffix = ".jpg",
            existingNames = existingNames,
            exceptName = null
        )
        b.resizeNameHost.addView(
            nameField,
            android.widget.LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        // A bounded, EXIF-normalised display copy: CropView works in these pixels
        // and its rect is scaled back to the full source when the work starts.
        val preview = withContext(Dispatchers.IO) {
            ExactResize.decodeNormalized(bytes, 900)
        }
        b.cropPreview.setImage(preview)

        fun currentSize(): Pair<Int, Int> {
            val w = b.editWidth.text.toString().toIntOrNull() ?: origW
            val h = b.editHeight.text.toString().toIntOrNull() ?: origH
            return w to h
        }
        fun refreshFrame() {
            val (w, h) = currentSize()
            if (w in 1..12000 && h in 1..12000) {
                applyAspectFrame(b.cropPreview, preview.width, preview.height, w.toFloat() / h)
            }
            // Text budget: one short helper. The byte-limit explanation sits
            // behind the ⓘ button; the numbers already live in the fields.
            val helper = if (b.resizeModeCrop.isChecked) R.string.resize_crop_helper
            else R.string.resize_borders_helper
            b.helperText.text = activity.getString(helper)
        }
        refreshFrame()

        // Details behind an ⓘ tap, never on the face of the work screen.
        b.btnResizeInfo.setOnClickListener {
            Toast.makeText(activity, R.string.resize_info_detail, Toast.LENGTH_LONG).show()
        }

        b.resizeModeGroup.setOnCheckedChangeListener { _, _ ->
            b.cropPreview.isVisible = b.resizeModeCrop.isChecked
            refreshFrame()
        }

        // V2T T2: one free decimal-KB table across Resize and Compress, in ONE strip row.
        val presetValues = CompressionPresentation.quickTargetKb.associateWith { kb ->
            activity.getString(CompressionPresentation.quickTargetLabel(kb))
        }
        val presetStrip = com.scanwhirl.app.ui.kit.SwToolStrip.chips(activity, emptyList())
        b.presetGroup.addView(presetStrip)
        var suppressPreset = false
        fun presetId(kb: Int): Int = when (kb) {
            20 -> R.id.v2t_quick_20
            50 -> R.id.v2t_quick_50
            100 -> R.id.v2t_quick_100
            else -> R.id.v2t_quick_200
        }
        fun paintPresets(selected: Int?) {
            presetStrip.updateChips(
                CompressionPresentation.quickTargetKb.map { kb ->
                    com.scanwhirl.app.ui.kit.SwToolStrip.ChipItem(
                        icon = null,
                        label = presetValues.getValue(kb),
                        selected = kb == selected
                    ) {
                        suppressPreset = true
                        b.editMaxSize.setText(presetValues.getValue(kb))
                        suppressPreset = false
                        paintPresets(kb)
                    }
                }
            )
            val host = presetStrip.getChildAt(0) as? android.view.ViewGroup ?: return
            val scroller = host.getChildAt(0) as? android.view.ViewGroup ?: return
            val content = scroller.getChildAt(0) as? android.view.ViewGroup ?: return
            CompressionPresentation.quickTargetKb.forEachIndexed { index, kb ->
                content.getChildAt(index)?.id = presetId(kb)
            }
        }
        b.editMaxSize.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (suppressPreset) return
                val text = s?.toString()?.trim().orEmpty()
                paintPresets(presetValues.entries.firstOrNull { it.value.equals(text, true) }?.key)
            }
        })
        paintPresets(null)
        var suppress = false
        val watcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (suppress) return
                suppress = true
                refreshFrame()
                suppress = false
            }
        }
        b.editWidth.addTextChangedListener(watcher)
        b.editHeight.addTextChangedListener(watcher)

        b.btnMinMaxKb.setOnClickListener {
            val (w, h) = currentSize()
            val kb = b.editMaxSize.text?.toString()?.trim()?.let { SizeUnits.parse(it) }
            activity.startActivity(
                ExactResize.formPhotoIntent(
                    activity,
                    w.coerceIn(1, 12000),
                    h.coerceIn(1, 12000),
                    kb?.let { (it / 1000L).toInt().coerceAtLeast(1) }
                )
            )
        }

        b.btnKeepOriginal.setOnClickListener {
            suppress = true
            b.editWidth.setText(FlowUtil.intText(origW))
            b.editHeight.setText(FlowUtil.intText(origH))
            suppress = false
            b.editMaxSize.text?.clear()
            paintPresets(null)
            b.cropPreview.clearImage()
            b.cropPreview.setImage(preview)
            b.resizeModeCrop.isChecked = true
            refreshFrame()
        }

        val sheet = com.scanwhirl.app.ui.kit.SwSheet.builder(activity)
            .setTitle(R.string.resize_title)
            .setContent(b.root)
            .setSecondary(android.R.string.cancel)
            .build()
        sheet.setPrimaryStayOpen(R.string.resize_action) {
            val (w, h) = currentSize()
            if (w !in 1..12000 || h !in 1..12000) {
                Toast.makeText(activity, R.string.resize_invalid_size, Toast.LENGTH_SHORT).show()
                return@setPrimaryStayOpen
            }
            val targetText = b.editMaxSize.text?.toString()
            val target = if (targetText.isNullOrBlank()) null else SizeUnits.parse(targetText)
            if (!targetText.isNullOrBlank() && target == null) {
                Toast.makeText(activity, R.string.resize_invalid_target, Toast.LENGTH_LONG).show()
                return@setPrimaryStayOpen
            }

            // CropView's rect is in the preview's pixels; scale it into the
            // EXIF-normalised full source. Borders mode ignores the frame.
            val cropRect = if (b.resizeModeCrop.isChecked && preview.width > 0 && preview.height > 0) {
                val r = b.cropPreview.getCropRect()
                if (r.width() > 0f && r.height() > 0f) {
                    val sx = origW.toFloat() / preview.width
                    val sy = origH.toFloat() / preview.height
                    android.graphics.RectF(r.left * sx, r.top * sy, r.right * sx, r.bottom * sy)
                } else null
            } else null
            sheet.dismiss()
            doResize(
                bytes, name,
                ExactResize.Options(
                    width = w,
                    height = h,
                    mode = if (b.resizeModeCrop.isChecked) ExactResize.Mode.CROP
                    else ExactResize.Mode.BORDERS,
                    maxBytes = target,
                    cropRect = cropRect
                ),
                outputBase = nameField.finalName().trim().takeIf { it.isNotBlank() }
            )
        }
        sheet.show()
    }

    companion object {
        /** A handful of tries is enough for a genuine same-millisecond name collision. */
        private const val MAX_OUTPUT_DIR_ATTEMPTS = 8

        /**
         * Re-fit the movable frame to a new target aspect. CropView's aspect setter only
         * ever shrinks the current rectangle, so feeding it the intermediate ratios seen
         * while typing a width/height (e.g. 2/4000, then 200/230) collapses the frame to a
         * few pixels; ExactResize then rejects that sub-16px crop as unreadable. Setting
         * the aspect for drag behaviour and then re-seeding the largest centred frame at
         * that aspect keeps the frame usable and the saved crop exact.
         */
        internal fun applyAspectFrame(view: CropView, previewW: Int, previewH: Int, aspect: Float) {
            if (previewW <= 0 || previewH <= 0 || aspect <= 0f || !aspect.isFinite()) return
            view.aspectRatio = aspect
            val frame = view.getCropRect()
            val focus = if (frame.isEmpty) null else RectF(
                frame.centerX() - 0.5f, frame.centerY() - 0.5f,
                frame.centerX() + 0.5f, frame.centerY() + 0.5f
            )
            view.setCropRect(FormCrop.largestCentered(previewW, previewH, aspect, focus))
        }
    }

    /**
     * Every run writes into its own folder under the FileProvider-exposed
     * `cacheDir/documents` tree. The cold-start sweep deletes it, and a second
     * resize can never overwrite the first one's result.
     *
     * Call ONLY from Dispatchers.IO (see [doResize]): a full or unwritable file
     * system must fail fast, never spin or block the main thread. The parent is
     * created once; only a genuine name collision is retried, with a small bound.
     */
    fun resizeOutputDir(cacheDir: File): File = resizeOutputDirNamed(cacheDir) {
        "${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(8)}"
    }

    /** Deterministic candidate generator only for collision regression tests. */
    internal fun resizeOutputDirNamed(cacheDir: File, nextName: () -> String): File {
        val root = File(cacheDir, "documents/resize")
        if (!root.isDirectory && !root.mkdirs() && !root.isDirectory) {
            throw IOException("Cannot create resize output folder: ${root.path}")
        }
        for (attempt in 0 until MAX_OUTPUT_DIR_ATTEMPTS) {
            val candidate = File(root, nextName())
            if (candidate.mkdir()) return candidate
            // A pre-existing folder belongs to another output. Never reuse it:
            // its deterministic file name could otherwise be overwritten.
            if (candidate.isDirectory) continue
            if (!candidate.exists()) {
                // Not a collision: the file system refused the write (e.g. no space).
                throw IOException("Cannot create resize output folder: ${candidate.path}")
            }
        }
        throw IOException("Could not reserve a unique resize output folder")
    }

    /**
     * The one commit for a resize output: stage the real JPEG, decode it and require the exact
     * requested canvas, fsync, then rename (SafePublish checks cancellation immediately before
     * that rename). Exposed to the commit harm test so it can cancel at the boundary.
     */
    internal suspend fun publishResized(file: File, result: ExactResize.Result) {
        SafePublish.publishFile(
            file,
            expectedBytes = result.bytes.size.toLong(),
            verify = { staged ->
                val dims = ImageTools.imageSize(staged.readBytes())
                require(dims != null) { "The resized image is not decodable" }
                require(dims.first == result.width && dims.second == result.height) {
                    "The resized image is ${dims.first}x${dims.second}, " +
                        "expected ${result.width}x${result.height}"
                }
            }
        ) { staged -> staged.writeBytes(result.bytes) }
    }

    internal fun doResize(
        bytes: ByteArray,
        name: String,
        opts: ExactResize.Options,
        outputBase: String? = null
    ): Job {
        val progress = host.showProgress()
        return activity.lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.IO) { compute(bytes, opts) }
                // Resize is exact-canvas image preparation, not compression. A valid
                // result is staged at the requested pixels even when its JPEG grows
                // (or stays equal) relative to the source. Byte growth is not a
                // rejection and never suppresses the output file.
                val dir = withContext(Dispatchers.IO) { resizeOutputDir(activity.cacheDir) }
                val base = FlowUtil.sanitizeFileName(outputBase ?: name).substringBeforeLast('.').ifBlank { "image" }
                // A typed name is the final file name; the old path keeps its canvas suffix so
                // the three-argument callers (contract tests) are unchanged.
                val fileName = if (outputBase != null) "$base.jpg" else "${base}_${result.width}x${result.height}.jpg"
                val file = File(dir, fileName)
                // Stage, verify the real JPEG dimensions, fsync and then rename. A cancelled
                // worker or a truncated encoder never leaves a visible resize output.
                withContext(Dispatchers.IO) { publishResized(file, result) }

                // Report from the saved file, decoded again, not from the request.
                val saved = withContext(Dispatchers.IO) {
                    val raw = file.readBytes()
                    val dims = ImageTools.imageSize(raw)
                    Triple(raw.size.toLong(), dims?.first, dims?.second)
                }
                val warning = if (!result.bytesMet && opts.maxBytes != null) {
                    activity.getString(
                        R.string.resize_target_missed,
                        saved.second ?: result.width, saved.third ?: result.height,
                        SizeUnits.format(opts.maxBytes)
                    )
                } else null
                activity.startActivity(
                    com.scanwhirl.app.ui.tools.ToolResultActivity.intent(activity,
                        com.scanwhirl.app.ui.result.ResultSpec("resize", files = listOf(file),
                            mime = result.mime, beforeBytes = bytes.size.toLong(), note = warning,
                            facts = com.scanwhirl.app.ui.result.ResultSpec.Facts(saved.first,
                                width = saved.second, height = saved.third),
                            outputIdentity = withContext(Dispatchers.IO) {
                                com.scanwhirl.app.ui.tools.ToolResultActivity.captureOutputIdentityBlocking(
                                    activity, emptyList(), listOf(file))
                            }))
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: ExactResize.TooLargeException) {
                failWith(R.string.f8_reason_too_large)
            } catch (e: ExactResize.InsufficientSourceException) {
                failWith(R.string.f8_reason_unreadable)
            } catch (e: OutOfMemoryError) {
                failWith(R.string.f8_reason_too_large)
            } catch (e: IOException) {
                // One short honest line, not a "Resize failed: <raw error>" receipt.
                Toast.makeText(activity, R.string.resize_save_failed, Toast.LENGTH_LONG).show()
            } catch (e: Exception) {
                val reason = if (ImageTools.isTooLargePhoto(e)) R.string.f8_reason_too_large
                else R.string.f8_reason_unreadable
                failWith(reason)
            } finally {
                progress.dismiss()
            }
        }
    }
}
