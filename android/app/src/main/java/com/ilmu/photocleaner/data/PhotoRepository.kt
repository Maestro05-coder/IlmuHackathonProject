package com.ilmu.photocleaner.data

import android.content.IntentSender
import com.ilmu.photocleaner.domain.Album
import com.ilmu.photocleaner.domain.Photo

/** Outcome of a request to move photos to the system trash. */
sealed interface DeletionResult {

    /**
     * The OS requires the user to approve the change via a system dialog.
     * Launch the returned [IntentSender] and report the result back.
     */
    data class ConfirmationRequired(val intentSender: IntentSender) : DeletionResult

    /** Photos were deleted (or trashed) without further user action. */
    data object Success : DeletionResult

    /** Deletion failed — the error message is safe to show to the user. */
    data class Failure(val error: Throwable) : DeletionResult
}

/**
 * Access to the device photo gallery. Implementations must be safe to call
 * from any dispatcher (they switch internally).
 */
interface PhotoRepository {

    /**
     * Loads photos, newest first. [albumId] selects a single album
     * (MediaStore bucket); `null` loads the whole gallery.
     */
    suspend fun loadPhotos(albumId: Long? = null): Result<List<Photo>>

    /**
     * Loads the gallery's albums (Camera, WhatsApp Images, Screenshots, …)
     * with photo counts and a cover thumbnail each, largest album first.
     */
    suspend fun loadAlbums(): Result<List<Album>>

    /**
     * Moves [photos] to the system trash (recoverable). On Android 11+ this
     * usually returns [DeletionResult.ConfirmationRequired]; the caller must
     * launch the returned [IntentSender] and then report the user's decision.
     */
    suspend fun trashPhotos(photos: List<Photo>): DeletionResult

    /**
     * Loads a downsampled, EXIF-upright grayscale thumbnail: row-major u8,
     * longest edge ≤ [maxEdgePx] (default 256 — smaller hurts the dHash,
     * bigger wastes decode time). Returns `null` on decode failure.
     */
    suspend fun loadGrayscaleThumbnail(photo: Photo, maxEdgePx: Int = 256): GrayThumbnail?

    /**
     * True when the photo carries camera EXIF (i.e. it was shot by a camera,
     * not generated like a screenshot or a downloaded meme).
     */
    suspend fun hasCameraExif(photo: Photo): Boolean
}
