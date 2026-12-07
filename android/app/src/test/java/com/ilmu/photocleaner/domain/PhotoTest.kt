package com.ilmu.photocleaner.domain

import org.junit.Test
import org.junit.Assert.*

/**
 * Unit tests for the Photo data class.
 * Tests the dateModifiedMillis field addition for ML persistence features.
 */
class PhotoTest {

    @Test
    fun `should create Photo with dateModifiedMillis`() {
        // Given
        val id = 1L
        val uri = "content://media/external/images/media/1"
        val dateTakenMillis = 1634567890000L
        val dateModifiedMillis = 1634567900000L
        val displayName = "test.jpg"
        val sizeBytes = 12345L

        // When
        val photo = Photo(
            id,
            uri,
            dateTakenMillis,
            dateModifiedMillis,
            displayName,
            sizeBytes
        )

        // Then
        assertEquals(id, photo.id)
        assertEquals(uri, photo.uri)
        assertEquals(dateTakenMillis, photo.dateTakenMillis)
        assertEquals(dateModifiedMillis, photo.dateModifiedMillis)
        assertEquals(displayName, photo.displayName)
        assertEquals(sizeBytes, photo.sizeBytes)
    }
}