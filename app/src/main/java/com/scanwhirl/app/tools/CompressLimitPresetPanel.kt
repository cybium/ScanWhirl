package com.scanwhirl.app.tools

import android.content.Context
import android.util.AtomicFile
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.scanwhirl.app.R
import com.scanwhirl.app.ui.kit.SwSheet
import com.scanwhirl.app.ui.kit.SwSheetCommand
import com.scanwhirl.app.ui.kit.SwSheetCommandGroup
import com.scanwhirl.app.ui.kit.SwStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileNotFoundException

/** One private, optional setting. No recent-tool history, document identity or automated action. */
internal class CompressLimitPresetStore(context: Context) {
    private val file = File(context.noBackupFilesDir, "compress-limit-preset")
    private val atomic = AtomicFile(file)

    fun load(): Long? = synchronized(lock) {
        try {
            atomic.openRead().use { CompressLimitRecord.read(it, CompressTarget.MAX_BYTES) }
        } catch (_: FileNotFoundException) {
            null
        }
    }

    fun save(bytes: Long, expected: Long?): Boolean = synchronized(lock) {
        if (load() != expected) return@synchronized false
        val stream = atomic.startWrite()
        try {
            CompressLimitRecord.write(stream, bytes, CompressTarget.MAX_BYTES)
            atomic.finishWrite(stream)
        } catch (failure: Exception) {
            atomic.failWrite(stream)
            throw failure
        }
        load() == bytes
    }

    fun forget(expected: Long): Boolean = synchronized(lock) {
        if (load() != expected) return@synchronized false
        atomic.delete()
        listOf(file, File(file.path + ".bak"), File(file.path + ".new")).none(File::exists)
    }

    private companion object { val lock = Any() }
}

/**
 * Adds settings-only reuse to one already-open Compress sheet. It cannot pick a file or
 * invoke Compress; the only action facing the parent is filling an exact validated byte value.
 */
internal object CompressLimitPresetPanel {
    fun attach(
        activity: AppCompatActivity,
        parent: LinearLayout,
        active: () -> Boolean,
        ordinarySourceStillCurrent: () -> Boolean,
        currentLimit: () -> Long?,
        currentDraftText: () -> String,
        fillOnly: (Long) -> Unit
    ): () -> Unit {
        val button = TextView(activity).apply {
            id = R.id.compressRememberedLimit
            setText(R.string.compress_limit_preset_title)
            setTextColor(SwStyle.color(activity, R.color.tok_text))
            SwStyle.quietAction(activity, this)
        }
        parent.addView(button, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = SwStyle.dp(activity, 8f) })
        var loading = false
        var sheet: SwSheet? = null
        fun feedback(text: Int) {
            if (active()) Toast.makeText(activity, text, Toast.LENGTH_SHORT).show()
        }
        button.setOnClickListener {
            if (!active() || loading || sheet?.isShowing == true) return@setOnClickListener
            loading = true
            activity.lifecycleScope.launch {
                val opened = withContext(Dispatchers.IO) {
                    runCatching {
                        if (!ordinarySourceStillCurrent()) return@runCatching null
                        val store = CompressLimitPresetStore(activity.applicationContext)
                        store to store.load()
                    }
                }
                loading = false
                if (!active()) return@launch
                val (store, saved) = opened.getOrNull() ?: run {
                    feedback(R.string.compress_limit_preset_unavailable)
                    return@launch
                }
                val entered = currentLimit()
                val commands = buildList {
                    if (saved != null) add(SwSheetCommand(
                        "compress:preset_use",
                        activity.getString(R.string.compress_limit_preset_fill, saved)
                    ))
                    if (entered != null && entered != saved) add(SwSheetCommand(
                        "compress:preset_save",
                        activity.getString(R.string.compress_limit_preset_save, entered)
                    ))
                }
                val groups = buildList {
                    if (commands.isNotEmpty()) add(SwSheetCommandGroup(null, commands))
                    if (saved != null) add(SwSheetCommandGroup(null, listOf(SwSheetCommand(
                        "compress:preset_forget",
                        activity.getString(R.string.compress_limit_preset_forget),
                        destructive = true
                    ))))
                }
                val menu = SwSheet.builder(activity)
                    .setTitle(R.string.compress_limit_preset_title)
                    .setMessage(if (groups.isEmpty()) R.string.compress_limit_preset_empty
                        else R.string.compress_limit_preset_settings_only)
                    .build()
                if (com.scanwhirl.app.util.Prefs.blockDocScreenshots(activity) ||
                    (activity.window.attributes.flags and android.view.WindowManager.LayoutParams.FLAG_SECURE) != 0
                ) menu.secure()
                sheet = menu
                var chosen = false
                if (groups.isNotEmpty()) menu.setCommands(groups) { id ->
                    if (chosen || !active()) return@setCommands
                    chosen = true
                    menu.dismiss()
                    if (id == "compress:preset_use" && saved != null) {
                        val unchangedText = currentDraftText()
                        loading = true
                        activity.lifecycleScope.launch {
                            val current = withContext(Dispatchers.IO) {
                                runCatching { ordinarySourceStillCurrent() && store.load() == saved }.getOrDefault(false)
                            }
                            loading = false
                            if (active() && currentDraftText() == unchangedText) {
                                if (current) fillOnly(saved) else feedback(R.string.compress_limit_preset_unavailable)
                            }
                        }
                    } else if ((id == "compress:preset_save" && entered != null) ||
                        (id == "compress:preset_forget" && saved != null)) {
                        loading = true
                        activity.lifecycleScope.launch {
                            val ok = withContext(Dispatchers.IO) {
                                runCatching {
                                    if (id == "compress:preset_save") store.save(requireNotNull(entered), saved)
                                    else store.forget(requireNotNull(saved))
                                }.getOrDefault(false)
                            }
                            loading = false
                            feedback(if (!ok) R.string.compress_limit_preset_unavailable
                                else if (id == "compress:preset_save") R.string.compress_limit_preset_saved
                                else R.string.compress_limit_preset_removed)
                        }
                    }
                }
                menu.show()
            }
        }
        return { sheet?.dismiss() }
    }
}
