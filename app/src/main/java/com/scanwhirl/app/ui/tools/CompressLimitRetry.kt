package com.scanwhirl.app.ui.tools

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import com.scanwhirl.app.model.ScanDocument
import com.scanwhirl.app.store.ExportAuthorization
import com.scanwhirl.app.tools.CompressTarget

/** A fresh, internal Compress setup for the original and exact cap of a measured run. */
internal data class CompressLimitRetry(
    val sourceId: String,
    val revision: Long,
    val generation: String?,
    val cap: Long
) {
    val capInput: String get() = if (cap >= 1_000 && cap % 1_000 == 0L) "${cap / 1_000} KB" else "$cap B"

    fun matches(doc: ScanDocument?): Boolean =
        doc != null && doc.id == sourceId && doc.revision == revision &&
            doc.contentGeneration == generation && !doc.isLocked && !doc.isVaulted &&
            !ExportAuthorization.isScratchDocument(doc) &&
            ExportAuthorization.quickRefusal(doc, revision, ExportAuthorization.Route.EXPORT_DERIVED) == null

    fun intent(context: Context): Intent =
        ToolSetupActivity.intent(context, "compress", sourceId)
            .putExtra(SOURCE, sourceId)
            .putExtra(REVISION, revision)
            .putExtra(GENERATION, generation)
            .putExtra(CAP, cap)

    companion object {
        private const val SOURCE = "com.scanwhirl.app.compress.retry.SOURCE"
        private const val REVISION = "com.scanwhirl.app.compress.retry.REVISION"
        private const val GENERATION = "com.scanwhirl.app.compress.retry.GENERATION"
        private const val CAP = "com.scanwhirl.app.compress.retry.CAP"

        fun isRequested(intent: Intent): Boolean = intent.hasExtra(CAP)

        fun read(context: Context, intent: Intent?): CompressLimitRetry? {
            if (intent == null || intent.component != ComponentName(context, ToolSetupActivity::class.java) ||
                ToolSetupActivity.toolIdOf(intent) != "compress") return null
            val sourceId = intent.getStringExtra(SOURCE)?.takeIf { it.isNotBlank() } ?: return null
            val revision = intent.getLongExtra(REVISION, 0L).takeIf { it > 0L } ?: return null
            val cap = intent.getLongExtra(CAP, 0L).takeIf { it in 1..CompressTarget.MAX_BYTES } ?: return null
            return CompressLimitRetry(sourceId, revision, intent.getStringExtra(GENERATION), cap)
        }

        fun forSource(doc: ScanDocument, cap: Long?): CompressLimitRetry? =
            cap?.takeIf { it in 1..CompressTarget.MAX_BYTES && doc.revision > 0 }
                ?.let { CompressLimitRetry(doc.id, doc.revision, doc.contentGeneration, it) }
                ?.takeIf { it.matches(doc) }
    }
}
