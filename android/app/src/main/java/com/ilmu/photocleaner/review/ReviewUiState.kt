package com.ilmu.photocleaner.review

import com.ilmu.photocleaner.domain.Photo
import com.ilmu.photocleaner.domain.SwipeDecision

/** Progress of the batch deletion request. */
enum class DeletionState {
    IDLE,
    IN_PROGRESS,
    AWAITING_APPROVAL,
    APPLIED,
}

/**
 * Immutable UI state for the review session. Screen renders this only.
 */
data class ReviewUiState(
    val permissionGranted: Boolean = false,
    val isLoading: Boolean = false,
    val photos: List<Photo> = emptyList(),
    val currentIndex: Int = 0,
    val keptIds: Set<Long> = emptySet(),
    val deletedIds: Set<Long> = emptySet(),
    /** Most recent swipe, undoable until the next swipe. */
    val lastSwipe: SwipeDecision? = null,
    val error: String? = null,
    val deletionState: DeletionState = DeletionState.IDLE,
    val finished: Boolean = false,
) {
    val currentPhoto: Photo?
        get() = photos.getOrNull(currentIndex)

    val totalPhotos: Int
        get() = photos.size

    val reviewedCount: Int
        get() = currentIndex.coerceAtMost(photos.size)

    val remainingCount: Int
        get() = (photos.size - currentIndex).coerceAtLeast(0)

    val isDeckEmpty: Boolean
        get() = photos.isNotEmpty() && currentIndex >= photos.size

    val deletionsApplied: Boolean
        get() = deletionState == DeletionState.APPLIED
}
