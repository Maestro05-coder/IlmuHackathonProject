package com.ilmu.photocleaner.review

import com.ilmu.photocleaner.data.PhotoRepository
import com.ilmu.photocleaner.data.RgbThumbnail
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
import com.ilmu.photocleaner.domain.SwipeDirection
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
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
import org.junit.Before
import org.junit.Test
import uniffi.photocleaner.FfiDuplicateGroup
import uniffi.photocleaner.FfiFlags
import uniffi.photocleaner.FfiPhotoAnalysis
import uniffi.photocleaner.FfiPhotoMeta
import uniffi.photocleaner.FfiGrayImage

/**
 * Fake engine with deterministic scores: MEME beats FOOD beats SCENERY;
 * blurry adds a bump. rerankDeck records labels and is programmable.
 */
private class FakeEngine : RustEngine {
    val rerankCalls = mutableListOf<List<List<Float>>>()
    val keptSeen = mutableListOf<List<List<Float>>>()
    val deletedSeen = mutableListOf<List<List<Float>>>()

    /** Maps remaining photo ids to the order the engine wants (identity by default). */
    var rerankResult: ((List<Long>) -> List<Long>)? = null

    /** When set, rerankDeck suspends until released — to simulate a slow Rust call. */
    var gate: CompletableDeferred<Unit>? = null

    override fun analyzeBatch(images: List<FfiGrayImage>, metas: List<FfiPhotoMeta>): List<FfiPhotoAnalysis> =
        throw UnsupportedOperationException("not used in deck-order tests")

    override fun findDuplicates(hashes: List<ULong>): List<FfiDuplicateGroup> = emptyList()

    override fun scorePhoto(category: uniffi.photocleaner.Category, confidence: Float, flags: FfiFlags): Float {
        val base = when (category) {
            uniffi.photocleaner.Category.MEME -> 30f
            uniffi.photocleaner.Category.FOOD -> 20f
            else -> 10f
        }
        return if (flags.blurry) base + 5f else base
    }

    override suspend fun rerankDeck(
        photoIds: List<ULong>,
        embeddings: List<List<Float>>,
        kept: List<List<Float>>,
        deleted: List<List<Float>>,
    ): List<ULong> {
        gate?.await()
        rerankCalls.add(embeddings)
        keptSeen.add(kept)
        deletedSeen.add(deleted)
        val wanted = rerankResult?.invoke(photoIds.map { it.toLong() }) ?: return photoIds
        return wanted.map { it.toULong() }
    }

    override fun similarity(a: List<Float>, b: List<Float>): Float = 0f
}

/** Analyzer with per-photo category/flags chosen by the test. */
private class CategoryAnalyzer(
    private val categoryByPhotoId: Map<Long, Pair<Category, Flags>>,
) : PhotoAnalyzer {
    override suspend fun analyze(
        photos: List<Photo>,
        onProgress: suspend (analyzed: Int, total: Int) -> Unit,
        onPartialResults: suspend (Map<Long, PhotoSignals>) -> Unit,
    ): Map<Long, PhotoSignals> {
        onProgress(photos.size, photos.size)
        return photos.associate { photo ->
            val (category, flags) = categoryByPhotoId.getValue(photo.id)
            photo.id to PhotoSignals(
                photoId = photo.id,
                hash = photo.id,
                category = category,
                flags = flags,
                blurScore = 0f,
                lumaMean = 128f,
                // Keep the signals embedding identical to what the VM derives
                // via hashEmbedding(hash) for rerank labels.
                embedding = hashEmbedding(photo.id),
            )
        }
    }

    override suspend fun flagDuplicates(signals: Map<Long, PhotoSignals>): Map<Long, PhotoSignals> = signals

    override fun hashEmbedding(hash: Long): FloatArray =
        FloatArray(64) { bit -> if ((hash shr bit) and 1L == 1L) 1f else -1f }
}

private class PhotosRepository(private val photos: List<Photo>) : PhotoRepository {
    override suspend fun loadPhotos(albumId: Long?): Result<List<Photo>> = Result.success(photos)
    override suspend fun loadAlbums(): Result<List<Album>> = Result.success(emptyList())
    override suspend fun trashPhotos(photos: List<Photo>) =
        com.ilmu.photocleaner.data.DeletionResult.Success
    override suspend fun loadRgbThumbnail(photo: Photo, maxEdgePx: Int): RgbThumbnail? = null
}

@OptIn(ExperimentalCoroutinesApi::class)
class ReviewViewModelDeckOrderTest {

    /** Cache stub: no rows, accepts every store — persistence is covered elsewhere. */
    private object NoopClassificationCache : ClassificationCache {
        override suspend fun load(modelVersion: Int) = emptyMap<Long, CachedClassification>()
        override suspend fun store(rows: List<CachedClassification>) = Unit
    }

    private val testDispatcher = UnconfinedTestDispatcher()
    private lateinit var engine: FakeEngine
    private lateinit var viewModel: ReviewViewModel

    // Photo 1: meme + blurry (junkiest). Photo 2: food. Photo 3: scenery.
    // Delivered deliberately out of junk order to prove the sort.
    private val photos = listOf(
        Photo(3L, "content://media/3", 3_000L, 3_000L, "three.jpg", 300L),
        Photo(1L, "content://media/1", 1_000L, 1_000L, "one.jpg", 100L),
        Photo(2L, "content://media/2", 2_000L, 2_000L, "two.jpg", 200L),
    )
    private val categories = mapOf(
        1L to Pair(Category.MEME, Flags(blurry = true)),
        2L to Pair(Category.FOOD, Flags()),
        3L to Pair(Category.SCENERY, Flags()),
    )

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        engine = FakeEngine()
        val analyzer = CategoryAnalyzer(categories)
        viewModel = ReviewViewModel(
            PhotosRepository(photos),
            analyzer,
            engine,
            NoopClassificationCache,
            defaultDispatcher = testDispatcher,
        )
        viewModel.onEvent(ReviewEvent.PermissionsChanged(true))
        viewModel.onEvent(ReviewEvent.SelectScope(ReviewScope.Album(Album(10L, "Camera", 3, "content://media/1"))))
    }

    @Test
    fun `an undo wins over an in-flight rerank`() {
        val gate = CompletableDeferred<Unit>()
        engine.gate = gate
        engine.rerankResult = { ids -> ids.reversed() }

        viewModel.onEvent(ReviewEvent.Swipe(SwipeDirection.LEFT))
        // Rerank is suspended inside the fake engine.
        assertEquals(0, engine.rerankCalls.size)

        viewModel.onEvent(ReviewEvent.UndoLastSwipe)
        assertEquals(0, viewModel.uiState.value.currentIndex)
        assertEquals(listOf(1L, 2L, 3L), deckIds())

        // The stale rerank finishes now — it must not overwrite the undo.
        gate.complete(Unit)

        assertEquals(listOf(1L, 2L, 3L), deckIds())
        assertEquals(0, viewModel.uiState.value.currentIndex)
        assertEquals(emptySet<Long>(), viewModel.uiState.value.deletedIds)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun deckIds(): List<Long> = viewModel.uiState.value.photos.map { it.id }

    @Test
    fun `deck is junk-first after analysis`() {
        assertEquals(listOf(1L, 2L, 3L), deckIds())
        assertEquals(0, viewModel.uiState.value.currentIndex)
    }

    @Test
    fun `swiping left reranks the remaining deck with the swiped photo deleted`() {
        engine.rerankResult = { ids -> ids.reversed() }

        viewModel.onEvent(ReviewEvent.Swipe(SwipeDirection.LEFT))

        val xEmbedding = viewModel.uiState.value.signals.getValue(1L).embedding.toList()
        assertEquals(xEmbedding, engine.deletedSeen.single().single())
        assertEquals(emptyList<List<Float>>(), engine.keptSeen.single())
        // Deck re-ordered per the fake: remaining [2, 3] → [3, 2].
        assertEquals(listOf(1L, 3L, 2L), deckIds())
        assertEquals(1, viewModel.uiState.value.currentIndex)
    }

    @Test
    fun `undo restores the exact pre-swipe deck order`() {
        engine.rerankResult = { ids -> ids.reversed() }
        viewModel.onEvent(ReviewEvent.Swipe(SwipeDirection.LEFT))
        val afterSwipe = deckIds()

        viewModel.onEvent(ReviewEvent.UndoLastSwipe)

        assertEquals(listOf(1L, 2L, 3L), deckIds())
        assertEquals(afterSwipe.size, deckIds().size)
        assertEquals(0, viewModel.uiState.value.currentIndex)
        assertEquals(emptySet<Long>(), viewModel.uiState.value.deletedIds)
    }

    @Test
    fun `rerank still runs on a swipe and identity result leaves the deck unchanged`() {
        // Fake default: identity.
        viewModel.onEvent(ReviewEvent.Swipe(SwipeDirection.RIGHT))

        assertEquals(1, engine.rerankCalls.size)
        // Kept label present, deck order unchanged (identity rerank).
        assertEquals(1, engine.keptSeen.single().size)
        assertEquals(emptyList<List<Float>>(), engine.deletedSeen.single())
        assertEquals(listOf(2L, 3L), deckIds().drop(1).sortedBy { it })
        assertEquals(listOf(1L, 2L, 3L), deckIds())
        assertEquals(1, viewModel.uiState.value.currentIndex)
    }
}
