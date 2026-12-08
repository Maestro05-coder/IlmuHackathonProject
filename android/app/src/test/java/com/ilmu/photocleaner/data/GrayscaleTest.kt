package com.ilmu.photocleaner.data

import androidx.exifinterface.media.ExifInterface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class GrayscaleTest {

    @Test
    fun `exif flips and transposes map to rotation plus mirroring`() {
        // Front-camera photos typically carry orientation 2 or 4.
        assertEquals(ExifTransform(0, flipHorizontal = true, flipVertical = false), exifTransformFor(ExifInterface.ORIENTATION_FLIP_HORIZONTAL))
        assertEquals(ExifTransform(0, flipHorizontal = false, flipVertical = true), exifTransformFor(ExifInterface.ORIENTATION_FLIP_VERTICAL))
        assertEquals(ExifTransform(90, flipHorizontal = true, flipVertical = false), exifTransformFor(ExifInterface.ORIENTATION_TRANSPOSE))
        assertEquals(ExifTransform(270, flipHorizontal = true, flipVertical = false), exifTransformFor(ExifInterface.ORIENTATION_TRANSVERSE))
        assertEquals(ExifTransform(180, flipHorizontal = false, flipVertical = false), exifTransformFor(ExifInterface.ORIENTATION_ROTATE_180))
        assertEquals(ExifTransform(90, flipHorizontal = false, flipVertical = false), exifTransformFor(ExifInterface.ORIENTATION_ROTATE_90))
        assertEquals(ExifTransform(270, flipHorizontal = false, flipVertical = false), exifTransformFor(ExifInterface.ORIENTATION_ROTATE_270))
        assertEquals(ExifTransform(0, flipHorizontal = false, flipVertical = false), exifTransformFor(ExifInterface.ORIENTATION_NORMAL))
        assertEquals(ExifTransform(0, flipHorizontal = false, flipVertical = false), exifTransformFor(99))
    }

    @Test
    fun `grayscaleBytes converts gray pixels exactly with standard luma weights`() {
        // 2x2 image: white, black, mid-gray, black.
        val pixels = intArrayOf(
            0xFFFFFFFF.toInt(), 0xFF000000.toInt(),
            0xFF808080.toInt(), 0xFF000000.toInt(),
        )

        val bytes = grayscaleBytes(
            bitmapWidth = 2,
            bitmapHeight = 2,
            argbRowStride = 2,
            pixels = pixels,
        )

        assertEquals(listOf(255, 0, 128, 0).map { it.toByte() }, bytes.toList())
    }

    @Test
    fun `grayscaleBytes respects row stride for padding rows`() {
        // One 1x2 image stored in a strided buffer (stride 4, second slot padded).
        val pixels = intArrayOf(0xFF000000.toInt(), 0, 0xFFFFFFFF.toInt(), 0)

        val bytes = grayscaleBytes(
            bitmapWidth = 1,
            bitmapHeight = 2,
            argbRowStride = 2,
            pixels = pixels,
        )

        assertEquals(listOf(0, 255).map { it.toByte() }, bytes.toList())
    }

    @Test
    fun `grayscaleBytes luma weights a colored pixel`() {
        // r=255, g=0, b=0 → luma = 0.299*255 ≈ 76 (truncated).
        val pixels = intArrayOf(0xFFFF0000.toInt())

        val bytes = grayscaleBytes(1, 1, 1, pixels)

        assertEquals(76f, (bytes[0].toInt() and 0xFF).toFloat())
    }

    @Test
    fun `RgbThumbnail equals compares width height and pixel content`() {
        val a = RgbThumbnail(2, 2, intArrayOf(1, 2, 3, 4))
        val samePixels = RgbThumbnail(2, 2, intArrayOf(1, 2, 3, 4))
        val differentPixels = RgbThumbnail(2, 2, intArrayOf(1, 2, 3, 5))
        val differentWidth = RgbThumbnail(4, 1, intArrayOf(1, 2, 3, 4))
        val differentHeight = RgbThumbnail(1, 4, intArrayOf(1, 2, 3, 4))

        assertEquals(a, samePixels)
        assertEquals(a.hashCode(), samePixels.hashCode())
        assertNotEquals(a, differentPixels)
        assertNotEquals(a, differentWidth)
        assertNotEquals(a, differentHeight)
    }

    @Test
    fun `RgbThumbnail equals is content-based not identity-based`() {
        // The analyzer hands the SAME IntArray to grayscaleBytes — no
        // copies — so two thumbnails over equal-but-distinct arrays must
        // still compare equal.
        val a = RgbThumbnail(1, 1, intArrayOf(0xFF112233.toInt()))
        val b = RgbThumbnail(1, 1, intArrayOf(0xFF112233.toInt()))

        assertEquals(a, b)
        assertEquals(a.hashCode(), b.hashCode())
    }
}
