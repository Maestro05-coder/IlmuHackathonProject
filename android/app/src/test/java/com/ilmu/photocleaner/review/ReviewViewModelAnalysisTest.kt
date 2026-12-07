package com.ilmu.photocleaner.review

import com.ilmu.photocleaner.data.PhotoRepository
import com.ilmu.photocleaner.data.RgbThumbnail
import com.ilmu.photocleaner.domain.Album
import com.ilmu.photocleaner.domain.Category
import com.ilmu.photocleaner.domain.Flags
import com.ilmu.photocleaner.domain.Photo
import com.ilmu.photocleaner.domain.PhotoSignals
import com.ilmu.photocleaner.domain.ReviewScope
import com.ilmu.photocleaner.data.rust.PhotoAnalyzer
import com.ilmu.photocleaner.data.rust.RustEngine
import com.ilmu.photocleaner.data.room.CachedClassification
import com.ilmu.photocleaner.data.room.ClassificationCache
import kotlinx.coroutines.CompletableDeferred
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Identity engine: score 0, rerank returns the input order. */
private object StubEngine : RustEngine {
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

/** Cache stub: no rows, accepts every store — persistence is covered elsewhere. */
private object NoopClassificationCache : ClassificationCache {
    override suspend fun load(modelVersion: Int) = emptyMap<Long, CachedClassification>()
    override suspend fun store(rows: List<CachedClassification>) = Unit
}

/** Fake analyzer: instant signals, optionally throws, records the VM state mid-analysis. */
private class FakeAnalyzer(
    private val throwError: Boolean = false,
    private val gate: CompletableDeferred<Unit>? = null,
) : PhotoAnalyzer {    /** Runs inside [PhotoAnalyzer.analyze] before returning — for observing VM state mid-flight. */
    var duringAnalysis: (() -> Unit)? = null
    var progressCalls = 0
    var analyzeCalls = 0

    override suspend fun analyze(
        photos: List<Photo>,
        onProgress: suspend (analyzed: Int, total: Int) -> Unit,
        onPartialResults: suspend (Map<Long, PhotoSignals>) -> Unit,
    ): Map<Long, PhotoSignals> {
        analyzeCalls++
        gate?.await()
        duringAnalysis?.invoke()
        if (throwError) throw IllegalStateException("analysis exploded")
        onProgress(photos.size, photos.size)
        progressCalls++
        return photos.associate { photo ->
            photo.id to PhotoSignals(
                photoId = photo.id,
                hash = photo.id,
                category = Category.OTHER,
                flags = Flags(),
                blurScore = 0f,
                lumaMean = 128f,
                embedding = FloatArray(64) { -1f },
            )
        }
    }

    override suspend fun flagDuplicates(signals: Map<Long, PhotoSignals>): Map<Long, PhotoSignals> = signals

    override fun hashEmbedding(hash: Long): FloatArray = FloatArray(64) { -1f }
}

@OptIn(ExperimentalCoroutinesApi::class)
class ReviewViewModelAnalysisTest {

    private val testDispatcher = UnconfinedTestDispatcher()
    private lateinit var repository: PhotoRepository
    private lateinit var analyzer: FakeAnalyzer
    private lateinit var viewModel: ReviewViewModel
    private val emittedOneShots = mutableListOf<ReviewOneShot>()
    private var collectJob: Job? = null

    private val photos = listOf(
        Photo(1L, "content://media/1", 1_000L, 1_100L, "one.jpg", 100L),
        Photo(2L, "content://media/2", 2_000L, 2_100L, "two.jpg", 200L),
    )

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        repository = FakePhotoRepositoryStub(photos)
        analyzer = FakeAnalyzer()
        viewModel = ReviewViewModel(repository, analyzer, StubEngine, NoopClassificationCache, defaultDispatcher = testDispatcher)
        collectJob = CoroutineScope(testDispatcher).launch {
            viewModel.oneShots.collect { emittedOneShots += it }
        }
    }

    @After
    fun tearDown() {
        collectJob?.cancel()
        Dispatchers.resetMain()
    }

    private fun startSession() {
        viewModel.onEvent(ReviewEvent.PermissionsChanged(true))
        viewModel.onEvent(ReviewEvent.SelectScope(ReviewScope.Album(Album(10L, "Camera", 2, "content://media/1"))))
    }

    @Test
    fun `after SelectScope completes signals is populated and analysis is done`() {
        startSession()

        val state = viewModel.uiState.value
        assertTrue(state.signals.isNotEmpty())
        assertEquals(2, state.signals.size)
        assertFalse(state.isAnalyzing)
        assertEquals(100, state.analysisProgress)
    }

    @Test
    fun `scan state is visible while scanning and cleared when done`() {
        val gate = CompletableDeferred<Unit>()
        analyzer = FakeAnalyzer(gate = gate)
        viewModel = ReviewViewModel(repository, analyzer, StubEngine, NoopClassificationCache, defaultDispatcher = testDispatcher)
        collectJob = CoroutineScope(testDispatcher).launch {
            viewModel.oneShots.collect { emittedOneShots += it }
        }

        viewModel.onEvent(ReviewEvent.PermissionsChanged(true))
        // The whole-gallery scan is running and visible in the state.
        assertTrue(viewModel.uiState.value.isScanning)

        gate.complete(Unit)
        assertFalse(viewModel.uiState.value.isScanning)
        assertEquals(100, viewModel.uiState.value.scanProgress)
    }

    @Test
    fun `NavigateToReview is emitted before analysis completes`() {
        val gate = CompletableDeferred<Unit>()
        analyzer = FakeAnalyzer(gate = gate)
        viewModel = ReviewViewModel(repository, analyzer, StubEngine, NoopClassificationCache, defaultDispatcher = testDispatcher)
        collectJob = CoroutineScope(testDispatcher).launch {
            viewModel.oneShots.collect { emittedOneShots += it }
        }

        viewModel.onEvent(ReviewEvent.PermissionsChanged(true))
        viewModel.onEvent(ReviewEvent.SelectScope(ReviewScope.Album(Album(10L, "Camera", 2, "content://media/1"))))

        // Analysis is still suspended, but the user must already be navigating.
        assertTrue(viewModel.uiState.value.isAnalyzing)
        assertTrue(emittedOneShots.any { it is ReviewOneShot.NavigateToReview })
        gate.complete(Unit)
    }

    @Test
    fun `re-entering the same album skips re-analysis of classified photos`() {
        startSession()
        val firstCalls = analyzer.analyzeCalls
        val firstProgress = analyzer.progressCalls
        assertTrue(firstProgress > 0)

        // Go back out and pick the same album again.
        viewModel.onEvent(ReviewEvent.SelectScope(ReviewScope.Album(Album(10L, "Camera", 2, "content://media/1"))))

        assertEquals(firstCalls, analyzer.analyzeCalls)
        val state = viewModel.uiState.value
        assertEquals(2, state.signals.size)
        assertFalse(state.isAnalyzing)
        assertTrue(emittedOneShots.count { it is ReviewOneShot.NavigateToReview } >= 2)
    }

    @Test
    fun `re-entering the same album mid-analysis lets the in-flight job finish`() {
        val gate = CompletableDeferred<Unit>()
        analyzer = FakeAnalyzer(gate = gate)
        viewModel = ReviewViewModel(repository, analyzer, StubEngine, NoopClassificationCache, defaultDispatcher = testDispatcher)
        collectJob = CoroutineScope(testDispatcher).launch {
            viewModel.oneShots.collect { emittedOneShots += it }
        }

        viewModel.onEvent(ReviewEvent.PermissionsChanged(true))
        viewModel.onEvent(ReviewEvent.SelectScope(ReviewScope.Album(Album(10L, "Camera", 2, "content://media/1"))))
        assertTrue(viewModel.uiState.value.isAnalyzing)

        // Back out and re-enter while classification is still running.
        viewModel.onEvent(ReviewEvent.SelectScope(ReviewScope.Album(Album(10L, "Camera", 2, "content://media/1"))))
        gate.complete(Unit)

        // Two analyze runs total (gallery scan + this album's), and the
        // re-entry added no third one — no restart from scratch.
        assertEquals(2, analyzer.analyzeCalls)
        assertTrue(viewModel.uiState.value.signals.isNotEmpty())
        assertFalse(viewModel.uiState.value.isAnalyzing)
    }

    @Test
    fun `global scan progress is maintained while entering and switching albums`() {
        startSession()
        assertEquals(100, viewModel.uiState.value.scanProgress)

        // Enter albums, back out, switch — the percentage must never reset.
        viewModel.onEvent(ReviewEvent.SelectScope(ReviewScope.Album(Album(10L, "Camera", 2, "content://media/1"))))
        assertEquals(100, viewModel.uiState.value.scanProgress)
        viewModel.onEvent(ReviewEvent.Restart)
        viewModel.onEvent(ReviewEvent.SelectScope(ReviewScope.Album(Album(20L, "Other", 2, "content://media/2"))))
        assertEquals(100, viewModel.uiState.value.scanProgress)
    }

    @Test
    fun `album analysis advances the global progress`() {
        val gallery = listOf(
            Photo(1L, "content://media/1", 1_000L, 1_001L, "one.jpg", 100L),
            Photo(2L, "content://media/2", 2_000L, 2_001L, "two.jpg", 200L),
            Photo(3L, "content://media/3", 3_000L, 3_001L, "three.jpg", 300L),
        )
        val scanAnalyzer = ScanFakeAnalyzer()
        viewModel = ReviewViewModel(
            ScannableRepository(gallery, albumPhotoIds = listOf(1L, 2L)),
            scanAnalyzer,
            StubEngine,
            NoopClassificationCache,
            defaultDispatcher = testDispatcher,
        )
        collectJob = CoroutineScope(testDispatcher).launch {
            viewModel.oneShots.collect { emittedOneShots += it }
        }

        viewModel.onEvent(ReviewEvent.PermissionsChanged(true))
        // Scan of [1,2,3] suspended mid-flight, photo 1 already cached → 33%.
        assertTrue(viewModel.uiState.value.isScanning)
        assertEquals(33, viewModel.uiState.value.scanProgress)

        // Album entry: analysis of [2] grows the shared cache → at least 66%.
        // (The auto-resumed scan may already have cached more of [3].)
        viewModel.onEvent(ReviewEvent.SelectScope(ReviewScope.Album(Album(10L, "Camera", 2, "content://media/1"))))
        scanAnalyzer.completeAllGates()
        assertEquals(2, viewModel.uiState.value.signals.size)
        assertTrue(viewModel.uiState.value.scanProgress >= 66)

        // The resumed scan finishes the gallery → 100%.
        scanAnalyzer.completeAllGates()
        assertEquals(100, viewModel.uiState.value.scanProgress)
        assertFalse(viewModel.uiState.value.isScanning)
    }

    @Test
    fun `analyzer error sets error but the deck stays navigable with empty signals`() {
        analyzer = FakeAnalyzer(throwError = true)
        viewModel = ReviewViewModel(repository, analyzer, StubEngine, NoopClassificationCache, defaultDispatcher = testDispatcher)
        collectJob = CoroutineScope(testDispatcher).launch {
            viewModel.oneShots.collect { emittedOneShots += it }
        }

        startSession()

        val state = viewModel.uiState.value
        assertNotNull(state.error)
        assertTrue(state.signals.isEmpty())
        assertFalse(state.isAnalyzing)
        // Deck still loaded and navigable — photos are present.
        assertEquals(2, state.photos.size)
        // The user still reaches the review screen.
        assertTrue(emittedOneShots.any { it is ReviewOneShot.NavigateToReview })
    }

    @Test
    fun `selecting another album while analysis runs discards the stale analysis`() {
        val gate = CompletableDeferred<Unit>()
        analyzer = FakeAnalyzer(gate = gate)
        viewModel = ReviewViewModel(repository, analyzer, StubEngine, NoopClassificationCache, defaultDispatcher = testDispatcher)
        collectJob = CoroutineScope(testDispatcher).launch {
            viewModel.oneShots.collect { emittedOneShots += it }
        }

        viewModel.onEvent(ReviewEvent.PermissionsChanged(true))
        viewModel.onEvent(ReviewEvent.SelectScope(ReviewScope.Album(Album(10L, "Camera", 2, "content://media/1"))))
        // Analysis for the first album is suspended mid-flight.
        assertTrue(viewModel.uiState.value.isAnalyzing)

        // The user picks a different album; the stale analysis must never write.
        viewModel.onEvent(ReviewEvent.SelectScope(ReviewScope.Album(Album(20L, "Other", 2, "content://media/2"))))
        gate.complete(Unit)

        val state = viewModel.uiState.value
        assertFalse(state.isAnalyzing)
        // Signals present (from the second album's instant analysis), no error
        // leaked from the cancelled first analysis.
        assertTrue(state.signals.isNotEmpty())
        assertNull(state.error)
    }

    @Test
    fun `no analyzer error means no error text`() {
        startSession()
        assertNull(viewModel.uiState.value.error)
    }

    @Test
    fun `granting permission scans the whole gallery in the background`() {
        val gallery = listOf(
            Photo(1L, "content://media/1", 1_000L, 1_001L, "one.jpg", 100L),
            Photo(2L, "content://media/2", 2_000L, 2_001L, "two.jpg", 200L),
            Photo(3L, "content://media/3", 3_000L, 3_001L, "three.jpg", 300L),
        )
        val scanAnalyzer = ScanFakeAnalyzer(gated = false)
        viewModel = ReviewViewModel(
            ScannableRepository(gallery, albumPhotoIds = listOf(1L, 2L)),
            scanAnalyzer,
            StubEngine,
            NoopClassificationCache,
            defaultDispatcher = testDispatcher,
        )
        collectJob = CoroutineScope(testDispatcher).launch {
            viewModel.oneShots.collect { emittedOneShots += it }
        }

        viewModel.onEvent(ReviewEvent.PermissionsChanged(true))

        val state = viewModel.uiState.value
        // The whole gallery was analyzed, scan finished, no UI was blocked.
        assertEquals(listOf(listOf(1L, 2L, 3L)), scanAnalyzer.batches)
        assertFalse(state.isScanning)
        assertEquals(100, state.scanProgress)
        assertFalse(state.isLoading)
    }

    @Test
    fun `entering an album while the scan runs prioritizes its photos then resumes`() {
        val gallery = listOf(
            Photo(1L, "content://media/1", 1_000L, 1_001L, "one.jpg", 100L),
            Photo(2L, "content://media/2", 2_000L, 2_001L, "two.jpg", 200L),
            Photo(3L, "content://media/3", 3_000L, 3_001L, "three.jpg", 300L),
        )
        val scanAnalyzer = ScanFakeAnalyzer()
        viewModel = ReviewViewModel(
            ScannableRepository(gallery, albumPhotoIds = listOf(1L, 2L)),
            scanAnalyzer,
            StubEngine,
            NoopClassificationCache,
            defaultDispatcher = testDispatcher,
        )
        collectJob = CoroutineScope(testDispatcher).launch {
            viewModel.oneShots.collect { emittedOneShots += it }
        }

        viewModel.onEvent(ReviewEvent.PermissionsChanged(true))
        // Scan of [1,2,3] is suspended mid-flight, having emitted photo 1.
        assertTrue(viewModel.uiState.value.isScanning)

        // The user enters the album: its uncached photos ([2]) are analyzed
        // first — the scan is paused (and shown as paused), not restarted
        // from zero.
        viewModel.onEvent(ReviewEvent.SelectScope(ReviewScope.Album(Album(10L, "Camera", 2, "content://media/1"))))
        assertFalse(viewModel.uiState.value.isScanning)
        scanAnalyzer.completeAllGates()
        assertTrue(emittedOneShots.any { it is ReviewOneShot.NavigateToReview })
        assertEquals(2, viewModel.uiState.value.signals.size)

        // Album analysis done: the scan resumes with only what remains ([3]).
        scanAnalyzer.completeAllGates()
        assertFalse(viewModel.uiState.value.isScanning)
        assertEquals(listOf(listOf(1L, 2L, 3L), listOf(2L), listOf(3L)), scanAnalyzer.batches)
    }
}

/**
 * Scan-shaped fake: optionally one gate per analyze() call (queued),
 * records analyzed photo-id batches, and emits the first photo's results
 * incrementally before suspending — pinning that a paused scan never
 * loses progress.
 */
private class ScanFakeAnalyzer(
    private val gated: Boolean = true,
) : PhotoAnalyzer {
    val batches = mutableListOf<List<Long>>()
    private val gates = ArrayDeque<CompletableDeferred<Unit>>()

    fun completeAllGates() {
        while (gates.isNotEmpty()) {
            gates.removeFirst().complete(Unit)
        }
    }

    override suspend fun analyze(
        photos: List<Photo>,
        onProgress: suspend (analyzed: Int, total: Int) -> Unit,
        onPartialResults: suspend (Map<Long, PhotoSignals>) -> Unit,
    ): Map<Long, PhotoSignals> {
        batches += photos.map { it.id }
        val first = photos.firstOrNull()
        if (first != null) {
            onPartialResults(mapOf(first.id to signalsFor(first)))
        }
        if (gated) {
            val gate = CompletableDeferred<Unit>()
            gates.addLast(gate)
            gate.await()
        }
        onProgress(photos.size, photos.size)
        return photos.associate { it.id to signalsFor(it) }
    }

    override suspend fun flagDuplicates(signals: Map<Long, PhotoSignals>): Map<Long, PhotoSignals> = signals

    override fun hashEmbedding(hash: Long): FloatArray = FloatArray(64) { -1f }

    private fun signalsFor(photo: Photo) = PhotoSignals(
        photoId = photo.id,
        hash = photo.id,
        category = Category.OTHER,
        flags = Flags(),
        blurScore = 0f,
        lumaMean = 128f,
        embedding = FloatArray(64) { -1f },
    )
}

/** Repository with a gallery/album split: [albumPhotoIds] is album 10's subset. */
private class ScannableRepository(
    private val gallery: List<Photo>,
    private val albumPhotoIds: List<Long>,
) : PhotoRepository {
    override suspend fun loadPhotos(albumId: Long?): Result<List<Photo>> =
        Result.success(if (albumId == 10L) gallery.filter { it.id in albumPhotoIds } else gallery)

    override suspend fun loadAlbums(): Result<List<Album>> =
        Result.success(listOf(Album(10L, "Camera", albumPhotoIds.size, "content://media/1")))

    override suspend fun trashPhotos(photos: List<Photo>) =
        com.ilmu.photocleaner.data.DeletionResult.Success

    override suspend fun loadRgbThumbnail(photo: Photo, maxEdgePx: Int): RgbThumbnail? = null
}

/** Minimal repository stub loading a fixed photo list. */
private class FakePhotoRepositoryStub(
    private val photos: List<Photo>,
) : PhotoRepository {
    override suspend fun loadPhotos(albumId: Long?): Result<List<Photo>> = Result.success(photos)

    override suspend fun loadAlbums(): Result<List<Album>> =
        Result.success(listOf(Album(10L, "Camera", 2, "content://media/1")))

    override suspend fun trashPhotos(photos: List<Photo>) =
        com.ilmu.photocleaner.data.DeletionResult.Success

    override suspend fun loadRgbThumbnail(photo: Photo, maxEdgePx: Int): RgbThumbnail? = null

}
