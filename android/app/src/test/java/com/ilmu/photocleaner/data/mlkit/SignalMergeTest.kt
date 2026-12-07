package com.ilmu.photocleaner.data.mlkit

import com.ilmu.photocleaner.domain.Category
import com.ilmu.photocleaner.domain.Flags
import com.ilmu.photocleaner.domain.PhotoSignals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins [mergeLabels]: labels only overwrite category/confidence —
 * everything the Rust pass produced (flags, hash, blur/luma, embedding)
 * passes through verbatim, and unlabeled photos stay unlabeled.
 */
class SignalMergeTest {

    /** A fully populated Rust-side signal; every field must survive the merge. */
    private fun signals(id: Long): PhotoSignals = PhotoSignals(
        photoId = id,
        hash = 42L + id,
        category = Category.OTHER,
        flags = Flags(blurry = true, duplicate = true),
        blurScore = 0.25f,
        lumaMean = 100f,
        embedding = FloatArray(64) { it.toFloat() },
        confidence = 0f,
    )

    @Test
    fun `a labeled photo's category and confidence are set`() {
        val merged = mergeLabels(
            signals = mapOf(1L to signals(1L)),
            labels = mapOf(1L to LabeledCategory(Category.FOOD, 0.9f)),
        )

        val result = merged.getValue(1L)
        assertEquals(Category.FOOD, result.category)
        assertEquals(0.9f, result.confidence)
    }

    @Test
    fun `a photo missing from the labels stays unlabeled`() {
        val merged = mergeLabels(
            signals = mapOf(1L to signals(1L)),
            labels = mapOf(2L to LabeledCategory(Category.FOOD, 0.9f)),
        )

        val result = merged.getValue(1L)
        assertEquals(Category.OTHER, result.category)
        assertEquals(0f, result.confidence)
    }

    @Test
    fun `the merge never touches flags hash blur luma or embedding`() {
        val original = signals(1L)

        val merged = mergeLabels(
            signals = mapOf(1L to original),
            labels = mapOf(1L to LabeledCategory(Category.PEOPLE, 0.8f)),
        )

        val result = merged.getValue(1L)
        assertEquals(original.flags, result.flags)
        assertEquals(original.hash, result.hash)
        assertEquals(original.blurScore, result.blurScore)
        assertEquals(original.lumaMean, result.lumaMean)
        assertEquals(original.embedding, result.embedding)
    }

    @Test
    fun `an empty labels map returns the signals unchanged`() {
        val signals = mapOf(1L to signals(1L))

        val merged = mergeLabels(signals = signals, labels = emptyMap())

        assertSame(signals, merged)
    }

    @Test
    fun `label ids without a matching signal are ignored`() {
        val merged = mergeLabels(
            signals = mapOf(1L to signals(1L)),
            labels = mapOf(
                1L to LabeledCategory(Category.FOOD, 0.9f),
                99L to LabeledCategory(Category.PET, 0.9f),
            ),
        )

        assertTrue(99L !in merged)
        assertEquals(Category.FOOD, merged.getValue(1L).category)
    }
}
