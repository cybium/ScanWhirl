package com.scanwhirl.app.ui

import com.scanwhirl.app.model.ScanDocument
import com.scanwhirl.app.store.ScanRepository

internal sealed interface SavedReviewPdfProbe {
    data class Ready(val document: ScanDocument) : SavedReviewPdfProbe
    data object Stale : SavedReviewPdfProbe
    data object Unavailable : SavedReviewPdfProbe
}

internal data class BoundSavedReview(val state: ScanRepository.DraftState, val authorized: ScanDocument?)

/** Retry only a proven revision race. All protection, ownership and readability refusals stay final. */
internal suspend fun resolveSavedReviewSnapshot(
    read: suspend () -> ScanRepository.DraftState,
    probe: (ScanRepository.DraftState) -> SavedReviewPdfProbe
): BoundSavedReview {
    repeat(3) { attempt ->
        val state = read()
        when (val result = probe(state)) {
            is SavedReviewPdfProbe.Ready -> return BoundSavedReview(state, result.document)
            SavedReviewPdfProbe.Unavailable -> return BoundSavedReview(state, null)
            SavedReviewPdfProbe.Stale -> if (attempt == 2) return BoundSavedReview(state, null)
        }
    }
    error("Saved Review attempts exhausted")
}
