package com.ilmu.photocleaner.domain

/**
 * A single gallery photo as loaded from MediaStore.
 * Pure domain model — no Android types.
 */
data class Photo(
    val id: Long,
    /** Content URI as a string so the model stays Android-free. */
    val uri: String,
    /** When the photo was taken (falls back to date-added for e.g. screenshots). */
    val dateTakenMillis: Long,
    /** When the photo was last modified (for ML persistence). */
    val dateModifiedMillis: Long,
    val displayName: String?,
    val sizeBytes: Long,
)

enum class SwipeDirection {
    /** Swipe left — mark the photo for deletion. */
    LEFT,

    /** Swipe right — keep the photo. */
    RIGHT,
}

/** One swipe decision made by the user during a review session. */
data class SwipeDecision(
    val photoId: Long,
    val direction: SwipeDirection,
)
