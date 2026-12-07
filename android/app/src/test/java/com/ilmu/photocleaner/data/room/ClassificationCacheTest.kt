package com.ilmu.photocleaner.data.room

import com.ilmu.photocleaner.data.ClassificationModelVersion
import com.ilmu.photocleaner.domain.Category
import com.ilmu.photocleaner.domain.Flags
import com.ilmu.photocleaner.domain.PhotoSignals
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * In-memory fake of [ClassificationDao] — the DAO interface surface only,
 * not the Room-generated implementation (that one is verified by compilation).
 */
private class FakeClassificationDao : ClassificationDao {
    private val rows = mutableMapOf<Pair<Long, Int>, ClassificationEntity>()

    override suspend fun upsertAll(rows: List<ClassificationEntity>) {
        for (row in rows) this.rows[row.photoId to row.modelVersion] = row
    }

    override suspend fun loadAll(v: Int): List<ClassificationEntity> =
        rows.values.filter { it.modelVersion == v }

    override suspend fun purgeOtherVersions(v: Int) {
        rows.keys.removeAll { it.second != v }
    }
}

/** Mapping + cache round-trip tests for the Room classification layer. */
class ClassificationCacheTest {

    private fun labeledRow(
        photoId: Long = 1L,
        category: Category = Category.FOOD,
        confidence: Float = 0.9f,
        embedding: FloatArray = floatArrayOf(0.25f, -1.5f, 3e10f),
    ) = CachedClassification(
        photoId = photoId,
        dateModifiedMillis = 123_456L,
        sizeBytes = 456_789L,
        labeled = true,
        signals = PhotoSignals(
            photoId = photoId,
            hash = 999L,
            category = category,
            flags = Flags(blurry = true, duplicate = true),
            blurScore = 0.4f,
            lumaMean = 200.5f,
            embedding = embedding,
            confidence = confidence,
        ),
    )

    private fun unlabeledRow(photoId: Long = 2L) = CachedClassification(
        photoId = photoId,
        dateModifiedMillis = 654_321L,
        sizeBytes = 987_654L,
        labeled = false,
        signals = PhotoSignals(
            photoId = photoId,
            hash = 111L,
            category = Category.OTHER,
            flags = Flags(),
            blurScore = 0.1f,
            lumaMean = 100f,
            embedding = FloatArray(8) { it.toFloat() },
        ),
    )

    @Test
    fun `toEntity maps a labeled row with the category name and confidence`() {
        val row = labeledRow()

        val entity = row.toEntity(ClassificationModelVersion.CURRENT)

        assertEquals(1L, entity.photoId)
        assertEquals(ClassificationModelVersion.CURRENT, entity.modelVersion)
        assertEquals(999L, entity.photoHash)
        assertEquals(123_456L, entity.dateModifiedMillis)
        assertEquals(456_789L, entity.sizeBytes)
        assertEquals("FOOD", entity.category)
        assertEquals(0.9f, entity.confidence)
        assertTrue(entity.blurry)
        assertTrue(entity.duplicate)
        assertFalse(entity.tooDark)
        assertFalse(entity.tooBright)
        assertFalse(entity.nearDuplicate)
        assertEquals(0.4f, entity.blurScore)
        assertEquals(200.5f, entity.lumaMean)
        assertEquals(3, entity.embedding.size / 4)
    }

    @Test
    fun `toEntity maps an unlabeled row to a null category and zero confidence`() {
        val entity = unlabeledRow().toEntity(ClassificationModelVersion.CURRENT)

        assertNull(entity.category)
        assertEquals(0f, entity.confidence)
    }

    @Test
    fun `toCached maps a null category to an unlabeled OTHER row`() {
        val entity = unlabeledRow()
            .toEntity(ClassificationModelVersion.CURRENT)
            .copy(confidence = 0.7f) // stray stored value must not leak through

        val cached = entity.toCached()

        assertFalse(cached.labeled)
        assertEquals(Category.OTHER, cached.signals.category)
        assertEquals(0f, cached.signals.confidence)
    }

    @Test
    fun `labeled row round-trips through the cache`() = runTest {
        val dao = FakeClassificationDao()
        val cache = RoomClassificationCache(dao)
        val row = labeledRow()

        cache.store(listOf(row))

        assertEquals(mapOf(1L to row), cache.load(ClassificationModelVersion.CURRENT))
    }

    @Test
    fun `unlabeled row round-trips as labeled false with category OTHER`() = runTest {
        val dao = FakeClassificationDao()
        val cache = RoomClassificationCache(dao)
        val row = unlabeledRow()

        cache.store(listOf(row))

        val loaded = cache.load(ClassificationModelVersion.CURRENT)
        assertEquals(1, loaded.size)
        val cached = loaded.getValue(2L)
        assertFalse(cached.labeled)
        assertEquals(Category.OTHER, cached.signals.category)
        assertEquals(0f, cached.signals.confidence)
    }

    @Test
    fun `load only returns rows for the requested model version`() = runTest {
        val dao = FakeClassificationDao()
        val cache = RoomClassificationCache(dao)
        cache.store(listOf(labeledRow(photoId = 1L)))
        // Seed a stale row from an older model version straight through the DAO.
        dao.upsertAll(listOf(labeledRow(photoId = 1L).toEntity(ClassificationModelVersion.CURRENT - 1)))

        val loaded = cache.load(ClassificationModelVersion.CURRENT)

        assertEquals(setOf(1L), loaded.keys)
        assertEquals(0.9f, loaded.getValue(1L).signals.confidence)
    }

    @Test
    fun `storing the same photoId and modelVersion replaces the row`() = runTest {
        val dao = FakeClassificationDao()
        val cache = RoomClassificationCache(dao)
        cache.store(listOf(labeledRow(photoId = 7L, category = Category.FOOD, confidence = 0.9f)))

        cache.store(listOf(labeledRow(photoId = 7L, category = Category.MEME, confidence = 0.5f)))

        val loaded = cache.load(ClassificationModelVersion.CURRENT)
        assertEquals(1, loaded.size)
        assertEquals(Category.MEME, loaded.getValue(7L).signals.category)
        assertEquals(0.5f, loaded.getValue(7L).signals.confidence)
    }

    @Test
    fun `embedding round-trips bit-exact`() = runTest {
        val dao = FakeClassificationDao()
        val cache = RoomClassificationCache(dao)
        val embedding = floatArrayOf(0f, -0f, 1.5f, Float.MIN_VALUE, 3.4e38f, -2.5e-10f)
        val row = labeledRow(photoId = 3L, embedding = embedding)

        cache.store(listOf(row))

        val loaded = cache.load(ClassificationModelVersion.CURRENT).getValue(3L)
        assertArrayEquals(
            embedding.map { it.toBits() }.toIntArray(),
            loaded.signals.embedding.map { it.toBits() }.toIntArray(),
        )
    }

    @Test
    fun `float to byte encoding is bit-exact for edge values`() {
        val values = floatArrayOf(0f, -0f, Float.MIN_VALUE, Float.MAX_VALUE, 1.5f, Float.NaN, Float.NEGATIVE_INFINITY)

        val decoded = values.toByteArray().toFloatArray()

        assertArrayEquals(
            values.map { it.toBits() }.toIntArray(),
            decoded.map { it.toBits() }.toIntArray(),
        )
    }
}
