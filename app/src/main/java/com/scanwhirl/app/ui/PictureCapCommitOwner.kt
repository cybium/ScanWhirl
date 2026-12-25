package com.scanwhirl.app.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.scanwhirl.app.store.PictureCapReview
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Exactly one foreground Save owner across Android configuration recreation. */
internal class PictureCapCommitOwner : ViewModel() {
    sealed interface Status {
        data object Idle : Status
        data object Saving : Status
        data class Finished(val result: PictureCapReview.Save) : Status
        data class Failed(val reason: PictureCapReview.Rejection?) : Status
    }

    private val mutableStatus = MutableStateFlow<Status>(Status.Idle)
    val status = mutableStatus.asStateFlow()

    fun save(review: PictureCapReview, name: String) {
        check(mutableStatus.compareAndSet(Status.Idle, Status.Saving))
        viewModelScope.launch {
            try {
                mutableStatus.value = Status.Finished(review.save(name))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                val committed = runCatching { review.observedCommit() }.getOrNull()
                mutableStatus.value = if (committed != null) Status.Finished(committed)
                    else Status.Failed((failure as? PictureCapReview.Refused)?.reason)
            } catch (_: OutOfMemoryError) {
                val committed = runCatching { review.observedCommit() }.getOrNull()
                mutableStatus.value = if (committed != null) Status.Finished(committed) else Status.Failed(null)
            } finally {
                review.cancel()
            }
        }
    }
}
