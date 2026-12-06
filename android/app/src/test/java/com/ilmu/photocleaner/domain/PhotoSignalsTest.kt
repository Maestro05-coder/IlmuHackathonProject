package com.ilmu.photocleaner.domain

import org.junit.Assert.assertEquals
import org.junit.Test

class PhotoSignalsTest {

    @Test
    fun `badges lists flagged signals sorted by severity`() {
        val signals = PhotoSignals(
            photoId = 1L,
            hash = 0x1234L,
            category = Category.SCREENSHOT,
            flags = Flags(blurry = false, tooDark = false, tooBright = false, duplicate = true, nearDuplicate = false),
            blurScore = 0.4f,
            lumaMean = 0.5f,
            embedding = FloatArray(64) { 1f },
        )

        assertEquals(listOf("Screenshot", "Duplicate"), signals.badges())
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
}
