package com.ilmu.photocleaner.data.mlkit

import com.ilmu.photocleaner.domain.Category
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CategoryMappingConfigTest {

    @Test
    fun `top label above threshold maps to its category`() {
        val result = CategoryMappingConfig.map(listOf("Food" to 0.9f))
        assertEquals(Category.FOOD, result?.category)
        assertEquals(0.9f, result?.confidence)
    }

    @Test
    fun `highest label wins not first declared`() {
        val result = CategoryMappingConfig.map(listOf("Food" to 0.9f, "Person" to 0.6f))
        assertEquals(Category.FOOD, result?.category)
        assertEquals(0.9f, result?.confidence)
    }

    @Test
    fun `label at MIN_CONFIDENCE is labeled`() {
        // Boundary: 0.5 is ML Kit's DEFAULT_OPTIONS floor — every label
        // the labeler returns already cleared it, so 0.5 admits them all.
        val result = CategoryMappingConfig.map(listOf("Food" to 0.5f))
        assertEquals(Category.FOOD, result?.category)
    }

    @Test
    fun `label below MIN_CONFIDENCE is unlabeled`() {
        assertNull(CategoryMappingConfig.map(listOf("Food" to 0.45f)))
    }

    @Test
    fun `Document maps to DOCUMENT`() {
        val result = CategoryMappingConfig.map(listOf("Document" to 0.85f))
        assertEquals(Category.DOCUMENT, result?.category)
        assertEquals(0.85f, result?.confidence)
    }

    @Test
    fun `Dog maps to PET`() {
        val result = CategoryMappingConfig.map(listOf("Dog" to 0.8f))
        assertEquals(Category.PET, result?.category)
        assertEquals(0.8f, result?.confidence)
    }

    @Test
    fun `Sky maps to SCENERY`() {
        val result = CategoryMappingConfig.map(listOf("Sky" to 0.8f))
        assertEquals(Category.SCENERY, result?.category)
        assertEquals(0.8f, result?.confidence)
    }

    @Test
    fun `unmapped label is unlabeled`() {
        assertNull(CategoryMappingConfig.map(listOf("Screenshot" to 0.9f)))
    }

    @Test
    fun `empty label list is unlabeled`() {
        assertNull(CategoryMappingConfig.map(emptyList()))
    }

    // ------------------------------------------------------------------
    // Rank rule: a mapped label only wins when it ranks in the top 3
    // labels overall. A low-rank mapped label must not steal the photo
    // from unmapped labels that describe it better (the observed
    // selfie-files-into-Pets failure: Dog ranked 9th of 12).
    // ------------------------------------------------------------------

    @Test
    fun `mapped label ranked below the top 3 is unlabeled`() {
        // "Dog" is the 4th-ranked label — not this photo's subject.
        val result = CategoryMappingConfig.map(
            listOf("Toy" to 0.78f, "Desk" to 0.64f, "Helmet" to 0.64f, "Dog" to 0.51f),
        )
        assertNull(result)
    }

    @Test
    fun `mapped label ranked third still wins`() {
        // Rank 3 is inside the window — the boundary case.
        val result = CategoryMappingConfig.map(
            listOf("Toy" to 0.78f, "Desk" to 0.64f, "Dog" to 0.64f),
        )
        assertEquals(Category.PET, result?.category)
    }

    @Test
    fun `real selfie log line classifies as PEOPLE not PET`() {
        // Verbatim from on-device diagnostics (Dec 2026): every label
        // except the rank-9 "Dog" says this is a photo of a person.
        val result = CategoryMappingConfig.map(
            listOf(
                "Hair" to 0.98086756f,
                "Selfie" to 0.8398843f,
                "Smile" to 0.82202756f,
                "Glasses" to 0.8077976f,
                "Room" to 0.7855644f,
                "Mouth" to 0.76909375f,
                "Fun" to 0.7330925f,
                "Eyelash" to 0.7313613f,
                "Dog" to 0.69886726f,
            ),
        )
        assertEquals(Category.PEOPLE, result?.category)
    }

    // ------------------------------------------------------------------
    // Vocabulary: entries for label strings ML Kit actually returns at
    // 256px that the original table missed.
    // ------------------------------------------------------------------

    @Test
    fun `Selfie maps to PEOPLE`() {
        assertEquals(Category.PEOPLE, CategoryMappingConfig.map(listOf("Selfie" to 0.84f))?.category)
    }

    @Test
    fun `Hair maps to PEOPLE`() {
        assertEquals(Category.PEOPLE, CategoryMappingConfig.map(listOf("Hair" to 0.98f))?.category)
    }

    @Test
    fun `Fast food maps to FOOD`() {
        assertEquals(Category.FOOD, CategoryMappingConfig.map(listOf("Fast food" to 0.71f))?.category)
    }
}
