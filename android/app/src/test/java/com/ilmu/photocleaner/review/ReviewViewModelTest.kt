package com.ilmu.photocleaner.review

import com.ilmu.photocleaner.data.DeletionResult
import com.ilmu.photocleaner.data.GrayThumbnail
import com.ilmu.photocleaner.data.PhotoRepository
import com.ilmu.photocleaner.data.rust.PhotoAnalyzer
import com.ilmu.photocleaner.data.rust.RustEngine
import com.ilmu.photocleaner.data.room.CachedClassification
import com.ilmu.photocleaner.data.room.ClassificationCache
import com.ilmu.photocleaner.domain.Album
import com.ilmu.photocleaner.domain.Photo
import com.ilmu.photocleaner.domain.PhotoSignals
import com.ilmu.photocleaner.domain.ReviewScope
import com.ilmu.photocleaner.domain.SwipeDecision
import com.ilmu.photocleaner.domain.SwipeDirection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ReviewViewModelTest {

    private val testDispatcher = UnconfinedTestDispatcher()
    private lateinit var repository: FakePhotoRepository
    private lateinit var viewModel: ReviewViewModel
    private val emittedOneShots = mutableListOf<ReviewOneShot>()
    private var collectJob: Job? = null

    private val photos = listOf(
        Photo(1L, "content://media/1", 1_000L, 1_000L, "one.jpg", 100L),
        Photo(2L, "content://media/2", 2_000L, 2_000L, "two.jpg", 200L),
        Photo(3L, "content://media/3", 3_000L, 3_000L, "three.jpg", 300L),
    )

    private val albums = listOf(
        Album(10L, "Camera", 2, "content://media/1"),
        Album(20L, "WhatsApp Images", 1, "content://media/3"),
    )

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        repository = FakePhotoRepository(
            albumsResult = Result.success(albums),
            loadResult = Result.success(photos),
        )
        viewModel = ReviewViewModel(repository, InstantAnalyzer, IdentityEngine, NoopClassificationCache, defaultDispatcher = testDispatcher)
        collectJob = CoroutineScope(testDispatcher).launch {
            viewModel.oneShots.collect { emittedOneShots += it }
        }
    }

    @After
    fun tearDown() {
        collectJob?.cancel()
        Dispatchers.resetMain()
    }

    private fun grantPermissionAndLoad() {
        viewModel.onEvent(ReviewEvent.PermissionsChanged(true))
    }

    /** Grants permission and enters a review session for [album] (all photos if null). */
    private fun startSession(album: Album?) {
        grantPermissionAndLoad()
        val scope = if (album == null) ReviewScope.Gallery else ReviewScope.Album(album)
        viewModel.onEvent(ReviewEvent.SelectScope(scope))
    }

    @Test
    fun `permissions granted loads albums not photos`() {
        grantPermissionAndLoad()
        val state = viewModel.uiState.value
        assertTrue(state.permissionGranted)
        assertEquals(albums, state.albums)
        assertEquals(albums.sumOf { it.photoCount }, state.galleryPhotoCount)
        assertTrue(state.photos.isEmpty())
        assertFalse(state.isLoading)
    }

    @Test
    fun `selecting album loads its photos and navigates to review`() {
        startSession(albums[0])
        val state = viewModel.uiState.value
        assertEquals(ReviewScope.Album(albums[0]), state.selectedScope)
        assertEquals(photos, state.photos)
        // The album's photo load was filtered to the album (the gallery
        // scan may also have queried with null before/after — expected).
        assertTrue(repository.requestedAlbumIds.contains(10L))
        assertFalse(state.isLoading)
        assertTrue(emittedOneShots.contains(ReviewOneShot.NavigateToReview))
    }

    @Test
    fun `selecting all photos loads whole gallery without album filter`() {
        startSession(null)
        val state = viewModel.uiState.value
        assertEquals(ReviewScope.Gallery, state.selectedScope)
        assertEquals(photos, state.photos)
        assertTrue(repository.requestedAlbumIds.contains(null))
        assertTrue(emittedOneShots.contains(ReviewOneShot.NavigateToReview))
    }

    @Test
    fun `swipe right keeps photo and advances`() {
        startSession(null)
        viewModel.onEvent(ReviewEvent.Swipe(SwipeDirection.RIGHT))
        val state = viewModel.uiState.value
        assertEquals(setOf(1L), state.keptIds)
        assertTrue(state.deletedIds.isEmpty())
        assertEquals(1, state.currentIndex)
        assertEquals(2L, state.currentPhoto?.id)
    }

    @Test
    fun `swipe left marks deletion and stays undoable without popup`() {
        startSession(null)
        viewModel.onEvent(ReviewEvent.Swipe(SwipeDirection.LEFT))
        val state = viewModel.uiState.value
        assertEquals(setOf(1L), state.deletedIds)
        assertTrue(state.keptIds.isEmpty())
        assertEquals(SwipeDecision(1L, SwipeDirection.LEFT), state.lastSwipe)
        // WHY: a snackbar per delete swipe blocked the Apply button; undo is
        // now a persistent app-bar action, so swiping must stay popup-free.
        assertTrue(emittedOneShots.filterIsInstance<ReviewOneShot.ShowSnackbar>().isEmpty())
    }

    @Test
    fun `undo reverts last swipe`() {
        startSession(null)
        viewModel.onEvent(ReviewEvent.Swipe(SwipeDirection.LEFT))
        viewModel.onEvent(ReviewEvent.UndoLastSwipe)
        val state = viewModel.uiState.value
        assertEquals(0, state.currentIndex)
        assertTrue(state.deletedIds.isEmpty())
        assertEquals(1L, state.currentPhoto?.id)
        assertNull(state.lastSwipe)
    }

    @Test
    fun `undo steps back through multiple swipes`() {
        startSession(null)
        viewModel.onEvent(ReviewEvent.Swipe(SwipeDirection.LEFT))   // photo 1 deleted
        viewModel.onEvent(ReviewEvent.Swipe(SwipeDirection.RIGHT))  // photo 2 kept
        viewModel.onEvent(ReviewEvent.Swipe(SwipeDirection.LEFT))   // photo 3 deleted
        viewModel.onEvent(ReviewEvent.UndoLastSwipe)
        viewModel.onEvent(ReviewEvent.UndoLastSwipe)
        val state = viewModel.uiState.value
        // Only the first delete survives; both later swipes were undone.
        assertEquals(1, state.currentIndex)
        assertEquals(setOf(1L), state.deletedIds)
        assertTrue(state.keptIds.isEmpty())
        // Photo 2's swipe was just undone, so it's back on top of the deck.
        assertEquals(2L, state.currentPhoto?.id)
        assertTrue(state.canUndo)
        // The last undo empties the history entirely.
        viewModel.onEvent(ReviewEvent.UndoLastSwipe)
        val final = viewModel.uiState.value
        assertEquals(0, final.currentIndex)
        assertTrue(final.deletedIds.isEmpty())
        assertFalse(final.canUndo)
    }

    @Test
    fun `swiping through whole deck empties it`() {
        startSession(null)
        repeat(photos.size) { viewModel.onEvent(ReviewEvent.Swipe(SwipeDirection.RIGHT)) }
        val state = viewModel.uiState.value
        assertTrue(state.isDeckEmpty)
        assertEquals(3, state.reviewedCount)
        assertEquals(0, state.remainingCount)
    }

    @Test
    fun `apply deletions trashes marked photos and finishes session`() {
        startSession(null)
        viewModel.onEvent(ReviewEvent.Swipe(SwipeDirection.LEFT))
        viewModel.onEvent(ReviewEvent.Swipe(SwipeDirection.RIGHT))
        viewModel.onEvent(ReviewEvent.ApplyDeletions)
        val state = viewModel.uiState.value
        assertEquals(DeletionState.APPLIED, state.deletionState)
        assertTrue(state.finished)
        assertEquals(listOf(photos[0]), repository.trashed)
        assertTrue(emittedOneShots.contains(ReviewOneShot.NavigateToSummary))
    }

    @Test
    fun `load failure surfaces error`() {
        repository.loadResult = Result.failure(IllegalStateException("boom"))
        startSession(null)
        assertEquals("boom", viewModel.uiState.value.error)
    }

    @Test
    fun `album load failure surfaces error`() {
        repository.albumsResult = Result.failure(IllegalStateException("album boom"))
        grantPermissionAndLoad()
        assertEquals("album boom", viewModel.uiState.value.error)
    }

    @Test
    fun `finish review without deletions keeps photos`() {
        startSession(null)
        viewModel.onEvent(ReviewEvent.Swipe(SwipeDirection.LEFT))
        viewModel.onEvent(ReviewEvent.FinishReview)
        val state = viewModel.uiState.value
        assertTrue(state.finished)
        assertTrue(repository.trashed.isEmpty())
        assertFalse(state.deletionsApplied)
    }

    @Test
    fun `restart resets session state`() {
        startSession(albums[0])
        viewModel.onEvent(ReviewEvent.Swipe(SwipeDirection.RIGHT))
        viewModel.onEvent(ReviewEvent.FinishReview)
        viewModel.onEvent(ReviewEvent.Restart)
        val state = viewModel.uiState.value
        assertFalse(state.finished)
        assertEquals(DeletionState.IDLE, state.deletionState)
        assertEquals(0, state.currentIndex)
        assertTrue(state.keptIds.isEmpty())
        // Restart returns to the album picker, not straight into a deck.
        assertNull(state.selectedScope)
        assertTrue(state.photos.isEmpty())
        assertEquals(albums, state.albums)
    }

    private class FakePhotoRepository(
        var albumsResult: Result<List<Album>>,
        var loadResult: Result<List<Photo>>,
        private val trashResult: DeletionResult = DeletionResult.Success,
    ) : PhotoRepository {
        var trashed: List<Photo> = emptyList()

        /** Every album id passed to loadPhotos, in order; null = whole gallery. */
        val requestedAlbumIds = mutableListOf<Long?>()

        override suspend fun loadPhotos(albumId: Long?): Result<List<Photo>> {
            requestedAlbumIds += albumId
            return loadResult
        }

        override suspend fun loadAlbums(): Result<List<Album>> = albumsResult

        override suspend fun trashPhotos(photos: List<Photo>): DeletionResult {
            trashed = photos
            return trashResult
        }

        override suspend fun loadGrayscaleThumbnail(photo: Photo, maxEdgePx: Int): GrayThumbnail? = null

    }

    /** Identity engine stub: score 0, rerank is a no-op. */
    private object IdentityEngine : RustEngine {
        override fun analyzeBatch(images: List<uniffi.photocleaner.FfiGrayImage>, metas: List<uniffi.photocleaner.FfiPhotoMeta>) =
            throw UnsupportedOperationException()
        override fun findDuplicates(hashes: List<ULong>) = emptyList<uniffi.photocleaner.FfiDuplicateGroup>()
        override fun scorePhoto(category: uniffi.photocleaner.Category, confidence: Float, flags: uniffi.photocleaner.FfiFlags) = 0f
        override suspend fun rerankDeck(
            photoIds: List<ULong>,
            embeddings: List<List<Float>>,
            kept: List<List<Float>>,
            deleted: List<List<Float>>,
        ) = photoIds
        override fun similarity(a: List<Float>, b: List<Float>) = 0f
    }

    /** Analyzer used by the pre-analysis tests: instant, error-free, empty results. */
    private object InstantAnalyzer : PhotoAnalyzer {
        override suspend fun analyze(
            photos: List<Photo>,
            onProgress: suspend (analyzed: Int, total: Int) -> Unit,
            onPartialResults: suspend (Map<Long, PhotoSignals>) -> Unit,
        ): Map<Long, PhotoSignals> = photos.associate { photo ->
            photo.id to PhotoSignals(
                photoId = photo.id,
                hash = 0L,
                category = com.ilmu.photocleaner.domain.Category.OTHER,
                flags = com.ilmu.photocleaner.domain.Flags(),
                blurScore = 0f,
                lumaMean = 0f,
                embedding = FloatArray(64),
            )
        }

        override suspend fun flagDuplicates(signals: Map<Long, PhotoSignals>): Map<Long, PhotoSignals> = signals

        override fun hashEmbedding(hash: Long): FloatArray = FloatArray(64)
    }

    /** Cache stub: no rows, accepts every store — persistence is covered elsewhere. */
    private object NoopClassificationCache : ClassificationCache {
        override suspend fun load(modelVersion: Int) = emptyMap<Long, CachedClassification>()
        override suspend fun store(rows: List<CachedClassification>) = Unit
    }
}
