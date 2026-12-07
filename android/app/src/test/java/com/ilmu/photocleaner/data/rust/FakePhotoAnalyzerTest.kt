package com.ilmu.photocleaner.data.rust

import com.ilmu.photocleaner.data.DeletionResult
import com.ilmu.photocleaner.data.GrayThumbnail
import com.ilmu.photocleaner.data.PhotoRepository
import com.ilmu.photocleaner.domain.Album
import com.ilmu.photocleaner.domain.Category
import com.ilmu.photocleaner.domain.Flags
import com.ilmu.photocleaner.domain.Photo
import com.ilmu.photocleaner.domain.PhotoSignals
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.photocleaner.Core
import uniffi.photocleaner.FfiDuplicateGroup
import uniffi.photocleaner.FfiFlags
import uniffi.photocleaner.FfiGrayImage
import uniffi.photocleaner.FfiPhotoAnalysis
import uniffi.photocleaner.FfiPhotoMeta
import uniffi.photocleaner.NoHandle

/** Fake repository: returns canned thumbnails per photo id. */
private class FakeThumbnailRepository(
    private val thumbnails: Map<Long, GrayThumbnail?>,
) : PhotoRepository {
    override suspend fun loadPhotos(albumId: Long?): Result<List<Photo>> =
        Result.success(emptyList())

    override suspend fun loadAlbums(): Result<List<Album>> = Result.success(emptyList())

    override suspend fun trashPhotos(photos: List<Photo>): DeletionResult =
        DeletionResult.Success

    override suspend fun loadGrayscaleThumbnail(photo: Photo, maxEdgePx: Int): GrayThumbnail? =
        thumbnails[photo.id]

}

/** Fake Rust core: records calls, returns deterministic analyses. */
private class FakeCore : Core(NoHandle) {
    val chunkSizes = mutableListOf<Int>()
    var duplicateGroups: List<FfiDuplicateGroup> = emptyList()

    override fun analyzeBatch(
        images: List<FfiGrayImage>,
        metas: List<FfiPhotoMeta>,
    ): List<FfiPhotoAnalysis> {
        chunkSizes += images.size
        return images.mapIndexed { index, _ ->
            FfiPhotoAnalysis(
                // Deterministic hash so tests can pin the mapping.
                hash = (index + 1L).toULong(),
                blurScore = 0.25f,
                lumaMean = 128f,
                category = uniffi.photocleaner.Category.OTHER,
                flags = FfiFlags(blurry = false, tooDark = false, tooBright = false, duplicate = false, nearDuplicate = false),
            )
        }
    }

    override fun findDuplicates(hashes: List<ULong>): List<FfiDuplicateGroup> = duplicateGroups

    override fun rerankDeck(
        photoIds: List<ULong>,
        embeddings: List<List<Float>>,
        kept: List<List<Float>>,
        deleted: List<List<Float>>,
    ): List<ULong> = photoIds

    override fun scorePhoto(category: uniffi.photocleaner.Category, confidence: Float, flags: FfiFlags): Float = 0f

    override fun similarity(a: List<Float>, b: List<Float>): Float = 0f
}

private fun photo(id: Long) = Photo(
    id = id,
    uri = "content://$id",
    dateTakenMillis = 0L,
    dateModifiedMillis = 0L,
    displayName = "p$id.jpg",
    sizeBytes = 1L,
)

private fun thumb() = GrayThumbnail(
    width = 4,
    height = 4,
    pixels = ByteArray(16) { 128.toByte() },
)

class FakePhotoAnalyzerTest {

    @Test
    fun `analyze processes in chunks and reports strictly increasing progress ending at total`() = runTest {
        val core = FakeCore()
        val analyzer = RustPhotoAnalyzer(
            FakeThumbnailRepository((1L..250L).associateWith { thumb() }),
            coreProvider = { core },
        )
        val progress = mutableListOf<Pair<Int, Int>>()

        val signals = analyzer.analyze(
            photos = (1L..250L).map(::photo),
            onProgress = { analyzed, total ->
                progress += analyzed to total
            },
        )

        assertEquals(250, signals.size)
        // Chunk size 100 → 100, 200, 250; strictly increasing, ends at (250, 250).
        assertEquals(listOf(100, 200, 250), progress.map { it.first })
        assertEquals(250, progress.last().second)
        assertEquals(listOf(100, 100, 50), core.chunkSizes)
    }

    @Test
    fun `decode failure falls back to empty signals without crashing`() = runTest {
        val core = FakeCore()
        val analyzer = RustPhotoAnalyzer(
            FakeThumbnailRepository(mapOf(1L to null)),
            coreProvider = { core },
        )

        val signals = analyzer.analyze(photos = listOf(photo(1L)), onProgress = { _, _ -> })

        val fallback = signals.getValue(1L)
        assertEquals(0L, fallback.hash)
        assertEquals(Category.OTHER, fallback.category)
        assertEquals(Flags(), fallback.flags)
        assertEquals(analyzer.hashEmbedding(0L).toList(), fallback.embedding.toList())
        // The failed photo never reaches the Rust core.
        assertEquals(0, core.chunkSizes.size)
    }

    @Test
    fun `flagDuplicates marks exactly the identical-hash pair`() = runTest {
        val core = FakeCore()
        core.duplicateGroups = listOf(FfiDuplicateGroup(indices = listOf(0u, 1u), exact = true))
        val analyzer = RustPhotoAnalyzer(FakeThumbnailRepository(emptyMap()), coreProvider = { core })
        val base = Flags()
        val signals = mapOf(
            1L to PhotoSignals(1L, 0xAAL, Category.OTHER, base, 0f, 0f, FloatArray(64)),
            2L to PhotoSignals(2L, 0xAAL, Category.OTHER, base, 0f, 0f, FloatArray(64)),
            3L to PhotoSignals(3L, 0xBBL, Category.OTHER, base, 0f, 0f, FloatArray(64)),
        )

        val flagged = analyzer.flagDuplicates(signals)

        assertTrue(flagged.getValue(1L).flags.duplicate)
        assertTrue(flagged.getValue(2L).flags.duplicate)
        assertEquals(base, flagged.getValue(3L).flags)
    }

    @Test
    fun `zero-hash fallback photos are never flagged as duplicates of each other`() = runTest {
        val core = FakeCore()
        // Rust groups identical hashes — decode failures all hash 0 and would
        // be merged; the analyzer must not badge them as duplicates.
        core.duplicateGroups = listOf(FfiDuplicateGroup(indices = listOf(0u, 1u), exact = true))
        val analyzer = RustPhotoAnalyzer(FakeThumbnailRepository(emptyMap()), coreProvider = { core })
        val signals = mapOf(
            1L to PhotoSignals(1L, 0L, Category.OTHER, Flags(), 0f, 0f, FloatArray(64)),
            2L to PhotoSignals(2L, 0L, Category.OTHER, Flags(), 0f, 0f, FloatArray(64)),
            3L to PhotoSignals(3L, 0L, Category.OTHER, Flags(), 0f, 0f, FloatArray(64)),
        )

        val flagged = analyzer.flagDuplicates(signals)

        assertEquals(Flags(), flagged.getValue(1L).flags)
        assertEquals(Flags(), flagged.getValue(2L).flags)
        assertEquals(Flags(), flagged.getValue(3L).flags)
    }

    @Test
    fun `hashEmbedding maps set bits to 1f and clear bits to -1f`() {
        val core = FakeCore()
        val analyzer = RustPhotoAnalyzer(FakeThumbnailRepository(emptyMap()), coreProvider = { core })

        val embedding = analyzer.hashEmbedding(0b11L)

        assertEquals(64, embedding.size)
        assertEquals(1f, embedding[0])
        assertEquals(1f, embedding[1])
        assertEquals(-1f, embedding[2])
    }
}
