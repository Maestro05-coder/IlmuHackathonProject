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
import com.ilmu.photocleaner.domain.ReviewScope
import com.ilmu.photocleaner.domain.SmartAlbum
import com.ilmu.photocleaner.domain.SmartAlbumFlag
import com.ilmu.photocleaner.domain.has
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

    /**
     * Whole-gallery background scan. Album entry pauses it (the photos the
     * user is looking at are analyzed first); it resumes automatically when
     * the album's analysis lands.
     */
    private var scanJob: Job? = null

    /**
     * Total photos in the gallery — the denominator of the ONE global
     * progress figure, maintained across album navigation (never reset).
     */
    private var galleryTotal: Int = 0

    /**
     * The gallery photo list a flag deck filters from; null outside flag
     * sessions. The flag scope never pauses the gallery scan — the deck is
     * fed by exactly what the scan is still producing.
     */
    private var flagScopeGallery: List<Photo>? = null

    private val _uiState = MutableStateFlow(ReviewUiState())
    val uiState: StateFlow<ReviewUiState> = _uiState.asStateFlow()

    private val _oneShots = MutableSharedFlow<ReviewOneShot>(
        extraBufferCapacity = ONE_SHOT_BUFFER,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val oneShots: SharedFlow<ReviewOneShot> = _oneShots.asSharedFlow()

    /**
     * Signals by photo id, kept for the whole session (until permission
     * change or restart). Re-entering an album only analyzes photos not
     * yet classified — the back-out-and-return flow never restarts from 0.
     */
    private val signalsCache = HashMap<Long, PhotoSignals>()

    /** True while a review session is (or was) active, i.e. an album was selected. */
    private var sessionActive = false

    fun onEvent(event: ReviewEvent) {
        when (event) {
            is ReviewEvent.PermissionsChanged -> onPermissionsChanged(event.granted)
            ReviewEvent.ReloadPhotos -> reload()
            is ReviewEvent.SelectScope -> onSelectScope(event.scope)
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
        scanJob?.cancel()
        signalsCache.clear()
        flagScopeGallery = null
        _uiState.update {
            it.copy(
                permissionGranted = granted,
                albums = emptyList(),
                selectedScope = null,
                photos = emptyList(),
                currentIndex = 0,
                keptIds = emptySet(),
                deletedIds = emptySet(),
                swipeHistory = emptyList(),
                signals = emptyMap(),
                isScanning = false,
                scanProgress = 0,
                smartAlbums = emptyList(),
            )
        }
        if (granted) {
            loadAlbums()
            startGalleryScan()
        }
    }

    /** Refreshes the global scan progress from the shared signals cache. */
    private fun refreshScanProgress() {
        if (galleryTotal > 0) {
            val done = signalsCache.size.coerceAtMost(galleryTotal)
            _uiState.update { it.copy(scanProgress = done * 100 / galleryTotal) }
        }
        // Single choke point for the smart-album counts: this runs on every
        // partial result and progress refresh in both scan and album paths.
        refreshSmartAlbums()
    }

    /** Recomputes the smart-album counts from the shared signals cache. */
    private fun refreshSmartAlbums() {
        _uiState.update {
            it.copy(
                smartAlbums = SmartAlbumFlag.entries.map { flag ->
                    SmartAlbum(flag, signalsCache.values.count { s -> s.flags.has(flag) })
                }
            )
        }
        refreshFlagDeck()
    }

    /**
     * Appends newly flagged photos to the end of an active flag deck — the
     * growth path while the gallery scan keeps running behind a flag session.
     *
     * WHY append-only instead of a full reorder: the user is mid-deck
     * (swipes, undo snapshots, in-flight rerank); a full reorder would
     * shuffle photos under their thumb and break undo snapshots. New photos
     * join the end in junk-first order among themselves. Known accepted
     * limitation: an undo after an append restores a snapshot without the
     * appended photos. Re-entering the smart album restores them to the deck.
     */
    private fun refreshFlagDeck() {
        val state = _uiState.value
        val scope = state.selectedScope as? ReviewScope.Flag ?: return
        val gallery = flagScopeGallery ?: return
        if (!sessionActive || state.isLoading) return
        val inDeck = state.photos.mapTo(HashSet()) { it.id }
        val fresh = gallery.filter { photo ->
            photo.id !in inDeck && signalsCache[photo.id]?.flags?.has(scope.flag) == true
        }
        if (fresh.isEmpty()) return
        val freshSignals = fresh.mapNotNull { photo -> signalsCache[photo.id]?.let { photo.id to it } }.toMap()
        // Bump before the update: any in-flight rerank holds a snapshot
        // without the appended photos — the generation check discards it
        // instead of letting it clobber the grown deck.
        deckGeneration++
        _uiState.update { it.copy(photos = it.photos + orderDeck(fresh, freshSignals), signals = it.signals + freshSignals) }
    }

    /**
     * Scans the whole gallery in the background, so any album the user
     * opens later is already classified. Runs once per session and only
     * pays for photos not yet in [signalsCache]; album entry pauses it
     * and [runAnalysis] resumes it when the album's own analysis lands.
     */
    private fun startGalleryScan() {
        if (!_uiState.value.permissionGranted) return
        scanJob?.cancel()
        scanJob = viewModelScope.launch {
            val all = repository.loadPhotos(null).getOrElse { return@launch }
            if (all.size > galleryTotal) galleryTotal = all.size
            refreshScanProgress()
            val todo = all.filter { it.id !in signalsCache }
            if (todo.isEmpty()) {
                _uiState.update { it.copy(isScanning = false, scanProgress = 100) }
                return@launch
            }
            _uiState.update { it.copy(isScanning = true) }
            try {
                val fresh = analyzer.analyze(
                    photos = todo,
                    onProgress = { _, _ -> refreshScanProgress() },
                    // Chunk-granular caching: a paused scan never loses
                    // what it already analyzed.
                    onPartialResults = { partial ->
                        signalsCache.putAll(partial)
                        // WHY flag per chunk: duplicate flags are gallery-wide
                        // relations (a WhatsApp photo can pair with a Camera
                        // one); flagging per chunk keeps the Duplicates count
                        // live during the scan instead of popping in at 100%.
                        // Cost is one findDuplicates over the hash list per
                        // 100-photo chunk — cheap Rust sort/group work.
                        val flagged = analyzer.flagDuplicates(HashMap(signalsCache))
                        signalsCache.clear()
                        signalsCache.putAll(flagged)
                        refreshScanProgress()
                    },
                )
                signalsCache.putAll(fresh)
                // Gallery-wide duplicate detection (duplicates can pair a
                // WhatsApp photo with a Camera one).
                val flagged = analyzer.flagDuplicates(HashMap(signalsCache))
                signalsCache.clear()
                signalsCache.putAll(flagged)
                _uiState.update { it.copy(isScanning = false, scanProgress = 100) }
                // The final cache replace doesn't route through
                // refreshScanProgress — refresh the counts here so the
                // completion flags are updated. This triggers two StateFlow
                // emissions: one for the scan progress completion, and one
                // for the smart albums count refresh.
                refreshSmartAlbums()
            } catch (cancellation: CancellationException) {
                // Paused or replaced — the resuming run picks up the rest.
                throw cancellation
            } catch (throwable: Throwable) {
                _uiState.update { it.copy(isScanning = false) }
            }
        }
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
                    if (albums.sumOf { it.photoCount } > galleryTotal) {
                        galleryTotal = albums.sumOf { it.photoCount }
                    }
                    refreshScanProgress()
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            albums = albums,
                            selectedScope = null,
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

    private fun onSelectScope(scope: ReviewScope?) {
        when (scope) {
            ReviewScope.Gallery -> onSelectAlbum(null)
            is ReviewScope.Album -> onSelectAlbum(scope.album)
            is ReviewScope.Flag -> onSelectFlagScope(scope.flag)
            null -> onSelectAlbum(null)
        }
    }

    /**
     * Builds the deck from the photos the scan has already flagged — the
     * smart-album entry point. The user enters immediately; photos flagged
     * later land via the still-running gallery scan.
     */
    private fun onSelectFlagScope(flag: SmartAlbumFlag) {
        if (_uiState.value.isLoading) return
        sessionActive = true
        sessionGeneration++
        analysisJob?.cancel() // a stale album analysis must never write into this session
        // WHY no scanJob.cancel: album entry pauses the scan because the album
        // needs *different* photos first; a flag deck needs exactly what the
        // scan is still producing — it must keep running (Task 5 appends).
        flagScopeGallery = null
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, error = null, selectedScope = ReviewScope.Flag(flag)) }
            repository.loadPhotos(null)
                .onSuccess { gallery ->
                    flagScopeGallery = gallery
                    val deck = gallery.filter { photo -> signalsCache[photo.id]?.flags?.has(flag) == true }
                    val signals = deck.mapNotNull { photo -> signalsCache[photo.id]?.let { photo.id to it } }.toMap()
                    _uiState.update {
                        it.copy(
                            // WHY isAnalyzing = false: the flag path never runs
                            // runAnalysis, and a cancelled album analysis
                            // rethrows without resetting it — a session
                            // switching here mid-analysis would otherwise keep
                            // the scan overlay and foreground service stuck on.
                            isLoading = false, isAnalyzing = false,
                            photos = orderDeck(deck, signals), signals = signals,
                            currentIndex = 0, keptIds = emptySet(), deletedIds = emptySet(),
                            swipeHistory = emptyList(), deletionState = DeletionState.IDLE, finished = false,
                        )
                    }
                    if (gallery.any { it.id !in signalsCache } && scanJob?.isActive != true) startGalleryScan()
                    _oneShots.tryEmit(ReviewOneShot.NavigateToReview)
                }
                .onFailure { throwable ->
                    _uiState.update {
                        it.copy(
                            // WHY isAnalyzing = false: same stuck-overlay
                            // failure mode as the success path — a cancelled
                            // album analysis rethrows without resetting it.
                            isLoading = false, isAnalyzing = false,
                            error = throwable.message ?: "Could not load photos",
                        )
                    }
                }
        }
    }

    private fun onSelectAlbum(album: Album?) {
        if (_uiState.value.isLoading) return
        // Re-entering the same album: keep any in-flight classification
        // running instead of cancelling it — no restart-from-zero friction.
        val sameAlbum = sessionActive && album?.id == _uiState.value.selectedScope?.let { 
            (it as? ReviewScope.Album)?.album?.id 
        }
        sessionActive = true
        if (!sameAlbum) {
            sessionGeneration++
            analysisJob?.cancel()
            // Pause the gallery scan: what the user is looking at wins.
            // The bar hides while paused; the scan resumes from the cache
            // once the album's analysis lands.
            scanJob?.cancel()
            _uiState.update { it.copy(isScanning = false) }
        }
        viewModelScope.launch {
            // Set the selectedScope based on the album parameter
            val selectedScope = if (album == null) ReviewScope.Gallery else ReviewScope.Album(album)
            _uiState.update { it.copy(isLoading = true, error = null, selectedScope = selectedScope) }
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
                    // If an analysis for this same album is still running,
                    // it will land and reorder the deck itself.
                    val analysisRunning = sameAlbum && analysisJob?.isActive == true
                    if (!analysisRunning) runAnalysis(photos)
                    // The user enters the deck immediately; classification
                    // finishes in the background (see runAnalysis).
                    _oneShots.tryEmit(ReviewOneShot.NavigateToReview)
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
        val scope = _uiState.value.selectedScope
        // Flag scope: full rebuild through the flag path — same reset
        // semantics the other scopes get on reload.
        if (scope is ReviewScope.Flag) {
            onSelectFlagScope(scope.flag)
            return
        }
        val album = (scope as? ReviewScope.Album)?.album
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
     * Runs the Rust analyze pipeline over the photos not yet classified
     * (in-session [signalsCache]) in the background: the user swipes
     * immediately, and the deck is re-ordered junk-first when the results
     * land. Re-entering an album only pays for new photos. Errors never
     * crash the session — the deck loads unclassified instead. A session
     * change cancels and invalidates this work via [sessionGeneration];
     * nothing stale is ever written.
     */
    private fun runAnalysis(photos: List<Photo>) {
        val generation = sessionGeneration
        val todo = photos.filter { it.id !in signalsCache }
        if (todo.isEmpty()) {
            // Everything cached: apply ordering directly, no Rust work.
            val signals = photos.associate { it.id to signalsCache.getValue(it.id) }
            val ordered = orderDeck(photos, signals)
            if (generation == sessionGeneration) {
                _uiState.update {
                    it.copy(
                        signals = signals,
                        photos = ordered,
                        isAnalyzing = false,
                        analysisProgress = 100,
                    )
                }
            }
            // Nothing to analyze for the album: the gallery scan continues.
            startGalleryScan()
            return
        }
        _uiState.update { it.copy(isAnalyzing = true, analysisProgress = 0, error = null) }
        analysisJob = viewModelScope.launch {
            try {
                val fresh = analyzer.analyze(
                    photos = todo,
                    onProgress = { analyzed, total ->
                        _uiState.update {
                            it.copy(
                                analysisProgress = if (total == 0) 100 else analyzed * 100 / total,
                            )
                        }
                    },
                    onPartialResults = { partial ->
                        signalsCache.putAll(partial)
                        refreshScanProgress()
                    },
                )
                signalsCache.putAll(fresh)
                val combined = photos.associate { it.id to signalsCache.getValue(it.id) }
                val flagged = analyzer.flagDuplicates(combined)
                // Score + sort before isAnalyzing flips, so the deck lands
                // in its final junk-first order in one recomposition.
                val ordered = orderDeck(photos, flagged)
                if (generation == sessionGeneration) {
                    _uiState.update {
                        it.copy(
                            signals = flagged,
                            photos = ordered,
                            isAnalyzing = false,
                            analysisProgress = 100,
                        )
                    }
                    // The album's final chunk may add cache entries no
                    // partial delivered, and the scan is paused here — this
                    // is the last count refresh before it resumes.
                    refreshSmartAlbums()
                }
            } catch (cancellation: CancellationException) {
                // A newer session replaced this one — nothing stale is
                // written or shown.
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
                // The album's needs are met — the gallery scan continues
                // with whatever remains. Only for the current session: a
                // superseded run must not race the newer one's flow.
                if (generation == sessionGeneration) startGalleryScan()
            }
        }
    }

    /** Junk-first deck order for [photos] given per-photo [signals]. */
    private fun orderDeck(photos: List<Photo>, signals: Map<Long, PhotoSignals>): List<Photo> =
        photos
            .map { photo -> photo to scoreFor(signals = signals[photo.id]) }
            .sortedByDescending { (_, score) -> score }
            .map { (photo, _) -> photo }

    private fun scoreFor(signals: PhotoSignals?): Float {
        if (signals == null) return 0f
        // Use the ML model confidence when available; fall back to placeholder
        // value when confidence is 0 or when no ML results exist.
        // WHY TODO(clip): 0.5f is a placeholder confidence until a CLIP classifier 
        // replaces the heuristic-only pipeline.
        val confidence = signals.confidence.takeIf { it > 0f } ?: CONFIDENCE_PLACEHOLDER
        return engine.scorePhoto(
            category = uniffi.photocleaner.Category.valueOf(signals.category.name),
            confidence = confidence,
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
        scanJob?.cancel()
        signalsCache.clear()
        flagScopeGallery = null
        deckSnapshots.clear()
        _uiState.update {
            it.copy(
                selectedScope = null,
                photos = emptyList(),
                currentIndex = 0,
                keptIds = emptySet(),
                deletedIds = emptySet(),
                swipeHistory = emptyList(),
                signals = emptyMap(),
                isAnalyzing = false,
                isScanning = false,
                scanProgress = 0,
                smartAlbums = emptyList(),
                deletionState = DeletionState.IDLE,
                finished = false,
            )
        }
        if (_uiState.value.permissionGranted) {
            loadAlbums()
            startGalleryScan()
        }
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
