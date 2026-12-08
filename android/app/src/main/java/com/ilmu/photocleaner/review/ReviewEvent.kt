package com.ilmu.photocleaner.review

import android.content.IntentSender
import com.ilmu.photocleaner.domain.Album
import com.ilmu.photocleaner.domain.ReviewScope
import com.ilmu.photocleaner.domain.SwipeDirection

/** Intent dispatched by the UI, handled by [ReviewViewModel.onEvent]. */
sealed interface ReviewEvent {
    /** Photo access permission state changed (granted or revoked). */
    data class PermissionsChanged(val granted: Boolean) : ReviewEvent

    /** Re-query MediaStore (retry after an error, or refresh after deletions). */
    data object ReloadPhotos : ReviewEvent

    /**
     * The user picked an album, a flag smart album, or the whole gallery (`null`)
     * on the home screen; load its photos and start a review session for it.
     */
    data class SelectScope(val scope: ReviewScope?) : ReviewEvent

    /** The user swiped the current card. */
    data class Swipe(val direction: SwipeDirection) : ReviewEvent

    /** Revert the most recent swipe. */
    data object UndoLastSwipe : ReviewEvent

    /** Start the (confirmed) batch deletion of all photos marked so far. */
    data object ApplyDeletions : ReviewEvent

    /** Result of the system deletion-approval dialog. */
    data class DeletionApprovalResult(val approved: Boolean) : ReviewEvent

    /** End the session without deleting anything. */
    data object FinishReview : ReviewEvent

    /** Return to the start (resets the session and reloads the gallery). */
    data object Restart : ReviewEvent
}

/** One-shot effects emitted by the ViewModel (consumed exactly once). */
sealed interface ReviewOneShot {

    /** Show a snackbar; optionally dispatch [action] when its action is tapped. */
    data class ShowSnackbar(
        val message: String,
        val actionLabel: String? = null,
        val action: ReviewEvent? = null,
    ) : ReviewOneShot

    /** Launch the system dialog that approves the batch deletion. */
    data class LaunchDeletionApproval(val intentSender: IntentSender) : ReviewOneShot

    /** The selected album's photos are loaded — open the review screen. */
    data object NavigateToReview : ReviewOneShot

    /** Navigate to the session summary screen. */
    data object NavigateToSummary : ReviewOneShot
}
