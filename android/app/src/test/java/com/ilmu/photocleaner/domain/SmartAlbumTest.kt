package com.ilmu.photocleaner.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartAlbumTest {

    @Test
    fun `Flags maps every smart album flag to its boolean`() {
        val all = Flags(blurry = true, tooDark = true, tooBright = true, duplicate = true, nearDuplicate = true)
        SmartAlbumFlag.entries.forEach { flag -> assertTrue(all.has(flag)) }
        val none = Flags()
        SmartAlbumFlag.entries.forEach { flag -> assertFalse(none.has(flag)) }
    }

    @Test
    fun `smart album flag labels are the user-facing names`() {
        assertEquals("Duplicates", SmartAlbumFlag.DUPLICATE.label)
        assertEquals("Near-duplicates", SmartAlbumFlag.NEAR_DUPLICATE.label)
        assertEquals("Blurry", SmartAlbumFlag.BLURRY.label)
        assertEquals("Too dark", SmartAlbumFlag.TOO_DARK.label)
        assertEquals("Too bright", SmartAlbumFlag.TOO_BRIGHT.label)
    }

    @Test
    fun `review scope display names cover gallery album and flag`() {
        assertEquals("All photos", ReviewScope.Gallery.displayName)
        assertEquals("Camera", ReviewScope.Album(Album(10L, "Camera", 2, null)).displayName)
        assertEquals("Blurry", ReviewScope.Flag(SmartAlbumFlag.BLURRY).displayName)
    }
}
