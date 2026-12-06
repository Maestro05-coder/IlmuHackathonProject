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
import com.ilmu.photocleaner.data.rust.PhotoAnalyzer
import com.ilmu.photocleaner.data.rust.RustEngine
import com.ilmu.photocleaner.data.rust.RustPhotoAnalyzer
import com.ilmu.photocleaner.data.rust.UniFfiRustEngine
import com.ilmu.photocleaner.domain.Album
import com.ilmu.photocleaner.domain.Photo
import com.ilmu.photocleaner.domain.PhotoSignals
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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
import kotlinx.coroutines.withContext

/**
 * Drives the review session: swipe decisions, undo, and batched
 * (trash-first) deletion. A swipe never deletes immediately — deletions are
 * collected and only executed after the user confirms "Apply".
 */
class ReviewViewModel(
    private val repository: PhotoRepository,
    private val analyzer: PhotoAnalyzer,
    private val engine: RustEngine,
    private val defaultDispatcher: CoroutineDispatcher = Dispatchers.Default,
) : ViewModel() {

    /**
     * Deck order snapshots taken *before* each swipe's rerank. Popped by
     * undo; one push per swipe keeps it bounded to `swipeHistory.size`.
     */
    private val deckSnapshots = ArrayDeque<List<Photo>>()

    /**
     * Bumped on every deck mutation the reranker doesn't cause (undo, swipe).
     * An in-flight rerank captures the value before computing and only applies
     * its result when the value is unchanged — a stale rerank can never
     * overwrite a newer undo (or a newer swipe's rerank).
     */
    private var deckGeneration = 0L

    /**
     * Bumped on every session change (album pick, restart, permission flip).
     * In-flight analysis coroutines capture the value and drop their results
     * when it moved on — a slow first session can never write over a new one.
     */
    private var sessionGeneration = 0L

    /** Handle to the running analysis so a session change can cancel it. */
    private var analysisJob: Job? = null

    private val _uiState = MutableStateFlow(ReviewUiState())
    val uiState: StateFlow<ReviewUiState> = _uiState.asStateFlow()

    private val _oneShots = MutableSharedFlow<ReviewOneShot>(
        extraBufferCapacity = ONE_SHOT_BUFFER,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val oneShots: SharedFlow<ReviewOneShot> = _oneShots.asSharedFlow()

    /** True while a review session is (or was) active, i.e. an album was selected. */
    private var sessionActive = false

    fun onEvent(event: ReviewEvent) {
        when (event) {
            is ReviewEvent.PermissionsChanged -> onPermissionsChanged(event.granted)
            ReviewEvent.ReloadPhotos -> reload()
            is ReviewEvent.SelectAlbum -> onSelectAlbum(event.album)
            is ReviewEvent.Swipe -> onSwipe(event.direction)
            ReviewEvent.UndoLastSwipe -> undoLastSwipe()
            ReviewEvent.ApplyDeletions -> applyDeletions()
            is ReviewEvent.DeletionApprovalResult -> onDeletionApprovalResult(event.approved)
            ReviewEvent.FinishReview -> finishReview()
            ReviewEvent.Restart -> restart()
        }
    }

    private fun onPermissionsChanged(granted: Boolean) {
        sessionActive = false
        sessionGeneration++
        analysisJob?.cancel()
        _uiState.update {
            it.copy(
                permissionGranted = granted,
                albums = emptyList(),
                selectedAlbum = null,
                photos = emptyList(),
                currentIndex = 0,
                keptIds = emptySet(),
                deletedIds = emptySet(),
                swipeHistory = emptyList(),
                signals = emptyMap(),
            )
        }
        if (granted) loadAlbums()
    }

    /**
     * Scans the gallery for albums (Camera, WhatsApp Images, Screenshots, …).
     * Photo rows for a specific album are only loaded once the user picks one.
     */
    private fun loadAlbums() {
        if (_uiState.value.isLoading) return
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, error = null) }
            repository.loadAlbums()
                .onSuccess { albums ->
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            albums = albums,
                            selectedAlbum = null,
                            photos = emptyList(),
                            currentIndex = 0,
                            keptIds = emptySet(),
                            deletedIds = emptySet(),
                            swipeHistory = emptyList(),
                            deletionState = DeletionState.IDLE,
                            finished = false,
                        )
                    }
                }
                .onFailure { throwable ->
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            error = throwable.message ?: "Could not load albums",
                        )
                    }
                }
        }
    }

    private fun onSelectAlbum(album: Album?) {
        if (_uiState.value.isLoading) return
        sessionActive = true
        sessionGeneration++
        analysisJob?.cancel()
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, error = null, selectedAlbum = album) }
            repository.loadPhotos(album?.id)
                .onSuccess { photos ->
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            photos = photos,
                            currentIndex = 0,
                            keptIds = emptySet(),
                            deletedIds = emptySet(),
                            swipeHistory = emptyList(),
                            deletionState = DeletionState.IDLE,
                            finished = false,
                        )
                    }
                    runAnalysis(photos)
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

    /** Re-queries whatever the current screen needs: albums on home, the selected album's photos in review. */
    private fun reload() {
        if (!sessionActive) {
            loadAlbums()
            return
        }
        val album = _uiState.value.selectedAlbum
        if (_uiState.value.isLoading) return
        sessionGeneration++
        analysisJob?.cancel()
        deckSnapshots.clear()
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, error = null) }
            repository.loadPhotos(album?.id)
                .onSuccess { photos ->
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            photos = photos,
                            currentIndex = 0,
                            keptIds = emptySet(),
                            deletedIds = emptySet(),
                            swipeHistory = emptyList(),
                        )
                    }
                    runAnalysis(photos)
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

    /**
     * Runs the Rust analyze pipeline over [photos] before the user reaches
     * the deck: the deck is fully classified AND junk-ordered when it appears.
     * Errors never crash the session — the deck loads unclassified instead.
     * A session change (album pick, restart) cancels and invalidates this
     * work via [sessionGeneration]; nothing stale is ever written.
     */
    private fun runAnalysis(photos: List<Photo>) {
        val generation = sessionGeneration
        _uiState.update { it.copy(isAnalyzing = true, analysisProgress = 0, error = null) }
        analysisJob = viewModelScope.launch {
            try {
                val signals = analyzer.analyze(photos) { analyzed, total ->
                    _uiState.update {
                        it.copy(
                            analysisProgress = if (total == 0) 100 else analyzed * 100 / total,
                        )
                    }
                }
                val flagged = analyzer.flagDuplicates(signals)
                // Score + sort BEFORE isAnalyzing flips, so NavigateToReview
                // (below) is only emitted once the deck is in final order.
                val ordered = photos
                    .map { photo -> photo to scoreFor(signals = flagged[photo.id]) }
                    .sortedByDescending { (_, score) -> score }
                    .map { (photo, _) -> photo }
                if (generation == sessionGeneration) {
                    _uiState.update {
                        it.copy(
                            signals = flagged,
                            photos = ordered,
                            isAnalyzing = false,
                            analysisProgress = 100,
                        )
                    }
                }
            } catch (cancellation: CancellationException) {
                // A newer session replaced this one — its own flow emits
                // NavigateToReview; nothing stale may be written or shown.
                throw cancellation
            } catch (throwable: Throwable) {
                if (generation == sessionGeneration) {
                    _uiState.update {
                        it.copy(
                            signals = emptyMap(),
                            isAnalyzing = false,
                            error = throwable.message ?: "Could not classify photos",
                        )
                    }
                }
            } finally {
                // The user always reaches the deck, classified or not — but
                // only for the session that is still current.
                if (generation == sessionGeneration) {
                    _oneShots.tryEmit(ReviewOneShot.NavigateToReview)
                }
            }
        }
    }

    private fun scoreFor(signals: PhotoSignals?): Float {
        if (signals == null) return 0f
        // WHY TODO(clip): 0.5f is a placeholder confidence until a CLIP
        // classifier replaces the heuristic-only pipeline.
        return engine.scorePhoto(
            category = uniffi.photocleaner.Category.valueOf(signals.category.name),
            confidence = CONFIDENCE_PLACEHOLDER,
            flags = uniffi.photocleaner.FfiFlags(
                blurry = signals.flags.blurry,
                tooDark = signals.flags.tooDark,
                tooBright = signals.flags.tooBright,
                duplicate = signals.flags.duplicate,
                nearDuplicate = signals.flags.nearDuplicate,
            ),
        )
    }

    private fun embeddingFor(signals: PhotoSignals?): List<Float> =
        analyzer.hashEmbedding(signals?.hash ?: 0L).toList()

    private fun onSwipe(direction: SwipeDirection) {
        val state = _uiState.value
        val photo = state.currentPhoto ?: return
        // WHY no snackbar here: a popup after every left swipe overlays the
        // Keep/Delete/Apply buttons for ~4s each, blocking them. Undo is a
        // persistent app-bar action instead (see ReviewScreen).
        // Snapshot the exact deck order so undo can restore it verbatim.
        deckSnapshots.addLast(state.photos)
        deckGeneration++
        _uiState.update {
            it.copy(
                currentIndex = it.currentIndex + 1,
                keptIds = if (direction == SwipeDirection.RIGHT) it.keptIds + photo.id else it.keptIds,
                deletedIds = if (direction == SwipeDirection.LEFT) it.deletedIds + photo.id else it.deletedIds,
                swipeHistory = it.swipeHistory + SwipeDecision(photo.id, direction),
            )
        }
        rerankRemainingDeck()
    }

    /**
     * Feeds every label so far into the Rust reranker and re-orders the
     * remaining deck. Runs off the main thread; a rerank failure leaves the
     * deck as-is (worst case: unpersonalized order, never a crash).
     */
    private fun rerankRemainingDeck() {
        val generation = deckGeneration
        viewModelScope.launch(defaultDispatcher) {
            try {
                val state = _uiState.value
                val viewed = state.photos.take(state.currentIndex)
                val remaining = state.photos.drop(state.currentIndex)
                if (remaining.isEmpty()) return@launch
                val ordered = run {
                    val remainingIds = remaining.map { it.id.toULong() }
                    val embeddings = remaining.map { embeddingFor(state.signals[it.id]) }
                    val kept = viewed.filter { it.id in state.keptIds }
                        .map { embeddingFor(state.signals[it.id]) }
                    val deleted = viewed.filter { it.id in state.deletedIds }
                        .map { embeddingFor(state.signals[it.id]) }
                    val reranked = engine.rerankDeck(remainingIds, embeddings, kept, deleted)
                    val byId = remaining.associateBy { it.id }
                    // Trust the engine's order; keep any photos it dropped at
                    // the end so nothing silently disappears from the deck.
                    val orderedById = reranked.mapNotNull { byId[it.toLong()] }
                    orderedById + remaining.filter { photo -> orderedById.none { it.id == photo.id } }
                }
                // A newer undo (or swipe) superseded this rerank — drop it.
                if (generation != deckGeneration) return@launch
                _uiState.update {
                    it.copy(photos = viewed + ordered)
                }
            } catch (_: Throwable) {
                // Deck stays in its current order.
            }
        }
    }

    /**
     * Reverts the most recent swipe: steps the deck back and clears that
     * photo's keep/delete mark. Repeatable — each tap undoes one more swipe
     * back to the start of the session.
     */
    private fun undoLastSwipe() {
        val last = _uiState.value.lastSwipe ?: return
        // Restore the exact deck order captured before the swipe's rerank.
        val snapshot = deckSnapshots.removeLastOrNull() ?: _uiState.value.photos
        deckGeneration++
        _uiState.update {
            it.copy(
                photos = snapshot,
                currentIndex = (it.currentIndex - 1).coerceAtLeast(0),
                keptIds = it.keptIds - last.photoId,
                deletedIds = it.deletedIds - last.photoId,
                swipeHistory = it.swipeHistory.dropLast(1),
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
        sessionActive = false
        sessionGeneration++
        analysisJob?.cancel()
        deckSnapshots.clear()
        _uiState.update {
            it.copy(
                selectedAlbum = null,
                photos = emptyList(),
                currentIndex = 0,
                keptIds = emptySet(),
                deletedIds = emptySet(),
                swipeHistory = emptyList(),
                signals = emptyMap(),
                isAnalyzing = false,
                deletionState = DeletionState.IDLE,
                finished = false,
            )
        }
        if (_uiState.value.permissionGranted) loadAlbums()
    }

    companion object {
        private const val ONE_SHOT_BUFFER = 16

        // WHY TODO(clip): placeholder confidence — no real classifier yet.
        private const val CONFIDENCE_PLACEHOLDER = 0.5f

        fun factory(application: Application): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val repository = MediaStorePhotoRepository(application)
                ReviewViewModel(
                    repository,
                    RustPhotoAnalyzer(repository),
                    UniFfiRustEngine(),
                )
            }
        }
    }
}
