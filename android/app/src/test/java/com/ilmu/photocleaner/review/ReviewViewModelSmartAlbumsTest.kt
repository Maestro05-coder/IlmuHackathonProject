package com.ilmu.photocleaner.review

import com.ilmu.photocleaner.data.ClassificationModelVersion
import com.ilmu.photocleaner.data.PhotoRepository
import com.ilmu.photocleaner.data.rust.PhotoAnalyzer
import com.ilmu.photocleaner.data.rust.RustEngine
import com.ilmu.photocleaner.data.room.CachedClassification
import com.ilmu.photocleaner.data.room.ClassificationCache
import com.ilmu.photocleaner.domain.Album
import com.ilmu.photocleaner.domain.Category
import com.ilmu.photocleaner.domain.Flags
import com.ilmu.photocleaner.domain.Photo
import com.ilmu.photocleaner.domain.PhotoSignals
import com.ilmu.photocleaner.domain.ReviewScope
import com.ilmu.photocleaner.domain.SmartAlbumFlag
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Scan-shaped fake with configurable per-photo flags and duplicate marking. */
private class FlagsFakeAnalyzer(
    private val flagsByPhotoId: Map<Long, Flags>,
    private val duplicateIds: Set<Long> = emptySet(),
    private val gate: CompletableDeferred<Unit>? = null,
    override val categorizes: Boolean = false,
) : PhotoAnalyzer {

    /** Photo-id batches handed to [analyze] — pins what was (re-)analyzed. */
    val batches = mutableListOf<List<Long>>()

    override suspend fun analyze(
        photos: List<Photo>,
        onProgress: suspend (Int, Int) -> Unit,
        onPartialResults: suspend (Map<Long, PhotoSignals>) -> Unit,
    ): Map<Long, PhotoSignals> {
        batches += photos.map { it.id }
        val first = photos.firstOrNull()
        if (first != null) onPartialResults(mapOf(first.id to signalsFor(first)))   // incremental delivery before the gate
        gate?.await()
        onProgress(photos.size, photos.size)
        return photos.associate { it.id to signalsFor(it) }
    }

    override suspend fun flagDuplicates(signals: Map<Long, PhotoSignals>): Map<Long, PhotoSignals> {
        return signals.mapValues { (id, s) ->
            if (id in duplicateIds) s.copy(flags = s.flags.copy(duplicate = true)) else s
        }
    }

    override fun hashEmbedding(hash: Long): FloatArray = FloatArray(64) { -1f }

    private fun signalsFor(photo: Photo) = PhotoSignals(
        photoId = photo.id, hash = photo.id, category = Category.OTHER,
        flags = flagsByPhotoId[photo.id] ?: Flags(), blurScore = 0f, lumaMean = 128f,
        embedding = FloatArray(64) { -1f },
    )
}

/**
 * Scan-shaped fake with configurable per-photo ML categories, mirroring
 * [FlagsFakeAnalyzer]. Absent ids are unlabeled (OTHER, confidence 0f).
 */
private class CategoryFakeAnalyzer(
    /** id → (category, confidence); the pair alone decides labeled-or-not. */
    private val labelsByPhotoId: Map<Long, Pair<Category, Float>>,
    private val gate: CompletableDeferred<Unit>? = null,
) : PhotoAnalyzer {

    /** Photo-id batches handed to [analyze] — pins what was (re-)analyzed. */
    val batches = mutableListOf<List<Long>>()

    override suspend fun analyze(
        photos: List<Photo>,
        onProgress: suspend (Int, Int) -> Unit,
        onPartialResults: suspend (Map<Long, PhotoSignals>) -> Unit,
    ): Map<Long, PhotoSignals> {
        batches += photos.map { it.id }
        val first = photos.firstOrNull()
        if (first != null) onPartialResults(mapOf(first.id to signalsFor(first)))   // incremental delivery before the gate
        gate?.await()
        onProgress(photos.size, photos.size)
        return photos.associate { it.id to signalsFor(it) }
    }

    override suspend fun flagDuplicates(signals: Map<Long, PhotoSignals>): Map<Long, PhotoSignals> = signals

    override fun hashEmbedding(hash: Long): FloatArray = FloatArray(64) { -1f }

    private fun signalsFor(photo: Photo): PhotoSignals {
        val (category, confidence) = labelsByPhotoId[photo.id] ?: (Category.OTHER to 0f)
        return PhotoSignals(
            photoId = photo.id, hash = photo.id, category = category,
            flags = Flags(), blurScore = 0f, lumaMean = 128f,
            embedding = FloatArray(64) { -1f },
            confidence = confidence,
        )
    }
}

/**
 * In-memory [ClassificationCache]: serves rows per modelVersion (honoring
 * the [ClassificationCache.load] argument) and records every [store] call.
 */
private class FakeClassificationCache(
    private val rowsByModelVersion: Map<Int, Map<Long, CachedClassification>> = emptyMap(),
) : ClassificationCache {
    val storeCalls = mutableListOf<List<CachedClassification>>()

    override suspend fun load(modelVersion: Int): Map<Long, CachedClassification> =
        rowsByModelVersion[modelVersion] ?: emptyMap()

    override suspend fun store(rows: List<CachedClassification>) {
        storeCalls += rows
    }

    /** All rows ever stored, in call order. */
    val storedRows: List<CachedClassification> get() = storeCalls.flatten()

    /** The most recently stored row for [photoId], if any. */
    fun lastStoredRow(photoId: Long): CachedClassification? =
        storedRows.lastOrNull { it.photoId == photoId }
}

@OptIn(ExperimentalCoroutinesApi::class)
class ReviewViewModelSmartAlbumsTest {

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

        override suspend fun loadGrayscaleThumbnail(photo: Photo, maxEdgePx: Int) = null
    }

    /** Repository whose gallery load ([loadPhotos] with `null`) always fails. */
    private class FailingGalleryRepository(
        private val gallery: List<Photo>,
        private val albumPhotoIds: List<Long>,
    ) : PhotoRepository {
        override suspend fun loadPhotos(albumId: Long?): Result<List<Photo>> =
            if (albumId == null) {
                Result.failure(IllegalStateException("gallery unavailable"))
            } else {
                Result.success(gallery.filter { it.id in albumPhotoIds })
            }

        override suspend fun loadAlbums(): Result<List<Album>> =
            Result.success(listOf(Album(10L, "Camera", albumPhotoIds.size, "content://media/1")))

        override suspend fun trashPhotos(photos: List<Photo>) =
            com.ilmu.photocleaner.data.DeletionResult.Success

        override suspend fun loadGrayscaleThumbnail(photo: Photo, maxEdgePx: Int) = null
    }

    private val testDispatcher = UnconfinedTestDispatcher()
    private val emittedOneShots = mutableListOf<ReviewOneShot>()
    private var collectJob: Job? = null
    private lateinit var viewModel: ReviewViewModel

    private val gallery = listOf(
        Photo(1L, "content://media/1", 1_000L, 1_000L, "one.jpg", 100L),
        Photo(2L, "content://media/2", 2_000L, 2_000L, "two.jpg", 200L),
        Photo(3L, "content://media/3", 3_000L, 3_000L, "three.jpg", 300L),
    )

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        collectJob?.cancel()
        Dispatchers.resetMain()
    }

    private fun createViewModel(
        analyzer: PhotoAnalyzer,
        repository: PhotoRepository = ScannableRepository(gallery, albumPhotoIds = listOf(1L, 2L)),
        cache: ClassificationCache = FakeClassificationCache(),
    ): ReviewViewModel {
        val vm = ReviewViewModel(
            repository,
            analyzer,
            StubEngine,
            cache,
            defaultDispatcher = testDispatcher,
        )
        collectJob = CoroutineScope(testDispatcher).launch {
            vm.oneShots.collect { emittedOneShots += it }
        }
        return vm
    }

    /** A matching cached row for [photo] — the "previous launch stored this" fixture. */
    private fun cachedRow(
        photo: Photo,
        flags: Flags = Flags(),
        labeled: Boolean = false,
    ): CachedClassification = CachedClassification(
        photoId = photo.id,
        dateModifiedMillis = photo.dateModifiedMillis,
        sizeBytes = photo.sizeBytes,
        labeled = labeled,
        signals = PhotoSignals(
            photoId = photo.id, hash = photo.id, category = Category.OTHER,
            flags = flags, blurScore = 0f, lumaMean = 128f,
            embedding = FloatArray(64) { -1f },
            confidence = if (labeled) 0.9f else 0f,
        ),
    )

    /** Current photo count of the [flag] smart album in the UI state. */
    private fun count(flag: SmartAlbumFlag): Int =
        viewModel.uiState.value.smartAlbums.first { it.flag == flag }.photoCount

    /** Current photo count of the [category] smart album in the UI state. */
    private fun count(category: Category): Int =
        viewModel.uiState.value.categorySmartAlbums.first { it.category == category }.photoCount

    @Test
    fun `smart album counts appear as the scan classifies photos`() {
        viewModel = createViewModel(
            FlagsFakeAnalyzer(
                flagsByPhotoId = mapOf(
                    1L to Flags(blurry = true),
                    2L to Flags(tooDark = true),
                    3L to Flags(),
                ),
            )
        )

        viewModel.onEvent(ReviewEvent.PermissionsChanged(true))

        val smartAlbums = viewModel.uiState.value.smartAlbums
        assertEquals(5, smartAlbums.size)
        assertEquals(SmartAlbumFlag.entries, smartAlbums.map { it.flag })
        assertEquals(1, count(SmartAlbumFlag.BLURRY))
        assertEquals(1, count(SmartAlbumFlag.TOO_DARK))
        assertEquals(0, count(SmartAlbumFlag.DUPLICATE))
    }

    @Test
    fun `duplicate count grows monotonically while the scan runs`() {
        val gate = CompletableDeferred<Unit>()
        viewModel = createViewModel(
            FlagsFakeAnalyzer(
                flagsByPhotoId = emptyMap(),
                duplicateIds = setOf(1L, 2L),
                gate = gate,
            )
        )

        viewModel.onEvent(ReviewEvent.PermissionsChanged(true))

        // Photo 1 was delivered incrementally before the gate, so the
        // Duplicates count is already live at 1 mid-scan.
        assertTrue(viewModel.uiState.value.isScanning)
        assertEquals(1, count(SmartAlbumFlag.DUPLICATE))

        gate.complete(Unit)

        assertEquals(2, count(SmartAlbumFlag.DUPLICATE))
        assertEquals(100, viewModel.uiState.value.scanProgress)
        assertFalse(viewModel.uiState.value.isScanning)
    }

    @Test
    fun `restart clears smart album counts`() {
        viewModel = createViewModel(
            FlagsFakeAnalyzer(
                flagsByPhotoId = mapOf(
                    1L to Flags(blurry = true),
                    2L to Flags(tooDark = true),
                    3L to Flags(),
                ),
            )
        )
        viewModel.onEvent(ReviewEvent.PermissionsChanged(true))
        assertEquals(1, count(SmartAlbumFlag.BLURRY))

        // The reset itself is only observable mid-flight: restart clears the
        // counts, then legitimately restarts the scan, which recomputes them
        // from the cleared cache — so we assert on the emission history.
        val states = mutableListOf<ReviewUiState>()
        val statesJob = CoroutineScope(testDispatcher).launch {
            viewModel.uiState.collect { states += it }
        }
        viewModel.onEvent(ReviewEvent.Restart)
        statesJob.cancel()

        // The reset fired: no old-session counts leak into the new session's
        // initial state.
        assertTrue(states.any { it.smartAlbums.isEmpty() })
        // And the restarted scan repopulates the counts from scratch.
        assertEquals(1, count(SmartAlbumFlag.BLURRY))
    }

    @Test
    fun `entering a flag scope builds the deck from flagged photos only`() {
        viewModel = createViewModel(
            FlagsFakeAnalyzer(
                flagsByPhotoId = mapOf(
                    1L to Flags(blurry = true),
                    2L to Flags(),
                    3L to Flags(blurry = true),
                ),
            )
        )

        viewModel.onEvent(ReviewEvent.PermissionsChanged(true))
        viewModel.onEvent(ReviewEvent.SelectScope(ReviewScope.Flag(SmartAlbumFlag.BLURRY)))

        val uiState = viewModel.uiState.value
        assertEquals(listOf(1L, 3L), uiState.photos.map { it.id })
        assertEquals(setOf(1L, 3L), uiState.signals.keys)
        assertEquals("Blurry", uiState.reviewScopeName)
        assertTrue(emittedOneShots.contains(ReviewOneShot.NavigateToReview))
    }

    @Test
    fun `entering a flag scope keeps the gallery scan running`() {
        val gate = CompletableDeferred<Unit>()
        viewModel = createViewModel(
            FlagsFakeAnalyzer(
                flagsByPhotoId = mapOf(
                    1L to Flags(blurry = true),
                    3L to Flags(blurry = true),
                ),
                gate = gate,
            )
        )

        viewModel.onEvent(ReviewEvent.PermissionsChanged(true))
        viewModel.onEvent(ReviewEvent.SelectScope(ReviewScope.Flag(SmartAlbumFlag.BLURRY)))

        // The scan is the flag deck's feed — entering the scope must not
        // pause it (album entry does).
        assertTrue(viewModel.uiState.value.isScanning)
        // Only photo 1 is classified (delivered incrementally) and blurry.
        assertEquals(listOf(1L), viewModel.uiState.value.photos.map { it.id })

        gate.complete(Unit)

        // The scan ran to completion alongside the flag session.
        assertFalse(viewModel.uiState.value.isScanning)
    }

    @Test
    fun `flag deck appends newly flagged photos as the scan continues`() {
        val gate = CompletableDeferred<Unit>()
        viewModel = createViewModel(
            FlagsFakeAnalyzer(
                flagsByPhotoId = mapOf(
                    1L to Flags(blurry = true),
                    3L to Flags(blurry = true),
                ),
                gate = gate,
            )
        )

        viewModel.onEvent(ReviewEvent.PermissionsChanged(true))
        viewModel.onEvent(ReviewEvent.SelectScope(ReviewScope.Flag(SmartAlbumFlag.BLURRY)))

        // Same setup as the keeps-the-scan-running test: photo 1 was
        // delivered incrementally, so the deck is [1] mid-scan.
        assertEquals(listOf(1L), viewModel.uiState.value.photos.map { it.id })

        // The scan finishes: it classifies 2 and 3, and photo 3 is blurry.
        gate.complete(Unit)

        val uiState = viewModel.uiState.value
        // Append-only: photo 1 keeps its position, photo 3 joins the end —
        // no mid-deck reorder, currentIndex untouched.
        assertEquals(listOf(1L, 3L), uiState.photos.map { it.id })
        assertEquals(0, uiState.currentIndex)
        assertFalse(uiState.isScanning)
        // Assert that the signals cache contains the appended photo (id 3)
        assertNotNull(uiState.signals[3L])
    }

    @Test
    fun `flag scope with zero matches yields an empty navigable deck`() {
        viewModel = createViewModel(FlagsFakeAnalyzer(flagsByPhotoId = emptyMap()))

        viewModel.onEvent(ReviewEvent.PermissionsChanged(true))
        viewModel.onEvent(ReviewEvent.SelectScope(ReviewScope.Flag(SmartAlbumFlag.BLURRY)))

        val uiState = viewModel.uiState.value
        assertTrue(uiState.photos.isEmpty())
        assertEquals(null, uiState.error)
        assertTrue(emittedOneShots.contains(ReviewOneShot.NavigateToReview))
    }

    @Test
    fun `category counts appear from labeled signals only`() {
        val labeledGallery = listOf(
            Photo(1L, "content://media/1", 1_000L, 1_000L, "one.jpg", 100L),
            Photo(2L, "content://media/2", 2_000L, 2_000L, "two.jpg", 200L),
            Photo(3L, "content://media/3", 3_000L, 3_000L, "three.jpg", 300L),
            Photo(4L, "content://media/4", 4_000L, 4_000L, "four.jpg", 400L),
        )
        viewModel = createViewModel(
            CategoryFakeAnalyzer(
                labelsByPhotoId = mapOf(
                    1L to (Category.FOOD to 0.9f),
                    2L to (Category.PEOPLE to 0.9f),
                    // A FOOD category with 0f confidence is UNLABELED — the
                    // labeler never ran on this photo, so it must not count.
                    3L to (Category.FOOD to 0f),
                    // MEME is labeled but never gets an album (memes are
                    // deferred per the smart-albums design).
                    4L to (Category.MEME to 0.9f),
                )
            ),
            repository = ScannableRepository(labeledGallery, albumPhotoIds = listOf(1L, 2L)),
        )

        viewModel.onEvent(ReviewEvent.PermissionsChanged(true))

        val categoryAlbums = viewModel.uiState.value.categorySmartAlbums
        // Exactly the five album categories, in home-screen display order.
        assertEquals(
            listOf(Category.FOOD, Category.PEOPLE, Category.DOCUMENT, Category.PET, Category.SCENERY),
            categoryAlbums.map { it.category },
        )
        assertEquals(1, count(Category.FOOD))
        assertEquals(1, count(Category.PEOPLE))
        assertEquals(0, count(Category.DOCUMENT))
        assertEquals(0, count(Category.PET))
        assertEquals(0, count(Category.SCENERY))
    }

    @Test
    fun `entering a category scope builds the deck from that category`() {
        val gate = CompletableDeferred<Unit>()
        viewModel = createViewModel(
            CategoryFakeAnalyzer(
                labelsByPhotoId = mapOf(
                    1L to (Category.FOOD to 0.9f),
                    2L to (Category.PEOPLE to 0.9f),
                    3L to (Category.FOOD to 0.9f),
                ),
                gate = gate,
            )
        )

        viewModel.onEvent(ReviewEvent.PermissionsChanged(true))
        viewModel.onEvent(ReviewEvent.SelectScope(ReviewScope.Category(Category.FOOD)))

        val uiState = viewModel.uiState.value
        // Photo 1 is the only FOOD photo classified so far (delivered
        // incrementally before the gate); the PEOPLE photo never joins.
        assertEquals(listOf(1L), uiState.photos.map { it.id })
        assertEquals("Food", uiState.reviewScopeName)
        assertTrue(emittedOneShots.contains(ReviewOneShot.NavigateToReview))
        // The scan is the category deck's feed — entering the scope must not
        // pause it (album entry does).
        assertTrue(viewModel.uiState.value.isScanning)

        gate.complete(Unit)
    }

    @Test
    fun `category scope with zero matches yields an empty navigable deck`() {
        viewModel = createViewModel(
            CategoryFakeAnalyzer(labelsByPhotoId = mapOf(1L to (Category.PEOPLE to 0.9f)))
        )

        viewModel.onEvent(ReviewEvent.PermissionsChanged(true))
        viewModel.onEvent(ReviewEvent.SelectScope(ReviewScope.Category(Category.FOOD)))

        val uiState = viewModel.uiState.value
        assertTrue(uiState.photos.isEmpty())
        assertEquals(null, uiState.error)
        assertTrue(emittedOneShots.contains(ReviewOneShot.NavigateToReview))
    }

    @Test
    fun `category deck appends newly classified photos as the scan continues`() {
        val gate = CompletableDeferred<Unit>()
        viewModel = createViewModel(
            CategoryFakeAnalyzer(
                labelsByPhotoId = mapOf(
                    1L to (Category.FOOD to 0.9f),
                    2L to (Category.PEOPLE to 0.9f),
                    3L to (Category.FOOD to 0.9f),
                ),
                gate = gate,
            )
        )

        viewModel.onEvent(ReviewEvent.PermissionsChanged(true))
        viewModel.onEvent(ReviewEvent.SelectScope(ReviewScope.Category(Category.FOOD)))

        // Photo 1 was delivered incrementally before the gate, so the deck
        // is [1] mid-scan.
        assertEquals(listOf(1L), viewModel.uiState.value.photos.map { it.id })

        // The scan finishes: it classifies 2 and 3, and photo 3 is FOOD.
        gate.complete(Unit)

        val uiState = viewModel.uiState.value
        // Append-only: photo 1 keeps its position, photo 3 joins the end —
        // no mid-deck reorder, currentIndex untouched.
        assertEquals(listOf(1L, 3L), uiState.photos.map { it.id })
        assertEquals(0, uiState.currentIndex)
        assertFalse(uiState.isScanning)
        // The appended photo's signals are in the deck's state.
        assertNotNull(uiState.signals[3L])
    }

    @Test
    fun `switching from an album to a flag scope discards the stale album analysis`() {
        val gate = CompletableDeferred<Unit>()
        viewModel = createViewModel(FlagsFakeAnalyzer(flagsByPhotoId = emptyMap(), gate = gate))

        viewModel.onEvent(ReviewEvent.PermissionsChanged(true))
        viewModel.onEvent(
            ReviewEvent.SelectScope(ReviewScope.Album(Album(10L, "Camera", 2, "content://media/1")))
        )
        viewModel.onEvent(ReviewEvent.SelectScope(ReviewScope.Flag(SmartAlbumFlag.BLURRY)))

        // Release the suspended album analysis: it must not resurrect
        // isAnalyzing or write into the flag session.
        gate.complete(Unit)

        val uiState = viewModel.uiState.value
        assertFalse(uiState.isAnalyzing)
        assertEquals("Blurry", uiState.reviewScopeName)
        assertEquals(null, uiState.error)
    }

    @Test
    fun `a flag scope whose gallery load fails still resets a stale album analysis`() {
        val gate = CompletableDeferred<Unit>()
        viewModel = createViewModel(
            FlagsFakeAnalyzer(flagsByPhotoId = emptyMap(), gate = gate),
            repository = FailingGalleryRepository(gallery, albumPhotoIds = listOf(1L, 2L)),
        )

        viewModel.onEvent(ReviewEvent.PermissionsChanged(true))
        // Album entry: its analysis suspends at the gate with isAnalyzing = true.
        viewModel.onEvent(
            ReviewEvent.SelectScope(ReviewScope.Album(Album(10L, "Camera", 2, "content://media/1")))
        )
        assertTrue(viewModel.uiState.value.isAnalyzing)

        // Switch to a flag scope whose gallery load fails: the stale
        // isAnalyzing must not survive the failure.
        viewModel.onEvent(ReviewEvent.SelectScope(ReviewScope.Flag(SmartAlbumFlag.BLURRY)))

        val uiState = viewModel.uiState.value
        assertFalse(uiState.isAnalyzing)
        assertNotNull(uiState.error)
    }

    @Test
    fun `should preserve deck order with different confidence values`() {
        // Create two sessions with different confidence values
        val photos = listOf(
            Photo(1L, "content://media/1", 1_000L, 1_000L, "one.jpg", 100L),
            Photo(2L, "content://media/2", 2_000L, 2_000L, "two.jpg", 200L),
            Photo(3L, "content://media/3", 3_000L, 3_000L, "three.jpg", 300L),
        )

        // Analyzer with 0.8f confidence for all photos
        val analyzerWithConfidence = object : PhotoAnalyzer {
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
                    confidence = 0.8f, // All photos have 0.8f confidence
                )
            }

            override suspend fun flagDuplicates(signals: Map<Long, PhotoSignals>): Map<Long, PhotoSignals> = signals

            override fun hashEmbedding(hash: Long): FloatArray = FloatArray(64)
        }

        // Analyzer with 0f confidence for all photos
        val analyzerWithoutConfidence = object : PhotoAnalyzer {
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
                    confidence = 0f, // All photos have 0f confidence
                )
            }

            override suspend fun flagDuplicates(signals: Map<Long, PhotoSignals>): Map<Long, PhotoSignals> = signals

            override fun hashEmbedding(hash: Long): FloatArray = FloatArray(64)
        }

        // First session with 0.8f confidence
        val viewModel1 = ReviewViewModel(
            ScannableRepository(photos, photos.map { it.id }),
            analyzerWithConfidence,
            StubEngine,
            FakeClassificationCache(),
            defaultDispatcher = UnconfinedTestDispatcher(),
        )

        viewModel1.onEvent(ReviewEvent.PermissionsChanged(true))
        viewModel1.onEvent(ReviewEvent.SelectScope(ReviewScope.Album(Album(10L, "Camera", photos.size, "content://media/1"))))
        assertEquals(3, viewModel1.uiState.value.photos.size)
        val orderWithConfidence = viewModel1.uiState.value.photos.map { it.id }

        // Second session with 0f confidence
        val viewModel2 = ReviewViewModel(
            ScannableRepository(photos, photos.map { it.id }),
            analyzerWithoutConfidence,
            StubEngine,
            FakeClassificationCache(),
            defaultDispatcher = UnconfinedTestDispatcher(),
        )

        viewModel2.onEvent(ReviewEvent.PermissionsChanged(true))
        viewModel2.onEvent(ReviewEvent.SelectScope(ReviewScope.Album(Album(10L, "Camera", photos.size, "content://media/1"))))
        assertEquals(3, viewModel2.uiState.value.photos.size)
        val orderWithoutConfidence = viewModel2.uiState.value.photos.map { it.id }

        // The order should be the same since 0f confidence falls back to the
        // unlabeled 0.5f fallback (Phase 0 behavior).
        assertEquals(orderWithConfidence, orderWithoutConfidence)
    }

    @Test
    fun `second launch with a populated cache analyzes nothing`() {
        val analyzer = FlagsFakeAnalyzer(flagsByPhotoId = emptyMap())
        val cache = FakeClassificationCache(
            mapOf(
                ClassificationModelVersion.CURRENT to gallery.associate {
                    it.id to cachedRow(it, flags = if (it.id == 1L) Flags(blurry = true) else Flags())
                }
            )
        )
        viewModel = createViewModel(analyzer, cache = cache)

        viewModel.onEvent(ReviewEvent.PermissionsChanged(true))
        viewModel.onEvent(ReviewEvent.Restart)
        viewModel.onEvent(ReviewEvent.PermissionsChanged(true))

        // "Scan once, ever": every photo is seeded from the cache, so no
        // analyzer call across the whole relaunch sequence.
        assertTrue(analyzer.batches.isEmpty())
        val state = viewModel.uiState.value
        assertEquals(100, state.scanProgress)
        assertFalse(state.isScanning)
        // Counts are seeded straight from the cached rows.
        assertEquals(1, count(SmartAlbumFlag.BLURRY))
    }

    @Test
    fun `a photo edited elsewhere is re-analyzed`() {
        val analyzer = FlagsFakeAnalyzer(flagsByPhotoId = emptyMap())
        // Photo 2's row is stale: its modification time no longer matches
        // the MediaStore row, so the cache must not be trusted for it.
        val staleRow = cachedRow(gallery[1]).copy(dateModifiedMillis = 2_999L)
        val cache = FakeClassificationCache(
            mapOf(
                ClassificationModelVersion.CURRENT to mapOf(
                    1L to cachedRow(gallery[0], flags = Flags(blurry = true)),
                    2L to staleRow,
                    3L to cachedRow(gallery[2]),
                )
            )
        )
        viewModel = createViewModel(analyzer, cache = cache)

        viewModel.onEvent(ReviewEvent.PermissionsChanged(true))

        // Only the edited photo lands in the analyzer's batch.
        assertEquals(listOf(listOf(2L)), analyzer.batches)
        assertEquals(1, count(SmartAlbumFlag.BLURRY))
        // The fresh row is stored with the photo's CURRENT metadata.
        assertEquals(2_000L, cache.lastStoredRow(2L)?.dateModifiedMillis)
    }

    @Test
    fun `duplicate counts are recomputed after restart`() {
        val analyzer = FlagsFakeAnalyzer(flagsByPhotoId = emptyMap(), duplicateIds = setOf(1L, 2L))
        val cache = FakeClassificationCache(
            mapOf(
                ClassificationModelVersion.CURRENT to gallery.associate { it.id to cachedRow(it) }
            )
        )
        viewModel = createViewModel(analyzer, cache = cache)

        viewModel.onEvent(ReviewEvent.PermissionsChanged(true))

        // The seed re-runs flagDuplicates: the unflagged rows the previous
        // launch stored are corrected before the counts render.
        assertEquals(2, count(SmartAlbumFlag.DUPLICATE))
        assertTrue(analyzer.batches.isEmpty())
        // And only the corrected rows were persisted.
        assertEquals(setOf(1L, 2L), cache.storedRows.map { it.photoId }.toSet())
        assertTrue(cache.storedRows.all { it.signals.flags.duplicate })
    }

    @Test
    fun `rows with an older modelVersion are never seeded`() {
        val analyzer = FlagsFakeAnalyzer(flagsByPhotoId = emptyMap())
        // Rows only exist under model version 0 — invisible to CURRENT.
        val cache = FakeClassificationCache(
            mapOf(0 to gallery.associate { it.id to cachedRow(it) })
        )
        viewModel = createViewModel(analyzer, cache = cache)

        viewModel.onEvent(ReviewEvent.PermissionsChanged(true))

        // Nothing seeded: the whole gallery is analyzed from scratch.
        assertEquals(listOf(listOf(1L, 2L, 3L)), analyzer.batches)
    }

    @Test
    fun `partial scan results are persisted chunk-granular`() {
        val gate = CompletableDeferred<Unit>()
        val analyzer = FlagsFakeAnalyzer(flagsByPhotoId = emptyMap(), gate = gate)
        val cache = FakeClassificationCache()
        viewModel = createViewModel(analyzer, cache = cache)

        viewModel.onEvent(ReviewEvent.PermissionsChanged(true))

        // Photo 1 was delivered incrementally before the gate: its row is
        // already durable — a killed scan loses nothing.
        assertEquals(listOf(1L), cache.storedRows.map { it.photoId })

        gate.complete(Unit)
    }

    @Test
    fun `a seeded unlabeled photo is not re-analyzed without a labeler`() {
        val analyzer = FlagsFakeAnalyzer(flagsByPhotoId = emptyMap())
        val cache = FakeClassificationCache(
            mapOf(
                ClassificationModelVersion.CURRENT to mapOf(
                    1L to cachedRow(gallery[0], labeled = false),
                )
            )
        )
        viewModel = createViewModel(analyzer, cache = cache)

        viewModel.onEvent(ReviewEvent.PermissionsChanged(true))

        // Unlabeled rows are seeded like any other today: no re-analysis
        // until a labeler exists (the ML backfill todo rule is Task 5).
        assertEquals(listOf(listOf(2L, 3L)), analyzer.batches)
    }

    @Test
    fun `a later launch backfills only unlabeled photos when the labeler is active`() {
        val analyzer = FlagsFakeAnalyzer(flagsByPhotoId = emptyMap(), categorizes = true)
        // Everything is seeded from the cache; photos 1 and 3 are unlabeled.
        val cache = FakeClassificationCache(
            mapOf(
                ClassificationModelVersion.CURRENT to mapOf(
                    1L to cachedRow(gallery[0], labeled = false),
                    2L to cachedRow(gallery[1], labeled = true),
                    3L to cachedRow(gallery[2], labeled = false),
                )
            )
        )
        viewModel = createViewModel(analyzer, cache = cache)

        viewModel.onEvent(ReviewEvent.PermissionsChanged(true))

        // The backfill rule: unlabeled seeded rows re-enter the scan when
        // the analyzer categorizes — exactly those ids, nothing more.
        assertEquals(listOf(listOf(1L, 3L)), analyzer.batches)
    }

    @Test
    fun `a later launch with no labeler leaves unlabeled photos alone`() {
        val analyzer = FlagsFakeAnalyzer(flagsByPhotoId = emptyMap(), categorizes = false)
        // Same fixture as the backfill test: all seeded, half unlabeled —
        // but the pre-ML posture keeps the "scan once, ever" guarantee.
        val cache = FakeClassificationCache(
            mapOf(
                ClassificationModelVersion.CURRENT to mapOf(
                    1L to cachedRow(gallery[0], labeled = false),
                    2L to cachedRow(gallery[1], labeled = true),
                    3L to cachedRow(gallery[2], labeled = false),
                )
            )
        )
        viewModel = createViewModel(analyzer, cache = cache)

        viewModel.onEvent(ReviewEvent.PermissionsChanged(true))

        assertTrue(analyzer.batches.isEmpty())
    }
}
