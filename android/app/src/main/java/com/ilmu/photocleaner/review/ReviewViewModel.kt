package com.ilmu.photocleaner.review

import android.app.Application
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.ilmu.photocleaner.data.DeletionResult
import com.ilmu.photocleaner.data.MediaStorePhotoRepository
import com.ilmu.photocleaner.data.PhotoRepository
import com.ilmu.photocleaner.domain.SwipeDecision
import com.ilmu.photocleaner.domain.SwipeDirection
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Drives the review session: swipe decisions, undo, and batched
 * (trash-first) deletion. A swipe never deletes immediately — deletions are
 * collected and only executed after the user confirms "Apply".
 */
class ReviewViewModel(
    private val repository: PhotoRepository,
) : ViewModel() {

    private val _uiState = MutableStateFlow(ReviewUiState())
    val uiState: StateFlow<ReviewUiState> = _uiState.asStateFlow()

    private val _oneShots = MutableSharedFlow<ReviewOneShot>(
        extraBufferCapacity = ONE_SHOT_BUFFER,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val oneShots: SharedFlow<ReviewOneShot> = _oneShots.asSharedFlow()

    fun onEvent(event: ReviewEvent) {
        when (event) {
            is ReviewEvent.PermissionsChanged -> onPermissionsChanged(event.granted)
            ReviewEvent.ReloadPhotos -> loadPhotos()
            is ReviewEvent.Swipe -> onSwipe(event.direction)
            ReviewEvent.UndoLastSwipe -> undoLastSwipe()
            ReviewEvent.ApplyDeletions -> applyDeletions()
            is ReviewEvent.DeletionApprovalResult -> onDeletionApprovalResult(event.approved)
            ReviewEvent.FinishReview -> finishReview()
            ReviewEvent.Restart -> restart()
        }
    }

    private fun onPermissionsChanged(granted: Boolean) {
        _uiState.update {
            it.copy(
                permissionGranted = granted,
                photos = emptyList(),
                currentIndex = 0,
                keptIds = emptySet(),
                deletedIds = emptySet(),
                lastSwipe = null,
            )
        }
        if (granted) loadPhotos()
    }

    private fun loadPhotos() {
        if (_uiState.value.isLoading) return
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, error = null) }
            repository.loadPhotos()
                .onSuccess { photos ->
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            photos = photos,
                            currentIndex = 0,
                            keptIds = emptySet(),
                            deletedIds = emptySet(),
                            lastSwipe = null,
                        )
                    }
                }
                .onFailure { throwable ->
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            error = throwable.message ?: "Could not load photos",
                        )
                    }
                }
        }
    }

    private fun onSwipe(direction: SwipeDirection) {
        val state = _uiState.value
        val photo = state.currentPhoto ?: return
        _uiState.update {
            it.copy(
                currentIndex = it.currentIndex + 1,
                keptIds = if (direction == SwipeDirection.RIGHT) it.keptIds + photo.id else it.keptIds,
                deletedIds = if (direction == SwipeDirection.LEFT) it.deletedIds + photo.id else it.deletedIds,
                lastSwipe = SwipeDecision(photo.id, direction),
            )
        }
        if (direction == SwipeDirection.LEFT) {
            _oneShots.tryEmit(
                ReviewOneShot.ShowSnackbar(
                    message = "Marked for deletion",
                    actionLabel = "Undo",
                    action = ReviewEvent.UndoLastSwipe,
                )
            )
        }
    }

    private fun undoLastSwipe() {
        val state = _uiState.value
        val last = state.lastSwipe ?: return
        _uiState.update {
            it.copy(
                currentIndex = (it.currentIndex - 1).coerceAtLeast(0),
                keptIds = it.keptIds - last.photoId,
                deletedIds = it.deletedIds - last.photoId,
                lastSwipe = null,
            )
        }
    }

    private fun applyDeletions() {
        val state = _uiState.value
        if (state.deletionState == DeletionState.IN_PROGRESS) return
        val photosToDelete = state.photos.filter { it.id in state.deletedIds }
        if (photosToDelete.isEmpty()) return

        viewModelScope.launch {
            _uiState.update { it.copy(deletionState = DeletionState.IN_PROGRESS, error = null) }
            when (val result = repository.trashPhotos(photosToDelete)) {
                is DeletionResult.ConfirmationRequired -> {
                    _uiState.update { it.copy(deletionState = DeletionState.AWAITING_APPROVAL) }
                    _oneShots.tryEmit(ReviewOneShot.LaunchDeletionApproval(result.intentSender))
                }

                DeletionResult.Success -> {
                    _uiState.update {
                        it.copy(deletionState = DeletionState.APPLIED, finished = true)
                    }
                    _oneShots.tryEmit(ReviewOneShot.NavigateToSummary)
                }

                is DeletionResult.Failure -> {
                    _uiState.update {
                        it.copy(
                            deletionState = DeletionState.IDLE,
                            error = result.error.message ?: "Deletion failed",
                        )
                    }
                    _oneShots.tryEmit(
                        ReviewOneShot.ShowSnackbar(message = "Could not delete photos")
                    )
                }
            }
        }
    }

    private fun onDeletionApprovalResult(approved: Boolean) {
        if (_uiState.value.deletionState != DeletionState.AWAITING_APPROVAL) return
        if (approved) {
            _uiState.update { it.copy(deletionState = DeletionState.APPLIED, finished = true) }
            _oneShots.tryEmit(ReviewOneShot.NavigateToSummary)
        } else {
            _uiState.update { it.copy(deletionState = DeletionState.IDLE) }
            _oneShots.tryEmit(
                ReviewOneShot.ShowSnackbar(message = "Deletion cancelled — nothing was removed")
            )
        }
    }

    private fun finishReview() {
        if (_uiState.value.finished) return
        _uiState.update { it.copy(finished = true) }
        _oneShots.tryEmit(ReviewOneShot.NavigateToSummary)
    }

    private fun restart() {
        _uiState.update {
            it.copy(
                currentIndex = 0,
                keptIds = emptySet(),
                deletedIds = emptySet(),
                lastSwipe = null,
                deletionState = DeletionState.IDLE,
                finished = false,
            )
        }
        if (_uiState.value.permissionGranted) loadPhotos()
    }

    companion object {
        private const val ONE_SHOT_BUFFER = 16

        fun factory(application: Application): ViewModelProvider.Factory = viewModelFactory {
            initializer { ReviewViewModel(MediaStorePhotoRepository(application)) }
        }
    }
}
