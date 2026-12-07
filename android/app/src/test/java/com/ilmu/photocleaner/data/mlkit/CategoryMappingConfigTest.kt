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
}
