package com.ilmu.photocleaner.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class PhotoSignalsTest {

    @Test
    fun `badges lists flagged signals sorted by severity`() {
        val signals = PhotoSignals(
            photoId = 1L,
            hash = 0x1234L,
            category = Category.OTHER,
            flags = Flags(blurry = false, tooDark = false, tooBright = false, duplicate = true, nearDuplicate = false),
            blurScore = 0.4f,
            lumaMean = 0.5f,
            embedding = FloatArray(64) { 1f },
        )

        assertEquals(listOf("Duplicate"), signals.badges())
    }

    @Test
    fun `badges on clean signals is empty`() {
        val signals = PhotoSignals(
            photoId = 2L,
            hash = 0L,
            category = Category.OTHER,
            flags = Flags(),
            blurScore = 0.9f,
            lumaMean = 0.5f,
            embedding = FloatArray(64) { -1f },
        )

        assertEquals(emptyList<String>(), signals.badges())
    }

    @Test
    fun `badges orders severity before category`() {
        val signals = PhotoSignals(
            photoId = 3L,
            hash = 1L,
            category = Category.FOOD,
            flags = Flags(blurry = true, tooDark = false, tooBright = false, duplicate = false, nearDuplicate = true),
            blurScore = 0.1f,
            lumaMean = 0.5f,
            embedding = FloatArray(64),
        )

        assertEquals(listOf("Food", "Near-duplicate", "Blurry"), signals.badges())
    }

    @Test
    fun `should create PhotoSignals with confidence`() {
        // Given
        val photoId = 4L
        val hash = 0x5678L
        val category = Category.PEOPLE
        val flags = Flags(blurry = false, tooDark = true, tooBright = false, duplicate = false, nearDuplicate = false)
        val blurScore = 0.2f
        val lumaMean = 0.6f
        val embedding = FloatArray(64) { it.toFloat() / 64f }
        val confidence = 0.92f
        val defaultConfidence = 0f

        // When
        val signals1 = PhotoSignals(
            photoId = photoId,
            hash = hash,
            category = category,
            flags = flags,
            blurScore = blurScore,
            lumaMean = lumaMean,
            embedding = embedding,
            confidence = confidence
        )

        val signals2 = PhotoSignals(
            photoId = 5L,
            hash = 0x9876L,
            category = Category.OTHER,
            flags = Flags(),
            blurScore = 0.8f,
            lumaMean = 0.4f,
            embedding = FloatArray(64) { 0.5f }
        )

        // Then
        assertEquals(confidence, signals1.confidence)
        assertEquals(defaultConfidence, signals2.confidence) // Default value
    }

    @Test
    fun `should include confidence in equals and hashCode`() {
        // Given
        val baseSignals = PhotoSignals(
            photoId = 6L,
            hash = 0x1234L,
            category = Category.FOOD,
            flags = Flags(duplicate = false),
            blurScore = 0.3f,
            lumaMean = 0.7f,
            embedding = FloatArray(64) { 0.1f },
            confidence = 0.85f
        )

        val sameSignals = PhotoSignals(
            photoId = 6L,
            hash = 0x1234L,
            category = Category.FOOD,
            flags = Flags(duplicate = false),
            blurScore = 0.3f,
            lumaMean = 0.7f,
            embedding = FloatArray(64) { 0.1f },
            confidence = 0.85f
        )

        val differentConfidence = PhotoSignals(
            photoId = 6L,
            hash = 0x1234L,
            category = Category.FOOD,
            flags = Flags(duplicate = false),
            blurScore = 0.3f,
            lumaMean = 0.7f,
            embedding = FloatArray(64) { 0.1f },
            confidence = 0.95f
        )

        // When and Then
        assertEquals(baseSignals, sameSignals)
        assertEquals(baseSignals.hashCode(), sameSignals.hashCode())
        assertNotEquals(baseSignals, differentConfidence)
        assertNotEquals(baseSignals.hashCode(), differentConfidence.hashCode())
    }
}
