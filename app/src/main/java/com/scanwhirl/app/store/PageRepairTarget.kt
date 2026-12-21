package com.scanwhirl.app.store

/** Only returned from a verified saved raster page. The index is a label, not its authority. */
internal data class PageRepairTarget(
    val docId: String,
    val pageKey: String,
    val index: Int,
    val basePages: String,
    val draftRevision: Long,
    val draftGeneration: String? = null
)

/** A local undo/redo pair is still a draft. It does not imply any saved output. */
internal data class PageRepairStatus(
    val docId: String,
    val name: String,
    val pageKey: String,
    val index: Int,
    val applied: Boolean,
    val operationId: String = ""
)

internal data class PageRepairSavePin(val generation: String, val revision: Long)
