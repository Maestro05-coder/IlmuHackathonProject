package com.ilmu.photocleaner.review

import com.ilmu.photocleaner.domain.Album
import com.ilmu.photocleaner.domain.CategorySmartAlbum
import com.ilmu.photocleaner.domain.Photo
import com.ilmu.photocleaner.domain.ReviewScope
import com.ilmu.photocleaner.domain.SmartAlbum
import com.ilmu.photocleaner.domain.SwipeDecision
import com.ilmu.photocleaner.domain.badgeLabel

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
    /** Albums found in the gallery (Camera, WhatsApp Images, …), largest first. */
    val albums: List<Album> = emptyList(),
    /** The scope under review; `null` means the whole gallery. */
    val selectedScope: ReviewScope? = null,
    val photos: List<Photo> = emptyList(),
    val currentIndex: Int = 0,
    val keptIds: Set<Long> = emptySet(),
    val deletedIds: Set<Long> = emptySet(),
    /** Every swipe decision this session, oldest first. Undo pops the newest
     * entry, so mistakes can be stepped back one-by-one.
     */
    val swipeHistory: List<SwipeDecision> = emptyList(),
    /** Per-photo analysis results from the Rust core, keyed by photo id. */
    val signals: Map<Long, com.ilmu.photocleaner.domain.PhotoSignals> = emptyMap(),
    /** True while the analyze pipeline is running (before the deck is shown). */
    val isAnalyzing: Boolean = false,
    /** Analysis progress 0–100, shown on the classifying overlay. */
    val analysisProgress: Int = 0,
    /** True while the whole-gallery background scan is running. */
    val isScanning: Boolean = false,
    /** Whole-gallery scan progress 0–100, shown on the home screen bar. */
    val scanProgress: Int = 0,
    /** Smart-album groups (Duplicates, Blurry, …) with live counts from the
     * scan — always all five flags in enum order once populated, counts
     * possibly 0. Home screen renders this.
     */
    val smartAlbums: List<SmartAlbum> = emptyList(),
    /** Category smart-album groups (Food, People, …) with live counts from
     * labeled signals only — always all five album categories in display
     * order once populated, counts possibly 0. Home screen renders this.
     */
    val categorySmartAlbums: List<CategorySmartAlbum> = emptyList(),
    val error: String? = null,
    val deletionState: DeletionState = DeletionState.IDLE,
    val finished: Boolean = false,
) {
    val currentPhoto: Photo?
        get() = photos.getOrNull(currentIndex)

    val totalPhotos: Int
        get() = photos.size

    /** Whole-gallery photo count (sum of album counts), shown on the home screen. */
    val galleryPhotoCount: Int
        get() = albums.sumOf { it.photoCount }

    /** Name of the scope under review, shown in the review screen's app bar. */
    val reviewScopeName: String
        get() = when (selectedScope) {
            is ReviewScope.Album -> selectedScope.album.displayName
            is ReviewScope.Gallery -> "All photos"
            is ReviewScope.Flag -> selectedScope.flag.label
            is ReviewScope.Category -> selectedScope.category.badgeLabel()
            null -> "All photos"
        }

    val reviewedCount: Int
        get() = currentIndex.coerceAtMost(photos.size)

    val remainingCount: Int
        get() = (photos.size - currentIndex).coerceAtLeast(0)

    val isDeckEmpty: Boolean
        get() = photos.isNotEmpty() && currentIndex >= photos.size

    val deletionsApplied: Boolean
        get() = deletionState == DeletionState.APPLIED

    /** The newest swipe decision, or null when nothing is undoable. */
    val lastSwipe: SwipeDecision?
        get() = swipeHistory.lastOrNull()

    /** True while at least one swipe can be undone. */
    val canUndo: Boolean
        get() = swipeHistory.isNotEmpty()
}
